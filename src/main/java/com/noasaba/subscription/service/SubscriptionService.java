package com.noasaba.subscription.service;

import com.noasaba.subscription.billing.BillingProvider;
import com.noasaba.subscription.billing.BillingResult;
import com.noasaba.subscription.billing.VotingPluginBillingProvider;
import com.noasaba.subscription.catalog.EntitlementDefinition;
import com.noasaba.subscription.catalog.EntitlementSnapshotCodec;
import com.noasaba.subscription.catalog.ProductCatalog;
import com.noasaba.subscription.catalog.ProductDefinition;
import com.noasaba.subscription.domain.*;
import com.noasaba.subscription.integration.EntitlementGateway;
import com.noasaba.subscription.integration.VotePointGateway;
import com.noasaba.subscription.storage.*;

import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;

/** Product-neutral subscription engine. The serialized unit is one player UUID. */
public final class SubscriptionService {
    private final Database db;
    private final SubscriptionRepository subscriptions;
    private final OperationRepository operations;
    private final HistoryRepository history;
    private final EntitlementGateway entitlements;
    private final Map<String,BillingProvider> billingProviders;
    private final int termsVersion;
    private volatile ProductCatalog catalog;
    private final ConcurrentHashMap<UUID,CompletableFuture<Void>> queues=new ConcurrentHashMap<>();

    public SubscriptionService(Database db,Map<String,BillingProvider> billingProviders,EntitlementGateway entitlements,
                               ProductCatalog catalog,int termsVersion){
        this.db=db;this.subscriptions=new SubscriptionRepository(db);this.operations=new OperationRepository(db);
        this.history=new HistoryRepository(db);this.entitlements=entitlements;this.billingProviders=Map.copyOf(billingProviders);
        this.catalog=catalog;this.termsVersion=termsVersion;
    }

    /** Compatibility constructor for 0.3.x service tests and integrations. */
    public SubscriptionService(Database db,VotePointGateway votes,EntitlementGateway entitlements,
                               Map<String,SubscriptionPlan> plans,int termsVersion){
        this(db,Map.of("votingplugin",new VotingPluginBillingProvider(votes)),entitlements,catalogFromPlans(plans),termsVersion);
    }

    public ProductCatalog catalog(){return catalog;}
    public void updateCatalog(ProductCatalog replacement){catalog=Objects.requireNonNull(replacement);}
    /** Retained for the 0.3.1 serialized-reload regression test. */
    public void updatePlans(Map<String,SubscriptionPlan> plans){updateCatalog(catalogFromPlans(plans));}

    public CompletableFuture<Optional<Subscription>> get(UUID player){return get(player,"homes");}
    public CompletableFuture<Optional<Subscription>> get(UUID player,String group){return CompletableFuture.supplyAsync(()->{try{return subscriptions.find(player,group);}catch(Exception e){throw new CompletionException(e);}},db.executor());}
    public CompletableFuture<List<Subscription>> getSubscriptions(UUID player){return CompletableFuture.supplyAsync(()->{try{return subscriptions.findAll(player);}catch(Exception e){throw new CompletionException(e);}},db.executor());}
    public CompletableFuture<List<Subscription>> getAll(){return CompletableFuture.supplyAsync(()->{try{return subscriptions.findAll();}catch(Exception e){throw new CompletionException(e);}},db.executor());}
    public CompletableFuture<Integer> voteBalance(UUID player){return getBalance(player,"votingplugin");}
    public CompletableFuture<Integer> getBalance(UUID player,String provider){BillingProvider billing=billingProviders.get(provider);return billing==null?CompletableFuture.failedFuture(new IllegalArgumentException("Unknown billing provider "+provider)):billing.getBalance(player);}

    public CompletableFuture<String> purchase(UUID player,String productId){return purchase(player,productId,null);}
    public CompletableFuture<String> purchase(UUID player,String productId,String expectedRevision){
        return serialized(player,()->purchaseSerial(player,productId,expectedRevision));
    }

    private CompletableFuture<String> purchaseSerial(UUID player,String productId,String expectedRevision){
        ProductDefinition product=catalog.products().get(productId);
        if(product==null||!product.purchasable())return CompletableFuture.completedFuture("商品が販売されていないか、価格が未設定です");
        if(expectedRevision!=null&&!expectedRevision.equals(product.revision()))return CompletableFuture.completedFuture("商品内容が変更されました。最新の商品を確認してください。");
        BillingProvider billing=billingProviders.get(product.billingProvider());
        if(billing==null)return CompletableFuture.completedFuture("決済providerが利用できません");
        if(!billing.isAvailable())return CompletableFuture.completedFuture("決済providerが利用できません");
        long now=System.currentTimeMillis();
        return get(player,product.groupId()).thenCompose(existing->{
            if(existing.filter(s->s.status()==SubscriptionStatus.PAID_PENDING_ENTITLEMENT||s.status()==SubscriptionStatus.RENEWAL_PENDING||s.status()==SubscriptionStatus.MANUAL_REVIEW).isPresent())
                return CompletableFuture.completedFuture("このgroupには決済または特典反映の未完了契約があります。再請求せず、管理者へ確認してください");
            if(existing.filter(s->s.activeAt(now)).isPresent()){
                Subscription current=existing.orElseThrow();
                if(current.productId().equals(product.id())&&current.productRevision().equals(product.revision()))
                    return CompletableFuture.completedFuture("この商品はすでに有効です（現在と同等以上）");
                Subscription scheduled=copy(current,current.status(),current.periodStart(),current.periodEnd(),current.autoRenew(),
                        product.id(),product.revision(),product.price(),current.lastFailure(),now);
                return saveSubscription(scheduled).thenCompose(v->appendHistory(scheduled,"PLAN_CHANGE_SCHEDULED",0,current.periodEnd(),current.periodEnd(),null))
                        .thenApply(v->"次回更新商品を "+product.displayName()+" に予約しました（現在の契約期間中は変更されません）");
            }
            return chargeNewSubscription(player,product,billing,now);
        });
    }

    private CompletableFuture<String> chargeNewSubscription(UUID player,ProductDefinition product,BillingProvider billing,long now){
        String operationId=UUID.randomUUID().toString();
        String subscriptionId=UUID.randomUUID().toString();
        long end;
        try{end=Math.addExact(now,product.periodMillis());}catch(ArithmeticException invalid){return CompletableFuture.completedFuture("商品期間が無効です");}
        boolean auto=product.autoRenewAllowed()&&product.autoRenewDefault();
        String entitlementSnapshot=EntitlementSnapshotCodec.encode(product.entitlements());
        String metadata=operationMetadata(now,end,product.periodMillis(),auto,entitlementSnapshot,product.termsSnapshot());
        BillingOperation operation=new BillingOperation(operationId,player,subscriptionId,product.groupId(),product.id(),product.revision(),product.billingProvider(),
                "PURCHASE",product.price(),BillingOperationState.PREPARED,now,now,null,metadata);
        return insertOperation(operation).thenCompose(inserted->{
            if(!inserted)return CompletableFuture.completedFuture("操作ID重複のため購入を中止しました");
            return updateOperation(operationId,BillingOperationState.DEBITTING,null)
                    .thenCompose(v->debit(player,billing,product.price(),operationId))
                    .thenCompose(result->{
                        if(result!=BillingResult.SUCCESS)return failedPurchase(operation,result);
                        Subscription pending=new Subscription(subscriptionId,player,product.groupId(),product.id(),product.revision(),product.billingProvider(),product.price(),product.periodMillis(),
                                entitlementSnapshot,product.termsSnapshot(),SubscriptionStatus.PAID_PENDING_ENTITLEMENT,now,end,auto,null,null,null,termsVersion,null,now,System.currentTimeMillis());
                        return updateOperation(operationId,BillingOperationState.DEBITED,null).thenCompose(x->saveSubscription(pending))
                                .thenCompose(x->updateOperation(operationId,BillingOperationState.SUBSCRIPTION_UPDATED,null))
                                .thenCompose(x->reconcile(player).thenCompose(y->activate(pending)))
                                .thenCompose(active->appendHistory(active,"PURCHASE",product.price(),null,end,operationId)
                                        .thenCompose(y->updateOperation(operationId,BillingOperationState.COMPLETED,null))
                                        .thenApply(y->"購入しました: "+product.displayName()+" · 期限="+end))
                                .exceptionallyCompose(error->updateOperation(operationId,BillingOperationState.ENTITLEMENT_PENDING,"ENTITLEMENT_RETRY_REQUIRED")
                                        .thenApply(y->"支払い済みです。特典の反映を再試行します。operation="+operationId));
                    });
        });
    }

    private CompletableFuture<String> failedPurchase(BillingOperation op,BillingResult result){
        BillingOperationState state=switch(result){case INSUFFICIENT_FUNDS->BillingOperationState.INSUFFICIENT_FUNDS;case PROVIDER_UNAVAILABLE,FAILED->BillingOperationState.FAILED;case AMBIGUOUS->BillingOperationState.AMBIGUOUS;case SUCCESS->throw new IllegalArgumentException();};
        String reason=switch(result){case INSUFFICIENT_FUNDS->"INSUFFICIENT_FUNDS";case PROVIDER_UNAVAILABLE->"PAYMENT_UNAVAILABLE";case FAILED->"PAYMENT_FAILED";case AMBIGUOUS->"DEBIT_RESULT_UNKNOWN";case SUCCESS->"";};
        return updateOperation(op.operationId(),state,reason).thenApply(v->switch(result){
            case INSUFFICIENT_FUNDS->"Vote Pointが不足しています。消費されていません";
            case PROVIDER_UNAVAILABLE->"決済providerが利用できません";
            case FAILED->"決済に失敗しました。残高を確認してください";
            case AMBIGUOUS->"決済結果が不明です。再購入せず管理者へご連絡ください";
            case SUCCESS->throw new IllegalArgumentException();
        });
    }

    public CompletableFuture<Boolean> canPurchase(UUID player,String productId){
        ProductDefinition product=catalog.products().get(productId);if(product==null||!product.purchasable())return CompletableFuture.completedFuture(false);
        BillingProvider provider=billingProviders.get(product.billingProvider());if(provider==null||!provider.isAvailable())return CompletableFuture.completedFuture(false);
        return get(player,product.groupId()).thenApply(current->current.map(s->{
            if(s.status()==SubscriptionStatus.PAID_PENDING_ENTITLEMENT||s.status()==SubscriptionStatus.RENEWAL_PENDING||s.status()==SubscriptionStatus.MANUAL_REVIEW)return false;
            return !s.activeAt(System.currentTimeMillis())||!s.productId().equals(product.id())||!s.productRevision().equals(product.revision());
        }).orElse(true));
    }
    public CompletableFuture<String> purchaseStatus(UUID player,String productId){return purchaseStatus(player,productId,null);}
    public CompletableFuture<String> purchaseStatus(UUID player,String productId,String expectedRevision){
        ProductDefinition product=catalog.products().get(productId);
        if(product==null||!product.enabled())return CompletableFuture.completedFuture("商品は販売終了です");
        if(product.price()<=0)return CompletableFuture.completedFuture("価格未設定");
        if(expectedRevision!=null&&!expectedRevision.equals(product.revision()))return CompletableFuture.completedFuture("商品内容が変更されました");
        BillingProvider provider=billingProviders.get(product.billingProvider());if(provider==null||!provider.isAvailable())return CompletableFuture.completedFuture("provider unavailable");
        return get(player,product.groupId()).thenApply(current->{
            if(current.isEmpty())return "購入できます";
            Subscription subscription=current.get();
            if(subscription.status()==SubscriptionStatus.PAID_PENDING_ENTITLEMENT||subscription.status()==SubscriptionStatus.RENEWAL_PENDING||subscription.status()==SubscriptionStatus.MANUAL_REVIEW)
                return "未完了の契約処理があります。再請求を防ぐため購入できません";
            if(subscription.activeAt(System.currentTimeMillis())){
                return subscription.productId().equals(product.id())&&subscription.productRevision().equals(product.revision())
                        ?"この商品はすでに有効です（現在と同等以上）":"次回更新商品として予約できます（今は請求されません）";
            }
            return "購入できます";
        });
    }
    public boolean providerAvailable(){return billingProviders.values().stream().anyMatch(BillingProvider::isAvailable);}

    public CompletableFuture<String> setAutoRenew(UUID player,boolean enabled){return setAutoRenew(player,"homes",enabled);}
    public CompletableFuture<String> setAutoRenew(UUID player,String group,boolean enabled){
        return serialized(player,()->get(player,group).thenCompose(o->{
            if(o.isEmpty())return CompletableFuture.completedFuture("契約がありません");Subscription s=o.get();long now=System.currentTimeMillis();
            if(s.status()!=SubscriptionStatus.ACTIVE||s.periodEnd()<=now)return CompletableFuture.completedFuture("有効な契約期間中のみ変更できます");
            ProductDefinition product=catalog.products().get(s.productId());
            if(enabled&&(product==null||!product.autoRenewAllowed()))return CompletableFuture.completedFuture("この商品は自動更新できません");
            Subscription changed=copy(s,s.status(),s.periodStart(),s.periodEnd(),enabled,s.nextProductId(),s.nextProductRevision(),s.nextPrice(),s.lastFailure(),now);
            return saveSubscription(changed).thenApply(v->enabled?"自動更新をONにしました":"自動更新をOFFにしました。期限までは利用できます");
        }));
    }

    public CompletableFuture<String> scheduleProductChange(UUID player,String group,String productId,String expectedRevision){
        return serialized(player,()->{
            ProductDefinition product=catalog.products().get(productId);
            if(product==null||!product.purchasable()||!product.groupId().equals(group))return CompletableFuture.completedFuture("商品は利用できません");
            if(expectedRevision!=null&&!expectedRevision.equals(product.revision()))return CompletableFuture.completedFuture("商品内容が変更されました");
            return get(player,group).thenCompose(o->{if(o.isEmpty()||!o.get().activeAt(System.currentTimeMillis()))return CompletableFuture.completedFuture("有効な契約がありません");
                Subscription s=o.get();Subscription changed=copy(s,s.status(),s.periodStart(),s.periodEnd(),s.autoRenew(),productId,product.revision(),product.price(),s.lastFailure(),System.currentTimeMillis());
                return saveSubscription(changed).thenCompose(v->appendHistory(changed,"PLAN_CHANGE_SCHEDULED",0,s.periodEnd(),s.periodEnd(),null)).thenApply(v->"次回契約を予約しました: "+product.displayName());});
        });
    }
    /** 0.3.x compatibility alias. */
    public CompletableFuture<String> schedulePlanChange(UUID player,String productId){ProductDefinition p=catalog.products().get(productId);return p==null?CompletableFuture.completedFuture("商品は利用できません"):scheduleProductChange(player,p.groupId(),productId,p.revision());}

    public CompletableFuture<String> adminExtend(UUID player,int days,int maxPrepaidDays){return adminExtend(player,"homes",days,maxPrepaidDays);}
    public CompletableFuture<String> adminExtend(UUID player,String group,int days,int maxPrepaidDays){
        if(days<=0||days>maxPrepaidDays)return CompletableFuture.completedFuture("延長日数が設定上限外です");
        return serialized(player,()->get(player,group).thenCompose(o->{if(o.isEmpty())return CompletableFuture.completedFuture("契約がありません");
            Subscription s=o.get();long now=System.currentTimeMillis();long base=Math.max(now,s.periodEnd());long end=base+days*86_400_000L;
            if(end>now+(long)maxPrepaidDays*86_400_000L)return CompletableFuture.completedFuture("最大先払い期間を超えます");
            Subscription extended=copy(s,SubscriptionStatus.ACTIVE,s.periodStart(),end,s.autoRenew(),s.nextProductId(),s.nextProductRevision(),s.nextPrice(),null,now);
            return saveSubscription(extended).thenCompose(v->reconcile(player)).thenCompose(v->appendHistory(extended,"ADMIN_EXTEND",0,s.periodEnd(),end,"days="+days)).thenApply(v->"契約を"+days+"日延長しました");}));
    }
    public CompletableFuture<String> adminExpire(UUID player){return adminExpire(player,"homes");}
    public CompletableFuture<String> adminExpire(UUID player,String group){
        return serialized(player,()->get(player,group).thenCompose(o->{if(o.isEmpty())return CompletableFuture.completedFuture("契約がありません");Subscription s=o.get();long now=System.currentTimeMillis();
            Subscription expired=copy(s,SubscriptionStatus.EXPIRED,s.periodStart(),s.periodEnd(),false,null,null,null,"ADMIN_EXPIRED",now);
            return saveSubscription(expired).thenCompose(v->reconcile(player)).thenCompose(v->appendHistory(expired,"ADMIN_EXPIRE",0,s.periodEnd(),s.periodEnd(),null)).thenApply(v->"契約を失効しました");}));
    }

    public CompletableFuture<Void> reconcile(UUID player){
        return getSubscriptions(player).thenCompose(rows->entitlements.reconcile(player,rows)).thenCompose(v->getSubscriptions(player)).thenCompose(rows->{
            List<CompletableFuture<Void>> activations=rows.stream().filter(s->s.status()==SubscriptionStatus.PAID_PENDING_ENTITLEMENT&&s.periodEnd()>System.currentTimeMillis())
                    .map(s->saveSubscription(copy(s,SubscriptionStatus.ACTIVE,s.periodStart(),s.periodEnd(),s.autoRenew(),s.nextProductId(),s.nextProductRevision(),s.nextPrice(),null,System.currentTimeMillis()))).toList();
            return CompletableFuture.allOf(activations.toArray(CompletableFuture[]::new));
        });
    }

    public CompletableFuture<Void> processExpiries(){
        return getAll().thenCompose(all->CompletableFuture.allOf(all.stream()
                .filter(s->s.status()==SubscriptionStatus.ACTIVE&&s.periodEnd()<=System.currentTimeMillis())
                .map(s->serialized(s.playerId(),()->get(s.playerId(),s.groupId()).thenCompose(current->current
                        .filter(latest->latest.status()==SubscriptionStatus.ACTIVE&&latest.periodEnd()<=System.currentTimeMillis())
                        .map(this::expireOrRenew).orElseGet(()->CompletableFuture.completedFuture("already-processed")))
                        .thenApply(x->(Void)null))).toArray(CompletableFuture[]::new)));
    }

    private CompletableFuture<String> expireOrRenew(Subscription expired){
        if(!expired.autoRenew())return expire(expired,"EXPIRED",false);
        String productId=expired.nextProductId()==null?expired.productId():expired.nextProductId();
        ProductDefinition product=catalog.products().get(productId);
        if(product==null||!product.enabled())return expire(expired,"PRODUCT_REMOVED",true);
        String acceptedRevision=expired.nextProductId()==null?expired.productRevision():expired.nextProductRevision();
        Integer acceptedPrice=expired.nextProductId()==null?expired.agreedPrice():expired.nextPrice();
        if(acceptedRevision==null||!acceptedRevision.equals(product.revision())||acceptedPrice==null||acceptedPrice!=product.price())
            return expire(expired,"TERMS_CHANGED",true);
        if(!product.purchasable())return expire(expired,"PRODUCT_UNAVAILABLE",true);
        BillingProvider billing=billingProviders.get(product.billingProvider());if(billing==null||!billing.isAvailable())return expire(expired,"PAYMENT_UNAVAILABLE",true);
        long now=System.currentTimeMillis();long start=Math.max(now,expired.periodEnd());long end;
        try{end=Math.addExact(start,product.periodMillis());}catch(ArithmeticException failure){return expire(expired,"INVALID_PERIOD",true);}
        String opId=UUID.randomUUID().toString();String subscriptionId=expired.subscriptionId();String snapshot=EntitlementSnapshotCodec.encode(product.entitlements());
        String metadata=operationMetadata(start,end,product.periodMillis(),true,snapshot,product.termsSnapshot());
        BillingOperation op=new BillingOperation(opId,expired.playerId(),subscriptionId,product.groupId(),product.id(),product.revision(),product.billingProvider(),"RENEWAL",product.price(),BillingOperationState.PREPARED,now,now,null,metadata);
        return insertOperation(op).thenCompose(inserted->{if(!inserted)return CompletableFuture.completedFuture("更新操作を開始できませんでした");
            return updateOperation(opId,BillingOperationState.DEBITTING,null).thenCompose(v->debit(expired.playerId(),billing,product.price(),opId)).thenCompose(result->{
                if(result!=BillingResult.SUCCESS)return failRenewal(expired,op,result);
                Subscription pending=new Subscription(subscriptionId,expired.playerId(),product.groupId(),product.id(),product.revision(),product.billingProvider(),product.price(),product.periodMillis(),snapshot,product.termsSnapshot(),
                        SubscriptionStatus.PAID_PENDING_ENTITLEMENT,start,end,product.autoRenewAllowed(),null,null,null,expired.termsVersion(),null,expired.createdAt(),now);
                return updateOperation(opId,BillingOperationState.DEBITED,null).thenCompose(v->saveSubscription(pending)).thenCompose(v->updateOperation(opId,BillingOperationState.SUBSCRIPTION_UPDATED,null))
                        .thenCompose(v->reconcile(expired.playerId())).thenCompose(v->get(expired.playerId(),product.groupId()).thenCompose(saved->saved.isPresent()?appendHistory(saved.get(),"RENEWAL",product.price(),expired.periodEnd(),end,opId):CompletableFuture.failedFuture(new IllegalStateException("Renewed subscription missing"))))
                        .thenCompose(v->updateOperation(opId,BillingOperationState.COMPLETED,null)).thenApply(v->"renewed")
                        .exceptionallyCompose(error->updateOperation(opId,BillingOperationState.ENTITLEMENT_PENDING,"LUCKPERMS_UNAVAILABLE").thenApply(v->"paid-pending-entitlement"));
            });
        });
    }

    private CompletableFuture<String> failRenewal(Subscription old,BillingOperation operation,BillingResult result){
        String reason=switch(result){case INSUFFICIENT_FUNDS->"INSUFFICIENT_FUNDS";case PROVIDER_UNAVAILABLE->"PAYMENT_UNAVAILABLE";case FAILED->"PAYMENT_FAILED";case AMBIGUOUS->"DEBIT_RESULT_UNKNOWN";case SUCCESS->throw new IllegalArgumentException();};
        BillingOperationState state=switch(result){case INSUFFICIENT_FUNDS->BillingOperationState.INSUFFICIENT_FUNDS;case PROVIDER_UNAVAILABLE,FAILED->BillingOperationState.FAILED;case AMBIGUOUS->BillingOperationState.AMBIGUOUS;case SUCCESS->throw new IllegalArgumentException();};
        SubscriptionStatus status=result==BillingResult.AMBIGUOUS?SubscriptionStatus.MANUAL_REVIEW:SubscriptionStatus.EXPIRED;
        Subscription ended=copy(old,status,old.periodStart(),old.periodEnd(),false,null,null,null,reason,System.currentTimeMillis());
        return updateOperation(operation.operationId(),state,reason).thenCompose(v->saveSubscription(ended)).thenCompose(v->reconcile(old.playerId()))
                .thenCompose(v->appendHistory(ended,"RENEWAL_FAILED",0,old.periodEnd(),old.periodEnd(),"operation="+operation.operationId()+";reason="+reason)).thenApply(v->reason);
    }

    private CompletableFuture<String> expire(Subscription old,String reason,boolean record){
        Subscription ended=copy(old,SubscriptionStatus.EXPIRED,old.periodStart(),old.periodEnd(),false,null,null,null,reason,System.currentTimeMillis());
        return saveSubscription(ended).thenCompose(v->reconcile(old.playerId())).thenCompose(v->record?appendHistory(ended,reason.equals("TERMS_CHANGED")?"TERMS_CHANGED":"EXPIRED",0,old.periodEnd(),old.periodEnd(),reason):CompletableFuture.completedFuture(null)).thenApply(v->reason);
    }

    private CompletableFuture<Void> appendHistory(Subscription s,String event,int amount,Long oldEnd,Long newEnd,String metadata){
        return CompletableFuture.runAsync(()->{try{history.append(s.playerId(),event,s.productId(),amount,oldEnd,newEnd,metadata,s.subscriptionId(),s.groupId(),s.productRevision(),s.billingProvider());}catch(Exception e){throw new CompletionException(e);}},db.executor());
    }
    private CompletableFuture<Boolean> insertOperation(BillingOperation op){return CompletableFuture.supplyAsync(()->{try{return operations.insert(op);}catch(Exception e){throw new CompletionException(e);}},db.executor());}
    private CompletableFuture<Void> updateOperation(String id,BillingOperationState state,String error){return CompletableFuture.runAsync(()->{try{operations.transition(id,state,error);}catch(Exception e){throw new CompletionException(e);}},db.executor());}
    private CompletableFuture<Void> saveSubscription(Subscription subscription){return CompletableFuture.runAsync(()->{try{subscriptions.save(subscription);}catch(Exception e){throw new CompletionException(e);}},db.executor());}

    private CompletableFuture<BillingResult> debit(UUID player,BillingProvider billing,int amount,String operationId){
        CompletableFuture<BillingResult> result=new CompletableFuture<>();
        billing.getBalance(player).whenComplete((balance,readError)->{
            if(readError!=null){result.complete(BillingResult.PROVIDER_UNAVAILABLE);return;}
            if(balance<amount){result.complete(BillingResult.INSUFFICIENT_FUNDS);return;}
            billing.debit(player,amount,operationId).whenComplete((debitResult,debitError)->result.complete(debitError==null?debitResult:BillingResult.AMBIGUOUS));
        });
        return result;
    }

    private <T> CompletableFuture<T> serialized(UUID player,SupplierWithFuture<T> work){
        CompletableFuture<T> resultGate=new CompletableFuture<>();
        CompletableFuture<Void> tail=queues.compute(player,(id,previous)->{
            CompletableFuture<Void> gate=previous==null?CompletableFuture.completedFuture(null):previous.handle((v,e)->null);
            return gate.thenCompose(v->{try{return work.get().handle((value,error)->{if(error!=null)resultGate.completeExceptionally(error);else resultGate.complete(value);return (Void)null;});}
                catch(Throwable error){resultGate.completeExceptionally(error);return CompletableFuture.completedFuture(null);}});
        });
        tail.whenComplete((v,e)->queues.remove(player,tail));
        return resultGate;
    }
    @FunctionalInterface private interface SupplierWithFuture<T>{CompletableFuture<T> get();}

    public CompletableFuture<Void> recoverOperations(){
        return CompletableFuture.supplyAsync(()->{try{return operations.findRecoverable();}catch(Exception e){throw new CompletionException(e);}},db.executor())
                .thenCompose(pending->CompletableFuture.allOf(pending.stream().map(op->{
                    if(op.state()==BillingOperationState.PREPARED)return updateOperation(op.operationId(),BillingOperationState.FAILED,"STARTUP_BEFORE_DEBIT");
                    if(op.state()==BillingOperationState.DEBITTING)return updateOperation(op.operationId(),BillingOperationState.AMBIGUOUS,"DEBIT_RESULT_UNKNOWN_NO_RETRY");
                    if(op.state()!=BillingOperationState.DEBITED&&op.state()!=BillingOperationState.SUBSCRIPTION_UPDATED&&op.state()!=BillingOperationState.ENTITLEMENT_PENDING)return CompletableFuture.completedFuture(null);
                    return get(op.playerId(),op.groupId()==null?"homes":op.groupId()).thenCompose(saved->{
                        String recoveredSubscriptionId=op.subscriptionId()!=null?op.subscriptionId():saved.filter(s->"RENEWAL".equals(op.operationType())).map(Subscription::subscriptionId).orElse("legacy-"+op.operationId());
                        if(saved.isPresent()&&saved.get().subscriptionId().equals(recoveredSubscriptionId)
                                &&(saved.get().activeAt(System.currentTimeMillis())||(saved.get().status()==SubscriptionStatus.PAID_PENDING_ENTITLEMENT&&saved.get().periodEnd()>System.currentTimeMillis())))
                            return reconcile(op.playerId()).thenCompose(v->ensureOperationHistory(op,saved)).thenCompose(v->updateOperation(op.operationId(),BillingOperationState.COMPLETED,null));
                        OperationSnapshot snapshot=parseOperationMetadata(op.metadata());
                        if(snapshot==null){
                            if("RENEWAL".equals(op.operationType())&&saved.isPresent()){
                                try{String[] range=op.metadata().split(":");long start=Long.parseLong(range[0]),end=Long.parseLong(range[1]);Subscription previous=saved.get();
                                    snapshot=new OperationSnapshot(start,end,previous.durationMillis(),true,previous.entitlementsSnapshot(),previous.termsSnapshot());
                                }catch(RuntimeException missingRange){return updateOperation(op.operationId(),BillingOperationState.ENTITLEMENT_PENDING,"RECOVERY_RENEWAL_SNAPSHOT_MISSING");}
                            }else if("legacy-v2".equals(op.productRevision())){
                                ProductDefinition legacy=catalog.products().get(op.productId());
                                if(legacy==null)return updateOperation(op.operationId(),BillingOperationState.ENTITLEMENT_PENDING,"RECOVERY_SNAPSHOT_MISSING");
                                long start=op.createdAt(),end;
                                try{end=Math.addExact(start,legacy.periodMillis());}catch(ArithmeticException invalid){return updateOperation(op.operationId(),BillingOperationState.ENTITLEMENT_PENDING,"RECOVERY_PERIOD_INVALID");}
                                snapshot=new OperationSnapshot(start,end,legacy.periodMillis(),legacy.autoRenewAllowed()&&legacy.autoRenewDefault(),EntitlementSnapshotCodec.encode(legacy.entitlements()),legacy.termsSnapshot());
                            }else return updateOperation(op.operationId(),BillingOperationState.ENTITLEMENT_PENDING,"RECOVERY_SNAPSHOT_MISSING");
                        }
                        OperationSnapshot accepted=snapshot;
                        Subscription reconstructed=new Subscription(recoveredSubscriptionId,op.playerId(),op.groupId(),op.productId(),op.productRevision(),op.billingProvider(),op.amount(),accepted.duration(),accepted.entitlements(),accepted.terms(),
                                SubscriptionStatus.PAID_PENDING_ENTITLEMENT,accepted.start(),accepted.end(),accepted.autoRenew(),null,null,null,termsVersion,null,op.createdAt(),System.currentTimeMillis());
                        return saveSubscription(reconstructed).thenCompose(v->reconcile(op.playerId())).thenCompose(v->ensureOperationHistory(op,Optional.of(reconstructed))).thenCompose(v->updateOperation(op.operationId(),BillingOperationState.COMPLETED,null));
                    });
                }).toArray(CompletableFuture[]::new)))
                .thenCompose(ignored->CompletableFuture.supplyAsync(()->{try{return operations.findCompletedWithMetadata();}catch(Exception e){throw new CompletionException(e);}},db.executor()))
                .thenCompose(completed->CompletableFuture.allOf(completed.stream().map(op->get(op.playerId(),op.groupId())
                        .thenCompose(saved->ensureOperationHistory(op,saved))).toArray(CompletableFuture[]::new)));
    }

    private CompletableFuture<Void> ensureOperationHistory(BillingOperation operation,Optional<Subscription> current){
        CompletableFuture<Boolean> exists=CompletableFuture.supplyAsync(()->{try{return history.hasOperation(operation.playerId(),operation.operationId());}catch(Exception e){throw new CompletionException(e);}},db.executor());
        return exists.thenCompose(found->{
            if(found)return CompletableFuture.completedFuture(null);
            if(current.isPresent()&&(operation.subscriptionId()==null||current.get().subscriptionId().equals(operation.subscriptionId())))
                return appendHistory(current.get(),operation.operationType(),operation.amount(),null,current.get().periodEnd(),operation.operationId());
            OperationSnapshot snapshot=parseOperationMetadata(operation.metadata());if(snapshot==null)return CompletableFuture.completedFuture(null);
            String subscriptionId=operation.subscriptionId()==null?"history-"+operation.operationId():operation.subscriptionId();
            Subscription snapshotRow=new Subscription(subscriptionId,operation.playerId(),operation.groupId(),operation.productId(),operation.productRevision(),operation.billingProvider(),operation.amount(),snapshot.duration(),snapshot.entitlements(),snapshot.terms(),
                    SubscriptionStatus.ACTIVE,snapshot.start(),snapshot.end(),snapshot.autoRenew(),null,null,null,termsVersion,null,operation.createdAt(),operation.updatedAt());
            return appendHistory(snapshotRow,operation.operationType(),operation.amount(),null,snapshot.end(),operation.operationId());
        });
    }

    private CompletableFuture<Subscription> activate(Subscription pending){return get(pending.playerId(),pending.groupId()).thenCompose(saved->saved.filter(s->s.subscriptionId().equals(pending.subscriptionId()))
            .map(CompletableFuture::completedFuture).orElseGet(()->CompletableFuture.failedFuture(new IllegalStateException("Subscription disappeared"))));}
    private CompletableFuture<Void> reconcileThenGet(UUID player){return reconcile(player);}

    private static Subscription copy(Subscription s,SubscriptionStatus status,long start,long end,boolean auto,String next,
                                     String nextRevision,Integer nextPrice,String failure,long updated){
        return new Subscription(s.subscriptionId(),s.playerId(),s.groupId(),s.productId(),s.productRevision(),s.billingProvider(),s.agreedPrice(),s.durationMillis(),s.entitlementsSnapshot(),s.termsSnapshot(),
                status,start,end,auto,next,nextRevision,nextPrice,s.termsVersion(),failure,s.createdAt(),updated);
    }
    private static String operationMetadata(long start,long end,long duration,boolean auto,String entitlements,String terms){
        Base64.Encoder encoder=Base64.getUrlEncoder().withoutPadding();
        return start+"|"+end+"|"+duration+"|"+auto+"|"+encoder.encodeToString(entitlements.getBytes(StandardCharsets.UTF_8))+"|"+encoder.encodeToString(terms.getBytes(StandardCharsets.UTF_8));
    }
    private static OperationSnapshot parseOperationMetadata(String metadata){
        try{String[] p=metadata.split("\\|",-1);Base64.Decoder d=Base64.getUrlDecoder();return new OperationSnapshot(Long.parseLong(p[0]),Long.parseLong(p[1]),Long.parseLong(p[2]),Boolean.parseBoolean(p[3]),new String(d.decode(p[4]),StandardCharsets.UTF_8),new String(d.decode(p[5]),StandardCharsets.UTF_8));}catch(RuntimeException invalid){return null;}
    }
    private record OperationSnapshot(long start,long end,long duration,boolean autoRenew,String entitlements,String terms){}

    private static ProductCatalog catalogFromPlans(Map<String,SubscriptionPlan> plans){
        Map<String,ProductDefinition> products=new LinkedHashMap<>();
        for(var plan:plans.values()){
            List<EntitlementDefinition> definitions=new ArrayList<>();
            if(plan.maxHomes()>0)definitions.add(new EntitlementDefinition("huskhomes-home-limit",Map.of("limit",Integer.toString(plan.maxHomes()))));
            if(plan.maxPublicHomes()>0)definitions.add(new EntitlementDefinition("huskhomes-public-home-limit",Map.of("limit",Integer.toString(plan.maxPublicHomes()))));
            products.put(plan.id(),new ProductDefinition(plan.id(),plan.enabled(),"homes",plan.id(),"CHEST",plan.id().hashCode(),List.of(),"votingplugin",plan.pricePoints(),plan.durationMillis(),true,false,definitions,"legacy-v2"));
        }
        return new ProductCatalog(products,List.of(),System.currentTimeMillis());
    }
}

package com.noasaba.subscription.service;

import com.noasaba.subscription.domain.*;
import com.noasaba.subscription.integration.EntitlementGateway;
import com.noasaba.subscription.integration.VotePointGateway;
import com.noasaba.subscription.storage.*;
import java.sql.SQLException;
import java.util.*;
import java.util.concurrent.*;

public final class SubscriptionService {
    private final Database db;
    private final SubscriptionRepository subscriptions;
    private final OperationRepository operations;
    private final HistoryRepository history;
    private final VotePointGateway votes;
    private final EntitlementGateway entitlements;
    private volatile Map<String, SubscriptionPlan> plans;
    private final int termsVersion;
    private final ConcurrentHashMap<UUID, CompletableFuture<Void>> queues = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<UUID, Object> voteLocks = new ConcurrentHashMap<>();

    public SubscriptionService(Database db, VotePointGateway votes, EntitlementGateway entitlements,
                               Map<String, SubscriptionPlan> plans, int termsVersion) {
        this.db=db; this.subscriptions=new SubscriptionRepository(db); this.operations=new OperationRepository(db);
        this.history=new HistoryRepository(db); this.votes=votes; this.entitlements=entitlements; this.plans=Map.copyOf(plans); this.termsVersion=termsVersion;
    }

    /** Replaces pricing/plan data without replacing the per-player operation queues. */
    public void updatePlans(Map<String, SubscriptionPlan> plans) {
        this.plans = Map.copyOf(plans);
    }

    public CompletableFuture<Optional<Subscription>> get(UUID player) {
        return CompletableFuture.supplyAsync(() -> { try { return subscriptions.find(player); } catch(SQLException e) { throw new CompletionException(e); } }, db.executor());
    }
    public CompletableFuture<List<Subscription>> getAll(){return CompletableFuture.supplyAsync(()->{try{return subscriptions.findAll();}catch(SQLException e){throw new CompletionException(e);}},db.executor());}
    public CompletableFuture<Integer> voteBalance(UUID player){return votes.balance(player);}

    /** Serializes every mutating operation for a player in this server process. */
    private <T> CompletableFuture<T> serialized(UUID id, SupplierWithFuture<T> action) {
        CompletableFuture<T> result = new CompletableFuture<>();
        CompletableFuture<Void> tail=queues.compute(id, (key, previous) -> {
            CompletableFuture<Void> gate = previous == null ? CompletableFuture.completedFuture(null) : previous.handle((v,e)->null);
            return gate.thenCompose(v -> {
                try { return action.get().handle((value,error) -> { if(error!=null) result.completeExceptionally(error); else result.complete(value); return (Void)null; }); }
                catch(Throwable error) { result.completeExceptionally(error); return CompletableFuture.completedFuture(null); }
            });
        });
        tail.whenComplete((v,e) -> queues.remove(id, tail));
        return result;
    }
    @FunctionalInterface private interface SupplierWithFuture<T> { CompletableFuture<T> get(); }

    public CompletableFuture<String> purchase(UUID player, String planId) {
        return serialized(player, () -> purchaseSerial(player, planId));
    }

    private CompletableFuture<String> purchaseSerial(UUID player, String planId) {
        SubscriptionPlan plan = plans.get(planId);
        if (plan == null || !plan.purchasable()) return CompletableFuture.completedFuture("設定価格が未設定のため購入できません");
        if (!votes.isAvailable()) return CompletableFuture.completedFuture("VotingPlugin連携が利用できないため購入できません");
        long now = System.currentTimeMillis();
        return get(player).thenCompose(existing -> {
            if (existing.filter(s -> s.status() == SubscriptionStatus.ACTIVE && s.periodEnd() > now).isPresent()) {
                Subscription s=existing.orElseThrow();
                if (planRank(planId) <= planRank(s.planId())) return CompletableFuture.completedFuture("現在と同等以上のプランが有効です");
                Subscription scheduled=new Subscription(player,s.planId(),s.status(),s.periodStart(),s.periodEnd(),s.autoRenew(),planId,s.agreedPrice(),s.termsVersion(),s.lastFailure(),s.createdAt(),System.currentTimeMillis());
                return saveSubscription(scheduled).thenCompose(v->appendHistory(player,"PLAN_CHANGE_SCHEDULED",planId,0,s.periodEnd(),s.periodEnd(),null)).thenApply(v->"次回更新プランを "+planId+" に予約しました（今回の徴収なし）");
            }
            String opId = UUID.randomUUID().toString();
            BillingOperation op = new BillingOperation(opId,player,"PURCHASE",planId,plan.pricePoints(),BillingOperationState.PREPARED,now,now,null,null);
            return CompletableFuture.supplyAsync(() -> { try { return operations.insert(op); } catch(SQLException e) { throw new CompletionException(e); } }, db.executor())
                .thenCompose(inserted -> {
                    if (!inserted) return CompletableFuture.completedFuture("操作ID重複のため中止しました");
                    return updateOperation(opId,BillingOperationState.DEBITTING,null)
                    .thenCompose(ignored -> debitLocked(player, plan.pricePoints(), opId)).thenCompose(debit -> {
                        if (debit == VotePointGateway.DebitResult.AMBIGUOUS) return updateOperation(opId,BillingOperationState.AMBIGUOUS,"DEBIT_RESULT_UNKNOWN").thenApply(v -> "決済結果を確認できないため保留しました。再購入しないでください");
                        if (debit == VotePointGateway.DebitResult.PROVIDER_UNAVAILABLE) return updateOperation(opId,BillingOperationState.FAILED,"PAYMENT_UNAVAILABLE").thenApply(v -> "決済サービスが利用できません");
                        if (debit == VotePointGateway.DebitResult.INSUFFICIENT_FUNDS) return updateOperation(opId,BillingOperationState.INSUFFICIENT_FUNDS,"INSUFFICIENT_FUNDS").thenApply(v -> "Vote Pointが不足しています。消費されていません");
                        if (debit == VotePointGateway.DebitResult.FAILED) return updateOperation(opId,BillingOperationState.FAILED,"PAYMENT_FAILED").thenApply(v -> "決済に失敗しました。Vote Pointを確認し、管理者へご連絡ください");
                        if (debit != VotePointGateway.DebitResult.DEBITED) return CompletableFuture.failedFuture(new IllegalStateException("Unexpected debit result"));
                        long end = now + plan.durationMillis();
                        Subscription s = new Subscription(player,planId,SubscriptionStatus.PAID_PENDING_ENTITLEMENT,now,end,false,null,plan.pricePoints(),termsVersion,null,now,System.currentTimeMillis());
                        return updateOperation(opId,BillingOperationState.DEBITED,null).thenCompose(v -> saveSubscription(s))
                        .thenCompose(v -> updateOperation(opId,BillingOperationState.SUBSCRIPTION_UPDATED,null))
                        .thenCompose(v -> {
                            return entitlements.apply(player,planId,end).handle((ok,error) -> error).thenCompose(error -> {
                                if (error != null) return updateOperation(opId,BillingOperationState.ENTITLEMENT_PENDING,"LUCKPERMS_UNAVAILABLE").thenApply(x -> "支払い済みです。権利反映を再試行します。operation="+opId);
                                Subscription active = new Subscription(player,planId,SubscriptionStatus.ACTIVE,now,end,false,null,plan.pricePoints(),termsVersion,null,now,System.currentTimeMillis());
                                return saveSubscription(active).thenCompose(x -> appendHistory(player,"PURCHASE",planId,plan.pricePoints(),null,end,opId))
                                    .thenCompose(x -> updateOperation(opId,BillingOperationState.COMPLETED,null)).thenApply(x -> "購入しました。期限="+end);
                            });
                        });
                    });
                });
        });
    }

    private int planRank(String id){return switch(id){case "home_2"->1;case "home_3"->2;case "home_plus"->3;default->0;};}

    public CompletableFuture<Boolean> canPurchase(UUID player,String planId){
        SubscriptionPlan plan=plans.get(planId);
        if(plan==null||!plan.purchasable()||!votes.isAvailable())return CompletableFuture.completedFuture(false);
        return get(player).thenApply(existing->existing.filter(s->s.status()==SubscriptionStatus.ACTIVE&&s.periodEnd()>System.currentTimeMillis())
                .map(s->planRank(planId)>planRank(s.planId())).orElse(true));
    }

    public boolean providerAvailable(){return votes.isAvailable();}

    public CompletableFuture<String> purchaseStatus(UUID player,String planId){
        SubscriptionPlan plan=plans.get(planId);
        if(plan==null||!plan.purchasable())return CompletableFuture.completedFuture("価格未設定");
        if(!votes.isAvailable())return CompletableFuture.completedFuture("provider unavailable");
        return get(player).thenApply(existing->existing.filter(s->s.status()==SubscriptionStatus.ACTIVE&&s.periodEnd()>System.currentTimeMillis())
                .filter(s->planRank(planId)<=planRank(s.planId())).map(s->"同等以上の契約が有効").orElse("購入できます"));
    }

    private CompletableFuture<String> renewSerial(Subscription expired) {
        String planId = expired.nextPlanId() == null ? expired.planId() : expired.nextPlanId();
        SubscriptionPlan plan = plans.get(planId);
        if (plan == null || !plan.purchasable()) return CompletableFuture.completedFuture("更新プランの価格が未設定です");
        String opId = UUID.randomUUID().toString();
        long now = System.currentTimeMillis();
        long start = Math.max(now, expired.periodEnd());
        long end = start + plan.durationMillis();
        BillingOperation op = new BillingOperation(opId, expired.playerId(), "RENEWAL", planId, plan.pricePoints(), BillingOperationState.PREPARED, now, now, null, start+":"+end);
        return CompletableFuture.supplyAsync(() -> { try { return operations.insert(op); } catch (SQLException e) { throw new CompletionException(e); } }, db.executor())
            .thenCompose(inserted -> {
                if (!inserted) return CompletableFuture.completedFuture("更新操作を開始できませんでした");
                return updateOperation(opId, BillingOperationState.DEBITTING, null)
                    .thenCompose(v -> debitLocked(expired.playerId(), plan.pricePoints(), opId))
                    .thenCompose(debit -> {
                        if (debit == VotePointGateway.DebitResult.INSUFFICIENT_FUNDS) return failRenewal(expired,opId,BillingOperationState.INSUFFICIENT_FUNDS,"INSUFFICIENT_FUNDS").thenApply(v -> "Vote Point不足のため更新できませんでした");
                        if (debit == VotePointGateway.DebitResult.PROVIDER_UNAVAILABLE) return failRenewal(expired,opId,BillingOperationState.FAILED,"PAYMENT_UNAVAILABLE").thenApply(v -> "決済サービスを利用できません");
                        if (debit == VotePointGateway.DebitResult.FAILED) return failRenewal(expired,opId,BillingOperationState.FAILED,"PAYMENT_FAILED").thenApply(v -> "更新決済に失敗しました");
                        if (debit == VotePointGateway.DebitResult.AMBIGUOUS) return failRenewal(expired,opId,BillingOperationState.AMBIGUOUS,"DEBIT_RESULT_UNKNOWN").thenApply(v -> "更新決済結果が不明です。二重購入しないでください");
                        if (debit != VotePointGateway.DebitResult.DEBITED) return CompletableFuture.failedFuture(new IllegalStateException("Unexpected debit result"));
                        Subscription pending = new Subscription(expired.playerId(), planId, SubscriptionStatus.PAID_PENDING_ENTITLEMENT, start, end, expired.autoRenew(), expired.nextPlanId(), plan.pricePoints(), expired.termsVersion(), null, expired.createdAt(), now);
                        return updateOperation(opId, BillingOperationState.DEBITED, null).thenCompose(v -> saveSubscription(pending))
                            .thenCompose(v -> updateOperation(opId, BillingOperationState.SUBSCRIPTION_UPDATED, null))
                            .thenCompose(v -> entitlements.apply(expired.playerId(), planId, end).thenCompose(x -> {
                                Subscription active = new Subscription(expired.playerId(), planId, SubscriptionStatus.ACTIVE, start, end, expired.autoRenew(), null, plan.pricePoints(), expired.termsVersion(), null, expired.createdAt(), System.currentTimeMillis());
                                return saveSubscription(active).thenCompose(y -> appendHistory(expired.playerId(), "RENEWAL", planId, plan.pricePoints(), expired.periodEnd(), end, opId)).thenCompose(y -> updateOperation(opId, BillingOperationState.COMPLETED, null));
                            }).handle((ignored,error) -> error).thenCompose(error -> error == null ? CompletableFuture.completedFuture("契約を更新しました") : updateOperation(opId, BillingOperationState.ENTITLEMENT_PENDING, "LUCKPERMS_UNAVAILABLE").thenApply(ignored -> "更新支払い済みです。権利反映を再試行します")));
                    });
            });
    }

    private CompletableFuture<Void> failRenewal(Subscription expired,String operationId,BillingOperationState operationState,String reason){
        Subscription ended=new Subscription(expired.playerId(),expired.planId(),
                reason.equals("DEBIT_RESULT_UNKNOWN")?SubscriptionStatus.MANUAL_REVIEW:SubscriptionStatus.EXPIRED,
                expired.periodStart(),expired.periodEnd(),false,null,expired.agreedPrice(),expired.termsVersion(),reason,
                expired.createdAt(),System.currentTimeMillis());
        return updateOperation(operationId,operationState,reason)
                .thenCompose(v->saveSubscription(ended))
                .thenCompose(v->appendHistory(expired.playerId(),"RENEWAL_FAILED",expired.nextPlanId()==null?expired.planId():expired.nextPlanId(),
                        0,expired.periodEnd(),expired.periodEnd(),"operation="+operationId+";reason="+reason))
                .thenCompose(v->entitlements.removeManaged(expired.playerId()));
    }

    private CompletableFuture<VotePointGateway.DebitResult> debitLocked(UUID player, int amount, String operationId) {
        Object lock = voteLocks.computeIfAbsent(player, ignored -> new Object());
        // The outer serialized queue prevents overlapping service operations per UUID.
        // This lock also protects the check/debit unit from other gateway callers in this JVM.
        return votes.balance(player).thenCompose(balance -> {
            synchronized (lock) {
                // Balance has been loaded on VotingPlugin's thread. Its debit method
                // repeats the insufficient-funds guard before persisting the new value.
                if (balance < amount) return CompletableFuture.completedFuture(VotePointGateway.DebitResult.INSUFFICIENT_FUNDS);
                return votes.debit(player, amount, operationId);
            }
        }).handle((result, error) -> {
                if (error == null) return result;
                Throwable cause = error instanceof CompletionException && error.getCause() != null ? error.getCause() : error;
                return cause instanceof com.noasaba.subscription.integration.VotingPluginVotePointGateway.ProviderUnavailableException
                    ? VotePointGateway.DebitResult.PROVIDER_UNAVAILABLE : VotePointGateway.DebitResult.AMBIGUOUS;
            });
    }

    public CompletableFuture<String> setAutoRenew(UUID player, boolean enabled) {
        return serialized(player, () -> get(player).thenCompose(o -> {
            if (o.isEmpty()) return CompletableFuture.completedFuture("契約がありません");
            Subscription s=o.get(); long now=System.currentTimeMillis();
            if(s.status()!=SubscriptionStatus.ACTIVE || s.periodEnd()<=now) return CompletableFuture.completedFuture("有効な契約期間中のみ変更できます");
            Subscription changed=new Subscription(player,s.planId(),s.status(),s.periodStart(),s.periodEnd(),enabled,s.nextPlanId(),s.agreedPrice(),s.termsVersion(),s.lastFailure(),s.createdAt(),now);
            return saveSubscription(changed).thenApply(v -> enabled ? "自動更新をONにしました" : "自動更新をOFFにしました。期限までは利用できます");
        }));
    }

    public CompletableFuture<String> schedulePlanChange(UUID player,String planId) {
        if(!plans.containsKey(planId)||!plans.get(planId).enabled()) return CompletableFuture.completedFuture("プランを利用できません");
        return serialized(player,()->get(player).thenCompose(o->{
            if(o.isEmpty()||o.get().status()!=SubscriptionStatus.ACTIVE||o.get().periodEnd()<=System.currentTimeMillis()) return CompletableFuture.completedFuture("有効な契約がありません");
            Subscription s=o.get();
            Subscription changed=new Subscription(player,s.planId(),s.status(),s.periodStart(),s.periodEnd(),s.autoRenew(),planId,s.agreedPrice(),s.termsVersion(),s.lastFailure(),s.createdAt(),System.currentTimeMillis());
            return saveSubscription(changed).thenCompose(v->appendHistory(player,"PLAN_CHANGE_SCHEDULED",planId,0,s.periodEnd(),s.periodEnd(),null)).thenApply(v->"次回更新プランを "+planId+" に予約しました（今回の徴収なし）");
        }));
    }

    public CompletableFuture<String> adminExtend(UUID player,int days,int maxPrepaidDays) {
        if(days<=0||days>maxPrepaidDays) return CompletableFuture.completedFuture("延長日数が設定上限外です");
        return serialized(player,()->get(player).thenCompose(o->{
            if(o.isEmpty()) return CompletableFuture.completedFuture("契約がありません");
            Subscription s=o.get(); long now=System.currentTimeMillis(); long base=Math.max(now,s.periodEnd()); long end=base+days*86_400_000L;
            if(end>now+(long)maxPrepaidDays*86_400_000L) return CompletableFuture.completedFuture("最大先払い期間を超えます");
            Subscription updated=new Subscription(player,s.planId(),SubscriptionStatus.ACTIVE,s.periodStart(),end,s.autoRenew(),s.nextPlanId(),s.agreedPrice(),s.termsVersion(),null,s.createdAt(),now);
            return saveSubscription(updated).thenCompose(v->entitlements.apply(player,s.planId(),end)).thenCompose(v->appendHistory(player,"ADMIN_EXTEND",s.planId(),0,s.periodEnd(),end,"days="+days)).thenApply(v->"契約を"+days+"日延長しました");
        }));
    }

    public CompletableFuture<String> adminExpire(UUID player) {
        return serialized(player,()->get(player).thenCompose(o->{
            if(o.isEmpty()) return CompletableFuture.completedFuture("契約がありません"); Subscription s=o.get(); long now=System.currentTimeMillis();
            Subscription expired=new Subscription(player,s.planId(),SubscriptionStatus.EXPIRED,s.periodStart(),s.periodEnd(),false,null,s.agreedPrice(),s.termsVersion(),"ADMIN_EXPIRED",s.createdAt(),now);
            return saveSubscription(expired).thenCompose(v->entitlements.removeManaged(player)).thenCompose(v->appendHistory(player,"ADMIN_EXPIRE",s.planId(),0,s.periodEnd(),s.periodEnd(),null)).thenApply(v->"契約を失効しました");
        }));
    }

    public CompletableFuture<Void> reconcile(UUID player) {
        return get(player).thenCompose(optional -> {
            if (optional.isEmpty()) return entitlements.removeManaged(player);
            Subscription s=optional.get(); long now=System.currentTimeMillis();
            if (s.status()==SubscriptionStatus.ACTIVE && s.periodEnd()>now) return entitlements.apply(player,s.planId(),s.periodEnd());
            if (s.status()==SubscriptionStatus.PAID_PENDING_ENTITLEMENT && s.periodEnd()>now) {
                return entitlements.apply(player,s.planId(),s.periodEnd()).thenCompose(v -> {
                    Subscription active=new Subscription(s.playerId(),s.planId(),SubscriptionStatus.ACTIVE,s.periodStart(),s.periodEnd(),s.autoRenew(),s.nextPlanId(),s.agreedPrice(),s.termsVersion(),null,s.createdAt(),System.currentTimeMillis());
                    return saveSubscription(active);
                });
            }
            return entitlements.removeManaged(player);
        });
    }

    public CompletableFuture<Void> processExpiries() {
        return CompletableFuture.supplyAsync(() -> { try{return subscriptions.findAll();}catch(SQLException e){throw new CompletionException(e);} },db.executor())
            .thenCompose(all -> CompletableFuture.allOf(all.stream().filter(s -> s.status()==SubscriptionStatus.ACTIVE && s.periodEnd()<=System.currentTimeMillis())
                .map(s -> serialized(s.playerId(),() -> s.autoRenew()?renewSerial(s):expireOrHold(s).thenApply(v->"expired")).thenAccept(v -> { })).toArray(CompletableFuture[]::new)));
    }

    public CompletableFuture<Void> recoverOperations() {
        return CompletableFuture.supplyAsync(()->{try{return operations.findRecoverable();}catch(SQLException e){throw new CompletionException(e);}},db.executor())
            .thenCompose(pending->CompletableFuture.allOf(pending.stream().map(op->{
                if(op.state()==BillingOperationState.PREPARED) return updateOperation(op.operationId(),BillingOperationState.FAILED,"STARTUP_BEFORE_DEBIT");
                if(op.state()==BillingOperationState.DEBITTING) return updateOperation(op.operationId(),BillingOperationState.AMBIGUOUS,"DEBIT_RESULT_UNKNOWN_NO_RETRY");
                if(op.state()==BillingOperationState.DEBITED || op.state()==BillingOperationState.SUBSCRIPTION_UPDATED || op.state()==BillingOperationState.ENTITLEMENT_PENDING) {
                    SubscriptionPlan plan=plans.get(op.planId()); if(plan==null)return updateOperation(op.operationId(),BillingOperationState.ENTITLEMENT_PENDING,"PLAN_MISSING");
                    return get(op.playerId()).thenCompose(current->{
                        if(current.isPresent() && current.get().status()==SubscriptionStatus.ACTIVE && current.get().periodEnd()>System.currentTimeMillis())
                            return reconcile(op.playerId()).thenCompose(v->updateOperation(op.operationId(),BillingOperationState.COMPLETED,null));
                        if(current.isPresent() && current.get().status()==SubscriptionStatus.PAID_PENDING_ENTITLEMENT && current.get().periodEnd()>System.currentTimeMillis())
                            return reconcile(op.playerId()).thenCompose(v->updateOperation(op.operationId(),BillingOperationState.COMPLETED,null));
                        long computedStart=op.createdAt(),computedEnd=computedStart+plan.durationMillis();
                        if("RENEWAL".equals(op.operationType())) {
                            try {String[] range=op.metadata().split(":");computedStart=Long.parseLong(range[0]);computedEnd=Long.parseLong(range[1]);}
                            catch(RuntimeException invalid){return updateOperation(op.operationId(),BillingOperationState.ENTITLEMENT_PENDING,"RENEWAL_PERIOD_MISSING");}
                        }
                        final long start=computedStart,end=computedEnd;
                        boolean autoRenew="RENEWAL".equals(op.operationType());
                        Subscription pendingSubscription=new Subscription(op.playerId(),op.planId(),SubscriptionStatus.PAID_PENDING_ENTITLEMENT,start,end,autoRenew,null,op.amount(),termsVersion,null,op.createdAt(),System.currentTimeMillis());
                        Long oldEnd="RENEWAL".equals(op.operationType())?start-plan.durationMillis():null;
                        return saveSubscription(pendingSubscription).thenCompose(v->reconcile(op.playerId())).thenCompose(v->appendHistory(op.playerId(),op.operationType(),op.planId(),op.amount(),oldEnd,end,op.operationId())).thenCompose(v->updateOperation(op.operationId(),BillingOperationState.COMPLETED,null));
                    });
                }
                return CompletableFuture.completedFuture(null);
            }).toArray(CompletableFuture[]::new)));
    }

    private CompletableFuture<Void> expireOrHold(Subscription s) {
        Subscription expired=new Subscription(s.playerId(),s.planId(),SubscriptionStatus.EXPIRED,s.periodStart(),s.periodEnd(),false,s.nextPlanId(),s.agreedPrice(),s.termsVersion(),null,s.createdAt(),System.currentTimeMillis());
        return saveSubscription(expired).thenCompose(v -> entitlements.removeManaged(s.playerId()))
            .thenCompose(v -> appendHistory(s.playerId(),"EXPIRED",s.planId(),0,s.periodEnd(),s.periodEnd(),null));
    }

    private CompletableFuture<Void> updateOperation(String id,BillingOperationState state,String error) {
        return CompletableFuture.runAsync(() -> { try { operations.transition(id,state,error); } catch(SQLException e) { throw new CompletionException(e); } },db.executor());
    }
    private CompletableFuture<Void> saveSubscription(Subscription s) { return CompletableFuture.runAsync(() -> { try { subscriptions.save(s); } catch(SQLException e) { throw new CompletionException(e); } },db.executor()); }
    private CompletableFuture<Void> appendHistory(UUID p,String e,String plan,int amount,Long oldEnd,Long newEnd,String metadata) { return CompletableFuture.runAsync(() -> { try { history.append(p,e,plan,amount,oldEnd,newEnd,metadata); } catch(SQLException ex) { throw new CompletionException(ex); } },db.executor()); }
}

package com.noasaba.subscription.service;

import com.noasaba.subscription.billing.BillingResult;
import com.noasaba.subscription.billing.ShopBillingProvider;
import com.noasaba.subscription.catalog.ItemStackCodec;
import com.noasaba.subscription.catalog.ShopCatalog;
import com.noasaba.subscription.catalog.ShopProduct;
import com.noasaba.subscription.domain.ShopOrder;
import com.noasaba.subscription.domain.ShopOrderEvent;
import com.noasaba.subscription.domain.ShopOrderState;
import com.noasaba.subscription.storage.Database;
import com.noasaba.subscription.storage.ShopOrderRepository;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.inventory.ItemStack;

import java.util.*;
import java.math.BigDecimal;
import java.util.concurrent.*;
import java.util.function.Function;

/** One-time goods checkout with a durable order ledger, separate from subscriptions. */
public final class ShopService implements AutoCloseable {
    private final Database db;
    private final ShopOrderRepository orders;
    private final SubscriptionService subscriptions;
    private final Map<String, ShopBillingProvider> billing;
    private final long providerTimeoutMillis;
    private final Function<ItemStack,String> itemEncoder;
    private final ExecutorService providerExecutor=Executors.newFixedThreadPool(2,r->{Thread t=new Thread(r,"NoasabaSubscription-ShopProvider");t.setDaemon(true);return t;});
    /** Orders reserved while the durable DELIVERY_PENDING -> DELIVERING CAS is in flight. */
    private final Set<UUID> deliveryMarkingInFlight = ConcurrentHashMap.newKeySet();
    /** Provider-owned debit requests that outlived this service's bounded wait. */
    private final ConcurrentHashMap<String,CompletableFuture<?>> inFlightDebits=new ConcurrentHashMap<>();
    private volatile ShopCatalog catalog = ShopCatalog.empty();

    public ShopService(Database db, SubscriptionService subscriptions, Map<String, ShopBillingProvider> billing) {
        this(db,subscriptions,billing,15_000L,ItemStackCodec::encode);
    }
    ShopService(Database db, SubscriptionService subscriptions, Map<String, ShopBillingProvider> billing,
                long providerTimeoutMillis, Function<ItemStack,String> itemEncoder) {
        if(providerTimeoutMillis<1)throw new IllegalArgumentException("providerTimeoutMillis must be positive");
        this.db=db; this.orders=new ShopOrderRepository(db); this.subscriptions=subscriptions; this.billing=Map.copyOf(billing);
        this.providerTimeoutMillis=providerTimeoutMillis;this.itemEncoder=Objects.requireNonNull(itemEncoder);
    }
    public ShopCatalog catalog() { return catalog; }
    public void updateCatalog(ShopCatalog catalog) { this.catalog=Objects.requireNonNull(catalog); }
    public ShopBillingProvider billingProvider(String id){return billing.get(id);}
    public CompletableFuture<BigDecimal> getBalance(UUID player,String providerId){
        ShopBillingProvider provider=billing.get(providerId);
        if(provider==null)return CompletableFuture.failedFuture(new IllegalStateException("Ark決済を利用できません"));
        return bounded(invokeProvider(()->provider.getBalance(player)));
    }
    public String formatAmount(String providerId,BigDecimal amount){
        if("votingplugin".equals(providerId))return amount.stripTrailingZeros().toPlainString()+" legacy Vote Points";
        ShopBillingProvider provider=billing.get(providerId);
        return provider==null?amount.stripTrailingZeros().toPlainString()+" "+providerId:provider.formatAmount(amount);
    }

    public CompletableFuture<ShopOrder> purchase(UUID player, String productId, String revision) {
        ShopProduct product = catalog.products().get(productId);
        if (product == null || (revision != null && !revision.equals(product.revision())))
            return CompletableFuture.failedFuture(new IllegalStateException("商品内容が変更されました。最新の商品を確認してください"));
        ShopBillingProvider provider = billing.get(product.billingProvider());
        if (provider == null) return CompletableFuture.failedFuture(new IllegalStateException("Ark決済を利用できません"));
        final String snapshot;
        try { snapshot=itemEncoder.apply(product.item()); }
        catch (RuntimeException invalid) { return CompletableFuture.failedFuture(invalid); }
        return subscriptions.executeSerialized(player, () -> subscriptions.hasUnresolvedPayment(player).thenCompose(blocked->blocked
                ?CompletableFuture.failedFuture(new IllegalStateException("An earlier subscription or shop payment is unresolved; no new payment was started"))
                :invokeProvider(()->provider.canAccept(product.price()))
                    .thenCompose(available->available?purchaseSerial(player,product,provider,snapshot)
                            :CompletableFuture.failedFuture(new IllegalStateException("Ark決済または価格が利用できません")))));
    }

    private CompletableFuture<ShopOrder> purchaseSerial(UUID player, ShopProduct product, ShopBillingProvider provider, String snapshot) {
        long now=System.currentTimeMillis(); String id=UUID.randomUUID().toString();
        ShopOrder prepared=new ShopOrder(id,player,product.id(),product.revision(),product.billingProvider(),product.price(),ShopOrderState.PREPARED,snapshot,now,now,null);
        return db(() -> orders.insert(prepared)).thenCompose(inserted -> {
            if (!inserted) return CompletableFuture.failedFuture(new IllegalStateException("注文IDを保存できませんでした"));
            return transition(id,Set.of(ShopOrderState.PREPARED),ShopOrderState.DEBITTING,null).thenCompose(v -> debit(provider,player,product.price(),id)).thenCompose(result -> {
                if (result == BillingResult.SUCCESS)
                    return transition(id,Set.of(ShopOrderState.DEBITTING),ShopOrderState.DELIVERY_PENDING,null).thenCompose(v->get(id));
                ShopOrderState state=switch(result){case INSUFFICIENT_FUNDS->ShopOrderState.INSUFFICIENT_FUNDS;case PROVIDER_UNAVAILABLE,FAILED->ShopOrderState.FAILED;case AMBIGUOUS->ShopOrderState.AMBIGUOUS;case SUCCESS->throw new IllegalStateException();};
                String reason=result.name();
                return transition(id,Set.of(ShopOrderState.DEBITTING),state,reason).thenCompose(v->get(id)).thenCompose(order->CompletableFuture.failedFuture(new ShopPaymentException(order,result)));
            });
        });
    }

    private CompletableFuture<BillingResult> debit(ShopBillingProvider provider, UUID player, BigDecimal amount, String orderId) {
        final CompletableFuture<BigDecimal> balanceRequest=invokeProvider(()->provider.getBalance(player));
        return bounded(balanceRequest).handle((balance,error)-> {
            if (error != null || balance == null) return CompletableFuture.completedFuture(BillingResult.PROVIDER_UNAVAILABLE);
            if (balance.compareTo(amount) < 0) return CompletableFuture.completedFuture(BillingResult.INSUFFICIENT_FUNDS);
            final CompletableFuture<BillingResult> debitRequest=invokeProvider(()->provider.debit(player,amount,orderId));
            inFlightDebits.put(orderId,debitRequest);
            debitRequest.whenComplete((ignored,debitError)->inFlightDebits.remove(orderId,debitRequest));
            // Timeouts bound our wait only. They do not cancel a provider operation that may
            // already have changed the balance; a late result is ignored and never retried.
            return bounded(debitRequest).handle((result,debitError)->debitError!=null||result==null?BillingResult.AMBIGUOUS:result);
        }).thenCompose(f->f);
    }
    private <T> CompletableFuture<T> invokeProvider(java.util.function.Supplier<CompletableFuture<T>> action){
        return CompletableFuture.supplyAsync(()->{
            CompletableFuture<T> request=action.get();
            if(request==null)throw new CompletionException(new IllegalStateException("Billing provider returned no request"));
            return request;
        },providerExecutor).thenCompose(Function.identity());
    }
    private <T> CompletableFuture<T> bounded(CompletableFuture<T> providerFuture) {
        // Apply timeout to a dependent future so timeout does not cancel or complete the
        // provider-owned future. The original action can still finish after we mark it ambiguous.
        return providerFuture.thenApply(Function.identity()).orTimeout(providerTimeoutMillis,TimeUnit.MILLISECONDS);
    }
    public CompletableFuture<ShopOrder> get(String id) { return db(()->orders.find(id).orElseThrow(()->new IllegalArgumentException("注文がありません"))); }
    public CompletableFuture<List<ShopOrderEvent>> events(String id) { return db(()->orders.eventsFor(id)); }
    public CompletableFuture<List<ShopOrder>> history(UUID player) { return db(()->orders.forPlayer(player)); }
    public CompletableFuture<List<ShopOrder>> pendingDeliveries(UUID player) { return db(()->orders.pendingDeliveries(player)); }
    public boolean beginDelivery(ShopOrder order) {
        return order.state()==ShopOrderState.DELIVERY_PENDING && deliveryMarkingInFlight.add(UUID.fromString(order.orderId()));
    }
    public void cancelDeliveryAttempt(String id) { deliveryMarkingInFlight.remove(UUID.fromString(id)); }
    public ItemStack item(ShopOrder order) throws InvalidConfigurationException { return ItemStackCodec.decode(order.itemSnapshot()); }
    public CompletableFuture<Void> completeDelivery(String id) { return transition(id,Set.of(ShopOrderState.DELIVERING),ShopOrderState.COMPLETED,null); }
    public CompletableFuture<Void> markDelivering(String id) {
        return transition(id,Set.of(ShopOrderState.DELIVERY_PENDING),ShopOrderState.DELIVERING,null)
                .whenComplete((ignored,error)->deliveryMarkingInFlight.remove(UUID.fromString(id)));
    }
    public CompletableFuture<Void> deferDelivery(String id) { return transition(id,Set.of(ShopOrderState.DELIVERING),ShopOrderState.DELIVERY_PENDING,"INVENTORY_FULL"); }
    public CompletableFuture<Void> manualReview(String id,String reason) {
        return transition(id,Set.of(ShopOrderState.PREPARED,ShopOrderState.DEBITTING,ShopOrderState.DELIVERY_PENDING,
                ShopOrderState.DELIVERING),ShopOrderState.MANUAL_REVIEW,reason);
    }
    public CompletableFuture<ShopOrder> resolveManual(String id,String outcome,UUID actorId,String actorName,String evidence) {
        String normalized=outcome.toLowerCase(Locale.ROOT);
        if(!Set.of("not-charged","charged-delivered","charged-undelivered").contains(normalized))
            return CompletableFuture.failedFuture(new IllegalArgumentException("Use not-charged, charged-delivered, or charged-undelivered"));
        String auditEvidence=normalizeResolutionEvidence(evidence);
        if(auditEvidence==null)return CompletableFuture.failedFuture(new IllegalArgumentException("Resolution evidence is required (1-512 characters)"));
        CompletableFuture<?> providerRequest=inFlightDebits.get(id);
        if(providerRequest!=null&&!providerRequest.isDone())
            return CompletableFuture.failedFuture(new IllegalStateException("Provider debit request is still running; wait for it to settle before resolving this order"));
        return CompletableFuture.runAsync(()->{try{orders.resolveManual(id,normalized,actorId,actorName,auditEvidence);}catch(Exception e){throw new CompletionException(e);}},db.executor()).thenApply(v->{
                    if(normalized.equals("charged-undelivered"))deliveryMarkingInFlight.remove(UUID.fromString(id));
                    return null;
                }).thenCompose(v->get(id));
    }
    private static String normalizeResolutionEvidence(String raw){
        if(raw==null)return null;
        String normalized=raw.strip().replaceAll("[\\p{Cntrl}]", " ").replaceAll("\\s+", " ");
        return normalized.isBlank()||normalized.length()>512?null:normalized;
    }

    /** Never replays an item grant after a restart: delivery may have reached the player's inventory before a crash. */
    public CompletableFuture<Void> recover() {
        return db(orders::pendingRecovery).thenCompose(pending -> CompletableFuture.allOf(pending.stream().map(order -> {
            if(order.state()==ShopOrderState.DELIVERY_PENDING)return CompletableFuture.completedFuture(null);
            ShopOrderState state=order.state()==ShopOrderState.PREPARED?ShopOrderState.FAILED:ShopOrderState.MANUAL_REVIEW;
            String reason=order.state()==ShopOrderState.PREPARED?"STARTUP_BEFORE_DEBIT":"RESTART_DURING_EXTERNAL_SIDE_EFFECT_CHECK_PROVIDER_AND_INVENTORY";
            return transition(order.orderId(),Set.of(order.state()),state,reason);
        }).toArray(CompletableFuture[]::new)));
    }
    private CompletableFuture<Void> transition(String id,Set<ShopOrderState> expected,ShopOrderState state,String error) {
        return transition(id,expected,state,error,null,"SYSTEM","STATE_TRANSITION");
    }
    private CompletableFuture<Void> transition(String id,Set<ShopOrderState> expected,ShopOrderState state,String reason,
                                              UUID actorId,String actorName,String eventType) {
        return CompletableFuture.runAsync(()->{try{orders.transition(id,expected,state,reason,actorId,actorName,eventType);}catch(Exception e){throw new CompletionException(e);}},db.executor());
    }
    private <T> CompletableFuture<T> db(Callable<T> work) { return CompletableFuture.supplyAsync(()->{try{return work.call();}catch(Exception e){throw new CompletionException(e);}},db.executor()); }
    @Override public void close(){providerExecutor.shutdownNow();}
    public static final class ShopPaymentException extends RuntimeException {
        private final ShopOrder order;
        private final BillingResult result;
        ShopPaymentException(ShopOrder order,BillingResult result){super(result.name());this.order=order;this.result=result;}
        public ShopOrder order(){return order;} public BillingResult result(){return result;}
    }
}

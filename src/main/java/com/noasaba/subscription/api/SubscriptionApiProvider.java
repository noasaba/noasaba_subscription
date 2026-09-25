package com.noasaba.subscription.api;

import com.noasaba.subscription.catalog.EntitlementSnapshotCodec;
import com.noasaba.subscription.catalog.ProductDefinition;
import com.noasaba.subscription.domain.Subscription;
import com.noasaba.subscription.domain.SubscriptionStatus;
import com.noasaba.subscription.entitlement.EntitlementRegistry;
import com.noasaba.subscription.service.SubscriptionService;
import java.util.*;
import java.util.concurrent.CompletableFuture;

/** ServicesManager implementation; consumers only see immutable API DTOs. */
public final class SubscriptionApiProvider implements SubscriptionApi {
    private final SubscriptionService service;
    private final EntitlementRegistry entitlementRegistry=EntitlementRegistry.builtIns();
    public SubscriptionApiProvider(SubscriptionService service) { this.service=service; }
    @Override public CompletableFuture<Optional<SubscriptionView>> getSubscription(UUID id) {
        return service.get(id).thenApply(o -> o.map(SubscriptionApiProvider::view));
    }
    @Override public CompletableFuture<List<SubscriptionView>> getSubscriptions(UUID id) {
        return service.getSubscriptions(id).thenApply(rows->rows.stream().map(SubscriptionApiProvider::view).toList());
    }
    @Override public CompletableFuture<Optional<SubscriptionView>> getSubscription(UUID id,String group) {
        return service.get(id,group).thenApply(o->o.map(SubscriptionApiProvider::view));
    }
    @Override public CompletableFuture<Boolean> isSubscribed(UUID id,String productId) {
        return service.getSubscriptions(id).thenApply(rows->rows.stream().anyMatch(s->s.productId().equals(productId)&&s.status()==SubscriptionStatus.ACTIVE&&s.activeAt(System.currentTimeMillis())));
    }
    @Override public CompletableFuture<Optional<String>> getActiveProduct(UUID id,String group) {
        return service.get(id,group).thenApply(o->o.filter(s->s.status()==SubscriptionStatus.ACTIVE&&s.activeAt(System.currentTimeMillis())).map(Subscription::productId));
    }
    @Override public CompletableFuture<Optional<Long>> getExpiry(UUID id,String group) { return getSubscription(id,group).thenApply(o->o.map(SubscriptionView::expiryEpochMillis)); }
    @Override public CompletableFuture<List<ProductView>> getProducts() { return CompletableFuture.completedFuture(service.catalog().orderedEnabled().stream().map(this::product).toList()); }
    @Override public CompletableFuture<Optional<ProductView>> getProduct(String id) { return CompletableFuture.completedFuture(service.catalog().find(id).map(this::product)); }
    @Override public CompletableFuture<List<EntitlementView>> getEntitlements(UUID id) {
        return service.getSubscriptions(id).thenApply(rows->rows.stream().filter(s->s.status()==SubscriptionStatus.ACTIVE&&s.activeAt(System.currentTimeMillis()))
                .flatMap(s->EntitlementSnapshotCodec.decode(s.entitlementsSnapshot()).stream().map(e->new EntitlementView(e.type(),e.values(),entitlementRegistry.require(e.type()).describe(e)))).toList());
    }
    @Override public CompletableFuture<Boolean> isActive(UUID id) { return service.getSubscriptions(id).thenApply(rows->rows.stream().anyMatch(s->s.status()==SubscriptionStatus.ACTIVE&&s.activeAt(System.currentTimeMillis()))); }
    @Override public CompletableFuture<Optional<String>> getPlan(UUID id) { return service.get(id).thenApply(o->o.map(Subscription::productId)); }
    @Override public CompletableFuture<Optional<Long>> getExpiry(UUID id) { return service.get(id).thenApply(o->o.map(Subscription::periodEnd)); }
    private ProductView product(ProductDefinition p){return new ProductView(p.id(),p.groupId(),p.revision(),p.enabled(),p.displayName(),p.material(),p.order(),p.description(),p.billingProvider(),p.price(),p.periodMillis(),p.autoRenewAllowed(),p.autoRenewDefault(),EntitlementSnapshotCodec.decode(EntitlementSnapshotCodec.encode(p.entitlements())).stream().map(e->new EntitlementView(e.type(),e.values(),entitlementRegistry.require(e.type()).describe(e))).toList());}
    private static SubscriptionView view(Subscription s){return new SubscriptionView(s.playerId(),s.subscriptionId(),s.groupId(),s.productId(),s.productRevision(),s.status().name(),s.periodStart(),s.periodEnd(),s.autoRenew(),s.nextProductId(),s.billingProvider(),s.agreedPrice(),s.durationMillis());}
}

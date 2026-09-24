package com.noasaba.subscription.api;

import com.noasaba.subscription.service.SubscriptionService;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

public final class SubscriptionApiProvider implements SubscriptionApi {
    private final SubscriptionService service;
    public SubscriptionApiProvider(SubscriptionService service) { this.service=service; }
    @Override public CompletableFuture<Optional<SubscriptionView>> getSubscription(UUID id) {
        return service.get(id).thenApply(o -> o.map(s -> new SubscriptionView(s.playerId(),s.planId(),s.status().name(),s.periodEnd(),s.autoRenew(),s.nextPlanId())));
    }
    @Override public CompletableFuture<Boolean> isActive(UUID id) { return getSubscription(id).thenApply(o -> o.filter(s -> "ACTIVE".equals(s.status()) && System.currentTimeMillis()<s.expiryEpochMillis()).isPresent()); }
    @Override public CompletableFuture<Optional<String>> getPlan(UUID id) { return getSubscription(id).thenApply(o -> o.map(SubscriptionView::planId)); }
    @Override public CompletableFuture<Optional<Long>> getExpiry(UUID id) { return getSubscription(id).thenApply(o -> o.map(SubscriptionView::expiryEpochMillis)); }
}

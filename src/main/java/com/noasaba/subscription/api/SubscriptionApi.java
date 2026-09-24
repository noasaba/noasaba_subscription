package com.noasaba.subscription.api;

import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

public interface SubscriptionApi {
    CompletableFuture<Optional<SubscriptionView>> getSubscription(UUID playerId);
    CompletableFuture<Boolean> isActive(UUID playerId);
    CompletableFuture<Optional<String>> getPlan(UUID playerId);
    CompletableFuture<Optional<Long>> getExpiry(UUID playerId);
}

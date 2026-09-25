package com.noasaba.subscription.api;

import java.util.Optional;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

public interface SubscriptionApi {
    CompletableFuture<Optional<SubscriptionView>> getSubscription(UUID playerId);
    CompletableFuture<List<SubscriptionView>> getSubscriptions(UUID playerId);
    CompletableFuture<Optional<SubscriptionView>> getSubscription(UUID playerId,String groupId);
    CompletableFuture<Boolean> isSubscribed(UUID playerId,String productId);
    CompletableFuture<Optional<String>> getActiveProduct(UUID playerId,String groupId);
    CompletableFuture<Optional<Long>> getExpiry(UUID playerId,String groupId);
    CompletableFuture<List<ProductView>> getProducts();
    CompletableFuture<Optional<ProductView>> getProduct(String productId);
    CompletableFuture<List<EntitlementView>> getEntitlements(UUID playerId);
    CompletableFuture<Boolean> isActive(UUID playerId);
    CompletableFuture<Optional<String>> getPlan(UUID playerId);
    CompletableFuture<Optional<Long>> getExpiry(UUID playerId);
}

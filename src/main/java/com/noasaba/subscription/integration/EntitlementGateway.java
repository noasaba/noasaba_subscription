package com.noasaba.subscription.integration;

import java.util.UUID;
import java.util.concurrent.CompletableFuture;

public interface EntitlementGateway {
    CompletableFuture<Void> apply(UUID player, String planId, long expiryMillis);
    CompletableFuture<Void> removeManaged(UUID player);
}

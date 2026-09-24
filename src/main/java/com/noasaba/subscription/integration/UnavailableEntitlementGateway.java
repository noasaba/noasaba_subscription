package com.noasaba.subscription.integration;

import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/** Keeps read-only/status functions available when LuckPerms is absent. */
public final class UnavailableEntitlementGateway implements EntitlementGateway {
    @Override public CompletableFuture<Void> apply(UUID player, String planId, long expiryMillis) { return CompletableFuture.failedFuture(new IllegalStateException("LuckPerms unavailable")); }
    @Override public CompletableFuture<Void> removeManaged(UUID player) { return CompletableFuture.failedFuture(new IllegalStateException("LuckPerms unavailable")); }
}

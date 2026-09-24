package com.noasaba.subscription.integration;

import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/** Used when the optional provider cannot be acquired at runtime. */
public final class UnavailableVotePointGateway implements VotePointGateway {
    @Override public CompletableFuture<Integer> balance(UUID playerId) { return CompletableFuture.failedFuture(new IllegalStateException("VotingPlugin unavailable")); }
    @Override public CompletableFuture<DebitResult> debit(UUID playerId, int amount, String operationId) { return CompletableFuture.completedFuture(DebitResult.PROVIDER_UNAVAILABLE); }
    @Override public CompletableFuture<Integer> credit(UUID playerId, int amount) { return CompletableFuture.failedFuture(new IllegalStateException("VotingPlugin unavailable")); }
    @Override public boolean isAvailable() { return false; }
}

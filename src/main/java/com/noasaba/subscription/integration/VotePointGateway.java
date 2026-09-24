package com.noasaba.subscription.integration;

import java.util.UUID;
import java.util.concurrent.CompletableFuture;

public interface VotePointGateway {
    CompletableFuture<Integer> balance(UUID playerId);
    CompletableFuture<DebitResult> debit(UUID playerId, int amount, String operationId);
    CompletableFuture<Integer> credit(UUID playerId, int amount);
    boolean isAvailable();

    enum DebitResult { DEBITED, INSUFFICIENT_FUNDS, PROVIDER_UNAVAILABLE, FAILED, AMBIGUOUS }
}

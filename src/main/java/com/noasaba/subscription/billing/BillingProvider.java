package com.noasaba.subscription.billing;

import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/** Replaceable payment boundary; provider internals stay outside SubscriptionService. */
public interface BillingProvider {
    String id();
    boolean isAvailable();
    CompletableFuture<Integer> getBalance(UUID playerId);
    CompletableFuture<BillingResult> debit(UUID playerId,int amount,String operationId);
    default CompletableFuture<Integer> credit(UUID playerId,int amount){return CompletableFuture.failedFuture(new UnsupportedOperationException("Credit is not supported"));}
    default String formatAmount(int amount){return amount+" "+id();}
}

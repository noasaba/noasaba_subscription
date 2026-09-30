package com.noasaba.subscription.billing;

import java.math.BigDecimal;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/** Currency boundary for one-time shop orders. Account storage remains owned by the provider. */
public interface ShopBillingProvider {
    String id();
    boolean isAvailable();
    boolean supportsAmount(BigDecimal amount);
    CompletableFuture<BigDecimal> getBalance(UUID playerId);
    CompletableFuture<BillingResult> debit(UUID playerId, BigDecimal amount, String orderId);
    String formatAmount(BigDecimal amount);

    /** Asynchronous admission hook for providers whose service lookup has thread constraints. */
    default CompletableFuture<Boolean> canAccept(BigDecimal amount){
        try{return CompletableFuture.completedFuture(isAvailable()&&supportsAmount(amount));}
        catch(RuntimeException failure){return CompletableFuture.failedFuture(failure);}
    }
}

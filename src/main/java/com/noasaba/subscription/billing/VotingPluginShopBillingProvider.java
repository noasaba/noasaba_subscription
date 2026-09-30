package com.noasaba.subscription.billing;

import java.math.BigDecimal;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/** Adapts integer Vote Points to the decimal-capable shop payment boundary without rounding. */
public final class VotingPluginShopBillingProvider implements ShopBillingProvider {
    private final BillingProvider delegate;

    public VotingPluginShopBillingProvider(BillingProvider delegate) {
        this.delegate=java.util.Objects.requireNonNull(delegate);
    }

    @Override public String id(){return "votingplugin";}
    @Override public boolean isAvailable(){return delegate.isAvailable();}
    @Override public boolean supportsAmount(BigDecimal amount){
        if(amount==null||amount.signum()<=0)return false;
        try{return amount.intValueExact()>0;}catch(ArithmeticException invalid){return false;}
    }
    @Override public CompletableFuture<BigDecimal> getBalance(UUID playerId){
        return delegate.getBalance(playerId).thenApply(BigDecimal::valueOf);
    }
    @Override public CompletableFuture<BillingResult> debit(UUID playerId,BigDecimal amount,String orderId){
        if(!supportsAmount(amount))return CompletableFuture.completedFuture(BillingResult.FAILED);
        return delegate.debit(playerId,amount.intValueExact(),orderId);
    }
    @Override public String formatAmount(BigDecimal amount){
        return amount.stripTrailingZeros().toPlainString()+(amount.compareTo(BigDecimal.ONE)==0?" Vote Point":" Vote Points");
    }
}

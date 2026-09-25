package com.noasaba.subscription.billing;

import com.noasaba.subscription.integration.VotePointGateway;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/** Adapts the pinned VotingPlugin 7.1.1 gateway to the provider-neutral billing contract. */
public final class VotingPluginBillingProvider implements BillingProvider {
    private final VotePointGateway gateway;
    public VotingPluginBillingProvider(VotePointGateway gateway){this.gateway=gateway;}
    @Override public String id(){return "votingplugin";}
    @Override public boolean isAvailable(){return gateway.isAvailable();}
    @Override public CompletableFuture<Integer> getBalance(UUID playerId){return gateway.balance(playerId);}
    @Override public CompletableFuture<BillingResult> debit(UUID playerId,int amount,String operationId){
        return gateway.debit(playerId,amount,operationId).thenApply(result->switch(result){
            case DEBITED->BillingResult.SUCCESS;
            case INSUFFICIENT_FUNDS->BillingResult.INSUFFICIENT_FUNDS;
            case PROVIDER_UNAVAILABLE->BillingResult.PROVIDER_UNAVAILABLE;
            case FAILED->BillingResult.FAILED;
            case AMBIGUOUS->BillingResult.AMBIGUOUS;
        });
    }
    @Override public CompletableFuture<Integer> credit(UUID playerId,int amount){return gateway.credit(playerId,amount);}
    @Override public String formatAmount(int amount){return amount+" Vote Point"+(amount==1?"":"s");}
}

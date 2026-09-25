package com.noasaba.subscription.api;

import java.util.UUID;

public record SubscriptionView(UUID playerId,String subscriptionId,String groupId,String productId,
                              String productRevision,String status,long periodStartEpochMillis,
                              long expiryEpochMillis,boolean autoRenew,String nextProductId,
                              String billingProvider,int agreedPrice,long durationMillis) {
    /** Compatibility accessor retained for 0.3.x consumers. */
    public String planId(){return productId;}
    public String nextPlanId(){return nextProductId;}
}

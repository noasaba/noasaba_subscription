package com.noasaba.subscription.domain;

import java.nio.charset.StandardCharsets;
import java.util.UUID;

/** Persisted group subscription with immutable accepted billing and entitlement terms. */
public record Subscription(String subscriptionId, UUID playerId, String groupId, String productId,
                           String productRevision, String billingProvider, int agreedPrice,
                           long durationMillis, String entitlementsSnapshot, String termsSnapshot,
                           SubscriptionStatus status, long periodStart, long periodEnd, boolean autoRenew,
                           String nextProductId, String nextProductRevision, Integer nextPrice,
                           int termsVersion, String lastFailure,
                           long createdAt, long updatedAt) {
    public Subscription {
        entitlementsSnapshot = entitlementsSnapshot == null ? "" : entitlementsSnapshot;
        termsSnapshot = termsSnapshot == null ? "" : termsSnapshot;
    }

    /** Source compatibility for the 0.3.x single Home-group domain. */
    public Subscription(UUID playerId, String planId, SubscriptionStatus status,
                        long periodStart, long periodEnd, boolean autoRenew,
                        String nextPlanId, int agreedPrice, int termsVersion,
                        String lastFailure, long createdAt, long updatedAt) {
        this(stableId(playerId), playerId, "homes", planId, "legacy-v2", "votingplugin", agreedPrice,
                Math.max(0, periodEnd - periodStart), "", "legacy", status, periodStart, periodEnd,
                autoRenew, nextPlanId, null, null, termsVersion, lastFailure, createdAt, updatedAt);
    }

    public String planId() { return productId; }
    public String nextPlanId() { return nextProductId; }
    public boolean activeAt(long now) { return status == SubscriptionStatus.ACTIVE && now < periodEnd; }

    private static String stableId(UUID playerId) {
        return UUID.nameUUIDFromBytes((playerId + ":homes").getBytes(StandardCharsets.UTF_8)).toString();
    }
}

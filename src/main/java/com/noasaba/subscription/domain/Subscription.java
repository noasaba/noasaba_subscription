package com.noasaba.subscription.domain;

import java.util.UUID;

public record Subscription(UUID playerId, String planId, SubscriptionStatus status,
                           long periodStart, long periodEnd, boolean autoRenew,
                           String nextPlanId, int agreedPrice, int termsVersion,
                           String lastFailure, long createdAt, long updatedAt) {
    public boolean activeAt(long now) { return status == SubscriptionStatus.ACTIVE && now < periodEnd; }
}

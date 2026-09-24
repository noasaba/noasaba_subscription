package com.noasaba.subscription.api;

import java.util.UUID;

public record SubscriptionView(UUID playerId, String planId, String status, long expiryEpochMillis, boolean autoRenew, String nextPlanId) { }

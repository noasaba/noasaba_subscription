package com.noasaba.subscription.domain;

public record SubscriptionPlan(String id, boolean enabled, int durationDays, int pricePoints,
                               int maxHomes, int maxPublicHomes) {
    public long durationMillis() { return durationDays * 86_400_000L; }
    public boolean purchasable() { return enabled && durationDays > 0 && pricePoints > 0; }
}

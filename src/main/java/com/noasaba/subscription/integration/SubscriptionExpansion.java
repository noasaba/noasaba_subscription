package com.noasaba.subscription.integration;

import com.noasaba.subscription.SubscriptionPlugin;
import com.noasaba.subscription.domain.Subscription;
import me.clip.placeholderapi.expansion.PlaceholderExpansion;
import org.bukkit.OfflinePlayer;

import java.time.Duration;

public final class SubscriptionExpansion extends PlaceholderExpansion {
    private final SubscriptionPlugin plugin;

    public SubscriptionExpansion(SubscriptionPlugin plugin) { this.plugin = plugin; }
    @Override public String getIdentifier() { return "noasaba_subscription"; }
    @Override public String getAuthor() { return "nanosize"; }
    @Override public String getVersion() { return plugin.getDescription().getVersion(); }
    @Override public boolean persist() { return true; }

    @Override public String onRequest(OfflinePlayer player, String params) {
        if (player == null || player.getUniqueId() == null) return "";
        var optional = plugin.cachedView(player.getUniqueId());
        if (optional == null) { plugin.refreshPlaceholderView(player.getUniqueId()); return ""; }
        Subscription s = optional.orElse(null);
        if (s == null) return switch (params.toLowerCase()) {
            case "plan" -> "none";
            case "status" -> "none";
            case "expiry", "remaining", "auto_renew", "next_plan" -> "";
            default -> null;
        };
        long remainingMillis = Math.max(0, s.periodEnd() - System.currentTimeMillis());
        return switch (params.toLowerCase()) {
            case "plan" -> s.planId();
            case "status" -> s.status().name().toLowerCase();
            case "expiry" -> Long.toString(s.periodEnd());
            case "remaining" -> Long.toString(Duration.ofMillis(remainingMillis).toDays());
            case "auto_renew" -> Boolean.toString(s.autoRenew());
            case "next_plan" -> s.nextPlanId() == null ? "" : s.nextPlanId();
            default -> null;
        };
    }
}

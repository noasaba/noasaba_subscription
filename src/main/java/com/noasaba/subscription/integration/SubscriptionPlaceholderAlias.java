package com.noasaba.subscription.integration;

import com.noasaba.subscription.SubscriptionPlugin;
import me.clip.placeholderapi.expansion.PlaceholderExpansion;
import org.bukkit.OfflinePlayer;

/** PAPI 2.12.3 splits a placeholder at the first underscore, so this alias routes the documented forms. */
public final class SubscriptionPlaceholderAlias extends PlaceholderExpansion {
    private final SubscriptionPlugin plugin;
    private final SubscriptionExpansion delegate;

    public SubscriptionPlaceholderAlias(SubscriptionPlugin plugin, SubscriptionExpansion delegate) {
        this.plugin=plugin; this.delegate=delegate;
    }

    @Override public String getIdentifier() { return "noasaba"; }
    @Override public String getAuthor() { return "nanosize"; }
    @Override public String getVersion() { return plugin.getDescription().getVersion(); }
    @Override public boolean persist() { return true; }

    @Override public String onRequest(OfflinePlayer player, String params) {
        String forwarded=forwardedParameter(params);
        return forwarded==null?null:delegate.onRequest(player,forwarded);
    }

    public static String forwardedParameter(String params) {
        if(params==null || !params.regionMatches(true,0,"subscription_",0,"subscription_".length())) return null;
        return params.substring("subscription_".length());
    }
}

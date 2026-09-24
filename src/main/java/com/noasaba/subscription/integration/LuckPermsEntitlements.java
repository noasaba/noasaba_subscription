package com.noasaba.subscription.integration;

import net.luckperms.api.LuckPerms;
import net.luckperms.api.node.types.InheritanceNode;
import net.luckperms.api.model.user.User;

import java.time.Instant;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

public final class LuckPermsEntitlements implements EntitlementGateway {
    private static final Set<String> GROUPS = Set.of("noasaba_subscription_home_2", "noasaba_subscription_home_3", "noasaba_subscription_home_plus");
    private final LuckPerms luckPerms;
    public LuckPermsEntitlements(LuckPerms luckPerms) { this.luckPerms=luckPerms; }

    @Override public CompletableFuture<Void> apply(UUID player, String planId, long expiryMillis) {
        String target = groupFor(planId);
        if (target == null) return CompletableFuture.failedFuture(new IllegalArgumentException("Unknown plan: " + planId));
        return luckPerms.getUserManager().loadUser(player).thenCompose(user -> {
            user.data().clear(node -> GROUPS.stream().anyMatch(group -> node.getKey().equals("group." + group)));
            user.data().add(InheritanceNode.builder(target).expiry(Instant.ofEpochMilli(expiryMillis)).build());
            return luckPerms.getUserManager().saveUser(user).thenApply(ignored -> null);
        });
    }

    @Override public CompletableFuture<Void> removeManaged(UUID player) {
        return luckPerms.getUserManager().loadUser(player).thenCompose(user -> {
            user.data().clear(node -> GROUPS.stream().anyMatch(group -> node.getKey().equals("group." + group)));
            return luckPerms.getUserManager().saveUser(user).thenApply(ignored -> null);
        });
    }

    private String groupFor(String plan) {
        return switch (plan) {
            case "home_2" -> "noasaba_subscription_home_2";
            case "home_3" -> "noasaba_subscription_home_3";
            case "home_plus" -> "noasaba_subscription_home_plus";
            default -> null;
        };
    }
}

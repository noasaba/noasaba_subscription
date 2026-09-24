package com.noasaba.subscription.integration;

import net.luckperms.api.LuckPerms;
import net.luckperms.api.node.types.PermissionNode;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

public final class LuckPermsGroupSetup {
    private static final Map<String, String[]> GROUP_PERMISSIONS = Map.of(
        "noasaba_subscription_home_2", new String[]{"huskhomes.max_homes.2"},
        "noasaba_subscription_home_3", new String[]{"huskhomes.max_homes.3"},
        "noasaba_subscription_home_plus", new String[]{"huskhomes.max_homes.3", "huskhomes.max_public_homes.1", "huskhomes.command.edithome.privacy"}
    );
    private LuckPermsGroupSetup() { }
    public static CompletableFuture<Void> install(LuckPerms api) {
        CompletableFuture<Void> chain=CompletableFuture.completedFuture(null);
        for (var entry : GROUP_PERMISSIONS.entrySet()) {
            chain=chain.thenCompose(ignored -> api.getGroupManager().modifyGroup(entry.getKey(), group -> {
                // Own only the managed HuskHomes nodes; preserve all other group data.
                group.data().clear(node -> (node.getKey().equals("huskhomes.max_homes.2")
                        || node.getKey().equals("huskhomes.max_homes.3")
                        || node.getKey().equals("huskhomes.max_public_homes.1")
                        || node.getKey().equals("huskhomes.command.edithome.privacy"))
                        && node.getValue() && !node.hasExpiry());
                for (String permission : entry.getValue()) group.data().add(PermissionNode.builder(permission).build());
            }));
        }
        return chain;
    }
}

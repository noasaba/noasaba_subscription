package com.noasaba.subscription.integration;

import com.bencodez.votingplugin.VotingPluginMain;
import com.bencodez.votingplugin.VotingPluginHooks;
import com.bencodez.votingplugin.user.VotingPluginUser;
import org.bukkit.Bukkit;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Function;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

/** Calls VotingPlugin's synchronous data API on the Bukkit thread. */
public final class VotingPluginVotePointGateway implements VotePointGateway {
    private final JavaPlugin owner;
    private volatile VotingPluginMain provider;
    private final ConcurrentMap<UUID, Object> userLocks = new ConcurrentHashMap<>();

    public VotingPluginVotePointGateway(JavaPlugin owner, Plugin plugin) {
        this.owner = owner;
        if (plugin instanceof VotingPluginMain voting && plugin.isEnabled()) this.provider = voting;
    }

    @Override public boolean isAvailable() {
        VotingPluginMain current = provider;
        return current != null && current.isEnabled();
    }

    @Override public CompletableFuture<Integer> balance(UUID playerId) {
        return withUser(playerId, user -> { synchronized (userLocks.computeIfAbsent(playerId, ignored -> new Object())) { return user.getPoints(); } });
    }

    @Override public CompletableFuture<DebitResult> debit(UUID playerId, int amount, String operationId) {
        if (amount <= 0) return CompletableFuture.completedFuture(DebitResult.FAILED);
        return withUser(playerId, user -> {
            synchronized (userLocks.computeIfAbsent(playerId, ignored -> new Object())) {
                int current = user.getPoints();
                if (current < amount) return DebitResult.INSUFFICIENT_FUNDS;
                // VotingPlugin 7.1.1 does not make this read/modify/write atomic.
                // This JVM lock serializes this adapter's get/check/remove sequence.
                try {
                    boolean removed = user.removePoints(amount);
                    return removed ? DebitResult.DEBITED : DebitResult.INSUFFICIENT_FUNDS;
                } catch (Throwable error) {
                    return DebitResult.AMBIGUOUS;
                }
            }
        });
    }

    @Override public CompletableFuture<Integer> credit(UUID playerId, int amount) {
        if (amount < 0) return CompletableFuture.failedFuture(new IllegalArgumentException("amount must be non-negative"));
        return withUser(playerId, user -> { synchronized (userLocks.computeIfAbsent(playerId, ignored -> new Object())) { return user.addPoints(amount); } });
    }

    private <T> CompletableFuture<T> withUser(UUID id, Function<VotingPluginUser, T> action) {
        CompletableFuture<T> result = new CompletableFuture<>();
        Runnable task = () -> {
            try {
                VotingPluginMain current = provider;
                if (current == null || !current.isEnabled()) {
                    Plugin found = Bukkit.getPluginManager().getPlugin("VotingPlugin");
                    if (!(found instanceof VotingPluginMain voting) || !found.isEnabled())
                        throw new ProviderUnavailableException();
                    provider = current = voting;
                }
                VotingPluginUser user = VotingPluginHooks.getInstance().getUserManager().getVotingPluginUser(id);
                if (user == null) throw new IllegalStateException("VotingPlugin returned no user for " + id);
                result.complete(action.apply(user));
            } catch (Throwable error) {
                result.completeExceptionally(error);
            }
        };
        if (Bukkit.isPrimaryThread()) task.run();
        else {
            try { Bukkit.getScheduler().runTask(owner, task); }
            catch (RuntimeException error) { result.completeExceptionally(error); }
        }
        return result;
    }

    public static final class ProviderUnavailableException extends RuntimeException {
        public ProviderUnavailableException() { super("VotingPlugin is unavailable"); }
    }
}

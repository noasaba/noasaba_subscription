package com.noasaba.subscription.billing;

import java.math.BigDecimal;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/** Whole-unit subscription adapter over the same Vault Economy used by the item shop. */
public final class VaultSubscriptionBillingProvider implements BillingProvider {
    private final VaultShopBillingProvider vault;

    public VaultSubscriptionBillingProvider(org.bukkit.plugin.Plugin plugin) {
        this.vault = new VaultShopBillingProvider(plugin);
    }

    @Override public String id() { return "vault"; }
    @Override public boolean isAvailable() { return vault.isAvailable(); }

    @Override public CompletableFuture<Integer> getBalance(UUID playerId) {
        return vault.getBalance(playerId).thenApply(balance -> {
            return wholeUnits(balance);
        });
    }

    @Override public CompletableFuture<BillingResult> debit(UUID playerId, int amount, String operationId) {
        if (amount <= 0) return CompletableFuture.completedFuture(BillingResult.FAILED);
        return vault.debit(playerId, BigDecimal.valueOf(amount), operationId);
    }

    @Override public String formatAmount(int amount) {
        return vault.formatAmount(BigDecimal.valueOf(amount));
    }

    static int wholeUnits(BigDecimal balance) {
        if (balance == null) throw new IllegalStateException("Vault Economy returned no balance");
        try {
            return balance.setScale(0, java.math.RoundingMode.DOWN).intValueExact();
        } catch (ArithmeticException outOfRange) {
            throw new IllegalStateException("Vault balance is outside supported subscription range", outOfRange);
        }
    }
}

package com.noasaba.subscription.billing;

import org.bukkit.OfflinePlayer;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.RegisteredServiceProvider;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.math.BigDecimal;
import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;

/**
 * Vault Economy adapter for one-time shop orders.
 *
 * <p>VaultAPI is intentionally resolved from the installed Vault plugin at runtime, so this
 * class does not bundle or require VaultAPI. It only uses registered Economy services and never
 * asks an Economy provider to create an account.</p>
 */
public final class VaultShopBillingProvider implements ShopBillingProvider {
    private static final String ECONOMY_API = "net.milkbowl.vault.economy.Economy";

    private final Plugin plugin;

    public VaultShopBillingProvider(Plugin plugin) {
        this.plugin = Objects.requireNonNull(plugin, "plugin");
    }

    @Override
    public String id() {
        return "vault";
    }

    @Override
    public boolean isAvailable() {
        return resolveEconomy() != null;
    }

    @Override
    public boolean supportsAmount(BigDecimal amount) {
        EconomyHandle economy = resolveEconomy();
        return economy != null && supportsAmount(amount, economy.fractionalDigits());
    }

    @Override
    public CompletableFuture<BigDecimal> getBalance(UUID playerId) {
        if (playerId == null) {
            return failed(new IllegalArgumentException("playerId must not be null"));
        }
        return onMain(() -> {
            EconomyHandle economy = resolveEconomy();
            if (economy == null) {
                throw new IllegalStateException("Vault Economy provider is unavailable");
            }
            OfflinePlayer player = plugin.getServer().getOfflinePlayer(playerId);
            if (!economy.hasAccount(player)) {
                throw new IllegalStateException("Economy account does not exist; no account was created");
            }
            return balanceFrom(economy.balance(player));
        });
    }

    @Override
    public CompletableFuture<BillingResult> debit(UUID playerId, BigDecimal amount, String orderId) {
        if (playerId == null || orderId == null || orderId.isBlank()) {
            return CompletableFuture.completedFuture(BillingResult.FAILED);
        }
        return onMain(() -> {
            EconomyHandle economy = resolveEconomy();
            if (economy == null) {
                return BillingResult.PROVIDER_UNAVAILABLE;
            }
            if (!supportsAmount(amount, economy.fractionalDigits())) {
                return BillingResult.FAILED;
            }

            OfflinePlayer player = plugin.getServer().getOfflinePlayer(playerId);
            // Vault's withdraw API may be implemented differently by each economy provider.
            // Never invoke it for a UUID that has no pre-existing account.
            if (!economy.hasAccount(player)) {
                return BillingResult.PROVIDER_UNAVAILABLE;
            }

            // Vault has no operation-id/idempotency API. The caller persists orderId and must
            // leave any exception or unsuccessful response in its manual-review path.
            return economy.withdraw(player, exactDouble(amount));
        });
    }

    @Override
    public CompletableFuture<Boolean> canAccept(BigDecimal amount) {
        return onMain(() -> isAvailable() && supportsAmount(amount));
    }

    private <T> CompletableFuture<T> onMain(Supplier<T> action) {
        CompletableFuture<T> result = new CompletableFuture<>();
        Runnable run = () -> {
            try { result.complete(action.get()); }
            catch (Throwable failure) { result.completeExceptionally(failure); }
        };
        try {
            if (plugin.getServer().isPrimaryThread()) run.run();
            else plugin.getServer().getScheduler().runTask(plugin, run);
        } catch (RuntimeException failure) {
            // A provider may have completed the withdrawal before throwing. Preserve uncertainty;
            // callers persist this as AMBIGUOUS and must not retry the debit automatically.
            result.completeExceptionally(failure);
        }
        return result;
    }

    @Override
    public String formatAmount(BigDecimal amount) {
        Objects.requireNonNull(amount, "amount");
        DecimalFormat formatter = new DecimalFormat("#,##0.######", DecimalFormatSymbols.getInstance(Locale.US));
        formatter.setGroupingUsed(true);
        formatter.setMaximumFractionDigits(6);
        formatter.setMinimumFractionDigits(0);
        return formatter.format(amount) + " ark";
    }

    static boolean supportsAmount(BigDecimal amount, int fractionalDigits) {
        if (amount == null || amount.signum() <= 0 || fractionalDigits < -1) {
            return false;
        }
        int maximumScale = fractionalDigits == -1 ? 6 : fractionalDigits;
        BigDecimal normalized = amount.stripTrailingZeros();
        int actualScale = Math.max(0, normalized.scale());
        if (actualScale > maximumScale) {
            return false;
        }
        try {
            return BigDecimal.valueOf(exactDouble(normalized)).compareTo(normalized) == 0;
        } catch (IllegalArgumentException invalidDouble) {
            return false;
        }
    }

    static BigDecimal balanceFrom(Object result) {
        if (!(result instanceof Number number)) {
            throw new IllegalStateException("Vault Economy returned no balance");
        }
        double balance = number.doubleValue();
        if (!Double.isFinite(balance)) {
            throw new IllegalStateException("Vault Economy returned a non-finite balance");
        }
        return BigDecimal.valueOf(balance);
    }

    static BillingResult resultFromResponse(Object response) {
        if (response == null) {
            return BillingResult.AMBIGUOUS;
        }
        Object successful = invoke(response, "transactionSuccess");
        return Boolean.TRUE.equals(successful) ? BillingResult.SUCCESS : BillingResult.AMBIGUOUS;
    }

    private EconomyHandle resolveEconomy() {
        Plugin vaultPlugin = plugin.getServer().getPluginManager().getPlugin("Vault");
        if (vaultPlugin == null || !vaultPlugin.isEnabled()) {
            return null;
        }

        final Class<?> economyApi;
        try {
            economyApi = Class.forName(ECONOMY_API, false, vaultPlugin.getClass().getClassLoader());
        } catch (ClassNotFoundException | LinkageError unavailable) {
            return null;
        }

        RegisteredServiceProvider<?> registration = getRegistration(economyApi);
        if (registration == null || registration.getProvider() == null) {
            return null;
        }
        Object provider = registration.getProvider();
        Object enabled = invoke(economyApi, provider, "isEnabled");
        return Boolean.TRUE.equals(enabled) ? new EconomyHandle(economyApi, provider) : null;
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private RegisteredServiceProvider<?> getRegistration(Class<?> economyApi) {
        return plugin.getServer().getServicesManager().getRegistration((Class) economyApi);
    }

    private static boolean supportsAmount(BigDecimal amount, EconomyHandle economy) {
        return amount != null && supportsAmount(amount, economy.fractionalDigits());
    }

    private static double exactDouble(BigDecimal amount) {
        double value = amount.doubleValue();
        if (!Double.isFinite(value) || BigDecimal.valueOf(value).compareTo(amount.stripTrailingZeros()) != 0) {
            throw new IllegalArgumentException("amount cannot be represented exactly by Vault's double API");
        }
        return value;
    }

    private static Object invoke(Object target, String method) {
        return invoke(target.getClass(), target, method);
    }

    private static Object invoke(Class<?> api, Object target, String method) {
        try {
            return api.getMethod(method).invoke(target);
        } catch (InvocationTargetException failure) {
            throw providerFailure(method, failure.getCause());
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException("Vault Economy API method unavailable: " + method, failure);
        }
    }

    private static Object invoke(Class<?> api, Object target, String method, Class<?>[] parameterTypes,
                                 Object... arguments) {
        try {
            Method apiMethod = api.getMethod(method, parameterTypes);
            return apiMethod.invoke(target, arguments);
        } catch (InvocationTargetException failure) {
            throw providerFailure(method, failure.getCause());
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException("Vault Economy API method unavailable: " + method, failure);
        }
    }

    private static IllegalStateException providerFailure(String method, Throwable cause) {
        if (cause instanceof Error error) {
            throw error;
        }
        return new IllegalStateException("Vault Economy provider threw from " + method, cause);
    }

    private static <T> CompletableFuture<T> failed(Throwable failure) {
        return CompletableFuture.failedFuture(failure);
    }

    private record EconomyHandle(Class<?> api, Object provider) {
        private boolean hasAccount(OfflinePlayer player) {
            return Boolean.TRUE.equals(invoke(api, provider, "hasAccount",
                    new Class<?>[]{OfflinePlayer.class}, player));
        }

        private double balance(OfflinePlayer player) {
            Object value = invoke(api, provider, "getBalance", new Class<?>[]{OfflinePlayer.class}, player);
            if (!(value instanceof Number number)) {
                throw new IllegalStateException("Vault Economy returned no balance");
            }
            return number.doubleValue();
        }

        private BillingResult withdraw(OfflinePlayer player, double amount) {
            Object response = invoke(api, provider, "withdrawPlayer",
                    new Class<?>[]{OfflinePlayer.class, double.class}, player, amount);
            return response == null ? BillingResult.AMBIGUOUS : resultFromResponse(response);
        }

        private int fractionalDigits() {
            Object value = invoke(api, provider, "fractionalDigits");
            if (!(value instanceof Number number)) {
                throw new IllegalStateException("Vault Economy returned no fractional digit count");
            }
            return number.intValue();
        }

        private String format(double amount) {
            Object value = invoke(api, provider, "format", new Class<?>[]{double.class}, amount);
            if (!(value instanceof String formatted)) {
                throw new IllegalStateException("Vault Economy returned no formatted amount");
            }
            return formatted;
        }
    }
}

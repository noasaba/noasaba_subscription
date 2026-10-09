package com.noasaba.e2e;

import com.noasaba.subscription.SubscriptionPlugin;
import com.noasaba.subscription.catalog.EntitlementSnapshotCodec;
import com.noasaba.subscription.catalog.ProductDefinition;
import com.noasaba.subscription.domain.Subscription;
import com.noasaba.subscription.catalog.ShopProduct;
import com.noasaba.subscription.domain.ShopOrderState;
import com.mojang.brigadier.StringReader;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.item.ItemArgument;
import net.minecraft.commands.arguments.item.ItemInput;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.OfflinePlayer;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.craftbukkit.CraftServer;
import org.bukkit.craftbukkit.inventory.CraftItemStack;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.inventory.meta.PotionMeta;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.potion.PotionType;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.bukkit.plugin.java.JavaPlugin;
import net.luckperms.api.LuckPerms;
import net.luckperms.api.LuckPermsProvider;
import net.luckperms.api.model.group.Group;
import net.luckperms.api.node.types.PermissionNode;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.IOException;
import java.lang.reflect.Proxy;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.zip.GZIPInputStream;

/** Test-only Paper STAGING probe. Never install this plugin on production. */
public final class CommandPotionE2E extends JavaPlugin {
    private static final String ITEM_ARGUMENT = "minecraft:potion[minecraft:potion_contents={potion:\"minecraft:awkward\",custom_color:2730925,custom_effects:[{id:\"minecraft:haste\",amplifier:2,duration:1200,ambient:false,show_particles:true,show_icon:true},{id:\"minecraft:speed\",amplifier:1,duration:600,ambient:true,show_particles:false,show_icon:true}]},minecraft:custom_name='{\"text\":\"Command Tonic\"}',minecraft:custom_data={noasaba_probe:{marker:\"opaque-preserve\",number:42}}]";
    private static final double ARK_EPSILON = 0.000001;
    private UUID buyer;
    private UUID homeBuyer;
    private String productId;
    private double priceArk;
    private String homeProductId;
    private File phaseFile;
    private File expectedBytesFile;
    private File backupDirectory;
    private SubscriptionPlugin subscription;
    private Object arkEconomy;
    private Method economyBalance;
    private Method economyDeposit;
    private byte[] expectedPaperBytes;
    private final AtomicBoolean saveDataCalled = new AtomicBoolean();
    private final AtomicInteger inventoryInsertions = new AtomicInteger();
    private final AtomicReference<ItemStack> deliveredItem = new AtomicReference<>();

    @Override public void onEnable() {
        getDataFolder().mkdirs();
        phaseFile = new File(getDataFolder(), "phase.txt");
        expectedBytesFile = new File(getDataFolder(), "expected-item.nbt.gz.base64");
        backupDirectory = new File(getDataFolder(), "catalog-backup");
        try {
            saveDefaultConfig();
            resolveTestSettings();
            Bukkit.getScheduler().runTaskLater(this, this::startPhase, 40L);
        } catch (Throwable error) {
            fail("configuration", error);
        }
    }

    private void resolveTestSettings() {
        String configuredUuid = getConfig().getString("buyer-uuid", "").strip();
        if (configuredUuid.isEmpty()) {
            buyer = UUID.randomUUID();
            getConfig().set("buyer-uuid", buyer.toString());
            saveConfig();
        } else {
            buyer = UUID.fromString(configuredUuid);
        }
        String configuredHomeUuid = getConfig().getString("home-buyer-uuid", "").strip();
        if (configuredHomeUuid.isEmpty()) {
            homeBuyer = UUID.randomUUID();
            getConfig().set("home-buyer-uuid", homeBuyer.toString());
            saveConfig();
        } else {
            homeBuyer = UUID.fromString(configuredHomeUuid);
        }
        productId = getConfig().getString("product-id", "command_potion_e2e");
        if (productId == null || !productId.matches("[a-z0-9_-]{1,64}"))
            throw new IllegalArgumentException("product-id must match [a-z0-9_-]{1,64}");
        priceArk = getConfig().getDouble("price-ark", 3.0);
        if (!Double.isFinite(priceArk) || priceArk <= 0) throw new IllegalArgumentException("price-ark must be positive");
        homeProductId = getConfig().getString("home-product-id", "home_3").strip();
        if (homeProductId.isEmpty()) throw new IllegalArgumentException("home-product-id is required");
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private void resolveArkEconomy() throws Exception {
        Plugin vault = Bukkit.getPluginManager().getPlugin("Vault");
        if (vault == null || !vault.isEnabled()) throw new IllegalStateException("Vault is unavailable");
        Class<?> economyType = Class.forName("net.milkbowl.vault.economy.Economy", true, vault.getClass().getClassLoader());
        RegisteredServiceProvider<?> registration = Bukkit.getServicesManager().getRegistration((Class) economyType);
        if (registration == null || registration.getProvider() == null)
            throw new IllegalStateException("Vault has no registered Ark Economy provider");
        arkEconomy = registration.getProvider();
        economyBalance = economyType.getMethod("getBalance", OfflinePlayer.class);
        economyDeposit = economyType.getMethod("depositPlayer", OfflinePlayer.class, double.class);
    }

    private double arkBalance(UUID playerId) throws Exception {
        if (arkEconomy == null || economyBalance == null) throw new IllegalStateException("Vault Ark Economy is not initialized");
        Object value = economyBalance.invoke(arkEconomy, Bukkit.getOfflinePlayer(playerId));
        if (!(value instanceof Number number) || !Double.isFinite(number.doubleValue()))
            throw new IllegalStateException("Vault returned an invalid Ark balance: " + value);
        return number.doubleValue();
    }

    private void depositArk(UUID playerId, double amount) throws Exception {
        if (arkEconomy == null || economyDeposit == null) throw new IllegalStateException("Vault Ark Economy is not initialized");
        Object response = economyDeposit.invoke(arkEconomy, Bukkit.getOfflinePlayer(playerId), amount);
        if (response == null) throw new IllegalStateException("Vault returned no response to the Ark deposit");
        Object success = response.getClass().getMethod("transactionSuccess").invoke(response);
        if (!Boolean.TRUE.equals(success)) throw new IllegalStateException("Vault Ark deposit failed: " + response);
    }

    private static void assertArkDelta(double before, double after, double expected, String label) {
        assertArkBalance(before - expected, after, label);
    }

    private static void assertArkBalance(double expected, double actual, String label) {
        if (Math.abs(expected - actual) > ARK_EPSILON)
            throw new IllegalStateException(label + " mismatch; expected=" + expected + ", actual=" + actual);
    }

    private void startPhase() {
        try {
            Plugin raw = Bukkit.getPluginManager().getPlugin("NoasabaSubscription");
            if (!(raw instanceof SubscriptionPlugin plugin)) throw new IllegalStateException("NoasabaSubscription API is unavailable");
            resolveArkEconomy();
            subscription = plugin;
            String[] phase = readPhase();
            if (phase.length == 0) {
                createPurchaseAndDeliver();
            } else if (phase[0].equals("PASS_FIRST_ARK")) {
                verifyAfterRestart(phase);
            } else if (phase[0].equals("PASS_RESTART_ARK")) {
                verifyPlaceholdersAfterRestart(phase);
            } else if (phase[0].equals("PASS_PAPI_ARK")) {
                getLogger().info("PASS_PAPI_ARK already recorded; probe will not create another order or credit Ark.");
                Bukkit.getPluginManager().disablePlugin(this);
            } else {
                throw new IllegalStateException("Safe stop at phase " + phase[0]
                        + "; no automatic credit or purchase retry. Inspect this test UUID/order before preparing another run.");
            }
        } catch (Throwable error) {
            fail("phase", error);
        }
    }

    private void createPurchaseAndDeliver() throws Exception {
        File pluginData = subscription.getDataFolder();
        backupOriginalFile(new File(pluginData, "shop.yml"), new File(backupDirectory, "shop.yml"));
        backupOriginalFile(new File(pluginData, "shop-items.yml"), new File(backupDirectory, "shop-items.yml"));

        ItemStack item = parseVanillaGiveItemArgument(ITEM_ARGUMENT);
        if (item.getType() != Material.POTION) throw new IllegalStateException("parser returned " + item.getType());
        expectedPaperBytes = serializeAsBytes(item);
        writeBase64(expectedBytesFile.toPath(), expectedPaperBytes);
        verifyCommandCreatedPotion(item, expectedPaperBytes);

        // Use the real plugin capture entry point while keeping the Player proxy isolated to this test.
        subscription.captureShopItem(fakePlayer(item, false), productId, true);
        configureTemporaryProduct(pluginData);
        if (!subscription.reloadShopCatalog()) throw new IllegalStateException("temporary catalog reload failed");
        ShopProduct product = subscription.shopService().catalog().products().get(productId);
        if (product == null) throw new IllegalStateException("captured command potion did not load as a product");
        assertBytes(expectedPaperBytes, serializeAsBytes(product.item()), "capture and catalog reload");

        // Durable fail-closed marker is written before any currency API call. A restarted RUNNING probe never retries.
        writePhase("RUNNING");
        fundAndPurchase(product);
    }

    private void fundAndPurchase(ShopProduct product) {
        try {
            double initialBalance = arkBalance(buyer);
            double fundingAmount = Math.max(10.0, product.price().doubleValue() + 1.0);
            depositArk(buyer, fundingAmount);
            double fundedBalance = arkBalance(buyer);
            assertArkBalance(initialBalance + fundingAmount, fundedBalance, "item buyer Ark funding");
            if (fundedBalance + ARK_EPSILON < product.price().doubleValue())
                throw new IllegalStateException("funded Ark balance is below the configured product price");

            subscription.shopService().purchase(buyer, productId, product.revision())
                    .whenComplete((order, error) -> Bukkit.getScheduler().runTask(this, () -> {
                        if (error != null) { fail("purchase", error); return; }
                        try {
                            if (order.state() != ShopOrderState.DELIVERY_PENDING)
                                throw new IllegalStateException("paid order state=" + order.state());
                            double afterDebit = arkBalance(buyer);
                            assertArkDelta(fundedBalance, afterDebit, product.price().doubleValue(), "item purchase Ark debit");
                            assertBytes(expectedPaperBytes, serializeAsBytes(subscription.shopService().item(order)), "persisted SQLite order snapshot");
                            getLogger().info("PASS Vault Ark: funded a disposable account and debited " + product.price().toPlainString() + " ark once.");
                            subscription.deliverShopOrder(fakePlayer(null, true), order.orderId());
                            pollDelivery(order.orderId(), afterDebit);
                        } catch (Throwable failure) {
                            fail("post-purchase verification", failure);
                        }
                    }));
        } catch (Throwable error) {
            fail("Vault Ark economy", error);
        }
    }

    private ItemStack parseVanillaGiveItemArgument(String syntax) throws Exception {
        CraftServer craftServer = (CraftServer) Bukkit.getServer();
        var context = Commands.createValidationContext(craftServer.getServer().registryAccess());
        ItemInput parsed = ItemArgument.item(context).parse(new StringReader(syntax));
        return CraftItemStack.asBukkitCopy(parsed.createItemStack(1));
    }

    private void verifyCommandCreatedPotion(ItemStack item, byte[] bytes) throws Exception {
        if (!(item.getItemMeta() instanceof PotionMeta potionMeta))
            throw new IllegalStateException("vanilla ItemArgument did not produce PotionMeta");
        if (potionMeta.getBasePotionType() != PotionType.AWKWARD)
            throw new IllegalStateException("command potion base type changed: " + potionMeta.getBasePotionType());
        List<PotionEffect> effects = potionMeta.getCustomEffects();
        if (effects.size() != 2)
            throw new IllegalStateException("expected two custom effects, found " + effects.size());
        assertPotionEffect(effects.get(0), PotionEffectType.HASTE, 2, 1200, false, true, true);
        assertPotionEffect(effects.get(1), PotionEffectType.SPEED, 1, 600, true, false, true);
        if (potionMeta.getColor() == null || potionMeta.getColor().asRGB() != 2_730_925)
            throw new IllegalStateException("command potion color changed: " + potionMeta.getColor());
        String visibleName = potionMeta.displayName() == null ? ""
                : PlainTextComponentSerializer.plainText().serialize(potionMeta.displayName());
        if (!potionMeta.hasDisplayName() || !visibleName.contains("Command Tonic")
                || !containsCompressedNbtText(bytes, "Command Tonic"))
            throw new IllegalStateException("command potion custom name changed: " + visibleName);
        if (!containsCompressedNbtText(bytes, "opaque-preserve") || !containsCompressedNbtText(bytes, "noasaba_probe")
                || !containsCompressedNbtText(bytes, "Command Tonic") || !containsCompressedNbtInt(bytes, "number", 42))
            throw new IllegalStateException("Paper NBT did not contain the command's opaque custom_data marker");
        getLogger().info("PASS vanilla ItemArgument: AWKWARD base, both exact custom effects and flags, RGB color, custom name, and opaque custom_data marker/value.");
    }

    private static void assertPotionEffect(PotionEffect effect, PotionEffectType type, int amplifier, int duration,
                                           boolean ambient, boolean particles, boolean icon) {
        if (effect.getType() != type || effect.getAmplifier() != amplifier || effect.getDuration() != duration
                || effect.isAmbient() != ambient || effect.hasParticles() != particles || effect.hasIcon() != icon) {
            throw new IllegalStateException("command potion effect changed: " + effect);
        }
    }

    private static boolean containsCompressedNbtText(byte[] gzipNbt, String marker) throws IOException {
        byte[] decoded;
        try (GZIPInputStream input = new GZIPInputStream(new ByteArrayInputStream(gzipNbt))) {
            decoded = input.readAllBytes();
        }
        return new String(decoded, StandardCharsets.ISO_8859_1).contains(marker);
    }

    private static boolean containsCompressedNbtInt(byte[] gzipNbt, String key, int value) throws IOException {
        byte[] decoded;
        try (GZIPInputStream input = new GZIPInputStream(new ByteArrayInputStream(gzipNbt))) {
            decoded = input.readAllBytes();
        }
        byte[] encodedTag;
        try (ByteArrayOutputStream bytes = new ByteArrayOutputStream();
             DataOutputStream output = new DataOutputStream(bytes)) {
            byte[] name = key.getBytes(StandardCharsets.UTF_8);
            output.writeByte(3); // TAG_Int
            output.writeShort(name.length);
            output.write(name);
            output.writeInt(value);
            encodedTag = bytes.toByteArray();
        }
        outer: for (int offset = 0; offset <= decoded.length - encodedTag.length; offset++) {
            for (int index = 0; index < encodedTag.length; index++) {
                if (decoded[offset + index] != encodedTag[index]) continue outer;
            }
            return true;
        }
        return false;
    }

    private void configureTemporaryProduct(File pluginData) throws IOException, InvalidConfigurationException {
        File productsFile = new File(pluginData, "shop.yml");
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.load(productsFile);
        if (yaml.getInt("schema-version", -1) != 1)
            throw new InvalidConfigurationException("shop.yml schema-version must be 1");
        yaml.set("products." + productId, null);
        yaml.set("products." + productId + ".enabled", true);
        yaml.set("products." + productId + ".item", productId);
        yaml.set("products." + productId + ".category", "e2e_potions");
        yaml.set("products." + productId + ".order", 999);
        yaml.set("products." + productId + ".provider", "vault");
        yaml.set("products." + productId + ".price", priceArk);
        yaml.set("products." + productId + ".quantity", 1);
        yaml.set("products." + productId + ".display.name", "Command Tonic E2E");
        yaml.set("products." + productId + ".display.description", List.of("Parsed by Paper ItemArgument"));
        atomicWrite(productsFile.toPath(), yaml.saveToString().getBytes(StandardCharsets.UTF_8));
    }

    private void pollDelivery(String orderId, double balanceAfterDebit) {
        AtomicInteger attempts = new AtomicInteger();
        AtomicBoolean readInFlight = new AtomicBoolean();
        Bukkit.getScheduler().runTaskTimer(this, task -> {
            if (attempts.incrementAndGet() > 80) {
                task.cancel();
                fail("delivery timeout", new IllegalStateException("order did not reach COMPLETED"));
                return;
            }
            if (!readInFlight.compareAndSet(false, true)) return;
            subscription.shopService().get(orderId).whenComplete((order, error) -> Bukkit.getScheduler().runTask(this, () -> {
                readInFlight.set(false);
                if (error != null) {
                    task.cancel();
                    fail("delivery order read", error);
                } else if (order.state() == ShopOrderState.COMPLETED) {
                    task.cancel();
                    try {
                        ItemStack actual = deliveredItem.get();
                        if (actual == null) throw new IllegalStateException("inventory proxy did not receive an item");
                        assertBytes(expectedPaperBytes, serializeAsBytes(actual), "item passed to PlayerInventory.addItem");
                        if (inventoryInsertions.get() != 1 || !saveDataCalled.get())
                            throw new IllegalStateException("insertions=" + inventoryInsertions + ", Player.saveData called=" + saveDataCalled);
                        getLogger().info("PASS potion order first phase: command parse -> capture -> catalog -> Ark debit -> order -> proxy delivery. order=" + orderId);
                        purchaseHomePlan(orderId, balanceAfterDebit);
                    } catch (Throwable failure) {
                        fail("delivery verification", failure);
                    }
                } else if (order.state() == ShopOrderState.MANUAL_REVIEW || order.state() == ShopOrderState.FAILED
                        || order.state() == ShopOrderState.AMBIGUOUS) {
                    task.cancel();
                    fail("delivery state", new IllegalStateException("order state=" + order.state()));
                }
            }));
        }, 1L, 5L);
    }

    private void verifyAfterRestart(String[] phase) throws Exception {
        if (phase.length != 6) throw new IllegalStateException("PASS_FIRST_ARK marker is incomplete");
        String orderId = phase[1];
        double expectedBalance = Double.parseDouble(phase[2]);
        UUID expectedHomeBuyer = UUID.fromString(phase[3]);
        double expectedHomeBalance = Double.parseDouble(phase[4]);
        long expectedHomeExpiry = Long.parseLong(phase[5]);
        expectedPaperBytes = Base64.getDecoder().decode(Files.readString(expectedBytesFile.toPath(), StandardCharsets.UTF_8).strip());
        ShopProduct product = subscription.shopService().catalog().products().get(productId);
        if (product == null) throw new IllegalStateException("test product did not reload after clean restart");
        assertBytes(expectedPaperBytes, serializeAsBytes(product.item()), "catalog after clean restart");

        try {
            double balance = arkBalance(buyer);
            assertArkBalance(expectedBalance, balance, "item buyer Ark balance after restart");
            double homeBalance = arkBalance(expectedHomeBuyer);
            assertArkBalance(expectedHomeBalance, homeBalance, "Home buyer Ark balance after restart");
            verifyHomeSubscription(expectedHomeBuyer, expectedHomeExpiry, true).whenComplete((ignored, homeError) -> {
                if (homeError != null) { fail("Home contract restart", homeError); return; }
                subscription.shopService().get(orderId).whenComplete((order, error) -> Bukkit.getScheduler().runTask(this, () -> {
                    try {
                        if (error != null) throw new IllegalStateException("persisted order could not be read", error);
                        if (order.state() != ShopOrderState.COMPLETED)
                            throw new IllegalStateException("persisted order state=" + order.state());
                        assertBytes(expectedPaperBytes, serializeAsBytes(subscription.shopService().item(order)), "SQLite order after restart");
                        restoreOriginalCatalogFiles();
                        if (!subscription.reloadShopCatalog()) throw new IllegalStateException("original catalog did not reload after cleanup");
                        if (subscription.shopService().catalog().products().containsKey(productId))
                            throw new IllegalStateException("temporary product remained visible after cleanup");
                        writePhase("PASS_RESTART_ARK", orderId, Double.toString(balance), expectedHomeBuyer.toString(),
                                Double.toString(homeBalance), Long.toString(expectedHomeExpiry));
                        getLogger().info("PASS_RESTART_ARK: item catalog/order and Home contract/expiry/LuckPerms entitlement survived; both Ark balances stayed unchanged; original item catalog restored; order=" + orderId);
                    } catch (Throwable failure) {
                        fail("restart verification", failure);
                    }
                }));
            });
        } catch (Throwable error) {
            fail("restart Ark balance", error);
        }
    }

    private void verifyPlaceholdersAfterRestart(String[] phase) throws Exception {
        if (phase.length != 6) throw new IllegalStateException("PASS_RESTART_ARK marker is incomplete");
        UUID playerId = UUID.fromString(phase[3]);
        long expectedExpiry = Long.parseLong(phase[5]);
        subscription.refreshPlaceholderView(playerId);
        OfflinePlayer offlinePlayer = Bukkit.getOfflinePlayer(playerId);
        AtomicInteger attempts = new AtomicInteger();
        Bukkit.getScheduler().runTaskTimer(this, task -> {
            if (attempts.incrementAndGet() > 80) {
                task.cancel();
                fail("PlaceholderAPI timeout", new IllegalStateException("subscription view did not load"));
                return;
            }
            try {
                String plan = papi(offlinePlayer, "%noasaba_subscription_plan%");
                if (plan == null || plan.isBlank()) return;
                String status = papi(offlinePlayer, "%noasaba_subscription_status%");
                String expiry = papi(offlinePlayer, "%noasaba_subscription_expiry%");
                String remaining = papi(offlinePlayer, "%noasaba_subscription_remaining%");
                String autoRenew = papi(offlinePlayer, "%noasaba_subscription_auto_renew%");
                String nextPlan = papi(offlinePlayer, "%noasaba_subscription_next_plan%");
                long remainingDays = Math.max(0, expectedExpiry - System.currentTimeMillis()) / 86_400_000L;
                if (!"home_3".equals(plan) || !"active".equals(status)
                        || !Long.toString(expectedExpiry).equals(expiry)
                        || !Long.toString(remainingDays).equals(remaining)
                        || !"true".equals(autoRenew) || !"".equals(nextPlan)) {
                    throw new IllegalStateException("placeholder values differ: plan=" + plan + ", status=" + status
                            + ", expiry=" + expiry + ", remaining=" + remaining
                            + ", auto_renew=" + autoRenew + ", next_plan=" + nextPlan);
                }
                phase[0] = "PASS_PAPI_ARK";
                writePhase(phase);
                task.cancel();
                getLogger().info("PASS PlaceholderAPI (PAPI 2.12.3 parser): plan, status, expiry, remaining, auto_renew, and next_plan match the persisted HOME_3 contract.");
                Bukkit.getPluginManager().disablePlugin(this);
            } catch (Throwable error) {
                task.cancel();
                fail("PlaceholderAPI values", error);
            }
        }, 1L, 5L);
    }

    private static String papi(OfflinePlayer player, String placeholder) throws Exception {
        Class<?> api = Class.forName("me.clip.placeholderapi.PlaceholderAPI");
        return (String) api.getMethod("setPlaceholders", OfflinePlayer.class, String.class)
                .invoke(null, player, placeholder);
    }

    private void purchaseHomePlan(String orderId, double itemBalance) {
        try {
            ProductDefinition plan = subscription.service().catalog().products().get(homeProductId);
            if (plan == null || !plan.enabled() || !plan.purchasable() || !plan.groupId().equals("homes"))
                throw new IllegalStateException("STAGING Home product must be enabled, purchasable, and in group homes: " + homeProductId);
            int homeCap = plan.entitlements().stream().filter(e -> e.type().equals("huskhomes-home-limit"))
                    .map(e -> Integer.parseInt(e.values().get("limit"))).findFirst().orElseThrow(
                            () -> new IllegalStateException("Home product does not grant a Home limit"));
            if (homeCap != 6) throw new IllegalStateException("expected Home +3 total cap of 6, actual=" + homeCap);

            double initialBalance = arkBalance(homeBuyer);
            double fundingAmount = Math.max(10.0, plan.price() + 1.0);
            depositArk(homeBuyer, fundingAmount);
            double fundedBalance = arkBalance(homeBuyer);
            assertArkBalance(initialBalance + fundingAmount, fundedBalance, "Home buyer Ark funding");
            if (fundedBalance + ARK_EPSILON < plan.price())
                throw new IllegalStateException("Home buyer funded Ark balance is below the configured plan price");
            subscription.service().purchase(homeBuyer, homeProductId, plan.revision()).whenComplete((message, error) -> {
                if (error != null) { fail("Home subscription purchase", error); return; }
                if (message == null || !message.startsWith("購入しました:")) {
                    fail("Home subscription purchase", new IllegalStateException("purchase result=" + message));
                    return;
                }
                subscription.service().getSubscriptions(homeBuyer).whenComplete((subscriptions, readError) -> {
                    if (readError != null) { fail("Home subscription read", readError); return; }
                    try {
                        Subscription saved = subscriptions.stream().filter(s -> s.groupId().equals("homes"))
                                .findFirst().orElseThrow(() -> new IllegalStateException("Home subscription row was not saved"));
                        if (!saved.status().name().equals("ACTIVE") || !saved.productId().equals(homeProductId))
                            throw new IllegalStateException("Home subscription status/product=" + saved.status() + "/" + saved.productId());
                        int actualHomeCap = EntitlementSnapshotCodec.decode(saved.entitlementsSnapshot()).stream()
                                .filter(e -> e.type().equals("huskhomes-home-limit"))
                                .map(e -> Integer.parseInt(e.values().get("limit"))).findFirst().orElseThrow();
                        if (actualHomeCap != 6) throw new IllegalStateException("saved Home cap=" + actualHomeCap);
                        verifyHomeLuckPerms(homeBuyer, saved.periodEnd()).whenComplete((ignored, lpError) -> {
                            if (lpError != null) { fail("Home LuckPerms projection", lpError); return; }
                            Bukkit.getScheduler().runTask(this, () -> {
                                try {
                                    double afterDebit = arkBalance(homeBuyer);
                                    assertArkDelta(fundedBalance, afterDebit, plan.price(), "Home plan Ark debit");
                                    writePhase("PASS_FIRST_ARK", orderId, Double.toString(itemBalance), homeBuyer.toString(),
                                            Double.toString(afterDebit), Long.toString(saved.periodEnd()));
                                    getLogger().info("PASS Home subscription: one Ark debit, ACTIVE SQLite contract, total Home cap=6 snapshot, and expiring LuckPerms projection; uuid=" + homeBuyer);
                                } catch (Throwable failure) { fail("Home debit verification", failure); }
                            });
                        });
                    } catch (Throwable failure) { fail("Home subscription verification", failure); }
                });
            });
        } catch (Throwable error) {
            fail("Home setup", error);
        }
    }

    private java.util.concurrent.CompletableFuture<Void> verifyHomeSubscription(UUID player, long expectedExpiry, boolean restart) {
        return subscription.service().getSubscriptions(player).thenCompose(subscriptions -> {
            Subscription home = subscriptions.stream().filter(s -> s.groupId().equals("homes")).findFirst()
                    .orElseThrow(() -> new IllegalStateException("Home subscription is missing"));
            if (!home.status().name().equals("ACTIVE") || !home.productId().equals(homeProductId))
                throw new IllegalStateException("Home contract status/product=" + home.status() + "/" + home.productId());
            if (home.periodEnd() != expectedExpiry)
                throw new IllegalStateException("Home expiry changed; expected=" + expectedExpiry + ", actual=" + home.periodEnd());
            if (restart && home.periodEnd() <= System.currentTimeMillis())
                throw new IllegalStateException("Home contract expired during the restart check");
            int actualCap = EntitlementSnapshotCodec.decode(home.entitlementsSnapshot()).stream()
                    .filter(e -> e.type().equals("huskhomes-home-limit"))
                    .map(e -> Integer.parseInt(e.values().get("limit"))).findFirst().orElseThrow();
            if (actualCap != 6) throw new IllegalStateException("Home entitlement snapshot total cap=" + actualCap);
            return verifyHomeLuckPerms(player, home.periodEnd());
        });
    }

    private java.util.concurrent.CompletableFuture<Void> verifyHomeLuckPerms(UUID player, long expiry) {
        LuckPerms luckPerms = LuckPermsProvider.get();
        String groupName = managedGroup(player);
        return luckPerms.getUserManager().loadUser(player).thenCombine(luckPerms.getGroupManager().loadGroup(groupName), (user, optionalGroup) -> {
            Group group = optionalGroup.orElseThrow(() -> new IllegalStateException("UUID-managed LuckPerms group is missing: " + groupName));
            String expectedPermission = "huskhomes.max_homes.6";
            boolean projected = group.getNodes().stream().filter(PermissionNode.class::isInstance)
                    .map(PermissionNode.class::cast).anyMatch(node -> node.getKey().equals(expectedPermission)
                            && node.getExpiry() != null
                            && Math.abs(node.getExpiry().toEpochMilli() - expiry) <= 1_000L);
            boolean inherited = user.getNodes().stream().anyMatch(node -> node.getKey().equals("group." + groupName));
            if (!projected || !inherited)
                throw new IllegalStateException("Home entitlement projection missing/incorrect: permission=" + projected
                        + ", inheritance=" + inherited + ", expectedExpiry=" + expiry
                        + ", nodes=" + group.getNodes().stream().map(node -> node.getKey() + "@" + node.getExpiry()).toList());
            return null;
        });
    }

    private static String managedGroup(UUID player) {
        byte[] bytes = java.nio.ByteBuffer.allocate(16).putLong(player.getMostSignificantBits()).putLong(player.getLeastSignificantBits()).array();
        return "nsu" + new java.math.BigInteger(1, bytes).toString(36);
    }

    private Player fakePlayer(ItemStack held, boolean delivery) {
        PlayerInventory inventory = (PlayerInventory) Proxy.newProxyInstance(getClassLoader(), new Class<?>[]{PlayerInventory.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getItemInMainHand" -> held;
                    case "getStorageContents" -> new ItemStack[36];
                    case "addItem" -> {
                        if (!delivery) throw new IllegalStateException("capture proxy must not receive items");
                        ItemStack[] incoming = (ItemStack[]) args[0];
                        if (incoming.length != 1) throw new IllegalStateException("expected one delivered stack, got " + incoming.length);
                        inventoryInsertions.incrementAndGet();
                        deliveredItem.set(incoming[0].clone());
                        yield new HashMap<Integer, ItemStack>();
                    }
                    default -> defaultValue(method.getReturnType());
                });
        return (Player) Proxy.newProxyInstance(getClassLoader(), new Class<?>[]{Player.class}, (proxy, method, args) -> switch (method.getName()) {
            case "getUniqueId" -> buyer;
            case "isOnline" -> true;
            case "getInventory" -> inventory;
            case "saveData" -> { saveDataCalled.set(true); yield null; }
            case "sendMessage" -> null;
            case "getName" -> "disposable-command-potion-e2e";
            default -> defaultValue(method.getReturnType());
        });
    }

    private void backupOriginalFile(File original, File backup) throws IOException {
        File marker = new File(backupDirectory, original.getName() + ".present");
        if (marker.exists()) return; // Preserve the first baseline if setup was interrupted before RUNNING.
        backupDirectory.mkdirs();
        if (original.isFile()) {
            Files.copy(original.toPath(), backup.toPath(), StandardCopyOption.REPLACE_EXISTING);
            Files.writeString(marker.toPath(), "true", StandardCharsets.UTF_8);
        } else {
            Files.writeString(marker.toPath(), "false", StandardCharsets.UTF_8);
        }
    }

    private void restoreOriginalCatalogFiles() throws IOException {
        File pluginData = subscription.getDataFolder();
        restoreFile(new File(pluginData, "shop.yml"));
        restoreFile(new File(pluginData, "shop-items.yml"));
    }

    private void restoreFile(File original) throws IOException {
        File backup = new File(backupDirectory, original.getName());
        File marker = new File(backupDirectory, original.getName() + ".present");
        if (!marker.isFile()) throw new IOException("catalog baseline marker is missing for " + original.getName());
        if (Files.readString(marker.toPath(), StandardCharsets.UTF_8).strip().equals("true")) {
            if (!backup.isFile()) throw new IOException("catalog baseline is missing for " + original.getName());
            atomicWrite(original.toPath(), Files.readAllBytes(backup.toPath()));
        } else {
            Files.deleteIfExists(original.toPath());
        }
    }

    private String[] readPhase() throws IOException {
        if (!phaseFile.isFile()) return new String[0];
        return Files.readString(phaseFile.toPath(), StandardCharsets.UTF_8).strip().split("\\R");
    }

    private void writePhase(String... values) throws IOException {
        atomicWrite(phaseFile.toPath(), (String.join("\n", values) + "\n").getBytes(StandardCharsets.UTF_8));
    }

    private static void writeBase64(Path path, byte[] data) throws IOException {
        atomicWrite(path, Base64.getEncoder().encodeToString(data).getBytes(StandardCharsets.UTF_8));
    }

    private static void atomicWrite(Path target, byte[] bytes) throws IOException {
        Files.createDirectories(target.getParent());
        Path temporary = Files.createTempFile(target.getParent(), target.getFileName().toString(), ".tmp");
        try {
            Files.write(temporary, bytes);
            try {
                Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException unsupported) {
                Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    private static byte[] serializeAsBytes(ItemStack item) throws Exception {
        return (byte[]) ItemStack.class.getMethod("serializeAsBytes").invoke(item);
    }

    private static void assertBytes(byte[] expected, byte[] actual, String stage) {
        if (actual == null || !Arrays.equals(expected, actual))
            throw new IllegalStateException(stage + " Paper ItemStack bytes differ");
    }

    private static Object defaultValue(Class<?> type) {
        if (!type.isPrimitive() || type == void.class) return null;
        if (type == boolean.class) return false;
        if (type == char.class) return '\0';
        if (type == byte.class) return (byte) 0;
        if (type == short.class) return (short) 0;
        if (type == int.class) return 0;
        if (type == long.class) return 0L;
        if (type == float.class) return 0f;
        return 0d;
    }

    private void fail(String stage, Throwable error) {
        Throwable cause = error;
        while (cause.getCause() != null) cause = cause.getCause();
        getLogger().severe("FAIL " + stage + ": " + cause.getClass().getSimpleName() + ": " + cause.getMessage());
        try {
            writePhase("FAILED", stage, cause.getClass().getSimpleName(), String.valueOf(cause.getMessage()).replaceAll("[\\r\\n]", " "));
        } catch (IOException writeFailure) {
            getLogger().severe("Could not persist FAILED marker: " + writeFailure.getMessage());
        }
    }
}

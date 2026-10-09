package com.noasaba.subscription.catalog;

import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import com.noasaba.subscription.entitlement.EntitlementRegistry;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Typed editor for the built-in HuskHomes Home/PublicHome subscription products. */
public final class HomePlanCatalogEditor {
    private static final int MAX_PRICE = 100_000_000;
    private static final int MAX_HOME_LIMIT = 100;
    private static final int MAX_PUBLIC_LIMIT = 100;
    private static final int MAX_DAYS = 3_650;
    private static final Set<String> HOME_TYPES = Set.of("huskhomes-home-limit", "huskhomes-public-home-limit");
    private final File file;
    private final ProductCatalogLoader loader;

    public HomePlanCatalogEditor(File dataFolder) {
        this.file = new File(dataFolder, "products.yml");
        this.loader = new ProductCatalogLoader(Set.of("vault"), EntitlementRegistry.builtIns().types());
    }

    public synchronized List<Draft> drafts() throws IOException, InvalidConfigurationException {
        String token = fileToken(file.toPath());
        var catalog = loader.load(file);
        List<Draft> result = new ArrayList<>();
        for (ProductDefinition product : catalog.products().values()) {
            if (!product.groupId().equals("homes") || product.entitlements().isEmpty()
                    || product.entitlements().stream().anyMatch(e -> !HOME_TYPES.contains(e.type()))) continue;
            int homeLimit = 0, publicLimit = 0;
            for (EntitlementDefinition entitlement : product.entitlements()) {
                int limit = parseLimit(entitlement.values().get("limit"));
                if (entitlement.type().equals("huskhomes-home-limit")) homeLimit = limit;
                if (entitlement.type().equals("huskhomes-public-home-limit")) publicLimit = limit;
            }
            int days = Math.toIntExact(product.periodMillis() / 86_400_000L);
            if (product.periodMillis() % 86_400_000L != 0 || days < 1 || days > MAX_DAYS) continue;
            result.add(new Draft(token, product.id(), product.enabled(), product.displayName(), product.material(), product.order(),
                    product.description(), product.billingProvider(), product.price(), days, homeLimit, publicLimit,
                    product.autoRenewAllowed(), product.autoRenewDefault(), product.revision()));
        }
        result.sort(Comparator.comparingInt(Draft::order).thenComparing(Draft::id));
        return List.copyOf(result);
    }

    /** Updates only the untouched stock Home plans shipped before the Ark-only defaults. */
    public synchronized List<String> migrateUnmodifiedDefaultPlans() throws IOException, InvalidConfigurationException {
        YamlConfiguration yaml = load();
        ConfigurationSection products = yaml.getConfigurationSection("products");
        if (products == null) throw new InvalidConfigurationException("products section is required");
        List<DefaultPlanMigration> migrations = List.of(
                new DefaultPlanMigration("home_2", "Home 2", "CHEST", 10,
                        "Homeを最大2件まで利用できます", 10_000, 2, "Home +2", 1_200, 6, 5,
                        "Homeを合計5件まで利用できます"),
                new DefaultPlanMigration("home_3", "Home 3", "ENDER_CHEST", 20,
                        "Homeを最大3件まで利用できます", 20_000, 3, "Home +3", 1_800, 9, 6,
                        "Homeを合計6件まで利用できます"));
        List<DefaultPlanMigration> changed = new ArrayList<>();
        for (DefaultPlanMigration migration : migrations) {
            ConfigurationSection product = products.getConfigurationSection(migration.id());
            if (!matchesUnmodifiedDefault(product, migration)) continue;
            product.set("enabled", true);
            product.set("display.name", migration.newName());
            product.set("display.description", List.of(migration.newDescription()));
            product.set("billing.provider", "vault");
            product.set("billing.price", migration.newPrice());
            product.set("billing.period", migration.newDays() + "d");
            product.set("billing.auto-renew.allowed", true);
            product.set("billing.auto-renew.default", false);
            product.set("entitlements", List.of(Map.of("type", "huskhomes-home-limit", "limit", migration.newHomeLimit())));
            changed.add(migration);
        }
        if (changed.isEmpty()) return List.of();

        Path target = file.toPath();
        Path temporary = Files.createTempFile(target.getParent(), "products-migration-", ".yml.tmp");
        try {
            String serialized = yaml.saveToString();
            if (serialized.length() > 1_048_576) throw new IOException("products.yml exceeds 1 MiB");
            Files.writeString(temporary, serialized, StandardCharsets.UTF_8);
            var candidate = loader.load(temporary.toFile());
            for (DefaultPlanMigration migration : changed) {
                ProductDefinition product = candidate.products().get(migration.id());
                boolean hasLimit = product != null && product.entitlements().stream().anyMatch(entitlement ->
                        entitlement.type().equals("huskhomes-home-limit")
                                && Integer.toString(migration.newHomeLimit()).equals(entitlement.values().get("limit")));
                if (product == null || !product.enabled() || !product.purchasable()
                        || !product.billingProvider().equals("vault") || product.price() != migration.newPrice()
                        || product.periodMillis() != migration.newDays() * 86_400_000L
                        || !product.displayName().equals(migration.newName()) || !hasLimit) {
                    throw new InvalidConfigurationException("Migrated default plan failed catalog validation: " + migration.id());
                }
            }
            try { Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING); }
            catch (AtomicMoveNotSupportedException unsupported) { Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING); }
        } finally {
            Files.deleteIfExists(temporary);
        }
        return changed.stream().map(DefaultPlanMigration::id).toList();
    }

    private static boolean matchesUnmodifiedDefault(ConfigurationSection product, DefaultPlanMigration migration) {
        if (product == null || !"homes".equals(product.getString("group"))
                || !migration.oldName().equals(product.getString("display.name"))
                || !migration.material().equals(product.getString("display.material"))
                || product.getInt("display.order", -1) != migration.order()
                || !product.getStringList("display.description").equals(List.of(migration.oldDescription()))
                || !"vault".equals(product.getString("billing.provider"))
                || product.getInt("billing.price", -1) != migration.oldPrice()
                || !"30d".equals(product.getString("billing.period"))
                || !product.getBoolean("billing.auto-renew.allowed")
                || !product.getBoolean("billing.auto-renew.default")) return false;
        List<?> entitlements = product.getList("entitlements");
        if (entitlements == null || entitlements.size() != 1 || !(entitlements.get(0) instanceof Map<?, ?> entitlement)) return false;
        return "huskhomes-home-limit".equals(String.valueOf(entitlement.get("type")))
                && Integer.toString(migration.oldHomeLimit()).equals(String.valueOf(entitlement.get("limit")));
    }

    private record DefaultPlanMigration(String id, String oldName, String material, int order, String oldDescription,
                                        int oldPrice, int oldHomeLimit, String newName, int newPrice, int newDays,
                                        int newHomeLimit, String newDescription) {}

    /** Creates an unpublished, zero-price plan draft with an absolute total Home cap. */
    public synchronized Draft createDraft() throws IOException, InvalidConfigurationException {
        YamlConfiguration yaml = load();
        ConfigurationSection products = yaml.getConfigurationSection("products");
        if (products == null) throw new InvalidConfigurationException("products section is required");
        int suffix = 1;
        while (products.contains("home_custom_" + suffix)) suffix++;
        String id = "home_custom_" + suffix;
        int maxHome = products.getKeys(false).stream().map(products::getConfigurationSection).filter(java.util.Objects::nonNull)
                .flatMap(section -> section.getMapList("entitlements").stream())
                .filter(map -> "huskhomes-home-limit".equals(String.valueOf(map.get("type"))))
                .map(map -> parseLimit(String.valueOf(map.get("limit")))).max(Integer::compareTo).orElse(1);
        int homeLimit = Math.min(MAX_HOME_LIMIT, maxHome + 1);
        ConfigurationSection product = products.createSection(id);
        product.set("enabled", false);
        product.set("group", "homes");
        product.set("display.name", "Home 合計" + homeLimit + "枠");
        product.set("display.material", "CHEST");
        product.set("display.order", products.getKeys(false).size() * 10 + 10);
        product.set("display.description", List.of("契約期間中、Homeを合計" + homeLimit + "件まで利用できます"));
        product.set("billing.provider", "vault");
        product.set("billing.price", 0);
        product.set("billing.period", "30d");
        product.set("billing.auto-renew.allowed", true);
        product.set("billing.auto-renew.default", false);
        product.set("entitlements", List.of(Map.of("type", "huskhomes-home-limit", "limit", homeLimit)));
        saveValidated(yaml, id);
        return drafts().stream().filter(draft -> draft.id().equals(id)).findFirst()
                .orElseThrow(() -> new IllegalStateException("Created Home plan draft could not be reloaded"));
    }

    public synchronized Draft update(Draft expected, boolean enabled, String name, int price, int days,
                                     int homeLimit, int publicLimit, boolean autoRenewAllowed, boolean autoRenewDefault)
            throws IOException, InvalidConfigurationException {
        if (expected == null) throw new IllegalArgumentException("Plan draft is required");
        validate(enabled, name, price, days, homeLimit, publicLimit, autoRenewAllowed, autoRenewDefault);
        String currentToken = fileToken(file.toPath());
        if (!currentToken.equals(expected.fileToken())) throw new StaleCatalogException();
        YamlConfiguration yaml = load();
        ConfigurationSection product = yaml.getConfigurationSection("products." + expected.id());
        if (product == null || !"homes".equals(product.getString("group"))) throw new IllegalArgumentException("Home plan not found");
        product.set("enabled", enabled);
        product.set("billing.provider", "vault");
        product.set("display.name", name.strip());
        product.set("billing.price", price);
        product.set("billing.period", days + "d");
        product.set("billing.auto-renew.allowed", autoRenewAllowed);
        product.set("billing.auto-renew.default", autoRenewDefault);
        product.set("entitlements", entitlements(homeLimit, publicLimit));
        saveValidated(yaml, expected.id());
        return drafts().stream().filter(draft -> draft.id().equals(expected.id())).findFirst()
                .orElseThrow(() -> new IllegalStateException("Updated Home plan could not be reloaded"));
    }

    public static void validate(boolean enabled, String name, int price, int days, int homeLimit, int publicLimit,
                                boolean autoRenewAllowed, boolean autoRenewDefault) {
        if (name == null || name.isBlank() || name.strip().length() > 64) throw new IllegalArgumentException("商品名は1〜64文字で入力してください");
        if (price < 0 || price > MAX_PRICE) throw new IllegalArgumentException("価格は0〜" + MAX_PRICE + "の整数です");
        if (enabled && price == 0) throw new IllegalArgumentException("公開中の商品には1以上の価格を設定してください");
        if (days < 1 || days > MAX_DAYS) throw new IllegalArgumentException("期間は1〜" + MAX_DAYS + "日です");
        if (homeLimit < 0 || homeLimit > MAX_HOME_LIMIT) throw new IllegalArgumentException("Home合計上限は0〜" + MAX_HOME_LIMIT + "件です（0はHome枠の付与なし）");
        if (publicLimit < 0 || publicLimit > MAX_PUBLIC_LIMIT) throw new IllegalArgumentException("PublicHome上限は0〜" + MAX_PUBLIC_LIMIT + "件です");
        if (homeLimit == 0 && publicLimit == 0) throw new IllegalArgumentException("Home枠かPublicHome権のどちらかを設定してください");
        if (autoRenewDefault && !autoRenewAllowed) throw new IllegalArgumentException("自動更新の初期値をONにするには利用を許可してください");
    }

    private static List<Map<String, Object>> entitlements(int homeLimit, int publicLimit) {
        List<Map<String, Object>> result = new ArrayList<>();
        if (homeLimit > 0) result.add(Map.of("type", "huskhomes-home-limit", "limit", homeLimit));
        if (publicLimit > 0) result.add(Map.of("type", "huskhomes-public-home-limit", "limit", publicLimit));
        return List.copyOf(result);
    }

    private void saveValidated(YamlConfiguration yaml, String editedId) throws IOException, InvalidConfigurationException {
        String serialized = yaml.saveToString();
        if (serialized.length() > 1_048_576) throw new IOException("products.yml exceeds 1 MiB");
        Path target = file.toPath();
        Path temporary = Files.createTempFile(target.getParent(), "products-", ".yml.tmp");
        try {
            Files.writeString(temporary, serialized, StandardCharsets.UTF_8);
            var candidate = loader.load(temporary.toFile());
            if (!candidate.warnings().isEmpty()) throw new InvalidConfigurationException("Catalog validation warnings: " + String.join("; ", candidate.warnings()));
            if (!candidate.products().containsKey(editedId)) throw new InvalidConfigurationException("Edited Home plan failed catalog validation");
            try { Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING); }
            catch (AtomicMoveNotSupportedException unsupported) { Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING); }
        } finally { Files.deleteIfExists(temporary); }
    }

    private YamlConfiguration load() throws IOException, InvalidConfigurationException {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.load(file);
        if (yaml.getInt("schema-version", -1) != 1) throw new InvalidConfigurationException("products.yml schema-version must be 1");
        return yaml;
    }

    private static String fileToken(Path path) throws IOException {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(path))); }
        catch (java.security.NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }

    private static int parseLimit(String value) {
        try { int limit = Integer.parseInt(value); return limit > 0 ? limit : 0; }
        catch (RuntimeException invalid) { return 0; }
    }

    public record Draft(String fileToken, String id, boolean enabled, String name, String material, int order,
                        List<String> description, String billingProvider, int price, int days, int homeLimit, int publicLimit,
                        boolean autoRenewAllowed, boolean autoRenewDefault, String revision) {
        public Draft { description = List.copyOf(description); }
    }

    public static final class StaleCatalogException extends IOException {
        public StaleCatalogException() { super("products.yml changed since this editor was opened; reopen the plan before saving"); }
    }
}

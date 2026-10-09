package com.noasaba.subscription.catalog;

import org.bukkit.Material;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;

import java.io.File;
import java.io.IOException;
import java.util.*;
import java.util.regex.Pattern;

/** Parses and validates catalog data before the caller atomically installs it. */
public final class ProductCatalogLoader {
    private static final Pattern ID = Pattern.compile("[a-z0-9_-]{1,64}");
    private static final Pattern PRODUCT_KEY = Pattern.compile("^ {2}([A-Za-z0-9_-]+):(?:\\s*(?:#.*)?)?$");
    private static final Pattern PERIOD = Pattern.compile("([1-9][0-9]*)([smhd])");
    private final Set<String> billingProviders;
    private final Set<String> entitlementTypes;

    public ProductCatalogLoader(Set<String> billingProviders, Set<String> entitlementTypes) {
        this.billingProviders = Set.copyOf(billingProviders);
        this.entitlementTypes = Set.copyOf(entitlementTypes);
    }

    public ProductCatalog load(File file) throws IOException, InvalidConfigurationException {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.load(file);
        if (yaml.getInt("schema-version", -1) != 1) throw new InvalidConfigurationException("products.yml schema-version must be 1");
        ConfigurationSection products = yaml.getConfigurationSection("products");
        if (products == null) throw new InvalidConfigurationException("products section is required");
        Map<String, ProductDefinition> parsed = new LinkedHashMap<>();
        List<String> warnings = new ArrayList<>();
        Set<String> duplicates=duplicateIds(file);
        for (String id : products.getKeys(false)) {
            if(duplicates.contains(id)){warnings.add("Product "+id+" disabled: duplicate product id");continue;}
            try {
                ProductDefinition definition = parse(id, products.getConfigurationSection(id), warnings);
                parsed.put(id, definition);
            } catch (IllegalArgumentException invalid) {
                warnings.add("Product " + id + " disabled: " + invalid.getMessage());
            }
        }
        return new ProductCatalog(parsed, warnings, System.currentTimeMillis());
    }

    private static Set<String> duplicateIds(File file) throws IOException {
        Map<String,Integer> counts=new HashMap<>();boolean inProducts=false;
        for(String line:java.nio.file.Files.readAllLines(file.toPath())){
            if(line.equals("products:")){inProducts=true;continue;}
            if(inProducts){if(!line.isEmpty()&&!line.startsWith(" "))break;var matcher=PRODUCT_KEY.matcher(line);if(matcher.matches())counts.merge(matcher.group(1),1,Integer::sum);}
        }
        Set<String> duplicates=new HashSet<>();counts.forEach((id,count)->{if(count>1)duplicates.add(id);});return duplicates;
    }

    private ProductDefinition parse(String id, ConfigurationSection section, List<String> warnings) {
        if (!ID.matcher(id).matches()) throw new IllegalArgumentException("invalid product id");
        if (section == null) throw new IllegalArgumentException("definition must be a section");
        boolean enabled = section.getBoolean("enabled", true);
        String group = section.getString("group", "");
        if (!ID.matcher(group).matches()) throw new IllegalArgumentException("missing or invalid group");
        String provider = section.getString("billing.provider", "");
        if (provider.isBlank()) throw new IllegalArgumentException("billing provider is missing");
        if (provider.equals("votingplugin")) {
            provider = "vault";
            warnings.add("Product " + id + " uses a legacy currency setting; its numeric price is now charged in Ark.");
        }
        if (!billingProviders.contains(provider)) throw new IllegalArgumentException("unknown billing provider " + provider);
        int price = section.getInt("billing.price", -1);
        if (price < 0) throw new IllegalArgumentException("negative or missing price");
        long period = parsePeriod(section.getString("billing.period", ""));
        boolean autoAllowed = section.getBoolean("billing.auto-renew.allowed", false);
        boolean autoDefault = section.getBoolean("billing.auto-renew.default", false);
        if (autoDefault && !autoAllowed) throw new IllegalArgumentException("auto-renew default requires allowed=true");

        ConfigurationSection display = section.getConfigurationSection("display");
        String name = display == null ? id : display.getString("name", id);
        String material = display == null ? "PAPER" : display.getString("material", "PAPER");
        if (Material.matchMaterial(material) == null) throw new IllegalArgumentException("invalid material " + material);
        int order = display == null ? 0 : display.getInt("order", 0);
        List<String> description = display == null ? List.of() : display.getStringList("description");

        List<EntitlementDefinition> entitlements = new ArrayList<>();
        List<Map<?, ?>> raw = section.getMapList("entitlements");
        for (Map<?, ?> values : raw) {
            Object typeValue = values.get("type");
            String type = typeValue == null ? "" : typeValue.toString();
            if (!entitlementTypes.contains(type)) throw new IllegalArgumentException("unknown entitlement type " + type);
            Map<String, String> config = new TreeMap<>();
            for (var entry : values.entrySet()) {
                String key = Objects.toString(entry.getKey());
                if (!key.equals("type")) config.put(key, Objects.toString(entry.getValue()));
            }
            validateEntitlement(type, config);
            entitlements.add(new EntitlementDefinition(type, config));
        }
        return new ProductDefinition(id, enabled, group, name, material, order, description, provider, price,
                period, autoAllowed, autoDefault, entitlements, null);
    }

    private static long parsePeriod(String value) {
        var matcher = PERIOD.matcher(value);
        if (!matcher.matches()) throw new IllegalArgumentException("invalid period " + value);
        long amount = Long.parseLong(matcher.group(1));
        long unit = switch (matcher.group(2)) { case "s" -> 1_000L; case "m" -> 60_000L; case "h" -> 3_600_000L; case "d" -> 86_400_000L; default -> throw new IllegalArgumentException("invalid period unit"); };
        try { return Math.multiplyExact(amount, unit); }
        catch (ArithmeticException overflow) { throw new IllegalArgumentException("period is too large"); }
    }

    private static void validateEntitlement(String type, Map<String, String> values) {
        if (type.equals("huskhomes-home-limit") || type.equals("huskhomes-public-home-limit")) {
            int limit;
            try { limit = Integer.parseInt(values.getOrDefault("limit", "0")); }
            catch (NumberFormatException invalid) { throw new IllegalArgumentException(type + " limit must be a number"); }
            if (limit <= 0) throw new IllegalArgumentException(type + " limit must be positive");
        } else if (type.equals("permission")) {
            List<String> nodes = Arrays.stream(values.getOrDefault("nodes", "").replace("[", "").replace("]", "").split(","))
                    .map(String::trim).filter(s -> !s.isEmpty()).toList();
            if (nodes.isEmpty() || nodes.stream().anyMatch(node -> !node.matches("[A-Za-z0-9._:-]+")))
                throw new IllegalArgumentException("permission nodes are missing or invalid");
        }
    }
}

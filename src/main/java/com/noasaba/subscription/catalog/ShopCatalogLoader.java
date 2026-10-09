package com.noasaba.subscription.catalog;

import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.inventory.ItemStack;

import java.io.File;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import java.util.regex.Pattern;
import java.util.function.BiPredicate;
import java.util.function.Function;

/** Loads the separate one-time-goods catalog and captured ItemStacks. */
public final class ShopCatalogLoader {
    private static final Pattern ID = Pattern.compile("[a-z0-9_-]{1,64}");
    private final Set<String> billingProviders;
    private final CapturedItemDecoder itemDecoder;
    private final Function<ItemStack,String> itemEncoder;

    public ShopCatalogLoader(Set<String> billingProviders) {
        this(billingProviders,ItemStackCodec::decodeCatalogEntry,ItemStackCodec::encode);
    }

    ShopCatalogLoader(Set<String> billingProviders,CapturedItemDecoder itemDecoder,Function<ItemStack,String> itemEncoder) {
        this.billingProviders = Set.copyOf(billingProviders);
        this.itemDecoder = Objects.requireNonNull(itemDecoder);
        this.itemEncoder = Objects.requireNonNull(itemEncoder);
    }

    public ShopCatalog load(File productsFile, File itemsFile) throws IOException, InvalidConfigurationException {
        YamlConfiguration productsYaml = new YamlConfiguration(); productsYaml.load(productsFile);
        YamlConfiguration itemsYaml = new YamlConfiguration(); itemsYaml.load(itemsFile);
        if (productsYaml.getInt("schema-version", -1) != 1) throw new InvalidConfigurationException("shop.yml schema-version must be 1");
        ConfigurationSection section = productsYaml.getConfigurationSection("products");
        if (section == null) throw new InvalidConfigurationException("shop.yml products section is required");
        Map<String, ShopProduct> parsed = new LinkedHashMap<>(); List<String> warnings = new ArrayList<>();
        for (String id : section.getKeys(false)) {
            try {
                if (!ID.matcher(id).matches()) throw new IllegalArgumentException("invalid product id");
                ConfigurationSection product = section.getConfigurationSection(id);
                if (product == null || !product.getBoolean("enabled", true)) continue;
                String itemId = product.getString("item", "");
                if (!ID.matcher(itemId).matches()) throw new IllegalArgumentException("item id is missing or invalid");
                ItemStack captured = itemDecoder.decode(itemsYaml.get("items." + itemId));
                if (captured == null || captured.getType().isAir()) throw new IllegalArgumentException("captured item is empty");
                int quantity = product.getInt("quantity", 1);
                if (quantity < 1 || quantity > captured.getMaxStackSize()) throw new IllegalArgumentException("quantity must be between 1 and " + captured.getMaxStackSize());
                ConfigurationSection billing = product.getConfigurationSection("billing");
                if (product.contains("billing") && billing == null)
                    throw new IllegalArgumentException("billing must be a section containing provider and/or price");
                Object rawPrice = selectBillingValue(product.get("price"), billing == null ? null : billing.get("price"),
                        "price", (topLevel, nested) -> parsePrice(topLevel).compareTo(parsePrice(nested)) == 0);
                BigDecimal price = parsePrice(rawPrice);
                if (price.signum() <= 0) throw new IllegalArgumentException("price must be positive");
                Object rawProvider = selectBillingValue(product.get("provider"), billing == null ? null : billing.get("provider"),
                        "provider", (topLevel, nested) -> topLevel.toString().equals(nested.toString()));
                String provider = rawProvider == null ? "vault" : rawProvider.toString();
                if (provider.equals("votingplugin")) {
                    provider = "vault";
                    warnings.add("Shop product " + id + " uses a legacy currency setting; its numeric price is now charged in Ark.");
                }
                if (!billingProviders.contains(provider)) throw new IllegalArgumentException("unknown provider " + provider);
                if(price.compareTo(BigDecimal.valueOf(100_000_000))>0||Math.max(0,price.stripTrailingZeros().scale())>6)
                    throw new IllegalArgumentException("price exceeds maximum or supported precision");
                String category = product.getString("category", "general");
                if (!ID.matcher(category).matches()) throw new IllegalArgumentException("category is invalid");
                ConfigurationSection display = product.getConfigurationSection("display");
                String name = display == null ? id : display.getString("name", id);
                List<String> description = display == null ? List.of() : display.getStringList("description");
                ItemStack item = captured.clone(); item.setAmount(quantity);
                String itemSnapshot=itemEncoder.apply(item); // Reject oversized products before they are shown as purchasable.
                String revision = revision(id,itemId,category,name,description,order(product),provider,price,quantity,itemSnapshot);
                parsed.put(id, new ShopProduct(id,itemId,category,name,description,price,provider,quantity,order(product),revision,item));
            } catch (Exception invalid) { warnings.add("Shop product " + id + " disabled: " + invalid.getMessage()); }
        }
        return new ShopCatalog(parsed,warnings);
    }

    private static int order(ConfigurationSection product) { return product.getInt("order",0); }

    static BigDecimal parsePrice(Object raw){
        if(raw==null)throw new IllegalArgumentException("price is missing");
        try{return new BigDecimal(raw.toString()).stripTrailingZeros();}
        catch(NumberFormatException invalid){throw new IllegalArgumentException("price must be a decimal number");}
    }

    private static Object selectBillingValue(Object topLevel, Object nested, String field,
                                             BiPredicate<Object, Object> equivalent) {
        if (topLevel == null) return nested;
        if (nested == null) return topLevel;
        if (!equivalent.test(topLevel, nested))
            throw new IllegalArgumentException("conflicting top-level " + field + " and billing." + field + " values");
        return topLevel;
    }

    @FunctionalInterface
    interface CapturedItemDecoder {
        ItemStack decode(Object value) throws InvalidConfigurationException;
    }

    static String revision(String id,String itemId,String category,String name,List<String> description,
                           int order,String provider,BigDecimal price,int quantity,String itemSnapshot) throws Exception {
        YamlConfiguration canonical=new YamlConfiguration();
        canonical.set("id",id);canonical.set("item",itemId);canonical.set("category",category);canonical.set("name",name);
        canonical.set("description",description);canonical.set("order",order);canonical.set("provider",provider);
        canonical.set("price",price.stripTrailingZeros().toPlainString());canonical.set("quantity",quantity);canonical.set("stack",itemSnapshot);
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(canonical.saveToString().getBytes(StandardCharsets.UTF_8)),0,12);
    }
    static String revision(String id,String itemId,String category,String name,List<String> description,
                           int order,String provider,int price,int quantity,String itemSnapshot)throws Exception{
        return revision(id,itemId,category,name,description,order,provider,BigDecimal.valueOf(price),quantity,itemSnapshot);
    }
}

package com.noasaba.subscription.catalog;

import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Registry;
import org.bukkit.Server;
import org.bukkit.inventory.ItemFactory;
import org.bukkit.inventory.ItemType;
import org.bukkit.block.BlockType;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.inventory.ItemStack;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Logger;
import static org.junit.jupiter.api.Assertions.*;

class ShopCatalogTest {
    private static Field bukkitServerField;
    private static Object previousBukkitServer;
    @TempDir Path temp;

    @BeforeAll static void installMinimalBukkitRegistryForMaterialChecks() throws Exception {
        bukkitServerField=Bukkit.class.getDeclaredField("server");
        bukkitServerField.setAccessible(true);
        previousBukkitServer=bukkitServerField.get(null);
        Server server=(Server)Proxy.newProxyInstance(Server.class.getClassLoader(),new Class<?>[]{Server.class},(proxy,method,args)->switch(method.getName()){
            case "getRegistry"->minimalRegistry((Class<?>)args[0]);
            case "getItemFactory"->minimalItemFactory();
            case "getLogger"->Logger.getLogger("ShopCatalogTest");
            case "getName"->"ShopCatalogTest";
            case "getVersion"->"test";
            case "getBukkitVersion"->"test";
            default->defaultValue(method.getReturnType());
        });
        bukkitServerField.set(null,server);
    }

    private static ItemFactory minimalItemFactory() {
        return (ItemFactory) Proxy.newProxyInstance(ItemFactory.class.getClassLoader(), new Class<?>[]{ItemFactory.class},
                (proxy, method, args) -> {
                    if (method.getName().equals("equals") && args != null && args.length == 2)
                        return java.util.Objects.equals(args[0], args[1]);
                    return defaultValue(method.getReturnType());
                });
    }

    @AfterAll static void restoreBukkitServer() throws Exception {
        if(bukkitServerField!=null)bukkitServerField.set(null,previousBukkitServer);
    }
    @Test void emptyDefaultShopCatalogLoads() throws Exception {
        Path products=temp.resolve("shop.yml"),items=temp.resolve("shop-items.yml");
        Files.writeString(products,"schema-version: 1\nproducts: {}\n");
        Files.writeString(items,"items: {}\n");
        var catalog=new ShopCatalogLoader(Set.of("vault")).load(products.toFile(),items.toFile());
        assertTrue(catalog.products().isEmpty());assertTrue(catalog.warnings().isEmpty());
    }
    @Test void invalidShopRootIsRejected() throws Exception {
        Path products=temp.resolve("shop.yml"),items=temp.resolve("shop-items.yml");
        Files.writeString(products,"schema-version: 2\nproducts: {}\n");Files.writeString(items,"items: {}\n");
        assertThrows(org.bukkit.configuration.InvalidConfigurationException.class,
                ()->new ShopCatalogLoader(Set.of("vault")).load(products.toFile(),items.toFile()));
    }

    @Test void shopRevisionTracksEveryCustomerVisibleTerm() throws Exception {
        String initial=ShopCatalogLoader.revision("tonic","icon","potions","Haste Tonic",List.of("A custom potion"),10,"vault",3,1,"immutable Bukkit ItemStack snapshot");
        assertEquals(initial,ShopCatalogLoader.revision("tonic","icon","potions","Haste Tonic",List.of("A custom potion"),10,"vault",3,1,"immutable Bukkit ItemStack snapshot"));
        assertNotEquals(initial,ShopCatalogLoader.revision("tonic","icon","potions","Haste Elixir",List.of("A custom potion"),10,"vault",3,1,"immutable Bukkit ItemStack snapshot"),"name is shown on the confirmation screen");
        assertNotEquals(initial,ShopCatalogLoader.revision("tonic","icon","potions","Haste Tonic",List.of("Two powerful effects"),10,"vault",3,1,"immutable Bukkit ItemStack snapshot"),"description is a purchase term");
        assertNotEquals(initial,ShopCatalogLoader.revision("tonic","icon","brews","Haste Tonic",List.of("A custom potion"),10,"vault",3,1,"immutable Bukkit ItemStack snapshot"),"category is part of the displayed item context");
        assertNotEquals(initial,ShopCatalogLoader.revision("tonic","icon","potions","Haste Tonic",List.of("A custom potion"),20,"vault",3,1,"immutable Bukkit ItemStack snapshot"),"sort order changes the catalog presentation");
        assertNotEquals(initial,ShopCatalogLoader.revision("tonic","icon","potions","Haste Tonic",List.of("A custom potion"),10,"vault",4,1,"immutable Bukkit ItemStack snapshot"),"price changes invalidate confirmation");
        assertNotEquals(initial,ShopCatalogLoader.revision("tonic","icon","potions","Haste Tonic",List.of("A custom potion"),10,"vault",3,2,"immutable Bukkit ItemStack snapshot"),"quantity changes invalidate confirmation");
        assertNotEquals(initial,ShopCatalogLoader.revision("tonic","icon","potions","Haste Tonic",List.of("A custom potion"),10,"vault",3,1,"changed Bukkit ItemStack snapshot"),"captured item changes invalidate confirmation");
    }

    @Test void decimalPriceAndProviderAreIncludedInTheShopRevision() throws Exception {
        var first=ShopCatalogLoader.revision("tonic","icon","potions","Tonic",List.of(),1,"vault",new java.math.BigDecimal("20.50"),1,"snapshot");
        assertEquals(first,ShopCatalogLoader.revision("tonic","icon","potions","Tonic",List.of(),1,"vault",new java.math.BigDecimal("20.5"),1,"snapshot"));
        assertNotEquals(first,ShopCatalogLoader.revision("tonic","icon","potions","Tonic",List.of(),1,"vault",new java.math.BigDecimal("20.51"),1,"snapshot"));
        assertNotEquals(first,ShopCatalogLoader.revision("tonic","icon","potions","Tonic",List.of(),1,"legacy",new java.math.BigDecimal("20"),1,"snapshot"));
    }

    @Test void replacingCapturedItemUpdatesSharedSkusWithoutConsumingTheHeldItem() throws Exception {
        Path products = temp.resolve("shop.yml"), items = temp.resolve("shop-items.yml");
        Files.writeString(products, "schema-version: 1\nproducts: {}\n");
        Files.writeString(items, "items: {}\n");
        ShopCatalogEditor editor = inMemoryShopEditor(temp);
        ItemStack held = new ItemStack(Material.STONE, 4);
        ShopCatalogEditor.Draft first = editor.createDraft(held);
        assertEquals(4, held.getAmount(), "capturing must not consume or mutate the held stack");

        YamlConfiguration yaml = new YamlConfiguration();
        yaml.load(products.toFile());
        ConfigurationSection sibling = yaml.createSection("products.shared_tonic_sku");
        sibling.set("enabled", false);
        sibling.set("item", first.itemId());
        sibling.set("category", "potions");
        sibling.set("price", 10);
        sibling.set("quantity", 1);
        sibling.set("display.name", "Shared Tonic");
        yaml.save(products.toFile());

        assertEquals(2, editor.productsUsingItem(first.itemId()));
        ItemStack replacement = new ItemStack(Material.DIAMOND, 7);
        ShopCatalogEditor.Draft updated = editor.replaceItem(first, replacement);

        assertEquals(7, replacement.getAmount(), "replacement must not consume or mutate the held stack");
        assertEquals(first.itemId(), updated.itemId(), "the shared item id remains stable");
        assertEquals(Material.DIAMOND, updated.item().getType());
        assertEquals(2, editor.productsUsingItem(first.itemId()));
        assertTrue(editor.drafts().stream().filter(draft -> draft.itemId().equals(first.itemId()))
                .allMatch(draft -> draft.item().getType() == Material.DIAMOND), "all referencing SKUs use the replacement");
    }

    @Test void replacingSharedItemRefusesToInvalidateAnotherSkusQuantity() throws Exception {
        Path products = temp.resolve("shop.yml"), items = temp.resolve("shop-items.yml");
        Files.writeString(products, "schema-version: 1\nproducts: {}\n");
        Files.writeString(items, "items: {}\n");
        ShopCatalogEditor editor = inMemoryShopEditor(temp);
        ShopCatalogEditor.Draft first = editor.createDraft(new ItemStack(Material.STONE));

        YamlConfiguration yaml = new YamlConfiguration();
        yaml.load(products.toFile());
        ConfigurationSection sibling = yaml.createSection("products.shared_bulk_sku");
        sibling.set("enabled", false);
        sibling.set("item", first.itemId());
        sibling.set("category", "materials");
        sibling.set("price", 10);
        sibling.set("quantity", 2);
        sibling.set("display.name", "Shared Bulk Item");
        yaml.save(products.toFile());

        assertThrows(IllegalArgumentException.class,
                () -> editor.replaceItem(first, new ItemStack(Material.NETHERITE_SWORD)));
        assertTrue(editor.drafts().stream().filter(draft -> draft.itemId().equals(first.itemId()))
                .allMatch(draft -> draft.item().getType() == Material.STONE), "rejection leaves the existing capture intact");
    }

    @Test void actualDocumentedSkuExampleLoadsUsingTheCanonicalSchema() throws Exception {
        var catalog=loadSkuYaml(documentedSkuYaml());
        var product=catalog.products().get("haste_tonic");
        assertNotNull(product,"the SKU copied from docs/shop.md must be purchasable; warnings="+catalog.warnings());
        assertEquals("vault",product.billingProvider());
        assertEquals(new java.math.BigDecimal("20.5"),product.price());
        assertEquals("Haste Tonic",product.name());
        assertEquals(List.of("Command-created custom potion","Two custom effects"),product.description());
        assertTrue(catalog.warnings().isEmpty());
    }

    @Test void nestedBillingFieldsRemainSupportedAsAliases() throws Exception {
        YamlConfiguration documented=new YamlConfiguration();
        documented.loadFromString(documentedSkuYaml());
        ConfigurationSection product=documented.getConfigurationSection("products.haste_tonic");
        Object price=product.get("price");
        Object provider=product.get("provider");
        product.set("price",null);
        product.set("provider",null);
        product.set("billing.price",price);
        product.set("billing.provider",provider);

        var catalog=loadSkuYaml(documented.saveToString());
        var loaded=catalog.products().get("haste_tonic");
        assertNotNull(loaded,"nested billing alias must load; warnings="+catalog.warnings());
        assertEquals("vault",loaded.billingProvider());
        assertEquals(new java.math.BigDecimal("20.5"),loaded.price());
        assertTrue(catalog.warnings().isEmpty());
    }

    @Test void legacyVotePointCatalogPriceIsPreservedAndChargedInArk() throws Exception {
        String legacy=documentedSkuYaml().replace("provider: vault", "provider: votingplugin");
        var catalog=loadSkuYaml(legacy);
        var product=catalog.products().get("haste_tonic");
        assertNotNull(product,"legacy catalog should stay purchasable through the Ark provider");
        assertEquals("vault",product.billingProvider());
        assertEquals(new java.math.BigDecimal("20.5"),product.price());
        assertTrue(catalog.warnings().stream().anyMatch(warning->warning.contains("numeric price is now charged in Ark")));
    }

    @Test void conflictingFlatAndNestedBillingValuesDisableSkuWithClearWarning() throws Exception {
        YamlConfiguration documented=new YamlConfiguration();
        documented.loadFromString(documentedSkuYaml());
        documented.set("products.haste_tonic.billing.price",new java.math.BigDecimal("20.51"));

        var catalog=loadSkuYaml(documented.saveToString());
        assertFalse(catalog.products().containsKey("haste_tonic"));
        assertTrue(catalog.warnings().stream().anyMatch(warning->warning.contains("conflicting top-level price and billing.price values")),
                ()->"Expected a clear conflict warning, got: "+catalog.warnings());
    }

    private String documentedSkuYaml() throws Exception {
        String markdown=Files.readString(Path.of("docs","shop.md"));
        int section=markdown.indexOf("4. Add a product to `plugins/NoasabaSubscription/shop.yml`");
        assertTrue(section>=0,"shop.md must contain the documented SKU section");
        int opening=markdown.indexOf("```yaml",section);
        assertTrue(opening>=0,"shop.md must contain the SKU YAML example");
        int start=opening+"```yaml".length();
        int closing=markdown.indexOf("```",start);
        assertTrue(closing>=0,"shop.md SKU YAML example must be closed");
        return markdown.substring(start,closing).strip();
    }

    private ShopCatalog loadSkuYaml(String productYaml) throws Exception {
        Path products=temp.resolve("shop.yml"),items=temp.resolve("shop-items.yml");
        Files.writeString(products,productYaml);
        YamlConfiguration capturedItems=new YamlConfiguration();
        capturedItems.set("items.haste_tonic","captured-item-fixture");
        Files.writeString(items,capturedItems.saveToString());
        ShopCatalogLoader loader=new ShopCatalogLoader(Set.of("vault"),
                ignored->new ItemStack(Material.STONE),ignored->"fixture-item-snapshot");
        return loader.load(products.toFile(),items.toFile());
    }

    private static ShopCatalogEditor inMemoryShopEditor(Path dataFolder) {
        Map<String, ItemStack> snapshots = new HashMap<>();
        AtomicInteger next = new AtomicInteger();
        ShopCatalogEditor.ItemSnapshotCodec codec = new ShopCatalogEditor.ItemSnapshotCodec() {
            @Override public String encode(ItemStack item) {
                String id = "test-snapshot:" + next.incrementAndGet();
                snapshots.put(id, item.clone());
                return id;
            }
            @Override public ItemStack decode(String snapshot) throws org.bukkit.configuration.InvalidConfigurationException {
                ItemStack item = snapshots.get(snapshot);
                if (item == null) throw new org.bukkit.configuration.InvalidConfigurationException("missing fixture snapshot");
                return item.clone();
            }
            @Override public ItemStack decodeCatalogEntry(Object entry) throws org.bukkit.configuration.InvalidConfigurationException {
                if (entry instanceof String encoded && snapshots.containsKey(encoded)) return decode(encoded);
                return ItemStackCodec.decodeCatalogEntry(entry);
            }
        };
        return new ShopCatalogEditor(dataFolder.toFile(), codec);
    }

    private static Object defaultValue(Class<?> type) {
        if(!type.isPrimitive()||type==void.class)return null;
        if(type==boolean.class)return false;
        if(type==char.class)return '\0';
        if(type==byte.class)return (byte)0;
        if(type==short.class)return (short)0;
        if(type==int.class)return 0;
        if(type==long.class)return 0L;
        if(type==float.class)return 0F;
        if(type==double.class)return 0D;
        return null;
    }

    private static Registry<?> minimalRegistry(Class<?> keyedType) {
        return (Registry<?>)Proxy.newProxyInstance(Registry.class.getClassLoader(),new Class<?>[]{Registry.class},(proxy,method,args)->switch(method.getName()){
            case "get", "getOrThrow" -> registryValue(keyedType,args==null?null:(NamespacedKey)args[0]);
            case "stream" -> java.util.stream.Stream.empty();
            case "iterator" -> java.util.Collections.emptyIterator();
            default -> defaultValue(method.getReturnType());
        });
    }

    private static Object registryValue(Class<?> keyedType,NamespacedKey key) {
        if(keyedType==ItemType.class)return Proxy.newProxyInstance(ItemType.class.getClassLoader(),new Class<?>[]{ItemType.class},(proxy,method,args)->switch(method.getName()){
            case "getKey" -> key;
            case "getMaxStackSize" -> key.getKey().equals("netherite_sword") || key.getKey().equals("potion") ? 1 : 64;
            default -> defaultValue(method.getReturnType());
        });
        if(keyedType==BlockType.class)return Proxy.newProxyInstance(BlockType.class.getClassLoader(),new Class<?>[]{BlockType.class},(proxy,method,args)->{
            if(method.getName().equals("isAir"))return false;
            if(method.getName().equals("getKey"))return key;
            return defaultValue(method.getReturnType());
        });
        return null;
    }
}

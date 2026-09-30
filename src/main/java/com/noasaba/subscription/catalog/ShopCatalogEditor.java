package com.noasaba.subscription.catalog;

import org.bukkit.Material;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

import java.io.File;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.regex.Pattern;

/** Safe file-backed authoring operations for the operator shop editor. */
public final class ShopCatalogEditor {
    private static final Pattern ID=Pattern.compile("[a-z0-9_-]{1,64}");
    private static final ItemSnapshotCodec BUKKIT_ITEM_CODEC = new ItemSnapshotCodec() {
        @Override public String encode(ItemStack item) { return ItemStackCodec.encode(item); }
        @Override public ItemStack decode(String snapshot) throws InvalidConfigurationException { return ItemStackCodec.decode(snapshot); }
        @Override public ItemStack decodeCatalogEntry(Object entry) throws InvalidConfigurationException { return ItemStackCodec.decodeCatalogEntry(entry); }
    };
    private final File productsFile;
    private final File itemsFile;
    private final ItemSnapshotCodec itemCodec;

    public ShopCatalogEditor(File dataFolder){
        this(dataFolder, BUKKIT_ITEM_CODEC);
    }

    ShopCatalogEditor(File dataFolder, ItemSnapshotCodec itemCodec) {
        this.productsFile=new File(dataFolder,"shop.yml");
        this.itemsFile=new File(dataFolder,"shop-items.yml");
        this.itemCodec=java.util.Objects.requireNonNull(itemCodec);
    }

    public synchronized List<Draft> drafts() throws IOException,InvalidConfigurationException {
        YamlConfiguration products=load(productsFile),items=load(itemsFile);
        ConfigurationSection section=products.getConfigurationSection("products");
        if(section==null)throw new InvalidConfigurationException("shop.yml products section is required");
        List<Draft> result=new ArrayList<>();
        for(String id:section.getKeys(false)){
            ConfigurationSection product=section.getConfigurationSection(id);if(product==null)continue;
            String itemId=product.getString("item","");
            ItemStack captured=itemCodec.decodeCatalogEntry(items.get("items."+itemId));
            if(captured==null||captured.getType().isAir())continue;
            int quantity=product.getInt("quantity",1);if(quantity<1||quantity>captured.getMaxStackSize())continue;
            captured.setAmount(quantity);
            ConfigurationSection display=product.getConfigurationSection("display");
            String name=display==null?id:display.getString("name",id);
            List<String> description=display==null?List.of():display.getStringList("description");
            result.add(new Draft(id,itemId,captured,product.getBoolean("enabled",true),product.getString("category","general"),
                    parsePrice(product.get("price",1)),product.getString("provider","votingplugin"),quantity,product.getInt("order",0),name,description));
        }
        result.sort(Comparator.comparingInt(Draft::order).thenComparing(Draft::id));
        return List.copyOf(result);
    }

    /** Adds a disabled SKU draft. No item is consumed and nothing becomes purchasable. */
    public synchronized Draft createDraft(ItemStack hand) throws IOException,InvalidConfigurationException {
        if(hand==null||hand.getType().isAir())throw new IllegalArgumentException("Hold the finished item in your main hand");
        YamlConfiguration products=load(productsFile),items=load(itemsFile);
        ConfigurationSection section=products.getConfigurationSection("products");
        if(section==null)throw new InvalidConfigurationException("shop.yml products section is required");
        ItemStack snapshot=hand.clone();snapshot.setAmount(1);
        String encoded=itemCodec.encode(snapshot);
        if(!snapshot.equals(itemCodec.decode(encoded)))throw new IllegalArgumentException("The held item did not pass exact snapshot validation");
        String suffix=UUID.randomUUID().toString().substring(0,8);
        String base=hand.getType().name().toLowerCase(Locale.ROOT);
        String id="item_"+base+"_"+suffix;
        String itemId=id;
        items.set("items."+itemId,encoded);
        ConfigurationSection product=section.createSection(id);
        product.set("enabled",false);product.set("item",itemId);product.set("category","general");
        product.set("order",section.getKeys(false).size());product.set("provider","votingplugin");
        product.set("price",1);product.set("quantity",1);
        ItemMeta meta=snapshot.getItemMeta();
        String displayName=meta!=null&&meta.hasDisplayName()?meta.getDisplayName():pretty(base);
        product.set("display.name",displayName);product.set("display.description",List.of());
        atomicSave(itemsFile,items);atomicSave(productsFile,products);
        return drafts().stream().filter(d->d.id().equals(id)).findFirst().orElseThrow(()->new IllegalStateException("Created product draft could not be reloaded"));
    }

    public synchronized Draft update(String id,boolean enabled,String category,BigDecimal price,String provider,int quantity,String name,List<String> description)
            throws IOException,InvalidConfigurationException {
        if(!ID.matcher(id).matches())throw new IllegalArgumentException("Invalid product id");
        YamlConfiguration products=load(productsFile),items=load(itemsFile);
        ConfigurationSection product=products.getConfigurationSection("products."+id);
        if(product==null)throw new IllegalArgumentException("Product not found: "+id);
        String itemId=product.getString("item","");
        ItemStack item=itemCodec.decodeCatalogEntry(items.get("items."+itemId));
        if(item==null||item.getType().isAir())throw new IllegalArgumentException("Captured item is missing or invalid");
        validateFields(category,price,provider,quantity,item.getMaxStackSize(),name,description);
        product.set("enabled",enabled);product.set("category",category);product.set("provider",provider);product.set("price",price.stripTrailingZeros().toPlainString());product.set("quantity",quantity);
        product.set("display.name",name);product.set("display.description",List.copyOf(description));
        atomicSave(productsFile,products);
        return drafts().stream().filter(d->d.id().equals(id)).findFirst().orElseThrow(()->new IllegalStateException("Updated product could not be reloaded"));
    }

    /**
     * Replaces the captured item used by the expected SKU. Other SKUs sharing its item id will
     * also see the replacement; order snapshots are separate and are never changed here.
     */
    public synchronized Draft replaceItem(Draft expected, ItemStack hand) throws IOException, InvalidConfigurationException {
        if (expected == null) throw new IllegalArgumentException("Product draft is required");
        if (hand == null || hand.getType().isAir()) throw new IllegalArgumentException("Hold the replacement item in your main hand");

        Draft current = drafts().stream().filter(draft -> draft.id().equals(expected.id())).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Product not found: " + expected.id()));
        if (!current.equals(expected)) throw new StaleDraftException();

        ItemStack snapshot = hand.clone();
        snapshot.setAmount(1);
        if (current.quantity() > snapshot.getMaxStackSize())
            throw new IllegalArgumentException("This SKU quantity is " + current.quantity()
                    + "; reduce it before replacing with an item whose maximum stack size is " + snapshot.getMaxStackSize());
        String encoded = itemCodec.encode(snapshot);
        if (!snapshot.equals(itemCodec.decode(encoded)))
            throw new IllegalArgumentException("The held item did not pass exact snapshot validation");

        YamlConfiguration products = load(productsFile), items = load(itemsFile);
        ConfigurationSection section = products.getConfigurationSection("products");
        if (section == null) throw new InvalidConfigurationException("shop.yml products section is required");
        for (String id : section.getKeys(false)) {
            ConfigurationSection product = section.getConfigurationSection(id);
            if (product == null || !current.itemId().equals(product.getString("item", ""))) continue;
            int quantity = product.getInt("quantity", 1);
            if (quantity < 1 || quantity > snapshot.getMaxStackSize())
                throw new IllegalArgumentException("SKU " + id + " shares this captured item and has quantity " + quantity
                        + "; reduce that SKU quantity before replacing the shared item");
        }

        // Keep the same item id so every referencing SKU changes together. Do not remove any
        // other captured item entries; historical order snapshots live in the order database.
        items.set("items." + current.itemId(), encoded);
        atomicSave(itemsFile, items);
        return drafts().stream().filter(draft -> draft.id().equals(current.id())).findFirst()
                .orElseThrow(() -> new IllegalStateException("Replaced item could not be reloaded"));
    }

    /** Number of product definitions that reference the same captured item. */
    public synchronized int productsUsingItem(String itemId) throws IOException, InvalidConfigurationException {
        YamlConfiguration products = load(productsFile);
        ConfigurationSection section = products.getConfigurationSection("products");
        if (section == null) throw new InvalidConfigurationException("shop.yml products section is required");
        int references = 0;
        for (String id : section.getKeys(false)) {
            ConfigurationSection product = section.getConfigurationSection(id);
            if (product != null && itemId.equals(product.getString("item", ""))) references++;
        }
        return references;
    }

    public synchronized Draft update(String id,boolean enabled,String category,int price,int quantity,String name,List<String> description)
            throws IOException,InvalidConfigurationException{
        return update(id,enabled,category,BigDecimal.valueOf(price),"votingplugin",quantity,name,description);
    }

    static void validateFields(String category,BigDecimal price,String provider,int quantity,int maxStackSize,String name,List<String> description){
        if(category==null||!ID.matcher(category).matches())throw new IllegalArgumentException("Category must use lowercase letters, numbers, _ or -");
        if(price==null||price.signum()<=0||price.compareTo(BigDecimal.valueOf(100_000_000))>0||Math.max(0,price.stripTrailingZeros().scale())>6)
            throw new IllegalArgumentException("Price must be greater than 0 and at most 100000000 with no more than 6 decimal places");
        if(!"votingplugin".equals(provider)&&!"vault".equals(provider))throw new IllegalArgumentException("Provider must be votingplugin or vault");
        if("votingplugin".equals(provider)&&price.stripTrailingZeros().scale()>0)throw new IllegalArgumentException("Vote Point prices must be whole numbers");
        if(quantity<1||quantity>maxStackSize)throw new IllegalArgumentException("Quantity must be between 1 and "+maxStackSize);
        if(name==null||name.isBlank()||name.length()>128)throw new IllegalArgumentException("Name must contain 1-128 characters");
        if(description==null||description.size()>8||description.stream().anyMatch(line->line==null||line.length()>128))
            throw new IllegalArgumentException("Description supports at most 8 lines of 128 characters");
    }
    static void validateFields(String category,int price,int quantity,int maxStackSize,String name,List<String> description){
        validateFields(category,BigDecimal.valueOf(price),"votingplugin",quantity,maxStackSize,name,description);
    }

    private static YamlConfiguration load(File file)throws IOException,InvalidConfigurationException{
        YamlConfiguration yaml=new YamlConfiguration();yaml.load(file);return yaml;
    }
    private static BigDecimal parsePrice(Object raw){
        if(raw==null)throw new IllegalArgumentException("price is missing");
        try{return new BigDecimal(raw.toString()).stripTrailingZeros();}
        catch(NumberFormatException invalid){throw new IllegalArgumentException("price must be a decimal number");}
    }
    private static void atomicSave(File file,YamlConfiguration yaml)throws IOException{
        String serialized=yaml.saveToString();if(serialized.length()>1_048_576)throw new IOException(file.getName()+" exceeds 1 MiB");
        Path target=file.toPath();Path temporary=Files.createTempFile(target.getParent(),target.getFileName().toString(),".tmp");
        try{
            Files.writeString(temporary,serialized,StandardCharsets.UTF_8);
            try{Files.move(temporary,target,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);}
            catch(AtomicMoveNotSupportedException unsupported){Files.move(temporary,target,StandardCopyOption.REPLACE_EXISTING);}
        }finally{Files.deleteIfExists(temporary);}
    }
    private static String pretty(String raw){String s=raw.replace('_',' ').toLowerCase(Locale.ROOT);return Character.toUpperCase(s.charAt(0))+s.substring(1);}

    public record Draft(String id,String itemId,ItemStack item,boolean enabled,String category,BigDecimal price,String provider,int quantity,int order,
                        String name,List<String> description){
        public Draft{item=item.clone();description=List.copyOf(description);price=price.stripTrailingZeros();}
        @Override public ItemStack item(){return item.clone();}
    }

    interface ItemSnapshotCodec {
        String encode(ItemStack item);
        ItemStack decode(String snapshot) throws InvalidConfigurationException;
        ItemStack decodeCatalogEntry(Object entry) throws InvalidConfigurationException;
    }

    public static final class StaleDraftException extends IOException {
        public StaleDraftException() { super("shop.yml or shop-items.yml changed since this editor was opened; reopen the product before saving"); }
    }
}

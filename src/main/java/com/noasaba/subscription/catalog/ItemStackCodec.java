package com.noasaba.subscription.catalog;

import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.inventory.ItemStack;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.Base64;

/**
 * Versioned item snapshots. On Paper, use its NBT migration-aware codec reflectively so Paper's
 * extra data components survive without introducing a compile-time Paper API dependency. On
 * Bukkit/Spigot implementations without that codec, retain the portable Bukkit YAML format.
 */
public final class ItemStackCodec {
    private static final int MAX_SNAPSHOT_CHARS = 131_072;
    private static final String PAPER_NBT_PREFIX = "noasaba:item:paper-nbt:v1:";
    private static final String BUKKIT_YAML_PREFIX = "noasaba:item:bukkit-yaml:v1:";
    private ItemStackCodec() { }

    public static String encode(ItemStack stack) {
        if (stack == null || stack.getType().isAir()) throw new IllegalArgumentException("Item snapshot must be a non-air item");
        String encoded;
        PaperCodec paper = paperCodec();
        if (paper != null) {
            try {
                byte[] bytes = (byte[]) paper.serialize.invoke(stack.clone());
                ItemStack roundTrip = (ItemStack) paper.deserialize.invoke(null, (Object) bytes);
                byte[] verified = (byte[]) paper.serialize.invoke(roundTrip);
                if (!Arrays.equals(bytes, verified)) throw new IllegalArgumentException("Paper ItemStack NBT round-trip changed item data");
                encoded = PAPER_NBT_PREFIX + Base64.getEncoder().encodeToString(bytes);
            } catch (ReflectiveOperationException failure) {
                throw new IllegalArgumentException("Paper ItemStack NBT serialization failed", unwrap(failure));
            }
        } else {
            YamlConfiguration yaml = new YamlConfiguration(); yaml.set("item", stack.clone());
            encoded = BUKKIT_YAML_PREFIX + yaml.saveToString();
            try {
                if (!stack.equals(decode(encoded))) throw new IllegalArgumentException("Bukkit ItemStack YAML round-trip changed item data");
            } catch (InvalidConfigurationException failure) {
                throw new IllegalArgumentException("Bukkit ItemStack YAML round-trip could not be decoded", failure);
            }
        }
        if (encoded.length() > MAX_SNAPSHOT_CHARS) throw new IllegalArgumentException("Item snapshot exceeds 128 KiB");
        return encoded;
    }

    public static ItemStack decode(String encoded) throws InvalidConfigurationException {
        if (encoded == null || encoded.length() > MAX_SNAPSHOT_CHARS) throw new InvalidConfigurationException("Item snapshot is missing or too large");
        ItemStack item;
        if (encoded.startsWith(PAPER_NBT_PREFIX)) {
            PaperCodec paper = paperCodec();
            if (paper == null) throw new InvalidConfigurationException("This snapshot requires Paper's ItemStack NBT codec; install it on Paper to preserve all item data");
            try {
                byte[] bytes = Base64.getDecoder().decode(encoded.substring(PAPER_NBT_PREFIX.length()));
                item = (ItemStack) paper.deserialize.invoke(null, (Object) bytes);
            } catch (IllegalArgumentException | ReflectiveOperationException failure) {
                Throwable cause = failure instanceof ReflectiveOperationException reflection ? unwrap(reflection) : failure;
                throw new InvalidConfigurationException("Paper ItemStack NBT snapshot is invalid: " + cause.getMessage());
            }
        } else {
            String yamlSource = encoded.startsWith(BUKKIT_YAML_PREFIX)
                    ? encoded.substring(BUKKIT_YAML_PREFIX.length()) : encoded; // Unprefixed snapshots are legacy Bukkit YAML.
            YamlConfiguration yaml = new YamlConfiguration(); yaml.loadFromString(yamlSource);
            item = yaml.getItemStack("item");
        }
        if (item == null || item.getType().isAir()) throw new InvalidConfigurationException("Item snapshot is invalid");
        return item;
    }

    /** Reads either this codec's versioned string or a legacy Bukkit-serialized ItemStack from config. */
    public static ItemStack decodeCatalogEntry(Object value) throws InvalidConfigurationException {
        if (value instanceof ItemStack item) {
            if (item.getType().isAir()) throw new InvalidConfigurationException("Captured item is air");
            return item.clone();
        }
        if (value instanceof String encoded) return decode(encoded);
        throw new InvalidConfigurationException("Captured item is not a Bukkit ItemStack or a versioned item snapshot");
    }

    private static PaperCodec paperCodec() {
        try {
            Method serialize = ItemStack.class.getMethod("serializeAsBytes");
            Method deserialize = ItemStack.class.getMethod("deserializeBytes", byte[].class);
            return new PaperCodec(serialize, deserialize);
        } catch (NoSuchMethodException unavailableOnThisServer) {
            return null;
        }
    }

    private static Throwable unwrap(ReflectiveOperationException failure) {
        return failure instanceof InvocationTargetException invocation && invocation.getCause() != null
                ? invocation.getCause() : failure;
    }

    private record PaperCodec(Method serialize, Method deserialize) { }
}

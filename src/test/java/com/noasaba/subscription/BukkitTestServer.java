package com.noasaba.subscription;

import org.bukkit.Bukkit;
import org.bukkit.NamespacedKey;
import org.bukkit.Registry;
import org.bukkit.Server;
import org.bukkit.block.BlockType;
import org.bukkit.inventory.ItemFactory;
import org.bukkit.inventory.ItemType;

import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.util.Collections;
import java.util.logging.Logger;

/** Minimal Bukkit services for unit tests that construct or inspect ItemStacks. */
public final class BukkitTestServer {
    private BukkitTestServer() {}

    public static synchronized void install() {
        try {
            Field field = Bukkit.class.getDeclaredField("server");
            field.setAccessible(true);
            if (field.get(null) != null) return;
            Server fakeServer = (Server) Proxy.newProxyInstance(Server.class.getClassLoader(),
                    new Class<?>[]{Server.class}, (proxy, method, args) -> switch (method.getName()) {
                        case "getRegistry" -> registry((Class<?>) args[0]);
                        case "getItemFactory" -> itemFactory();
                        case "getLogger" -> Logger.getLogger("BukkitTestServer");
                        case "getName" -> "BukkitTestServer";
                        case "getVersion", "getBukkitVersion" -> "test";
                        default -> defaultValue(method.getReturnType());
                    });
            field.set(null, fakeServer);
        } catch (ReflectiveOperationException exception) {
            throw new IllegalStateException("Unable to install minimal Bukkit test server", exception);
        }
    }

    private static ItemFactory itemFactory() {
        return (ItemFactory) Proxy.newProxyInstance(ItemFactory.class.getClassLoader(),
                new Class<?>[]{ItemFactory.class}, (proxy, method, args) -> defaultValue(method.getReturnType()));
    }

    private static Registry<?> registry(Class<?> keyedType) {
        return (Registry<?>) Proxy.newProxyInstance(Registry.class.getClassLoader(),
                new Class<?>[]{Registry.class}, (proxy, method, args) -> switch (method.getName()) {
                    case "get", "getOrThrow" -> registryValue(keyedType, args == null ? null : (NamespacedKey) args[0]);
                    case "stream" -> java.util.stream.Stream.empty();
                    case "iterator" -> Collections.emptyIterator();
                    default -> defaultValue(method.getReturnType());
                });
    }

    private static Object registryValue(Class<?> keyedType, NamespacedKey key) {
        if (keyedType == ItemType.class) {
            return Proxy.newProxyInstance(ItemType.class.getClassLoader(), new Class<?>[]{ItemType.class},
                    (proxy, method, args) -> switch (method.getName()) {
                        case "getKey" -> key;
                        case "getMaxStackSize" -> key != null && (key.getKey().equals("potion")
                                || key.getKey().equals("netherite_sword")) ? 1 : 64;
                        default -> defaultValue(method.getReturnType());
                    });
        }
        if (keyedType == BlockType.class) {
            return Proxy.newProxyInstance(BlockType.class.getClassLoader(), new Class<?>[]{BlockType.class},
                    (proxy, method, args) -> switch (method.getName()) {
                        case "isAir" -> false;
                        case "getKey" -> key;
                        default -> defaultValue(method.getReturnType());
                    });
        }
        return null;
    }

    private static Object defaultValue(Class<?> type) {
        if (!type.isPrimitive() || type == void.class) return null;
        if (type == boolean.class) return false;
        if (type == char.class) return '\0';
        if (type == byte.class) return (byte) 0;
        if (type == short.class) return (short) 0;
        if (type == int.class) return 0;
        if (type == long.class) return 0L;
        if (type == float.class) return 0F;
        if (type == double.class) return 0D;
        return null;
    }
}

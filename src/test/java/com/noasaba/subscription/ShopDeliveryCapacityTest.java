package com.noasaba.subscription;

import org.bukkit.Material;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class ShopDeliveryCapacityTest {
    @BeforeAll
    static void installBukkit() {
        BukkitTestServer.install();
    }

    @Test
    void preflightUsesTheInventoryStackLimit() {
        Inventory inventory = inventory(new ItemStack[1], 1);

        assertFalse(SubscriptionPlugin.canFit(inventory, new ItemStack(Material.STONE, 2)),
                "two items cannot fit in one empty slot when this inventory allows one per stack");
    }

    @Test
    void preflightCountsMultipleSlotsAtTheEffectiveLimit() {
        Inventory inventory = inventory(new ItemStack[2], 1);

        assertTrue(SubscriptionPlugin.canFit(inventory, new ItemStack(Material.STONE, 2)),
                "two items fit across two empty slots when this inventory allows one per stack");
    }

    private static Inventory inventory(ItemStack[] storage, int maxStackSize) {
        return (Inventory) Proxy.newProxyInstance(ShopDeliveryCapacityTest.class.getClassLoader(),
                new Class<?>[]{Inventory.class}, (proxy, method, arguments) -> switch (method.getName()) {
                    case "getStorageContents" -> storage.clone();
                    case "getMaxStackSize" -> maxStackSize;
                    case "toString" -> "TestInventory";
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == arguments[0];
                    default -> throw new UnsupportedOperationException("Unexpected Inventory method: " + method.getName());
                });
    }
}

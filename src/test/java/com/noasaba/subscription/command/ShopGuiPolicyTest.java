package com.noasaba.subscription.command;

import org.bukkit.event.inventory.ClickType;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ShopGuiPolicyTest {
    @Test void checkoutAcceptsOnlyAnOrdinaryLeftClick() {
        for (ClickType clickType : ClickType.values()) {
            assertEquals(clickType == ClickType.LEFT, ShopGui.isExplicitCheckoutClick(clickType), clickType.name());
        }
    }

    @Test void operatorCatalogAndHomePlanActionsIgnoreShiftRightAndDoubleClicks() {
        for (ClickType clickType : ClickType.values()) {
            boolean expected = clickType == ClickType.LEFT;
            assertEquals(expected, ShopAdminGui.isAdminActionClick(clickType), "item catalog: " + clickType.name());
            assertEquals(expected, HomePlanAdminGui.isAdminActionClick(clickType), "Home plans: " + clickType.name());
        }
    }

    @Test void searchInputIsTrimmedAndBounded(){
        assertEquals("haste tonic",ShopGui.normalizeQuery("  haste tonic  "));
        assertNull(ShopGui.normalizeQuery("  "));
        assertThrows(IllegalArgumentException.class,()->ShopGui.normalizeQuery("x".repeat(129)));
    }

    @Test void listingUsesConfiguredSkuNameAndPreservesCapturedItemNameAndDetails() {
        ShopGui.ProductPresentation presentation = ShopGui.productPresentation(
                "Haste Tonic", "Command Brew", List.of("Captured effect detail"),
                List.of("Two custom effects"), 20);

        assertEquals("Haste Tonic", presentation.displayName());
        assertTrue(presentation.lore().contains("Captured effect detail"));
        assertTrue(presentation.lore().contains("§7アイテム名: Command Brew"));
        assertTrue(presentation.lore().contains("§7Two custom effects"));
        assertTrue(presentation.lore().contains("§6価格 §f20 Vote Point"));
    }

    @Test void listingDoesNotRepeatCapturedNameWhenItMatchesSkuName() {
        ShopGui.ProductPresentation presentation = ShopGui.productPresentation(
                "Haste Tonic", "Haste Tonic", List.of(), List.of(), 20);
        assertEquals("Haste Tonic", presentation.displayName());
        assertFalse(presentation.lore().stream().anyMatch(line -> line.contains("アイテム名:")));
    }
}

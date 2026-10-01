package com.noasaba.subscription.catalog;

import com.noasaba.subscription.entitlement.EntitlementRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class HomePlanCatalogEditorTest {
    @TempDir Path temp;

    private HomePlanCatalogEditor editor() throws Exception {
        Path target = temp.resolve("products.yml");
        try (var resource = getClass().getClassLoader().getResourceAsStream("products.yml")) {
            assertNotNull(resource);
            Files.copy(resource, target);
        }
        return new HomePlanCatalogEditor(temp.toFile());
    }

    @Test void createsDisabledAbsoluteLimitDraftAndCanPublishTypedHomePublicBenefits() throws Exception {
        HomePlanCatalogEditor editor = editor();
        HomePlanCatalogEditor.Draft draft = editor.createDraft();
        assertEquals("home_custom_1", draft.id());
        assertEquals("vault", draft.billingProvider());
        assertFalse(draft.enabled());
        assertEquals(0, draft.price());
        assertEquals(4, draft.homeLimit(), "existing Home 3 establishes the next default total cap");
        assertEquals(0, draft.publicLimit());

        HomePlanCatalogEditor.Draft updated = editor.update(draft, true, "Home合計4枠 + Public", 120, 30,
                4, 1, true, false);
        assertTrue(updated.enabled());
        assertEquals(120, updated.price());
        assertEquals(30, updated.days());
        assertEquals(4, updated.homeLimit());
        assertEquals(1, updated.publicLimit());
        assertNotEquals(draft.revision(), updated.revision());

        var catalog = new ProductCatalogLoader(Set.of("votingplugin", "vault"), EntitlementRegistry.builtIns().types())
                .load(temp.resolve("products.yml").toFile());
        assertTrue(catalog.warnings().isEmpty());
        assertEquals(Set.of("home_2", "home_3", "home_plus", "home_custom_1"), catalog.products().keySet());
        var product = catalog.products().get("home_custom_1");
        assertEquals("homes", product.groupId());
        assertEquals(2, product.entitlements().size());
        assertTrue(product.entitlements().stream().anyMatch(e -> e.type().equals("huskhomes-home-limit") && e.values().get("limit").equals("4")));
        assertTrue(product.entitlements().stream().anyMatch(e -> e.type().equals("huskhomes-public-home-limit") && e.values().get("limit").equals("1")));
    }

    @Test void zeroPublicLimitOmitsThatPermissionAndDifferentAdministratorsCannotOverwriteStaleCatalog() throws Exception {
        HomePlanCatalogEditor editor = editor();
        HomePlanCatalogEditor.Draft draft = editor.createDraft();
        HomePlanCatalogEditor.Draft saved = editor.update(draft, false, draft.name(), 75, 45, 4, 0, true, false);
        assertEquals(0, saved.publicLimit());
        assertNotEquals(draft.fileToken(), saved.fileToken());
        assertThrows(HomePlanCatalogEditor.StaleCatalogException.class,
                () -> editor.update(draft, false, "stale overwrite", 20, 30, 3, 0, true, false));
        assertTrue(new ProductCatalogLoader(Set.of("votingplugin", "vault"), EntitlementRegistry.builtIns().types())
                .load(temp.resolve("products.yml").toFile()).warnings().isEmpty());
    }

    @Test void publicHomeOnlyPlanCanBeEditedWithoutAddingHomePermission() throws Exception {
        HomePlanCatalogEditor editor = editor();
        var yaml = org.bukkit.configuration.file.YamlConfiguration.loadConfiguration(temp.resolve("products.yml").toFile());
        var product = yaml.createSection("products.home_public_only");
        product.set("enabled", false);
        product.set("group", "homes");
        product.set("display.name", "PublicHome only");
        product.set("display.material", "BARREL");
        product.set("display.order", 40);
        product.set("display.description", java.util.List.of("PublicHome permission"));
        product.set("billing.provider", "votingplugin");
        product.set("billing.price", 0);
        product.set("billing.period", "30d");
        product.set("billing.auto-renew.allowed", true);
        product.set("billing.auto-renew.default", false);
        product.set("entitlements", java.util.List.of(java.util.Map.of("type", "huskhomes-public-home-limit", "limit", 1)));
        yaml.save(temp.resolve("products.yml").toFile());

        var publicOnly = editor.drafts().stream().filter(d -> d.id().equals("home_public_only")).findFirst().orElseThrow();
        assertEquals(0, publicOnly.homeLimit());
        assertEquals(1, publicOnly.publicLimit());
        var updated = editor.update(publicOnly, false, "PublicHome only updated", 25, 30, 0, 2, true, false);
        assertEquals(0, updated.homeLimit());
        assertEquals(2, updated.publicLimit());
        var loaded = new ProductCatalogLoader(Set.of("votingplugin", "vault"), EntitlementRegistry.builtIns().types())
                .load(temp.resolve("products.yml").toFile());
        assertTrue(loaded.products().get("home_public_only").entitlements().stream()
                .noneMatch(e -> e.type().equals("huskhomes-home-limit")));
    }

    @Test void validatesBoundsAndRenewalDefaultsBeforeWriting() {
        assertDoesNotThrow(() -> HomePlanCatalogEditor.validate(false, "Plan", 0, 1, 1, 0, true, false));
        assertThrows(IllegalArgumentException.class, () -> HomePlanCatalogEditor.validate(true, "Plan", 0, 30, 3, 0, true, false));
        assertThrows(IllegalArgumentException.class, () -> HomePlanCatalogEditor.validate(true, " ", 1, 30, 3, 0, true, false));
        assertThrows(IllegalArgumentException.class, () -> HomePlanCatalogEditor.validate(false, "Plan", -1, 30, 3, 0, true, false));
        assertThrows(IllegalArgumentException.class, () -> HomePlanCatalogEditor.validate(false, "Plan", 1, 0, 3, 0, true, false));
        assertDoesNotThrow(() -> HomePlanCatalogEditor.validate(false, "Public only", 1, 30, 0, 1, true, false));
        assertThrows(IllegalArgumentException.class, () -> HomePlanCatalogEditor.validate(false, "No benefit", 1, 30, 0, 0, true, false));
        assertThrows(IllegalArgumentException.class, () -> HomePlanCatalogEditor.validate(false, "Plan", 1, 30, 3, -1, true, false));
        assertThrows(IllegalArgumentException.class, () -> HomePlanCatalogEditor.validate(false, "Plan", 1, 30, 3, 0, false, true));
    }
}

package com.noasaba.subscription.catalog;

import com.noasaba.subscription.entitlement.EntitlementRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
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

    @Test void migratesOnlyUntouchedLegacyHomeDefaultsToArkPlans() throws Exception {
        Path file = temp.resolve("products.yml");
        Files.writeString(file, legacyStockProducts());
        HomePlanCatalogEditor editor = new HomePlanCatalogEditor(temp.toFile());

        assertEquals(List.of("home_2", "home_3"), editor.migrateUnmodifiedDefaultPlans());
        assertTrue(editor.migrateUnmodifiedDefaultPlans().isEmpty(), "migration is idempotent");
        var plans = editor.drafts().stream().filter(d -> d.id().equals("home_2") || d.id().equals("home_3"))
                .collect(java.util.stream.Collectors.toMap(HomePlanCatalogEditor.Draft::id, d -> d));
        assertTrue(plans.get("home_2").enabled());
        assertEquals("Home +2", plans.get("home_2").name());
        assertEquals(1_200, plans.get("home_2").price());
        assertEquals(6, plans.get("home_2").days());
        assertEquals(5, plans.get("home_2").homeLimit());
        assertFalse(plans.get("home_2").autoRenewDefault());
        assertEquals(1_800, plans.get("home_3").price());
        assertEquals(9, plans.get("home_3").days());
        assertEquals(6, plans.get("home_3").homeLimit());
        assertTrue(new ProductCatalogLoader(Set.of("vault"), EntitlementRegistry.builtIns().types())
                .load(file.toFile()).warnings().isEmpty());
    }

    @Test void leavesCustomizedLegacyPlanUntouchedWhileMigratingOtherStockPlan() throws Exception {
        Path file = temp.resolve("products.yml");
        Files.writeString(file, legacyStockProducts());
        var yaml = org.bukkit.configuration.file.YamlConfiguration.loadConfiguration(file.toFile());
        yaml.set("products.home_2.billing.price", 15_000);
        yaml.save(file.toFile());

        HomePlanCatalogEditor editor = new HomePlanCatalogEditor(temp.toFile());
        assertEquals(List.of("home_3"), editor.migrateUnmodifiedDefaultPlans());
        var home2 = editor.drafts().stream().filter(d -> d.id().equals("home_2")).findFirst().orElseThrow();
        var home3 = editor.drafts().stream().filter(d -> d.id().equals("home_3")).findFirst().orElseThrow();
        assertEquals(15_000, home2.price());
        assertEquals(2, home2.homeLimit());
        assertFalse(home2.enabled());
        assertEquals(1_800, home3.price());
        assertEquals(6, home3.homeLimit());
    }

    private static String legacyStockProducts() {
        return """
                schema-version: 1
                products:
                  home_2:
                    enabled: false
                    group: homes
                    display:
                      name: "Home 2"
                      material: CHEST
                      order: 10
                      description: ["Homeを最大2件まで利用できます"]
                    billing:
                      provider: vault
                      price: 10000
                      period: 30d
                      auto-renew:
                        allowed: true
                        default: true
                    entitlements:
                      - type: huskhomes-home-limit
                        limit: 2
                  home_3:
                    enabled: false
                    group: homes
                    display:
                      name: "Home 3"
                      material: ENDER_CHEST
                      order: 20
                      description: ["Homeを最大3件まで利用できます"]
                    billing:
                      provider: vault
                      price: 20000
                      period: 30d
                      auto-renew:
                        allowed: true
                        default: true
                    entitlements:
                      - type: huskhomes-home-limit
                        limit: 3
                """;
    }

    @Test void createsDisabledAbsoluteLimitDraftAndCanPublishTypedHomePublicBenefits() throws Exception {
        HomePlanCatalogEditor editor = editor();
        HomePlanCatalogEditor.Draft draft = editor.createDraft();
        assertEquals("home_custom_1", draft.id());
        assertEquals("vault", draft.billingProvider());
        assertFalse(draft.enabled());
        assertEquals(0, draft.price());
        assertEquals(7, draft.homeLimit(), "the published Home +3 plan establishes the next default total cap");
        assertEquals(0, draft.publicLimit());

        HomePlanCatalogEditor.Draft updated = editor.update(draft, true, "Home合計4枠 + Public", 120, 30,
                4, 1, true, false);
        assertTrue(updated.enabled());
        assertEquals(120, updated.price());
        assertEquals(30, updated.days());
        assertEquals(4, updated.homeLimit());
        assertEquals(1, updated.publicLimit());
        assertNotEquals(draft.revision(), updated.revision());

        var catalog = new ProductCatalogLoader(Set.of("vault"), EntitlementRegistry.builtIns().types())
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
        assertTrue(new ProductCatalogLoader(Set.of("vault"), EntitlementRegistry.builtIns().types())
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
        var loaded = new ProductCatalogLoader(Set.of("vault"), EntitlementRegistry.builtIns().types())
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

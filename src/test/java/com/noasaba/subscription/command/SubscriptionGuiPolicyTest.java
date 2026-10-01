package com.noasaba.subscription.command;

import com.noasaba.subscription.catalog.EntitlementDefinition;
import com.noasaba.subscription.catalog.HomePlanCatalogEditor;
import com.noasaba.subscription.catalog.ProductDefinition;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SubscriptionGuiPolicyTest {
    @Test void homeEntryShowsOnlyHomePlansAndRegularEntryKeepsTheFullCatalog() {
        ProductDefinition home = product("home_3", "homes");
        ProductDefinition chat = product("chat_color", "chat");
        ProductDefinition publicHome = product("home_plus", "homes");
        List<ProductDefinition> catalog = List.of(home, chat, publicHome);

        assertEquals(List.of(home, publicHome), SubscriptionGui.visibleProducts(catalog, true));
        assertEquals(catalog, SubscriptionGui.visibleProducts(catalog, false));
    }

    @Test void homeEntitlementExplainsThatTheLimitIncludesBaseSlots() {
        assertEquals(List.of("§aHome枠の合計上限: 3件（基本枠を含む）", "§7基本2枠なら +1枠（契約中は合計3枠）"),
                SubscriptionGui.entitlementLines(List.of(new EntitlementDefinition(
                        "huskhomes-home-limit", Map.of("limit", "3")))));
    }

    @Test void largerHomePlansShowTheAddedSlotsRelativeToTheUsualTwoSlotBase() {
        assertEquals(List.of("§aHome枠の合計上限: 5件（基本枠を含む）", "§7基本2枠なら +3枠（契約中は合計5枠）"),
                SubscriptionGui.entitlementLines(List.of(new EntitlementDefinition(
                        "huskhomes-home-limit", Map.of("limit", "5")))));
        assertEquals(List.of("§aHome枠の合計上限: 2件（基本枠を含む）"),
                SubscriptionGui.entitlementLines(List.of(new EntitlementDefinition(
                        "huskhomes-home-limit", Map.of("limit", "2")))));
    }

    @Test void zeroPricePlanIsNotPresentedAsPublishedEvenIfItsYamlFlagIsEnabled() {
        assertFalse(HomePlanAdminGui.isPublished(homePlan(true, 0)));
        assertTrue(HomePlanAdminGui.isPublished(homePlan(true, 20)));
        assertFalse(HomePlanAdminGui.isPublished(homePlan(false, 20)));
    }

    private static ProductDefinition product(String id, String group) {
        return new ProductDefinition(id, true, group, id, "CHEST", 0, List.of(),
                "votingplugin", 10, 30L * 86_400_000L, true, false, List.of(), "revision");
    }

    private static HomePlanCatalogEditor.Draft homePlan(boolean enabled, int price) {
        return new HomePlanCatalogEditor.Draft("file", "home_3", enabled, "Home 3", "CHEST", 10,
                List.of(), "vault", price, 30, 3, 0, true, false, "revision");
    }
}

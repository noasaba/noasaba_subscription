package com.noasaba.subscription;

import com.noasaba.subscription.catalog.*;
import com.noasaba.subscription.entitlement.EntitlementRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;

class ProductCatalogTest {
    @TempDir Path temp;
    private ProductDefinition product(String display,int price,long duration,List<EntitlementDefinition> entitlements){
        return new ProductDefinition("supporter",true,"chat",display,"CHEST",10,List.of(display),"vault",price,duration,true,true,entitlements,null);
    }
    @Test void revisionTracksBillingTermsAndEntitlementsButIgnoresDisplay(){
        var permission=new EntitlementDefinition("permission",Map.of("nodes","chat.color"));
        String base=product("First name",10,86_400_000,List.of(permission)).revision();
        assertEquals(base,product("Renamed",10,86_400_000,List.of(permission)).revision());
        assertNotEquals(base,product("First name",11,86_400_000,List.of(permission)).revision());
        assertNotEquals(base,product("First name",10,172_800_000,List.of(permission)).revision());
        assertNotEquals(base,product("First name",10,86_400_000,List.of(new EntitlementDefinition("permission",Map.of("nodes","chat.admin")))).revision());
    }

    @Test void projectionUnionsPermissionsAndKeepsHighestLimit(){
        var registry=EntitlementRegistry.builtIns();
        var projected=registry.project(List.of(new EntitlementDefinition("permission",Map.of("nodes","chat.color")),
                new EntitlementDefinition("huskhomes-home-limit",Map.of("limit","2")),
                new EntitlementDefinition("huskhomes-home-limit",Map.of("limit","4"))),1000).nodes();
        assertEquals(1000L,projected.get("chat.color"));
        assertEquals(1000L,projected.get("huskhomes.max_homes.4"));
        assertFalse(projected.containsKey("huskhomes.max_homes.2"));
    }

    @Test void perPlayerLuckPermsGroupNameIsAlphanumericAndFitsProviderLimit(){
        java.util.UUID id=java.util.UUID.fromString("e1ee6d13-fed7-3fa0-8273-85660a99d031");
        byte[] bytes=java.nio.ByteBuffer.allocate(16).putLong(id.getMostSignificantBits()).putLong(id.getLeastSignificantBits()).array();
        String group="nsu"+new java.math.BigInteger(1,bytes).toString(36);
        assertTrue(group.matches("[a-z0-9]+"));assertTrue(group.length()<=32);assertTrue(group.length()>16);
    }

    @Test void duplicateProductIdIsDisabledWithoutDisablingOtherProducts() throws Exception {
        Path file=temp.resolve("products.yml");
        Files.writeString(file,"""
                schema-version: 1
                products:
                  duplicate:
                    group: chat
                    billing: {provider: vault, price: 1, period: 30d}
                  duplicate:
                    group: chat
                    billing: {provider: vault, price: 2, period: 30d}
                  valid:
                    group: chat
                    billing: {provider: vault, price: 3, period: 30d}
                """);
        ProductCatalog catalog=new ProductCatalogLoader(java.util.Set.of("vault"),EntitlementRegistry.builtIns().types()).load(file.toFile());
        assertFalse(catalog.products().containsKey("duplicate"));assertTrue(catalog.products().containsKey("valid"));
        assertTrue(catalog.warnings().stream().anyMatch(w->w.contains("duplicate product id")));
    }

    @Test void legacyVotePointPriceLoadsAsArkWithoutChangingItsNumericAmount() throws Exception {
        Path file=temp.resolve("legacy-products.yml");
        Files.writeString(file,"""
                schema-version: 1
                products:
                  home_legacy:
                    enabled: true
                    group: homes
                    display: {name: Home, material: CHEST}
                    billing: {provider: votingplugin, price: 12, period: 6d}
                    entitlements:
                      - {type: huskhomes-home-limit, limit: 5}
                """);
        ProductCatalog catalog=new ProductCatalogLoader(java.util.Set.of("vault"),EntitlementRegistry.builtIns().types()).load(file.toFile());
        assertEquals("vault",catalog.products().get("home_legacy").billingProvider());
        assertEquals(12,catalog.products().get("home_legacy").price());
        assertTrue(catalog.warnings().stream().anyMatch(w->w.contains("numeric price is now charged in Ark")));
    }
}

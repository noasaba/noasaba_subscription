package com.noasaba.subscription.catalog;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.*;

class ShopCatalogEditorTest {
    @Test void acceptsAValidDraftAtItsStackBoundary(){
        assertDoesNotThrow(()->ShopCatalogEditor.validateFields("custom_potions",100_000_000,64,64,"Command Brew",List.of("Effect one","Effect two")));
    }

    @Test void rejectsInvalidCategoryPriceAndStackQuantity(){
        assertThrows(IllegalArgumentException.class,()->ShopCatalogEditor.validateFields("Potions",10,1,64,"Potion",List.of()));
        assertThrows(IllegalArgumentException.class,()->ShopCatalogEditor.validateFields("potions",0,1,64,"Potion",List.of()));
        assertThrows(IllegalArgumentException.class,()->ShopCatalogEditor.validateFields("potions",10,65,64,"Potion",List.of()));
    }

    @Test void rejectsUnboundedOrEmptyDisplayContent(){
        assertThrows(IllegalArgumentException.class,()->ShopCatalogEditor.validateFields("general",1,1,64," ",List.of()));
        assertThrows(IllegalArgumentException.class,()->ShopCatalogEditor.validateFields("general",1,1,64,"x".repeat(129),List.of()));
        assertThrows(IllegalArgumentException.class,()->ShopCatalogEditor.validateFields("general",1,1,64,"Item",List.of("line".repeat(33))));
        assertThrows(IllegalArgumentException.class,()->ShopCatalogEditor.validateFields("general",1,1,64,"Item",List.of("1","2","3","4","5","6","7","8","9")));
    }

    @Test void acceptsArkDecimalsAndRejectsLegacyCurrencySelection(){
        assertDoesNotThrow(()->ShopCatalogEditor.validateFields("potions",new BigDecimal("2.50"),"vault",1,64,"Potion",List.of()));
        assertThrows(IllegalArgumentException.class,()->ShopCatalogEditor.validateFields("potions",new BigDecimal("2.50"),"votingplugin",1,64,"Potion",List.of()));
        assertThrows(IllegalArgumentException.class,()->ShopCatalogEditor.validateFields("potions",new BigDecimal("2.1234567"),"vault",1,64,"Potion",List.of()));
    }
}

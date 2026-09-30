package com.noasaba.subscription.catalog;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.*;

class ShopCatalogPriceTest {
    @Test void parsesYamlDecimalPriceWithoutRounding(){
        assertEquals(new BigDecimal("20.5"),ShopCatalogLoader.parsePrice("20.50"));
        assertEquals(new BigDecimal("0.01"),ShopCatalogLoader.parsePrice("0.01"));
        assertThrows(IllegalArgumentException.class,()->ShopCatalogLoader.parsePrice("not-a-price"));
    }
}

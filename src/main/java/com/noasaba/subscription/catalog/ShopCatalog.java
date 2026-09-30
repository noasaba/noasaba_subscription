package com.noasaba.subscription.catalog;

import java.util.Comparator;
import java.util.List;
import java.util.Map;

/** Immutable snapshot of one-time goods. */
public record ShopCatalog(Map<String, ShopProduct> products, List<String> warnings) {
    public ShopCatalog { products = Map.copyOf(products); warnings = List.copyOf(warnings); }
    public static ShopCatalog empty() { return new ShopCatalog(Map.of(), List.of()); }
    public List<ShopProduct> orderedEnabled() {
        return products.values().stream().sorted(Comparator.comparingInt(ShopProduct::order).thenComparing(ShopProduct::id)).toList();
    }
}

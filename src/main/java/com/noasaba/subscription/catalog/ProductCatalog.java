package com.noasaba.subscription.catalog;

import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** Immutable catalog snapshot; a failed load never mutates an installed snapshot. */
public record ProductCatalog(Map<String, ProductDefinition> products, List<String> warnings, long loadedAt) {
    public ProductCatalog {
        products = Map.copyOf(products);
        warnings = List.copyOf(warnings);
    }

    public static ProductCatalog empty() { return new ProductCatalog(Map.of(), List.of(), 0); }
    public Optional<ProductDefinition> find(String id) { return Optional.ofNullable(products.get(id)); }
    public List<ProductDefinition> orderedEnabled() {
        return products.values().stream().filter(ProductDefinition::enabled)
                .sorted(Comparator.comparingInt(ProductDefinition::order).thenComparing(ProductDefinition::id)).toList();
    }
}

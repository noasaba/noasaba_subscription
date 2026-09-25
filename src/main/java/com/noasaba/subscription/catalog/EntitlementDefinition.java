package com.noasaba.subscription.catalog;

import java.util.Map;
import java.util.TreeMap;

/** Immutable provider-specific entitlement data read from products.yml. */
public record EntitlementDefinition(String type, Map<String, String> values) {
    public EntitlementDefinition {
        values = Map.copyOf(new TreeMap<>(values));
    }

    public String canonical() {
        StringBuilder out = new StringBuilder(type);
        new TreeMap<>(values).forEach((key, value) -> out.append('\n').append(key).append('=').append(value));
        return out.toString();
    }
}

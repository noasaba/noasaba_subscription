package com.noasaba.subscription.api;

import java.util.Map;

public record EntitlementView(String type,Map<String,String> values,String description) {
    public EntitlementView { values=Map.copyOf(values); }
}

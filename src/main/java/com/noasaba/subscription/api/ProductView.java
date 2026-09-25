package com.noasaba.subscription.api;

import java.util.List;

public record ProductView(String id,String groupId,String revision,boolean enabled,String displayName,
                         String material,int order,List<String> description,String billingProvider,
                         int price,long periodMillis,boolean autoRenewAllowed,boolean autoRenewDefault,
                         List<EntitlementView> entitlements) {
    public ProductView { description=List.copyOf(description);entitlements=List.copyOf(entitlements); }
}

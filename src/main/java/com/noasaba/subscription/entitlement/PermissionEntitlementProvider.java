package com.noasaba.subscription.entitlement;

import com.noasaba.subscription.catalog.EntitlementDefinition;

import java.util.Arrays;

public final class PermissionEntitlementProvider implements EntitlementProvider {
    @Override public String type(){return "permission";}
    @Override public void validate(EntitlementDefinition definition){
        String raw=definition.values().getOrDefault("nodes","");
        if(nodes(raw).length==0)throw new IllegalArgumentException("permission nodes are required");
        for(String node:nodes(raw))if(!node.matches("[A-Za-z0-9._:-]+"))throw new IllegalArgumentException("invalid permission node "+node);
    }
    @Override public void contribute(EntitlementDefinition definition,long expiry,EntitlementProjection projection){for(String node:nodes(definition.values().get("nodes")))projection.permission(node,expiry);}
    @Override public String describe(EntitlementDefinition definition){return "Permission: "+String.join(", ",nodes(definition.values().get("nodes")));}
    private static String[] nodes(String raw){return Arrays.stream(raw.replace("[","").replace("]","").split(",")).map(String::trim).filter(s->!s.isEmpty()).toArray(String[]::new);}
}

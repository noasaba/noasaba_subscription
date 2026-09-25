package com.noasaba.subscription.entitlement;

import com.noasaba.subscription.catalog.EntitlementDefinition;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class EntitlementRegistry {
    private final Map<String,EntitlementProvider> providers;
    public EntitlementRegistry(List<EntitlementProvider> providers){Map<String,EntitlementProvider> map=new LinkedHashMap<>();for(var provider:providers)if(map.putIfAbsent(provider.type(),provider)!=null)throw new IllegalArgumentException("Duplicate entitlement provider "+provider.type());this.providers=Map.copyOf(map);}
    public static EntitlementRegistry builtIns(){return new EntitlementRegistry(List.of(new PermissionEntitlementProvider(),new HuskHomesHomeLimitProvider(),new HuskHomesPublicHomeProvider()));}
    public java.util.Set<String> types(){return providers.keySet();}
    public EntitlementProvider require(String type){EntitlementProvider provider=providers.get(type);if(provider==null)throw new IllegalArgumentException("Unknown entitlement provider "+type);return provider;}
    public void validate(EntitlementDefinition definition){require(definition.type()).validate(definition);}
    public EntitlementProjection project(List<EntitlementDefinition> definitions,long expiry){EntitlementProjection projection=new EntitlementProjection();for(var definition:definitions){EntitlementProvider provider=require(definition.type());provider.validate(definition);provider.contribute(definition,expiry,projection);}return projection;}
    public void contribute(EntitlementDefinition definition,long expiry,EntitlementProjection projection){EntitlementProvider provider=require(definition.type());provider.validate(definition);provider.contribute(definition,expiry,projection);}
    public List<String> describe(List<EntitlementDefinition> definitions){return definitions.stream().map(definition->require(definition.type()).describe(definition)).toList();}
}

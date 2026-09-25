package com.noasaba.subscription.entitlement;

import com.noasaba.subscription.catalog.EntitlementDefinition;

public final class HuskHomesHomeLimitProvider implements EntitlementProvider {
    @Override public String type(){return "huskhomes-home-limit";}
    @Override public void validate(EntitlementDefinition definition){positiveLimit(definition);}
    @Override public void contribute(EntitlementDefinition definition,long expiry,EntitlementProjection projection){projection.homeLimit(positiveLimit(definition),expiry);}
    @Override public String describe(EntitlementDefinition definition){return "Homeを最大"+positiveLimit(definition)+"件利用できます";}
    private static int positiveLimit(EntitlementDefinition d){try{int n=Integer.parseInt(d.values().getOrDefault("limit","0"));if(n>0)return n;}catch(NumberFormatException ignored){}throw new IllegalArgumentException("Home limit must be positive");}
}

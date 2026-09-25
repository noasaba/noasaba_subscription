package com.noasaba.subscription.entitlement;

import java.util.HashMap;
import java.util.Map;

/** Aggregates permission unions and maximum numeric capabilities across product groups. */
public final class EntitlementProjection {
    private final Map<String, Long> permissions = new HashMap<>();
    private int homeLimit;
    private long homeExpiry;
    private int publicLimit;
    private long publicExpiry;

    public void permission(String node, long expiry) { permissions.merge(node,expiry,Math::max); }
    public void homeLimit(int value,long expiry) { if(value>homeLimit){homeLimit=value;homeExpiry=expiry;} else if(value==homeLimit)homeExpiry=Math.max(homeExpiry,expiry); }
    public void publicHomeLimit(int value,long expiry) { if(value>publicLimit){publicLimit=value;publicExpiry=expiry;} else if(value==publicLimit)publicExpiry=Math.max(publicExpiry,expiry); }
    public Map<String,Long> nodes() {
        Map<String,Long> result=new HashMap<>(permissions);
        if(homeLimit>0)result.put("huskhomes.max_homes."+homeLimit,homeExpiry);
        if(publicLimit>0)result.put("huskhomes.max_public_homes."+publicLimit,publicExpiry);
        return Map.copyOf(result);
    }
}

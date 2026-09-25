package com.noasaba.subscription.entitlement;

import com.noasaba.subscription.catalog.EntitlementDefinition;

import java.util.List;

public interface EntitlementProvider {
    String type();
    void validate(EntitlementDefinition definition);
    void contribute(EntitlementDefinition definition,long expiry,EntitlementProjection projection);
    String describe(EntitlementDefinition definition);
}

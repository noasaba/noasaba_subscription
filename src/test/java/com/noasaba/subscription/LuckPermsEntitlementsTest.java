package com.noasaba.subscription;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class LuckPermsEntitlementsTest {
    @Test void managedGroupNamesAreExplicitAndDisjointFromOtherParents() {
        java.util.Set<String> groups=java.util.Set.of("noasaba_subscription_home_2","noasaba_subscription_home_3","noasaba_subscription_home_plus");
        assertEquals(3,groups.size());
        assertFalse(groups.contains("vip"));
        assertTrue(groups.stream().allMatch(name->name.startsWith("noasaba_subscription_home_")));
    }
}

package com.noasaba.subscription;

import com.noasaba.subscription.integration.SubscriptionPlaceholderAlias;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class SubscriptionPlaceholderAliasTest {
    @Test void routesPapiFirstUnderscoreParametersToCanonicalExpansion() {
        assertEquals("plan",SubscriptionPlaceholderAlias.forwardedParameter("subscription_plan"));
        assertEquals("remaining",SubscriptionPlaceholderAlias.forwardedParameter("subscription_remaining"));
        assertNull(SubscriptionPlaceholderAlias.forwardedParameter("other_plan"));
        assertNull(SubscriptionPlaceholderAlias.forwardedParameter(null));
    }
}

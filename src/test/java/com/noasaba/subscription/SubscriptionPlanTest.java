package com.noasaba.subscription;

import com.noasaba.subscription.domain.SubscriptionPlan;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class SubscriptionPlanTest {
    @Test void durationUsesRealTimeDaysAndUnsetPriceCannotBePurchased() {
        SubscriptionPlan plan=new SubscriptionPlan("home_2",true,30,0,2,0);
        assertEquals(2_592_000_000L,plan.durationMillis());
        assertFalse(plan.purchasable());
    }
}

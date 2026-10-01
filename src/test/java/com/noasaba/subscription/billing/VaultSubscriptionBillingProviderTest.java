package com.noasaba.subscription.billing;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.*;

class VaultSubscriptionBillingProviderTest {
    @Test void onlyWholeEconomyUnitsCanFundIntegerPricedSubscriptions() {
        assertEquals(10_000, VaultSubscriptionBillingProvider.wholeUnits(new BigDecimal("10000.00")));
        assertEquals(9_999, VaultSubscriptionBillingProvider.wholeUnits(new BigDecimal("9999.99")));
        assertThrows(IllegalStateException.class,
                () -> VaultSubscriptionBillingProvider.wholeUnits(new BigDecimal("2147483648")));
        assertThrows(IllegalStateException.class, () -> VaultSubscriptionBillingProvider.wholeUnits(null));
    }
}

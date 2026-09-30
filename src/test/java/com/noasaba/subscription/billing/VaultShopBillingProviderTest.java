package com.noasaba.subscription.billing;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.*;

class VaultShopBillingProviderTest {
    @Test
    void amountPrecisionFollowsVaultAndCapsUnlimitedAtSixDigits() {
        assertTrue(VaultShopBillingProvider.supportsAmount(new BigDecimal("15"), 0));
        assertTrue(VaultShopBillingProvider.supportsAmount(new BigDecimal("15.20"), 2));
        assertFalse(VaultShopBillingProvider.supportsAmount(new BigDecimal("15.201"), 2));
        assertTrue(VaultShopBillingProvider.supportsAmount(new BigDecimal("0.123456"), -1));
        assertFalse(VaultShopBillingProvider.supportsAmount(new BigDecimal("0.1234567"), -1));
        assertFalse(VaultShopBillingProvider.supportsAmount(new BigDecimal("1"), -2));
        assertFalse(VaultShopBillingProvider.supportsAmount(BigDecimal.ZERO, 2));
        assertFalse(VaultShopBillingProvider.supportsAmount(new BigDecimal("9007199254740993"), 0));
    }

    @Test
    void onlyVaultTransactionSuccessIsAProvenSuccessfulDebit() {
        assertEquals(BillingResult.SUCCESS,
                VaultShopBillingProvider.resultFromResponse(new FakeResponse(true)));
        assertEquals(BillingResult.AMBIGUOUS,
                VaultShopBillingProvider.resultFromResponse(new FakeResponse(false)));
        assertEquals(BillingResult.AMBIGUOUS,
                VaultShopBillingProvider.resultFromResponse(null));
        assertThrows(IllegalStateException.class,
                () -> VaultShopBillingProvider.resultFromResponse(new ThrowingResponse()));
    }

    @Test
    void balanceRejectsMissingAndNonFiniteProviderValues() {
        assertEquals(new BigDecimal("12.5"), VaultShopBillingProvider.balanceFrom(12.5d));
        assertThrows(IllegalStateException.class, () -> VaultShopBillingProvider.balanceFrom(null));
        assertThrows(IllegalStateException.class, () -> VaultShopBillingProvider.balanceFrom(Double.NaN));
        assertThrows(IllegalStateException.class, () -> VaultShopBillingProvider.balanceFrom(Double.POSITIVE_INFINITY));
    }

    public static final class FakeResponse {
        private final boolean success;

        public FakeResponse(boolean success) {
            this.success = success;
        }

        public boolean transactionSuccess() {
            return success;
        }
    }

    public static final class ThrowingResponse {
        public boolean transactionSuccess() {
            throw new IllegalStateException("provider failure");
        }
    }
}

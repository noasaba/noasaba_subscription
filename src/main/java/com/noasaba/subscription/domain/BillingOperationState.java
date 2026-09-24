package com.noasaba.subscription.domain;

public enum BillingOperationState {
    PREPARED, DEBITTING, DEBITED, SUBSCRIPTION_UPDATED, ENTITLEMENT_PENDING, COMPLETED,
    INSUFFICIENT_FUNDS, FAILED, AMBIGUOUS
}

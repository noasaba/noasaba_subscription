package com.noasaba.subscription.domain;

public enum BillingOperationState {
    PREPARED, DEBITTING, DEBITED, SUBSCRIPTION_UPDATED, ENTITLEMENT_PENDING, COMPLETED,
    INSUFFICIENT_FUNDS, FAILED, AMBIGUOUS;

    /** States that may safely follow this durable billing boundary. */
    public boolean canTransitionTo(BillingOperationState target) {
        return switch (this) {
            case PREPARED -> target == DEBITTING || target == FAILED;
            case DEBITTING -> target == DEBITED || target == INSUFFICIENT_FUNDS
                    || target == FAILED || target == AMBIGUOUS;
            case DEBITED -> target == SUBSCRIPTION_UPDATED || target == ENTITLEMENT_PENDING
                    || target == COMPLETED;
            case SUBSCRIPTION_UPDATED -> target == ENTITLEMENT_PENDING || target == COMPLETED;
            case ENTITLEMENT_PENDING -> target == COMPLETED;
            case AMBIGUOUS -> target == DEBITED || target == FAILED;
            case COMPLETED, INSUFFICIENT_FUNDS, FAILED -> false;
        };
    }
}

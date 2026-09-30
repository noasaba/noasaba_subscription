package com.noasaba.subscription.domain;

import java.util.Set;

public enum ShopOrderState {
    PREPARED, DEBITTING, DELIVERY_PENDING, DELIVERING, COMPLETED, INSUFFICIENT_FUNDS, FAILED, AMBIGUOUS, MANUAL_REVIEW;

    public boolean canTransitionTo(ShopOrderState target) {
        return switch (this) {
            case PREPARED -> Set.of(DEBITTING, FAILED, MANUAL_REVIEW).contains(target);
            case DEBITTING -> Set.of(DELIVERY_PENDING, INSUFFICIENT_FUNDS, FAILED, AMBIGUOUS, MANUAL_REVIEW).contains(target);
            case DELIVERY_PENDING -> Set.of(DELIVERING, MANUAL_REVIEW, FAILED).contains(target);
            case DELIVERING -> Set.of(COMPLETED, DELIVERY_PENDING, MANUAL_REVIEW).contains(target);
            case AMBIGUOUS, MANUAL_REVIEW -> Set.of(FAILED, COMPLETED, DELIVERY_PENDING).contains(target);
            case COMPLETED, INSUFFICIENT_FUNDS, FAILED -> false;
        };
    }
}

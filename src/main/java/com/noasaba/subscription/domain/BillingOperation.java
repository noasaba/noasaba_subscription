package com.noasaba.subscription.domain;

import java.util.UUID;

public record BillingOperation(String operationId, UUID playerId, String operationType,
                               String planId, int amount, BillingOperationState state,
                               long createdAt, long updatedAt, String errorCode, String metadata) { }

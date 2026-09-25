package com.noasaba.subscription.domain;

import java.util.UUID;

public record BillingOperation(String operationId, UUID playerId, String subscriptionId,
                               String groupId, String productId, String productRevision,
                               String billingProvider, String operationType, int amount,
                               BillingOperationState state, long createdAt, long updatedAt,
                               String errorCode, String metadata) {
    public BillingOperation(String operationId, UUID playerId, String operationType,
                            String planId, int amount, BillingOperationState state,
                            long createdAt, long updatedAt, String errorCode, String metadata) {
        this(operationId,playerId,null,"homes",planId,"legacy-v2","votingplugin",operationType,
                amount,state,createdAt,updatedAt,errorCode,metadata);
    }
    public String planId() { return productId; }
}

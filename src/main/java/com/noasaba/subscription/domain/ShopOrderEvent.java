package com.noasaba.subscription.domain;

import java.util.UUID;

/** Append-only audit event for an order transition or staff resolution. */
public record ShopOrderEvent(long eventId, String orderId, UUID actorId, String actorName,
                             String eventType, ShopOrderState fromState, ShopOrderState toState,
                             String reason, long createdAt) { }

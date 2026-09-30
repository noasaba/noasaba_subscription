package com.noasaba.subscription.domain;

import java.util.UUID;
import java.math.BigDecimal;

public record ShopOrder(String orderId, UUID playerId, String productId, String productRevision,
                        String billingProvider, BigDecimal price, ShopOrderState state, String itemSnapshot,
                        long createdAt, long updatedAt, String errorCode) {
    public ShopOrder(String orderId,UUID playerId,String productId,String productRevision,String billingProvider,
                     int price,ShopOrderState state,String itemSnapshot,long createdAt,long updatedAt,String errorCode){
        this(orderId,playerId,productId,productRevision,billingProvider,BigDecimal.valueOf(price),state,itemSnapshot,createdAt,updatedAt,errorCode);
    }
    public ShopOrder { price=price.stripTrailingZeros(); }
}

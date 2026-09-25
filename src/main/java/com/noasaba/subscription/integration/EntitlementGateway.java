package com.noasaba.subscription.integration;

import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.Collection;
import com.noasaba.subscription.domain.Subscription;

public interface EntitlementGateway {
    CompletableFuture<Void> apply(UUID player, String planId, long expiryMillis);
    CompletableFuture<Void> removeManaged(UUID player);
    default CompletableFuture<Void> reconcile(UUID player,Collection<Subscription> subscriptions) {
        var active=subscriptions.stream().filter(s->s.status()==com.noasaba.subscription.domain.SubscriptionStatus.ACTIVE
                ||s.status()==com.noasaba.subscription.domain.SubscriptionStatus.PAID_PENDING_ENTITLEMENT)
                .filter(s->s.periodEnd()>System.currentTimeMillis()).toList();
        if(active.isEmpty())return removeManaged(player);
        if(active.size()==1){var subscription=active.get(0);return apply(player,subscription.productId(),subscription.periodEnd());}
        return CompletableFuture.failedFuture(new UnsupportedOperationException("Entitlement gateway must support multiple groups"));
    }
}

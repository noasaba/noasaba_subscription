package com.noasaba.subscription.integration;

import com.noasaba.subscription.catalog.EntitlementSnapshotCodec;
import com.noasaba.subscription.domain.Subscription;
import com.noasaba.subscription.domain.SubscriptionStatus;
import com.noasaba.subscription.entitlement.EntitlementRegistry;
import net.luckperms.api.LuckPerms;
import net.luckperms.api.model.group.Group;
import net.luckperms.api.node.types.InheritanceNode;
import net.luckperms.api.node.types.PermissionNode;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.CompletableFuture;

/** Projects accepted subscription snapshots into UUID-owned LuckPerms groups. */
public final class LuckPermsEntitlements implements EntitlementGateway {
    private final LuckPerms luckPerms;
    private final EntitlementRegistry registry=EntitlementRegistry.builtIns();
    private final java.util.concurrent.ConcurrentHashMap<UUID,CompletableFuture<Void>> queues=new java.util.concurrent.ConcurrentHashMap<>();
    public LuckPermsEntitlements(LuckPerms luckPerms) { this.luckPerms=luckPerms; }

    @Override public CompletableFuture<Void> reconcile(UUID player,Collection<Subscription> subscriptions) {
        List<Subscription> snapshot=List.copyOf(subscriptions);CompletableFuture<Void> result=new CompletableFuture<>();
        queues.compute(player,(id,previous)->{
            CompletableFuture<Void> gate=previous==null?CompletableFuture.completedFuture(null):previous.handle((v,e)->null);
            CompletableFuture<Void> task=gate.thenCompose(ignored->project(id,snapshot));
            task.whenComplete((v,error)->{if(error==null)result.complete(null);else result.completeExceptionally(error);});
            CompletableFuture<Void> tail=task.handle((v,e)->null);tail.whenComplete((v,e)->queues.remove(id,tail));return tail;
        });
        return result;
    }

    private CompletableFuture<Void> project(UUID player,Collection<Subscription> subscriptions) {
        long now=System.currentTimeMillis();
        var active=subscriptions.stream().filter(s->(s.status()==SubscriptionStatus.ACTIVE||s.status()==SubscriptionStatus.PAID_PENDING_ENTITLEMENT)
                &&s.periodEnd()>now).toList();
        var projection=new com.noasaba.subscription.entitlement.EntitlementProjection();
        try { for(var subscription:active) for(var definition:EntitlementSnapshotCodec.decode(subscription.entitlementsSnapshot()))
                registry.contribute(definition,subscription.periodEnd(),projection); }
        catch(RuntimeException invalid){return CompletableFuture.failedFuture(invalid);}
        String groupName=managedGroup(player);
        return luckPerms.getGroupManager().loadGroup(groupName).thenCompose(optional->{
            CompletableFuture<Group> groupFuture=optional.<CompletableFuture<Group>>map(CompletableFuture::completedFuture)
                    .orElseGet(()->luckPerms.getGroupManager().createAndLoadGroup(groupName));
            return groupFuture.thenCompose(group->luckPerms.getGroupManager().modifyGroup(groupName,managed->{
                managed.data().clear(node->node instanceof PermissionNode);
                projection.nodes().forEach((permission,expiry)->managed.data().add(PermissionNode.builder(permission).expiry(Instant.ofEpochMilli(expiry)).build()));
            })).thenCompose(updated->luckPerms.getUserManager().loadUser(player)).thenCompose(user->{
                user.data().clear(node->node.getKey().equals("group."+groupName)
                        || Set.of("group.noasaba_subscription_home_2","group.noasaba_subscription_home_3","group.noasaba_subscription_home_plus").contains(node.getKey()));
                if(!projection.nodes().isEmpty())user.data().add(InheritanceNode.builder(groupName).build());
                return luckPerms.getUserManager().saveUser(user).thenApply(ignored->null);
            });
        });
    }

    @Override public CompletableFuture<Void> apply(UUID player,String productId,long expiryMillis) {
        return CompletableFuture.failedFuture(new UnsupportedOperationException("Plan-based entitlement apply is no longer supported"));
    }
    @Override public CompletableFuture<Void> removeManaged(UUID player) { return reconcile(player,List.of()); }
    private static String managedGroup(UUID player){
        byte[] bytes=java.nio.ByteBuffer.allocate(16).putLong(player.getMostSignificantBits()).putLong(player.getLeastSignificantBits()).array();
        return "nsu"+new java.math.BigInteger(1,bytes).toString(36);
    }
}

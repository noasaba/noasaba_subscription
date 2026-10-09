package com.noasaba.subscription.service;

import com.noasaba.subscription.BukkitTestServer;
import com.noasaba.subscription.billing.BillingProvider;
import com.noasaba.subscription.billing.BillingResult;
import com.noasaba.subscription.billing.ShopBillingProvider;
import com.noasaba.subscription.catalog.ShopCatalog;
import com.noasaba.subscription.catalog.ShopProduct;
import com.noasaba.subscription.domain.ShopOrder;
import com.noasaba.subscription.domain.ShopOrderState;
import com.noasaba.subscription.domain.BillingOperation;
import com.noasaba.subscription.domain.BillingOperationState;
import com.noasaba.subscription.integration.EntitlementGateway;
import com.noasaba.subscription.storage.Database;
import com.noasaba.subscription.storage.OperationRepository;
import com.noasaba.subscription.storage.ShopOrderRepository;
import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class ShopServiceTest {
    @TempDir Path temp;

    @BeforeAll static void installBukkit() {
        BukkitTestServer.install();
    }

    @Test void successfulDebitCreatesDurableDeliveryOrder() throws Exception {
        FakeBilling provider=new FakeBilling(30,BillingResult.SUCCESS);
        try(Database db=new Database(temp.toFile())){
            ShopService service=service(db,provider,1_000);
            ShopOrder order=service.purchase(UUID.randomUUID(),"stone","r1").get(5,TimeUnit.SECONDS);
            assertEquals(ShopOrderState.DELIVERY_PENDING,order.state());
            assertEquals(1,provider.debits.get());
            assertEquals(List.of("stone"),new ShopOrderRepository(db).forPlayer(order.playerId()).stream().map(ShopOrder::productId).toList());
            assertEquals(List.of(ShopOrderState.PREPARED,ShopOrderState.DEBITTING,ShopOrderState.DELIVERY_PENDING),
                    new ShopOrderRepository(db).eventsFor(order.orderId()).stream().map(e->e.toState()).toList());
        }
    }

    @Test void repeatedCheckoutCannotChargeAgainUntilPreviousDeliveryCompletes() throws Exception {
        FakeBilling provider=new FakeBilling(30,BillingResult.SUCCESS);UUID player=UUID.randomUUID();
        try(Database db=new Database(temp.toFile())){
            ShopService service=service(db,provider,1_000);
            ShopOrder first=service.purchase(player,"stone","r1").get(5,TimeUnit.SECONDS);
            var repeated=assertThrows(java.util.concurrent.ExecutionException.class,
                    ()->service.purchase(player,"stone","r1").get(5,TimeUnit.SECONDS));
            assertTrue(root(repeated).getMessage().contains("配送待ち"));
            assertEquals(1,provider.debits.get());
            assertEquals(1,new ShopOrderRepository(db).forPlayer(player).size());

            assertTrue(service.beginDelivery(first));
            service.markDelivering(first.orderId()).get(5,TimeUnit.SECONDS);
            var whileDelivering=assertThrows(java.util.concurrent.ExecutionException.class,
                    ()->service.purchase(player,"stone","r1").get(5,TimeUnit.SECONDS));
            assertTrue(root(whileDelivering).getMessage().contains("配送待ち"));
            assertEquals(1,provider.debits.get(),"a second purchase must remain blocked during inventory delivery");
            service.completeDelivery(first.orderId()).get(5,TimeUnit.SECONDS);
            assertEquals(ShopOrderState.DELIVERY_PENDING,service.purchase(player,"stone","r1").get(5,TimeUnit.SECONDS).state(),
                    "a new intentional purchase is allowed after the earlier order is fully delivered");
            assertEquals(2,provider.debits.get());
        }
    }

    @Test void pendingDeliveryBlocksEditedRevisionOfSameSkuUntilClaimed() throws Exception {
        FakeBilling provider=new FakeBilling(30,BillingResult.SUCCESS);UUID player=UUID.randomUUID();
        try(Database db=new Database(temp.toFile())){
            ShopService service=service(db,provider,1_000);
            service.purchase(player,"stone","r1").get(5,TimeUnit.SECONDS);
            ShopProduct original=service.catalog().products().get("stone");
            service.updateCatalog(new ShopCatalog(Map.of("stone",new ShopProduct(original.id(),original.itemId(),original.category(),
                    original.name(),original.description(),original.price(),original.billingProvider(),original.quantity(),original.order(),"r2",original.item())),List.of()));
            var changed=assertThrows(java.util.concurrent.ExecutionException.class,
                    ()->service.purchase(player,"stone","r2").get(5,TimeUnit.SECONDS));
            assertTrue(root(changed).getMessage().contains("配送待ち"));
            assertEquals(1,provider.debits.get());
            assertEquals(1,new ShopOrderRepository(db).forPlayer(player).size());
        }
    }

    @Test void manualResolutionHistoryRetainsTheActualProvider() throws Exception {
        UUID player=UUID.randomUUID();long now=System.currentTimeMillis();
        try(Database db=new Database(temp.toFile())){
            ShopOrderRepository orders=new ShopOrderRepository(db);
            ShopOrder ambiguous=new ShopOrder("vault-order",player,"goods","r1","vault",new java.math.BigDecimal("2.50"),
                    ShopOrderState.AMBIGUOUS,"snapshot",now,now,"DEBIT_TIMEOUT");
            assertTrue(orders.insert(ambiguous));
            orders.resolveManual("vault-order","charged-undelivered",UUID.randomUUID(),"operator","provider record confirms debit; inventory empty");
            try(var c=db.connection();var p=c.prepareStatement("SELECT billing_provider FROM history WHERE event_type='SHOP_ADMIN_RESOLUTION' AND player_uuid=?")){
                p.setString(1,player.toString());try(var rs=p.executeQuery()){assertTrue(rs.next());assertEquals("vault",rs.getString(1));}
            }
        }
    }

    @Test void deliveryReservationEndsWhenDurableDeliveringTransitionCompletes() throws Exception {
        FakeBilling provider=new FakeBilling(30,BillingResult.SUCCESS);
        try(Database db=new Database(temp.toFile())){
            ShopService service=service(db,provider,1_000);
            ShopOrder order=service.purchase(UUID.randomUUID(),"stone","r1").get(5,TimeUnit.SECONDS);
            assertTrue(service.beginDelivery(order));
            assertFalse(service.beginDelivery(order),"duplicate callback must not race the durable transition");
            service.markDelivering(order.orderId()).get(5,TimeUnit.SECONDS);

            // A callback holding a stale DELIVERY_PENDING snapshot can reserve again, but
            // the persisted compare-and-set rejects it before any inventory mutation.
            assertTrue(service.beginDelivery(order));
            assertThrows(java.util.concurrent.ExecutionException.class,
                    ()->service.markDelivering(order.orderId()).get(5,TimeUnit.SECONDS));
            service.cancelDeliveryAttempt(order.orderId());
            assertEquals(ShopOrderState.DELIVERING,new ShopOrderRepository(db).find(order.orderId()).orElseThrow().state());
        }
    }

    @Test void insufficientBalanceDoesNotDebitAndPersistsTerminalOrder() throws Exception {
        FakeBilling provider=new FakeBilling(0,BillingResult.SUCCESS);
        try(Database db=new Database(temp.toFile())){
            ShopService service=service(db,provider,1_000);UUID player=UUID.randomUUID();
            var error=assertThrows(java.util.concurrent.ExecutionException.class,()->service.purchase(player,"stone","r1").get(5,TimeUnit.SECONDS));
            assertInstanceOf(ShopService.ShopPaymentException.class,error.getCause());
            assertEquals(0,provider.debits.get());
            assertEquals(ShopOrderState.INSUFFICIENT_FUNDS,new ShopOrderRepository(db).forPlayer(player).getFirst().state());
        }
    }

    @Test void ambiguousDebitPersistentlyBlocksAnotherShopOrder() throws Exception {
        FakeBilling provider=new FakeBilling(30,BillingResult.AMBIGUOUS);
        try(Database db=new Database(temp.toFile())){
            ShopService service=service(db,provider,1_000);UUID player=UUID.randomUUID();
            var first=assertThrows(java.util.concurrent.ExecutionException.class,()->service.purchase(player,"stone","r1").get(5,TimeUnit.SECONDS));
            assertEquals(ShopOrderState.AMBIGUOUS,((ShopService.ShopPaymentException)first.getCause()).order().state());
            var second=assertThrows(java.util.concurrent.ExecutionException.class,()->service.purchase(player,"stone","r1").get(5,TimeUnit.SECONDS));
            assertTrue(root(second).getMessage().contains("unresolved"));
            assertEquals(1,provider.debits.get());
            assertEquals(1,new ShopOrderRepository(db).forPlayer(player).size());
        }
    }

    @Test void ambiguousDebitCannotBeResolvedAsAlreadyDeliveredAndResolutionIsAudited() throws Exception {
        FakeBilling provider=new FakeBilling(30,BillingResult.AMBIGUOUS);UUID player=UUID.randomUUID();
        try(Database db=new Database(temp.toFile())){
            ShopService service=service(db,provider,1_000);
            var failure=assertThrows(java.util.concurrent.ExecutionException.class,()->service.purchase(player,"stone","r1").get(5,TimeUnit.SECONDS));
            String id=((ShopService.ShopPaymentException)failure.getCause()).order().orderId();
            var impossible=assertThrows(java.util.concurrent.ExecutionException.class,
                    ()->service.resolveManual(id,"charged-delivered",UUID.randomUUID(),"admin","provider lookup not found").get(5,TimeUnit.SECONDS));
            assertTrue(root(impossible).getMessage().contains("inconsistent"));
            assertEquals(ShopOrderState.AMBIGUOUS,new ShopOrderRepository(db).find(id).orElseThrow().state());

            ShopOrder resolved=service.resolveManual(id,"charged-undelivered",UUID.randomUUID(),"admin","provider record confirms debit; inventory inspected empty").get(5,TimeUnit.SECONDS);
            assertEquals(ShopOrderState.DELIVERY_PENDING,resolved.state());
            assertEquals(1,provider.debits.get());
            try(var c=db.connection();var p=c.prepareStatement("SELECT COUNT(*) FROM history WHERE event_type='SHOP_ADMIN_RESOLUTION' AND metadata LIKE ?")){
                p.setString(1,"%order="+id+";%");try(var r=p.executeQuery()){assertTrue(r.next());assertEquals(1,r.getInt(1));}
            }
        }
    }

    @Test void deliveryReviewCannotBeResolvedAsNotChargedAndRequiresDeliveryEvidence() throws Exception {
        FakeBilling provider=new FakeBilling(30,BillingResult.SUCCESS);UUID player=UUID.randomUUID();
        try(Database db=new Database(temp.toFile())){
            ShopService service=service(db,provider,1_000);
            ShopOrder order=service.purchase(player,"stone","r1").get(5,TimeUnit.SECONDS);
            service.markDelivering(order.orderId()).get(5,TimeUnit.SECONDS);
            service.manualReview(order.orderId(),"PLAYER_DATA_SAVE_FAILED").get(5,TimeUnit.SECONDS);

            var held=assertThrows(java.util.concurrent.ExecutionException.class,()->service.purchase(player,"stone","r1").get(5,TimeUnit.SECONDS));
            assertTrue(root(held).getMessage().contains("未解決の配送注文"));assertEquals(1,provider.debits.get());

            var unpaid=assertThrows(java.util.concurrent.ExecutionException.class,
                    ()->service.resolveManual(order.orderId(),"not-charged",UUID.randomUUID(),"admin","inventory inspected").get(5,TimeUnit.SECONDS));
            assertTrue(root(unpaid).getMessage().contains("inconsistent"));
            assertEquals(ShopOrderState.DELIVERY_PENDING,service.resolveManual(order.orderId(),"charged-undelivered",UUID.randomUUID(),"admin","confirmed no item inserted").get(5,TimeUnit.SECONDS).state());
            service.markDelivering(order.orderId()).get(5,TimeUnit.SECONDS);
            service.manualReview(order.orderId(),"PLAYER_DATA_SAVE_FAILED").get(5,TimeUnit.SECONDS);
            assertEquals(ShopOrderState.COMPLETED,service.resolveManual(order.orderId(),"charged-delivered",UUID.randomUUID(),"admin","inventory contains full order quantity").get(5,TimeUnit.SECONDS).state());
            assertEquals(1,provider.debits.get());
        }
    }

    @Test void manualResolutionRequiresAndPersistsEvidence() throws Exception {
        FakeBilling provider=new FakeBilling(30,BillingResult.AMBIGUOUS);UUID player=UUID.randomUUID();
        try(Database db=new Database(temp.toFile())){
            ShopService service=service(db,provider,1_000);
            var failure=assertThrows(java.util.concurrent.ExecutionException.class,()->service.purchase(player,"stone","r1").get(5,TimeUnit.SECONDS));
            String id=((ShopService.ShopPaymentException)failure.getCause()).order().orderId();
            var missing=assertThrows(java.util.concurrent.ExecutionException.class,()->service.resolveManual(id,"not-charged",UUID.randomUUID(),"admin"," ").get(5,TimeUnit.SECONDS));
            assertTrue(root(missing).getMessage().contains("evidence"));
            assertEquals(ShopOrderState.AMBIGUOUS,new ShopOrderRepository(db).find(id).orElseThrow().state());
            service.resolveManual(id,"not-charged",UUID.randomUUID(),"admin","provider record: no matching debit; checked at 2026-09-30T10:00Z").get(5,TimeUnit.SECONDS);
            assertTrue(new ShopOrderRepository(db).eventsFor(id).getLast().reason().contains("provider record: no matching debit"));
        }
    }

    @Test void ambiguousSubscriptionOperationBlocksShopDebit() throws Exception {
        FakeBilling provider=new FakeBilling(30,BillingResult.SUCCESS);UUID player=UUID.randomUUID();long now=System.currentTimeMillis();
        try(Database db=new Database(temp.toFile())){
            new OperationRepository(db).insert(new BillingOperation("subscription-ambiguous",player,"PURCHASE","home_2",10,
                    BillingOperationState.AMBIGUOUS,now,now,"DEBIT_RESULT_UNKNOWN",null));
            ShopService service=service(db,provider,1_000);
            var blocked=assertThrows(java.util.concurrent.ExecutionException.class,()->service.purchase(player,"stone","r1").get(5,TimeUnit.SECONDS));
            assertTrue(root(blocked).getMessage().contains("subscription or shop payment is unresolved"));
            assertEquals(0,provider.debits.get());assertTrue(new ShopOrderRepository(db).forPlayer(player).isEmpty());
        }
    }

    @Test void timedOutDebitIsNotCanceledOrRetriedEvenIfItsLateResultArrivesAfterRestart() throws Exception {
        FakeBilling provider=new FakeBilling(30,BillingResult.SUCCESS);provider.pendingDebit=new CompletableFuture<>();
        UUID player=UUID.randomUUID();String orderId;
        try(Database db=new Database(temp.toFile())){
            ShopService service=service(db,provider,40);
            var first=assertThrows(java.util.concurrent.ExecutionException.class,()->service.purchase(player,"stone","r1").get(5,TimeUnit.SECONDS));
            assertEquals(ShopOrderState.AMBIGUOUS,((ShopService.ShopPaymentException)first.getCause()).order().state());
            assertEquals(1,provider.debits.get());assertFalse(provider.pendingDebit.isCancelled(),"timeout bounds our wait; it does not claim the provider operation was canceled");
            orderId=new ShopOrderRepository(db).forPlayer(player).getFirst().orderId();
        }
        // A timed-out request is still owned by its provider. Completing it late must not
        // rewrite the order or trigger another debit, including after a process restart.
        provider.pendingDebit.complete(BillingResult.SUCCESS);
        try(Database reopened=new Database(temp.toFile())){
            ShopService restarted=service(reopened,provider,40);
            var second=assertThrows(java.util.concurrent.ExecutionException.class,()->restarted.purchase(player,"stone","r1").get(5,TimeUnit.SECONDS));
            assertTrue(root(second).getMessage().contains("unresolved"));
            assertEquals(1,provider.debits.get());
            assertEquals(ShopOrderState.AMBIGUOUS,new ShopOrderRepository(reopened).find(orderId).orElseThrow().state());
        }
    }

    @Test void timedOutBalanceLookupDoesNotStartDebitAndCanBeRetried() throws Exception {
        FakeBilling provider=new FakeBilling(30,BillingResult.SUCCESS);provider.balanceRequest=new CompletableFuture<>();
        try(Database db=new Database(temp.toFile())){
            ShopService service=service(db,provider,40);UUID player=UUID.randomUUID();
            var first=assertThrows(java.util.concurrent.ExecutionException.class,()->service.purchase(player,"stone","r1").get(5,TimeUnit.SECONDS));
            assertEquals(ShopOrderState.FAILED,((ShopService.ShopPaymentException)first.getCause()).order().state());
            assertEquals(0,provider.debits.get());
            provider.balanceRequest=CompletableFuture.completedFuture(30);
            assertEquals(ShopOrderState.DELIVERY_PENDING,service.purchase(player,"stone","r1").get(5,TimeUnit.SECONDS).state());
            assertEquals(1,provider.debits.get());
        }
    }

    @Test void manualResolutionWaitsForTimedOutShopDebitToSettleSuccessfully() throws Exception {
        FakeBilling provider=new FakeBilling(30,BillingResult.SUCCESS);provider.pendingDebit=new CompletableFuture<>();UUID player=UUID.randomUUID();
        try(Database db=new Database(temp.toFile())){
            ShopService service=service(db,provider,40);
            var timeout=assertThrows(java.util.concurrent.ExecutionException.class,()->service.purchase(player,"stone","r1").get(5,TimeUnit.SECONDS));
            String orderId=((ShopService.ShopPaymentException)timeout.getCause()).order().orderId();

            var blocked=assertThrows(java.util.concurrent.ExecutionException.class,()->service.resolveManual(orderId,"not-charged",UUID.randomUUID(),"admin","balance checked while withdraw was still queued").get(5,TimeUnit.SECONDS));
            assertTrue(root(blocked).getMessage().contains("still running"));
            assertEquals(ShopOrderState.AMBIGUOUS,new ShopOrderRepository(db).find(orderId).orElseThrow().state());

            provider.pendingDebit.complete(BillingResult.SUCCESS);
            ShopOrder resolved=service.resolveManual(orderId,"charged-undelivered",UUID.randomUUID(),"admin","provider request settled; provider records confirm debit").get(5,TimeUnit.SECONDS);
            assertEquals(ShopOrderState.DELIVERY_PENDING,resolved.state());
            assertEquals(1,provider.debits.get());
        }
    }

    @Test void manualResolutionWaitsForTimedOutShopDebitToSettleExceptionally() throws Exception {
        FakeBilling provider=new FakeBilling(30,BillingResult.SUCCESS);provider.pendingDebit=new CompletableFuture<>();UUID player=UUID.randomUUID();
        try(Database db=new Database(temp.toFile())){
            ShopService service=service(db,provider,40);
            var timeout=assertThrows(java.util.concurrent.ExecutionException.class,()->service.purchase(player,"stone","r1").get(5,TimeUnit.SECONDS));
            String orderId=((ShopService.ShopPaymentException)timeout.getCause()).order().orderId();

            var blocked=assertThrows(java.util.concurrent.ExecutionException.class,()->service.resolveManual(orderId,"not-charged",UUID.randomUUID(),"admin","provider request has not settled").get(5,TimeUnit.SECONDS));
            assertTrue(root(blocked).getMessage().contains("still running"));

            provider.pendingDebit.completeExceptionally(new IllegalStateException("provider request failed before a result"));
            ShopOrder resolved=service.resolveManual(orderId,"not-charged",UUID.randomUUID(),"admin","request settled exceptionally; provider records confirm no debit").get(5,TimeUnit.SECONDS);
            assertEquals(ShopOrderState.FAILED,resolved.state());
            assertFalse(new ShopOrderRepository(db).hasUnresolvedDebit(player));
            assertEquals(1,provider.debits.get());
        }
    }

    private static Throwable root(Throwable error){while(error.getCause()!=null)error=error.getCause();return error;}
    private ShopService service(Database db,FakeBilling provider,long timeoutMillis){
        SubscriptionService serialized=new SubscriptionService(db,Map.of("vault",provider),new EmptyEntitlements(),
                com.noasaba.subscription.catalog.ProductCatalog.empty(),1);
        ShopBillingProvider arkBilling=new ShopBillingProvider(){
            @Override public String id(){return "vault";}
            @Override public boolean isAvailable(){return provider.isAvailable();}
            @Override public boolean supportsAmount(java.math.BigDecimal amount){return amount.scale()<=0;}
            @Override public CompletableFuture<java.math.BigDecimal> getBalance(UUID player){return provider.getBalance(player).thenApply(java.math.BigDecimal::valueOf);}
            @Override public CompletableFuture<BillingResult> debit(UUID player,java.math.BigDecimal amount,String id){return provider.debit(player,amount.intValueExact(),id);}
            @Override public String formatAmount(java.math.BigDecimal amount){return amount.toPlainString()+" ark";}
        };
        ShopService service=new ShopService(db,serialized,Map.of("vault",arkBilling),timeoutMillis,item->"captured-item-yaml");
        ShopProduct product=new ShopProduct("stone","stone","blocks","Stone",List.of(),5,"vault",1,0,"r1",new ItemStack(Material.STONE));
        service.updateCatalog(new ShopCatalog(Map.of("stone",product),List.of()));return service;
    }
    private static final class FakeBilling implements BillingProvider {
        final int balance;final BillingResult result;final AtomicInteger debits=new AtomicInteger();volatile CompletableFuture<BillingResult> pendingDebit;volatile CompletableFuture<Integer> balanceRequest;
        FakeBilling(int balance,BillingResult result){this.balance=balance;this.result=result;}
        @Override public String id(){return "vault";}
        @Override public boolean isAvailable(){return true;}
        @Override public CompletableFuture<Integer> getBalance(UUID player){return balanceRequest==null?CompletableFuture.completedFuture(balance):balanceRequest;}
        @Override public CompletableFuture<BillingResult> debit(UUID player,int amount,String operationId){debits.incrementAndGet();return pendingDebit==null?CompletableFuture.completedFuture(result):pendingDebit;}
    }
    private static final class EmptyEntitlements implements EntitlementGateway {
        @Override public CompletableFuture<Void> apply(UUID player,String planId,long expiry){return CompletableFuture.completedFuture(null);}
        @Override public CompletableFuture<Void> removeManaged(UUID player){return CompletableFuture.completedFuture(null);}
    }
}

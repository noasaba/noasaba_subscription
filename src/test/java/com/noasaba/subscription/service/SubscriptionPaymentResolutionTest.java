package com.noasaba.subscription.service;

import com.noasaba.subscription.domain.*;
import com.noasaba.subscription.integration.EntitlementGateway;
import com.noasaba.subscription.storage.Database;
import com.noasaba.subscription.storage.HistoryRepository;
import com.noasaba.subscription.storage.OperationRepository;
import com.noasaba.subscription.storage.SubscriptionRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Base64;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class SubscriptionPaymentResolutionTest {
    @TempDir Path temp;

    @Test void confirmedNotChargedAtomicallyFailsOperationExpiresManualReviewAndReleasesHold() throws Exception {
        UUID player=UUID.randomUUID();String operationId="ambiguous-not-charged";long now=System.currentTimeMillis();
        try(Database db=new Database(temp.toFile())){
            OperationRepository operations=new OperationRepository(db);SubscriptionRepository subscriptions=new SubscriptionRepository(db);
            operations.insert(operation(operationId,player,now,"meta",BillingOperationState.AMBIGUOUS));
            subscriptions.save(new Subscription("subscription-1",player,"homes","home_2","r1","votingplugin",10,86_400_000L,
                    "","terms",SubscriptionStatus.MANUAL_REVIEW,now-86_400_000L,now,false,null,null,null,1,"DEBIT_RESULT_UNKNOWN",now-1,now));
            SubscriptionService service=service(db);

            String result=service.adminResolveAmbiguousPayment(operationId,"not-charged",UUID.randomUUID(),"staff","provider record shows no matching debit").get(5,TimeUnit.SECONDS);

            assertTrue(result.contains("未課金"));
            assertEquals(BillingOperationState.FAILED,operations.get(operationId).orElseThrow().state());
            assertEquals(SubscriptionStatus.EXPIRED,subscriptions.find(player,"homes").orElseThrow().status());
            assertFalse(service.hasUnresolvedPayment(player).get(5,TimeUnit.SECONDS));
            try(var c=db.connection();var p=c.prepareStatement("SELECT COUNT(*) FROM history WHERE event_type='SUBSCRIPTION_PAYMENT_RESOLVED' AND metadata LIKE ?")){
                p.setString(1,"%operation="+operationId+";outcome=not-charged;%");try(var r=p.executeQuery()){assertTrue(r.next());assertEquals(1,r.getInt(1));}
            }
        }
    }

    @Test void confirmedChargedUsesDurableRecoveryInsteadOfAnotherDebit() throws Exception {
        UUID player=UUID.randomUUID();String operationId="ambiguous-charged";long now=System.currentTimeMillis();long end=now+86_400_000L;
        String metadata=now+"|"+end+"|86400000|false|"+b64("")+"|"+b64("terms-v1");
        try(Database db=new Database(temp.toFile())){
            OperationRepository operations=new OperationRepository(db);
            operations.insert(operation(operationId,player,now,metadata,BillingOperationState.AMBIGUOUS));
            SubscriptionService service=service(db);

            String result=service.adminResolveAmbiguousPayment(operationId,"charged",null,"CONSOLE","provider record confirms debit").get(5,TimeUnit.SECONDS);

            assertTrue(result.contains("復旧"));
            assertEquals(BillingOperationState.COMPLETED,operations.get(operationId).orElseThrow().state());
            Subscription active=service.get(player,"homes").get(5,TimeUnit.SECONDS).orElseThrow();
            assertEquals(SubscriptionStatus.ACTIVE,active.status());assertEquals(end,active.periodEnd());
            assertTrue(new HistoryRepository(db).hasOperation(player,operationId));
            assertFalse(service.hasUnresolvedPayment(player).get(5,TimeUnit.SECONDS));
        }
    }

    @Test void onlyAmbiguousVotingPluginOperationsCanBeResolved() throws Exception {
        UUID player=UUID.randomUUID();long now=System.currentTimeMillis();
        try(Database db=new Database(temp.toFile())){
            OperationRepository operations=new OperationRepository(db);
            operations.insert(operation("already-complete",player,now,null,BillingOperationState.COMPLETED));
            SubscriptionService service=service(db);
            var failure=assertThrows(java.util.concurrent.ExecutionException.class,()->service.adminResolveAmbiguousPayment(
                    "already-complete","not-charged",null,"CONSOLE","provider records checked").get(5,TimeUnit.SECONDS));
            assertTrue(root(failure).getMessage().contains("not ambiguous"));
            assertEquals(BillingOperationState.COMPLETED,operations.get("already-complete").orElseThrow().state());
        }
    }

    @Test void chargedResolutionRefusesWhenNoSnapshotCanRecoverTheEntitlement() throws Exception {
        UUID player=UUID.randomUUID();long now=System.currentTimeMillis();
        try(Database db=new Database(temp.toFile())){
            OperationRepository operations=new OperationRepository(db);
            operations.insert(operation("missing-snapshot",player,now,null,BillingOperationState.AMBIGUOUS));
            SubscriptionService service=service(db);
            var failure=assertThrows(java.util.concurrent.ExecutionException.class,()->service.adminResolveAmbiguousPayment(
                    "missing-snapshot","charged",null,"CONSOLE","provider record confirms debit").get(5,TimeUnit.SECONDS));
            assertTrue(root(failure).getMessage().contains("自動復旧ができない"));
            assertEquals(BillingOperationState.AMBIGUOUS,operations.get("missing-snapshot").orElseThrow().state());
            assertTrue(service.hasUnresolvedPayment(player).get(5,TimeUnit.SECONDS));
        }
    }

    private SubscriptionService service(Database db){
        return new SubscriptionService(db,Map.of(),new EmptyEntitlements(),com.noasaba.subscription.catalog.ProductCatalog.empty(),1);
    }
    private static BillingOperation operation(String id,UUID player,long now,String metadata,BillingOperationState state){
        return new BillingOperation(id,player,"subscription-1","homes","home_2","r1","votingplugin","PURCHASE",10,state,now,now,"DEBIT_RESULT_UNKNOWN",metadata);
    }
    private static String b64(String value){return Base64.getUrlEncoder().withoutPadding().encodeToString(value.getBytes(StandardCharsets.UTF_8));}
    private static Throwable root(Throwable error){while(error.getCause()!=null)error=error.getCause();return error;}
    private static final class EmptyEntitlements implements EntitlementGateway {
        @Override public CompletableFuture<Void> apply(UUID player,String product,long expiry){return CompletableFuture.completedFuture(null);}
        @Override public CompletableFuture<Void> removeManaged(UUID player){return CompletableFuture.completedFuture(null);}
    }
}

package com.noasaba.subscription.service;

import com.noasaba.subscription.domain.BillingOperationState;
import com.noasaba.subscription.domain.SubscriptionPlan;
import com.noasaba.subscription.integration.EntitlementGateway;
import com.noasaba.subscription.integration.VotePointGateway;
import com.noasaba.subscription.storage.Database;
import com.noasaba.subscription.storage.OperationRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class SubscriptionPaymentTimeoutTest {
    @TempDir Path temp;

    @Test void hungSubscriptionDebitBecomesAmbiguousAndBlocksLaterShopSharedCurrencyUse() throws Exception {
        FakeVotes votes=new FakeVotes();UUID player=UUID.randomUUID();
        try(Database db=new Database(temp.toFile())){
            SubscriptionService service=new SubscriptionService(db,votes,new EmptyEntitlements(),
                    Map.of("home_2",new SubscriptionPlan("home_2",true,30,10,2,0)),1,40);
            String result=service.purchase(player,"home_2").get(5,TimeUnit.SECONDS);
            assertTrue(result.contains("決済結果が不明"));
            assertEquals(1,votes.debits.get());assertFalse(votes.pending.isCancelled(),"timeout does not cancel VotingPlugin work");
            var operation=new OperationRepository(db).get(votes.operationId).orElseThrow();
            assertEquals(BillingOperationState.AMBIGUOUS,operation.state());

            // A late provider success cannot rewrite the durable ambiguity. A later
            // purchase remains held and cannot issue a second debit.
            votes.pending.complete(VotePointGateway.DebitResult.DEBITED);
            String retry=service.purchase(player,"home_2").get(5,TimeUnit.SECONDS);
            assertTrue(retry.contains("未解決の決済結果"));assertTrue(retry.contains("請求していません"));
            assertEquals(1,votes.debits.get());
            assertEquals(BillingOperationState.AMBIGUOUS,new OperationRepository(db).get(votes.operationId).orElseThrow().state());
        }
    }

    @Test void ambiguousSubscriptionPaymentCannotBeResolvedUntilLateSuccessSettles() throws Exception {
        FakeVotes votes=new FakeVotes();UUID player=UUID.randomUUID();
        try(Database db=new Database(temp.toFile())){
            SubscriptionService service=new SubscriptionService(db,votes,new EmptyEntitlements(),
                    Map.of("home_2",new SubscriptionPlan("home_2",true,30,10,2,0)),1,40);
            assertTrue(service.purchase(player,"home_2").get(5,TimeUnit.SECONDS).contains("決済結果が不明"));
            String operationId=votes.operationId;

            var blocked=assertThrows(java.util.concurrent.ExecutionException.class,()->service.adminResolveAmbiguousPayment(
                    operationId,"not-charged",UUID.randomUUID(),"admin","provider checked before request completed").get(5,TimeUnit.SECONDS));
            assertTrue(root(blocked).getMessage().contains("still running"));
            assertEquals(BillingOperationState.AMBIGUOUS,new OperationRepository(db).get(operationId).orElseThrow().state());

            votes.pending.complete(VotePointGateway.DebitResult.DEBITED);
            service.adminResolveAmbiguousPayment(operationId,"charged",UUID.randomUUID(),"admin","provider debit request settled successfully")
                    .get(5,TimeUnit.SECONDS);
            assertEquals(BillingOperationState.COMPLETED,new OperationRepository(db).get(operationId).orElseThrow().state());
            assertEquals(1,votes.debits.get());
        }
    }

    @Test void ambiguousSubscriptionPaymentCanBeResolvedAfterLateExceptionalSettlement() throws Exception {
        FakeVotes votes=new FakeVotes();UUID player=UUID.randomUUID();
        try(Database db=new Database(temp.toFile())){
            SubscriptionService service=new SubscriptionService(db,votes,new EmptyEntitlements(),
                    Map.of("home_2",new SubscriptionPlan("home_2",true,30,10,2,0)),1,40);
            assertTrue(service.purchase(player,"home_2").get(5,TimeUnit.SECONDS).contains("決済結果が不明"));
            String operationId=votes.operationId;

            var blocked=assertThrows(java.util.concurrent.ExecutionException.class,()->service.adminResolveAmbiguousPayment(
                    operationId,"not-charged",UUID.randomUUID(),"admin","provider checked before request completed").get(5,TimeUnit.SECONDS));
            assertTrue(root(blocked).getMessage().contains("still running"));

            votes.pending.completeExceptionally(new IllegalStateException("provider request failed before a result"));
            service.adminResolveAmbiguousPayment(operationId,"not-charged",UUID.randomUUID(),"admin","provider request settled with an error; records show no debit")
                    .get(5,TimeUnit.SECONDS);
            assertEquals(BillingOperationState.FAILED,new OperationRepository(db).get(operationId).orElseThrow().state());
            assertFalse(new OperationRepository(db).hasUnresolvedDebit(player));
            assertEquals(1,votes.debits.get());
        }
    }

    private static Throwable root(Throwable error){while(error.getCause()!=null)error=error.getCause();return error;}

    private static final class FakeVotes implements VotePointGateway {
        final AtomicInteger debits=new AtomicInteger();final CompletableFuture<DebitResult> pending=new CompletableFuture<>();volatile String operationId;
        @Override public CompletableFuture<Integer> balance(UUID player){return CompletableFuture.completedFuture(50);}
        @Override public CompletableFuture<DebitResult> debit(UUID player,int amount,String id){debits.incrementAndGet();operationId=id;return pending;}
        @Override public CompletableFuture<Integer> credit(UUID player,int amount){return CompletableFuture.completedFuture(amount);}
        @Override public boolean isAvailable(){return true;}
    }
    private static final class EmptyEntitlements implements EntitlementGateway {
        @Override public CompletableFuture<Void> apply(UUID player,String plan,long expiry){return CompletableFuture.completedFuture(null);}
        @Override public CompletableFuture<Void> removeManaged(UUID player){return CompletableFuture.completedFuture(null);}
    }
}

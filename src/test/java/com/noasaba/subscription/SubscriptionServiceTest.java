package com.noasaba.subscription;

import com.noasaba.subscription.domain.*;
import com.noasaba.subscription.integration.EntitlementGateway;
import com.noasaba.subscription.integration.VotePointGateway;
import com.noasaba.subscription.service.SubscriptionService;
import com.noasaba.subscription.storage.Database;
import com.noasaba.subscription.storage.OperationRepository;
import com.noasaba.subscription.storage.SubscriptionRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;

class SubscriptionServiceTest {
    @TempDir Path temp;

    @Test void insufficientBalanceNeverGrantsEntitlement() throws Exception {
        FakeVotes votes=new FakeVotes(2); votes.ignoreBalanceRead=true; FakeEntitlements lp=new FakeEntitlements();
        try(Database db=new Database(temp.toFile())) {
            SubscriptionService service=service(db,votes,lp);
            assertTrue(service.purchase(UUID.randomUUID(),"home_2").get(5,TimeUnit.SECONDS).contains("不足"));
            assertEquals(0,lp.grants.get());
            assertEquals(1,votes.debits.get());
        }
    }

    @Test void concurrentRequestsForOnePlayerDebitOnlyOnce() throws Exception {
        FakeVotes votes=new FakeVotes(50); votes.holdDebit=true; FakeEntitlements lp=new FakeEntitlements(); UUID player=UUID.randomUUID();
        try(Database db=new Database(temp.toFile())) {
            SubscriptionService service=service(db,votes,lp);
            votes.ignoreBalanceRead=true;
            CompletableFuture<String> first=service.purchase(player,"home_2");
            // Simulate /homesub reload while the first debit is still pending.
            service.updatePlans(Map.of("home_2",new SubscriptionPlan("home_2",true,30,20,2,0)));
            CompletableFuture<String> second=service.purchase(player,"home_2");
            assertTrue(votes.debitStarted.await(5,TimeUnit.SECONDS)); votes.completeDebit.complete(VotePointGateway.DebitResult.DEBITED);
            assertTrue(first.get(5,TimeUnit.SECONDS).contains("購入"));
            assertTrue(second.get(5,TimeUnit.SECONDS).contains("現在と同等以上"));
            assertEquals(1,votes.debits.get()); assertEquals(1,lp.grants.get());
            assertEquals("home_2",service.get(player).get(5,TimeUnit.SECONDS).orElseThrow().planId());
        }
    }

    @Test void entitlementFailureRetriesProjectionWithoutDebitingAgain() throws Exception {
        FakeVotes votes=new FakeVotes(50); FakeEntitlements lp=new FakeEntitlements(); lp.failNext=true;
        try(Database db=new Database(temp.toFile())) {
            SubscriptionService service=service(db,votes,lp); UUID player=UUID.randomUUID();
            assertTrue(service.purchase(player,"home_2").get(5,TimeUnit.SECONDS).contains("支払い済み"));
            assertEquals(SubscriptionStatus.PAID_PENDING_ENTITLEMENT,service.get(player).get(5,TimeUnit.SECONDS).orElseThrow().status());
            service.recoverOperations().get(5,TimeUnit.SECONDS);
            assertEquals(SubscriptionStatus.ACTIVE,service.get(player).get(5,TimeUnit.SECONDS).orElseThrow().status());
            assertEquals(1,votes.debits.get());
            service.recoverOperations().get(5,TimeUnit.SECONDS);
            try(var c=db.connection();var p=c.prepareStatement("SELECT COUNT(*) FROM history WHERE player_uuid=? AND event_type='PURCHASE'")){p.setString(1,player.toString());try(var rs=p.executeQuery()){assertTrue(rs.next());assertEquals(1,rs.getInt(1));}}
        }
    }

    @Test void unresolvedDebittingOperationBecomesAmbiguousAndIsNeverRetried() throws Exception {
        FakeVotes votes=new FakeVotes(50); FakeEntitlements lp=new FakeEntitlements();
        try(Database db=new Database(temp.toFile())) {
            long now=System.currentTimeMillis();
            new OperationRepository(db).insert(new BillingOperation("crashed",UUID.randomUUID(),"PURCHASE","home_2",10,BillingOperationState.DEBITTING,now,now,null,null));
            service(db,votes,lp).recoverOperations().get(5,TimeUnit.SECONDS);
            assertEquals(BillingOperationState.AMBIGUOUS,new OperationRepository(db).get("crashed").orElseThrow().state());
            assertEquals(0,votes.debits.get());
        }
    }

    @Test void zeroPricePlanIsUnavailableWithoutCallingProvider() throws Exception {
        FakeVotes votes=new FakeVotes(50); FakeEntitlements lp=new FakeEntitlements();
        try(Database db=new Database(temp.toFile())) {
            SubscriptionService service=new SubscriptionService(db,votes,lp,Map.of("home_2",new SubscriptionPlan("home_2",true,30,0,2,0)),1);
            assertTrue(service.purchase(UUID.randomUUID(),"home_2").get(5,TimeUnit.SECONDS).contains("価格"));
            assertEquals(0,votes.debits.get());
        }
    }

    @Test void paidPendingEntitlementBlocksASecondDebit() throws Exception {
        FakeVotes votes=new FakeVotes(50);FakeEntitlements lp=new FakeEntitlements();UUID player=UUID.randomUUID();long now=System.currentTimeMillis();
        try(Database db=new Database(temp.toFile())){
            new SubscriptionRepository(db).save(new Subscription("paid-pending",player,"homes","home_2","legacy-v2","votingplugin",10,30L*86_400_000L,"","",
                    SubscriptionStatus.PAID_PENDING_ENTITLEMENT,now,now+30L*86_400_000L,true,null,null,null,1,null,now,now));
            String message=service(db,votes,lp).purchase(player,"home_2").get(5,TimeUnit.SECONDS);
            assertTrue(message.contains("未完了"));assertEquals(0,votes.debits.get());
        }
    }

    @Test void restartRecoveryUsesPersistedOperationTimeForPeriod() throws Exception {
        FakeVotes votes=new FakeVotes(50); FakeEntitlements lp=new FakeEntitlements(); UUID player=UUID.randomUUID();
        try(Database db=new Database(temp.toFile())) {
            long created=System.currentTimeMillis()-10_000;
            new OperationRepository(db).insert(new BillingOperation("recovered",player,"PURCHASE","home_2",10,BillingOperationState.DEBITED,created,created,null,null));
            service(db,votes,lp).recoverOperations().get(5,TimeUnit.SECONDS);
            var saved=service(db,votes,lp).get(player).get(5,TimeUnit.SECONDS).orElseThrow();
            assertEquals(created+30L*86_400_000L,saved.periodEnd());
            assertEquals(0,votes.debits.get());
        }
    }

    @Test void renewalInsufficientFundsExpiresOnceAndDoesNotRetry() throws Exception {
        FakeVotes votes=new FakeVotes(0); FakeEntitlements lp=new FakeEntitlements(); UUID player=UUID.randomUUID();
        try(Database db=new Database(temp.toFile())) {
            long now=System.currentTimeMillis();
            new SubscriptionRepository(db).save(new Subscription(player,"home_2",SubscriptionStatus.ACTIVE,now-30L*86_400_000L,now-1,true,null,10,1,null,now-30L*86_400_000L,now));
            SubscriptionService service=service(db,votes,lp);
            service.processExpiries().get(5,TimeUnit.SECONDS);
            Subscription ended=service.get(player).get(5,TimeUnit.SECONDS).orElseThrow();
            assertEquals(SubscriptionStatus.EXPIRED,ended.status());
            assertFalse(ended.autoRenew());
            assertEquals(0,votes.debits.get());
            assertEquals(1,lp.removals.get());
            try(var c=db.connection();var p=c.prepareStatement("SELECT state,error_code FROM operations");var rs=p.executeQuery()){
                assertTrue(rs.next()); assertEquals("INSUFFICIENT_FUNDS",rs.getString("state")); assertEquals("INSUFFICIENT_FUNDS",rs.getString("error_code"));
            }
            try(var c=db.connection();var p=c.prepareStatement("SELECT COUNT(*) FROM history WHERE event_type='RENEWAL_FAILED'");var rs=p.executeQuery()){
                assertTrue(rs.next()); assertEquals(1,rs.getInt(1));
            }
            service.processExpiries().get(5,TimeUnit.SECONDS);
            try(var c=db.connection();var p=c.prepareStatement("SELECT COUNT(*) FROM operations");var rs=p.executeQuery()){
                assertTrue(rs.next()); assertEquals(1,rs.getInt(1));
            }
        }
    }

    private SubscriptionService service(Database db,FakeVotes votes,FakeEntitlements lp) {
        return new SubscriptionService(db,votes,lp,Map.of("home_2",new SubscriptionPlan("home_2",true,30,10,2,0)),1);
    }
    private static final class FakeVotes implements VotePointGateway {
        final int balance; final AtomicInteger debits=new AtomicInteger(); final CountDownLatch debitStarted=new CountDownLatch(1);
        final CompletableFuture<DebitResult> completeDebit=new CompletableFuture<>(); boolean holdDebit; boolean ignoreBalanceRead;
        FakeVotes(int balance){this.balance=balance;}
        @Override public CompletableFuture<Integer> balance(UUID player){return CompletableFuture.completedFuture(ignoreBalanceRead?50:balance);}
        @Override public CompletableFuture<Integer> credit(UUID player,int amount){return CompletableFuture.completedFuture(balance+amount);}
        @Override public CompletableFuture<DebitResult> debit(UUID player,int amount,String operationId){debits.incrementAndGet();debitStarted.countDown();return holdDebit?completeDebit:CompletableFuture.completedFuture(balance<amount?DebitResult.INSUFFICIENT_FUNDS:DebitResult.DEBITED);}
        @Override public boolean isAvailable(){return true;}
    }
    private static final class FakeEntitlements implements EntitlementGateway {
        final AtomicInteger grants=new AtomicInteger(); final AtomicInteger removals=new AtomicInteger(); boolean failNext;
        @Override public CompletableFuture<Void> apply(UUID player,String plan,long expiry){grants.incrementAndGet();if(failNext){failNext=false;return CompletableFuture.failedFuture(new IllegalStateException("test failure"));}return CompletableFuture.completedFuture(null);}
        @Override public CompletableFuture<Void> removeManaged(UUID player){removals.incrementAndGet();return CompletableFuture.completedFuture(null);}
    }
}

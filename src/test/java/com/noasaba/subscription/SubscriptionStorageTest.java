package com.noasaba.subscription;

import com.noasaba.subscription.domain.*;
import com.noasaba.subscription.storage.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;

class SubscriptionStorageTest {
    @TempDir Path temp;

    @Test void subscriptionRoundTripsByUuidAndPreservesExpiry() throws Exception {
        try(Database db=new Database(temp.toFile())) {
            SubscriptionRepository repo=new SubscriptionRepository(db); UUID id=UUID.randomUUID(); long now=System.currentTimeMillis();
            Subscription value=new Subscription(id,"home_3",SubscriptionStatus.ACTIVE,now,now+2_592_000_000L,true,null,60,1,null,now,now);
            repo.save(value);
            assertEquals(value,repo.find(id).orElseThrow());
            assertEquals(1,repo.findAll().size());
        }
    }

    @Test void operationIdIsUniqueAndStateCanAdvance() throws Exception {
        try(Database db=new Database(temp.toFile())) {
            OperationRepository repo=new OperationRepository(db); UUID player=UUID.randomUUID(); long now=System.currentTimeMillis();
            BillingOperation op=new BillingOperation("op-1",player,"PURCHASE","home_2",40,BillingOperationState.PREPARED,now,now,null,null);
            assertTrue(repo.insert(op)); assertFalse(repo.insert(op));
            repo.transition("op-1",BillingOperationState.AMBIGUOUS,"unknown");
            assertEquals(BillingOperationState.AMBIGUOUS,repo.get("op-1").orElseThrow().state());
        }
    }
}

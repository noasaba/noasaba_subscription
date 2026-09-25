package com.noasaba.subscription;

import com.noasaba.subscription.domain.*;
import com.noasaba.subscription.storage.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;
import java.util.UUID;
import java.sql.DriverManager;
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

    @Test void versionOneDatabaseMigratesWithoutChangingSubscriptionRows() throws Exception {
        var file=temp.resolve("subscriptions.db").toFile();
        try(var connection=DriverManager.getConnection("jdbc:sqlite:"+file);var statement=connection.createStatement()) {
            statement.execute("CREATE TABLE schema_version(version INTEGER NOT NULL)"); statement.execute("INSERT INTO schema_version VALUES(1)");
            statement.execute("CREATE TABLE subscriptions(player_uuid TEXT PRIMARY KEY, plan_id TEXT NOT NULL, status TEXT NOT NULL, period_start INTEGER NOT NULL, period_end INTEGER NOT NULL, auto_renew INTEGER NOT NULL, next_plan_id TEXT, agreed_price INTEGER NOT NULL, terms_version INTEGER NOT NULL, last_failure TEXT, created_at INTEGER NOT NULL, updated_at INTEGER NOT NULL)");
            statement.execute("CREATE TABLE operations(operation_id TEXT PRIMARY KEY, player_uuid TEXT NOT NULL, operation_type TEXT NOT NULL, plan_id TEXT, amount INTEGER NOT NULL, state TEXT NOT NULL, created_at INTEGER NOT NULL, updated_at INTEGER NOT NULL, error_code TEXT, metadata TEXT)");
            statement.execute("CREATE TABLE history(id INTEGER PRIMARY KEY AUTOINCREMENT, player_uuid TEXT NOT NULL, event_type TEXT NOT NULL, plan_id TEXT, amount INTEGER NOT NULL, old_expiry INTEGER, new_expiry INTEGER, created_at INTEGER NOT NULL, metadata TEXT)");
            statement.execute("INSERT INTO subscriptions VALUES('00000000-0000-0000-0000-000000000001','home_3','ACTIVE',1,9,0,NULL,2,1,NULL,1,1)");
        }
        try(Database db=new Database(temp.toFile())) {
            assertEquals(1,new SubscriptionRepository(db).find(UUID.fromString("00000000-0000-0000-0000-000000000001")).orElseThrow().termsVersion());
            try(var connection=db.connection();var statement=connection.createStatement();var row=statement.executeQuery("SELECT version FROM schema_version")){assertTrue(row.next());assertEquals(2,row.getInt(1));}
            try(var connection=db.connection();var statement=connection.createStatement();var row=statement.executeQuery("PRAGMA table_info(home_access)")){boolean found=false;while(row.next())if(row.getString("name").equals("home_uuid"))found=true;assertTrue(found);}
        }
    }
}

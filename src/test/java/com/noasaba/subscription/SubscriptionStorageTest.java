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

    @Test void playerMayHoldIndependentSubscriptionsInDifferentGroupsButOnlyOnePerGroup() throws Exception {
        try(Database db=new Database(temp.toFile())) {
            SubscriptionRepository repo=new SubscriptionRepository(db);UUID id=UUID.randomUUID();long now=System.currentTimeMillis();
            repo.save(new Subscription(UUID.randomUUID().toString(),id,"homes","home_3","r1","votingplugin",2,1000,"","",SubscriptionStatus.ACTIVE,now,now+1000,false,null,null,null,1,null,now,now));
            repo.save(new Subscription(UUID.randomUUID().toString(),id,"chat","chat_plus","r1","votingplugin",1,1000,"","",SubscriptionStatus.ACTIVE,now,now+1000,false,null,null,null,1,null,now,now));
            repo.save(new Subscription(UUID.randomUUID().toString(),id,"homes","home_plus","r2","votingplugin",3,1000,"","",SubscriptionStatus.ACTIVE,now,now+1000,false,null,null,null,1,null,now,now));
            assertEquals(2,repo.findAll(id).size());assertEquals("home_plus",repo.find(id,"homes").orElseThrow().productId());assertEquals("chat_plus",repo.find(id,"chat").orElseThrow().productId());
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

    @Test void versionOneDatabaseMigratesToGroupSchemaWithoutChangingSubscriptionTerms() throws Exception {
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
            try(var connection=db.connection();var statement=connection.createStatement();var row=statement.executeQuery("SELECT version FROM schema_version")){assertTrue(row.next());assertEquals(3,row.getInt(1));}
            try(var connection=db.connection();var statement=connection.createStatement();var row=statement.executeQuery("SELECT group_id,product_id,product_revision,billing_provider,agreed_price,period_end FROM subscriptions")){
                assertTrue(row.next());assertEquals("homes",row.getString(1));assertEquals("home_3",row.getString(2));assertEquals("legacy-v2",row.getString(3));assertEquals("votingplugin",row.getString(4));assertEquals(2,row.getInt(5));assertEquals(9,row.getLong(6));
            }
            try(var connection=db.connection();var statement=connection.createStatement();var row=statement.executeQuery("PRAGMA table_info(home_access)")){boolean found=false;while(row.next())if(row.getString("name").equals("home_uuid"))found=true;assertTrue(found);}
        }
        assertTrue(java.nio.file.Files.list(temp.resolve("backups")).anyMatch(path->path.getFileName().toString().startsWith("subscriptions-before-v3-")));
    }

    @Test void versionTwoMigrationPreservesHomeSelectionHistoryAndOperations() throws Exception {
        var file=temp.resolve("subscriptions.db").toFile();
        try(var c=DriverManager.getConnection("jdbc:sqlite:"+file);var s=c.createStatement()){
            s.execute("CREATE TABLE schema_version(version INTEGER NOT NULL)");s.execute("INSERT INTO schema_version VALUES(2)");
            s.execute("CREATE TABLE subscriptions(player_uuid TEXT PRIMARY KEY,plan_id TEXT NOT NULL,status TEXT NOT NULL,period_start INTEGER NOT NULL,period_end INTEGER NOT NULL,auto_renew INTEGER NOT NULL,next_plan_id TEXT,agreed_price INTEGER NOT NULL,terms_version INTEGER NOT NULL,last_failure TEXT,created_at INTEGER NOT NULL,updated_at INTEGER NOT NULL)");
            s.execute("CREATE TABLE operations(operation_id TEXT PRIMARY KEY,player_uuid TEXT NOT NULL,operation_type TEXT NOT NULL,plan_id TEXT,amount INTEGER NOT NULL,state TEXT NOT NULL,created_at INTEGER NOT NULL,updated_at INTEGER NOT NULL,error_code TEXT,metadata TEXT)");
            s.execute("CREATE TABLE history(id INTEGER PRIMARY KEY AUTOINCREMENT,player_uuid TEXT NOT NULL,event_type TEXT NOT NULL,plan_id TEXT,amount INTEGER NOT NULL,old_expiry INTEGER,new_expiry INTEGER,created_at INTEGER NOT NULL,metadata TEXT)");
            s.execute("CREATE TABLE home_access(player_uuid TEXT NOT NULL,home_uuid TEXT NOT NULL,home_key TEXT NOT NULL,selected_at INTEGER NOT NULL,state TEXT NOT NULL DEFAULT 'DORMANT',updated_at INTEGER NOT NULL,PRIMARY KEY(player_uuid,home_uuid))");
            s.execute("CREATE TABLE home_access_state(player_uuid TEXT PRIMARY KEY,effective_limit INTEGER NOT NULL,updated_at INTEGER NOT NULL)");
            s.execute("INSERT INTO subscriptions VALUES('00000000-0000-0000-0000-000000000001','home_2','ACTIVE',100,200,1,'home_3',1,1,NULL,50,75)");
            s.execute("INSERT INTO operations VALUES('op','00000000-0000-0000-0000-000000000001','PURCHASE','home_2',1,'COMPLETED',1,2,NULL,NULL)");
            s.execute("INSERT INTO history(player_uuid,event_type,plan_id,amount,created_at) VALUES('00000000-0000-0000-0000-000000000001','PURCHASE','home_2',1,2)");
            s.execute("INSERT INTO home_access VALUES('00000000-0000-0000-0000-000000000001','home-uuid','home1',3,'ACTIVE',4)");
        }
        try(Database db=new Database(temp.toFile())){
            UUID player=UUID.fromString("00000000-0000-0000-0000-000000000001");
            var sub=new SubscriptionRepository(db).find(player,"homes").orElseThrow();
            assertEquals("home_2",sub.productId());assertEquals(100,sub.periodStart());assertEquals(200,sub.periodEnd());assertTrue(sub.autoRenew());assertEquals("home_3",sub.nextProductId());
            try(var c=db.connection();var s=c.createStatement()){
                try(var r=s.executeQuery("SELECT COUNT(*) FROM operations")){assertTrue(r.next());assertEquals(1,r.getInt(1));}
                try(var r=s.executeQuery("SELECT COUNT(*) FROM history")){assertTrue(r.next());assertEquals(1,r.getInt(1));}
                try(var r=s.executeQuery("SELECT home_key,state FROM home_access WHERE home_uuid='home-uuid'")){assertTrue(r.next());assertEquals("home1",r.getString(1));assertEquals("ACTIVE",r.getString(2));}
                try(var r=s.executeQuery("PRAGMA integrity_check")){assertTrue(r.next());assertEquals("ok",r.getString(1));}
            }
        }
    }
}

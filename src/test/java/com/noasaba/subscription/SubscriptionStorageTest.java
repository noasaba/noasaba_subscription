package com.noasaba.subscription;

import com.noasaba.subscription.domain.*;
import com.noasaba.subscription.storage.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;
import java.util.UUID;
import java.util.List;
import java.util.Set;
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
            repo.transition("op-1",BillingOperationState.DEBITTING,null);
            repo.transition("op-1",BillingOperationState.AMBIGUOUS,"unknown");
            assertEquals(BillingOperationState.AMBIGUOUS,repo.get("op-1").orElseThrow().state());
            assertThrows(java.sql.SQLException.class,()->repo.transition("op-1",BillingOperationState.COMPLETED,null));
            assertEquals(BillingOperationState.AMBIGUOUS,repo.get("op-1").orElseThrow().state());
        }
    }

    @Test void knownPaidOperationStatesBlockAnotherDebitUntilRecoveryCompletes() throws Exception {
        try(Database db=new Database(temp.toFile())) {
            OperationRepository repo=new OperationRepository(db);UUID player=UUID.randomUUID();long now=System.currentTimeMillis();
            for(BillingOperationState state:List.of(BillingOperationState.DEBITED,BillingOperationState.SUBSCRIPTION_UPDATED,
                    BillingOperationState.ENTITLEMENT_PENDING)) {
                BillingOperation op=new BillingOperation("hold-"+state,player,"PURCHASE","home_2",10,state,now,now,null,null);
                assertTrue(repo.insert(op));assertTrue(repo.hasUnresolvedDebit(player),state+" is a durable but unrecovered paid state");
                try(var c=db.connection();var p=c.prepareStatement("DELETE FROM operations WHERE operation_id=?")){p.setString(1,op.operationId());p.executeUpdate();}
            }
            assertFalse(repo.hasUnresolvedDebit(player));
        }
    }

    @Test void renewalFailureAndExpiryCommitAtomically() throws Exception {
        try(Database db=new Database(temp.toFile())) {
            UUID player=UUID.randomUUID();long now=System.currentTimeMillis();
            Subscription old=new Subscription("renewal-sub",player,"homes","home_2","r1","votingplugin",10,86_400_000L,
                    "entitlements","terms",SubscriptionStatus.ACTIVE,now-86_400_000L,now-1,true,null,null,null,1,null,now-86_400_000L,now);
            new SubscriptionRepository(db).save(old);
            BillingOperation operation=new BillingOperation("renewal-op",player,old.subscriptionId(),"homes","home_2","r1","votingplugin",
                    "RENEWAL",10,BillingOperationState.PREPARED,now,now,null,"snapshot");
            OperationRepository repo=new OperationRepository(db);assertTrue(repo.insert(operation));
            repo.transition(operation.operationId(),BillingOperationState.DEBITTING,null);
            Subscription ended=new Subscription(old.subscriptionId(),player,"homes","home_2","r1","votingplugin",10,old.durationMillis(),
                    old.entitlementsSnapshot(),old.termsSnapshot(),SubscriptionStatus.EXPIRED,old.periodStart(),old.periodEnd(),false,null,null,null,
                    old.termsVersion(),"INSUFFICIENT_FUNDS",old.createdAt(),now+1);

            try(var c=db.connection();var s=c.createStatement()) {
                s.execute("CREATE TRIGGER reject_renewal_history BEFORE INSERT ON history WHEN NEW.event_type='RENEWAL_FAILED' BEGIN SELECT RAISE(ABORT,'test history failure'); END");
            }
            assertThrows(java.sql.SQLException.class,()->repo.finishRenewalFailure(operation,BillingOperationState.INSUFFICIENT_FUNDS,ended,"INSUFFICIENT_FUNDS"));
            assertEquals(BillingOperationState.DEBITTING,repo.get(operation.operationId()).orElseThrow().state());
            assertEquals(SubscriptionStatus.ACTIVE,new SubscriptionRepository(db).find(player).orElseThrow().status());
            assertTrue(new SubscriptionRepository(db).find(player).orElseThrow().autoRenew());

            try(var c=db.connection();var s=c.createStatement()){s.execute("DROP TRIGGER reject_renewal_history");}
            repo.finishRenewalFailure(operation,BillingOperationState.INSUFFICIENT_FUNDS,ended,"INSUFFICIENT_FUNDS");
            assertEquals(BillingOperationState.INSUFFICIENT_FUNDS,repo.get(operation.operationId()).orElseThrow().state());
            Subscription saved=new SubscriptionRepository(db).find(player).orElseThrow();
            assertEquals(SubscriptionStatus.EXPIRED,saved.status());assertFalse(saved.autoRenew());
            try(var c=db.connection();var p=c.prepareStatement("SELECT COUNT(*) FROM history WHERE event_type='RENEWAL_FAILED' AND metadata=?")) {
                p.setString(1,"operation=renewal-op;reason=INSUFFICIENT_FUNDS");try(var r=p.executeQuery()){assertTrue(r.next());assertEquals(1,r.getInt(1));}
            }
        }
    }

    @Test void oneTimeShopOrderPreservesImmutableTermsAndDeliveryState() throws Exception {
        try(Database db=new Database(temp.toFile())) {
            ShopOrderRepository repo=new ShopOrderRepository(db);UUID player=UUID.randomUUID();long now=System.currentTimeMillis();
            ShopOrder order=new ShopOrder("shop-order-1",player,"custom_potion","revision-a","votingplugin",17,
                    ShopOrderState.PREPARED,"item-yaml-snapshot",now,now,null);
            assertTrue(repo.insert(order));assertFalse(repo.insert(order));
            assertEquals(order,repo.find(order.orderId()).orElseThrow());
            repo.transition(order.orderId(),Set.of(ShopOrderState.PREPARED),ShopOrderState.DEBITTING,null);
            repo.transition(order.orderId(),Set.of(ShopOrderState.DEBITTING),ShopOrderState.DELIVERY_PENDING,null);
            ShopOrder paid=repo.find(order.orderId()).orElseThrow();
            assertEquals(ShopOrderState.DELIVERY_PENDING,paid.state());assertEquals(new java.math.BigDecimal("17"),paid.price());
            assertEquals("revision-a",paid.productRevision());assertEquals("item-yaml-snapshot",paid.itemSnapshot());
            assertEquals(1,repo.forPlayer(player).size());
            assertEquals(List.of(paid),repo.pendingRecovery());
            assertEquals(3,repo.eventsFor(order.orderId()).size());
            assertEquals(ShopOrderState.DEBITTING,repo.eventsFor(order.orderId()).get(2).fromState());
            assertEquals(ShopOrderState.DELIVERY_PENDING,repo.eventsFor(order.orderId()).get(2).toState());
            assertThrows(java.sql.SQLException.class,()->repo.transition(order.orderId(),Set.of(ShopOrderState.DELIVERING),ShopOrderState.COMPLETED,null));
            assertThrows(IllegalArgumentException.class,()->repo.transition(order.orderId(),Set.of(ShopOrderState.DELIVERY_PENDING),ShopOrderState.COMPLETED,null));
            repo.transition(order.orderId(),Set.of(ShopOrderState.DELIVERY_PENDING),ShopOrderState.DELIVERING,"INSERTING");
            repo.transition(order.orderId(),Set.of(ShopOrderState.DELIVERING),ShopOrderState.MANUAL_REVIEW,"PLAYER_DATA_SAVE_FAILED");
            UUID admin=UUID.randomUUID();
            repo.transition(order.orderId(),Set.of(ShopOrderState.MANUAL_REVIEW),ShopOrderState.DELIVERY_PENDING,
                    "ADMIN_RESOLVED_CHARGED-UNDELIVERED",admin,"staging-admin","ADMIN_RESOLUTION");
            var audit=repo.eventsFor(order.orderId()).getLast();
            assertEquals(admin,audit.actorId());assertEquals("staging-admin",audit.actorName());
            assertEquals("ADMIN_RESOLUTION",audit.eventType());assertEquals(ShopOrderState.MANUAL_REVIEW,audit.fromState());
            assertEquals(ShopOrderState.DELIVERY_PENDING,audit.toState());assertEquals("ADMIN_RESOLVED_CHARGED-UNDELIVERED",audit.reason());
        }
    }

    @Test void shopOrderStateMachineRejectsReplayingTerminalSideEffects() {
        assertTrue(ShopOrderState.PREPARED.canTransitionTo(ShopOrderState.DEBITTING));
        assertTrue(ShopOrderState.DEBITTING.canTransitionTo(ShopOrderState.AMBIGUOUS));
        assertTrue(ShopOrderState.DELIVERING.canTransitionTo(ShopOrderState.COMPLETED));
        assertFalse(ShopOrderState.COMPLETED.canTransitionTo(ShopOrderState.DELIVERY_PENDING));
        assertFalse(ShopOrderState.INSUFFICIENT_FUNDS.canTransitionTo(ShopOrderState.DEBITTING));
        assertFalse(ShopOrderState.FAILED.canTransitionTo(ShopOrderState.DELIVERING));
    }

    @Test void pendingShopDeliveryRemainsFindableBeyondRecentHistoryLimit() throws Exception {
        try(Database db=new Database(temp.toFile())) {
            ShopOrderRepository repo=new ShopOrderRepository(db);UUID player=UUID.randomUUID();long now=System.currentTimeMillis();
            ShopOrder pending=new ShopOrder("old-pending",player,"potion","revision-a","votingplugin",17,
                    ShopOrderState.DELIVERY_PENDING,"item-yaml-snapshot",now,now,null);
            assertTrue(repo.insert(pending));
            for(int i=0;i<55;i++){
                ShopOrder recent=new ShopOrder("recent-"+i,player,"other","revision-b","votingplugin",1,
                        ShopOrderState.COMPLETED,"item-yaml-snapshot",now+i+1,now+i+1,null);
                assertTrue(repo.insert(recent));
            }
            assertEquals(50,repo.forPlayer(player).size());
            assertFalse(repo.forPlayer(player).stream().anyMatch(o->o.orderId().equals("old-pending")));
            assertEquals(List.of(pending),repo.pendingDeliveries(player));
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
            try(var connection=db.connection();var statement=connection.createStatement();var row=statement.executeQuery("SELECT version FROM schema_version")){assertTrue(row.next());assertEquals(6,row.getInt(1));}
            try(var connection=db.connection();var statement=connection.createStatement();var row=statement.executeQuery("SELECT group_id,product_id,product_revision,billing_provider,agreed_price,period_end FROM subscriptions")){
                assertTrue(row.next());assertEquals("homes",row.getString(1));assertEquals("home_3",row.getString(2));assertEquals("legacy-v2",row.getString(3));assertEquals("votingplugin",row.getString(4));assertEquals(2,row.getInt(5));assertEquals(9,row.getLong(6));
            }
            try(var connection=db.connection();var statement=connection.createStatement();var row=statement.executeQuery("PRAGMA table_info(home_access)")){boolean found=false;while(row.next())if(row.getString("name").equals("home_uuid"))found=true;assertTrue(found);}
        }
        assertTrue(java.nio.file.Files.list(temp.resolve("backups")).anyMatch(path->path.getFileName().toString().startsWith("subscriptions-before-v6-")));
    }

    @Test void schemaFiveShopOrderPriceMigratesToExactDecimalText() throws Exception {
        var file=temp.resolve("subscriptions.db").toFile();UUID player=UUID.randomUUID();
        try(var connection=DriverManager.getConnection("jdbc:sqlite:"+file);var statement=connection.createStatement()){
            statement.execute("CREATE TABLE schema_version(version INTEGER NOT NULL)");statement.execute("INSERT INTO schema_version VALUES(5)");
            statement.execute("CREATE TABLE shop_orders(order_id TEXT PRIMARY KEY,player_uuid TEXT NOT NULL,product_id TEXT NOT NULL,product_revision TEXT NOT NULL,billing_provider TEXT NOT NULL,price INTEGER NOT NULL,state TEXT NOT NULL,item_snapshot TEXT NOT NULL,created_at INTEGER NOT NULL,updated_at INTEGER NOT NULL,error_code TEXT)");
            try(var insert=connection.prepareStatement("INSERT INTO shop_orders VALUES(?,?,?,?,?,?,?,?,?,?,?)")){
                insert.setString(1,"legacy-order");insert.setString(2,player.toString());insert.setString(3,"potion");insert.setString(4,"r1");
                insert.setString(5,"votingplugin");insert.setInt(6,17);insert.setString(7,"COMPLETED");insert.setString(8,"item-snapshot");
                insert.setLong(9,1);insert.setLong(10,2);insert.setString(11,null);insert.executeUpdate();
            }
        }
        try(Database db=new Database(temp.toFile())){
            ShopOrder order=new ShopOrderRepository(db).find("legacy-order").orElseThrow();
            assertEquals(new java.math.BigDecimal("17"),order.price());
            try(var connection=db.connection();var statement=connection.createStatement();var row=statement.executeQuery("SELECT price_amount FROM shop_orders WHERE order_id='legacy-order'")){
                assertTrue(row.next());assertEquals("17",row.getString(1));
            }
        }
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

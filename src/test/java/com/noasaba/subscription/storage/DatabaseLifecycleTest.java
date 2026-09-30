package com.noasaba.subscription.storage;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.SQLException;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class DatabaseLifecycleTest {
    @TempDir Path temp;

    @Test void closeDoesNotBlockCallerAndAcceptedDatabaseWorkClosesItsConnection() throws Exception {
        Database database=new Database(temp.toFile());
        CountDownLatch connectionOpen=new CountDownLatch(1);
        CountDownLatch continueWork=new CountDownLatch(1);
        CompletableFuture<Void> task=new CompletableFuture<>();
        CompletableFuture<Void> queuedTask=new CompletableFuture<>();
        String player=UUID.randomUUID().toString();
        String queuedPlayer=UUID.randomUUID().toString();

        database.executor().execute(()->{
            try(var connection=database.connection();var statement=connection.prepareStatement(
                    "INSERT INTO history(player_uuid,event_type,amount,created_at) VALUES(?,'DB_CLOSE_TEST',0,?)")){
                connectionOpen.countDown();
                if(!continueWork.await(5,TimeUnit.SECONDS))throw new SQLException("Timed out waiting to finish test DB task");
                statement.setString(1,player);statement.setLong(2,System.currentTimeMillis());statement.executeUpdate();
                task.complete(null);
            }catch(Throwable failure){task.completeExceptionally(failure);}
        });
        assertTrue(connectionOpen.await(5,TimeUnit.SECONDS));

        // The single worker is held above, so this task is accepted into the executor queue
        // and must still be allowed to open its short-lived JDBC connection after shutdown.
        database.executor().execute(()->{
            try(var connection=database.connection();var statement=connection.prepareStatement(
                    "INSERT INTO history(player_uuid,event_type,amount,created_at) VALUES(?,'DB_CLOSE_QUEUED_TEST',0,?)")){
                statement.setString(1,queuedPlayer);statement.setLong(2,System.currentTimeMillis());statement.executeUpdate();
                queuedTask.complete(null);
            }catch(Throwable failure){queuedTask.completeExceptionally(failure);}
        });

        Thread closer=new Thread(database::close,"database-close-test");
        closer.start();
        try{
            closer.join(1_000);
            assertFalse(closer.isAlive(),"Database.close must not wait for JDBC work on the Bukkit disable thread");
        }finally{
            continueWork.countDown();
            closer.join(5_000);
        }

        assertFalse(closer.isAlive());
        task.get(5,TimeUnit.SECONDS);
        queuedTask.get(5,TimeUnit.SECONDS);
        assertTrue(database.executor().awaitTermination(5,TimeUnit.SECONDS));
        assertThrows(SQLException.class,database::connection,"closed database must reject new connections");

        try(Database reopened=new Database(temp.toFile());var connection=reopened.connection();
            var query=connection.prepareStatement("SELECT COUNT(*) FROM history WHERE player_uuid=? AND event_type=?")){
            query.setString(1,player);
            query.setString(2,"DB_CLOSE_TEST");
            try(var result=query.executeQuery()){
                assertTrue(result.next());
                assertEquals(1,result.getInt(1),"accepted DB work must drain and release its JDBC connection");
            }
            query.setString(1,queuedPlayer);
            query.setString(2,"DB_CLOSE_QUEUED_TEST");
            try(var result=query.executeQuery()){
                assertTrue(result.next());
                assertEquals(1,result.getInt(1),"queued accepted work must drain after shutdown and release its JDBC connection");
            }
        }
    }
}

package com.noasaba.subscription.storage;

import java.io.File;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

public final class Database implements AutoCloseable {
    public static final int SCHEMA_VERSION = 6;
    private final String jdbcUrl;
    private final AtomicBoolean closed = new AtomicBoolean();
    private final ThreadLocal<Boolean> databaseWorker = ThreadLocal.withInitial(()->false);
    private final ExecutorService executor = new ThreadPoolExecutor(1,1,0L,TimeUnit.MILLISECONDS,new LinkedBlockingQueue<>(),r->{
        Thread t=new Thread(r,"NoasabaSubscription-DB");t.setDaemon(true);return t;
    }){
        @Override protected void beforeExecute(Thread thread,Runnable task){databaseWorker.set(true);super.beforeExecute(thread,task);}
        @Override protected void afterExecute(Runnable task,Throwable failure){try{super.afterExecute(task,failure);}finally{databaseWorker.remove();}}
    };

    public Database(File dataFolder) throws SQLException {
        if (!dataFolder.exists() && !dataFolder.mkdirs()) throw new SQLException("Could not create data directory: " + dataFolder);
        File file = new File(dataFolder, "subscriptions.db");
        boolean existed = file.isFile() && file.length() > 0;
        this.jdbcUrl = "jdbc:sqlite:" + file.getAbsolutePath();
        try (Connection c = DriverManager.getConnection(jdbcUrl); Statement s = c.createStatement()) {
            s.execute("PRAGMA journal_mode=WAL");
            s.execute("PRAGMA busy_timeout=5000");
            s.execute("PRAGMA foreign_keys=ON");
            int version = readVersion(s);
            if (existed && version < SCHEMA_VERSION) backupBeforeMigration(dataFolder, file);
            c.setAutoCommit(false);
            try {
                migrate(s, version);
                c.commit();
            } catch (SQLException failure) {
                c.rollback();
                throw failure;
            }
        }
    }

    private static int readVersion(Statement s) throws SQLException {
        try (var tables = s.executeQuery("SELECT 1 FROM sqlite_master WHERE type='table' AND name='schema_version'")) {
            if (!tables.next()) return 0;
        }
        try (var rs = s.executeQuery("SELECT COALESCE(MAX(version),0) FROM schema_version")) {
            return rs.next() ? rs.getInt(1) : 0;
        }
    }

    private static void backupBeforeMigration(File dataFolder, File database) throws SQLException {
        File backups = new File(dataFolder, "backups");
        if (!backups.exists() && !backups.mkdirs()) throw new SQLException("Could not create database backup directory");
        File target = new File(backups, "subscriptions-before-v" + SCHEMA_VERSION + "-" + Instant.now().toEpochMilli() + ".db");
        String escaped = target.getAbsolutePath().replace("'", "''");
        try (Connection c = DriverManager.getConnection("jdbc:sqlite:" + database.getAbsolutePath()); Statement s = c.createStatement()) {
            s.execute("PRAGMA busy_timeout=5000");
            s.execute("VACUUM INTO '" + escaped + "'");
        } catch (SQLException failure) {
            throw new SQLException("Could not create pre-migration SQLite backup; startup aborted", failure);
        }
    }

    private Connection open() throws SQLException {
        Connection c = DriverManager.getConnection(jdbcUrl);
        try (Statement s = c.createStatement()) { s.execute("PRAGMA busy_timeout=5000"); s.execute("PRAGMA foreign_keys=ON"); }
        return c;
    }
    public ExecutorService executor() { return executor; }
    public Connection connection() throws SQLException {
        if(closed.get()&&!databaseWorker.get())throw new SQLException("Subscription database is closed");
        Connection connection=open();
        if(closed.get()&&!databaseWorker.get()){
            connection.close();
            throw new SQLException("Subscription database is closed");
        }
        return connection;
    }

    private void migrate(Statement s, int current) throws SQLException {
        s.execute("CREATE TABLE IF NOT EXISTS schema_version(version INTEGER NOT NULL)");
        if (current == 0) s.executeUpdate("INSERT INTO schema_version VALUES (1)");
        if (current > SCHEMA_VERSION) throw new SQLException("Database schema is newer than this plugin");

        s.execute("CREATE TABLE IF NOT EXISTS subscriptions(player_uuid TEXT PRIMARY KEY, plan_id TEXT NOT NULL, status TEXT NOT NULL, period_start INTEGER NOT NULL, period_end INTEGER NOT NULL, auto_renew INTEGER NOT NULL, next_plan_id TEXT, agreed_price INTEGER NOT NULL, terms_version INTEGER NOT NULL, last_failure TEXT, created_at INTEGER NOT NULL, updated_at INTEGER NOT NULL)");
        s.execute("CREATE TABLE IF NOT EXISTS operations(operation_id TEXT PRIMARY KEY, player_uuid TEXT NOT NULL, operation_type TEXT NOT NULL, plan_id TEXT, amount INTEGER NOT NULL, state TEXT NOT NULL, created_at INTEGER NOT NULL, updated_at INTEGER NOT NULL, error_code TEXT, metadata TEXT)");
        s.execute("CREATE INDEX IF NOT EXISTS operations_player_idx ON operations(player_uuid, created_at)");
        s.execute("CREATE TABLE IF NOT EXISTS history(id INTEGER PRIMARY KEY AUTOINCREMENT, player_uuid TEXT NOT NULL, event_type TEXT NOT NULL, plan_id TEXT, amount INTEGER NOT NULL, old_expiry INTEGER, new_expiry INTEGER, created_at INTEGER NOT NULL, metadata TEXT)");
        s.execute("CREATE TABLE IF NOT EXISTS home_access(player_uuid TEXT NOT NULL, home_uuid TEXT NOT NULL, home_key TEXT NOT NULL, selected_at INTEGER NOT NULL, state TEXT NOT NULL DEFAULT 'DORMANT', updated_at INTEGER NOT NULL, PRIMARY KEY(player_uuid, home_uuid))");
        s.execute("CREATE INDEX IF NOT EXISTS home_access_player_idx ON home_access(player_uuid, selected_at DESC)");
        s.execute("CREATE TABLE IF NOT EXISTS home_access_state(player_uuid TEXT PRIMARY KEY, effective_limit INTEGER NOT NULL, updated_at INTEGER NOT NULL)");
        s.execute("CREATE TABLE IF NOT EXISTS shop_orders(order_id TEXT PRIMARY KEY, player_uuid TEXT NOT NULL, product_id TEXT NOT NULL, product_revision TEXT NOT NULL, billing_provider TEXT NOT NULL, price INTEGER NOT NULL, price_amount TEXT NOT NULL DEFAULT '0', state TEXT NOT NULL, item_snapshot TEXT NOT NULL, created_at INTEGER NOT NULL, updated_at INTEGER NOT NULL, error_code TEXT)");
        s.execute("CREATE INDEX IF NOT EXISTS shop_orders_player_idx ON shop_orders(player_uuid, created_at)");
        s.execute("CREATE INDEX IF NOT EXISTS shop_orders_pending_player_idx ON shop_orders(player_uuid, state, created_at)");
        s.execute("CREATE TABLE IF NOT EXISTS shop_order_events(event_id INTEGER PRIMARY KEY AUTOINCREMENT, order_id TEXT NOT NULL, actor_uuid TEXT, actor_name TEXT NOT NULL, event_type TEXT NOT NULL, from_state TEXT, to_state TEXT NOT NULL, reason TEXT, created_at INTEGER NOT NULL, FOREIGN KEY(order_id) REFERENCES shop_orders(order_id))");
        s.execute("CREATE INDEX IF NOT EXISTS shop_order_events_order_idx ON shop_order_events(order_id, event_id)");

        int version = current;
        if (version < 2) { s.executeUpdate("UPDATE schema_version SET version=2"); version = 2; }
        if (version < 3) migrateSubscriptionsToGroups(s);
        if (version < 4) { s.executeUpdate("UPDATE schema_version SET version=4"); version = 4; }
        if (version < 5) { s.executeUpdate("UPDATE schema_version SET version=5"); version = 5; }
        if (version < 6) {
            addColumn(s,"shop_orders","price_amount","TEXT NOT NULL DEFAULT '0'");
            s.executeUpdate("UPDATE shop_orders SET price_amount=CAST(price AS TEXT) WHERE price_amount='0'");
            s.executeUpdate("UPDATE schema_version SET version=6");
            version=6;
        }
        s.executeUpdate("UPDATE schema_version SET version=" + SCHEMA_VERSION);
    }

    private static void migrateSubscriptionsToGroups(Statement s) throws SQLException {
        s.execute("ALTER TABLE subscriptions RENAME TO subscriptions_v2");
        s.execute("CREATE TABLE subscriptions(subscription_id TEXT NOT NULL UNIQUE, player_uuid TEXT NOT NULL, group_id TEXT NOT NULL, product_id TEXT NOT NULL, product_revision TEXT NOT NULL, billing_provider TEXT NOT NULL, agreed_price INTEGER NOT NULL, duration_ms INTEGER NOT NULL, entitlements_snapshot TEXT NOT NULL, terms_snapshot TEXT NOT NULL, status TEXT NOT NULL, period_start INTEGER NOT NULL, period_end INTEGER NOT NULL, auto_renew INTEGER NOT NULL, next_product_id TEXT, next_product_revision TEXT, next_price INTEGER, terms_version INTEGER NOT NULL, last_failure TEXT, created_at INTEGER NOT NULL, updated_at INTEGER NOT NULL, PRIMARY KEY(player_uuid,group_id))");
        s.execute("""
                INSERT INTO subscriptions(subscription_id,player_uuid,group_id,product_id,product_revision,billing_provider,agreed_price,duration_ms,entitlements_snapshot,terms_snapshot,status,period_start,period_end,auto_renew,next_product_id,next_product_revision,next_price,terms_version,last_failure,created_at,updated_at)
                SELECT lower(hex(randomblob(16))),player_uuid,'homes',plan_id,'legacy-v2','votingplugin',agreed_price,
                  max(0,period_end-period_start),
                  CASE plan_id
                    WHEN 'home_2' THEN 'huskhomes-home-limit\tlimit=2'
                    WHEN 'home_3' THEN 'huskhomes-home-limit\tlimit=3'
                    WHEN 'home_plus' THEN 'huskhomes-home-limit\tlimit=3\nhuskhomes-public-home-limit\tlimit=1'
                    ELSE '' END,
                  'legacy-price='||agreed_price||';terms-version='||terms_version,
                  status,period_start,period_end,auto_renew,next_plan_id,NULL,NULL,terms_version,last_failure,created_at,updated_at
                FROM subscriptions_v2
                """);
        s.execute("DROP TABLE subscriptions_v2");
        addColumn(s, "operations", "subscription_id", "TEXT");
        addColumn(s, "operations", "group_id", "TEXT");
        addColumn(s, "operations", "product_id", "TEXT");
        addColumn(s, "operations", "product_revision", "TEXT");
        addColumn(s, "operations", "billing_provider", "TEXT");
        addColumn(s, "history", "subscription_id", "TEXT");
        addColumn(s, "history", "group_id", "TEXT");
        addColumn(s, "history", "product_id", "TEXT");
        addColumn(s, "history", "product_revision", "TEXT");
        addColumn(s, "history", "billing_provider", "TEXT");
        s.execute("CREATE INDEX IF NOT EXISTS subscriptions_group_idx ON subscriptions(player_uuid,group_id,status)");
    }

    private static void addColumn(Statement s, String table, String column, String type) throws SQLException {
        try (var result = s.executeQuery("PRAGMA table_info(" + table + ")")) {
            while (result.next()) if (column.equalsIgnoreCase(result.getString("name"))) return;
        }
        s.execute("ALTER TABLE " + table + " ADD COLUMN " + column + " " + type);
    }

    @Override public void close() {
        if(closed.compareAndSet(false,true))executor.shutdown();
    }
}

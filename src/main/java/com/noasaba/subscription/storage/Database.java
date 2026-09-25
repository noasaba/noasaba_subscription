package com.noasaba.subscription.storage;


import java.io.File;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

public final class Database implements AutoCloseable {
    private final String jdbcUrl;
    private final ExecutorService executor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "NoasabaSubscription-DB"); t.setDaemon(true); return t;
    });

    public Database(File dataFolder) throws SQLException {
        if(!dataFolder.exists() && !dataFolder.mkdirs()) throw new SQLException("Could not create data directory: "+dataFolder);
        File file = new File(dataFolder, "subscriptions.db");
        this.jdbcUrl = "jdbc:sqlite:" + file.getAbsolutePath();
        try (Connection c = DriverManager.getConnection(jdbcUrl); Statement s = c.createStatement()) {
            s.execute("PRAGMA journal_mode=WAL");
            s.execute("PRAGMA busy_timeout=5000");
            s.execute("PRAGMA foreign_keys=ON");
            c.setAutoCommit(false);
            migrate(s);
            c.commit();
        }
    }

    private Connection open() throws SQLException { Connection c=DriverManager.getConnection(jdbcUrl); try(Statement s=c.createStatement()){s.execute("PRAGMA busy_timeout=5000");s.execute("PRAGMA foreign_keys=ON");} return c; }
    public ExecutorService executor() { return executor; }
    public Connection connection() throws SQLException { return open(); }

    private void migrate(Statement s) throws SQLException {
        s.execute("CREATE TABLE IF NOT EXISTS schema_version(version INTEGER NOT NULL)");
        try (var rs = s.executeQuery("SELECT COUNT(*) FROM schema_version")) {
            if (rs.next() && rs.getInt(1) == 0) s.executeUpdate("INSERT INTO schema_version VALUES (1)");
        }
        try(var rs=s.executeQuery("SELECT MAX(version) FROM schema_version")) { if(rs.next() && rs.getInt(1)>2) throw new SQLException("Database schema is newer than this plugin"); }
        s.execute("CREATE TABLE IF NOT EXISTS subscriptions(player_uuid TEXT PRIMARY KEY, plan_id TEXT NOT NULL, status TEXT NOT NULL, period_start INTEGER NOT NULL, period_end INTEGER NOT NULL, auto_renew INTEGER NOT NULL, next_plan_id TEXT, agreed_price INTEGER NOT NULL, terms_version INTEGER NOT NULL, last_failure TEXT, created_at INTEGER NOT NULL, updated_at INTEGER NOT NULL)");
        s.execute("CREATE TABLE IF NOT EXISTS operations(operation_id TEXT PRIMARY KEY, player_uuid TEXT NOT NULL, operation_type TEXT NOT NULL, plan_id TEXT, amount INTEGER NOT NULL, state TEXT NOT NULL, created_at INTEGER NOT NULL, updated_at INTEGER NOT NULL, error_code TEXT, metadata TEXT)");
        s.execute("CREATE INDEX IF NOT EXISTS operations_player_idx ON operations(player_uuid, created_at)");
        s.execute("CREATE TABLE IF NOT EXISTS history(id INTEGER PRIMARY KEY AUTOINCREMENT, player_uuid TEXT NOT NULL, event_type TEXT NOT NULL, plan_id TEXT, amount INTEGER NOT NULL, old_expiry INTEGER, new_expiry INTEGER, created_at INTEGER NOT NULL, metadata TEXT)");
        s.execute("CREATE TABLE IF NOT EXISTS home_access(player_uuid TEXT NOT NULL, home_uuid TEXT NOT NULL, home_key TEXT NOT NULL, selected_at INTEGER NOT NULL, state TEXT NOT NULL DEFAULT 'DORMANT', updated_at INTEGER NOT NULL, PRIMARY KEY(player_uuid, home_uuid))");
        s.execute("CREATE INDEX IF NOT EXISTS home_access_player_idx ON home_access(player_uuid, selected_at DESC)");
        s.execute("CREATE TABLE IF NOT EXISTS home_access_state(player_uuid TEXT PRIMARY KEY, effective_limit INTEGER NOT NULL, updated_at INTEGER NOT NULL)");
        s.executeUpdate("UPDATE schema_version SET version=2");
    }

    @Override public void close() {
        executor.shutdown();
        try { if(!executor.awaitTermination(10,TimeUnit.SECONDS)) executor.shutdownNow(); }
        catch(InterruptedException e) { executor.shutdownNow(); Thread.currentThread().interrupt(); }
    }
}

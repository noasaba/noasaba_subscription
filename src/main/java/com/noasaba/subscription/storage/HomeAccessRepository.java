package com.noasaba.subscription.storage;

import java.sql.SQLException;
import java.util.*;

/** Stores only explicit Home choices. HuskHomes remains the Home source of truth. */
public final class HomeAccessRepository {
    private final Database database;

    public HomeAccessRepository(Database database) { this.database = database; }

    public Map<UUID, String> selections(UUID player) throws SQLException {
        Map<UUID, String> result = new LinkedHashMap<>();
        try (var connection = database.connection();
             var statement = connection.prepareStatement("SELECT home_uuid,home_key FROM home_access WHERE player_uuid=? AND selected_at>0 ORDER BY selected_at DESC,home_uuid")) {
            statement.setString(1, player.toString());
            try (var rows = statement.executeQuery()) {
                while (rows.next()) result.put(UUID.fromString(rows.getString(1)), rows.getString(2));
            }
        }
        return result;
    }

    public AccessState accessState(UUID player) throws SQLException {
        Set<UUID> active=new LinkedHashSet<>(); Integer limit=null;
        try(var connection=database.connection();var statement=connection.prepareStatement("SELECT home_uuid FROM home_access WHERE player_uuid=? AND state='ACTIVE' ORDER BY selected_at DESC,home_uuid")) {
            statement.setString(1,player.toString()); try(var rows=statement.executeQuery()){while(rows.next())active.add(UUID.fromString(rows.getString(1)));}
        }
        try(var connection=database.connection();var statement=connection.prepareStatement("SELECT effective_limit FROM home_access_state WHERE player_uuid=?")) {
            statement.setString(1,player.toString()); try(var rows=statement.executeQuery()){if(rows.next())limit=rows.getInt(1);}
        }
        return new AccessState(active,limit);
    }

    public void saveAccess(UUID player, Collection<HomeRow> homes, Set<UUID> active, int limit, long now) throws SQLException {
        try(var connection=database.connection()) {
            connection.setAutoCommit(false);
            try(var statement=connection.prepareStatement("INSERT INTO home_access(player_uuid,home_uuid,home_key,selected_at,state,updated_at) VALUES(?,?,?,0,?,?) ON CONFLICT(player_uuid,home_uuid) DO UPDATE SET home_key=excluded.home_key,state=excluded.state,updated_at=excluded.updated_at")) {
                for(HomeRow home:homes) { statement.setString(1,player.toString());statement.setString(2,home.id().toString());statement.setString(3,home.key());statement.setString(4,active.contains(home.id())?"ACTIVE":"DORMANT");statement.setLong(5,now);statement.addBatch(); }
                statement.executeBatch();
            }
            try(var statement=connection.prepareStatement("INSERT INTO home_access_state(player_uuid,effective_limit,updated_at) VALUES(?,?,?) ON CONFLICT(player_uuid) DO UPDATE SET effective_limit=excluded.effective_limit,updated_at=excluded.updated_at")) {
                statement.setString(1,player.toString());statement.setInt(2,limit);statement.setLong(3,now);statement.executeUpdate();
            }
            connection.commit();
        }
    }

    public void select(UUID player, UUID home, String key, long now) throws SQLException {
        try (var connection = database.connection();
             var statement = connection.prepareStatement("INSERT INTO home_access(player_uuid,home_uuid,home_key,selected_at,state,updated_at) VALUES(?,?,?,?, 'DORMANT', ?) ON CONFLICT(player_uuid,home_uuid) DO UPDATE SET home_key=excluded.home_key,selected_at=excluded.selected_at,updated_at=excluded.updated_at")) {
            statement.setString(1,player.toString()); statement.setString(2,home.toString()); statement.setString(3,key); statement.setLong(4,now); statement.setLong(5,now); statement.executeUpdate();
        }
    }

    public void updateKey(UUID player, UUID home, String key, long now) throws SQLException {
        try (var connection=database.connection(); var statement=connection.prepareStatement("UPDATE home_access SET home_key=?,updated_at=? WHERE player_uuid=? AND home_uuid=?")) {
            statement.setString(1,key); statement.setLong(2,now); statement.setString(3,player.toString()); statement.setString(4,home.toString()); statement.executeUpdate();
        }
    }

    public void delete(UUID player, UUID home) throws SQLException {
        try (var connection=database.connection(); var statement=connection.prepareStatement("DELETE FROM home_access WHERE player_uuid=? AND home_uuid=?")) {
            statement.setString(1,player.toString()); statement.setString(2,home.toString()); statement.executeUpdate();
        }
    }

    public void deleteAll(UUID player) throws SQLException {
        try (var connection=database.connection(); var statement=connection.prepareStatement("DELETE FROM home_access WHERE player_uuid=?")) {
            statement.setString(1,player.toString()); statement.executeUpdate();
        }
        try(var connection=database.connection();var statement=connection.prepareStatement("DELETE FROM home_access_state WHERE player_uuid=?")) { statement.setString(1,player.toString());statement.executeUpdate(); }
    }

    public record AccessState(Set<UUID> active, Integer effectiveLimit) { }
    public record HomeRow(UUID id, String key) { }
}

package com.noasaba.subscription.storage;

import java.sql.SQLException;
import java.util.UUID;

public final class HistoryRepository {
    private final Database db;
    public HistoryRepository(Database db) { this.db=db; }
    public void append(UUID player, String event, String plan, int amount, Long oldExpiry, Long newExpiry, String metadata) throws SQLException {
        try(var c=db.connection();var p=c.prepareStatement("INSERT INTO history(player_uuid,event_type,plan_id,amount,old_expiry,new_expiry,created_at,metadata) VALUES(?,?,?,?,?,?,?,?)")) {
            p.setString(1,player.toString()); p.setString(2,event); p.setString(3,plan); p.setInt(4,amount);
            if(oldExpiry==null)p.setNull(5,java.sql.Types.BIGINT);else p.setLong(5,oldExpiry);
            if(newExpiry==null)p.setNull(6,java.sql.Types.BIGINT);else p.setLong(6,newExpiry);
            p.setLong(7,System.currentTimeMillis());p.setString(8,metadata);p.executeUpdate();
        }
    }
}

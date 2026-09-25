package com.noasaba.subscription.storage;

import java.sql.SQLException;
import java.util.UUID;

public final class HistoryRepository {
    private final Database db;
    public HistoryRepository(Database db) { this.db=db; }
    public boolean hasOperation(UUID player,String operationId) throws SQLException {
        try(var c=db.connection();var p=c.prepareStatement("SELECT 1 FROM history WHERE player_uuid=? AND metadata=? AND event_type IN ('PURCHASE','RENEWAL') LIMIT 1")){
            p.setString(1,player.toString());p.setString(2,operationId);try(var r=p.executeQuery()){return r.next();}
        }
    }
    public void append(UUID player, String event, String plan, int amount, Long oldExpiry, Long newExpiry, String metadata) throws SQLException {
        append(player,event,plan,amount,oldExpiry,newExpiry,metadata,null,"homes","legacy-v2","votingplugin");
    }
    public void append(UUID player,String event,String product,int amount,Long oldExpiry,Long newExpiry,String metadata,
                       String subscriptionId,String groupId,String revision,String provider) throws SQLException {
        try(var c=db.connection();var p=c.prepareStatement("INSERT INTO history(player_uuid,event_type,plan_id,amount,old_expiry,new_expiry,created_at,metadata,subscription_id,group_id,product_id,product_revision,billing_provider) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?)")) {
            p.setString(1,player.toString()); p.setString(2,event); p.setString(3,product); p.setInt(4,amount);
            if(oldExpiry==null)p.setNull(5,java.sql.Types.BIGINT);else p.setLong(5,oldExpiry);
            if(newExpiry==null)p.setNull(6,java.sql.Types.BIGINT);else p.setLong(6,newExpiry);
            p.setLong(7,System.currentTimeMillis());p.setString(8,metadata);p.setString(9,subscriptionId);p.setString(10,groupId);p.setString(11,product);p.setString(12,revision);p.setString(13,provider);p.executeUpdate();
        }
    }
}

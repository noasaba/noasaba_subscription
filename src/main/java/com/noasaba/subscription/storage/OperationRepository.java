package com.noasaba.subscription.storage;

import com.noasaba.subscription.domain.BillingOperation;
import com.noasaba.subscription.domain.BillingOperationState;
import java.sql.SQLException;
import java.util.Optional;

public final class OperationRepository {
    private final Database db;
    public OperationRepository(Database db) { this.db = db; }
    public boolean insert(BillingOperation o) throws SQLException {
        try (var c=db.connection(); var p=c.prepareStatement("INSERT OR IGNORE INTO operations VALUES(?,?,?,?,?,?,?,?,?,?)")) {
            p.setString(1,o.operationId()); p.setString(2,o.playerId().toString()); p.setString(3,o.operationType()); p.setString(4,o.planId());
            p.setInt(5,o.amount()); p.setString(6,o.state().name()); p.setLong(7,o.createdAt()); p.setLong(8,o.updatedAt()); p.setString(9,o.errorCode()); p.setString(10,o.metadata());
            return p.executeUpdate()==1;
        }
    }
    public void transition(String id, BillingOperationState state, String error) throws SQLException {
        try (var c=db.connection(); var p=c.prepareStatement("UPDATE operations SET state=?,error_code=?,updated_at=? WHERE operation_id=?")) {
            p.setString(1,state.name()); p.setString(2,error); p.setLong(3,System.currentTimeMillis()); p.setString(4,id); p.executeUpdate();
        }
    }
    public Optional<BillingOperation> get(String id) throws SQLException {
        try(var c=db.connection();var p=c.prepareStatement("SELECT * FROM operations WHERE operation_id=?")) { p.setString(1,id); try(var r=p.executeQuery()) {
            if(!r.next()) return Optional.empty(); return Optional.of(new BillingOperation(id,java.util.UUID.fromString(r.getString("player_uuid")),r.getString("operation_type"),r.getString("plan_id"),r.getInt("amount"),BillingOperationState.valueOf(r.getString("state")),r.getLong("created_at"),r.getLong("updated_at"),r.getString("error_code"),r.getString("metadata")));
        }}
    }
    public java.util.List<BillingOperation> findRecoverable() throws SQLException {
        try(var c=db.connection();var p=c.prepareStatement("SELECT * FROM operations WHERE state NOT IN ('COMPLETED','INSUFFICIENT_FUNDS','FAILED','AMBIGUOUS') ORDER BY created_at");var r=p.executeQuery()) {
            java.util.List<BillingOperation> out=new java.util.ArrayList<>();
            while(r.next()) out.add(new BillingOperation(r.getString("operation_id"),java.util.UUID.fromString(r.getString("player_uuid")),r.getString("operation_type"),r.getString("plan_id"),r.getInt("amount"),BillingOperationState.valueOf(r.getString("state")),r.getLong("created_at"),r.getLong("updated_at"),r.getString("error_code"),r.getString("metadata")));
            return out;
        }
    }
}

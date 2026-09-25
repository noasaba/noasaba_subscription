package com.noasaba.subscription.storage;

import com.noasaba.subscription.domain.BillingOperation;
import com.noasaba.subscription.domain.BillingOperationState;
import java.sql.SQLException;
import java.util.Optional;

public final class OperationRepository {
    private final Database db;
    public OperationRepository(Database db) { this.db = db; }
    public boolean insert(BillingOperation o) throws SQLException {
        try (var c=db.connection(); var p=c.prepareStatement("INSERT OR IGNORE INTO operations(operation_id,player_uuid,operation_type,plan_id,amount,state,created_at,updated_at,error_code,metadata,subscription_id,group_id,product_id,product_revision,billing_provider) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)")) {
            p.setString(1,o.operationId()); p.setString(2,o.playerId().toString()); p.setString(3,o.operationType()); p.setString(4,o.planId());
            p.setInt(5,o.amount()); p.setString(6,o.state().name()); p.setLong(7,o.createdAt()); p.setLong(8,o.updatedAt()); p.setString(9,o.errorCode()); p.setString(10,o.metadata());
            p.setString(11,o.subscriptionId());p.setString(12,o.groupId());p.setString(13,o.productId());p.setString(14,o.productRevision());p.setString(15,o.billingProvider());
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
            if(!r.next()) return Optional.empty(); return Optional.of(read(r));
        }}
    }
    public java.util.List<BillingOperation> findRecoverable() throws SQLException {
        try(var c=db.connection();var p=c.prepareStatement("SELECT * FROM operations WHERE state NOT IN ('COMPLETED','INSUFFICIENT_FUNDS','FAILED','AMBIGUOUS') ORDER BY created_at");var r=p.executeQuery()) {
            java.util.List<BillingOperation> out=new java.util.ArrayList<>();
            while(r.next()) out.add(read(r));
            return out;
        }
    }
    public java.util.List<BillingOperation> findCompletedWithMetadata() throws SQLException {
        try(var c=db.connection();var p=c.prepareStatement("SELECT * FROM operations WHERE state='COMPLETED' AND metadata IS NOT NULL AND product_revision IS NOT NULL AND product_revision!='legacy-v2' ORDER BY created_at");var r=p.executeQuery()){
            java.util.List<BillingOperation> out=new java.util.ArrayList<>();while(r.next())out.add(read(r));return out;
        }
    }

    private static BillingOperation read(java.sql.ResultSet r) throws SQLException {
        String productId=r.getString("product_id");
        if(productId==null)productId=r.getString("plan_id");
        String group=r.getString("group_id");if(group==null)group="homes";
        String revision=r.getString("product_revision");if(revision==null)revision="legacy-v2";
        String provider=r.getString("billing_provider");if(provider==null)provider="votingplugin";
        return new BillingOperation(r.getString("operation_id"),java.util.UUID.fromString(r.getString("player_uuid")),
                r.getString("subscription_id"),group,productId,revision,provider,r.getString("operation_type"),
                r.getInt("amount"),BillingOperationState.valueOf(r.getString("state")),r.getLong("created_at"),
                r.getLong("updated_at"),r.getString("error_code"),r.getString("metadata"));
    }
}

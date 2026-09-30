package com.noasaba.subscription.storage;

import com.noasaba.subscription.domain.BillingOperation;
import com.noasaba.subscription.domain.BillingOperationState;
import com.noasaba.subscription.domain.Subscription;
import java.sql.SQLException;
import java.util.Optional;
import java.util.Set;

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
        try (var c=db.connection()) {
            c.setAutoCommit(false);
            try {
                BillingOperationState current;
                String currentError;
                try (var p=c.prepareStatement("SELECT state,error_code FROM operations WHERE operation_id=?")) {
                    p.setString(1,id);
                    try (var r=p.executeQuery()) {
                        if (!r.next()) throw new SQLException("Billing operation not found: " + id);
                        current=BillingOperationState.valueOf(r.getString("state"));
                        currentError=r.getString("error_code");
                    }
                }
                if (current != state && !current.canTransitionTo(state))
                    throw new SQLException("Invalid billing operation transition: " + current + " -> " + state);
                if (current == state && java.util.Objects.equals(currentError,error)) {
                    c.commit();
                    return;
                }
                try (var p=c.prepareStatement("UPDATE operations SET state=?,error_code=?,updated_at=? WHERE operation_id=? AND state=? AND error_code IS ?")) {
                    p.setString(1,state.name()); p.setString(2,error); p.setLong(3,System.currentTimeMillis());
                    p.setString(4,id); p.setString(5,current.name()); p.setString(6,currentError);
                    if (p.executeUpdate()!=1) throw new SQLException("Billing operation transition lost its compare-and-set race: " + id);
                }
                c.commit();
            } catch (SQLException | RuntimeException failure) {
                c.rollback();
                throw failure;
            }
        }
    }

    /** Atomically records a failed/ambiguous renewal, disables further renewal, and appends history. */
    public void finishRenewalFailure(BillingOperation operation, BillingOperationState target,
                                     Subscription ended, String reason) throws SQLException {
        if (!"RENEWAL".equals(operation.operationType())
                || !operation.playerId().equals(ended.playerId())
                || !java.util.Objects.equals(operation.subscriptionId(),ended.subscriptionId())
                || !java.util.Objects.equals(operation.groupId(),ended.groupId())
                || !Set.of(BillingOperationState.INSUFFICIENT_FUNDS,BillingOperationState.FAILED,
                        BillingOperationState.AMBIGUOUS).contains(target)
                || !BillingOperationState.DEBITTING.canTransitionTo(target))
            throw new IllegalArgumentException("Renewal failure payload does not match a DEBITTING renewal");
        long now=ended.updatedAt();
        try(var c=db.connection()) {
            c.setAutoCommit(false);
            try {
                try(var p=c.prepareStatement("UPDATE operations SET state=?,error_code=?,updated_at=? WHERE operation_id=? AND state='DEBITTING'")) {
                    p.setString(1,target.name());p.setString(2,reason);p.setLong(3,now);p.setString(4,operation.operationId());
                    if(p.executeUpdate()!=1)throw new SQLException("Renewal result was not applied because operation is no longer DEBITTING: "+operation.operationId());
                }
                try(var p=c.prepareStatement("UPDATE subscriptions SET status=?,auto_renew=0,next_product_id=NULL,next_product_revision=NULL,next_price=NULL,last_failure=?,updated_at=? WHERE player_uuid=? AND group_id=? AND subscription_id=? AND status='ACTIVE' AND period_end=?")) {
                    p.setString(1,ended.status().name());p.setString(2,reason);p.setLong(3,now);p.setString(4,ended.playerId().toString());
                    p.setString(5,ended.groupId());p.setString(6,ended.subscriptionId());p.setLong(7,ended.periodEnd());
                    if(p.executeUpdate()!=1)throw new SQLException("Renewal failure could not update the expected active subscription: "+operation.subscriptionId());
                }
                try(var p=c.prepareStatement("INSERT INTO history(player_uuid,event_type,plan_id,amount,old_expiry,new_expiry,created_at,metadata,subscription_id,group_id,product_id,product_revision,billing_provider) VALUES(?,'RENEWAL_FAILED',?,0,?,?,?,?,?,?,?,?,?)")) {
                    p.setString(1,ended.playerId().toString());p.setString(2,ended.productId());p.setLong(3,ended.periodEnd());p.setLong(4,ended.periodEnd());
                    p.setLong(5,now);p.setString(6,"operation="+operation.operationId()+";reason="+reason);p.setString(7,ended.subscriptionId());
                    p.setString(8,ended.groupId());p.setString(9,ended.productId());p.setString(10,ended.productRevision());p.setString(11,ended.billingProvider());p.executeUpdate();
                }
                c.commit();
            } catch(SQLException|RuntimeException failure) {
                c.rollback();
                throw failure;
            }
        }
    }
    /** Resolve a provider-ambiguous debit and append its operator audit in the same transaction. */
    public void resolveAmbiguous(String id,String outcome,java.util.UUID actorId,String actorName,String evidence) throws SQLException {
        String normalized=outcome.toLowerCase(java.util.Locale.ROOT);
        if(!normalized.equals("not-charged")&&!normalized.equals("charged"))
            throw new IllegalArgumentException("Use not-charged or charged");
        java.util.Objects.requireNonNull(actorName,"actorName");
        if(evidence==null||evidence.isBlank()||evidence.length()>512||evidence.chars().anyMatch(Character::isISOControl))
            throw new IllegalArgumentException("Resolution evidence must contain 1-512 printable characters");
        try(var c=db.connection()){
            c.setAutoCommit(false);
            try{
                BillingOperation operation;
                try(var p=c.prepareStatement("SELECT * FROM operations WHERE operation_id=?")){
                    p.setString(1,id);try(var r=p.executeQuery()){
                        if(!r.next())throw new SQLException("Billing operation not found: "+id);
                        operation=read(r);
                    }
                }
                if(operation.state()!=BillingOperationState.AMBIGUOUS)
                    throw new SQLException("Billing operation is not ambiguous: "+operation.state());
                if(!"votingplugin".equalsIgnoreCase(operation.billingProvider()))
                    throw new SQLException("This resolver only supports VotingPlugin operations");
                long now=System.currentTimeMillis();
                BillingOperationState target=normalized.equals("charged")?BillingOperationState.DEBITED:BillingOperationState.FAILED;
                String reason=(normalized.equals("charged")?"ADMIN_CONFIRMED_CHARGED":"ADMIN_CONFIRMED_NOT_CHARGED")+"; evidence="+evidence;
                try(var p=c.prepareStatement("UPDATE operations SET state=?,error_code=?,updated_at=? WHERE operation_id=? AND state='AMBIGUOUS'")){
                    p.setString(1,target.name());p.setString(2,reason);p.setLong(3,now);p.setString(4,id);
                    if(p.executeUpdate()!=1)throw new SQLException("Billing operation resolution lost its compare-and-set race: "+id);
                }
                if(normalized.equals("not-charged")){
                    try(var p=c.prepareStatement("UPDATE subscriptions SET status='EXPIRED',auto_renew=0,next_product_id=NULL,next_product_revision=NULL,next_price=NULL,last_failure=?,updated_at=? WHERE player_uuid=? AND group_id=? AND status='MANUAL_REVIEW' AND (? IS NULL OR subscription_id=?)")){
                        p.setString(1,reason);p.setLong(2,now);p.setString(3,operation.playerId().toString());p.setString(4,operation.groupId());
                        p.setString(5,operation.subscriptionId());p.setString(6,operation.subscriptionId());p.executeUpdate();
                    }
                }
                String metadata="operation="+id+";outcome="+normalized+";actor_uuid="+(actorId==null?"console":actorId)+";actor_name="+actorName+";evidence="+evidence;
                try(var p=c.prepareStatement("INSERT INTO history(player_uuid,event_type,plan_id,amount,old_expiry,new_expiry,created_at,metadata,subscription_id,group_id,product_id,product_revision,billing_provider) VALUES(?,'SUBSCRIPTION_PAYMENT_RESOLVED',?,?,NULL,NULL,?,?,?,?,?,?,?)")){
                    p.setString(1,operation.playerId().toString());p.setString(2,operation.productId());p.setInt(3,operation.amount());p.setLong(4,now);p.setString(5,metadata);
                    p.setString(6,operation.subscriptionId());p.setString(7,operation.groupId());p.setString(8,operation.productId());p.setString(9,operation.productRevision());p.setString(10,operation.billingProvider());p.executeUpdate();
                }
                c.commit();
            }catch(SQLException|RuntimeException failure){c.rollback();throw failure;}
        }
    }
    public Optional<BillingOperation> get(String id) throws SQLException {
        try(var c=db.connection();var p=c.prepareStatement("SELECT * FROM operations WHERE operation_id=?")) { p.setString(1,id); try(var r=p.executeQuery()) {
            if(!r.next()) return Optional.empty(); return Optional.of(read(r));
        }}
    }
    /** A debit is unresolved until its durable operation reaches a known terminal result. */
    public boolean hasUnresolvedDebit(java.util.UUID player) throws SQLException {
        String sql="SELECT 1 FROM operations WHERE player_uuid=? AND COALESCE(billing_provider,'votingplugin')='votingplugin' "
                +"AND state IN ('PREPARED','DEBITTING','DEBITED','SUBSCRIPTION_UPDATED','ENTITLEMENT_PENDING','AMBIGUOUS') UNION ALL "
                +"SELECT 1 FROM subscriptions WHERE player_uuid=? AND billing_provider='votingplugin' "
                +"AND status IN ('PAID_PENDING_ENTITLEMENT','RENEWAL_PENDING','MANUAL_REVIEW') LIMIT 1";
        try(var c=db.connection();var p=c.prepareStatement(sql)){
            p.setString(1,player.toString());p.setString(2,player.toString());try(var r=p.executeQuery()){return r.next();}
        }
    }
    public java.util.List<BillingOperation> findRecoverable() throws SQLException {
        try(var c=db.connection();var p=c.prepareStatement("SELECT * FROM operations WHERE state NOT IN ('COMPLETED','INSUFFICIENT_FUNDS','FAILED','AMBIGUOUS') ORDER BY created_at");var r=p.executeQuery()) {
            java.util.List<BillingOperation> out=new java.util.ArrayList<>();
            while(r.next()) out.add(read(r));
            return out;
        }
    }
    /** Known-paid operations are safe to retry during runtime; DEBITTING is deliberately excluded. */
    public java.util.List<BillingOperation> findPaidPendingRecovery() throws SQLException {
        try(var c=db.connection();var p=c.prepareStatement("SELECT * FROM operations WHERE state IN ('DEBITED','SUBSCRIPTION_UPDATED','ENTITLEMENT_PENDING') ORDER BY player_uuid,created_at");var r=p.executeQuery()) {
            java.util.List<BillingOperation> out=new java.util.ArrayList<>();
            while(r.next()) out.add(read(r));
            return out;
        }
    }
    public java.util.List<BillingOperation> findPaidPendingRecovery(java.util.UUID player) throws SQLException {
        try(var c=db.connection();var p=c.prepareStatement("SELECT * FROM operations WHERE player_uuid=? AND state IN ('DEBITED','SUBSCRIPTION_UPDATED','ENTITLEMENT_PENDING') ORDER BY created_at")) {
            p.setString(1,player.toString());
            try(var r=p.executeQuery()) {
                java.util.List<BillingOperation> out=new java.util.ArrayList<>();
                while(r.next()) out.add(read(r));
                return out;
            }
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

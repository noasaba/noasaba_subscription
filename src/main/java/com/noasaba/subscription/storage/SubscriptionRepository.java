package com.noasaba.subscription.storage;

import com.noasaba.subscription.domain.Subscription;
import com.noasaba.subscription.domain.SubscriptionStatus;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public final class SubscriptionRepository {
    private final Database db;
    public SubscriptionRepository(Database db) { this.db = db; }

    /** Compatibility lookup for the original Home subscription group. */
    public Optional<Subscription> find(UUID player) throws SQLException { return find(player, "homes"); }

    public Optional<Subscription> find(UUID player, String group) throws SQLException {
        try (var c=db.connection();var p=c.prepareStatement("SELECT * FROM subscriptions WHERE player_uuid=? AND group_id=?")) {
            p.setString(1,player.toString()); p.setString(2,group);
            try(var r=p.executeQuery()){return r.next()?Optional.of(read(r)):Optional.empty();}
        }
    }

    public List<Subscription> findAll(UUID player) throws SQLException {
        try(var c=db.connection();var p=c.prepareStatement("SELECT * FROM subscriptions WHERE player_uuid=? ORDER BY group_id")) {
            p.setString(1,player.toString());try(var r=p.executeQuery()){List<Subscription> out=new ArrayList<>();while(r.next())out.add(read(r));return out;}
        }
    }

    public List<Subscription> findAll() throws SQLException {
        try(var c=db.connection();var p=c.prepareStatement("SELECT * FROM subscriptions ORDER BY player_uuid,group_id");var r=p.executeQuery()) {
            List<Subscription> out=new ArrayList<>();while(r.next())out.add(read(r));return out;
        }
    }

    private static Subscription read(java.sql.ResultSet r) throws SQLException {
        return new Subscription(r.getString("subscription_id"),UUID.fromString(r.getString("player_uuid")),
                r.getString("group_id"),r.getString("product_id"),r.getString("product_revision"),
                r.getString("billing_provider"),r.getInt("agreed_price"),r.getLong("duration_ms"),
                r.getString("entitlements_snapshot"),r.getString("terms_snapshot"),
                SubscriptionStatus.valueOf(r.getString("status")),r.getLong("period_start"),r.getLong("period_end"),
                r.getBoolean("auto_renew"),r.getString("next_product_id"),r.getString("next_product_revision"),
                (Integer)r.getObject("next_price"),r.getInt("terms_version"),
                r.getString("last_failure"),r.getLong("created_at"),r.getLong("updated_at"));
    }

    public void save(Subscription s) throws SQLException {
        try (var c=db.connection();var p=c.prepareStatement("""
                INSERT INTO subscriptions(subscription_id,player_uuid,group_id,product_id,product_revision,billing_provider,agreed_price,duration_ms,entitlements_snapshot,terms_snapshot,status,period_start,period_end,auto_renew,next_product_id,next_product_revision,next_price,terms_version,last_failure,created_at,updated_at)
                VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)
                ON CONFLICT(player_uuid,group_id) DO UPDATE SET subscription_id=excluded.subscription_id,product_id=excluded.product_id,product_revision=excluded.product_revision,billing_provider=excluded.billing_provider,agreed_price=excluded.agreed_price,duration_ms=excluded.duration_ms,entitlements_snapshot=excluded.entitlements_snapshot,terms_snapshot=excluded.terms_snapshot,status=excluded.status,period_start=excluded.period_start,period_end=excluded.period_end,auto_renew=excluded.auto_renew,next_product_id=excluded.next_product_id,next_product_revision=excluded.next_product_revision,next_price=excluded.next_price,terms_version=excluded.terms_version,last_failure=excluded.last_failure,created_at=excluded.created_at,updated_at=excluded.updated_at
                """)) {
            p.setString(1,s.subscriptionId());p.setString(2,s.playerId().toString());p.setString(3,s.groupId());p.setString(4,s.productId());
            p.setString(5,s.productRevision());p.setString(6,s.billingProvider());p.setInt(7,s.agreedPrice());p.setLong(8,s.durationMillis());
            p.setString(9,s.entitlementsSnapshot());p.setString(10,s.termsSnapshot());p.setString(11,s.status().name());p.setLong(12,s.periodStart());
            p.setLong(13,s.periodEnd());p.setBoolean(14,s.autoRenew());p.setString(15,s.nextProductId());p.setString(16,s.nextProductRevision());
            if(s.nextPrice()==null)p.setNull(17,java.sql.Types.INTEGER);else p.setInt(17,s.nextPrice());p.setInt(18,s.termsVersion());
            p.setString(19,s.lastFailure());p.setLong(20,s.createdAt());p.setLong(21,s.updatedAt());p.executeUpdate();
        }
    }
}

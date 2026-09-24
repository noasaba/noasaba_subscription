package com.noasaba.subscription.storage;

import com.noasaba.subscription.domain.Subscription;
import com.noasaba.subscription.domain.SubscriptionStatus;
import java.sql.SQLException;
import java.util.Optional;
import java.util.UUID;

public final class SubscriptionRepository {
    private final Database db;
    public SubscriptionRepository(Database db) { this.db = db; }

    public Optional<Subscription> find(UUID id) throws SQLException {
        try (var c = db.connection(); var p = c.prepareStatement("SELECT * FROM subscriptions WHERE player_uuid=?")) {
            p.setString(1, id.toString());
            try (var r = p.executeQuery()) {
                if (!r.next()) return Optional.empty();
                return Optional.of(new Subscription(id, r.getString("plan_id"), SubscriptionStatus.valueOf(r.getString("status")),
                    r.getLong("period_start"), r.getLong("period_end"), r.getBoolean("auto_renew"), r.getString("next_plan_id"),
                    r.getInt("agreed_price"), r.getInt("terms_version"), r.getString("last_failure"), r.getLong("created_at"), r.getLong("updated_at")));
            }
        }
    }

    public java.util.List<Subscription> findAll() throws SQLException {
        try(var c=db.connection();var p=c.prepareStatement("SELECT * FROM subscriptions");var r=p.executeQuery()) {
            java.util.List<Subscription> out=new java.util.ArrayList<>();
            while(r.next()) out.add(new Subscription(UUID.fromString(r.getString("player_uuid")),r.getString("plan_id"),SubscriptionStatus.valueOf(r.getString("status")),r.getLong("period_start"),r.getLong("period_end"),r.getBoolean("auto_renew"),r.getString("next_plan_id"),r.getInt("agreed_price"),r.getInt("terms_version"),r.getString("last_failure"),r.getLong("created_at"),r.getLong("updated_at")));
            return out;
        }
    }

    public void save(Subscription s) throws SQLException {
        try (var c = db.connection(); var p = c.prepareStatement("INSERT INTO subscriptions VALUES(?,?,?,?,?,?,?,?,?,?,?,?) ON CONFLICT(player_uuid) DO UPDATE SET plan_id=excluded.plan_id,status=excluded.status,period_start=excluded.period_start,period_end=excluded.period_end,auto_renew=excluded.auto_renew,next_plan_id=excluded.next_plan_id,agreed_price=excluded.agreed_price,terms_version=excluded.terms_version,last_failure=excluded.last_failure,updated_at=excluded.updated_at")) {
            p.setString(1,s.playerId().toString()); p.setString(2,s.planId()); p.setString(3,s.status().name()); p.setLong(4,s.periodStart()); p.setLong(5,s.periodEnd());
            p.setBoolean(6,s.autoRenew()); p.setString(7,s.nextPlanId()); p.setInt(8,s.agreedPrice()); p.setInt(9,s.termsVersion()); p.setString(10,s.lastFailure());
            p.setLong(11,s.createdAt()); p.setLong(12,s.updatedAt()); p.executeUpdate();
        }
    }
}

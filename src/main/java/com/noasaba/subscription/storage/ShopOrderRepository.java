package com.noasaba.subscription.storage;

import com.noasaba.subscription.domain.ShopOrder;
import com.noasaba.subscription.domain.ShopOrderEvent;
import com.noasaba.subscription.domain.ShopOrderState;
import java.sql.SQLException;
import java.util.*;

public final class ShopOrderRepository {
    private final Database db;
    public ShopOrderRepository(Database db) { this.db = db; }
    public boolean insert(ShopOrder order) throws SQLException {
        try (var c=db.connection()) {
            c.setAutoCommit(false);
            try {
                // Check and insert in one transaction. The per-player service queue handles
                // same-JVM contention; SQLite serializes the durable check against other writers.
                try (var p=c.prepareStatement("SELECT 1 FROM shop_orders WHERE order_id=?")) {
                    p.setString(1,order.orderId());try(var r=p.executeQuery()){if(r.next()){c.commit();return false;}}
                }
                if (hasUnresolvedDebit(c,order.playerId()))
                    throw new UnresolvedDebitException(order.playerId());
                if (hasPendingDelivery(c,order.playerId(),order.productId()))
                    throw new PendingDeliveryException(order.playerId());
                if (hasManualReview(c,order.playerId()))
                    throw new DeliveryReviewException(order.playerId());
            try(var p=c.prepareStatement("INSERT OR IGNORE INTO shop_orders(order_id,player_uuid,product_id,product_revision,billing_provider,price,price_amount,state,item_snapshot,created_at,updated_at,error_code) VALUES(?,?,?,?,?,?,?,?,?,?,?,?)")) {
                p.setString(1,order.orderId()); p.setString(2,order.playerId().toString()); p.setString(3,order.productId());
                p.setString(4,order.productRevision()); p.setString(5,order.billingProvider());
                try{p.setInt(6,order.price().intValueExact());}catch(ArithmeticException fractionalOrLarge){p.setInt(6,0);}
                p.setString(7,order.price().toPlainString());p.setString(8,order.state().name());p.setString(9,order.itemSnapshot());p.setLong(10,order.createdAt());
                p.setLong(11,order.updatedAt());p.setString(12,order.errorCode());
                if(p.executeUpdate()!=1){c.commit();return false;}
            }
            insertEvent(c,order.orderId(),null,"SYSTEM","ORDER_CREATED",null,order.state(),"ORDER_CREATED",order.createdAt());
            c.commit();return true;
            } catch (SQLException | RuntimeException failure) {
                c.rollback();throw failure;
            }
        }
    }
    /** True while this player has a payment whose outcome is not known or not resolved. */
    public boolean hasUnresolvedDebit(UUID player) throws SQLException {
        try(var c=db.connection()){return hasUnresolvedDebit(c,player);}
    }
    /** Prevents a lost checkout response or rapid retry from charging while an earlier item is undelivered. */
    private static boolean hasPendingDelivery(java.sql.Connection c,UUID player,String productId)throws SQLException{
        try(var p=c.prepareStatement("SELECT 1 FROM shop_orders WHERE player_uuid=? AND product_id=? AND state IN ('DELIVERY_PENDING','DELIVERING') LIMIT 1")){
            p.setString(1,player.toString());p.setString(2,productId);try(var r=p.executeQuery()){return r.next();}
        }
    }
    private static boolean hasManualReview(java.sql.Connection c,UUID player)throws SQLException{
        try(var p=c.prepareStatement("SELECT 1 FROM shop_orders WHERE player_uuid=? AND state='MANUAL_REVIEW' LIMIT 1")){
            p.setString(1,player.toString());try(var r=p.executeQuery()){return r.next();}
        }
    }
    private static boolean hasUnresolvedDebit(java.sql.Connection c,UUID player)throws SQLException{
        String sql="SELECT 1 FROM shop_orders o WHERE o.player_uuid=? AND (o.state IN ('PREPARED','DEBITTING','AMBIGUOUS') OR "
                +"(o.state='MANUAL_REVIEW' AND (NOT EXISTS (SELECT 1 FROM shop_order_events e WHERE e.order_id=o.order_id) OR "
                +"EXISTS (SELECT 1 FROM shop_order_events e WHERE e.order_id=o.order_id AND e.event_id=(SELECT MAX(last.event_id) FROM shop_order_events last WHERE last.order_id=o.order_id) "
                +"AND e.from_state IN ('DEBITTING','AMBIGUOUS') AND e.to_state='MANUAL_REVIEW')))) LIMIT 1";
        try(var p=c.prepareStatement(sql)){p.setString(1,player.toString());try(var r=p.executeQuery()){return r.next();}}
    }
    public static final class UnresolvedDebitException extends SQLException {
        public UnresolvedDebitException(UUID player){super("An earlier shop payment for "+player+" is unresolved; no new payment was started");}
    }
    public static final class PendingDeliveryException extends SQLException {
        public PendingDeliveryException(UUID player){super("同じ商品の前の注文が配送待ちです。/shop claimで受取を確認してから再購入してください。");}
    }
    public static final class DeliveryReviewException extends SQLException {
        public DeliveryReviewException(UUID player){super("未解決の配送注文があります。管理者が受取状態を確認するまで追加購入できません。");}
    }
    public void transition(String id, Set<ShopOrderState> expected, ShopOrderState target, String error) throws SQLException {
        transition(id,expected,target,error,null,"SYSTEM","STATE_TRANSITION");
    }
    public void transition(String id, Set<ShopOrderState> expected, ShopOrderState target, String reason,
                           UUID actorId,String actorName,String eventType) throws SQLException {
        if (expected.isEmpty() || expected.stream().anyMatch(state -> !state.canTransitionTo(target)))
            throw new IllegalArgumentException("Invalid shop order transition to " + target);
        Objects.requireNonNull(actorName,"actorName");Objects.requireNonNull(eventType,"eventType");
        String placeholders=String.join(",",Collections.nCopies(expected.size(),"?"));
        String sql="UPDATE shop_orders SET state=?,error_code=?,updated_at=? WHERE order_id=? AND state IN ("+placeholders+")";
        try(var c=db.connection()) {
            c.setAutoCommit(false);
            try {
                ShopOrderState source;
                try(var p=c.prepareStatement("SELECT state FROM shop_orders WHERE order_id=? AND state IN ("+placeholders+")")){
                    p.setString(1,id);int index=2;for(ShopOrderState state:expected)p.setString(index++,state.name());
                    try(var r=p.executeQuery()){if(!r.next())throw new SQLException("Shop order transition rejected (missing or no longer in expected state): "+id);source=ShopOrderState.valueOf(r.getString(1));}
                }
                long now=System.currentTimeMillis();
                try(var p=c.prepareStatement(sql)) {
                    p.setString(1,target.name()); p.setString(2,reason); p.setLong(3,now); p.setString(4,id);
                    int index=5;for(ShopOrderState state:expected)p.setString(index++,state.name());
                    if(p.executeUpdate()!=1) throw new SQLException("Shop order transition lost its compare-and-set race: " + id);
                }
                insertEvent(c,id,actorId,actorName,eventType,source,target,reason,now);
                c.commit();
            }catch(SQLException|RuntimeException failure){c.rollback();throw failure;}
        }
    }
    /** Resolve only outcomes compatible with the last durable side-effect boundary. */
    public void resolveManual(String id,String outcome,UUID actorId,String actorName,String evidence) throws SQLException {
        Objects.requireNonNull(actorName,"actorName");
        Objects.requireNonNull(evidence,"evidence");
        if(evidence.isBlank()||evidence.length()>512||evidence.chars().anyMatch(Character::isISOControl))
            throw new IllegalArgumentException("Resolution evidence must contain 1-512 printable characters");
        String normalized=outcome.toLowerCase(Locale.ROOT);
        try(var c=db.connection()){
            c.setAutoCommit(false);
            try{
                ShopOrderState current;String player;String product;String provider;
                try(var p=c.prepareStatement("SELECT player_uuid,product_id,billing_provider,state FROM shop_orders WHERE order_id=?")){
                    p.setString(1,id);try(var r=p.executeQuery()){
                        if(!r.next())throw new SQLException("Shop order not found: "+id);
                        player=r.getString(1);product=r.getString(2);provider=r.getString(3);current=ShopOrderState.valueOf(r.getString(4));
                    }
                }
                if(current!=ShopOrderState.MANUAL_REVIEW&&current!=ShopOrderState.AMBIGUOUS)
                    throw new ResolutionRejectedException("Order is not awaiting manual review: "+current);
                ShopOrderState previous=null;
                try(var p=c.prepareStatement("SELECT from_state FROM shop_order_events WHERE order_id=? ORDER BY event_id DESC LIMIT 1")){
                    p.setString(1,id);try(var r=p.executeQuery()){if(r.next()&&r.getString(1)!=null)previous=ShopOrderState.valueOf(r.getString(1));}
                }
                if(!isResolutionAllowed(current,previous,normalized))
                    throw new ResolutionRejectedException("Outcome "+normalized+" is inconsistent with the recorded payment/delivery stage; inspect provider records and inventory first");
                ShopOrderState target=switch(normalized){case "not-charged"->ShopOrderState.FAILED;case "charged-delivered"->ShopOrderState.COMPLETED;case "charged-undelivered"->ShopOrderState.DELIVERY_PENDING;default->throw new ResolutionRejectedException("Use not-charged, charged-delivered, or charged-undelivered");};
                if(!current.canTransitionTo(target))throw new ResolutionRejectedException("Invalid resolution transition: "+current+" -> "+target);
                long now=System.currentTimeMillis();String reason="ADMIN_RESOLVED_"+normalized.toUpperCase(Locale.ROOT)+"; evidence="+evidence;
                try(var p=c.prepareStatement("UPDATE shop_orders SET state=?,error_code=?,updated_at=? WHERE order_id=? AND state=?")){
                    p.setString(1,target.name());p.setString(2,reason);p.setLong(3,now);p.setString(4,id);p.setString(5,current.name());
                    if(p.executeUpdate()!=1)throw new SQLException("Shop order resolution lost its compare-and-set race: "+id);
                }
                insertEvent(c,id,actorId,actorName,"ADMIN_RESOLUTION",current,target,reason,now);
                String metadata="order="+id+";outcome="+normalized+";actor_uuid="+(actorId==null?"console":actorId)+";actor_name="+actorName+";evidence="+evidence;
                try(var p=c.prepareStatement("INSERT INTO history(player_uuid,event_type,plan_id,amount,old_expiry,new_expiry,created_at,metadata,subscription_id,group_id,product_id,product_revision,billing_provider) VALUES(?,?,?,0,?,?,?,?,?,?,?,?,?)")){
                    p.setString(1,player);p.setString(2,"SHOP_ADMIN_RESOLUTION");p.setString(3,product);p.setNull(4,java.sql.Types.BIGINT);p.setNull(5,java.sql.Types.BIGINT);p.setLong(6,now);p.setString(7,metadata);p.setNull(8,java.sql.Types.VARCHAR);p.setString(9,"shop");p.setString(10,product);p.setNull(11,java.sql.Types.VARCHAR);p.setString(12,provider);p.executeUpdate();
                }
                c.commit();
            }catch(SQLException|RuntimeException failure){c.rollback();throw failure;}
        }
    }
    private static boolean isResolutionAllowed(ShopOrderState current,ShopOrderState previous,String outcome){
        if(current==ShopOrderState.AMBIGUOUS)return outcome.equals("not-charged")||outcome.equals("charged-undelivered");
        if(previous==ShopOrderState.PREPARED)return outcome.equals("not-charged");
        if(previous==ShopOrderState.DEBITTING||previous==ShopOrderState.AMBIGUOUS)
            return outcome.equals("not-charged")||outcome.equals("charged-undelivered");
        if(previous==ShopOrderState.DELIVERY_PENDING)
            return outcome.equals("charged-undelivered");
        if(previous==ShopOrderState.DELIVERING)
            return outcome.equals("charged-delivered")||outcome.equals("charged-undelivered");
        return false; // Legacy MANUAL_REVIEW rows without transition history require external investigation.
    }
    public static final class ResolutionRejectedException extends SQLException {
        public ResolutionRejectedException(String message){super(message);}
    }
    public List<ShopOrderEvent> eventsFor(String id) throws SQLException {
        try(var c=db.connection();var p=c.prepareStatement("SELECT * FROM shop_order_events WHERE order_id=? ORDER BY event_id")){
            p.setString(1,id);try(var r=p.executeQuery()){List<ShopOrderEvent> events=new ArrayList<>();while(r.next())events.add(new ShopOrderEvent(
                    r.getLong("event_id"),r.getString("order_id"),r.getString("actor_uuid")==null?null:UUID.fromString(r.getString("actor_uuid")),
                    r.getString("actor_name"),r.getString("event_type"),state(r.getString("from_state")),state(r.getString("to_state")),
                    r.getString("reason"),r.getLong("created_at")));return events;}
        }
    }
    private static void insertEvent(java.sql.Connection c,String orderId,UUID actorId,String actorName,String eventType,
                                    ShopOrderState from,ShopOrderState to,String reason,long createdAt)throws SQLException{
        try(var p=c.prepareStatement("INSERT INTO shop_order_events(order_id,actor_uuid,actor_name,event_type,from_state,to_state,reason,created_at) VALUES(?,?,?,?,?,?,?,?)")){
            p.setString(1,orderId);if(actorId==null)p.setNull(2,java.sql.Types.VARCHAR);else p.setString(2,actorId.toString());
            p.setString(3,actorName);p.setString(4,eventType);if(from==null)p.setNull(5,java.sql.Types.VARCHAR);else p.setString(5,from.name());
            p.setString(6,to.name());p.setString(7,reason);p.setLong(8,createdAt);p.executeUpdate();
        }
    }
    private static ShopOrderState state(String raw){return raw==null?null:ShopOrderState.valueOf(raw);}
    public Optional<ShopOrder> find(String id) throws SQLException {
        try(var c=db.connection();var p=c.prepareStatement("SELECT * FROM shop_orders WHERE order_id=?")) {
            p.setString(1,id); try(var r=p.executeQuery()) { return r.next()?Optional.of(read(r)):Optional.empty(); }
        }
    }
    public List<ShopOrder> forPlayer(UUID player) throws SQLException {
        try(var c=db.connection();var p=c.prepareStatement("SELECT * FROM shop_orders WHERE player_uuid=? ORDER BY created_at DESC LIMIT 50")) {
            p.setString(1,player.toString()); try(var r=p.executeQuery()) { List<ShopOrder> out=new ArrayList<>();while(r.next())out.add(read(r));return out; }
        }
    }
    public List<ShopOrder> pendingDeliveries(UUID player) throws SQLException {
        try(var c=db.connection();var p=c.prepareStatement("SELECT * FROM shop_orders WHERE player_uuid=? AND state='DELIVERY_PENDING' ORDER BY created_at,order_id")) {
            p.setString(1,player.toString()); try(var r=p.executeQuery()) { List<ShopOrder> out=new ArrayList<>();while(r.next())out.add(read(r));return out; }
        }
    }
    public List<ShopOrder> pendingRecovery() throws SQLException {
        try(var c=db.connection();var p=c.prepareStatement("SELECT * FROM shop_orders WHERE state IN ('PREPARED','DEBITTING','DELIVERY_PENDING','DELIVERING') ORDER BY created_at");var r=p.executeQuery()) {
            List<ShopOrder> out=new ArrayList<>();while(r.next())out.add(read(r));return out;
        }
    }
    private static ShopOrder read(java.sql.ResultSet r) throws SQLException {
        return new ShopOrder(r.getString("order_id"),UUID.fromString(r.getString("player_uuid")),r.getString("product_id"),
                r.getString("product_revision"),r.getString("billing_provider"),priceAmount(r),
                ShopOrderState.valueOf(r.getString("state")),r.getString("item_snapshot"),r.getLong("created_at"),r.getLong("updated_at"),r.getString("error_code"));
    }
    private static java.math.BigDecimal priceAmount(java.sql.ResultSet r)throws SQLException{
        String amount=r.getString("price_amount");
        return amount==null||amount.equals("0")?java.math.BigDecimal.valueOf(r.getInt("price")):new java.math.BigDecimal(amount);
    }
}

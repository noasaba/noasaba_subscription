package com.noasaba.subscription.integration;

import com.noasaba.subscription.storage.Database;
import com.noasaba.subscription.storage.HomeAccessRepository;
import com.noasaba.subscription.SubscriptionPlugin;
import net.william278.huskhomes.api.HuskHomesAPI;
import net.william278.huskhomes.position.Home;
import net.william278.huskhomes.teleport.Teleport;
import net.william278.huskhomes.user.OnlineUser;
import net.william278.huskhomes.user.User;
import net.william278.huskhomes.event.HomeCreateEvent;
import net.william278.huskhomes.event.HomeDeleteEvent;
import net.william278.huskhomes.event.HomeEditEvent;
import net.william278.huskhomes.event.DeleteAllHomesEvent;
import net.william278.huskhomes.event.TeleportEvent;
import net.william278.huskhomes.event.TeleportWarmupEvent;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;

import java.sql.SQLException;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.stream.Collectors;

/** Enforces subscription home access without changing HuskHomes data. */
public final class HomeAccessController implements Listener {
    private static final String BYPASS = "noasaba.subscription.bypass";
    private final SubscriptionPlugin plugin;
    private final Database database;
    private final HomeAccessRepository selections;
    private final Map<UUID, Snapshot> snapshots = new java.util.concurrent.ConcurrentHashMap<>();

    public HomeAccessController(SubscriptionPlugin plugin, Database database) {
        this.plugin=plugin; this.database=database; this.selections=new HomeAccessRepository(database);
    }

    public void refresh(Player player, boolean notify) {
        Snapshot previous=snapshots.get(player.getUniqueId());
        loadFresh(player,false,false).whenComplete((snapshot,error)->Bukkit.getScheduler().runTask(plugin,()->{
            if(error!=null || !player.isOnline()) { if(error!=null) plugin.getLogger().warning("Could not load Home access metadata for "+player.getUniqueId()+": "+root(error).getMessage()); return; }
            boolean newlyDormant=previous==null || previous.active().size()>snapshot.active().size();
            if(notify && newlyDormant && snapshot.homes().size()>snapshot.active().size()) player.sendMessage("契約終了またはHome上限の変更により"+(snapshot.homes().size()-snapshot.active().size())+"件のHomeが休眠状態です。/homesub homes から利用するHomeを変更できます。Homeデータは残っています。");
        }));
    }

    public CompletableFuture<String> list(Player player) {
        return load(player).thenApply(snapshot->{
            StringBuilder out=new StringBuilder("Home access (ACTIVE/DORMANT): ");
            for(Home home:snapshot.homes()) out.append("\n- ").append(home.getName()).append(snapshot.active().contains(home.getUuid())?" [ACTIVE]":" [DORMANT]");
            out.append("\n選択: /homesub homes <Home名>");
            return out.toString();
        });
    }

    public CompletableFuture<String> select(Player player, String homeName) {
        return load(player).thenCompose(snapshot->{
            Home home=snapshot.homes().stream().filter(h->h.getName().equalsIgnoreCase(homeName)).findFirst().orElse(null);
            if(home==null) return CompletableFuture.completedFuture("そのHomeは見つかりません。");
            return CompletableFuture.runAsync(()->{
                try { selections.select(player.getUniqueId(),home.getUuid(),home.getSafeIdentifier(),System.currentTimeMillis()); }
                catch(SQLException e) { throw new CompletionException(e); }
            },database.executor()).thenCompose(v->loadFresh(player,true,false)).thenApply(updated->"利用Homeの優先選択を保存しました: "+home.getName());
        });
    }

    private CompletableFuture<Snapshot> load(Player player) { return loadFresh(player,false,false); }

    private CompletableFuture<Snapshot> loadFresh(Player player, boolean explicitReselect, boolean fillVacancies) {
        UUID playerId=player.getUniqueId();
        HuskHomesAPI api;
        try { api=HuskHomesAPI.getInstance(); }
        catch (RuntimeException unavailable) { return CompletableFuture.failedFuture(unavailable); }
        OnlineUser onlineUser=api.adaptUser(player);
        CompletableFuture<SelectionData> selectionFuture=CompletableFuture.supplyAsync(()->{
            try { return new SelectionData(selections.selections(playerId),selections.accessState(playerId)); } catch(SQLException e) { throw new CompletionException(e); }
        },database.executor());
        CompletableFuture<java.util.Optional<com.noasaba.subscription.domain.Subscription>> subscriptionFuture=plugin.service().get(playerId);
        return api.getUserHomes(onlineUser).thenCombine(selectionFuture,(homes,selectionData)->new Object[]{homes,selectionData})
                .thenCombine(subscriptionFuture,(data,subscription)->new LoadData(data[0],data[1],subscription)).thenCompose(data->{
            CompletableFuture<Snapshot> result=new CompletableFuture<>();
            Bukkit.getScheduler().runTask(plugin,()->{
                if(!player.isOnline()){result.completeExceptionally(new IllegalStateException("Player is offline"));return;}
                @SuppressWarnings("unchecked") List<Home> homes=(List<Home>)data.homes();
                SelectionData selectionData=(SelectionData)data.selection();
                String subscriptionPlan=data.subscription().map(com.noasaba.subscription.domain.Subscription::planId).orElse(null);
                boolean subscriptionActive=data.subscription().map(s->s.activeAt(System.currentTimeMillis())).orElse(false);
                long subscriptionEnd=data.subscription().map(com.noasaba.subscription.domain.Subscription::periodEnd).orElse(0L);
                long subscriptionUpdatedAt=data.subscription().map(com.noasaba.subscription.domain.Subscription::updatedAt).orElse(0L);
                Map<UUID,String> chosen=selectionData.selected();
                int limit=Math.max(0,api.getMaxHomeSlots(api.adaptUser(player)));
                int publicLimit=Math.max(0,api.getMaxPublicHomeSlots(api.adaptUser(player)));
                List<HomeAccessPolicy.HomeRef> refs=homes.stream().map(home->new HomeAccessPolicy.HomeRef(home.getUuid(),home.getSafeIdentifier(),home.getMeta().getCreationTime())).toList();
                Set<UUID> active=HomeAccessPolicy.transition(refs,chosen,selectionData.state().active(),selectionData.state().effectiveLimit(),limit,explicitReselect,fillVacancies);
                List<HomeAccessRepository.HomeRow> rows=homes.stream().map(home->new HomeAccessRepository.HomeRow(home.getUuid(),home.getSafeIdentifier())).toList();
                CompletableFuture.runAsync(()->{try{selections.saveAccess(playerId,rows,active,limit,System.currentTimeMillis());}catch(SQLException e){throw new CompletionException(e);}},database.executor())
                        .whenComplete((saved,saveError)->Bukkit.getScheduler().runTask(plugin,()->{
                            if(saveError!=null){result.completeExceptionally(saveError);return;}
                            Snapshot snapshot=new Snapshot(homes,chosen,active,limit,publicLimit,System.currentTimeMillis(),subscriptionPlan,subscriptionActive,subscriptionEnd,subscriptionUpdatedAt); snapshots.put(playerId,snapshot); result.complete(snapshot);
                        }));
            });
            return result;
        });
    }

    @EventHandler(priority=EventPriority.MONITOR,ignoreCancelled=true)
    public void onCreate(HomeCreateEvent event) {
        Player owner=Bukkit.getPlayer(event.getOwner().getUuid()); if(owner!=null) Bukkit.getScheduler().runTaskLater(plugin,()->loadFresh(owner,false,true),1L);
    }

    @EventHandler(priority=EventPriority.MONITOR,ignoreCancelled=true)
    public void onEdit(HomeEditEvent event) {
        UUID owner=event.getHome().getOwner().getUuid();
        CompletableFuture.runAsync(()->{try{selections.updateKey(owner,event.getHome().getUuid(),event.getHome().getSafeIdentifier(),System.currentTimeMillis());}catch(SQLException e){throw new CompletionException(e);}},database.executor())
                .thenRun(()->{Player player=Bukkit.getPlayer(owner);if(player!=null)Bukkit.getScheduler().runTask(plugin,()->refresh(player,false));});
    }

    @EventHandler(priority=EventPriority.MONITOR,ignoreCancelled=true)
    public void onDelete(HomeDeleteEvent event) {
        UUID owner=event.getHome().getOwner().getUuid();
        CompletableFuture.runAsync(()->{try{selections.delete(owner,event.getHome().getUuid());}catch(SQLException e){throw new CompletionException(e);}},database.executor())
                .whenComplete((v,e)->{Player player=Bukkit.getPlayer(owner);if(player!=null)Bukkit.getScheduler().runTask(plugin,()->refresh(player,false));});
    }

    @EventHandler(priority=EventPriority.MONITOR,ignoreCancelled=true)
    public void onDeleteAll(DeleteAllHomesEvent event) {
        UUID owner=event.getHomeOwner().getUuid();
        CompletableFuture.runAsync(()->{try{selections.deleteAll(owner);}catch(SQLException e){throw new CompletionException(e);}},database.executor()).thenRun(()->snapshots.remove(owner));
    }

    @EventHandler(priority=EventPriority.HIGHEST,ignoreCancelled=true)
    public void onTeleport(TeleportEvent event) { enforce(event.getTeleport(),event); }

    @EventHandler(priority=EventPriority.HIGHEST,ignoreCancelled=true)
    public void onWarmup(TeleportWarmupEvent event) { enforce(event.getTimedTeleport(),event); }

    private void enforce(Teleport teleport, org.bukkit.event.Cancellable event) {
        if(!(teleport.getTarget() instanceof Home home)) return;
        UUID ownerId=home.getOwner().getUuid();
        Player player=Bukkit.getPlayerExact(teleport.getTeleporter().getName());
        if(player==null || player.hasPermission(BYPASS)) return;
        boolean ownerTeleport=ownerId.equals(player.getUniqueId());
        Snapshot snapshot=snapshots.get(ownerId);
        if(ownerTeleport) {
            if(snapshot==null) {
                event.setCancelled(true);
                player.sendMessage("Home access情報を読み込み中です。数秒後に再試行してください。");
                return;
            }
            snapshot=currentEffectiveSnapshot(player,snapshot);
        } else {
            Player owner=Bukkit.getPlayer(ownerId);
            if(owner!=null && snapshot!=null) snapshot=currentEffectiveSnapshot(owner,snapshot);
            else if(snapshot!=null && !plugin.isHomeAccessSnapshotCurrent(ownerId,snapshot.planId(),snapshot.planActive(),snapshot.updatedAt(),snapshot.periodEnd(),snapshot.subscriptionUpdatedAt())) snapshot=null;
        }
        if(!HomeAccessPolicy.permitsTeleport(home.getUuid(),snapshot==null?null:snapshot.active(),home.isPublic(),snapshot==null?0:snapshot.publicLimit(),false)) {
            event.setCancelled(true);
            if(ownerTeleport) {
                player.sendMessage("このHomeはサブスク契約終了により休眠中です。/homesub homes から利用するHomeを変更できます。再契約すると追加Homeを再び利用できます。");
            } else {
                player.sendMessage("このPublicHomeは所有者の現在のHome access設定では利用できません。");
            }
        }
    }

    public boolean isDormant(Player player, Home home) {
        if(player.hasPermission(BYPASS)) return false;
        Snapshot snapshot=snapshots.get(player.getUniqueId());
        if(snapshot!=null) snapshot=currentEffectiveSnapshot(player,snapshot);
        if(snapshot==null) return true;
        return snapshot!=null && home.getOwner().getUuid().equals(player.getUniqueId()) && !snapshot.active().contains(home.getUuid());
    }

    private Snapshot currentEffectiveSnapshot(Player player, Snapshot snapshot) {
        try {
            HuskHomesAPI api=HuskHomesAPI.getInstance();
            int limit=Math.max(0,api.getMaxHomeSlots(api.adaptUser(player)));
            int publicLimit=Math.max(0,api.getMaxPublicHomeSlots(api.adaptUser(player)));
            if(limit==snapshot.limit() && publicLimit==snapshot.publicLimit()) return snapshot;
            List<HomeAccessPolicy.HomeRef> refs=snapshot.homes().stream().map(home->new HomeAccessPolicy.HomeRef(home.getUuid(),home.getSafeIdentifier(),home.getMeta().getCreationTime())).toList();
            Set<UUID> active=limit==snapshot.limit()?snapshot.active():HomeAccessPolicy.transition(refs,snapshot.choices(),snapshot.active(),snapshot.limit(),limit,false,false);
            Snapshot updated=new Snapshot(snapshot.homes(),snapshot.choices(),active,limit,publicLimit,System.currentTimeMillis(),snapshot.planId(),snapshot.planActive(),snapshot.periodEnd(),snapshot.subscriptionUpdatedAt()); snapshots.put(player.getUniqueId(),updated);
            CompletableFuture.runAsync(()->{try{selections.saveAccess(player.getUniqueId(),updated.homes().stream().map(home->new HomeAccessRepository.HomeRow(home.getUuid(),home.getSafeIdentifier())).toList(),updated.active(),updated.limit(),System.currentTimeMillis());}catch(SQLException e){throw new CompletionException(e);}},database.executor());
            return updated;
        } catch(RuntimeException unavailable) { plugin.getLogger().warning("Could not read effective Home limit for "+player.getUniqueId()+": "+unavailable.getMessage()); return null; }
    }

    @EventHandler(priority=EventPriority.HIGHEST,ignoreCancelled=true)
    public void onDormantEdit(HomeEditEvent event) {
        if(event.getEditor().hasPermission(BYPASS)) return;
        Player owner=Bukkit.getPlayer(event.getHome().getOwner().getUuid());
        if(owner!=null && isDormant(owner,event.getHome())) {
            event.setCancelled(true);
            owner.sendMessage("このHomeは休眠中のため編集できません。削除は可能です。");
        }
    }

    private static Throwable root(Throwable error) { while(error instanceof CompletionException && error.getCause()!=null) error=error.getCause(); return error; }
    private record Snapshot(List<Home> homes, Map<UUID,String> choices, Set<UUID> active, int limit, int publicLimit, long updatedAt,
                            String planId, boolean planActive, long periodEnd, long subscriptionUpdatedAt) { }
    private record SelectionData(Map<UUID,String> selected, HomeAccessRepository.AccessState state) { }
    private record LoadData(Object homes,Object selection,java.util.Optional<com.noasaba.subscription.domain.Subscription> subscription) { }
}

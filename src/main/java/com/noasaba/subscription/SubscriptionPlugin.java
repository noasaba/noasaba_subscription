package com.noasaba.subscription;

import com.noasaba.subscription.api.SubscriptionApi;
import com.noasaba.subscription.api.SubscriptionApiProvider;
import com.noasaba.subscription.command.SubscriptionCommand;
import com.noasaba.subscription.command.SubscriptionGui;
import com.noasaba.subscription.domain.SubscriptionPlan;
import com.noasaba.subscription.integration.LuckPermsEntitlements;
import com.noasaba.subscription.integration.LuckPermsGroupSetup;
import com.noasaba.subscription.integration.HomeAccessController;
import com.noasaba.subscription.integration.VotePointGateway;
import com.noasaba.subscription.integration.VotingPluginVotePointGateway;
import com.noasaba.subscription.service.SubscriptionService;
import com.noasaba.subscription.storage.Database;
import net.luckperms.api.LuckPerms;
import net.luckperms.api.LuckPermsProvider;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.plugin.ServicePriority;
import org.bukkit.plugin.java.JavaPlugin;
import java.sql.SQLException;
import java.util.*;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;

public final class SubscriptionPlugin extends JavaPlugin implements Listener {
    private Database database;
    private LuckPerms luckPerms;
    private SubscriptionService service;
    private SubscriptionGui gui;
    private SubscriptionApi api;
    private com.noasaba.subscription.integration.SubscriptionExpansion expansion;
    private com.noasaba.subscription.integration.SubscriptionPlaceholderAlias placeholderAlias;
    private HomeAccessController homeAccess;
    private final Map<UUID, java.util.Optional<com.noasaba.subscription.domain.Subscription>> viewCache = new ConcurrentHashMap<>();
    private int renewalTask=-1;

    @Override public void onEnable() {
        saveDefaultConfig();
        try { database=new Database(getDataFolder()); }
        catch(SQLException e){ getLogger().severe("Could not open subscription database; disabling: "+e.getMessage()); getServer().getPluginManager().disablePlugin(this); return; }
        try { luckPerms=LuckPermsProvider.get(); }
        catch(IllegalStateException e){ getLogger().severe("LuckPerms API unavailable; status/debug stay available and entitlement changes are disabled."); }

        if(luckPerms!=null) LuckPermsGroupSetup.install(luckPerms).whenComplete((v,error)-> {
            if(error!=null) getLogger().severe("Could not prepare managed LuckPerms groups: "+root(error).getMessage());
            else getLogger().info("Managed subscription groups are ready.");
        });
        if(getServer().getPluginManager().getPlugin("HuskHomes")==null || !getServer().getPluginManager().isPluginEnabled("HuskHomes"))
            getLogger().warning("HuskHomes unavailable; Home limit entitlements may not be enforced until it is enabled.");
        VotingPluginVotePointGateway voteGateway = null;
        org.bukkit.plugin.Plugin votingPlugin = getServer().getPluginManager().getPlugin("VotingPlugin");
        if (votingPlugin instanceof com.bencodez.votingplugin.VotingPluginMain && votingPlugin.isEnabled()) {
            voteGateway = new VotingPluginVotePointGateway(this, votingPlugin);
        } else {
            getLogger().warning("VotingPlugin API unavailable; status/debug remain enabled and purchases fail closed.");
        }
        rebuildService(voteGateway);
        service.recoverOperations().exceptionally(e->{getLogger().severe("Billing operation recovery failed: "+root(e).getMessage());return null;});
        gui=new SubscriptionGui(this);
        if(getServer().getPluginManager().isPluginEnabled("HuskHomes")) {
            homeAccess=new HomeAccessController(this,database);
            getServer().getPluginManager().registerEvents(homeAccess,this);
        }
        getServer().getPluginManager().registerEvents(this,this);
        getServer().getPluginManager().registerEvents(gui,this);
        Objects.requireNonNull(getCommand("homesub")).setExecutor(new SubscriptionCommand(this));
        getServer().getServicesManager().register(SubscriptionApi.class,api,this,ServicePriority.Normal);
        if (getServer().getPluginManager().isPluginEnabled("PlaceholderAPI")) {
            expansion=new com.noasaba.subscription.integration.SubscriptionExpansion(this);
            boolean registered=expansion.register();
            if(registered) getLogger().info("PlaceholderAPI expansion registered: "+expansion.getIdentifier());
            else getLogger().warning("PlaceholderAPI expansion registration failed: "+expansion.getIdentifier());
            placeholderAlias=new com.noasaba.subscription.integration.SubscriptionPlaceholderAlias(this,expansion);
            boolean aliasRegistered=placeholderAlias.register();
            if(aliasRegistered) getLogger().info("PlaceholderAPI compatibility expansion registered: "+placeholderAlias.getIdentifier());
            else getLogger().warning("PlaceholderAPI compatibility expansion registration failed: "+placeholderAlias.getIdentifier());
        }
        renewalTask=getServer().getScheduler().scheduleSyncRepeatingTask(this, this::runReconciliation, 20L*30, 20L*60*10);
        for(Player player:Bukkit.getOnlinePlayers()) reconcile(player.getUniqueId(),true);
        service.getAll().thenAccept(this::cacheViews);
        for(Player player:Bukkit.getOnlinePlayers()) refreshView(player.getUniqueId());
        getLogger().info("noasaba / nanosize Subscription v"+getDescription().getVersion()+" enabled. VotingPlugin available="+(voteGateway!=null));
    }

    private VotePointGateway voteGateway;
    private void rebuildService(VotePointGateway gateway){
        Map<String,SubscriptionPlan> plans=configuredPlans();
        voteGateway=gateway;
        service=new SubscriptionService(database,gateway==null?new com.noasaba.subscription.integration.UnavailableVotePointGateway():gateway,luckPerms==null?new com.noasaba.subscription.integration.UnavailableEntitlementGateway():new LuckPermsEntitlements(luckPerms),plans,getConfig().getInt("terms-version",1));
        api=new SubscriptionApiProvider(service);
    }

    private Map<String,SubscriptionPlan> configuredPlans(){
        Map<String,SubscriptionPlan> plans=new LinkedHashMap<>();
        for(String id:List.of("home_2","home_3","home_plus")){
            String path="plans."+id;
            SubscriptionPlan p=new SubscriptionPlan(id,getConfig().getBoolean(path+".enabled",true),getConfig().getInt(path+".duration-days",30),
                getConfig().getInt(path+".price-points",0),getConfig().getInt(path+".max-homes",1),getConfig().getInt(path+".max-public-homes",0));
            plans.put(id,p);
            if(p.pricePoints()<=0) getLogger().warning("Plan "+id+" is not purchasable: set plans."+id+".price-points to a positive value.");
        }
        return plans;
    }

    public SubscriptionPlan plan(String id){ return servicePlan(id); }
    private SubscriptionPlan servicePlan(String id){
        return new SubscriptionPlan(id,getConfig().getBoolean("plans."+id+".enabled",true),getConfig().getInt("plans."+id+".duration-days",30),getConfig().getInt("plans."+id+".price-points",0),getConfig().getInt("plans."+id+".max-homes",1),getConfig().getInt("plans."+id+".max-public-homes",0));
    }
    public SubscriptionGui gui(){return gui;}
    public SubscriptionService service(){return service;}
    public HomeAccessController homeAccess(){return homeAccess;}
    public java.util.Optional<com.noasaba.subscription.domain.Subscription> cachedView(UUID id){return viewCache.get(id);}
    public boolean isHomeAccessSnapshotCurrent(UUID id,String snapshotPlan,boolean snapshotPlanActive,long snapshotAt,
                                               long snapshotEnd,long snapshotUpdatedAt){
        java.util.Optional<com.noasaba.subscription.domain.Subscription> cached=viewCache.get(id);
        if(cached==null)return false;
        if(cached.isEmpty())return com.noasaba.subscription.integration.HomeAccessPolicy.snapshotCurrent(snapshotPlan,snapshotPlanActive,snapshotAt,
                null,false,snapshotEnd,snapshotUpdatedAt,System.currentTimeMillis());
        var subscription=cached.get();
        return com.noasaba.subscription.integration.HomeAccessPolicy.snapshotCurrent(snapshotPlan,snapshotPlanActive,snapshotAt,
                subscription.planId(),subscription.activeAt(System.currentTimeMillis()),subscription.periodEnd(),subscription.updatedAt(),System.currentTimeMillis());
    }
    private void refreshView(UUID id){ service.get(id).thenAccept(o -> viewCache.put(id,o)).exceptionally(e -> null); }
    public void refreshPlaceholderView(UUID id){refreshView(id);}
    public java.util.concurrent.CompletableFuture<Integer> votePoints(UUID id){return service.voteBalance(id);}
    public void purchase(Player player,String plan){
        player.sendMessage("購入を確認しています...");
        service.purchase(player.getUniqueId(),plan).whenComplete((message,error)-> {refreshView(player.getUniqueId()); if(homeAccess!=null)homeAccess.refresh(player,false); Bukkit.getScheduler().runTask(this,()->player.sendMessage(error==null?message:"購入処理に失敗しました。管理者へoperation IDをお知らせください"));});
    }
    public void setAuto(Player player,boolean enabled){ service.setAutoRenew(player.getUniqueId(),enabled).whenComplete((m,e)->{refreshView(player.getUniqueId());Bukkit.getScheduler().runTask(this,()->player.sendMessage(e==null?m:"自動更新設定を保存できませんでした"));}); }
    public void showStatus(Player player){
        service.get(player.getUniqueId()).whenComplete((o,e)->Bukkit.getScheduler().runTask(this,()->{
            if(e!=null){player.sendMessage("契約DBを読み取れませんでした");return;}
            if(o.isEmpty()){player.sendMessage("契約はありません");return;}
            var s=o.get(); long remaining=Math.max(0,s.periodEnd()-System.currentTimeMillis());
            player.sendMessage("Plan: "+s.planId()+" | "+s.status()+" | 残り "+(remaining/3_600_000)+"時間 | auto renew="+s.autoRenew());
        }));
    }
    public void reconcile(UUID id){reconcile(id,false);}
    private void reconcile(UUID id,boolean notifyHomeChange){service.reconcile(id).whenComplete((v,error)->Bukkit.getScheduler().runTask(this,()->{
        if(error!=null){getLogger().warning("Reconciliation failed for "+id+": "+root(error).getMessage());return;}
        refreshView(id);Player player=Bukkit.getPlayer(id);if(player!=null&&homeAccess!=null)homeAccess.refresh(player,notifyHomeChange);
    }));}
    public void inspect(org.bukkit.command.CommandSender sender,String name){
        UUID id=getServer().getOfflinePlayer(name).getUniqueId();
        service.get(id).whenComplete((o,e)->Bukkit.getScheduler().runTask(this,()->{
            if(e!=null){sender.sendMessage("Subscription database read failed");return;}
            if(o.isEmpty()){sender.sendMessage("No subscription for UUID "+id);return;}
            var s=o.get();sender.sendMessage(id+" plan="+s.planId()+" status="+s.status()+" expiry="+s.periodEnd()+" autoRenew="+s.autoRenew()+" next="+s.nextPlanId());
        }));
    }
    public void adminAction(org.bukkit.command.CommandSender sender,java.util.concurrent.CompletableFuture<String> result){
        result.whenComplete((message,error)->{
            if(error==null)service.getAll().thenAccept(this::cacheViews);
            Bukkit.getScheduler().runTask(this,()->sender.sendMessage(error==null?message:"Admin operation failed: "+root(error).getMessage()));
        });
    }
    public int maxPrepaidDays(){return getConfig().getInt("max-prepaid-days",90);}
    private void runReconciliation(){ service.processExpiries().thenCompose(v->service.getAll()).whenComplete((all,e)->Bukkit.getScheduler().runTask(this,()->{
        if(e!=null)getLogger().severe("Expiry processing failed: "+root(e).getMessage());
        else cacheViews(all);
        for(Player player:Bukkit.getOnlinePlayers()) reconcile(player.getUniqueId(),true);
    })); }
    private void cacheViews(List<com.noasaba.subscription.domain.Subscription> subscriptions){
        for(var subscription:subscriptions)viewCache.put(subscription.playerId(),java.util.Optional.of(subscription));
    }
    @EventHandler public void onJoin(PlayerJoinEvent event){ reconcile(event.getPlayer().getUniqueId(),true); }
    public void reloadPluginConfig(){
        reloadConfig();
        service.updatePlans(configuredPlans());
    }
    private static Throwable root(Throwable t){while(t instanceof CompletionException&&t.getCause()!=null)t=t.getCause();return t;}

    @Override public void onDisable(){
        if(renewalTask!=-1) getServer().getScheduler().cancelTask(renewalTask);
        if(expansion!=null) expansion.unregister();
        if(placeholderAlias!=null) placeholderAlias.unregister();
        if(api!=null)getServer().getServicesManager().unregister(SubscriptionApi.class,api);
        if(database!=null) database.close();
    }
}

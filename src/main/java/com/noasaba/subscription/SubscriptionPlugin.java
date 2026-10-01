package com.noasaba.subscription;

import com.noasaba.subscription.api.SubscriptionApi;
import com.noasaba.subscription.api.SubscriptionApiProvider;
import com.noasaba.subscription.command.SubscriptionCommand;
import com.noasaba.subscription.command.SubscriptionGui;
import com.noasaba.subscription.command.ShopGui;
import com.noasaba.subscription.command.ShopCommand;
import com.noasaba.subscription.catalog.ProductCatalog;
import com.noasaba.subscription.catalog.ProductCatalogLoader;
import com.noasaba.subscription.catalog.ProductCatalogManager;
import com.noasaba.subscription.billing.BillingProvider;
import com.noasaba.subscription.billing.VotingPluginBillingProvider;
import com.noasaba.subscription.billing.VaultSubscriptionBillingProvider;
import com.noasaba.subscription.domain.SubscriptionPlan;
import com.noasaba.subscription.integration.LuckPermsEntitlements;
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
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import java.sql.SQLException;
import java.util.*;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;

public final class SubscriptionPlugin extends JavaPlugin implements Listener {
    private Database database;
    private LuckPerms luckPerms;
    private SubscriptionService service;
    private SubscriptionGui gui;
    private ShopGui shopGui;
    private com.noasaba.subscription.command.ShopAdminGui shopAdminGui;
    private com.noasaba.subscription.command.HomePlanAdminGui homePlanAdminGui;
    private com.noasaba.subscription.service.ShopService shopService;
    private SubscriptionApi api;
    private com.noasaba.subscription.integration.SubscriptionExpansion expansion;
    private com.noasaba.subscription.integration.SubscriptionPlaceholderAlias placeholderAlias;
    private HomeAccessController homeAccess;
    private final Map<UUID, java.util.Optional<com.noasaba.subscription.domain.Subscription>> viewCache = new ConcurrentHashMap<>();
    private int renewalTask=-1;
    private int recoveryRetryTask=-1;
    private ProductCatalogManager catalogManager;
    private ProductCatalogLoader catalogLoader;
    private YamlConfiguration messages=new YamlConfiguration();
    private com.noasaba.subscription.catalog.ShopCatalogManager shopCatalogManager;

    @Override public void onEnable() {
        saveDefaultConfig();
        try { database=new Database(getDataFolder()); }
        catch(SQLException e){ getLogger().severe("Could not open subscription database; disabling: "+e.getMessage()); getServer().getPluginManager().disablePlugin(this); return; }
        try { luckPerms=LuckPermsProvider.get(); }
        catch(IllegalStateException e){ getLogger().severe("LuckPerms API unavailable; status/debug stay available and entitlement changes are disabled."); }

        if(getServer().getPluginManager().getPlugin("HuskHomes")==null || !getServer().getPluginManager().isPluginEnabled("HuskHomes"))
            getLogger().warning("HuskHomes unavailable; Home limit entitlements may not be enforced until it is enabled.");
        VotingPluginVotePointGateway voteGateway = null;
        org.bukkit.plugin.Plugin votingPlugin = getServer().getPluginManager().getPlugin("VotingPlugin");
        if (votingPlugin instanceof com.bencodez.votingplugin.VotingPluginMain && votingPlugin.isEnabled()) {
            voteGateway = new VotingPluginVotePointGateway(this, votingPlugin);
        } else {
            getLogger().warning("VotingPlugin API unavailable; status/debug remain enabled and purchases fail closed.");
        }
        saveResourceIfMissing("products.yml"); saveResourceIfMissing("messages.yml");
        try{messages.load(new java.io.File(getDataFolder(),"messages.yml"));}catch(Exception invalid){getLogger().warning("Could not parse messages.yml; using built-in messages: "+invalid.getMessage());messages=new YamlConfiguration();}
        var registry=com.noasaba.subscription.entitlement.EntitlementRegistry.builtIns();
        catalogLoader=new ProductCatalogLoader(Set.of("votingplugin","vault"),registry.types());catalogManager=new ProductCatalogManager(catalogLoader);
        try{ProductCatalog loaded=catalogManager.reload(new java.io.File(getDataFolder(),"products.yml"));loaded.warnings().forEach(getLogger()::warning);getLogger().info("Loaded "+loaded.products().size()+" products");}
        catch(Exception invalid){getLogger().severe("Could not load products.yml; no purchases available: "+invalid.getMessage());catalogManager.install(ProductCatalog.empty());}
        rebuildService(voteGateway);
        saveResourceIfMissing("shop.yml");saveResourceIfMissing("shop-items.yml");
        shopCatalogManager=new com.noasaba.subscription.catalog.ShopCatalogManager(new com.noasaba.subscription.catalog.ShopCatalogLoader(Set.of("votingplugin","vault")));
        try{var shop=shopCatalogManager.reload(new java.io.File(getDataFolder(),"shop.yml"),new java.io.File(getDataFolder(),"shop-items.yml"));shop.warnings().forEach(getLogger()::warning);getLogger().info("Loaded "+shop.products().size()+" one-time shop products");}
        catch(Exception invalid){getLogger().severe("Could not load shop.yml; item purchases are disabled: "+invalid.getMessage());shopCatalogManager.install(com.noasaba.subscription.catalog.ShopCatalog.empty());}
        Map<String,com.noasaba.subscription.billing.ShopBillingProvider> shopBilling=new LinkedHashMap<>();
        shopBilling.put("votingplugin",new com.noasaba.subscription.billing.VotingPluginShopBillingProvider(
                new VotingPluginBillingProvider(voteGateway==null?new com.noasaba.subscription.integration.UnavailableVotePointGateway():voteGateway)));
        shopBilling.put("vault",new com.noasaba.subscription.billing.VaultShopBillingProvider(this));
        shopService=new com.noasaba.subscription.service.ShopService(database,service,shopBilling);
        shopService.updateCatalog(shopCatalogManager.current());
        service.beginBillingRecovery();
        startBillingRecoveryAttempt();
        gui=new SubscriptionGui(this);
        shopGui=new ShopGui(this);
        shopAdminGui=new com.noasaba.subscription.command.ShopAdminGui(this);
        homePlanAdminGui=new com.noasaba.subscription.command.HomePlanAdminGui(this);
        if(getServer().getPluginManager().isPluginEnabled("HuskHomes")) {
            homeAccess=new HomeAccessController(this,database);
            getServer().getPluginManager().registerEvents(homeAccess,this);
        }
        getServer().getPluginManager().registerEvents(this,this);
        getServer().getPluginManager().registerEvents(gui,this);
        getServer().getPluginManager().registerEvents(shopGui,this);
        getServer().getPluginManager().registerEvents(shopAdminGui,this);
        getServer().getPluginManager().registerEvents(homePlanAdminGui,this);
        Objects.requireNonNull(getCommand("sub")).setExecutor(new SubscriptionCommand(this));
        Objects.requireNonNull(getCommand("homesub")).setExecutor(new SubscriptionCommand(this));
        Objects.requireNonNull(getCommand("shop")).setExecutor(new ShopCommand(this));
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
        service.billingRecoveryReady().thenCompose(ignored->service.getAll()).thenAccept(this::cacheViews)
                .exceptionally(error->{getLogger().warning("Subscription cache refresh skipped until recovery succeeds: "+root(error).getMessage());return null;});
        for(Player player:Bukkit.getOnlinePlayers()) refreshView(player.getUniqueId());
        var vaultProvider=shopService.billingProvider("vault");
        getLogger().info("noasaba / nanosize Subscription v"+getDescription().getVersion()+" enabled. VotingPlugin available="+(voteGateway!=null)+", Vault Economy available="+(vaultProvider!=null&&vaultProvider.isAvailable()));
    }

    private VotePointGateway voteGateway;
    private void rebuildService(VotePointGateway gateway){
        voteGateway=gateway;
        Map<String,BillingProvider> providers=new LinkedHashMap<>();
        providers.put("votingplugin",new VotingPluginBillingProvider(gateway==null?new com.noasaba.subscription.integration.UnavailableVotePointGateway():gateway));
        providers.put("vault",new VaultSubscriptionBillingProvider(this));
        service=new SubscriptionService(database,providers,luckPerms==null?new com.noasaba.subscription.integration.UnavailableEntitlementGateway():new LuckPermsEntitlements(luckPerms),catalogManager.current(),getConfig().getInt("terms-version",1));
        api=new SubscriptionApiProvider(service);
    }
    private void saveResourceIfMissing(String name){java.io.File file=new java.io.File(getDataFolder(),name);if(!file.exists())saveResource(name,false);}
    public SubscriptionPlan plan(String id){var p=service.catalog().products().get(id);return p==null?new SubscriptionPlan(id,false,30,0,0,0):new SubscriptionPlan(id,p.enabled(),(int)Math.max(1,p.periodMillis()/86_400_000L),p.price(),0,0);}
    public SubscriptionGui gui(){return gui;}
    public ShopGui shopGui(){return shopGui;}
    public com.noasaba.subscription.command.ShopAdminGui shopAdminGui(){return shopAdminGui;}
    public com.noasaba.subscription.command.HomePlanAdminGui homePlanAdminGui(){return homePlanAdminGui;}
    public com.noasaba.subscription.service.ShopService shopService(){return shopService;}
    public String message(String key,String fallback){return messages.getString("messages."+key,fallback);}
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
    public java.util.concurrent.CompletableFuture<Integer> billingBalance(UUID id,String provider){return service.getBalance(id,provider);}
    public String billingAmount(String provider,int amount){return service.formatAmount(provider,amount);}
    public String billingCurrencyName(String provider){return switch(provider){case "vault"->"Jecon残高";case "votingplugin"->"Vote Point";default->provider;};}
    public void deliverShopOrder(Player player,String orderId){
        shopService.get(orderId).whenComplete((order,error)->Bukkit.getScheduler().runTask(this,()->{
            if(error!=null||!player.isOnline()||!player.getUniqueId().equals(order.playerId()))return;
            if(order.state()!=com.noasaba.subscription.domain.ShopOrderState.DELIVERY_PENDING){player.sendMessage(org.bukkit.ChatColor.YELLOW+"注文は配送待ち状態ではありません。注文ID: "+orderId);return;}
            final org.bukkit.inventory.ItemStack item;
            try{item=shopService.item(order);}catch(Exception invalid){shopService.manualReview(orderId,"ITEM_SNAPSHOT_INVALID");player.sendMessage(org.bukkit.ChatColor.RED+"商品データを復元できません。管理者へ注文ID "+orderId+" をお知らせください。");return;}
            if(!canFit(player.getInventory(),item)){
                player.sendMessage(org.bukkit.ChatColor.YELLOW+"インベントリに空きがありません。空きを作ってから /shop claim を実行してください。");return;
            }
            if(!shopService.beginDelivery(order))return;
            shopService.markDelivering(orderId).whenComplete((v,markError)->Bukkit.getScheduler().runTask(this,()->{
                if(markError!=null){shopService.cancelDeliveryAttempt(orderId);player.sendMessage(org.bukkit.ChatColor.RED+"配送状態を保存できません。注文ID: "+orderId);return;}
                if(!player.isOnline()){shopService.deferDelivery(orderId);shopService.cancelDeliveryAttempt(orderId);return;}
                if(!canFit(player.getInventory(),item)){
                    shopService.deferDelivery(orderId);shopService.cancelDeliveryAttempt(orderId);
                    player.sendMessage(org.bukkit.ChatColor.YELLOW+"インベントリがいっぱいです。空きを作ると配送を再試行します。");return;
                }
                Map<Integer,org.bukkit.inventory.ItemStack> leftovers=player.getInventory().addItem(item);
                if(!leftovers.isEmpty()){
                    // Preserve any partial insertion for staff review. Never replay this order automatically.
                    try{player.saveData();}catch(RuntimeException ignored){/* DELIVERING recovery will require staff review. */}
                    shopService.manualReview(orderId,"INVENTORY_INSERT_PARTIAL");
                    player.sendMessage(org.bukkit.ChatColor.RED+"配送結果を確認できません。再請求・再配送はせず、注文ID "+orderId+" を管理者へお知らせください。");return;
                }
                try{
                    // The order database and player data cannot share one transaction. Persist the inventory
                    // before marking the receipt complete so COMPLETED always follows a successful saveData().
                    player.saveData();
                }catch(RuntimeException persistenceError){
                    shopService.manualReview(orderId,"PLAYER_DATA_SAVE_FAILED");
                    player.sendMessage(org.bukkit.ChatColor.YELLOW+"商品をインベントリへ追加しましたが保存確認に失敗しました。再請求・再配送せず、注文ID "+orderId+" を管理者へお知らせください。");return;
                }
                shopService.completeDelivery(orderId).whenComplete((saved,saveError)->Bukkit.getScheduler().runTask(this,()->{
                    if(saveError!=null){shopService.manualReview(orderId,"DELIVERED_STATE_SAVE_FAILED");player.sendMessage(org.bukkit.ChatColor.YELLOW+"商品は付与されました。受領後に注文IDを保存してください: "+orderId);}
                    else player.sendMessage(org.bukkit.ChatColor.GREEN+"商品を受け取りました。注文ID: "+orderId);
                }));
            }));
        }));
    }
    static boolean canFit(org.bukkit.inventory.Inventory inventory,org.bukkit.inventory.ItemStack incoming){
        org.bukkit.inventory.ItemStack[] contents=inventory.getStorageContents();
        int remaining=incoming.getAmount();
        // Inventory.addItem is limited by the smaller of the item and inventory stack limits.
        // Use the same capacity when preflighting so a lowered inventory limit cannot cause a
        // partial insertion after a paid order has entered DELIVERING.
        int max=Math.min(incoming.getMaxStackSize(),inventory.getMaxStackSize());
        if(max<1)return false;
        for(org.bukkit.inventory.ItemStack stack:contents)if(stack!=null&&stack.isSimilar(incoming))remaining-=Math.max(0,max-stack.getAmount());
        for(org.bukkit.inventory.ItemStack stack:contents)if(stack==null||stack.getType().isAir())remaining-=max;
        return remaining<=0;
    }
    public void captureShopItem(Player player,String id,boolean replace){
        if(!id.matches("[a-z0-9_-]{1,64}")){player.sendMessage(org.bukkit.ChatColor.RED+"item-idは小文字英数字、_、- の64文字以内で指定してください");return;}
        org.bukkit.inventory.ItemStack held=player.getInventory().getItemInMainHand();
        if(held.getType().isAir()){player.sendMessage(org.bukkit.ChatColor.RED+"販売するアイテムをメインハンドに持ってください");return;}
        org.bukkit.configuration.file.YamlConfiguration yaml=new org.bukkit.configuration.file.YamlConfiguration();java.io.File file=new java.io.File(getDataFolder(),"shop-items.yml");
        try{
            yaml.load(file);
            if(yaml.contains("items."+id)&&!replace){player.sendMessage(org.bukkit.ChatColor.YELLOW+"item-idは既に存在します。置き換える場合は /shop admin capture "+id+" --replace を実行してください。");return;}
            org.bukkit.inventory.ItemStack snapshot=held.clone();
            String itemSnapshot=com.noasaba.subscription.catalog.ItemStackCodec.encode(snapshot);
            org.bukkit.inventory.ItemStack roundTrip=com.noasaba.subscription.catalog.ItemStackCodec.decode(itemSnapshot);
            if(!snapshot.equals(roundTrip))throw new IllegalArgumentException("ItemStack round-trip changed item metadata or amount");
            yaml.set("items."+id,itemSnapshot);String serialized=yaml.saveToString();
            if(serialized.length()>1_048_576){player.sendMessage(org.bukkit.ChatColor.RED+"shop-items.ymlが大きすぎます");return;}
            java.nio.file.Path target=file.toPath();java.nio.file.Path temp=java.nio.file.Files.createTempFile(target.getParent(),"shop-items-",".yml.tmp");
            try{
                java.nio.file.Files.writeString(temp,serialized,java.nio.charset.StandardCharsets.UTF_8);
                try{java.nio.file.Files.move(temp,target,java.nio.file.StandardCopyOption.ATOMIC_MOVE,java.nio.file.StandardCopyOption.REPLACE_EXISTING);}
                catch(java.nio.file.AtomicMoveNotSupportedException unsupported){java.nio.file.Files.move(temp,target,java.nio.file.StandardCopyOption.REPLACE_EXISTING);}
            }finally{java.nio.file.Files.deleteIfExists(temp);}
            player.sendMessage(org.bukkit.ChatColor.GREEN+"アイテムを採取しました: "+id+"。shop.ymlに商品定義を追加して /shop admin reload を実行してください。");
        }catch(Exception e){player.sendMessage(org.bukkit.ChatColor.RED+"アイテム採取に失敗しました: "+e.getMessage());}
    }
    public boolean reloadShopCatalog(){
        try{var loaded=shopCatalogManager.reload(new java.io.File(getDataFolder(),"shop.yml"),new java.io.File(getDataFolder(),"shop-items.yml"));shopService.updateCatalog(loaded);loaded.warnings().forEach(getLogger()::warning);return true;}
        catch(Exception invalid){getLogger().warning("shop.yml reload rejected; previous catalog retained: "+invalid.getMessage());return false;}
    }
    public java.util.concurrent.CompletableFuture<String> purchase(Player player,String plan){return purchase(player,plan,null);}
    public java.util.concurrent.CompletableFuture<String> purchase(Player player,String plan,String revision){
        player.sendMessage(message("purchase-processing","購入を確認しています..."));
        java.util.concurrent.CompletableFuture<String> result=service.purchase(player.getUniqueId(),plan,revision);
        result.whenComplete((message,error)-> {refreshView(player.getUniqueId()); if(homeAccess!=null)homeAccess.refresh(player,false); Bukkit.getScheduler().runTask(this,()->{if(player.isOnline())player.sendMessage(error==null?message:"購入処理に失敗しました。管理者へoperation IDをお知らせください");});});
        return result;
    }
    public void setAuto(Player player,boolean enabled){ service.setAutoRenew(player.getUniqueId(),enabled).whenComplete((m,e)->{refreshView(player.getUniqueId());Bukkit.getScheduler().runTask(this,()->player.sendMessage(e==null?m:"自動更新設定を保存できませんでした"));}); }
    public void showStatus(Player player){
        service.getSubscriptions(player.getUniqueId()).whenComplete((rows,e)->Bukkit.getScheduler().runTask(this,()->{
            if(e!=null){player.sendMessage("契約DBを読み取れませんでした");return;}
            if(rows.isEmpty()){player.sendMessage("契約はありません");return;}
            for(var s:rows){long remaining=Math.max(0,s.periodEnd()-System.currentTimeMillis());
                var product=service.catalog().products().get(s.productId());String productName=product==null?"販売終了した商品":product.displayName();
                String state=s.activeAt(System.currentTimeMillis())?"有効":"期限切れ";
                player.sendMessage("§6"+productName+" §7("+s.groupId()+") §f"+state+" | 残り "+(remaining/86_400_000)+"日 "+((remaining%86_400_000)/3_600_000)+"時間 | 自動更新="+(s.autoRenew()?"ON":"OFF"));}
        }));
    }
    public void reconcile(UUID id){reconcile(id,false);}
    private void reconcile(UUID id,boolean notifyHomeChange){service.billingRecoveryReady().thenCompose(ignored->service.recoverPendingAndReconcile(id)).whenComplete((v,error)->Bukkit.getScheduler().runTask(this,()->{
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
    public void adminStatus(org.bukkit.command.CommandSender sender){
        service.getAll().whenComplete((rows,error)->Bukkit.getScheduler().runTask(this,()->{
            if(error!=null){sender.sendMessage("Subscription status unavailable: "+root(error).getMessage());return;}
            long active=rows.stream().filter(s->s.activeAt(System.currentTimeMillis())).count();
            sender.sendMessage("noasaba_subscription "+getDescription().getVersion()+" · schema "+Database.SCHEMA_VERSION+" · subscription products "+service.catalog().products().size()+" · shop products "+shopService.catalog().products().size()+" · contracts "+rows.size()+" active "+active);
        }));
    }
    public void doctor(org.bukkit.command.CommandSender sender){
        sender.sendMessage("Doctor: database "+(database==null?"DOWN":"READY")+", catalog "+service.catalog().products().size()+" products, billing "+(service.providerAvailable()?"READY":"UNAVAILABLE"));
        for(String name:List.of("LuckPerms","HuskHomes","VotingPlugin")){var dependency=getServer().getPluginManager().getPlugin(name);sender.sendMessage(name+": "+(dependency!=null&&dependency.isEnabled()?"enabled v"+dependency.getDescription().getVersion():"unavailable"));}
        var vaultPlugin=getServer().getPluginManager().getPlugin("Vault");var vaultProvider=shopService.billingProvider("vault");
        sender.sendMessage("Vault: "+(vaultPlugin!=null&&vaultPlugin.isEnabled()?"enabled v"+vaultPlugin.getDescription().getVersion():"optional / unavailable")+" · Economy service "+(vaultProvider!=null&&vaultProvider.isAvailable()?"READY":"unavailable"));
        sender.sendMessage("PlaceholderAPI: "+(getServer().getPluginManager().isPluginEnabled("PlaceholderAPI")?"enabled":"optional / unavailable"));
        service.getAll().whenComplete((rows,error)->Bukkit.getScheduler().runTask(this,()->sender.sendMessage("Database: "+(error==null?"READY · "+rows.size()+" subscriptions":"ERROR: "+root(error).getMessage()))));
    }
    public void adminAction(org.bukkit.command.CommandSender sender,java.util.concurrent.CompletableFuture<String> result){
        result.whenComplete((message,error)->{
            if(error==null)service.getAll().thenAccept(this::cacheViews);
            Bukkit.getScheduler().runTask(this,()->sender.sendMessage(error==null?message:"Admin operation failed: "+root(error).getMessage()));
        });
    }
    public int maxPrepaidDays(){return getConfig().getInt("max-prepaid-days",90);}
    private void runReconciliation(){ service.billingRecoveryReady().thenCompose(ignored->service.processExpiries()).thenCompose(v->service.recoverPendingOperations()).thenCompose(v->service.getAll()).whenComplete((all,e)->Bukkit.getScheduler().runTask(this,()->{
        if(e!=null)getLogger().severe("Expiry processing failed: "+root(e).getMessage());
        else cacheViews(all);
        for(Player player:Bukkit.getOnlinePlayers()) reconcile(player.getUniqueId(),true);
    })); }
    private void cacheViews(List<com.noasaba.subscription.domain.Subscription> subscriptions){
        viewCache.clear();
        for(var subscription:subscriptions)if(subscription.groupId().equals("homes"))viewCache.put(subscription.playerId(),java.util.Optional.of(subscription));
    }
    @EventHandler public void onJoin(PlayerJoinEvent event){
        Player player=event.getPlayer();
        service.billingRecoveryReady().whenComplete((ignored,recoveryError)->Bukkit.getScheduler().runTask(this,()->{
            if(!player.isOnline())return;
            if(recoveryError!=null){player.sendMessage("§c決済復旧に失敗したため、ショップと契約の処理を停止しています。管理者へ連絡してください。");return;}
            reconcile(player.getUniqueId(),true);
            shopService.pendingDeliveries(player.getUniqueId()).whenComplete((orders,error)->{
                if(error!=null||orders.isEmpty())return;
                Bukkit.getScheduler().runTask(this,()->{
                    if(!player.isOnline())return;
                    deliverShopOrder(player,orders.getFirst().orderId());
                    if(orders.size()>1)player.sendMessage("§e他にも配送待ちの注文があります。今回の受取状態を確認してから、必要なら /shop claim を実行してください。");
                });
            });
        }));
    }
    public boolean reloadPluginConfig(){
        try{
            reloadConfig();YamlConfiguration newMessages=new YamlConfiguration();newMessages.load(new java.io.File(getDataFolder(),"messages.yml"));
            ProductCatalog loaded=catalogLoader.load(new java.io.File(getDataFolder(),"products.yml"));catalogManager.install(loaded);service.updateCatalog(loaded);messages=newMessages;
            loaded.warnings().forEach(getLogger()::warning);getLogger().info("Loaded "+loaded.products().size()+" products");return true;
        }
        catch(Exception invalid){getLogger().warning("products.yml reload rejected; previous catalog retained: "+invalid.getMessage());return false;}
    }
    private static Throwable root(Throwable t){while(t instanceof CompletionException&&t.getCause()!=null)t=t.getCause();return t;}

    private void startBillingRecoveryAttempt(){
        java.util.concurrent.CompletableFuture.allOf(shopService.recover(),service.recoverOperations()).whenComplete((ignored,error)->
                Bukkit.getScheduler().runTask(this,()->{
                    if(!isEnabled())return;
                    if(error!=null){
                        Throwable cause=root(error);service.failBillingRecovery(cause);
                        getLogger().severe("Billing recovery failed; paid actions remain disabled and recovery will retry: "+cause.getMessage());
                        if(recoveryRetryTask==-1)recoveryRetryTask=getServer().getScheduler().scheduleSyncDelayedTask(this,()->{
                            recoveryRetryTask=-1;
                            startBillingRecoveryAttempt();
                        },20L*60);
                    }else{
                        service.completeBillingRecovery();
                        getLogger().info("Shop and subscription billing recovery completed; paid actions enabled");
                    }
                }));
    }

    @Override public void onDisable(){
        if(renewalTask!=-1) getServer().getScheduler().cancelTask(renewalTask);
        if(recoveryRetryTask!=-1)getServer().getScheduler().cancelTask(recoveryRetryTask);
        if(shopService!=null)shopService.close();
        if(expansion!=null) expansion.unregister();
        if(placeholderAlias!=null) placeholderAlias.unregister();
        if(api!=null)getServer().getServicesManager().unregister(SubscriptionApi.class,api);
        if(database!=null) database.close();
    }
}

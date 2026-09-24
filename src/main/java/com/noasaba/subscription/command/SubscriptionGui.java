package com.noasaba.subscription.command;

import com.noasaba.subscription.SubscriptionPlugin;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import java.util.List;

public final class SubscriptionGui implements Listener {
    private final SubscriptionPlugin plugin;
    public SubscriptionGui(SubscriptionPlugin plugin) { this.plugin=plugin; }
    public void open(Player player) {
        Inventory inv=Bukkit.createInventory(null,27,"Home Subscription");
        put(inv,10,Material.OAK_DOOR,"HOME_2","2 homes · 30 days · "+priceText("home_2"));
        put(inv,13,Material.CHEST,"HOME_3","3 homes · 30 days · "+priceText("home_3"));
        put(inv,16,Material.ENDER_CHEST,"HOME_PLUS","3 homes + 1 public · "+priceText("home_plus"));
        put(inv,4,Material.PLAYER_HEAD,"YOUR SUBSCRIPTION","契約情報を読み込み中");
        put(inv,22,Material.PAPER,"STATUS","View status and settings"); player.openInventory(inv);
        plugin.service().get(player.getUniqueId()).thenAccept(subscription->Bukkit.getScheduler().runTask(plugin,()->{
            if(!player.isOnline()||!player.getOpenInventory().getTitle().equals("Home Subscription"))return;
            String line=subscription.map(s->s.planId()+" · "+s.status()+" · expiry "+s.periodEnd()+" · remaining "+Math.max(0,(s.periodEnd()-System.currentTimeMillis())/86_400_000L)+"日 · auto "+s.autoRenew()+" · next "+s.nextPlanId()).orElse("契約なし");
            put(player.getOpenInventory().getTopInventory(),4,Material.PLAYER_HEAD,"YOUR SUBSCRIPTION",line);
            plugin.service().canPurchase(player.getUniqueId(),"home_2")
                    .thenCombine(plugin.service().canPurchase(player.getUniqueId(),"home_3"),(a,b)->new boolean[]{a,b})
                    .thenCombine(plugin.service().canPurchase(player.getUniqueId(),"home_plus"),(ab,c)->new boolean[]{ab[0],ab[1],c})
                    .thenAccept(available->Bukkit.getScheduler().runTask(plugin,()->{
                        if(!player.isOnline()||!player.getOpenInventory().getTitle().equals("Home Subscription"))return;
                        String[] ids={"home_2","home_3","home_plus"}; int[] slots={10,13,16};
                        Material[] materials={Material.OAK_DOOR,Material.CHEST,Material.ENDER_CHEST};String[] labels={"HOME_2","HOME_3","HOME_PLUS"};
                        for(int i=0;i<ids.length;i++){String reason=price(ids[i])<=0?"価格未設定":!plugin.service().providerAvailable()?"provider unavailable":available[i]?"購入確認へ進む":"同等以上の契約が有効";put(player.getOpenInventory().getTopInventory(),slots[i],materials[i],labels[i],priceText(ids[i])+" · "+reason);}
                    }));
        }));
        plugin.votePoints(player.getUniqueId()).whenComplete((balance,error)->Bukkit.getScheduler().runTask(plugin,()->{
            if(!player.isOnline()||!player.getOpenInventory().getTitle().equals("Home Subscription"))return;
            put(player.getOpenInventory().getTopInventory(),2,Material.SUNFLOWER,"VOTE POINT",error==null?"現在: "+balance:"provider unavailable");
        }));
    }
    private int price(String id) { return plugin.plan(id).pricePoints(); }
    private String priceText(String id) { return price(id)<=0?"価格未設定":""+price(id)+" Vote Point"; }
    private void put(Inventory inv,int slot,Material material,String name,String lore) {
        ItemStack item=new ItemStack(material); ItemMeta meta=item.getItemMeta(); meta.setDisplayName(name); meta.setLore(List.of(lore,"Click to review purchase")); item.setItemMeta(meta); inv.setItem(slot,item);
    }
    @EventHandler public void click(InventoryClickEvent event) {
        if (!event.getView().getTitle().equals("Home Subscription")) return;
        event.setCancelled(true); if (!(event.getWhoClicked() instanceof Player player)) return;
        ItemStack item=event.getCurrentItem(); if(item==null||!item.hasItemMeta()) return;
        String name=item.getItemMeta().getDisplayName().toLowerCase(java.util.Locale.ROOT);
        if(name.equals("status")) { player.closeInventory(); plugin.showStatus(player); return; }
        if(!List.of("home_2","home_3","home_plus").contains(name)) return;
        if(plugin.plan(name).pricePoints()<=0){player.sendMessage("価格未設定のプランは購入できません");return;}
        plugin.service().canPurchase(player.getUniqueId(),name).thenAccept(available->Bukkit.getScheduler().runTask(plugin,()->{
            if(!player.isOnline())return;
            if(!available){player.sendMessage("同等以上の契約が有効か、決済providerを利用できません");return;}
            player.closeInventory(); openConfirm(player,name);
        }));
    }
    private void openConfirm(Player player,String plan) {
        Inventory inv=Bukkit.createInventory(null,9,"Confirm: "+plan);
        put(inv,3,Material.LIME_CONCRETE,"BUY","購入状態を確認しています"); put(inv,5,Material.RED_CONCRETE,"BACK","プラン一覧へ戻る"); player.openInventory(inv);
        plugin.service().purchaseStatus(player.getUniqueId(),plan).thenAccept(reason->Bukkit.getScheduler().runTask(plugin,()->{
            if(!player.isOnline()||!player.getOpenInventory().getTitle().equals("Confirm: "+plan))return;
            put(player.getOpenInventory().getTopInventory(),3,Material.LIME_CONCRETE,"BUY",reason.equals("購入できます")?"価格 "+price(plan)+" Vote Point · 30日 · 自動更新 OFF · 確認後に請求":reason+" · 購入不可");
        }));
    }
    @EventHandler public void confirm(InventoryClickEvent event) {
        String title=event.getView().getTitle(); if(!title.startsWith("Confirm: ")) return;
        event.setCancelled(true); if(!(event.getWhoClicked() instanceof Player player))return;
        ItemStack item=event.getCurrentItem(); if(item==null||!item.hasItemMeta())return;
        if(item.getItemMeta().getDisplayName().equals("BACK")){open(player);return;}
        if(!item.getItemMeta().getDisplayName().equals("BUY"))return;
        if(plugin.plan(title.substring("Confirm: ".length())).pricePoints()<=0){player.sendMessage("価格未設定のプランは購入できません");return;}
        String plan=title.substring("Confirm: ".length());
        plugin.service().purchaseStatus(player.getUniqueId(),plan).thenAccept(reason->Bukkit.getScheduler().runTask(plugin,()->{
            if(!player.isOnline())return;
            if(!reason.equals("購入できます")){player.sendMessage(reason);return;}
            player.closeInventory(); plugin.purchase(player,plan);
        }));
    }
}

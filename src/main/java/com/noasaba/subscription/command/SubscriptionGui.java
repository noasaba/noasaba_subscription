package com.noasaba.subscription.command;

import com.noasaba.subscription.SubscriptionPlugin;
import com.noasaba.subscription.catalog.ProductDefinition;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import java.util.*;

/** Catalog-rendered shop with immutable revision captured in each confirmation screen. */
public final class SubscriptionGui implements Listener {
    private static final String TITLE="Subscriptions";
    private static final int PAGE_SIZE=28;
    private final SubscriptionPlugin plugin;
    public SubscriptionGui(SubscriptionPlugin plugin){this.plugin=plugin;}

    public void open(Player player){open(player,0);}
    private void open(Player player,int page){
        List<ProductDefinition> products=plugin.service().catalog().orderedEnabled();
        int pages=Math.max(1,(products.size()+PAGE_SIZE-1)/PAGE_SIZE);page=Math.max(0,Math.min(page,pages-1));
        Inventory inv=Bukkit.createInventory(null,54,TITLE+" "+(page+1)+"/"+pages);
        for(int i=0;i<PAGE_SIZE&&page*PAGE_SIZE+i<products.size();i++){
            ProductDefinition product=products.get(page*PAGE_SIZE+i);int slot=productSlot(i);
            List<String> lore=new ArrayList<>(product.description());
            lore.add("Group: "+product.groupId());lore.add("期間: "+formatPeriod(product.periodMillis()));
            lore.add("価格: "+(product.price()>0?product.price()+" Vote Point":"未設定"));
            lore.add("自動更新: "+(product.autoRenewAllowed()?"可":"不可"));
            lore.add("revision:"+product.revision());lore.add("product:"+product.id());
            put(inv,slot,material(product.material()),product.displayName(),lore);
        }
        if(page>0)put(inv,45,Material.ARROW,"Previous",List.of("page:"+(page-1)));
        if(page+1<pages)put(inv,53,Material.ARROW,"Next",List.of("page:"+(page+1)));
        put(inv,49,Material.PLAYER_HEAD,"Your subscriptions",List.of("契約状態をチャットへ表示"));
        player.openInventory(inv);
        plugin.votePoints(player.getUniqueId()).whenComplete((balance,error)->Bukkit.getScheduler().runTask(plugin,()->{
            if(!player.isOnline()||!player.getOpenInventory().getTitle().startsWith(TITLE+" "))return;
            put(player.getOpenInventory().getTopInventory(),4,Material.SUNFLOWER,"Vote Point",List.of(error==null?"現在: "+balance:"provider unavailable"));
        }));
    }

    private static int productSlot(int index){int row=index/7,col=index%7;return (row+1)*9+col+1;}
    private static Material material(String name){Material m=Material.matchMaterial(name);return m==null?Material.PAPER:m;}
    private static String formatPeriod(long millis){long days=millis/86_400_000L;return days>0?days+"日":(millis/3_600_000L)+"時間";}
    private static void put(Inventory inventory,int slot,Material material,String name,List<String> lore){
        ItemStack item=new ItemStack(material);ItemMeta meta=item.getItemMeta();meta.setDisplayName(name);meta.setLore(lore);item.setItemMeta(meta);inventory.setItem(slot,item);
    }
    @EventHandler public void click(InventoryClickEvent event){
        String title=event.getView().getTitle();if(!title.startsWith(TITLE+" ")&&!title.startsWith("Confirm: "))return;
        event.setCancelled(true);if(!(event.getWhoClicked() instanceof Player player))return;
        ItemStack item=event.getCurrentItem();if(item==null||!item.hasItemMeta())return;
        List<String> lore=item.getItemMeta().getLore();if(lore==null)return;
        if(title.startsWith("Confirm: ")){confirmClick(player,title,item);return;}
        if(item.getItemMeta().getDisplayName().equals("Your subscriptions")){player.closeInventory();plugin.showStatus(player);return;}
        Optional<String> page=lore.stream().filter(x->x.startsWith("page:")).map(x->x.substring(5)).findFirst();
        if(page.isPresent()){open(player,Integer.parseInt(page.get()));return;}
        Optional<String> id=lore.stream().filter(x->x.startsWith("product:")).map(x->x.substring(8)).findFirst();if(id.isEmpty())return;
        Optional<String> revision=lore.stream().filter(x->x.startsWith("revision:")).map(x->x.substring(9)).findFirst();if(revision.isEmpty())return;
        ProductDefinition current=plugin.service().catalog().products().get(id.get());
        if(current==null||!current.revision().equals(revision.get())){player.sendMessage("商品内容が更新されました。画面を開き直してください。");open(player);return;}
        player.closeInventory();openConfirm(player,current);
    }
    private void openConfirm(Player player,ProductDefinition product){
        String title="Confirm: "+product.id()+":"+product.revision();Inventory inv=Bukkit.createInventory(null,9,title);
        put(inv,3,Material.LIME_CONCRETE,"BUY",List.of(product.displayName(),"条件を確認中...","Product ID: "+product.id()));
        put(inv,5,Material.RED_CONCRETE,"BACK",List.of("商品一覧へ"));player.openInventory(inv);
        plugin.service().get(player.getUniqueId(),product.groupId()).whenComplete((existing,error)->Bukkit.getScheduler().runTask(plugin,()->{
            if(!player.isOnline()||!player.getOpenInventory().getTitle().equals(title))return;
            boolean scheduled=error==null&&existing.filter(s->s.activeAt(System.currentTimeMillis())).isPresent();
            put(player.getOpenInventory().getTopInventory(),3,Material.LIME_CONCRETE,"BUY",List.of(product.displayName(),
                    scheduled?"次回更新商品として予約します。今は請求されません":"購入時に"+product.price()+" Vote Pointを請求します",
                    "期間: "+formatPeriod(product.periodMillis()),"自動更新: "+(product.autoRenewDefault()?"ON":"OFF"),"Product ID: "+product.id()));
        }));
    }
    private void confirmClick(Player player,String title,ItemStack item){
        String token=title.substring("Confirm: ".length());int separator=token.indexOf(':');if(separator<1)return;
        String id=token.substring(0,separator),revision=token.substring(separator+1);
        if(item.getItemMeta().getDisplayName().equals("BACK")){open(player);return;}
        if(!item.getItemMeta().getDisplayName().equals("BUY"))return;
        ProductDefinition product=plugin.service().catalog().products().get(id);
        if(product==null||!product.revision().equals(revision)){player.sendMessage("商品条件が変更されました。再確認してください。");open(player);return;}
        plugin.service().purchaseStatus(player.getUniqueId(),id,revision).whenComplete((status,error)->Bukkit.getScheduler().runTask(plugin,()->{
            if(!player.isOnline())return;if(error!=null||(!"購入できます".equals(status)&&!"次回更新商品として予約できます（今は請求されません）".equals(status))){player.sendMessage(error==null?status:"決済状態を確認できません");return;}
            player.closeInventory();plugin.purchase(player,id,revision);
        }));
    }
}

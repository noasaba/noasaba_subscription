package com.noasaba.subscription.command;

import com.noasaba.subscription.SubscriptionPlugin;
import com.noasaba.subscription.catalog.ShopProduct;
import com.noasaba.subscription.domain.ShopOrder;
import com.noasaba.subscription.domain.ShopOrderState;
import com.noasaba.subscription.service.ShopService;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.player.AsyncPlayerChatEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

import java.util.*;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.concurrent.ConcurrentHashMap;
import java.math.BigDecimal;

/** One-time goods shop. Inventory actions are presentation only; catalog ids live in holders. */
public final class ShopGui implements Listener {
    private static final int PAGE_SIZE=21;
    private static final int CATEGORY_PAGE_SIZE=28;
    private final SubscriptionPlugin plugin;
    private final Set<UUID> busy=ConcurrentHashMap.newKeySet();
    private final Set<UUID> searchPrompts=ConcurrentHashMap.newKeySet();
    public ShopGui(SubscriptionPlugin plugin){this.plugin=plugin;}

    /** /shop opens the beginner-friendly Home plan catalog; physical goods remain one click away. */
    public void open(Player player){plugin.gui().openFromShop(player);}
    /** Opens the physical-goods catalog from the Home-first /shop route. */
    public void openItems(Player player){openCategories(player);}
    public void search(Player player,String query){
        try{String normalized=normalizeQuery(query);if(normalized==null){openCategories(player);return;}openProducts(player,"",0,normalized);}
        catch(IllegalArgumentException invalid){player.sendMessage(ChatColor.RED+invalid.getMessage());}
    }
    static String normalizeQuery(String query){if(query==null||query.isBlank())return null;String normalized=query.strip();if(normalized.length()>128)throw new IllegalArgumentException("検索語は128文字以内で入力してください");return normalized;}
    private void openCategories(Player player){openCategories(player,0);}
    private void openCategories(Player player,int page){
        List<String> categories=plugin.shopService().catalog().products().values().stream().map(ShopProduct::category).distinct().sorted().toList();
        int pages=Math.max(1,(categories.size()+CATEGORY_PAGE_SIZE-1)/CATEGORY_PAGE_SIZE);page=Math.max(0,Math.min(page,pages-1));
        CategoryHolder holder=new CategoryHolder(categories,page,pages); Inventory inv=Bukkit.createInventory(holder,54,"noasaba ショップ"+(pages>1?" "+(page+1)+"/"+pages:""));holder.inventory=inv;frame(inv);
        if(categories.isEmpty())inv.setItem(22,icon(Material.BARRIER,ChatColor.YELLOW+"販売中の商品はありません",List.of(ChatColor.GRAY+"管理者がshop.ymlに商品を設定してください")));
        int start=page*CATEGORY_PAGE_SIZE;
        for(int i=0;i<CATEGORY_PAGE_SIZE&&start+i<categories.size();i++){String category=categories.get(start+i);long count=plugin.shopService().catalog().products().values().stream().filter(p->p.category().equals(category)).count();
            inv.setItem(slot(i),icon(Material.CHEST,pretty(category),List.of(ChatColor.GRAY+"商品 "+count+"点",ChatColor.GREEN+"クリックして商品を見る")));}
        if(page>0)inv.setItem(45,icon(Material.ARROW,ChatColor.GREEN+"前のカテゴリ",List.of()));
        if(page+1<pages)inv.setItem(53,icon(Material.ARROW,ChatColor.GREEN+"次のカテゴリ",List.of()));
        inv.setItem(49,icon(Material.BOOK,ChatColor.GOLD+"購入履歴",List.of(ChatColor.GRAY+"クリックして履歴を表示")));
        inv.setItem(51,icon(Material.COMPASS,ChatColor.AQUA+"商品を検索",List.of(ChatColor.GRAY+"商品名・カテゴリ・説明から検索")));
        inv.setItem(47,icon(Material.ENDER_CHEST,ChatColor.AQUA+"Home・PublicHomeを契約",List.of(
                ChatColor.GRAY+"Home枠や公開権の期間プランを選ぶ",
                ChatColor.GRAY+"例: 通常2枠なら、合計3枠の契約で+1枠",
                ChatColor.GRAY+"価格とArk残高を確認して購入")));
        inv.setItem(4,icon(Material.GOLD_INGOT,ChatColor.GOLD+"支払い通貨: Ark",List.of(ChatColor.GRAY+"すべてArkで購入できます")));
        player.openInventory(inv);
    }
    public void openHistory(Player player){openHistory(player,0);}
    private void openHistory(Player player,int page){
        plugin.shopService().history(player.getUniqueId()).whenComplete((orders,error)->Bukkit.getScheduler().runTask(plugin,()->{
            if(!player.isOnline())return;
            if(error!=null){player.sendMessage(ChatColor.RED+"購入履歴を取得できませんでした");return;}
            int pages=Math.max(1,(orders.size()+PAGE_SIZE-1)/PAGE_SIZE);int safePage=Math.max(0,Math.min(page,pages-1));
            HistoryHolder holder=new HistoryHolder(safePage,pages);Inventory inv=Bukkit.createInventory(holder,54,"購入履歴 "+(safePage+1)+"/"+pages);holder.inventory=inv;frame(inv);
            if(orders.isEmpty())inv.setItem(22,icon(Material.BARRIER,ChatColor.YELLOW+"購入履歴はありません",List.of()));
            int start=safePage*PAGE_SIZE;
            for(int i=0;i<PAGE_SIZE&&start+i<orders.size();i++){
                ShopOrder order=orders.get(start+i);int target=slot(i);holder.orders.put(target,order);
                ItemStack item;
                try{item=plugin.shopService().item(order);}catch(Exception invalid){item=new ItemStack(Material.BARRIER);}
                ItemMeta meta=item.getItemMeta();if(meta!=null){
                    List<String> lore=meta.hasLore()?new ArrayList<>(meta.getLore()):new ArrayList<>();lore.add(" ");
                    lore.add(ChatColor.GRAY+order.productId()+" · "+plugin.shopService().formatAmount(order.billingProvider(),order.price()));
                    lore.add(ChatColor.GRAY+DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(ZoneId.systemDefault()).format(Instant.ofEpochMilli(order.createdAt())));
                    lore.add(ChatColor.GRAY+"注文ID: "+order.orderId());lore.add(ChatColor.GRAY+"状態: "+stateLabel(order.state()));
                    if(order.state()==ShopOrderState.DELIVERY_PENDING)lore.add(ChatColor.GREEN+"クリックして受け取る");
                    else if(order.state()==ShopOrderState.MANUAL_REVIEW||order.state()==ShopOrderState.AMBIGUOUS)lore.add(ChatColor.YELLOW+"管理者へ注文IDをお知らせください");
                    meta.setLore(lore);item.setItemMeta(meta);
                }
                inv.setItem(target,item);
            }
            if(safePage>0)inv.setItem(45,icon(Material.ARROW,ChatColor.GREEN+"前のページ",List.of()));
            inv.setItem(49,icon(Material.ARROW,ChatColor.GREEN+"ショップへ戻る",List.of()));
            if(safePage+1<pages)inv.setItem(53,icon(Material.ARROW,ChatColor.GREEN+"次のページ",List.of()));
            player.openInventory(inv);
        }));
    }
    private void openProducts(Player player,String category,int page){
        openProducts(player,category,page,null);
    }
    private void openProducts(Player player,String category,int page,String query){
        String needle=query==null?null:query.toLowerCase(Locale.ROOT);
        List<ShopProduct> products=plugin.shopService().catalog().orderedEnabled().stream()
                .filter(p->needle!=null?(p.id()+" "+p.name()+" "+p.category()+" "+String.join(" ",p.description())).toLowerCase(Locale.ROOT).contains(needle):p.category().equals(category)).toList();
        int pages=Math.max(1,(products.size()+PAGE_SIZE-1)/PAGE_SIZE);page=Math.max(0,Math.min(page,pages-1));
        ProductHolder holder=new ProductHolder(category,page,pages,query);Inventory inv=Bukkit.createInventory(holder,54,(needle==null?"ショップの商品 ":"ショップ検索 ")+(page+1)+"/"+pages);holder.inventory=inv;frame(inv);
        int start=page*PAGE_SIZE;
        if(products.isEmpty())inv.setItem(22,icon(Material.BARRIER,needle==null?ChatColor.YELLOW+"このカテゴリに商品はありません":ChatColor.YELLOW+"商品が見つかりません",List.of(needle==null?ChatColor.GRAY+"別のカテゴリを選んでください":ChatColor.GRAY+"別のキーワードで検索してください")));
        for(int i=0;i<PAGE_SIZE&&start+i<products.size();i++){ShopProduct product=products.get(start+i);int slot=slot(i);holder.products.put(slot,product);inv.setItem(slot,productIcon(product));}
        inv.setItem(4,icon(Material.GOLD_INGOT,ChatColor.GOLD+"支払い通貨: Ark",List.of(ChatColor.GRAY+"価格とArk残高を購入前に確認できます")));
        inv.setItem(49,icon(Material.ARROW,ChatColor.GREEN+"カテゴリへ戻る",List.of()));
        if(page>0)inv.setItem(45,icon(Material.ARROW,ChatColor.GREEN+"前のページ",List.of()));if(page+1<pages)inv.setItem(53,icon(Material.ARROW,ChatColor.GREEN+"次のページ",List.of()));
        player.openInventory(inv);
    }
    private void openConfirm(Player player,ShopProduct product,String category,int page,String query){
        ConfirmHolder holder=new ConfirmHolder(product,category,page,query);Inventory inv=Bukkit.createInventory(holder,27,"購入確認 · "+product.name());holder.inventory=inv;frameSmall(inv);
        ItemStack preview=product.item();ItemMeta meta=preview.getItemMeta();if(meta!=null){List<String> lore=meta.hasLore()?new ArrayList<>(meta.getLore()):new ArrayList<>();lore.add(" ");for(String line:product.description())lore.add(ChatColor.GRAY+line);lore.add(ChatColor.GOLD+"価格 "+ChatColor.WHITE+formatted(product.billingProvider(),product.price()));meta.setLore(lore);preview.setItemMeta(meta);}inv.setItem(13,preview);
        inv.setItem(4,icon(Material.GOLD_INGOT,ChatColor.GOLD+"残高",List.of(ChatColor.GRAY+"取得中…")));
        inv.setItem(11,icon(Material.ARROW,ChatColor.GREEN+"戻る",List.of(ChatColor.GRAY+"購入せず戻ります")));
        inv.setItem(15,icon(Material.GRAY_DYE,ChatColor.YELLOW+"価格と残高を確認中…",List.of()));player.openInventory(inv);
        plugin.shopService().getBalance(player.getUniqueId(),product.billingProvider()).whenComplete((balance,error)->Bukkit.getScheduler().runTask(plugin,()->{
            if(!viewing(player,holder))return;holder.balance=error==null?balance:null;
            inv.setItem(15, error!=null||balance==null?icon(Material.BARRIER,ChatColor.RED+"決済を確認できません",List.of()):balance.compareTo(product.price())<0
                    ?icon(Material.RED_STAINED_GLASS_PANE,ChatColor.RED+"残高不足",List.of(ChatColor.GOLD+"必要 "+formatted(product.billingProvider(),product.price()),ChatColor.GOLD+"残高 "+formatted(product.billingProvider(),balance)))
                    :icon(Material.LIME_CONCRETE,ChatColor.GREEN+"購入する",List.of(ChatColor.GOLD+"支払い "+formatted(product.billingProvider(),product.price()),ChatColor.GOLD+"購入後 "+formatted(product.billingProvider(),balance.subtract(product.price())),ChatColor.GRAY+"クリックして確定")));
        }));
    }
    @EventHandler public void click(InventoryClickEvent event){
        if(!(event.getView().getTopInventory().getHolder() instanceof Holder holder))return;event.setCancelled(true);
        if(!(event.getWhoClicked() instanceof Player player)||event.getRawSlot()<0||event.getRawSlot()>=holder.inventory.getSize()||busy.contains(player.getUniqueId()))return;
        if(holder instanceof CategoryHolder categories){
            int slot=event.getRawSlot();
            if(slot==49){openHistory(player);return;}
            if(slot==47){plugin.gui().openFromShop(player);return;}
            if(slot==51){promptSearch(player);return;}
            if(slot==45&&categories.page>0){openCategories(player,categories.page-1);return;}
            if(slot==53&&categories.page+1<categories.pages){openCategories(player,categories.page+1);return;}
            int ix=indexForSlot(slot);
            if(ix>=0){ix+=categories.page*CATEGORY_PAGE_SIZE;if(ix<categories.categories.size())openProducts(player,categories.categories.get(ix),0);}
        }
        else if(holder instanceof ProductHolder products){int slot=event.getRawSlot();if(slot==49){openCategories(player);return;}if(slot==45&&products.page>0){openProducts(player,products.category,products.page-1,products.query);return;}if(slot==53&&products.page+1<products.pages){openProducts(player,products.category,products.page+1,products.query);return;}ShopProduct p=products.products.get(slot);if(p!=null)openConfirm(player,p,products.category,products.page,products.query);}
        else if(holder instanceof HistoryHolder history){
            int slot=event.getRawSlot();
            if(slot==49){openCategories(player);return;}
            if(slot==45&&history.page>0){openHistory(player,history.page-1);return;}
            if(slot==53&&history.page+1<history.pages){openHistory(player,history.page+1);return;}
            ShopOrder order=history.orders.get(slot);
            if(order!=null&&order.state()==ShopOrderState.DELIVERY_PENDING){player.closeInventory();plugin.deliverShopOrder(player,order.orderId());}
        }
        else if(holder instanceof ConfirmHolder confirm){if(event.getRawSlot()==11){openProducts(player,confirm.category,confirm.page,confirm.query);return;}if(event.getRawSlot()==15&&isExplicitCheckoutClick(event.getClick()))checkout(player,confirm);}
    }
    @EventHandler public void drag(InventoryDragEvent event){if(event.getView().getTopInventory().getHolder() instanceof Holder)event.setCancelled(true);}
    @EventHandler public void chat(AsyncPlayerChatEvent event){
        if(!searchPrompts.remove(event.getPlayer().getUniqueId()))return;
        event.setCancelled(true);String query=event.getMessage();Player player=event.getPlayer();
        Bukkit.getScheduler().runTask(plugin,()->{
            if(!player.isOnline())return;
            if(query.equalsIgnoreCase("cancel")){openCategories(player);return;}
            search(player,query);
        });
    }
    @EventHandler public void quit(PlayerQuitEvent event){searchPrompts.remove(event.getPlayer().getUniqueId());}
    private void promptSearch(Player player){
        searchPrompts.add(player.getUniqueId());player.closeInventory();
        player.sendMessage(ChatColor.YELLOW+"検索する商品名やキーワードを入力してください（キャンセル: cancel）");
        UUID id=player.getUniqueId();Bukkit.getScheduler().runTaskLater(plugin,()->searchPrompts.remove(id),20L*120);
    }
    private void checkout(Player player,ConfirmHolder holder){
        if(holder.balance==null||holder.balance.compareTo(holder.product.price())<0){player.sendMessage(ChatColor.RED+"決済可能な残高を確認できません。");return;}
        ShopProduct current=plugin.shopService().catalog().products().get(holder.product.id());if(current==null||!current.revision().equals(holder.product.revision())){player.sendMessage(ChatColor.YELLOW+"商品内容が更新されました。もう一度確認してください。");openProducts(player,holder.category,holder.page);return;}
        if(!busy.add(player.getUniqueId()))return;player.closeInventory();player.sendMessage(ChatColor.YELLOW+"購入を処理しています…");
        plugin.shopService().purchase(player.getUniqueId(),current.id(),current.revision()).whenComplete((order,error)->Bukkit.getScheduler().runTask(plugin,()->{
            busy.remove(player.getUniqueId());if(!player.isOnline())return;
            if(error!=null){Throwable cause=error instanceof java.util.concurrent.CompletionException&&error.getCause()!=null?error.getCause():error;
                if(cause instanceof ShopService.ShopPaymentException payment){String message=switch(payment.result()){case INSUFFICIENT_FUNDS->"残高不足です。請求は行われていません。";case AMBIGUOUS->"決済結果を確認中です。再購入せず管理者へ注文IDをお知らせください: "+payment.order().orderId();default->"購入に失敗しました。注文ID: "+payment.order().orderId();};player.sendMessage(ChatColor.RED+message);}
                else player.sendMessage(ChatColor.RED+cause.getMessage());openCategories(player);return;}
            player.sendMessage(ChatColor.GREEN+"決済しました。注文ID: "+order.orderId());plugin.deliverShopOrder(player,order.orderId());
        }));
    }
    private ItemStack productIcon(ShopProduct p){ItemStack item=p.item();ItemMeta meta=item.getItemMeta();if(meta!=null){ProductPresentation presentation=productPresentation(p.name(),meta.hasDisplayName()?meta.getDisplayName():"",meta.hasLore()?meta.getLore():List.of(),p.description(),formatted(p.billingProvider(),p.price()));meta.setDisplayName(presentation.displayName());meta.setLore(presentation.lore());item.setItemMeta(meta);}return item;}
    static boolean isExplicitCheckoutClick(ClickType clickType){return clickType==ClickType.LEFT;}
    static ProductPresentation productPresentation(String configuredName,String capturedName,List<String> capturedLore,List<String> description,String price){
        List<String> lore=new ArrayList<>(capturedLore);
        if(capturedName!=null&&!capturedName.isBlank()&&!capturedName.equals(configuredName))lore.add(ChatColor.GRAY+"アイテム名: "+capturedName);
        for(String line:description)lore.add(ChatColor.GRAY+line);
        lore.add(" ");lore.add(ChatColor.GOLD+"価格 "+ChatColor.WHITE+price);lore.add(ChatColor.GREEN+"クリックして購入");
        return new ProductPresentation(configuredName,List.copyOf(lore));
    }
    static ProductPresentation productPresentation(String configuredName,String capturedName,List<String> capturedLore,List<String> description,int price){
        return productPresentation(configuredName,capturedName,capturedLore,description,price+" ark");
    }
    private String formatted(String provider,BigDecimal amount){
        try{return plugin.shopService().formatAmount(provider,amount);}
        catch(RuntimeException unavailable){return amount.stripTrailingZeros().toPlainString()+" "+provider;}
    }
    record ProductPresentation(String displayName,List<String> lore){}
    private static int slot(int index){return ((index/7)+1)*9+(index%7)+1;}
    private static int indexForSlot(int slot){int row=slot/9,column=slot%9;return row<1||row>4||column<1||column>7?-1:(row-1)*7+column-1;}
    private static void frame(Inventory inv){for(int i=0;i<54;i++)if(i/9==0||i/9==5||i%9==0||i%9==8)inv.setItem(i,icon(Material.GRAY_STAINED_GLASS_PANE," ",List.of()));}
    private static void frameSmall(Inventory inv){for(int i=0;i<27;i++)if(i/9==0||i/9==2||i%9==0||i%9==8)inv.setItem(i,icon(Material.GRAY_STAINED_GLASS_PANE," ",List.of()));}
    private static ItemStack icon(Material material,String name,List<String> lore){ItemStack item=new ItemStack(material);ItemMeta meta=item.getItemMeta();if(meta!=null){meta.setDisplayName(name);meta.setLore(lore);item.setItemMeta(meta);}return item;}
    private static String pretty(String s){return Arrays.stream(s.split("[-_]" )).map(x->x.isEmpty()?x:Character.toUpperCase(x.charAt(0))+x.substring(1)).reduce((a,b)->a+" "+b).orElse(s);}
    private static String stateLabel(ShopOrderState state){return switch(state){case COMPLETED->"配送完了";case DELIVERY_PENDING->"配送待ち";case DELIVERING->"配送確認中";case MANUAL_REVIEW,AMBIGUOUS->"管理者確認中";case PREPARED,DEBITTING->"処理中";case INSUFFICIENT_FUNDS->"Ark不足";case FAILED->"失敗";};}
    private boolean viewing(Player p,Holder h){return p.isOnline()&&p.getOpenInventory().getTopInventory()==h.inventory;}
    private abstract static class Holder implements InventoryHolder{Inventory inventory;public Inventory getInventory(){return inventory;}}
    private static final class CategoryHolder extends Holder{final List<String> categories;final int page,pages;CategoryHolder(List<String> c,int page,int pages){categories=c;this.page=page;this.pages=pages;}}
    private static final class ProductHolder extends Holder{final String category;final int page,pages;final String query;final Map<Integer,ShopProduct> products=new HashMap<>();ProductHolder(String c,int p,int n,String q){category=c;page=p;pages=n;query=q;}}
    private static final class HistoryHolder extends Holder{final int page,pages;final Map<Integer,ShopOrder> orders=new HashMap<>();HistoryHolder(int page,int pages){this.page=page;this.pages=pages;}}
    private static final class ConfirmHolder extends Holder{final ShopProduct product;final String category;final int page;final String query;BigDecimal balance;ConfirmHolder(ShopProduct p,String c,int page,String q){product=p;category=c;this.page=page;query=q;}}
}

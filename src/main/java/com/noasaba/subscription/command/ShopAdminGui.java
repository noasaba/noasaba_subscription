package com.noasaba.subscription.command;

import com.noasaba.subscription.SubscriptionPlugin;
import com.noasaba.subscription.catalog.ShopCatalogEditor;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.AsyncPlayerChatEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

import java.util.*;
import java.math.BigDecimal;
import java.util.concurrent.ConcurrentHashMap;

/** Operator inventory UI for authoring and publishing durable ItemStack products. */
public final class ShopAdminGui implements Listener {
    private static final String PERMISSION="noasaba.subscription.admin";
    private static final int PAGE_SIZE=28;
    private final SubscriptionPlugin plugin;
    private final ShopCatalogEditor editor;
    private final Map<UUID,Prompt> prompts=new ConcurrentHashMap<>();

    public ShopAdminGui(SubscriptionPlugin plugin){this.plugin=plugin;this.editor=new ShopCatalogEditor(plugin.getDataFolder());}

    public void open(Player player){
        if(!player.hasPermission(PERMISSION)){player.sendMessage(ChatColor.RED+"管理権限がありません");return;}
        openList(player,0);
    }

    private void openList(Player player,int requestedPage){
        try{
            List<ShopCatalogEditor.Draft> drafts=editor.drafts();int pages=Math.max(1,(drafts.size()+PAGE_SIZE-1)/PAGE_SIZE);
            int page=Math.max(0,Math.min(requestedPage,pages-1));ListHolder holder=new ListHolder(page,pages);
            Inventory inventory=Bukkit.createInventory(holder,54,"ショップ商品設定 "+(page+1)+"/"+pages);holder.inventory=inventory;frame(inventory);
            int start=page*PAGE_SIZE;
            for(int i=0;i<PAGE_SIZE&&start+i<drafts.size();i++){
                ShopCatalogEditor.Draft draft=drafts.get(start+i);int slot=slot(i);holder.products.put(slot,draft);
                ItemStack icon=draft.item();ItemMeta meta=icon.getItemMeta();if(meta!=null){
                    meta.setDisplayName((draft.enabled()?ChatColor.GREEN:"§7[下書き] ")+draft.name());
                    meta.setLore(List.of(ChatColor.GRAY+"カテゴリ: "+draft.category(),ChatColor.GRAY+"価格: "+formatPrice(draft),
                            ChatColor.GRAY+"販売数: "+draft.quantity(),ChatColor.YELLOW+"クリックして編集"));icon.setItemMeta(meta);
                }inventory.setItem(slot,icon);
            }
            inventory.setItem(49,icon(Material.LIME_DYE,ChatColor.GREEN+"手持ちから商品を追加",List.of(ChatColor.GRAY+"完成品をメインハンドに持ってクリック",
                    ChatColor.GRAY+"作成後は非公開の下書きになります")));
            inventory.setItem(47,icon(Material.BOOK,ChatColor.GOLD+"Homeプラン設定",List.of(
                    ChatColor.GRAY+"Home合計枠・PublicHome権・価格・期間を編集",
                    ChatColor.GRAY+"例: 通常2枠に+1枠なら「合計上限3」",
                    ChatColor.GRAY+"契約中の条件は自動で変更されません")));
            inventory.setItem(45,icon(Material.ARROW,ChatColor.GREEN+"前のページ",List.of()));
            inventory.setItem(53,icon(Material.ARROW,ChatColor.GREEN+"次のページ",List.of()));
            player.openInventory(inventory);
        }catch(Exception error){player.sendMessage(ChatColor.RED+"商品一覧を読み込めません: "+safe(error));}
    }

    private void openEditor(Player player,String id){
        try{
            ShopCatalogEditor.Draft draft=editor.drafts().stream().filter(d->d.id().equals(id)).findFirst().orElseThrow();
            EditHolder holder=new EditHolder(draft);Inventory inventory=Bukkit.createInventory(holder,27,"商品編集 · "+draft.name());holder.inventory=inventory;smallFrame(inventory);
            ItemStack preview=draft.item();ItemMeta previewMeta=preview.getItemMeta();if(previewMeta!=null){previewMeta.setDisplayName(ChatColor.WHITE+draft.name());
                List<String> lore=previewMeta.hasLore()?new ArrayList<>(previewMeta.getLore()):new ArrayList<>();
                if(!lore.isEmpty()&&!draft.description().isEmpty())lore.add(" ");
                lore.addAll(draft.description().stream().map(line->ChatColor.GRAY+line).toList());
                lore.add(ChatColor.GRAY+"ID: "+draft.id());lore.add(ChatColor.GRAY+"公開: "+(draft.enabled()?"はい":"いいえ"));previewMeta.setLore(lore);preview.setItemMeta(previewMeta);}
            inventory.setItem(13,preview);
            inventory.setItem(10,icon(Material.REDSTONE,ChatColor.RED+"価格 -10",List.of()));
            inventory.setItem(11,icon(Material.RED_DYE,ChatColor.RED+"価格 -1",List.of()));
            inventory.setItem(12,icon(draft.provider().equals("vault")?Material.EMERALD:Material.GOLD_INGOT,
                    ChatColor.AQUA+"決済: "+providerLabel(draft.provider()),List.of(ChatColor.GRAY+"クリックして決済方法を切替",
                    ChatColor.GRAY+"Vaultを選ぶとサーバー経済残高から請求します")));
            inventory.setItem(14,icon(Material.ITEM_FRAME,ChatColor.AQUA+"商品アイテムを差し替え",List.of(
                    ChatColor.GRAY+"新しい完成品をメインハンドに持ってクリック",
                    ChatColor.GRAY+"手持ちは消費しません。確認画面の後に保存します",
                    ChatColor.GRAY+"公開中なら新しい注文へ即時反映されます",
                    ChatColor.GRAY+"注文済みのItemStackは変わりません")));
            inventory.setItem(15,icon(Material.LIME_DYE,ChatColor.GREEN+"価格 +1",List.of()));
            inventory.setItem(16,icon(Material.EMERALD,ChatColor.GREEN+"価格 +10",List.of()));
            inventory.setItem(4,icon(Material.GOLD_INGOT,ChatColor.GOLD+"現在価格: "+formatPrice(draft),List.of(ChatColor.GRAY+"価格を入力するにはクリック")));
            inventory.setItem(18,icon(Material.ARROW,ChatColor.GREEN+"商品一覧へ",List.of()));
            inventory.setItem(19,icon(Material.PAPER,ChatColor.AQUA+"カテゴリ: "+draft.category(),List.of(ChatColor.GRAY+"クリックして分類を入力")));
            inventory.setItem(20,icon(Material.RED_DYE,ChatColor.RED+"販売数 -1",List.of()));
            inventory.setItem(21,icon(Material.NAME_TAG,ChatColor.AQUA+"表示名を変更",List.of(ChatColor.GRAY+"クリックしてチャット入力")));
            inventory.setItem(22,icon(draft.enabled()?Material.LIME_CONCRETE:Material.GRAY_CONCRETE,
                    draft.enabled()?ChatColor.GREEN+"販売中 · クリックで非公開":ChatColor.YELLOW+"非公開 · クリックで販売開始",
                    List.of(ChatColor.GRAY+(draft.enabled()?"販売停止の前に影響を確認します":"公開前に商品と価格を確認します"))));
            inventory.setItem(23,icon(Material.SLIME_BALL,ChatColor.GREEN+"販売数 +1",List.of(ChatColor.GRAY+"最大 "+draft.item().getMaxStackSize())));
            inventory.setItem(24,icon(Material.WRITABLE_BOOK,ChatColor.AQUA+"商品説明を変更",List.of(ChatColor.GRAY+"最大8行、; 区切り")));
            inventory.setItem(25, icon(Material.PAPER,
                    draft.enabled() ? ChatColor.YELLOW + "販売中商品の編集" : ChatColor.GRAY + "非公開の下書き",
                    draft.enabled() ? List.of(ChatColor.GRAY + "変更は保存ごとに新規購入へ反映されます",
                            ChatColor.GRAY + "作成済み注文の価格・ItemStackは変わりません",
                            ChatColor.GRAY + "販売停止は公開状態ボタンから確認できます")
                            : List.of(ChatColor.GRAY + "プレイヤーにはまだ表示されません",
                            ChatColor.GRAY + "価格・決済・数量・表示内容を確認してから公開してください")));
            player.openInventory(inventory);
        }catch(Exception error){player.sendMessage(ChatColor.RED+"商品を読み込めません: "+safe(error));openList(player,0);}
    }

    @EventHandler public void click(InventoryClickEvent event){
        if(!(event.getView().getTopInventory().getHolder() instanceof Holder holder))return;
        event.setCancelled(true);
        if(!isAdminActionClick(event.getClick()))return;
        if(!(event.getWhoClicked() instanceof Player player)||!player.hasPermission(PERMISSION))return;
        int raw=event.getRawSlot();if(raw<0||raw>=holder.inventory.getSize())return;
        if(holder instanceof ListHolder list){
            if(raw==47){plugin.homePlanAdminGui().open(player);return;}
            if(raw==49){ItemStack hand=player.getInventory().getItemInMainHand();try{var draft=editor.createDraft(hand);reload(player);openEditor(player,draft.id());}
                catch(Exception error){player.sendMessage(ChatColor.RED+"下書きを作成できません: "+safe(error));}return;}
            if(raw==45&&list.page>0){openList(player,list.page-1);return;}
            if(raw==53&&list.page+1<list.pages){openList(player,list.page+1);return;}
            ShopCatalogEditor.Draft draft=list.products.get(raw);if(draft!=null)openEditor(player,draft.id());
        }else if(holder instanceof EditHolder edit){
            if(raw==18){openList(player,0);return;}
            switch(raw){
                case 10 -> update(player,edit.draft,-10,0,null);
                case 11 -> update(player,edit.draft,-1,0,null);
                case 15 -> update(player,edit.draft,1,0,null);
                case 16 -> update(player,edit.draft,10,0,null);
                case 4 -> prompt(player,edit.draft,PromptType.PRICE,"新しい価格を入力してください（Vote Pointは整数、Vaultは小数6桁まで）");
                case 12 -> toggleProvider(player,edit.draft);
                case 14 -> openReplaceConfirm(player,edit.draft);
                case 19 -> prompt(player,edit.draft,PromptType.CATEGORY,"カテゴリIDを小文字英数字、_、- で入力してください");
                case 20 -> update(player,edit.draft,0,-1,null);
                case 21 -> prompt(player,edit.draft,PromptType.NAME,"ショップに表示する名前を入力してください（128文字以内）");
                case 22 -> openPublicationConfirm(player,edit.draft);
                case 23 -> update(player,edit.draft,0,1,null);
                case 24 -> prompt(player,edit.draft,PromptType.DESCRIPTION,"説明を入力してください（最大8行、各128文字、; 区切り。空欄で消去）");
                default -> {}
            }
        }else if(holder instanceof PublicationHolder publication){
            if(raw==11){openEditor(player,publication.draft.id());return;}
            if(raw==15)applyPublication(player,publication);
        }else if(holder instanceof ItemReplacementHolder replacement){
            if(raw==10){openEditor(player,replacement.draft.id());return;}
            if(raw==15)applyItemReplacement(player,replacement);
        }
    }

    @EventHandler public void drag(InventoryDragEvent event){if(event.getView().getTopInventory().getHolder() instanceof Holder)event.setCancelled(true);}
    @EventHandler public void chat(AsyncPlayerChatEvent event){
        Prompt prompt=prompts.remove(event.getPlayer().getUniqueId());if(prompt==null)return;event.setCancelled(true);
        String input=event.getMessage();Bukkit.getScheduler().runTask(plugin,()->applyPrompt(event.getPlayer(),prompt,input));
    }
    @EventHandler public void quit(PlayerQuitEvent event){prompts.remove(event.getPlayer().getUniqueId());}

    private void prompt(Player player,ShopCatalogEditor.Draft draft,PromptType type,String message){
        Prompt prompt=new Prompt(draft.id(),type);prompts.put(player.getUniqueId(),prompt);player.closeInventory();
        player.sendMessage(ChatColor.YELLOW+message+ChatColor.GRAY+" (キャンセル: cancel)");
        UUID playerId=player.getUniqueId();
        Bukkit.getScheduler().runTaskLater(plugin,()->{
            if(!prompts.remove(playerId,prompt))return;
            Player online=Bukkit.getPlayer(playerId);
            if(online!=null&&online.isOnline()&&online.hasPermission(PERMISSION)){
                online.sendMessage(ChatColor.GRAY+"入力時間が終了しました。編集画面に戻ります。");
                openEditor(online,prompt.productId);
            }
        },20L*120);
    }
    private void applyPrompt(Player player,Prompt prompt,String input){
        if(!player.hasPermission(PERMISSION)){player.sendMessage(ChatColor.RED+"管理権限がないため変更を保存できません");return;}
        if(input.equalsIgnoreCase("cancel")){player.sendMessage(ChatColor.GRAY+"変更をキャンセルしました");openEditor(player,prompt.productId);return;}
        try{
            ShopCatalogEditor.Draft current=fresh(prompt.productId);
            ShopCatalogEditor.Draft changed=switch(prompt.type){
                case PRICE -> editor.update(current.id(),current.enabled(),current.category(),new BigDecimal(input.strip()),current.provider(),current.quantity(),current.name(),current.description());
                case CATEGORY -> editor.update(current.id(),current.enabled(),input.strip().toLowerCase(Locale.ROOT),current.price(),current.provider(),current.quantity(),current.name(),current.description());
                case NAME -> editor.update(current.id(),current.enabled(),current.category(),current.price(),current.provider(),current.quantity(),input.strip(),current.description());
                case DESCRIPTION -> editor.update(current.id(),current.enabled(),current.category(),current.price(),current.provider(),current.quantity(),current.name(),input.isBlank()?List.of():Arrays.stream(input.split(";",-1)).map(String::strip).toList());
            };
            reload(player);player.sendMessage(ChatColor.GREEN+"変更を保存しました");openEditor(player,changed.id());
        }catch(Exception error){player.sendMessage(ChatColor.RED+"変更を保存できません: "+safe(error));openEditor(player,prompt.productId);}
    }
    private ShopCatalogEditor.Draft fresh(String id)throws Exception{
        return editor.drafts().stream().filter(d->d.id().equals(id)).findFirst()
                .orElseThrow(()->new IllegalArgumentException("商品が見つかりません: "+id));
    }
    private void update(Player player,ShopCatalogEditor.Draft draft,int priceDelta,int quantityDelta,Boolean enabled){
        try{
            ShopCatalogEditor.Draft current=fresh(draft.id());
            BigDecimal price=current.price().add(BigDecimal.valueOf(priceDelta)).max(BigDecimal.ONE).min(BigDecimal.valueOf(100_000_000));
            int quantity=Math.max(1,Math.min(current.item().getMaxStackSize(),current.quantity()+quantityDelta));
            ShopCatalogEditor.Draft changed=editor.update(current.id(),enabled==null?current.enabled():enabled,current.category(),price,current.provider(),quantity,current.name(),current.description());
            reload(player);openEditor(player,changed.id());
        }catch(Exception error){player.sendMessage(ChatColor.RED+"変更を保存できません: "+safe(error));openEditor(player,draft.id());}
    }

    private void openPublicationConfirm(Player player,ShopCatalogEditor.Draft draft){
        boolean publish=!draft.enabled();
        PublicationHolder holder=new PublicationHolder(draft,publish);
        Inventory inventory=Bukkit.createInventory(holder,27,publish?"商品公開の確認":"販売停止の確認");
        holder.inventory=inventory;smallFrame(inventory);
        ItemStack preview=draft.item();ItemMeta meta=preview.getItemMeta();
        if(meta!=null){
            meta.setDisplayName((publish?ChatColor.GREEN:ChatColor.RED)+(publish?"公開する商品":"販売停止する商品")+ChatColor.WHITE+" · "+draft.name());
            List<String> lore=meta.hasLore()?new ArrayList<>(meta.getLore()):new ArrayList<>();
            if(!lore.isEmpty()&&!draft.description().isEmpty())lore.add(" ");
            lore.addAll(draft.description().stream().map(line->ChatColor.GRAY+line).toList());
            lore.add(ChatColor.GRAY+"カテゴリ: "+draft.category());
            lore.add(ChatColor.GOLD+"価格: "+formatPrice(draft));
            lore.add(ChatColor.GRAY+"決済: "+providerLabel(draft.provider()));
            lore.add(ChatColor.GOLD+"販売数: "+draft.quantity());
            lore.add(ChatColor.GRAY+"商品ID: "+draft.id());
            lore.add(" ");
            lore.add(publish?ChatColor.YELLOW+"この商品がプレイヤーのショップに表示されます":ChatColor.YELLOW+"新しい注文を受け付けなくなります");
            meta.setLore(lore);preview.setItemMeta(meta);
        }
        inventory.setItem(13,preview);
        inventory.setItem(11,icon(Material.ARROW,ChatColor.GREEN+"編集へ戻る",List.of(ChatColor.GRAY+"まだ変更を保存しません")));
        inventory.setItem(15,icon(publish?Material.LIME_CONCRETE:Material.RED_CONCRETE,
                publish?ChatColor.GREEN+"この内容で公開":"販売停止する",
                publish?List.of(ChatColor.GRAY+"商品名、価格、数量を確認して確定"):
                        List.of(ChatColor.GRAY+"購入済み注文と受取待ちは保持されます")));
        player.openInventory(inventory);
    }

    private void openReplaceConfirm(Player player,ShopCatalogEditor.Draft draft){
        ItemStack hand=player.getInventory().getItemInMainHand();
        if(hand==null||hand.getType().isAir()){
            player.sendMessage(ChatColor.RED+"差し替える完成品をメインハンドに持ってください");return;
        }
        if(draft.quantity()>hand.getMaxStackSize()){
            player.sendMessage(ChatColor.RED+"この商品の販売数は"+draft.quantity()+"個です。新しいアイテムの最大スタック数に合わせて販売数を先に変更してください");return;
        }
        try{
            int references=editor.productsUsingItem(draft.itemId());
            ItemStack candidate=hand.clone();candidate.setAmount(draft.quantity());
            ItemReplacementHolder holder=new ItemReplacementHolder(draft,candidate,references);
            Inventory inventory=Bukkit.createInventory(holder,27,"商品アイテム差し替えの確認");holder.inventory=inventory;smallFrame(inventory);

            ItemStack previous=draft.item();ItemMeta oldMeta=previous.getItemMeta();
            if(oldMeta!=null){List<String> lore=oldMeta.hasLore()?new ArrayList<>(oldMeta.getLore()):new ArrayList<>();lore.add(" ");
                lore.add(ChatColor.GRAY+"現在の商品アイテム");oldMeta.setLore(lore);previous.setItemMeta(oldMeta);}
            ItemMeta newMeta=candidate.getItemMeta();
            if(newMeta!=null){List<String> lore=newMeta.hasLore()?new ArrayList<>(newMeta.getLore()):new ArrayList<>();lore.add(" ");
                lore.add(ChatColor.GREEN+"差し替え候補 · "+draft.name());newMeta.setLore(lore);candidate.setItemMeta(newMeta);}
            inventory.setItem(11,previous);inventory.setItem(13,candidate);
            inventory.setItem(4,icon(Material.BOOK,ChatColor.GOLD+"適用範囲",List.of(
                    ChatColor.GRAY+"SKU: "+draft.id(),
                    ChatColor.GRAY+"共通アイテムID: "+draft.itemId(),
                    ChatColor.GRAY+"このアイテムを参照するSKU: "+references+"件",
                    ChatColor.YELLOW+"参照するSKUはすべて差し替わります",
                    ChatColor.GRAY+"購入済み注文の内容は変わりません")));
            inventory.setItem(20,icon(Material.PAPER,ChatColor.GOLD+"価格・販売数",List.of(
                    ChatColor.GRAY+"価格: "+formatPrice(draft),ChatColor.GRAY+"販売数: "+draft.quantity(),
                    ChatColor.GRAY+(draft.enabled()?"公開中のSKUは確定後すぐ反映":"下書きのため公開後に反映"))));
            inventory.setItem(11,previous);
            inventory.setItem(10,icon(Material.ARROW,ChatColor.GREEN+"商品編集へ戻る",List.of()));
            inventory.setItem(15,icon(Material.LIME_CONCRETE,ChatColor.GREEN+"このアイテムに差し替える",List.of(
                    ChatColor.GRAY+"メインハンドのアイテムは消費しません",
                    ChatColor.YELLOW+"確定すると参照中のSKU全件に反映")));
            player.openInventory(inventory);
        }catch(Exception error){player.sendMessage(ChatColor.RED+"差し替え内容を確認できません: "+safe(error));}
    }

    private void applyItemReplacement(Player player,ItemReplacementHolder replacement){
        if(!player.hasPermission(PERMISSION)){player.sendMessage(ChatColor.RED+"管理権限がないため変更できません");return;}
        try{
            int currentReferences=editor.productsUsingItem(replacement.draft.itemId());
            if(currentReferences!=replacement.references){
                player.sendMessage(ChatColor.YELLOW+"このアイテムを参照するSKU数が確認後に変わりました。もう一度差し替え内容を確認してください。");
                openEditor(player,replacement.draft.id());return;
            }
            ShopCatalogEditor.Draft changed=editor.replaceItem(replacement.draft,replacement.item);
            int count=editor.productsUsingItem(changed.itemId());
            if(!plugin.reloadShopCatalog()){
                player.sendMessage(ChatColor.RED+"差し替えはshop-items.ymlへ保存しましたが、実行中カタログの再読込に失敗しました。/shop admin reload後に状態を確認してください。");
                openEditor(player,changed.id());return;
            }
            plugin.getLogger().info("Shop item catalog updated by "+player.getName());
            player.sendMessage(ChatColor.GREEN+"商品アイテムを差し替えました。参照中のSKU "+count+"件に反映しました。注文済み商品は変更されません。");
            openEditor(player,changed.id());
        }catch(Exception error){
            player.sendMessage(ChatColor.RED+"商品アイテムを差し替えできません: "+safe(error));
            openEditor(player,replacement.draft.id());
        }
    }

    private void applyPublication(Player player,PublicationHolder holder){
        try{
            ShopCatalogEditor.Draft current=editor.drafts().stream().filter(d->d.id().equals(holder.draft.id())).findFirst().orElseThrow();
            if(!current.equals(holder.draft)){
                player.sendMessage(ChatColor.YELLOW+"商品が別の管理者によって更新されています。最新内容を確認してください。");
                openEditor(player,current.id());return;
            }
            if(holder.publish){
                var provider=plugin.shopService().billingProvider(current.provider());
                if(provider==null||!provider.isAvailable()||!provider.supportsAmount(current.price()))
                    throw new IllegalArgumentException("選択中の決済方法が利用できないか、価格形式に対応していません");
            }
            ShopCatalogEditor.Draft changed=editor.update(current.id(),holder.publish,current.category(),current.price(),current.provider(),current.quantity(),current.name(),current.description());
            reload(player);player.sendMessage(holder.publish?ChatColor.GREEN+"商品を公開しました":ChatColor.YELLOW+"商品の販売を停止しました");openEditor(player,changed.id());
        }catch(Exception error){player.sendMessage(ChatColor.RED+"公開状態を変更できません: "+safe(error));openList(player,0);}
    }
    private void toggleProvider(Player player,ShopCatalogEditor.Draft draft){
        try{
            ShopCatalogEditor.Draft current=fresh(draft.id());
            String provider=current.provider().equals("vault")?"votingplugin":"vault";
            ShopCatalogEditor.Draft changed=editor.update(current.id(),current.enabled(),current.category(),current.price(),provider,current.quantity(),current.name(),current.description());
            reload(player);openEditor(player,changed.id());
        }catch(Exception error){player.sendMessage(ChatColor.RED+"決済方法を変更できません: "+safe(error));openEditor(player,draft.id());}
    }
    static boolean isAdminActionClick(ClickType clickType){return clickType==ClickType.LEFT;}
    private String formatPrice(ShopCatalogEditor.Draft draft){
        try{return plugin.shopService().formatAmount(draft.provider(),draft.price());}
        catch(RuntimeException unavailable){return draft.price().stripTrailingZeros().toPlainString()+" "+providerLabel(draft.provider())+" (未接続)";}
    }
    private static String providerLabel(String provider){return switch(provider){case "vault"->"Vault経済";case "votingplugin"->"Vote Point";default->provider;};}
    private void reload(Player player){if(!plugin.reloadShopCatalog())throw new IllegalStateException("shop catalog reload failed; previous catalog remains active");
        plugin.getLogger().info("Shop item catalog updated by "+player.getName());}
    private static String safe(Exception error){return error.getMessage()==null?error.getClass().getSimpleName():error.getMessage();}
    private static int slot(int index){return ((index/7)+1)*9+(index%7)+1;}
    private static ItemStack icon(Material material,String name,List<String> lore){ItemStack item=new ItemStack(material);ItemMeta meta=item.getItemMeta();if(meta!=null){meta.setDisplayName(name);meta.setLore(lore);item.setItemMeta(meta);}return item;}
    private static void frame(Inventory inventory){for(int i=0;i<54;i++)if(i/9==0||i/9==5||i%9==0||i%9==8)inventory.setItem(i,icon(Material.GRAY_STAINED_GLASS_PANE," ",List.of()));}
    private static void smallFrame(Inventory inventory){for(int i=0;i<27;i++)if(i/9==0||i/9==2||i%9==0||i%9==8)inventory.setItem(i,icon(Material.GRAY_STAINED_GLASS_PANE," ",List.of()));}

    private abstract static class Holder implements InventoryHolder{Inventory inventory;@Override public Inventory getInventory(){return inventory;}}
    private static final class ListHolder extends Holder{final int page,pages;final Map<Integer,ShopCatalogEditor.Draft> products=new HashMap<>();ListHolder(int page,int pages){this.page=page;this.pages=pages;}}
    private static final class EditHolder extends Holder{final ShopCatalogEditor.Draft draft;EditHolder(ShopCatalogEditor.Draft draft){this.draft=draft;}}
    private static final class PublicationHolder extends Holder{final ShopCatalogEditor.Draft draft;final boolean publish;PublicationHolder(ShopCatalogEditor.Draft draft,boolean publish){this.draft=draft;this.publish=publish;}}
    private static final class ItemReplacementHolder extends Holder{final ShopCatalogEditor.Draft draft;final ItemStack item;final int references;
        ItemReplacementHolder(ShopCatalogEditor.Draft draft,ItemStack item,int references){this.draft=draft;this.item=item.clone();this.references=references;}}
    private enum PromptType{PRICE,CATEGORY,NAME,DESCRIPTION}
    private record Prompt(String productId,PromptType type){}
}

package com.noasaba.subscription.command;

import com.noasaba.subscription.SubscriptionPlugin;
import com.noasaba.subscription.catalog.HomePlanCatalogEditor;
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

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/** Staff GUI for the typed Home and PublicHome subscription plans. */
public final class HomePlanAdminGui implements Listener {
    private static final String PERMISSION = "noasaba.subscription.admin";
    private static final int PAGE_SIZE = 28;
    private final SubscriptionPlugin plugin;
    private final HomePlanCatalogEditor editor;
    private final Map<UUID, Prompt> prompts = new ConcurrentHashMap<>();

    public HomePlanAdminGui(SubscriptionPlugin plugin) {
        this.plugin = plugin;
        this.editor = new HomePlanCatalogEditor(plugin.getDataFolder());
    }

    public void open(Player player) {
        if (!player.hasPermission(PERMISSION)) { player.sendMessage(ChatColor.RED + "管理権限がありません"); return; }
        openList(player, 0);
    }

    private void openList(Player player) { openList(player, 0); }

    private void openList(Player player, int requestedPage) {
        try {
            List<HomePlanCatalogEditor.Draft> plans = editor.drafts();
            int pages = Math.max(1, (plans.size() + PAGE_SIZE - 1) / PAGE_SIZE);
            int page = Math.max(0, Math.min(requestedPage, pages - 1));
            ListHolder holder = new ListHolder(page, pages);
            Inventory inventory = Bukkit.createInventory(holder, 54, "期間付きHomeプラン " + (page + 1) + "/" + pages);
            holder.inventory = inventory;
            frame(inventory);
            int start = page * PAGE_SIZE;
            for (int i = 0; i < PAGE_SIZE && start + i < plans.size(); i++) {
                HomePlanCatalogEditor.Draft plan = plans.get(start + i);
                int slot = contentSlot(i);
                holder.plans.put(slot, plan);
                Material icon = Material.matchMaterial(plan.material());
                inventory.setItem(slot, icon(icon == null ? Material.CHEST : icon,
                        (isPublished(plan) ? ChatColor.GREEN : ChatColor.GRAY + "[非公開] ") + plan.name(),
                List.of(ChatColor.GRAY + "Home合計上限: " + (plan.homeLimit() == 0 ? "付与なし" : plan.homeLimit() + "件"),
                                ChatColor.GRAY + "PublicHome上限: " + plan.publicLimit() + "件",
                                ChatColor.GRAY + "期間: " + plan.days() + "日 · " + priceText(plan),
                                ChatColor.YELLOW + "クリックして編集")));
            }
            inventory.setItem(49, icon(Material.LIME_DYE, ChatColor.GREEN + "Homeプランを追加",
                    List.of(ChatColor.GRAY + "非公開・0ptの下書きを作成します", ChatColor.GRAY + "Home上限は追加枠数ではなく合計数です")));
            inventory.setItem(45, icon(Material.ARROW, ChatColor.GREEN + "ショップ商品へ戻る", List.of()));
            if (page > 0) inventory.setItem(46, icon(Material.ARROW, ChatColor.GREEN + "前のページ", List.of()));
            if (page + 1 < pages) inventory.setItem(53, icon(Material.ARROW, ChatColor.GREEN + "次のページ", List.of()));
            inventory.setItem(4, icon(Material.BOOK, ChatColor.GOLD + "Home枠・PublicHomeの期間契約",
                    List.of(ChatColor.GRAY + "商品編集は既存 products.yml を更新します",
                            ChatColor.GRAY + "例: 通常2枠の人に1枠追加するなら、合計上限3",
                            ChatColor.GRAY + "Homeはアイテムではなく、期間付きの利用枠です",
                            ChatColor.GRAY + "契約中の人へ新条件を勝手に適用しません")));
            player.openInventory(inventory);
        } catch (Exception error) { player.sendMessage(ChatColor.RED + "Homeプランを読み込めません: " + safe(error)); }
    }

    private void openEdit(Player player, HomePlanCatalogEditor.Draft draft) {
        EditHolder holder = new EditHolder(draft);
        Inventory inventory = Bukkit.createInventory(holder, 27, "Homeプラン · " + draft.name());
        holder.inventory = inventory;
        smallFrame(inventory);
        List<String> previewLore = new ArrayList<>();
        previewLore.add(ChatColor.GRAY + "Home合計上限: " + (draft.homeLimit() == 0 ? "付与なし" : draft.homeLimit() + "件"));
        if (draft.homeLimit() > 0) previewLore.add(ChatColor.GRAY + "通常2枠の環境なら、追加枠は " + Math.max(0, draft.homeLimit() - 2) + "件");
        previewLore.add(ChatColor.GRAY + "PublicHome上限: " + draft.publicLimit() + "件");
        previewLore.add(ChatColor.GRAY + "期間: " + draft.days() + "日");
        previewLore.add(ChatColor.GOLD + "価格: " + priceText(draft));
        previewLore.add(ChatColor.GRAY + "ID: " + draft.id());
        ItemStack preview = icon(material(draft.material()), (isPublished(draft) ? ChatColor.GREEN : ChatColor.GRAY) + draft.name(), previewLore);
        inventory.setItem(13, preview);
        inventory.setItem(4, icon(Material.GOLD_INGOT, ChatColor.GOLD + "価格: " + priceText(draft), List.of(ChatColor.GRAY + "クリックして入力")));
        inventory.setItem(10, icon(Material.RED_DYE, ChatColor.RED + "Home合計上限 -1", List.of()));
        inventory.setItem(11, icon(Material.ENDER_CHEST, ChatColor.AQUA + "Home合計: " + (draft.homeLimit() == 0 ? "付与なし" : draft.homeLimit()), List.of(
                ChatColor.GRAY + "既存の基本枠を含む上限数",
                ChatColor.GRAY + "例: 通常2枠で+1枠を売るなら合計3",
                ChatColor.GRAY + "クリックして数値入力")));
        inventory.setItem(12, icon(Material.LIME_DYE, ChatColor.GREEN + "Home合計上限 +1", List.of()));
        inventory.setItem(14, icon(Material.REDSTONE, ChatColor.RED + "PublicHome上限 -1", List.of()));
        inventory.setItem(15, icon(Material.BARREL, ChatColor.AQUA + "PublicHome: " + draft.publicLimit(), List.of(ChatColor.GRAY + "0にすると公開権なし", ChatColor.GRAY + "クリックして数値入力")));
        inventory.setItem(16, icon(Material.EMERALD, ChatColor.GREEN + "PublicHome上限 +1", List.of()));
        inventory.setItem(18, icon(Material.ARROW, ChatColor.GREEN + "プラン一覧へ", List.of()));
        inventory.setItem(19, icon(Material.NAME_TAG, ChatColor.AQUA + "表示名を変更", List.of(ChatColor.GRAY + "クリック後、チャットへ入力")));
        inventory.setItem(20, icon(Material.CLOCK, ChatColor.AQUA + "期間: " + draft.days() + "日", List.of(ChatColor.GRAY + "クリックして日数を入力")));
        inventory.setItem(21, icon(Material.RED_DYE, ChatColor.RED + "期間 -1日", List.of()));
        inventory.setItem(22, icon(Material.LIME_DYE, ChatColor.GREEN + "期間 +1日", List.of()));
        inventory.setItem(23, icon(Material.BOOK, ChatColor.AQUA + "自動更新初期値: " + (draft.autoRenewDefault() ? "ON" : "OFF"),
                List.of(ChatColor.GRAY + "クリックで切替", ChatColor.GRAY + "既存契約の設定は変更しません")));
            inventory.setItem(24, icon(isPublished(draft) ? Material.LIME_CONCRETE : Material.GRAY_CONCRETE,
                isPublished(draft) ? ChatColor.GREEN + "販売中 · クリックで停止"
                        : draft.price() > 0 ? ChatColor.YELLOW + "非公開 · クリックで公開" : ChatColor.GRAY + "価格未設定 · クリックして設定",
                List.of(ChatColor.GRAY + "公開には正の価格が必要",
                        ChatColor.GRAY + "条件の編集は保存後、新規購入に反映されます",
                        ChatColor.GRAY + "停止しても有効中の契約は期限まで継続します")));
        inventory.setItem(25, icon(Material.PAPER, ChatColor.YELLOW + "条件変更の反映範囲", List.of(
                ChatColor.GRAY + "有効中の契約は購入時の権限で期限まで継続",
                ChatColor.GRAY + "新revisionは次回契約に予約した場合だけ適用",
                ChatColor.GRAY + "予約しない場合、旧条件の期限後に失効します",
                ChatColor.GRAY + "変更後、既存契約が自動で新価格を承諾することはありません")));
        player.openInventory(inventory);
    }

    @EventHandler public void click(InventoryClickEvent event) {
        if (!(event.getView().getTopInventory().getHolder() instanceof Holder holder)) return;
        event.setCancelled(true);
        if (!isAdminActionClick(event.getClick())) return;
        if (!(event.getWhoClicked() instanceof Player player) || !player.hasPermission(PERMISSION)) return;
        int slot = event.getRawSlot();
        if (slot < 0 || slot >= holder.inventory.getSize()) return;
        if (holder instanceof ListHolder list) {
            if (slot == 45) { plugin.shopAdminGui().open(player); return; }
            if (slot == 46 && list.page > 0) { openList(player, list.page - 1); return; }
            if (slot == 53 && list.page + 1 < list.pages) { openList(player, list.page + 1); return; }
            if (slot == 49) {
                try { HomePlanCatalogEditor.Draft draft = editor.createDraft(); reload(player); openEdit(player, fresh(draft.id())); }
                catch (Exception error) { player.sendMessage(ChatColor.RED + "下書きを作成できません: " + safe(error)); }
                return;
            }
            HomePlanCatalogEditor.Draft draft = list.plans.get(slot);
            if (draft != null) {
                try { openEdit(player, fresh(draft.id())); }
                catch (Exception error) { player.sendMessage(ChatColor.RED + "プランが更新されています。再読込してください。"); openList(player); }
            }
        } else if (holder instanceof EditHolder edit) {
            HomePlanCatalogEditor.Draft draft = edit.draft;
            switch (slot) {
                case 18 -> openList(player);
                case 4 -> prompt(player, draft, PromptType.PRICE, "Ark価格を0〜100000000の整数で入力してください（0は購入不可）");
                case 10 -> update(player, draft, draft.name(), draft.price(), draft.days(), draft.homeLimit() - 1, draft.publicLimit(), draft.autoRenewDefault(), null);
                case 11 -> prompt(player, draft, PromptType.HOME_LIMIT, "Homeの合計上限を0〜100で入力してください（0はHome枠の付与なし）");
                case 12 -> update(player, draft, draft.name(), draft.price(), draft.days(), draft.homeLimit() + 1, draft.publicLimit(), draft.autoRenewDefault(), null);
                case 14 -> update(player, draft, draft.name(), draft.price(), draft.days(), draft.homeLimit(), draft.publicLimit() - 1, draft.autoRenewDefault(), null);
                case 15 -> prompt(player, draft, PromptType.PUBLIC_LIMIT, "PublicHome上限を0〜100で入力してください（0は権限なし）");
                case 16 -> update(player, draft, draft.name(), draft.price(), draft.days(), draft.homeLimit(), draft.publicLimit() + 1, draft.autoRenewDefault(), null);
                case 19 -> prompt(player, draft, PromptType.NAME, "プラン名を1〜64文字で入力してください");
                case 20 -> prompt(player, draft, PromptType.DAYS, "契約期間を1〜3650日の整数で入力してください");
                case 21 -> update(player, draft, draft.name(), draft.price(), draft.days() - 1, draft.homeLimit(), draft.publicLimit(), draft.autoRenewDefault(), null);
                case 22 -> update(player, draft, draft.name(), draft.price(), draft.days() + 1, draft.homeLimit(), draft.publicLimit(), draft.autoRenewDefault(), null);
                case 23 -> update(player, draft, draft.name(), draft.price(), draft.days(), draft.homeLimit(), draft.publicLimit(), !draft.autoRenewDefault(), null);
                case 24 -> {
                    if (!isPublished(draft) && draft.price() == 0) {
                        prompt(player, draft, PromptType.PRICE, "公開Ark価格を1〜100000000の整数で入力してください（cancelで中止）");
                        return;
                    }
                    openToggleConfirm(player, draft, !isPublished(draft));
                }
            }
        } else if (holder instanceof ToggleHolder toggle) {
            if (slot == 11) openEdit(player, toggle.draft);
            if (slot == 15) applyToggle(player, toggle);
        }
    }

    private void openToggleConfirm(Player player, HomePlanCatalogEditor.Draft draft, boolean publish) {
        ToggleHolder holder = new ToggleHolder(draft, publish);
        Inventory inventory = Bukkit.createInventory(holder, 27, publish ? "Homeプラン公開の確認" : "販売停止の確認");
        holder.inventory = inventory; smallFrame(inventory);
        List<String> details = new ArrayList<>();
        details.add(ChatColor.GRAY + "Home合計上限: " + (draft.homeLimit() == 0 ? "付与なし" : draft.homeLimit() + "件"));
        details.add(ChatColor.GRAY + "PublicHome上限: " + draft.publicLimit() + "件");
        details.add(ChatColor.GOLD + "価格: " + priceText(draft) + " / " + draft.days() + "日");
        details.add(" ");
        if (publish) {
            details.add(ChatColor.YELLOW + "このプランが購入者向けHome一覧に表示されます。");
            details.add(ChatColor.GRAY + "基本枠を含む合計上限として販売します。");
        } else {
            details.add(ChatColor.YELLOW + "新規購入と次回更新を停止します。");
            details.add(ChatColor.GRAY + "現在の契約と特典は保存済み期限まで有効です。");
        }
        inventory.setItem(13, icon(publish ? material(draft.material()) : Material.BARRIER,
                (publish ? ChatColor.GREEN + "公開内容を確認" : ChatColor.RED + "販売停止を確認") + ChatColor.WHITE + " · " + draft.name(), details));
        inventory.setItem(11, icon(Material.ARROW, ChatColor.GREEN + "戻る", List.of()));
        inventory.setItem(15, icon(publish ? Material.LIME_CONCRETE : Material.RED_CONCRETE,
                publish ? ChatColor.GREEN + "この内容で公開" : ChatColor.RED + "販売停止する", List.of()));
        player.openInventory(inventory);
    }

    private void applyToggle(Player player, ToggleHolder toggle) {
        try {
            HomePlanCatalogEditor.Draft current = fresh(toggle.draft.id());
            if (!current.equals(toggle.draft)) {
                player.sendMessage(ChatColor.YELLOW + "別の管理者がこのプランを更新しました。最新内容を確認してください。");
                openEdit(player, current);
                return;
            }
            HomePlanCatalogEditor.Draft changed = editor.update(current, toggle.publish,
                    current.name(), current.price(), current.days(), current.homeLimit(), current.publicLimit(),
                    current.autoRenewAllowed(), current.autoRenewDefault());
            reload(player);
            player.sendMessage(toggle.publish ? ChatColor.GREEN + "Homeプランを公開しました。"
                    : ChatColor.YELLOW + "Homeプランの販売を停止しました。");
            openEdit(player, fresh(changed.id()));
        } catch (Exception error) {
            player.sendMessage(ChatColor.RED + "状態を変更できません: " + safe(error));
            openList(player);
        }
    }

    private void prompt(Player player, HomePlanCatalogEditor.Draft draft, PromptType type, String text) {
        Prompt prompt = new Prompt(draft, type);
        prompts.put(player.getUniqueId(), prompt);
        player.closeInventory();
        player.sendMessage(ChatColor.YELLOW + text + ChatColor.GRAY + "（キャンセル: cancel）");
        UUID playerId = player.getUniqueId();
        Bukkit.getScheduler().runTaskLater(plugin, () -> {
            if (!prompts.remove(playerId, prompt)) return;
            Player online = Bukkit.getPlayer(playerId);
            if (online != null && online.isOnline() && online.hasPermission(PERMISSION)) {
                online.sendMessage(ChatColor.GRAY + "入力時間が終了しました。編集画面に戻ります。");
                reopenPlan(online, prompt.draft.id());
            }
        }, 20L * 120);
    }

    @EventHandler public void chat(AsyncPlayerChatEvent event) {
        Prompt prompt = prompts.remove(event.getPlayer().getUniqueId());
        if (prompt == null) return;
        event.setCancelled(true);
        String input = event.getMessage();
        Bukkit.getScheduler().runTask(plugin, () -> applyPrompt(event.getPlayer(), prompt, input));
    }

    private void applyPrompt(Player player, Prompt prompt, String input) {
        if (!player.hasPermission(PERMISSION)) { player.sendMessage(ChatColor.RED + "管理権限がないため変更を保存できません"); return; }
        if (input.equalsIgnoreCase("cancel")) {
            player.sendMessage(ChatColor.GRAY + "変更をキャンセルしました");
            reopenPlan(player, prompt.draft.id());
            return;
        }
        try {
            HomePlanCatalogEditor.Draft fresh = fresh(prompt.draft.id());
            String name = fresh.name(); int price = fresh.price(), days = fresh.days(), homes = fresh.homeLimit(), publics = fresh.publicLimit();
            switch (prompt.type) {
                case NAME -> name = input.strip();
                case PRICE -> price = Integer.parseInt(input.strip());
                case DAYS -> days = Integer.parseInt(input.strip());
                case HOME_LIMIT -> homes = Integer.parseInt(input.strip());
                case PUBLIC_LIMIT -> publics = Integer.parseInt(input.strip());
            }
            Boolean enabled = prompt.type == PromptType.PRICE && fresh.price() == 0 && price > 0 ? false : null;
            update(player, fresh, name, price, days, homes, publics, fresh.autoRenewDefault(), enabled);
        } catch (Exception error) {
            player.sendMessage(ChatColor.RED + "変更を保存できません: " + safe(error));
            reopenPlan(player, prompt.draft.id());
        }
    }

    private void update(Player player, HomePlanCatalogEditor.Draft draft, String name, int price, int days,
                        int homes, int publics, boolean autoDefault, Boolean enabled) {
        try {
            boolean nextEnabled = enabled == null ? draft.enabled() : enabled;
            if (price == 0) nextEnabled = false;
            HomePlanCatalogEditor.Draft changed = editor.update(draft, nextEnabled,
                    name, price, days, homes, publics, draft.autoRenewAllowed(), autoDefault);
            reload(player);
            openEdit(player, fresh(changed.id()));
        } catch (Exception error) {
            player.sendMessage(ChatColor.RED + "変更を保存できません: " + safe(error));
            reopenPlan(player, draft.id());
        }
    }

    private void reopenPlan(Player player, String id) {
        try { openEdit(player, fresh(id)); }
        catch (Exception error) { player.sendMessage(ChatColor.RED + "プラン編集画面を開けません: " + safe(error)); openList(player); }
    }

    private HomePlanCatalogEditor.Draft fresh(String id) throws Exception {
        return editor.drafts().stream().filter(draft -> draft.id().equals(id)).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("プランが見つかりません: " + id));
    }

    static boolean isPublished(HomePlanCatalogEditor.Draft draft) {
        return draft.enabled() && draft.price() > 0;
    }

    private String priceText(HomePlanCatalogEditor.Draft draft) {
        try { return plugin.billingAmount(draft.billingProvider(), draft.price()); }
        catch (RuntimeException unavailable) { return draft.price() + " " + draft.billingProvider(); }
    }

    static boolean isAdminActionClick(ClickType clickType) { return clickType == ClickType.LEFT; }

    private void reload(Player player) {
        if (!plugin.reloadPluginConfig()) throw new IllegalStateException("products.ymlを再読込できません。前のカタログを維持しました。");
        plugin.getLogger().info("Home plan catalog updated by " + player.getName());
    }

    @EventHandler public void drag(InventoryDragEvent event) { if (event.getView().getTopInventory().getHolder() instanceof Holder) event.setCancelled(true); }
    @EventHandler public void quit(PlayerQuitEvent event) { prompts.remove(event.getPlayer().getUniqueId()); }

    private static int contentSlot(int i) { return ((i / 7) + 1) * 9 + (i % 7) + 1; }
    private static Material material(String name) { Material material = Material.matchMaterial(name); return material == null ? Material.CHEST : material; }
    private static ItemStack icon(Material material, String name, List<String> lore) {
        ItemStack item = new ItemStack(material); ItemMeta meta = item.getItemMeta();
        if (meta != null) { meta.setDisplayName(name); meta.setLore(lore); item.setItemMeta(meta); }
        return item;
    }
    private static void frame(Inventory inventory) { for (int i = 0; i < 54; i++) if (i / 9 == 0 || i / 9 == 5 || i % 9 == 0 || i % 9 == 8) inventory.setItem(i, icon(Material.GRAY_STAINED_GLASS_PANE, " ", List.of())); }
    private static void smallFrame(Inventory inventory) { for (int i = 0; i < 27; i++) if (i / 9 == 0 || i / 9 == 2 || i % 9 == 0 || i % 9 == 8) inventory.setItem(i, icon(Material.GRAY_STAINED_GLASS_PANE, " ", List.of())); }
    private static String safe(Exception error) { return error.getMessage() == null ? error.getClass().getSimpleName() : error.getMessage(); }

    private abstract static class Holder implements InventoryHolder { Inventory inventory; @Override public Inventory getInventory() { return inventory; } }
    private static final class ListHolder extends Holder { final Map<Integer, HomePlanCatalogEditor.Draft> plans = new java.util.HashMap<>(); final int page, pages; ListHolder(int page, int pages) { this.page = page; this.pages = pages; } }
    private static final class EditHolder extends Holder { final HomePlanCatalogEditor.Draft draft; EditHolder(HomePlanCatalogEditor.Draft draft) { this.draft = draft; } }
    private static final class ToggleHolder extends Holder { final HomePlanCatalogEditor.Draft draft; final boolean publish; ToggleHolder(HomePlanCatalogEditor.Draft draft, boolean publish) { this.draft = draft; this.publish = publish; } }
    private enum PromptType { NAME, PRICE, DAYS, HOME_LIMIT, PUBLIC_LIMIT }
    private record Prompt(HomePlanCatalogEditor.Draft draft, PromptType type) {}
}

package com.noasaba.subscription.command;

import com.noasaba.subscription.SubscriptionPlugin;
import com.noasaba.subscription.catalog.EntitlementDefinition;
import com.noasaba.subscription.catalog.ProductDefinition;
import com.noasaba.subscription.domain.Subscription;
import com.noasaba.subscription.domain.SubscriptionStatus;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

/** Catalog-driven shop. The holder carries trusted menu state; titles and lore are presentation only. */
public final class SubscriptionGui implements Listener {
    private static final int PAGE_SIZE = 21;
    private static final int PAGE_SIZE_SLOTS = 54;
    private static final int CONFIRM_SIZE = 27;
    private static final ChatColor GOLD = ChatColor.GOLD;
    private static final ChatColor GRAY = ChatColor.GRAY;
    private static final ChatColor GREEN = ChatColor.GREEN;
    private final SubscriptionPlugin plugin;
    private final Set<UUID> checkingOut = ConcurrentHashMap.newKeySet();
    private final Set<UUID> enteredFromShop = ConcurrentHashMap.newKeySet();
    private final Set<UUID> homePlansFromShop = ConcurrentHashMap.newKeySet();

    public SubscriptionGui(SubscriptionPlugin plugin) {
        this.plugin = plugin;
    }

    public void open(Player player) {
        enteredFromShop.remove(player.getUniqueId());
        homePlansFromShop.remove(player.getUniqueId());
        open(player, 0);
    }

    public void openFromShop(Player player) {
        enteredFromShop.add(player.getUniqueId());
        homePlansFromShop.add(player.getUniqueId());
        open(player, 0);
    }

    private void open(Player player, int requestedPage) {
        boolean homePlansOnly = homePlansFromShop.contains(player.getUniqueId());
        List<ProductDefinition> products = visibleProducts(plugin.service().catalog().orderedEnabled(), homePlansOnly);
        int pageCount = Math.max(1, (products.size() + PAGE_SIZE - 1) / PAGE_SIZE);
        int page = Math.max(0, Math.min(requestedPage, pageCount - 1));
        PageHolder holder = new PageHolder(page, pageCount, homePlansOnly);
        Inventory inventory = Bukkit.createInventory(holder, PAGE_SIZE_SLOTS,
                (homePlansOnly ? "Home枠を購入  " : "サブスクリプション  ") + (page + 1) + "/" + pageCount);
        holder.inventory = inventory;
        decorate(inventory, PAGE_SIZE_SLOTS);
        renderProducts(inventory, holder, products, List.of(), false);
        String pageProvider = singleProvider(products);
        put(inventory, 4, Material.GOLD_INGOT, GOLD + "支払い通貨: Ark", List.of(GRAY + "価格と残高は購入確認画面に表示します"));
        put(inventory, 49, Material.BOOK, GOLD + "契約状況", List.of(GRAY + "現在の契約と期限をチャットに表示"));
        put(inventory, 50, Material.PAPER, GOLD + "使い方", homePlansOnly ? List.of(
                GRAY + "Home上限は基本枠を含む合計数です",
                GRAY + "例: 基本2枠で合計3枠なら、増えるのは1枠",
                GRAY + "PublicHome上限は別に表示されます",
                GRAY + "商品を選ぶと期間・価格・特典を確認できます") : List.of(
                GRAY + "1. 商品をクリックして条件を確認",
                GRAY + "2. 価格と購入後のArk残高を確認",
                GRAY + "3. Arkの請求額を確認して「購入する」",
                GRAY + "予約商品は現在の期限後に切り替わります"));
        if (homePlansOnly) put(inventory, 47, Material.ARROW, GREEN + "現物商品を見る", List.of(GRAY + "一度だけ買えるアイテムを表示します"));
        if (page > 0) put(inventory, 45, Material.ARROW, GREEN + "前のページ", List.of(GRAY + "商品一覧へ戻る"));
        if (page + 1 < pageCount) put(inventory, 53, Material.ARROW, GREEN + "次のページ", List.of(GRAY + "商品を表示"));
        player.openInventory(inventory);

        plugin.service().getSubscriptions(player.getUniqueId()).whenComplete((subscriptions, error) ->
                Bukkit.getScheduler().runTask(plugin, () -> {
                    if (!isViewing(player, holder)) return;
                    holder.subscriptionsLoaded = error == null;
                    holder.subscriptions = error == null ? subscriptions : List.of();
                    holder.inventory.setItem(49, statusItem(error == null));
                    renderProducts(holder.inventory, holder, products, holder.subscriptions, holder.subscriptionsLoaded);
                }));
        if (pageProvider != null) plugin.billingBalance(player.getUniqueId(), pageProvider).whenComplete((balance, error) ->
                Bukkit.getScheduler().runTask(plugin, () -> {
                    if (!isViewing(player, holder)) return;
                    holder.inventory.setItem(4, balanceItem(pageProvider, balance, error));
                }));
    }

    private void renderProducts(Inventory inventory, PageHolder holder, List<ProductDefinition> products,
                                List<Subscription> subscriptions, boolean subscriptionsLoaded) {
        holder.productSlots.clear();
        int start = holder.page * PAGE_SIZE;
        if (products.isEmpty()) {
            inventory.setItem(22, item(Material.BARRIER,
                    holder.homePlansOnly ? ChatColor.YELLOW + "Homeプランはありません" : ChatColor.YELLOW + "販売中の商品はありません",
                    List.of(GRAY + "管理者が商品と価格を設定すると表示されます")));
        }
        for (int index = 0; index < PAGE_SIZE && start + index < products.size(); index++) {
            ProductDefinition product = products.get(start + index);
            int slot = productSlot(index);
            holder.productSlots.put(slot, product);
            inventory.setItem(slot, productItem(product, subscriptions, subscriptionsLoaded));
        }
    }

    private void openContracts(Player player) {
        ContractHolder holder = new ContractHolder();
        Inventory inventory = Bukkit.createInventory(holder, PAGE_SIZE_SLOTS, "契約状況・更新設定");
        holder.inventory = inventory;
        decorate(inventory, PAGE_SIZE_SLOTS);
        put(inventory, 4, Material.GOLD_INGOT, GOLD + "契約状況", List.of(GRAY + "通貨残高は購入時に商品ごとに表示します"));
        String returnLabel = homePlansFromShop.contains(player.getUniqueId()) ? "Homeプランへ戻る"
                : enteredFromShop.contains(player.getUniqueId()) ? "現物商品へ戻る" : "契約商品へ戻る";
        put(inventory, 49, Material.ARROW, GREEN + returnLabel, List.of(GRAY + "商品を探す"));
        player.openInventory(inventory);

        plugin.service().getSubscriptions(player.getUniqueId()).whenComplete((subscriptions, error) ->
                Bukkit.getScheduler().runTask(plugin, () -> {
                    if (!isViewing(player, holder)) return;
                    holder.loaded = error == null;
                    holder.subscriptions = error == null ? subscriptions.stream()
                            .sorted(Comparator.comparing(Subscription::groupId)).toList() : List.of();
                    if (error != null) {
                        put(inventory, 22, Material.BARRIER, ChatColor.RED + "契約情報を取得できません", List.of(GRAY + "時間をおいて再度お試しください"));
                    } else if (holder.subscriptions.isEmpty()) {
                        put(inventory, 22, Material.BOOK, GOLD + "契約はありません", List.of(GRAY + "ショップから商品を選べます"));
                    } else {
                        renderContracts(inventory, holder);
                    }
                }));
    }

    private void renderContracts(Inventory inventory, ContractHolder holder) {
        holder.contractSlots.clear();
        int pageCount = Math.max(1, (holder.subscriptions.size() + PAGE_SIZE - 1) / PAGE_SIZE);
        holder.page = Math.min(holder.page, pageCount - 1);
        for (int index = 0; index < PAGE_SIZE; index++) {
            int rowIndex = holder.page * PAGE_SIZE + index;
            if (rowIndex >= holder.subscriptions.size()) break;
            int slot = productSlot(index);
            Subscription subscription = holder.subscriptions.get(rowIndex);
            holder.contractSlots.put(slot, subscription);
            inventory.setItem(slot, contractItem(subscription));
        }
        if (holder.page > 0) put(inventory, 45, Material.ARROW, GREEN + "前のページ", List.of(GRAY + "契約を表示"));
        else inventory.setItem(45, item(Material.GRAY_STAINED_GLASS_PANE, " ", List.of()));
        put(inventory, 49, Material.ARROW, GREEN + "ショップへ戻る", List.of(GRAY + "商品を探す"));
        if (holder.page + 1 < pageCount) put(inventory, 53, Material.ARROW, GREEN + "次のページ", List.of(GRAY + "契約を表示"));
        else inventory.setItem(53, item(Material.GRAY_STAINED_GLASS_PANE, " ", List.of()));
        inventory.setItem(4, item(Material.PAPER, GOLD + "契約一覧  " + (holder.page + 1) + "/" + pageCount,
                List.of(GRAY + "各契約を選ぶと更新設定を確認できます")));
    }

    private ItemStack contractItem(Subscription subscription) {
        ProductDefinition product = plugin.service().catalog().products().get(subscription.productId());
        String title = product == null ? "販売終了した商品" : product.displayName();
        boolean active = subscription.activeAt(System.currentTimeMillis());
        List<String> lore = new ArrayList<>();
        lore.add((active ? GREEN : GRAY) + "状態: " + (active ? "利用中" : statusLabel(subscription.status())));
        lore.add(GOLD + "期限  " + ChatColor.WHITE + expiryDate(subscription.periodEnd()));
        if (active) lore.add(GOLD + "残り  " + ChatColor.WHITE + formatRemaining(subscription.periodEnd()));
        lore.add(GOLD + "自動更新  " + ChatColor.WHITE + (subscription.autoRenew() ? "ON" : "OFF"));
        if (subscription.nextProductId() != null) {
            lore.add(ChatColor.YELLOW + "次回予定: " + displayName(subscription.nextProductId()));
            if (subscription.nextPrice() != null)
                lore.add(GRAY + "次回価格: " + plugin.billingAmount(subscription.billingProvider(), subscription.nextPrice()));
        }
        if (active && (subscription.autoRenew() || (product != null && product.autoRenewAllowed()))) {
            lore.add(" ");
            lore.add(GREEN + "クリックして更新設定を変更");
        } else if (active) {
            lore.add(" ");
            lore.add(GRAY + "この商品は自動更新できません");
        }
        Material icon = product == null ? Material.PAPER : material(product.material());
        return item(icon, title, lore);
    }

    private void openRenewalSettings(Player player, Subscription subscription) {
        ProductDefinition product = plugin.service().catalog().products().get(subscription.productId());
        RenewalHolder holder = new RenewalHolder(subscription, product, !subscription.autoRenew());
        Inventory inventory = Bukkit.createInventory(holder, CONFIRM_SIZE, "自動更新の設定");
        holder.inventory = inventory;
        decorate(inventory, CONFIRM_SIZE);
        player.openInventory(inventory);

        String productName = product == null ? "販売終了した商品" : product.displayName();
        List<String> lore = new ArrayList<>();
        lore.add(GOLD + "現在の設定  " + ChatColor.WHITE + (subscription.autoRenew() ? "ON" : "OFF"));
        lore.add(GOLD + "契約期限  " + ChatColor.WHITE + expiryDate(subscription.periodEnd()));
        if (holder.enabled) {
            if (product == null || !product.autoRenewAllowed()) {
                lore.add(ChatColor.RED + "この商品では自動更新を有効にできません");
            } else {
                lore.add(GOLD + "次回請求  " + ChatColor.WHITE + price(product));
                lore.add(GRAY + "請求は現在の契約期限に行われます");
                lore.add(GRAY + "設定後すぐに料金は請求されません");
            }
        } else {
            lore.add(GRAY + "期限までは特典を利用できます");
            lore.add(GRAY + "次の請求を行わずに契約を終了します");
        }
        inventory.setItem(13, item(product == null ? Material.PAPER : material(product.material()), productName, lore));
        put(inventory, 11, Material.ARROW, GREEN + "契約一覧へ戻る", List.of(GRAY + "設定を変更せず戻ります"));

        boolean canEnable = !holder.enabled || (product != null && product.autoRenewAllowed());
        if (!canEnable) {
            put(inventory, 15, Material.BARRIER, ChatColor.RED + "自動更新できません", List.of(GRAY + "商品が販売終了または更新不可です"));
        } else {
            put(inventory, 15, holder.enabled ? Material.LIME_CONCRETE : Material.RED_CONCRETE,
                    holder.enabled ? GREEN + "自動更新をONにする" : ChatColor.RED + "自動更新をOFFにする",
                    List.of(GRAY + (holder.enabled ? "期限時に次の期間の料金を請求します" : "期限後の請求を停止します"),
                            GRAY + "クリックして設定を確定"));
        }
    }

    private void handleRenewalClick(Player player, RenewalHolder holder, int slot) {
        if (slot == 11) {
            openContracts(player);
            return;
        }
        if (slot != 15 || (holder.enabled && (holder.product == null || !holder.product.autoRenewAllowed()))) return;
        if (!checkingOut.add(player.getUniqueId())) return;
        put(holder.inventory, 15, Material.CLOCK, GOLD + "設定を保存中…", List.of(GRAY + "しばらくお待ちください"));
        plugin.service().setAutoRenew(player.getUniqueId(), holder.subscription.groupId(), holder.enabled)
                .whenComplete((message, error) -> Bukkit.getScheduler().runTask(plugin, () -> {
                    checkingOut.remove(player.getUniqueId());
                    if (!player.isOnline()) return;
                    player.sendMessage(error == null ? message : ChatColor.RED + "自動更新設定を保存できませんでした。");
                    openContracts(player);
                }));
    }

    private static String statusLabel(SubscriptionStatus status) {
        return switch (status) {
            case ACTIVE -> "利用中";
            case RENEWAL_PENDING, PAID_PENDING_ENTITLEMENT -> "特典反映待ち";
            case EXPIRED -> "期限切れ";
            case MANUAL_REVIEW -> "管理者確認中";
        };
    }

    private static String expiryDate(long timestamp) {
        return DateTimeFormatter.ofPattern("yyyy/MM/dd HH:mm")
                .withZone(ZoneId.systemDefault()).format(Instant.ofEpochMilli(timestamp));
    }

    private ItemStack productItem(ProductDefinition product, List<Subscription> subscriptions, boolean loaded) {
        List<String> lore = new ArrayList<>();
        for (String description : product.description()) lore.add(GRAY + description);
        if (!lore.isEmpty()) lore.add(" ");
        if (product.groupId().equals("homes")) lore.addAll(entitlementLines(product.entitlements()));
        lore.add(GOLD + "期間  " + ChatColor.WHITE + formatPeriod(product.periodMillis()));
        lore.add(GOLD + "支払い  " + ChatColor.WHITE + plugin.billingCurrencyName(product.billingProvider()));
        lore.add(GOLD + "価格  " + ChatColor.WHITE + price(product));
        lore.add(GOLD + "自動更新の初期設定  " + ChatColor.WHITE
                + (product.autoRenewAllowed() ? (product.autoRenewDefault() ? "ON" : "OFF") : "利用不可"));

        if (!loaded) {
            lore.add(GRAY + "契約状態を読み込み中…");
        } else {
            Optional<Subscription> current = activeSubscription(subscriptions, product.groupId());
            if (current.isPresent()) {
                Subscription subscription = current.get();
                if (subscription.productId().equals(product.id())
                        && subscription.productRevision().equals(product.revision())) {
                    lore.add(GREEN + "● 契約中  残り " + formatRemaining(subscription.periodEnd()));
                } else if (product.id().equals(subscription.nextProductId())
                        && product.revision().equals(subscription.nextProductRevision())) {
                    lore.add(ChatColor.YELLOW + "● 次回契約として予約済み");
                    lore.add(GRAY + "現在: " + displayName(subscription.productId()));
                } else {
                    String currentName = displayName(subscription.productId());
                    lore.add(ChatColor.YELLOW + "● 現在: " + currentName);
                    lore.add(GRAY + "次回の契約として予約できます");
                }
            } else {
                lore.add(GRAY + "未契約");
            }
        }
        lore.add(" ");
        if (product.purchasable()) lore.add(GREEN + "クリックして内容を確認");
        else lore.add(ChatColor.RED + "現在購入できません");
        return item(material(product.material()), product.displayName(), lore);
    }

    private void openConfirm(Player player, ProductDefinition product, int returnPage) {
        ConfirmHolder holder = new ConfirmHolder(product, returnPage);
        Inventory inventory = Bukkit.createInventory(holder, CONFIRM_SIZE, "購入内容の確認");
        holder.inventory = inventory;
        decorate(inventory, CONFIRM_SIZE);
        player.openInventory(inventory);
        renderConfirmation(inventory, holder, null, false, null, false);

        CompletableFuture<Optional<Subscription>> current = plugin.service().get(player.getUniqueId(), product.groupId());
        current.whenComplete((subscription, error) -> Bukkit.getScheduler().runTask(plugin, () -> {
            if (!isViewing(player, holder)) return;
            holder.subscriptionLoaded = error == null;
            holder.subscription = error == null ? subscription.orElse(null) : null;
            renderConfirmation(inventory, holder, holder.balance, holder.balanceLoaded,
                    holder.subscription, holder.subscriptionLoaded);
        }));
        plugin.billingBalance(player.getUniqueId(), product.billingProvider()).whenComplete((balance, error) -> Bukkit.getScheduler().runTask(plugin, () -> {
            if (!isViewing(player, holder)) return;
            holder.balanceLoaded = true;
            holder.balance = error == null ? balance : null;
            renderConfirmation(inventory, holder, holder.balance, true,
                    holder.subscription, holder.subscriptionLoaded);
        }));
    }

    private void renderConfirmation(Inventory inventory, ConfirmHolder holder, Integer balance,
                                    boolean balanceLoaded, Subscription subscription, boolean subscriptionLoaded) {
        ProductDefinition product = holder.product;
        List<String> productLore = new ArrayList<>();
        for (String description : product.description()) productLore.add(GRAY + description);
        if (!productLore.isEmpty()) productLore.add(" ");
        productLore.add(GOLD + "特典");
        productLore.addAll(entitlementLines(product.entitlements()));
        inventory.setItem(13, item(material(product.material()), product.displayName(), productLore));

        inventory.setItem(4, balanceLoaded
                ? balanceItem(product.billingProvider(), balance, balance == null ? new IllegalStateException("unavailable") : null)
                : item(Material.GOLD_INGOT, GOLD + plugin.billingCurrencyName(product.billingProvider()), List.of(GRAY + "残高を確認しています…")));

        List<String> termLore = new ArrayList<>();
        termLore.add(GOLD + "契約期間  " + ChatColor.WHITE + formatPeriod(product.periodMillis()));
        termLore.add(GOLD + "初回価格  " + ChatColor.WHITE + price(product));
        termLore.add(GRAY + "購入を確定するとArkを一度支払います");
        termLore.add(GOLD + "自動更新の初期設定  " + ChatColor.WHITE
                + (product.autoRenewAllowed() ? (product.autoRenewDefault() ? "ON" : "OFF") : "利用不可"));
        termLore.add(product.autoRenewAllowed()
                ? (product.autoRenewDefault() ? GRAY + "更新時に同じ商品価格を請求します" : GRAY + "初期状態では期限後に契約終了します")
                : GRAY + "この商品は自動更新されません");
        inventory.setItem(16, item(Material.CLOCK, GOLD + "契約条件", termLore));

        List<String> currentLore = new ArrayList<>();
        if (!subscriptionLoaded) {
            currentLore.add(GRAY + "契約状態を確認しています…");
        } else if (subscription == null || !subscription.activeAt(System.currentTimeMillis())) {
            currentLore.add(GRAY + "このグループの有効な契約はありません");
        } else {
            currentLore.add(GOLD + "現在の契約  " + ChatColor.WHITE + displayName(subscription.productId()));
            currentLore.add(GOLD + "期限  " + ChatColor.WHITE + formatRemaining(subscription.periodEnd()) + "後");
            currentLore.add(GOLD + "自動更新  " + ChatColor.WHITE + (subscription.autoRenew() ? "有効" : "無効"));
        }
        inventory.setItem(10, item(Material.BOOK, GOLD + "現在の契約", currentLore));

        put(inventory, 11, Material.ARROW, GREEN + "商品一覧へ戻る", List.of(GRAY + "購入せずに戻ります"));
        inventory.setItem(15, checkoutItem(holder, balance, balanceLoaded, subscription, subscriptionLoaded));
    }

    private ItemStack checkoutItem(ConfirmHolder holder, Integer balance, boolean balanceLoaded,
                                   Subscription subscription, boolean subscriptionLoaded) {
        ProductDefinition product = holder.product;
        if (!product.purchasable())
            return item(Material.BARRIER, ChatColor.RED + "販売停止中", List.of(GRAY + "この商品は現在購入できません"));
        if (!subscriptionLoaded)
            return item(Material.GRAY_DYE, GRAY + "確認中…", List.of(GRAY + "契約状態を読み込んでいます"));
        if (subscription != null && (subscription.status() == SubscriptionStatus.PAID_PENDING_ENTITLEMENT
                || subscription.status() == SubscriptionStatus.RENEWAL_PENDING
                || subscription.status() == SubscriptionStatus.MANUAL_REVIEW)) {
            return item(Material.BARRIER, ChatColor.RED + "契約処理の確認中", List.of(
                    GRAY + "二重請求を防ぐため購入操作を停止しています",
                    GRAY + "管理者へお問い合わせください"));
        }
        if (subscription != null && subscription.activeAt(System.currentTimeMillis())) {
            if (subscription.productId().equals(product.id())
                    && subscription.productRevision().equals(product.revision())) {
                return item(Material.LIME_STAINED_GLASS_PANE, GREEN + "契約中", List.of(GRAY + "この商品はすでに有効です"));
            }
            if (product.id().equals(subscription.nextProductId())
                    && product.revision().equals(subscription.nextProductRevision())) {
                return item(Material.YELLOW_STAINED_GLASS_PANE, ChatColor.YELLOW + "次回契約に予約済み", List.of(
                    GRAY + "現在の契約期限後に切り替わります", GRAY + "今は請求されません"));
            }
            return item(Material.YELLOW_CONCRETE, ChatColor.YELLOW + "次回契約に予約", List.of(
                    GRAY + "現在の契約期限後に切り替わります", GRAY + "今は請求されません",
                    GOLD + "次回価格  " + ChatColor.WHITE + price(product), GRAY + "クリックして予約"));
        }
        if (!balanceLoaded)
            return item(Material.GRAY_DYE, GRAY + "残高確認中…", List.of(GRAY + plugin.billingCurrencyName(product.billingProvider()) + "の取得後に購入できます"));
        if (balance == null)
            return item(Material.BARRIER, ChatColor.RED + "決済を確認できません", List.of(GRAY + plugin.billingCurrencyName(product.billingProvider()) + "を取得できませんでした"));
        if (balance < product.price())
            return item(Material.RED_STAINED_GLASS_PANE, ChatColor.RED + "Ark不足", List.of(
                    GOLD + "必要  " + ChatColor.WHITE + price(product),
                    GOLD + "残高  " + ChatColor.WHITE + plugin.billingAmount(product.billingProvider(), balance),
                    GRAY + "残高を追加してからお試しください"));
        return item(Material.LIME_CONCRETE, GREEN + "購入する", List.of(
                GOLD + "今回の請求  " + ChatColor.WHITE + price(product),
                GOLD + "購入後の残高  " + ChatColor.WHITE + plugin.billingAmount(product.billingProvider(), balance - product.price()),
                GRAY + "クリックで購入を確定します。自動更新は初期OFFです"));
    }

    @EventHandler
    public void click(InventoryClickEvent event) {
        if (!(event.getView().getTopInventory().getHolder() instanceof MenuHolder holder)) return;
        event.setCancelled(true);
        if (!(event.getWhoClicked() instanceof Player player) || event.getRawSlot() >= holder.inventory.getSize()) return;
        if (checkingOut.contains(player.getUniqueId())) {
            player.sendMessage(ChatColor.YELLOW + "処理中です。完了するまでお待ちください。");
            return;
        }
        if (holder instanceof PageHolder page) handlePageClick(player, page, event.getRawSlot());
        else if (holder instanceof ContractHolder contracts) handleContractClick(player, contracts, event.getRawSlot());
        else if (holder instanceof ConfirmHolder confirm) handleConfirmClick(player, confirm, event.getRawSlot());
        else if (holder instanceof RenewalHolder renewal) handleRenewalClick(player, renewal, event.getRawSlot());
    }

    @EventHandler public void quit(PlayerQuitEvent event){enteredFromShop.remove(event.getPlayer().getUniqueId());homePlansFromShop.remove(event.getPlayer().getUniqueId());checkingOut.remove(event.getPlayer().getUniqueId());}

    private void handleContractClick(Player player, ContractHolder holder, int slot) {
        if (slot == 49) {
            if (homePlansFromShop.contains(player.getUniqueId())) open(player, 0);
            else if(enteredFromShop.remove(player.getUniqueId()))plugin.shopGui().openItems(player);
            else open(player);
            return;
        }
        int pageCount = Math.max(1, (holder.subscriptions.size() + PAGE_SIZE - 1) / PAGE_SIZE);
        if (slot == 45 && holder.page > 0) {
            holder.page--;
            renderContracts(holder.inventory, holder);
            return;
        }
        if (slot == 53 && holder.page + 1 < pageCount) {
            holder.page++;
            renderContracts(holder.inventory, holder);
            return;
        }
        Subscription subscription = holder.contractSlots.get(slot);
        if (subscription == null) return;
        if (!subscription.activeAt(System.currentTimeMillis())) {
            player.sendMessage(ChatColor.GRAY + "この契約は期限切れまたは処理中のため、設定を変更できません。");
            return;
        }
        openRenewalSettings(player, subscription);
    }

    private void handlePageClick(Player player, PageHolder holder, int slot) {
        if (slot == 47 && homePlansFromShop.remove(player.getUniqueId())) {
            enteredFromShop.remove(player.getUniqueId());
            plugin.shopGui().openItems(player);
            return;
        }
        if(slot==47&&enteredFromShop.remove(player.getUniqueId())){plugin.shopGui().openItems(player);return;}
        if (slot == 45 && holder.page > 0) {
            open(player, holder.page - 1);
            return;
        }
        if (slot == 53 && holder.page + 1 < holder.pageCount) {
            open(player, holder.page + 1);
            return;
        }
        if (slot == 49) {
            openContracts(player);
            return;
        }
        ProductDefinition displayed = holder.productSlots.get(slot);
        if (displayed == null) return;
        ProductDefinition current = plugin.service().catalog().products().get(displayed.id());
        if (current == null || !current.enabled() || !current.revision().equals(displayed.revision())) {
            player.sendMessage(ChatColor.YELLOW + "商品内容が更新されました。最新の商品一覧を表示します。");
            open(player, holder.page);
            return;
        }
        if (!current.purchasable()) {
            player.sendMessage(ChatColor.RED + "この商品は現在購入できません。");
            return;
        }
        openConfirm(player, current, holder.page);
    }

    private void handleConfirmClick(Player player, ConfirmHolder holder, int slot) {
        if (slot == 11) {
            open(player, holder.returnPage);
            return;
        }
        if (slot != 15) return;
        ProductDefinition current = plugin.service().catalog().products().get(holder.product.id());
        if (current == null || !current.enabled() || !current.revision().equals(holder.product.revision())) {
            player.sendMessage(ChatColor.YELLOW + "商品条件が変更されました。最新の内容を確認してください。");
            open(player, holder.returnPage);
            return;
        }
        if (!current.purchasable()) {
            player.sendMessage(ChatColor.RED + "この商品は現在購入できません。");
            return;
        }
        if (!holder.subscriptionLoaded) {
            player.sendMessage(ChatColor.YELLOW + "契約状態を確認中です。少し待ってからお試しください。");
            return;
        }
        boolean hasActiveSubscription = holder.subscription != null
                && holder.subscription.activeAt(System.currentTimeMillis());
        if (holder.subscription != null && holder.subscription.activeAt(System.currentTimeMillis())
                && holder.subscription.productId().equals(current.id())
                && holder.subscription.productRevision().equals(current.revision())) {
            player.sendMessage(ChatColor.YELLOW + "この商品はすでに有効です。");
            return;
        }
        if (holder.subscription != null && holder.subscription.activeAt(System.currentTimeMillis())
                && current.id().equals(holder.subscription.nextProductId())
                && current.revision().equals(holder.subscription.nextProductRevision())) {
            player.sendMessage(ChatColor.YELLOW + "この商品はすでに次回契約として予約されています。");
            return;
        }
        if (!hasActiveSubscription && !holder.balanceLoaded) {
            player.sendMessage(ChatColor.YELLOW + "支払い残高を確認中です。少し待ってからお試しください。");
            return;
        }
        if (!hasActiveSubscription && holder.balance == null) {
            player.sendMessage(ChatColor.RED + "支払い残高を取得できないため購入を開始できません。");
            return;
        }
        if (!hasActiveSubscription && holder.balance < current.price()) {
            player.sendMessage(ChatColor.RED + "残高が不足しています。必要: " + price(current)
                    + " / 残高: " + plugin.billingAmount(current.billingProvider(),holder.balance) + "。残高は消費されていません。");
            return;
        }

        if (!checkingOut.add(player.getUniqueId())) return;
        setCheckoutBusy(holder.inventory);
        plugin.service().purchaseStatus(player.getUniqueId(), current.id(), current.revision())
                .whenComplete((status, error) -> Bukkit.getScheduler().runTask(plugin, () -> {
                    if (error != null || (!"購入できます".equals(status)
                            && !"次回更新商品として予約できます（今は請求されません）".equals(status))) {
                        checkingOut.remove(player.getUniqueId());
                        if (player.isOnline()) {
                            player.sendMessage(error == null ? status : ChatColor.RED + "購入条件を確認できませんでした。");
                            open(player, holder.returnPage);
                        }
                        return;
                    }
                    player.closeInventory();
                    plugin.purchase(player, current.id(), current.revision())
                            .whenComplete((result, purchaseError) -> {
                                checkingOut.remove(player.getUniqueId());
                                Bukkit.getScheduler().runTask(plugin, () -> {
                                    if (!player.isOnline()) return;
                                    boolean accepted = purchaseError == null && result != null
                                            && (result.startsWith("購入しました:")
                                            || result.startsWith("次回更新商品を ")
                                            || result.startsWith("支払い済みです。特典"));
                                    if (accepted) openContracts(player);
                                    else openConfirm(player, current, holder.returnPage);
                                });
                            });
                }));
    }

    private void setCheckoutBusy(Inventory inventory) {
        put(inventory, 15, Material.CLOCK, GOLD + "購入処理中…", List.of(GRAY + "同じ商品を続けてクリックしないでください"));
    }

    private ItemStack statusItem(boolean loaded) {
        if (!loaded) return item(Material.BOOK, GOLD + "契約管理", List.of(ChatColor.RED + "契約情報を取得できません"));
        return item(Material.BOOK, GOLD + "契約管理", List.of(GRAY + "期限と自動更新を確認・変更"));
    }

    private ItemStack balanceItem(String provider, Integer balance, Throwable error) {
        if (error != null || balance == null)
            return item(Material.GOLD_INGOT, GOLD + plugin.billingCurrencyName(provider), List.of(ChatColor.RED + "残高を取得できません"));
        return item(Material.GOLD_INGOT, GOLD + plugin.billingCurrencyName(provider), List.of(GREEN + plugin.billingAmount(provider,balance),
                GRAY + "商品の価格と購入後の残高を確認してください"));
    }

    static List<String> entitlementLines(List<EntitlementDefinition> entitlements) {
        List<String> lines = new ArrayList<>();
        for (EntitlementDefinition entitlement : entitlements) {
            switch (entitlement.type()) {
                case "huskhomes-home-limit" -> {
                    String rawLimit = entitlement.values().getOrDefault("limit", "?");
                    lines.add(GREEN + "Home枠の合計上限: " + rawLimit + "件（基本枠を含む）");
                    try {
                        int limit = Integer.parseInt(rawLimit);
                        if (limit > 2) lines.add(GRAY + "基本2枠なら +" + (limit - 2) + "枠（契約中は合計" + limit + "枠）");
                    } catch (NumberFormatException ignored) {
                        // Keep the catalog value visible; malformed values are rejected before reaching players.
                    }
                }
                case "huskhomes-public-home-limit" -> lines.add(GREEN + "PublicHome上限: " + entitlement.values().getOrDefault("limit", "?"));
                case "permission" -> {
                    String nodes = entitlement.values().getOrDefault("nodes", "");
                    if (!nodes.isBlank()) lines.add(GREEN + "権限: " + nodes.replace(',', '、'));
                }
                default -> lines.add(GREEN + "商品特典が含まれます");
            }
        }
        if (lines.isEmpty()) lines.add(GRAY + "特典情報なし");
        return lines;
    }

    static List<ProductDefinition> visibleProducts(List<ProductDefinition> products, boolean homePlansOnly) {
        if (!homePlansOnly) return List.copyOf(products);
        return products.stream().filter(product -> product.groupId().equals("homes")).toList();
    }

    private Optional<Subscription> activeSubscription(List<Subscription> subscriptions, String group) {
        long now = System.currentTimeMillis();
        return subscriptions.stream().filter(subscription -> subscription.groupId().equals(group)
                && subscription.activeAt(now)).findFirst();
    }

    private String displayName(String productId) {
        ProductDefinition product = plugin.service().catalog().products().get(productId);
        return product == null ? "販売終了した商品" : product.displayName();
    }

    private static void decorate(Inventory inventory, int size) {
        for (int slot = 0; slot < size; slot++) {
            int row = slot / 9;
            int column = slot % 9;
            if (row == 0 || column == 0 || column == 8 || row == size / 9 - 1) {
                inventory.setItem(slot, item(Material.GRAY_STAINED_GLASS_PANE, " ", List.of()));
            }
        }
    }

    private static int productSlot(int index) {
        int row = index / 7;
        int column = index % 7;
        return (row + 1) * 9 + column + 1;
    }

    private static Material material(String name) {
        Material material = Material.matchMaterial(name);
        return material == null ? Material.PAPER : material;
    }

    private String price(ProductDefinition product) {
        return product.price() > 0 ? plugin.billingAmount(product.billingProvider(), product.price()) : "価格未設定";
    }

    private static String singleProvider(List<ProductDefinition> products) {
        Set<String> providers = products.stream().map(ProductDefinition::billingProvider).collect(java.util.stream.Collectors.toSet());
        return providers.size() == 1 ? providers.iterator().next() : null;
    }

    private static String formatPeriod(long millis) {
        long days = millis / 86_400_000L;
        if (days > 0) {
            long hours = (millis % 86_400_000L) / 3_600_000L;
            return days + "日" + (hours > 0 ? hours + "時間" : "");
        }
        long hours = millis / 3_600_000L;
        if (hours > 0) return hours + "時間";
        return Math.max(1, millis / 60_000L) + "分";
    }

    private static String formatRemaining(long end) {
        long remaining = Math.max(0, end - System.currentTimeMillis());
        long days = remaining / 86_400_000L;
        if (days > 0) {
            long hours = (remaining % 86_400_000L) / 3_600_000L;
            return days + "日" + (hours > 0 ? hours + "時間" : "");
        }
        long hours = remaining / 3_600_000L;
        if (hours > 0) return hours + "時間";
        return Math.max(1, remaining / 60_000L) + "分";
    }

    private static ItemStack item(Material material, String name, List<String> lore) {
        ItemStack item = new ItemStack(material);
        ItemMeta meta = item.getItemMeta();
        meta.setDisplayName(name);
        meta.setLore(lore);
        meta.addItemFlags(ItemFlag.HIDE_ATTRIBUTES);
        item.setItemMeta(meta);
        return item;
    }

    private static void put(Inventory inventory, int slot, Material material, String name, List<String> lore) {
        inventory.setItem(slot, item(material, name, lore));
    }

    private boolean isViewing(Player player, MenuHolder holder) {
        return player.isOnline() && player.getOpenInventory().getTopInventory() == holder.inventory;
    }

    private abstract static class MenuHolder implements InventoryHolder {
        protected Inventory inventory;
        @Override public Inventory getInventory() { return inventory; }
    }

    private static final class PageHolder extends MenuHolder {
        private final int page;
        private final int pageCount;
        private final boolean homePlansOnly;
        private final Map<Integer, ProductDefinition> productSlots = new HashMap<>();
        private List<Subscription> subscriptions = List.of();
        private boolean subscriptionsLoaded;

        private PageHolder(int page, int pageCount, boolean homePlansOnly) {
            this.page = page;
            this.pageCount = pageCount;
            this.homePlansOnly = homePlansOnly;
        }
    }

    private static final class ContractHolder extends MenuHolder {
        private int page;
        private List<Subscription> subscriptions = List.of();
        private final Map<Integer, Subscription> contractSlots = new HashMap<>();
        private boolean loaded;
    }

    private static final class ConfirmHolder extends MenuHolder {
        private final ProductDefinition product;
        private final int returnPage;
        private Integer balance;
        private Subscription subscription;
        private boolean balanceLoaded;
        private boolean subscriptionLoaded;

        private ConfirmHolder(ProductDefinition product, int returnPage) {
            this.product = product;
            this.returnPage = returnPage;
        }
    }

    private static final class RenewalHolder extends MenuHolder {
        private final Subscription subscription;
        private final ProductDefinition product;
        private final boolean enabled;

        private RenewalHolder(Subscription subscription, ProductDefinition product, boolean enabled) {
            this.subscription = subscription;
            this.product = product;
            this.enabled = enabled;
        }
    }
}

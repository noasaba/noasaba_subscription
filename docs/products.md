# 商品カタログ運用

商品は `plugins/NoasabaSubscription/products.yml` で定義します。編集後は `/sub reload` を実行します。成功するとメモリ上のカタログを一括交換し、既存GUIと新しいGUIに反映します。サーバー再起動やJAR更新は不要です。

管理者は `/sub admin plans` または `/shop admin edit` → **Homeプラン設定** からHome/PublicHomeの定型プランをGUIで作成・編集できます。Home上限は追加数ではなく契約中の合計上限です。PublicHome上限を0にすると、対応permissionのentitlement自体を商品から外します。現物商品は `/shop admin edit` の同じ管理入口にある別カタログで設定します。

## Product ID と group

Product ID は永続IDです。`a-z`、`0-9`、`_`、`-` のみ、最大64文字です。表示名を変えてもIDは変わりません。`group` は同時契約の排他単位です。同じプレイヤーは同じgroupに1契約を持ち、異なるgroupは並行して契約できます。

## 商品定義

```yaml
schema-version: 1
products:
  home_2:
    enabled: true
    group: homes
    display:
      name: "Home +2"
      material: CHEST
      order: 10
      description:
        - "Homeを合計5件まで利用できます"
    billing:
      provider: vault # Ark via the Vault Economy service
      price: 1200
      period: 6d
      auto-renew:
        allowed: true
        default: false
    entitlements:
      - type: huskhomes-home-limit
        limit: 5
```

`billing.provider` は `vault` 固定です。価格はArkで、Homeプランは整数、現物商品は小数6桁まで指定できます。`price` が0以下の商品は購入できません。標準の `home_2` はHome合計5枠・6日・1,200 ark、`home_3` は合計6枠・9日・1,800 arkです。どちらも標準で公開され、自動更新は初期OFFです。HomeプランGUIから価格・期間・上限を編集して再公開できます。旧カタログの `votingplugin` 設定は数値を保ったままArk課金に読み替え、ログに警告を出します。`period` は正の整数と `s`、`m`、`h`、`d` の組み合わせです。GUIは有効な商品を `display.order`、次にID順に表示し、21件ごとにページを作ります。`/shop` はHome/PublicHomeの購入を最初に表示し、**現物商品へ戻る** からItemStack商品を開きます。Home上限は基本枠を含む合計値です。

既存の`products.yml`では、旧標準のHome +2／+3設定が未編集のまま残っている場合に限り、起動時に新しいArk価格・期間・Home合計上限へ移行します。価格や特典などを管理者が変更したプランは上書きしません。

## 購入GUI

`/shop` と `/sub` の商品一覧ではArk価格、期間、自動更新の初期設定、現在の同一group契約を表示します。商品を選ぶと確認画面に進み、Home/PublicHome枠、現在の契約、今回のArk請求額、購入後のArk残高を確認できます。購入時に一度だけ課金されます。自動更新は初期OFFで、契約画面から任意でONにできます。同一groupの契約が有効な場合は、切替商品を次回契約として予約します（その場では請求されません）。

プレイヤーは `/shop` からHome/PublicHome専用一覧を直接開けます。カードと購入確認にはHomeの合計上限（基本枠を含む）、PublicHome上限、期間、Ark価格が表示されます。Home枠は現物アイテムではなく、契約期間中の権利です。

一覧の「契約管理」から、全groupの契約、期限、自動更新状態、予約済みの次回商品を確認できます。契約カードを選ぶと自動更新を変更できます。ONにすると期限日に次期分を請求し、OFFにすると期限までは特典を使えて次回請求を停止します。ON/OFFの変更時点では請求しません。商品側で自動更新不可の場合はONにできません。

カタログreload後に古い画面から購入を確定しようとした場合、価格や特典のrevisionを照合し、内容が変わっていれば購入を拒否して最新一覧へ戻します。購入確認中は同じプレイヤーの連打も画面側で抑止します。確認画面はBukkit InventoryHolderで識別するため、表示タイトルやアイテム説明文を偽装したクリックを操作として扱いません。

現在のentitlement provider:

| type | 設定 | 効果 |
|---|---|---|
| `permission` | `nodes: "node.one,node.two"` | LuckPerms permission nodeを付与 |
| `huskhomes-home-limit` | `limit: 2` | `huskhomes.max_homes.<n>` を投影 |
| `huskhomes-public-home-limit` | `limit: 1` | `huskhomes.max_public_homes.<n>` を投影 |

provider名とentitlement typeは大文字小文字を区別します。未知のprovider/type、ID、Material、価格、期間がある商品だけを除外しWARNに記録します。ルートYAML/schemaが不正ならreloadを拒否し、現在のカタログを保持します。

## revision と既存契約

商品revisionは決済provider、price、period、auto-renew設定、entitlement定義からSHA-256 fingerprintを計算します。表示名、説明、アイコン、並び順はrevisionに含みません。購入時にはrevision、価格、期間、特典、規約のスナップショットをSQLiteへ保存します。販売中プランの条件編集は保存後すぐ新規購入の価格・特典に反映されます。契約中の人の保存済み条件は書き換えません。既存契約者が新revisionに切り替えるには期限前に契約GUIで次回商品を予約する必要があります。予約せず元商品revisionを変更した場合、期限時の更新は新条件で自動請求せずに失効します。プランの公開・停止には確認画面が表示されます。

表示だけの変更は契約に影響しません。決済条件または特典を変更しても現在の契約期間中は保存済みの条件を維持します。保存済みrevisionと現在の商品revisionが異なる自動更新は安全のため実行せず、期間終了として処理します。商品を無効化または削除しても現在の期限前に特典を剥がしません。期限後は更新せず、特典投影から外します。次回商品の予約は次の更新時に適用されます。

VotingPluginからArkへ移行する場合、既存の有効契約の特典は保存済み期限まで続きます。通貨providerの変更で商品revisionが変わるため、旧契約は自動で再課金されず期限日に終了します。継続する場合は、Ark価格の商品をプレイヤーが明示的に購入・予約してください。過去の決済履歴には実際の決済元を監査用に残し、Arkへ読み替えません。旧カタログに残る価格設定だけは、同じ数値のArk価格として読み込みます。

## 商品追加例

```yaml
  chat_color:
    enabled: true
    group: chat
    display:
      name: "Chat Color"
      material: NAME_TAG
      order: 100
      description: ["チャット装飾を有効にします"]
    billing:
      provider: vault
      price: 5.50
      period: 30d
      auto-renew:
        allowed: true
        default: false
    entitlements:
      - type: permission
        nodes: "chat.color"
```

新しいJava実装が必要なのは新しいentitlementの種類を追加するときだけです。既存typeを組み合わせた商品追加は設定だけで行います。課金通貨はArkに統一しています。

## Public API

他Pluginはimplementation classではなくAPI interfaceを取得します。

```java
RegisteredServiceProvider<SubscriptionApi> registration =
    Bukkit.getServicesManager().getRegistration(SubscriptionApi.class);
if (registration != null) {
    SubscriptionApi api = registration.getProvider();
    api.getSubscriptions(playerUuid).thenAccept(subscriptions -> {
        // SubscriptionView DTOのみを利用する
    });
}
```

主な非同期メソッドは `getProducts()`、`getProduct(id)`、`getSubscriptions(uuid)`、`getSubscription(uuid, group)`、`isSubscribed(uuid, productId)`、`getActiveProduct(uuid, group)`、`getExpiry(uuid, group)`、`getEntitlements(uuid)` です。戻り値はimmutable DTOです。Plugin disable時にService登録を解除します。

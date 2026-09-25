# 商品カタログ運用

商品は `plugins/NoasabaSubscription/products.yml` で定義します。編集後は `/sub reload` を実行します。成功するとメモリ上のカタログを一括交換し、既存GUIと新しいGUIに反映します。サーバー再起動やJAR更新は不要です。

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
      name: "Home 2"
      material: CHEST
      order: 10
      description:
        - "Homeを最大2件まで利用できます"
    billing:
      provider: votingplugin
      price: 0
      period: 30d
      auto-renew:
        allowed: true
        default: true
    entitlements:
      - type: huskhomes-home-limit
        limit: 2
```

`price` が0以下の商品は購入できません。既定商品 `home_2`、`home_3`、`home_plus` の価格は0です。`period` は正の整数と `s`、`m`、`h`、`d` の組み合わせです。GUIは有効な商品を `display.order`、次にID順に表示し、28件ごとにページを作ります。

現在のentitlement provider:

| type | 設定 | 効果 |
|---|---|---|
| `permission` | `nodes: "node.one,node.two"` | LuckPerms permission nodeを付与 |
| `huskhomes-home-limit` | `limit: 2` | `huskhomes.max_homes.<n>` を投影 |
| `huskhomes-public-home-limit` | `limit: 1` | `huskhomes.max_public_homes.<n>` を投影 |

provider名とentitlement typeは大文字小文字を区別します。未知のprovider/type、ID、Material、価格、期間がある商品だけを除外しWARNに記録します。ルートYAML/schemaが不正ならreloadを拒否し、現在のカタログを保持します。

## revision と既存契約

商品revisionは決済provider、price、period、auto-renew設定、entitlement定義からSHA-256 fingerprintを計算します。表示名、説明、アイコン、並び順はrevisionに含みません。購入時にはrevision、価格、期間、特典、規約のスナップショットをSQLiteへ保存します。

表示だけの変更は契約に影響しません。決済条件または特典を変更しても現在の契約期間中は保存済みの条件を維持します。保存済みrevisionと現在の商品revisionが異なる自動更新は安全のため実行せず、期間終了として処理します。商品を無効化または削除しても現在の期限前に特典を剥がしません。期限後は更新せず、特典投影から外します。次回商品の予約は次の更新時に適用されます。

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
      provider: votingplugin
      price: 5
      period: 30d
      auto-renew:
        allowed: true
        default: false
    entitlements:
      - type: permission
        nodes: "chat.color"
```

新しいJava実装が必要なのは新しいbilling providerやentitlementの種類を追加するときだけです。既存typeを組み合わせた商品追加は設定だけで行います。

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

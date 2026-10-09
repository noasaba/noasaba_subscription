# Operations

**noasaba / nanosize** · noasaba_subscription 0.7.8

## Startup dependencies and data

`plugin.yml` hard-depends on `HuskHomes` and `LuckPerms`; Vault and PlaceholderAPI are soft dependencies. Ark billing requires an enabled Vault Economy service backed by the server's Ark economy. The SQLite database at `plugins/NoasabaSubscription/subscriptions.db` is authoritative. Older schemas upgrade transactionally through schema 6. Before an upgrade the plugin makes a SQLite `VACUUM INTO` copy under `plugins/NoasabaSubscription/backups/`; startup stops if that backup fails. Keep normal server-level backups too. Schema 6 adds exact decimal order-price text storage while retaining the old integer column for compatibility. Shop order events are append-only and record system transitions plus the actor, prior state, outcome, reason, and time for manual staff resolutions.

`products.yml` is parsed once at startup and on `/sub reload`. The new immutable snapshot is installed only after root YAML parsing succeeds. A malformed individual product is excluded and logged with a warning; other valid products remain available. An invalid root file leaves the previous snapshot installed during reload.

`shop.yml` and `shop-items.yml` are a separate one-time goods catalog, reloaded with `/shop admin reload`. Orders snapshot the versioned ItemStack payload, Ark amount, and product revision in SQLite. Paper servers use Paper's raw NBT item codec when available; Bukkit/Spigot falls back to YAML serialization. `DEBITTING` and `DELIVERING` are external-side-effect windows: after restart they move to `MANUAL_REVIEW` and are never replayed automatically. `DELIVERY_PENDING` means no inventory insertion was attempted; it remains pending and is offered to the player on join or with `/shop claim`, even when it is older than the recent-history view. Before completing delivery the plugin calls Bukkit `Player.saveData()` after inventory insertion. This reduces the player-data persistence gap but does not make that save atomic with SQLite. The local order ID is not sent to the Ark provider; for an ambiguous payment, compare the player, amount, time, balance and provider records instead of looking up that order ID.

## Payment provider safety

Vault Economy calls are dispatched to the Bukkit main thread because Vault has synchronous methods and no general provider thread-safety contract; a slow Ark provider may delay a tick. The subscription database work is asynchronous, as is LuckPerms storage. Purchase and renewal operations are persisted before the debit call. `DEBITTING` after a crash means the result is ambiguous: the plugin marks it for review and never automatically retries the debit. The API has no provider transaction ID or atomic compare-and-debit operation.

Purchase and scheduler work are serialized per player UUID inside this JVM, and repeated expiry work re-reads the current subscription before charging. Ark economy calls are also serialized per UUID. Other plugins can still change balances between a balance read and debit, and JVM locks do not coordinate multiple servers. Do not run multiple subscription servers against a shared Ark balance and SQLite database without a distributed lock or an atomic provider debit API.

Both shop and subscription billing calls have a 15-second wait limit. A balance lookup timeout is recorded as a no-debit failure. A debit timeout is recorded as ambiguous; the provider future is not canceled, and its late result is ignored. While that same-process provider request is still running, the plugin refuses manual resolution because a later debit could otherwise execute after a `not-charged` decision. Wait for the request to settle; if it never settles, restart the server and then resolve only after checking provider records and recording evidence. All further purchases for that UUID are blocked until the affected order or subscription payment is resolved. Do not clear its hold by editing SQLite.

Subscriptions and one-time goods use Ark through Vault Economy. The plugin never creates or manages economy accounts. Vault has no general transaction ID or atomic compare-and-withdraw API, so exceptions or unsuccessful/unknown withdrawal responses are treated as ambiguous and are never automatically debited again. Vault calls run on Bukkit's main thread and a slow Ark provider can delay ticks. Legacy catalogs that name `votingplugin` are read using the same numeric price in Ark, with a startup warning; historic order and payment records retain their original provider label for audit.

## LuckPerms projection

Each player's managed projection is stored in a dedicated group named from that UUID. Only permission nodes in that dedicated group and that player's inheritance into the dedicated group are changed. Existing unrelated groups, inheritance nodes, and direct permissions remain intact. Projection is recomputed from the entitlements accepted and saved with subscriptions, not from the current product display or terms.

Home data and privacy are owned by HuskHomes. This plugin never edits HuskHomes storage, deletes Homes, or automatically changes PublicHome privacy on expiry. Reduced entitlement limits may make existing Homes dormant under the Home access policy while preserving them.

## Monitoring and recovery

Use `/sub admin status` and `/sub admin doctor` for a non-destructive summary. `/sub admin reconcile <player>` reapplies the SQLite entitlement projection. Operation recovery runs at startup and retries every 60 seconds while transient database or LuckPerms failures keep paid actions gated. Never manually change operation states or balances to “retry” an ambiguous debit. After matching an operation against Ark economy records using the player, amount, and time, an administrator can resolve it with `/sub admin resolve-payment <operation-id> not-charged <evidence>` or `charged <evidence>`. The resolution is compare-and-set from `AMBIGUOUS` and its decision, actor, and concise evidence are written to subscription history in the same SQLite transaction. `charged` enters the durable paid-recovery path; `not-charged` expires a matching `MANUAL_REVIEW` contract and reprojects entitlements. The command requires 1–512 printable evidence characters; it does not query provider transaction history because Vault exposes no local operation-ID lookup.

## API and placeholders

The public API is registered as `com.noasaba.subscription.api.SubscriptionApi` in Bukkit `ServicesManager`. Calls return `CompletableFuture`; returned records and collections are immutable. Optional PlaceholderAPI identifiers and legacy aliases from earlier versions remain available.

## Deployment

Before installing, stop the target server cleanly, keep a backup of its plugin data directory, replace the plugin JAR, and review its startup log. Apply production prices only after they are approved; repository defaults are zero. Exercise catalog reload, purchase, renewal, expiry, offline-player entitlement reconciliation, and restart recovery in STAGING first.

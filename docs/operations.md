# Operations

**noasaba / nanosize** · noasaba_subscription 0.4.0

## Startup dependencies and data

`plugin.yml` hard-depends on `HuskHomes`, `LuckPerms`, and `VotingPlugin`; PlaceholderAPI is optional. The SQLite database at `plugins/NoasabaSubscription/subscriptions.db` is authoritative. Schema 1/2 upgrades to schema 3 transactionally. Before an upgrade the plugin makes a SQLite `VACUUM INTO` copy under `plugins/NoasabaSubscription/backups/`; startup stops if that backup fails. Keep normal server-level backups too.

`products.yml` is parsed once at startup and on `/sub reload`. The new immutable snapshot is installed only after root YAML parsing succeeds. A malformed individual product is excluded and logged with a warning; other valid products remain available. An invalid root file leaves the previous snapshot installed during reload.

## Vote Point safety

The VotingPlugin adapter invokes its synchronous API on the Bukkit main thread. The subscription database work is asynchronous. Purchase and renewal operations are persisted before the debit call. `DEBITTING` after a crash means the result is ambiguous: the plugin marks it for review and never automatically retries the debit. The API has no provider transaction ID or atomic compare-and-debit operation.

Purchase and scheduler work are serialized per player UUID inside this JVM, and repeated expiry work re-reads the current subscription before charging. The gateway also serializes this plugin's provider calls per UUID. Other plugins can still change balances between a balance read and debit, and JVM locks do not coordinate multiple servers. Do not run two subscription servers against a shared VotingPlugin database without a distributed lock or an atomic provider debit API.

## LuckPerms projection

Each player's managed projection is stored in a dedicated group named from that UUID. Only permission nodes in that dedicated group and that player's inheritance into the dedicated group are changed. Existing unrelated groups, inheritance nodes, and direct permissions remain intact. Projection is recomputed from the entitlements accepted and saved with subscriptions, not from the current product display or terms.

Home data and privacy are owned by HuskHomes. This plugin never edits HuskHomes storage, deletes Homes, or automatically changes PublicHome privacy on expiry. Reduced entitlement limits may make existing Homes dormant under the Home access policy while preserving them.

## Monitoring and recovery

Use `/sub admin status` and `/sub admin doctor` for a non-destructive summary. `/sub admin reconcile <player>` reapplies the SQLite entitlement projection. Operation recovery runs at startup. Never manually change operation states or balances to “retry” an ambiguous debit. Compare the operation UUID, SQLite history, and VotingPlugin's own records before any manual support action.

## API and placeholders

The public API is registered as `com.noasaba.subscription.api.SubscriptionApi` in Bukkit `ServicesManager`. Calls return `CompletableFuture`; returned records and collections are immutable. Optional PlaceholderAPI identifiers and legacy aliases from earlier versions remain available.

## Deployment

Before installing, stop the target server cleanly, keep a backup of its plugin data directory, replace the plugin JAR, and review its startup log. Apply production prices only after they are approved; repository defaults are zero. Exercise catalog reload, purchase, renewal, expiry, offline-player entitlement reconciliation, and restart recovery in STAGING first.

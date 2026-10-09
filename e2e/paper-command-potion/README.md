# Paper 26.2 command-potion E2E probe

This is a staging-only helper plugin for exercising `noasaba_subscription` 0.7.8's Ark shop and Home-plan checkout with a command-created potion. It is kept outside production sources and does not call SQLite, edit economy-provider files, or contain server credentials.

The helper asks Paper's vanilla `ItemArgument` parser to parse a `/give`-style item argument containing a custom potion base, two custom effects, a color, a custom name, and an opaque `minecraft:custom_data` marker. It then exercises the production capture method, catalog reload, Vault Economy API, shop purchase, persisted SQLite order snapshot, and delivery code.

## Build

Build from the repository root, passing the isolated STAGING directory. The script reads the Paper runtime jar, plugin jars, and Paper libraries from that directory. It writes only to this helper's ignored `build/` directory; it does not install the result or start the server.

```sh
./e2e/paper-command-potion/build.sh /path/to/noasaba_test_server
```

You can also set `STAGING_DIR` and omit the argument. The build requires Java 25 (`javac --release 25`) and these files in STAGING:

- `versions/26.2/paper-26.2.jar`
- exactly one `plugins/noasaba_subscription-*.jar`
- exactly one `plugins/Vault*.jar` with the Vault Economy API
- exactly one `plugins/LuckPerms-*.jar`
- `libraries/**/*.jar`

The resulting test plugin is `e2e/paper-command-potion/build/CommandPotionE2E.jar`. Do not copy it to a production server.

## Run in isolated STAGING

1. Confirm the selected server is the isolated STAGING server, that its `noasaba_subscription` version is the build targeted by this probe, and that no production database, server, or credentials are in use.
2. Back up the STAGING subscription plugin data before testing. Copy `CommandPotionE2E.jar` to that server's `plugins/` directory.
3. Start the server using its normal STAGING procedure. The helper's first phase saves a backup of `shop.yml` and `shop-items.yml` in its own data directory, captures the test item through `SubscriptionPlugin.captureShopItem`, temporarily adds one test product, reloads the catalog, and credits disposable Vault Economy accounts with enough ark for the configured prices.
4. The helper buys that SKU once for the configured Ark price, checks that exactly that amount was debited, checks the item snapshot bytes through capture/catalog/order, and calls the production delivery method. It then credits a second disposable UUID and buys the configured published Home plan through `SubscriptionService.purchase`, checking the one-time Ark debit, `ACTIVE` subscription, accepted Home-limit snapshot of 6, UUID-managed LuckPerms group, expiring `huskhomes.max_homes.6` node, and user inheritance. It writes `PASS_FIRST_ARK` only after both flows pass and the item order becomes `COMPLETED` with one proxy insertion plus `Player.saveData()`.
5. Stop the server cleanly, then start it cleanly again. The second phase checks the item catalog and completed order survived restart, both Ark balances did not change, and the Home subscription expiry and LuckPerms entitlement remain unchanged. It then restores the original shop files from the helper's backup and reloads the catalog, and writes `PASS_RESTART_ARK`.
6. Review the `CommandPotionE2E` log and `plugins/CommandPotionE2E/phase.txt`. Only `PASS_RESTART_ARK` means the two-phase probe passed. Stop the server, remove the helper jar and its data directory, and retain the completed order as an audit receipt. The helper does not delete or rewrite economy-provider/order databases.

The helper defaults to randomly generated UUIDs stored in its own `config.yml`; they are not real players' UUIDs. Its test product ID and Ark price are also configurable in that file. Use a fresh helper data directory and new disposable UUIDs if a prior test is unresolved. A `RUNNING`, `FAILED`, or version-mismatched phase marker deliberately stops on subsequent startup instead of attempting another credit or purchase. Inspect the order and Ark balance through supported plugin APIs/admin tools, resolve any ambiguous state, and only then prepare a new test run. Do not reset the marker to bypass an unresolved payment.

## What this proves—and what it does not

This is a **server-side proxy probe**, not a full interactive-player E2E. It proves that Paper's vanilla item-argument parser produced the expected PotionMeta and opaque custom-data marker, that the Paper NBT bytes remain equal through the production catalog and order snapshot, that Vault Economy was credited and debited once, and that `deliverShopOrder` passed an equal item to `PlayerInventory.addItem` before calling `saveData()` and completing the receipt. The clean second startup proves catalog/order/balance persistence across restart.

It does not connect a Minecraft client or click either GUI; subscription checkout uses the service API directly. Item delivery does not use a real online player's inventory or verify that a real player's inventory file was persisted and reloaded. The proxy's `saveData()` only records that the method was called. Do not treat this as evidence for client GUI behavior or cross-file crash atomicity.

The command-argument parser is invoked directly with Paper's `ItemArgument`; the probe does not dispatch a literal `/give` command. It tests the same item argument parser used by that command.

The helper temporarily edits only the subscription plugin's two shop catalog YAML files, preserving their original bytes and restoring them after the successful restart phase. It leaves a completed test order and the API-created/debited disposable Ark balances in isolated STAGING for audit. It never opens economy-provider database files.

`noasaba / nanosize`

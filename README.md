# noasaba_subscription

Config-driven subscription engine for Minecraft 26.2. **noasaba / nanosize** · https://noasaba.com

Version 0.7.8 · Java 25 · Gradle Kotlin DSL · Bukkit `plugin.yml`.

Subscription products are loaded from `plugins/NoasabaSubscription/products.yml`. `/shop` opens the Home plan list first: Home +2 is 1,200 ark for 6 days (5 total Home slots), and Home +3 is 1,800 ark for 9 days (6 total slots). Both are published by default with auto-renew off. The same menu links to physical goods. `/shop history` shows receipts, and `/shop claim` retries an inventory-full pending delivery. See [docs/products.md](docs/products.md) for subscription terms and [docs/shop.md](docs/shop.md) for captured ItemStack products, including custom potions.

Administrators can configure Home/PublicHome plans through `/sub admin plans`, or from the Home-plans button in `/shop admin edit`. Physical item products, including command-created potions, have their own hold-an-item-and-publish GUI.

SQLite is the subscription source of truth and keeps an append-only order event history. LuckPerms projects accepted, expiring entitlements. Every purchase uses Ark through the Vault Economy service; the plugin does not create or manage balances. HuskHomes remains the owner of all Home data; this plugin never writes its storage or deletes a Home. Billing and database work run asynchronously from the Bukkit thread where their APIs allow it.

Commands and permissions are listed in [command.md](command.md). Deployment, migration, backup, and payment recovery notes are in [docs/operations.md](docs/operations.md).

The proposed priorities and longer-term direction are in [docs/roadmap.md](docs/roadmap.md).

Other plugins can retrieve the public `SubscriptionApi` through Bukkit's `ServicesManager`. The immutable DTOs and usage example are documented in `docs/products.md`.

The subscription shop shows the Ark price, balance, term, Home cap, and current contract before checkout. The confirmation view states the one-time Ark charge; auto-renew starts off and can be enabled in contract settings. Menus use protected, catalog-bound inventories so reloads cannot silently charge a stale displayed price.

Build and verify with `./gradlew clean test shadowJar`. The artifact is `build/libs/noasaba_subscription-0.7.8.jar`.

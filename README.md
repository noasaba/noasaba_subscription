# noasaba_subscription

Config-driven subscription engine for Minecraft 26.2. **noasaba / nanosize** · https://noasaba.com

Version 0.7.7 · Java 25 · Gradle Kotlin DSL · Bukkit `plugin.yml`.

Subscription products are loaded from `plugins/NoasabaSubscription/products.yml`. The default `home_2`, `home_3`, and `home_plus` plans start unpublished with price `0`; an operator sets terms in the GUI and confirms publication before players can buy them. One-time goods use a separate shop and order ledger: `/shop` opens the store, `/shop history` shows receipts, and `/shop claim` retries an inventory-full pending delivery. Its **HOME枠を増やす** button opens a Home/PublicHome-only plan list. See [docs/products.md](docs/products.md) for subscription terms and [docs/shop.md](docs/shop.md) for captured ItemStack products, including custom potions.

Administrators can configure Home/PublicHome plans through `/sub admin plans`, or from the Home-plans button in `/shop admin edit`. Physical item products, including command-created potions, have their own hold-an-item-and-publish GUI.

SQLite is the subscription source of truth and keeps an append-only order event history. LuckPerms projects accepted, expiring entitlements. Subscription and one-time item products can use VotingPlugin Vote Points or an installed Vault Economy provider such as Jecon. The plugin does not manage or create economy accounts. HuskHomes remains the owner of all Home data; this plugin never writes its storage or deletes a Home. Billing and database work run asynchronously from the Bukkit thread where their APIs allow it.

Commands and permissions are listed in [command.md](command.md). Deployment, migration, backup, and payment recovery notes are in [docs/operations.md](docs/operations.md).

The proposed priorities and longer-term direction are in [docs/roadmap.md](docs/roadmap.md).

Other plugins can retrieve the public `SubscriptionApi` through Bukkit's `ServicesManager`. The immutable DTOs and usage example are documented in `docs/products.md`.

The subscription shop shows each product's term, currency-specific price and balance, entitlement, and current group contract before checkout. The confirmation view distinguishes a new charge from a product change scheduled for the next renewal. Players can review every contract, expiry, scheduled product, and automatic-renewal setting in the contract screen. Menus use protected, catalog-bound inventories so reloads cannot silently charge a stale displayed price.

Build and verify with `./gradlew clean test shadowJar`. The artifact is `build/libs/noasaba_subscription-0.7.7.jar`.

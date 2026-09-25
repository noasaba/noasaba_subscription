# noasaba_subscription

Config-driven subscription engine for Minecraft 26.2. **noasaba / nanosize** · https://noasaba.com

Version 0.4.0 · Java 25 · Gradle Kotlin DSL · Bukkit `plugin.yml`.

Products are loaded into an immutable catalog from `plugins/NoasabaSubscription/products.yml`. The default HOME_2, HOME_3, and HOME_PLUS products have price `0` and cannot be purchased until an operator sets a positive price. See [docs/products.md](docs/products.md) before editing the catalog.

SQLite is the subscription source of truth. LuckPerms projects accepted, expiring entitlements. VotingPlugin provides Vote Points. HuskHomes remains the owner of all Home data; this plugin never writes its storage or deletes a Home. Billing and database work run asynchronously from the Bukkit thread where their APIs allow it.

Commands and permissions are listed in [command.md](command.md). Deployment, migration, backup, and payment recovery notes are in [docs/operations.md](docs/operations.md).

Other plugins can retrieve the public `SubscriptionApi` through Bukkit's `ServicesManager`. The immutable DTOs and usage example are documented in `docs/products.md`.

Build and verify with `./gradlew clean test shadowJar`. The artifact is `build/libs/noasaba_subscription-0.4.0.jar`.

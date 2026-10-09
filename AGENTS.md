# Project instructions

- Use Java 25 with Gradle Kotlin DSL; do not migrate to Maven.
- Target Minecraft 26.2 and keep core code on Bukkit/Spigot APIs. Do not require Paper-only APIs.
- Use `plugin.yml`, author `nanosize`, website `https://noasaba.com`, and project signature `noasaba / nanosize` in README, descriptions, logs, or credits.
- Root package is `com.noasaba.subscription`. Public types belong only in `com.noasaba.subscription.api`; do not expose implementation classes.
- Follow Semantic Versioning. Bump the project version with code changes after the initial release.
- Keep `command.md` current with command and permission changes. Use `noasaba.subscription.*`; admin, reload, debug, and bypass nodes are documented in plugin.yml.
- Treat SQLite as subscription source of truth, LuckPerms as entitlement projection, Ark through the Vault Economy service as the only currency, and HuskHomes as Home storage/behavior owner.
- Never delete Home data or edit HuskHomes storage. Never debit Ark again after an ambiguous outcome. Never remove unmanaged LuckPerms nodes.
- Close database connections and scheduled tasks on disable; avoid blocking Bukkit's main thread for database or LuckPerms storage work.
- Run `./gradlew clean test shadowJar` for verification when the environment permits it.

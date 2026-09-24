# noasaba_subscription

Vote Point subscription integration for HuskHomes.

**noasaba / nanosize** · https://noasaba.com

Version `0.1.0` · Java 25 · Gradle Kotlin DSL · Bukkit `plugin.yml` · target Minecraft 26.2.

The subscription database is authoritative. LuckPerms is a managed entitlement projection. This plugin never stores or edits Home locations and never writes HuskHomes databases.

Build with `./gradlew clean test shadowJar`. The shaded artifact includes SQLite JDBC. HuskHomes and LuckPerms API artifacts are compile-only. VotingPlugin charging is intentionally disabled until its published API can be pinned and its debit guarantees verified.

Before server installation, review the current limitations in [command.md](command.md) and test the deployment checklist in [docs/operations.md](docs/operations.md).

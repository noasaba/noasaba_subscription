# Operations

noasaba / nanosize

## VotingPlugin

This build compiles against `com.bencodez:votingplugin:7.1.1` and calls the `VotingPlugin` plugin API directly. Point reads, `removePoints(int)`, and `addPoints(int)` are synchronous and are dispatched through the Bukkit main thread. Keep payment requests serialized per player. The API has no transaction identifier and no atomic compare-and-debit operation.

The plugin stores `DEBITTING` before calling VotingPlugin. If it restarts with that operation state, the result is ambiguous and it will never debit again automatically. Review VotingPlugin's balance and the operation UUID manually before taking a support action. A failure during the debit call is also treated as ambiguous unless the provider is demonstrably unavailable before any debit call.

The UUID lock and serialized queue protect concurrent calls made through this plugin in this JVM. They do not protect against other plugins changing the same user's points. If multiple Minecraft servers share VotingPlugin's MySQL data, per-JVM locks cannot make the read/check/debit sequence atomic across servers; network-wide purchasing must be kept disabled until an external distributed lock or transactional payment API is available. The current intended deployment is one noasaba_subscription server process.

Set each `plans.<id>.price-points` to a positive value before offering it. A zero or negative price marks the plan unavailable and the GUI shows `価格未設定`. Do not set live prices until they are derived from the production VotingPlugin reward configuration.

## LuckPerms / HuskHomes

LuckPerms is the entitlement projection and SQLite remains the subscription source of truth. Reconciliation adds only a temporary inheritance node for one of:

- `noasaba_subscription_home_2`
- `noasaba_subscription_home_3`
- `noasaba_subscription_home_plus`

The inheritance node expiry is set to the exact SQLite `period_end`. The plugin removes only temporary player inheritance nodes to those three managed groups. It does not remove unrelated parents or direct nodes. Managed group setup changes only the four HuskHomes permission keys owned by this plugin and preserves other keys.

The plugin never edits HuskHomes storage or changes existing Home privacy. HOME_PLUS expiration therefore does not automatically privatize homes: an API operation plus durable tracking that this plugin initiated that exact privacy change is required before such a feature can be safe.

## PlaceholderAPI

PlaceholderAPI remains optional. When installed, this expansion registers under identifier `noasaba_subscription` (`%noasaba_subscription_plan%`, `%noasaba_subscription_status%`, `%noasaba_subscription_expiry%`, `%noasaba_subscription_remaining%`, `%noasaba_subscription_auto_renew%`, `%noasaba_subscription_next_plan%`). Values are served from an asynchronous subscription view cache; an empty string means the cache is still loading or the optional subscription value is unset.

## Production verification still required

- Exercise online and offline UUID point reads against the installed VotingPlugin 7.1.1 and production SQL backend.
- Confirm the installed server stack's main-thread scheduling behavior and startup load order.
- Validate renewal, provider outage, ambiguous debit, and LuckPerms outage with a disposable account and non-production database.
- Confirm actual HuskHomes 4.11 behavior for Homes over a reduced limit. This plugin only projects permission nodes and does not alter Home data.

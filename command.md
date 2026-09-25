# Commands and permissions

`/sub` is the primary command. `/homesub` remains as a compatibility alias.

| Command | Permission | Effect |
|---|---|---|
| `/sub` | none | Opens the catalog-driven, paginated product GUI |
| `/sub status` | none | Lists the sender's subscriptions by group |
| `/sub renew` | none | Opens the product GUI |
| `/sub auto on\|off` | none | Changes auto-renew for the `homes` group |
| `/sub homes` | none | Lists Home states |
| `/sub homes <Home名>` | none | Selects a Home for access management |
| `/sub reload` | `noasaba.subscription.reload` | Atomically reloads `products.yml` without replacing the service or its locks |
| `/sub admin status` | `noasaba.subscription.admin` | Shows schema, catalog, and contract summary |
| `/sub admin doctor` | `noasaba.subscription.admin` | Checks dependency, catalog, billing, database, and operation recovery status |
| `/sub admin inspect <player>` | `noasaba.subscription.admin` | Reads subscription state for a player |
| `/sub admin reconcile <player>` | `noasaba.subscription.admin` | Reprojects subscription entitlements |
| `/sub admin extend <player> <days>` | `noasaba.subscription.admin` | Manually extends the `homes` contract within `max-prepaid-days` |
| `/sub admin expire <player>` | `noasaba.subscription.admin` | Expires the `homes` contract |

`/homesub` accepts the same commands. Permissions declared in `plugin.yml`:

- `noasaba.subscription.admin`
- `noasaba.subscription.reload`
- `noasaba.subscription.debug`
- `noasaba.subscription.bypass`

`debug` and `bypass` are reserved for diagnostics and Home recovery behavior. The plugin preserves Home records and removes only its dedicated LuckPerms projection.

# Commands and permissions

`/sub` is the primary command. `/homesub` remains as a compatibility alias.

| Command | Permission | Effect |
|---|---|---|
| `/sub` | none | Opens the Japanese catalog shop with balance, product details, checkout, contract management, and renewal settings |
| `/sub status` | none | Lists the sender's subscriptions with product names, expiry, and renewal state in chat |
| `/sub renew` | none | Opens the product GUI |
| `/sub auto on\|off` | none | Changes auto-renew for the `homes` group |
| `/sub homes` | none | Lists Home states |
| `/sub homes <Home名>` | none | Selects a Home for access management |
| `/sub reload` | `noasaba.subscription.reload` | Atomically reloads `products.yml` without replacing the service or its locks |
| `/sub admin status` | `noasaba.subscription.admin` | Shows schema, catalog, and contract summary |
| `/sub admin plans` | `noasaba.subscription.admin` | Opens the typed Home/PublicHome plan editor; creates unpublished drafts, edits total Home cap, PublicHome cap, configured provider price (Vault Economy or Vote Points), duration, name, and auto-renew default, then confirms publication |
| `/sub admin doctor` | `noasaba.subscription.admin` | Checks dependency, catalog, billing, database, and operation recovery status |
| `/sub admin inspect <player>` | `noasaba.subscription.admin` | Reads subscription state for a player |
| `/sub admin reconcile <player>` | `noasaba.subscription.admin` | Reprojects subscription entitlements |
| `/sub admin extend <player> <days>` | `noasaba.subscription.admin` | Manually extends the `homes` contract within `max-prepaid-days` |
| `/sub admin expire <player>` | `noasaba.subscription.admin` | Expires the `homes` contract |
| `/sub admin resolve-payment <operation-id> <not-charged\|charged> <evidence>` | `noasaba.subscription.admin` | Resolves an ambiguous VotingPlugin operation after checking provider records; requires and records concise evidence (1–512 characters) and recovers/removes the managed entitlement |
| `/shop` | none | Opens the one-time goods shop by category; **HOME枠を増やす** opens only the Home/PublicHome subscription plans, whose limits are total caps |
| `/shop history` | none | Opens a paged view of up to 50 recent receipts; click a pending receipt to claim it |
| `/shop claim` | none | Delivers the oldest pending paid order; repeat to claim further orders |
| `/shop search <item name>` | none | Searches product ID, display name, category, and description |
| `/shop admin edit` | `noasaba.subscription.admin` | Opens the visual item catalog editor; create a non-public draft from the held item, manage Vote Point or Vault currency and price, quantity, category, name, and description, or confirm replacement of a captured item for all SKUs that share its item ID; order snapshots remain unchanged. The Home plan button opens the typed entitlement editor with a separate publication confirmation. Text prompt `cancel` returns to its editor; a two-minute timeout reopens it; pending input is permission-checked. Admin GUI actions require an ordinary left click. |
| `/shop admin capture <item-id> [--replace]` | `noasaba.subscription.admin` | Captures the held ItemStack into a verified, versioned Paper-NBT/Bukkit-YAML snapshot; replacement requires the explicit `--replace` flag |
| `/shop admin reload` | `noasaba.subscription.admin` | Reloads `shop.yml` and captured items atomically |
| `/shop admin inspect <order-id>` | `noasaba.subscription.admin` | Inspects an order and its append-only state-transition audit without retrying its debit or delivery |
| `/shop admin resolve <order-id> <not-charged\|charged-delivered\|charged-undelivered> <evidence>` | `noasaba.subscription.admin` | Resolves an ambiguous order after provider and inventory checks; requires and stores concise evidence (1–512 characters); allowed outcomes depend on the durable payment/delivery stage |

`/homesub` accepts the same commands. Permissions declared in `plugin.yml`:

- `noasaba.subscription.admin`
- `noasaba.subscription.reload`
- `noasaba.subscription.debug`
- `noasaba.subscription.bypass`

`debug` and `bypass` are reserved for diagnostics and Home recovery behavior. The plugin preserves Home records and removes only its dedicated LuckPerms projection.

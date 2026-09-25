# Commands and permissions

Plugin command: `/homesub`

| Command | Permission | Status |
|---|---|---|
| `/homesub` | none | Opens plan selection GUI |
| `/homesub status` | none | Shows the sender's saved subscription |
| `/homesub renew` | none | Opens plan selection GUI |
| `/homesub homes` | none | Shows every saved Home and its ACTIVE/DORMANT state |
| `/homesub homes <Home名>` | none | Sets that Home as the highest-priority Home selection |
| `/homesub auto on\|off` | none | Changes auto-renew preference for the sender |
| `/homesub admin reconcile <player>` | `noasaba.subscription.admin` | Reapplies the saved entitlement by UUID |
| `/homesub admin inspect <player>` | `noasaba.subscription.admin` | Reads subscription state by UUID |
| `/homesub admin extend <player> <days>` | `noasaba.subscription.admin` | Grants a manual extension, limited by `max-prepaid-days` |
| `/homesub admin expire <player>` | `noasaba.subscription.admin` | Expires the contract and removes only the managed entitlement |
| `/homesub reload` | `noasaba.subscription.reload` | Reloads plugin config and plan prices |

Permissions declared in `plugin.yml`:

- `noasaba.subscription.admin`
- `noasaba.subscription.reload`
- `noasaba.subscription.debug`
- `noasaba.subscription.bypass`

The `history` admin command is not implemented in this increment. Home access uses HuskHomes 4.11 public API events; it does not change or delete Home data. Dormant Homes remain visible and can be deleted by their owner. `noasaba.subscription.bypass` is op-default and bypasses dormant Home restrictions for recovery.

## Important current limitations

VotingPlugin API 7.1.1 is pinned and used for point balance and debit. All plan prices default to 0, so plans remain unavailable until configured. Point billing and renewals are serialized per UUID in this server process. The plugin does not change HuskHomes home data or privacy. LuckPerms groups and their HuskHomes limit permissions are prepared through the LuckPerms API. See `docs/operations.md` for cross-server and recovery limits.

# SMPCore

An all-in-one survival SMP plugin for PaperMC: economy, markets, bounties, virtual-drop spawners, crates,
timed shard gear, teleports, teams, PvP rules, moderation, friends and settings.

Version 1.7.0

## Requirements

| Requirement | Version | Needed for |
| --- | --- | --- |
| Paper | 26.3 (built against build 277) | Everything |
| Java | 25 | Everything |
| [PacketEvents](https://modrinth.com/plugin/packetevents) | 2.15.1 | Optional: item price and timer lore, fast crystal, minimal particles |
| [PlaceholderAPI](https://hangar.papermc.io/HelpChat/PlaceholderAPI) | 2.12.3 | Optional: `%core_...%` placeholders in other plugins |
| GrimAC, Vulcan or Matrix | | Optional: their flags appear in `/sus` |

HikariCP and the SQLite driver are downloaded by the server on first start. No database server is needed.

## Install

1. Build the jar (below) or take `SMPCore-1.7.0.jar`.
2. Put it in `plugins/`, along with PacketEvents if you want the features that need it.
3. Start the server once. Configuration is written to `plugins/SMPCore/`.
4. In game, set up the server locations:
   - `/setspawn`
   - `/setafkzone pos1`, `/setafkzone pos2`, `/setafkzone spawn`
   - `/setwarp <name>` for each warp
   - Place an empty shulker box, look at it and run `/crateadmin setblock <vote|shard|mythic>`

## Build

With JDK 25 installed:

```bash
./gradlew build
```

The jar is written to `build/libs/SMPCore-1.7.0.jar`.

## Configuration

| File | Controls |
| --- | --- |
| `config.yml` | Economy, teleport warmups and cooldowns, combat tag, bounty anti-abuse, teams, reports, cheat check limits |
| `prices.yml` | Buy and sell price per item (`-1` disables) |
| `shop.yml` | `/shop` categories, items and prices |
| `shardshop.yml` | `/shardshop` entries, shard prices and timed item lifetimes |
| `crates.yml` | Crates and weighted rewards |
| `spawners.yml` | Loot interval, stack and storage limits, loot tables |
| `scoreboard.yml` | Sidebar title and lines |
| `warps.yml` | Fixed warps, in addition to `/setwarp` |

Data is stored in `plugins/SMPCore/data.db`. Restart the server after editing a file.

## Commands

### Economy and market

| Command | Description |
| --- | --- |
| `/bal [player]`, `/baltop` | Balances |
| `/pay <player> <amount>` | Send money |
| `/shop` | Server shop (buy only) |
| `/sell`, `/worth [item]` | Sell items and check values |
| `/ah [sell <price>]` | Auction house |
| `/order [create <item> <amount> <price>]` | Buy orders |
| `/share [hand\|shop]` | Show off an item or the shop |
| `/bounty [add\|set\|check] [player] [amount]` | Bounties |
| `/playtime [player]`, `/playtimetop` | Playtime |
| `/shards` | Shard balance |

### Crates and shard shop

| Command | Description |
| --- | --- |
| `/crate [name]` | Open a virtual crate |
| `/shardshop` (`/sshop`) | Keys, spawners and timed gear |

### Teleports

| Command | Description |
| --- | --- |
| `/home`, `/sethome`, `/delhome` | Homes |
| `/rtp [overworld\|nether\|end]`, `/rtpq` | Random teleport and duel queue |
| `/warp [name]`, `/spawn`, `/afk` | Server locations |
| `/tpa`, `/tpahere`, `/tpaccept`, `/tpdeny`, `/tpauto` | Teleport requests |

### Teams and social

| Command | Description |
| --- | --- |
| `/team` | Team menu |
| `/team <create\|invite\|join\|leave\|kick\|promote\|demote\|disband>` | Membership |
| `/team <home\|sethome\|bank\|deposit\|withdraw\|ff\|top\|chat>`, `/tc` | Team features |
| `/follow`, `/unfollow`, `/friends` | Following each other makes you friends |
| `/msg`, `/r`, `/ignore`, `/ignorelist` | Messages |
| `/stat [player]` | Player statistics |
| `/settings` | Personal settings |
| `/nightvision` (`/nv`), `/ping [player]` | Utilities |
| `/report <player> [reason]` | Report a player |

### Staff

| Command | Permission |
| --- | --- |
| `/eco <give\|take\|set> <player> <amount>` | `core.eco.admin` |
| `/shardadmin <give\|take\|set\|giveitem> <player> <value>` | `core.shard.admin` |
| `/bountyadmin clear <player>` | `core.bounty.admin` |
| `/spawner give <player> <type> [amount]` | `core.spawner.admin` |
| `/setafkzone <pos1\|pos2\|spawn>` | `core.afkzone.admin` |
| `/crateadmin <givekey\|takekey\|keys\|setblock\|removeblock>` | `core.crate.admin` |
| `/keyall <crate> [amount]` | `core.crate.keyall` |
| `/setwarp`, `/delwarp` | `core.warp.admin` |
| `/setspawn` | `core.spawn.admin` |
| `/portalcmd <set <command>\|remove\|list>` | `core.portal.admin` |
| `/sus [player]`, `/sus tp <player>`, `/sus stop` | `core.sus.staff` |

## Trading from the menus

No arguments are needed; the buttons open Minecraft's own dialog screen wherever something has to be typed.

- `/ah`: Sell an Item, Search, Sort and My Listings.
- `/order`: New Order (pick an item, then type the amount and price), My Orders, Search, Sort and Claim.
- `/sell`: drop items in and watch the value; Sell or close to sell, or Cancel to take them back.

## Sell prices

Every survival item can be sold. A `sell-price` in `prices.yml` wins, then `values.yml`, then the cost of the crafting ingredients, so crafting never makes money. Enchantments add value, damage lowers it, and filled shulker boxes include their contents. Shard items (worth less as their time runs out) and spawners sell for at most $50,000. In `/sell`, these special items need the green Sell button; closing with Escape only sells plain items. Creative-only items are listed under `unsellable`.

## Ranks

With LuckPerms installed, each player's prefix shows in chat and the tab list, and higher group weights sort higher. Set them with `/lp group <group> meta setprefix 100 "&a[VIP] "` and `/lp group <group> setweight 10`. The `ranks` section of `config.yml` turns either off.

## Anti-cheat

The built-in checks cover speed, flight, no-fall, reach, hitting behind you, autoclicking, x-ray, crystals and totems. They alert staff and undo impossible movement and hits; `anticheat` in `config.yml` sets this, and `kick-after-flags` turns on kicking. They are heuristics, so add GrimAC if you want thorough protection.

## Bedrock players

Install Geyser and Floodgate. Menus work with single taps, typed input opens as a Bedrock form, and movement and combat checks skip Bedrock players.

## Rules and starter kit

`/rules` (or `/rule`) shows `rules.yml`. New players get `kit.yml` on first join and can claim it again with `/kit`.

## Seasons

`/season <chinese-new-year|eid-fitr|deepavali|halloween|christmas|new-year|off>` (op or `core.season.admin`), or click one in `/season`. A season adds a greeting bar, a sidebar title, particles and fireworks around spawn, a `/shop` discount and extra shop items, a selling bonus, `/gift` once a day and `/celebrate`. Edit `seasons.yml`.

## Using GrimAC

Put GrimAC in `plugins/` next to SMPCore. Its alerts appear in `/sus`, and SMPCore's own movement and combat checks step aside.

## Command portals

Look at a lit nether portal and run `/portalcmd set <command>`, for example `/portalcmd set rtp overworld`.
Walking into that portal runs the command instead of teleporting. The command runs as the player, without a
teleport warmup. Start it with `console:` to run it from the console, where `%player%` is the player's name.

## Permissions

Player features are allowed by default: `core.economy`, `core.market`, `core.bounty`, `core.crate`,
`core.teleport`, `core.team`, `core.utility`, `core.report` and `core.social`.

Staff permissions default to operators. `core.admin` grants all of them.

Home slots: everyone has 2 (`core.homes.2`). Grant `core.homes.3` to `core.homes.9` for more.

## Placeholders

`%core_<name>%`, usable in `scoreboard.yml` even without PlaceholderAPI.

- Player: `balance`, `balance_formatted`, `shards`, `shards_formatted`, `playtime`, `playtime_seconds`,
  `kills`, `deaths`, `kdr`, `bounty`, `combat_timer`, `afk_zone`, `friends_online`, `friends_total`,
  `team_name`, `team_tag`, `team_bank`, `crate_keys_<crate>`, `baltop_player_rank`, `playtimetop_player_rank`
- Leaderboards: `baltop_<n>_name`, `baltop_<n>_balance`, `baltop_<n>_balance_short`,
  `playtimetop_<n>_name`, `playtimetop_<n>_time`

## Behaviour worth knowing

- The sidebar and money nametags give each player a private scoreboard, so vanilla team colors and other
  plugins' scoreboards are not shown while either is on.
- All timed shard items are unbreakable and expire on the clock, including while you are offline.
- The shard axe only fells trees with natural leaves, to protect player builds.
- Spawners keep producing in unloaded chunks unless `require-loaded-chunk` is `true`.
- Only officers and the leader can deposit to or withdraw from the team bank.
- The built-in cheat checks are simple heuristics. They alert staff and never punish anyone.

## Testing status

The plugin was tested on a Paper 26.3 server with scripted bot players, not a real Minecraft client. Try the menus
and PvP with a real client before opening the server to players.

Not tested:

- Vulcan and Matrix hooks. The Vulcan hook was written without access to its API.
- The built-in cheat checks.
- `/rtp end`, `/team disband` outside combat, and the mob and phantom spawning toggles.
- The automatic keyall timer, crate previews, piston and hopper protection on crates, and the elytra trail.
- How fast crystal, minimal particles and kill effects look on a real client.

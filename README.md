# Gravis

Fabric server-side authentication for the Gravis SMP. The server runs in
offline mode; this mod replaces Mojang session auth with a Gravis account.

## Client, singleplayer and dedicated server

The same jar goes on both sides, but it does not do the same thing:

- **Dedicated server** (`EnvType.SERVER`): everything in this document.
  The worldgen overrides are a nested mod, `gravis-wasteland-data`,
  declared `"environment": "server"`; Fabric loads it only here, so the
  deep Overworld, the Wasteland biome and its ores exist only on servers.
- **Client**: only client things — the login screen and saved accounts,
  the configuration-phase challenge, skins, team glow, the Wasteland owner
  flag and the update check. The main initializer registers the payload
  types and returns (`Gravis: client install, server features stay off.`),
  so no commands, events, database access, caches or reports are
  registered.
- **Singleplayer**: the client is still `EnvType.CLIENT`, so the
  integrated server gets none of the above and no Wasteland data. A
  singleplayer world is vanilla.
- The three worldgen mixins (`MultiNoiseBiomeSourceMixin`,
  `BiomeSourceMixin`, `AquiferSamplerMixin`) return immediately unless
  `Gravis.isDedicatedServer()` is true.

## How it works

1. The client connects and reaches the **configuration** phase. The server
   sends an X25519 challenge on `gravis:auth`.
2. The client shows a login screen. The player enters their Gravis
   **username** and website password.
3. The password is checked against the `gravis.users` table with bcrypt,
   and `email_verified` must be set.
4. On success the connection's profile is replaced with the Gravis UUID
   (`UUIDv5("gfix.dev:gravis:" + user_id)`) and the player name with the
   Gravis username, the LuckPerms user is pre-loaded, and only then is the
   configuration phase allowed to finish.
5. The whitelist is checked again on the Gravis UUID, so `whitelist.json`
   and `ops.json` are keyed by the Gravis UUID and survive renames.
6. On success the server also issues a **remembered-login token**, so the
   next connection signs in without asking for the password again.
7. In the play phase the server publishes the skin table; each client
   downloads the player-chosen skin itself (see below).

The vanilla login-phase "not whitelisted" result is ignored while the mod is
enabled, because at that point only the UUID the client advertised is known.
Bans are never relaxed. If the mod is missing, `white-list=true` still
applies as a fail-safe.

## Remembered login

After a password login the server creates a 256-bit random token and sends
it back encrypted with the same ephemeral key as the password. The client
stores it next to the Gravis username in `config/gravis-accounts.json`
(the password is never written to disk). On the next connection the token
of the **active** account is submitted automatically as soon as the
challenge arrives. The file can hold several accounts side by side, which
is what makes an admin account and a player account usable from the same
install.

- Only the SHA-256 hash is stored in `gravis.auth_tokens`; the plaintext
  token exists client-side only.
- Tokens are bound to the user id, so a username change on the website
  keeps them valid. The current username is sent back on every login.
- Each use slides the expiry forward (`tokenLifetimeDays`, default 30).
- If the server rejects a token the client drops that token but keeps the
  username, and the login screen asks for the password again.
- Revoke a device by deleting its row from `auth_tokens`. Deleting the
  client file, or the whole table, is always safe.

### Account manager (Mod Menu)

Install [Mod Menu](https://modrinth.com/mod/modmenu) to manage the saved
accounts without editing files. Open **Mods → Gravis** from the title
screen or the pause menu:

- Every saved account is a row. Clicking a row makes it the active one;
  while connected the client reconnects so the handshake uses it.
- **Add account** forces a password login on the next connection, which is
  how a second account gets into the list.
- **Remove** deletes that entry and its token.
- **Disconnect** leaves the server; **Done** returns to the previous
  screen.

The login screen itself lists up to three saved accounts as buttons above
the form, so a reconnect is usually one click.

Mod Menu is optional. Gravis compiles against its small API but does
not bundle it, and no other behaviour depends on it.

## Skins

Players set their skin on the website (`users.skin_url`, `users.skin_model`).
The URL must be a direct HTTPS link to a 64x64 PNG; IP literals, localhost,
embedded credentials and non-standard ports are rejected by the website,
the server and the client.

When an authenticated player enters the play phase the server sends the
URL table on `gravis:skins`, together with the receiver's own Gravis
UUID. Every client downloads the textures itself (cached under
`gravis-skins/` in the game directory) and overrides both
`PlayerListEntry#getSkinTextures` and `AbstractClientPlayerEntity#getSkin`.
The first covers the player renderer, the tab list and the inventory for
other players; the second is needed for your own model, because the client
renders it with the profile it logged in with, which still carries the
offline UUID. A change applies on the next join; clearing the URL restores
the default skin. Add the columns with `docs/skins.sql`.

## Teams and parties

Two small social features, both server-side and both usable from the chat
window.

`/team` is persistent:

| Command | Who | Effect |
| --- | --- | --- |
| `/team create <name>` | anyone not in a team | creates a team, caller is the owner |
| `/team invite <player>` | any member | sends an invite that expires in 5 minutes |
| `/team accept [team]` | invited player | joins the team; the name can be omitted when there is only one invite |
| `/team decline [team]` | invited player | drops the invite |
| `/team leave` | any member | leaves; ownership passes to another member |
| `/team rename <name>` | owner | renames the team |
| `/team delete` | owner | disbands the team |
| `/team info` | any member | shows the roster |

A team is deleted automatically when its last member leaves. Teams are
stored in `config/gravis-teams.json` and survive restarts and logouts.
Names are 2-24 characters, letters, digits, `_` and `-`, and are unique
case-insensitively.

`/party` is the temporary version: no name, no file, and a logout counts
as leaving. The commands are the same, except that `create` takes no name
and `accept`/`decline` take the inviter's name (`/party accept Alice`).
A party is deleted when its last member logs off. `rename` answers that a
party has no name; `delete` disbands it (owner only).

Team members see each other's outline through walls. The glow is local to
the team: the server sends each member the roster on `gravis:team`, and the
client draws the outline itself, so players outside the team see nothing.
Invisible players are skipped — a hidden staff member does not start
glowing just because they joined a team.

Both commands replace vanilla `/team` (scoreboard teams). LuckPerms drives
scoreboard teams through its API, not the command, so nothing on the server
depends on the vanilla command. Vanilla `/team add/list/modify/...` is gone;
use `/team` for player teams instead.

## Orbital strike

`/strike nuke [player]`, `/strike stab [player]` and
`/strike cannon [player]` give a one-use fishing rod named **Nuke**,
**Stab** or **Cannon** in plain white. Only the account in
`strikeOwnerName` — **polkso** — may run the command or fire a rod; op
level no longer passes, and `strikeOwnerPermission` is an optional second
name through LuckPerms. Giving a rod to someone else needs an operator, so
a random player cannot burn the quota.

Right-click at a block up to 256 blocks away and the charges fall on the
column under the crosshair. **Nuke** is eight concentric rings (radius 10
to 80) spawned 50 blocks up, all on the same fuse, so the whole pattern
detonates on one tick. **Stab** puts two charges on every layer, from ten
blocks above the aimed block down 280 blocks, fuse zero, so the column
goes off at once and drills a shaft.

Both shots come straight down and need the corridor clear: if a roof sits
above the aim (within 50 blocks for a nuke, 10 for a stab), the pattern
forms on top of it and explodes there instead of appearing underneath.
The stab also stops at blast-proof blocks — obsidian and bedrock — so it
cannot cut open a bunker from above.

A rod keeps the fishing rod's normal 64 max durability but starts at 63
damage — one point left, bar almost empty — and breaks on the strike with
the vanilla sound. `strike_used` is set before that, so a rod that somehow
survives (say, in creative) cannot fire twice. The rods are not enchanted
and carry no glint. There is no cooldown any more: the one-use durability
and the quota are the limit. A player may receive 36 Nuke, 36 Stab and
**3 Cannon** rods per rolling 5 days, stored in `gravis-strike.json`.

**Cannon** is the datapack's blue wither skull bombardment: a 12x12 grid
of horizontal velocities (-1.65 to 1.65, step 0.3) times nine vertical
layers, spawned 70 blocks above the aim. All 1296 skulls are charged
(`dangerous:1b`), which is the blue wither skull, and the nine layers
arrive in waves. `strikeCannonMaxSkulls` caps it; the cannon is billed at
three rods per window.

`/strike info` prints what is left of all three budgets and, when a
flavour is spent, how long until the oldest rod ages out of the window.
The nuke no longer draws a particle beam; the stab keeps its short impact
flash, and a beacon charge plays when a rod fires.

## Unique perks

Personal rewards are data, not code: `config/gravis-perks.json` ties an
account to a set of perk ids and their settings. The file is created on the
first start with the 15TACOS15 preset and is safe to edit while the server is
down (or edit it and run `/perks reload`).

```json
{
  "players": [
    {
      "name": "15TACOS15",
      "uuid": "",
      "perks": {
        "flight":   { "lockSeconds": 60 },
        "teleport": { "pearlCost": 1, "pvpLockSeconds": 60, "cooldownSeconds": 10 }
      }
    }
  ]
}
```

`uuid` is filled in on the player's first join, so a name-only entry keeps
working after a rename. Either key is enough; name matching is
case-insensitive.

`/perks` shows your own perks. The rest is for ops level 3, the
`perksAdminPermission` node (`gravis.perks.admin`) or the console:

| command | meaning |
| --- | --- |
| `/perks list <player>` | one player's perks, by name or UUID |
| `/perks grant <player> <perk>` | add a perk |
| `/perks revoke <player> <perk>` | remove a perk |
| `/perks set <player> <perk> <key> <value>` | change one setting without editing the file |
| `/perks reload` | re-read the file after editing it |

Built-in perks, all server-side:

- `flight` — creative flight and no fall damage, for building. Another
  player hitting the holder turns it off for `lockSeconds` (default 60), and
  the fall damage comes back with it.
- `teleport` — `/ptp <x> <y> <z> [world]` with `overworld`, `the_nether`,
  `the_end` or a full world id. Costs `pearlCost` ender pearls (default 1),
  refused while the End is sealed, refused in the Wasteland for anyone but
  its owner, and locked for `pvpLockSeconds` after a hit. `cooldownSeconds`
  defaults to 10.
- `health` — raises max health to `maxHealth` (default 40, in half-hearts).
  Not assigned by default; it is the hook for a tank reward.

`perksEnabled` turns the flight and health ticks off and makes `/ptp`
refuse, without touching the file. A malformed file is logged and treated
as empty, so a typo never stops the server.

## The Wasteland

The bottom of the Overworld itself, owned by one player. There is no second
dimension, no portal and no command needed to get in: the Overworld simply
generates deeper, and everything under its bedrock is the Wasteland.

**Geometry.** The Overworld is generated from `y=-576` to `y=384` instead of
`-64..320`. Above `y=-64` the terrain is vanilla, byte for byte: the same
seed, structures and surface. The bedrock floor at `-64..-59` is unchanged.
Below it is a three-hundred-block empty shaft down to about `y=-365`, then
the Wasteland itself: rolling mud hills over deepslate, down to the true
bottom at `-576`. The bottom is a real void — a hole in the floor bedrock
drops you out of the world; nothing catches you. The same x/z, so falling
through a hole in the Overworld floor is a plain fall into the same world —
no teleport, no loading screen, no dimension change.

**Getting in and out.** Players break the floor themselves (headless
pistons, boats) and fall. The way out is something the owner built — a
staircase back up, or a nether portal.

**Who is the owner.** The account name in `wastelandOwnerName` (default
`GFix0`). This is the hard check and works on the offline dev server too,
where every op is level 4. On prod the `gravis.wasteland.owner` LuckPerms
node is a second way to name the same person; it is not a way for anyone
else to become owner. Singleplayer always counts.

**Building.** Only the owner may place or break blocks below the floor.
Everyone else is put into adventure mode while they are down there, so
vanilla itself refuses breaking and placing; their real game mode is
restored as soon as they come back above the floor. The mod hooks stay as
a second layer for special components (`can_break`, `can_place_on`,
buckets, flint and steel) and are silent. There is no build node and no
op bypass on dev.

**The owner inside.** Strength I, Saturation and +5 hearts (a persistent
`max_health` modifier), applied whenever the owner is under the floor and
removed on the way out. The owner's spawn is the Wasteland: the first join
of the season drops them there, `/wasteland spawn` moves the point, and
death respawns there.

**The Totem of Wasteland.** `gravis:totem_of_wasteland`, an epic item
with `gravis:curse_of_wasteland` on it. It saves the carrier like a
vanilla totem but is not consumed; it goes on a three-minute cooldown
instead. The cooldown is stored in `gravis-wasteland.json`, not on the
item, so a relog or a death cannot reset it. On death it is lifted out
of the inventory before the drop and handed back on respawn, so the owner
never loses it. The totem is the owner's alone (`GFix0`); everyone else
holding it gets the curse.

The curse is a real enchantment and is in the `minecraft:curse` tag, so
the tooltip paints it red like the vanilla curses. Anyone except the
owner who carries the totem anywhere in their inventory gets Darkness
and Wither.

**The client.** Non-owners do not see their XYZ in F3 while under the
floor. The vanilla debug entries are cancelled, and BetterF3's own
`coords` module and `chunk_file` line are hidden too, so the rule holds
with BetterF3 installed. There is no loading screen to hide: the fall
never leaves the world.

**Commands.**

| Command | Who | Effect |
| --- | --- | --- |
| `/wasteland` | anyone | status: floor depth, spawn, owner flag |
| `/wasteland spawn` | owner | set the spawn to where you stand |
| `/wasteland totem` | owner | hand yourself the totem again |

**Storage.** `gravis-wasteland.json` in the world root holds the spawn,
the totem-granted flag, the pending-totem set, the first-join set and the
totem cooldowns. It is wiped with the world, which is what makes a season
reset a clean slate.

**Worldgen.** The Wasteland is a datapack override of the vanilla
Overworld plus four small mixins:

- `data/minecraft/dimension_type/overworld.json` — `min_y=-576`,
  `height=960`, `logical_height=960`; black sky colour.
- `data/minecraft/worldgen/noise_settings/overworld.json` — the vanilla
  settings with `noise.min_y/height` widened, the vanilla `final_density`
  wrapped in a `range_choice` (vanilla above `-64`, the 300-block air
  shaft, the Wasteland density below), and the vanilla surface rules kept
  verbatim behind a biome-gated mud rule and an absolute bedrock floor at
  `-64`.
- `MultiNoiseBiomeSourceMixin` hands out `gravis:wasteland` for blocks
  below the floor. `BiomeSourceMixin` adds that biome to the Overworld's
  declared set, without which the chunk generator drops every ore and
  spike. `AquiferSamplerMixin` forces every fluid pocket under the floor
  to air, so there is no lava or water anywhere in the Wasteland.
- `WastelandFeatures` registers the pale-oak spikes, the one feature JSON
  cannot express.

The terrain is a y-gradient plus a broad `wasteland_hills` noise and a
finer `wasteland_terrain` noise, so the surface rolls by tens of blocks
instead of sitting at one depth. The biome is an empty-spawner,
no-precipitation biome with black fog; it runs two narrow canyon/ravine
carvers and places the ore features (25% fewer Overworld ores, 25% more
ancient debris than the Nether).

**Config.** `wastelandEnabled` turns the controller off (spawn, buffs,
build lock, totem); the worldgen itself is baked into the world and stays.
`wastelandOwnerName` is the hard owner check (default `GFix0`);
`wastelandOwnerPermission` is an optional extra LuckPerms grant;
`wastelandOwnerSpawn` controls the first-join and death teleport.

### Caches

A few small ruins with a chest are dropped at random on the deep surface —
three by default — and refreshed every 168 hours
(`wastelandCachesEnabled`, `wastelandCacheCount`,
`wastelandCacheIntervalHours`, `wastelandCacheRadius`). The previous set
is cleared before the new one is placed, so old chests do not pile up.
The loot is a fixed pool: diamonds, netherite scrap, golden and enchanted
golden apples, experience bottles, emeralds, iron, ancient debris, and
sometimes an **Ascender** — a firework-labelled item that grants
levitation and slow falling, one way out of the deep that is not a
300-block staircase. Positions and the timer live in
`gravis-caches.json` in the world root. `/caches` prints the timer,
`/caches refresh` forces a set (owner or console).

**Self-test.** `GRAVIS_WASTELAND_SELFTEST=1` makes the server check the
Overworld height, the item and curse registries, the totem stack, the
bedrock floor, the air band, the surface band and the biome on startup,
and log one line per check.

## In-game reports

`/report <player> <reason>` files a normal support ticket on the website,
authored by the reporter's Gravis account, with the reporter's dimension
and coordinates. Staff read it in the usual support inbox; the player gets
a clickable `gfix.dev/support/<id>` link and follows the answer there. One
report per account per `reportCooldownSeconds` (default 60), at least a
few words of reason, and the ticket contents are never logged.

This is the only place where the game writes into the site's tables, so
the database user in `config/gravis.json` needs two extra grants:

```sql
GRANT INSERT ON gravis.tickets TO 'gravisauth'@'localhost';
GRANT INSERT ON gravis.ticket_messages TO 'gravisauth'@'localhost';
```

`reportEnabled` turns the command off; without the grants it answers with
a message pointing at the site instead of a stack trace.

### The huts

One hand-built structure, `gravis:wasteland_hut`, is placed **once per
world for each owner** in `wastelandHuts` (owner, `x`, `z`, `wasteland`,
`amethyst`). The owner's hut is the deep Wasteland one at `-9200` /
`4200`, Y from `Wasteland.terrainY`. The other three (`polkso`,
`KzRomaKz`, `15TACOS15`) are on the normal Overworld surface, roughly
ten thousand blocks out and at separate bearings. A surface
coordinate is only a request: the noise biome source is sampled (no
chunk generation) in rings up to 1536 blocks for the nearest column
that is not ocean or river, then the hut's box is cleared and up to four
layers of dirt are grown under any water column. A placed hut never
moves on restart or after a config edit; delete its entry in
`gravis-structures.json` (or the whole file) to place it at a new
request, which is also what a wipe does by starting the world over.

The template is the cleaned `wasteland_hut.nbt` in the server-only data
mod (`data/gravis/structure/wasteland_hut.nbt`); the structure block that
was used to save it has been stripped.

Chests and barrels are saved **empty**; after placement they get loot
tables and a fresh seed each, so they roll on first open. Roles go by
position order: first chest `wasteland_hut_gear` (maxed diamond armour
without Frost Walker and without the amethyst trim, sword/axe/pickaxe/
shovel/hoe, two tridents — Loyalty 3 and Riptide 3 —, black shield,
netherite spear, elytra with Unbreaking 3 + Mending), second
`wasteland_hut_valuables` (diamonds 64-128, netherite, 128-192 golden
apples, 80 ender pearls (5 stacks of 16), always 4 shulkers, 10-16
netherite upgrade templates, 12 eyes of ender), third
`wasteland_hut_food` (3 stacks golden
carrots, 9 stacks bottles o' enchanting), every other chest
`wasteland_hut_supplies` (256-320 cobwebs), first barrel
`wasteland_hut_barrel` (mace Density V + Wind Burst II, mace Breach IV,
10 stacks breeze rods, beef, ender chests, 3 stacks of flight-duration-3
fireworks). `amethyst: true` (only the owner) drops one amethyst shard
into the gear chest.

Each hut also hides a `minecraft:lodestone` three blocks under its
centre. Every owner gets one `minecraft:compass` bound to that lodestone
**once per season**, granted on join; it is not re-created if lost. The
block is required: the vanilla tracker clears itself when the point of
interest is gone. State lives in `gravis-structures.json` (per-owner
position, lodestone and `compassGiven`); delete it with the world to
place the huts again.

## Hidden players in tab completion

Chat completion is computed on the client, from the command tree the server
synced, so a server-side filter never sees the keystrokes. `gravis-hide`
sends its hidden players with `listed = false`; `ClientCommandSourceMixin`
drops exactly those names from `getPlayerNames`, which is what feeds every
player argument (`/tp`, `/msg`, `/effect`, ...). Vanilla clients still get
the suggestion — the fix lives in this mod.

## Server setup

`config/gravis.json` (an existing `config/gravisauth.json` is copied over on
the first start, so an upgrade keeps its database credentials):

```json
{
  "enabled": true,
  "loginTimeoutSeconds": 120,
  "requireMod": true,
  "modCheckSeconds": 8,
  "enforceVersion": true,
  "maxAttempts": 3,
  "throttleAttempts": 10,
  "throttleMinutes": 10,
  "tokenLifetimeDays": 30,
  "endOpenAt": "2026-11-19T18:00:00Z",
  "firstJoinWelcome": true,
  "updateCheck": true,
  "wastelandEnabled": true,
  "wastelandOwnerName": "GFix0",
  "wastelandOwnerPermission": "gravis.wasteland.owner",
  "wastelandOwnerSpawn": true,
  "database": {
    "host": "127.0.0.1",
    "port": 3306,
    "database": "gravis",
    "username": "gravisauth",
    "password": "..."
  }
}
```

The database user kept its pre-rename name `gravisauth`. It needs `SELECT`
on `gravis.users` and `SELECT, INSERT, UPDATE, DELETE` on
`gravis.auth_tokens`. Create the table with `docs/auth_tokens.sql`:

```sql
GRANT SELECT ON gravis.users TO 'gravisauth'@'localhost';
GRANT SELECT, INSERT, UPDATE, DELETE
  ON gravis.auth_tokens TO 'gravisauth'@'localhost';
GRANT INSERT ON gravis.tickets TO 'gravisauth'@'localhost';
GRANT INSERT ON gravis.ticket_messages TO 'gravisauth'@'localhost';
```

The last two are for in-game `/report`; without them the command still
runs and answers that the ticket could not be saved.

The mod bundles the MariaDB JDBC driver and bcrypt, so nothing else has to
be installed.

### Version enforcement

The client sends its build and the handshake protocol it speaks
(`version:<build>#<protocol>`) before any credential. What the server
refuses on is `Gravis.PROTOCOL`, not the build: most releases change
nothing on the wire, and kicking an older build for that is how players end
up outside with no idea why. When the protocols differ and `enforceVersion`
is on, the connection is refused with `versionMismatchMessage` (`%s` is the
client build, the second `%s` the server's) plus a clickable download link.
Builds before 1.1.9 send no protocol number and are read as protocol 1, so
they keep joining. Raise `PROTOCOL` only when an older client would misread
the handshake, and bump `mod_version` for every published jar.

### The End gate

`endOpenAt` holds an ISO-8601 instant in UTC, for example
`2026-11-19T18:00:00Z`. Until it passes, `EndPortalBlock#onEntityCollision`
is cancelled: the frame can still be found, filled with eyes and lit, but
walking in (or throwing an ender pearl in) does nothing. The gate opens by
itself when the clock passes the date, no restart needed. An empty value
means the End is open. Staff with `gravis.end.bypass` (LuckPerms) or
permission level 2 and above walk through, so the arena can be checked
before the players get in.

### Commands

- `/gravis` or `/gravis whoami` — the Gravis account and UUID attached to
  the session, plus the End status.
- `/gravis end` — the End status.
- `/gravis accounts` — every online player and the Gravis account behind
  them (level 2 and above).

### First join and updates

`firstJoinWelcome` shows a title and a few chat lines the first time a
player joins a season (read from the vanilla quit counter, so a wiped
player data file counts as new). `updateCheck` makes the client ask
`https://gfix.dev/downloads/gravis-latest.txt` once per launch and announce
a newer build with the download link.

The answer is pushed where it cannot be missed, because the old version was
only visible on the login screen — which most players never see until they
are already joining. A toast appears as soon as the check returns, drawn
over whatever screen is open; the same line stays in the title screen's
top-left corner for as long as the build is out of date; the login screen
keeps it in its bottom-left corner; and a player already in the world gets
it in chat, once per launch. Only a build *newer* than the running one is
announced — a server rolled back to an older jar is not an "update".

The server also announces its build and protocol right before the login
challenge (`serverversion:`, `serverprotocol:`). A client that knows the
messages compares the protocol with its own and, when they differ, says so
on the login screen instead of showing "Signing in…" until the kick lands.
A different build is shown in yellow and let through. A client that
predates the messages ignores them, so the handshake stays compatible in
both directions. If the connection dies mid-handshake, the screen unlocks
the form and says why rather than leaving it disabled on a dead socket.

### Installing an update

Announcing a new build was not enough: the player still had to fetch it by
hand, and the ones who did not simply could not join. From 1.2.0 the client
installs it.

The window that opens over the title screen offers "Update now". The client
downloads `gravis-<version>.jar` next to the running jar as
`gravis-<version>.jar.pending`, checks it against the published
`gravis-<version>.jar.sha256`, and starts
`mod.gfix.dev.gravis.update.Updater` from a copy of its own class file.

It has to be a separate process. Windows keeps the jar the JVM was started
from locked until the process exits — `Files.move` and `Files.delete` both
fail with "being used by another process" — so a running mod cannot replace
itself, and staging the new jar beside the old one would only produce two
jars with the same mod id on the next start. The helper waits for the game
to exit, moves the staged jar into place, deletes the old one and exits.
The game closes itself right after arming the helper; the next start is on
the new build.

Two jars with the same mod id are a hard Fabric crash, so when the old jar
cannot be removed the helper deletes the new one instead and the player
stays on the build they had. Everything it does goes to
`logs/gravis-update.log`.

The game cannot restart itself: Windows does not expose the launch command
line to the JVM (`ProcessHandle.Info.commandLine()` and `arguments()` are
both empty), so there is nothing reliable to re-exec. Closing and pressing
Play in the launcher is the last step, and the launcher is already open.

## Client setup

A vanilla client cannot join: the server requires Fabric Loader and Fabric
API, and the registry contents include modded entries. Install:

1. **Fabric Loader 0.19.3 or newer** for 1.21.11 (0.20.1 is the current
   build; the mod declares `>=0.19.3`, so anything newer works too).
2. **Fabric API** `0.141.6+1.21.11` in `.minecraft/mods`.
3. **`gravis-1.1.4.jar`** in `.minecraft/mods` (the same jar the
   server uses).
4. Optional: **Mod Menu** `17.0.1` in `.minecraft/mods` for the account
   manager described above.

The Minecraft account name no longer matters; the Gravis account decides the
in-game name and UUID. Rename yourself on the website and the change applies
the next time you join.

> A client without the mod is disconnected within a second or two with
> "You need to have Gravis installed to join the server" instead of
> sitting on "Connecting to the server..." until the login timeout. The
> server recognises the client by the `gravis:auth` channel it
> announces when the configuration phase starts.

> The server sends a small keepalive every 10 seconds while a login is
> pending, so the connection no longer drops after the vanilla 30-second
> read timeout. Pressing Escape cancels the login and returns to the
> server list.

## Building

```
./gradlew build
```

Output: `build/libs/gravis-1.1.4.jar`. LuckPerms is `compileOnly`;
it must be present on the server, never bundled.

### Testing two accounts locally

```
./gradlew runClient      # run/  , saved login for one account
./gradlew runClient2     # run2/ , saved login for a second account
```

Both clients need the same mod set; copy `run/mods/*.jar` into `run2/mods/`
the first time, otherwise the server's `carpet-shadow` registry entry is
unknown to the second client and it is disconnected.

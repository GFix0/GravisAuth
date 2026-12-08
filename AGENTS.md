# AGENTS.md

Instructions for AI agents and people working on the Gravis mod.

## What this is

A Fabric mod for Minecraft **1.21.11**, client and server. It is the
server-side auth bridge for `gfix.dev` (registration, login, 2FA, password
recovery, remembered login, account manager), plus skins, teams/parties,
moderation, the orbital-strike perk, update delivery and **the Wasteland**.

The website repo is **separate** (`D:\Projects\Gravis`, PHP). Both repos
have GitHub remotes and are pushed: this mod is
`https://github.com/GFix0/GravisAuth.git` (`origin/master`), the site is
`https://github.com/GFix0/Gravis.git`.

## Stack

- Java 21 target, built with **JDK 25** (`C:\Users\gfix0\.jdks\azul-25.0.4.1`)
  and Gradle 9.7 / Loom 1.18.
- Fabric Loader `0.19.3`, Fabric API `0.141.6+1.21.11`, Yarn
  `1.21.11+build.6`.
- LuckPerms is `compileOnly`: it is present on the server, never bundled.
- `splitEnvironmentSourceSets()`: `src/main` (common/server), `src/client`
  (client entrypoint and client mixins).
- Mod datapacks under `src/main/resources/data/` override vanilla data.
- No JUnit suite. The Wasteland has an env-gated self-test on startup.

## Build and run

```powershell
$env:JAVA_HOME = "C:\Users\gfix0\.jdks\azul-25.0.4.1"
.\gradlew.bat build --console=plain
```

Output: `build/libs/gravis-<version>.jar` (version in `gradle.properties`).

```powershell
.\gradlew.bat runServer     # dev server on run/
.\gradlew.bat runClient     # client on run/
.\gradlew.bat runClient2    # second client on run2/
```

`run/server.properties` is a local test server: `online-mode=false`,
port `25565`, RCON `25575` with password `devtest` (dev only). The Prism
instance used for a real-client check is `1.21.11 (No banned mods v2)`.

Wasteland self-test:

```powershell
$env:GRAVIS_WASTELAND_SELFTEST = "1"
.\gradlew.bat runServer --console=plain
```

## Layout

- `src/main/java/mod/gfix/dev/gravis/world/wasteland/` — `Wasteland`,
  `WastelandTotem`, `WastelandFeatures`, `WastelandSelfTest`, payload.
- `src/main/java/mod/gfix/dev/gravis/mixin/` — common mixins and
  `gravis.mixins.json`.
- `src/client/` — client entrypoint, `WastelandClient`, client mixins and
  `gravis.client.mixins.json`.
- `src/main/resources/data/minecraft/` — overrides of the vanilla
  `dimension_type/overworld.json` and `worldgen/noise_settings/overworld.json`.
- `src/main/resources/data/gravis/` — Wasteland biome, carvers, ores,
  spikes, noise, `minecraft:curse` tag.
- `run/`, `run2/` — dev worlds and configs, gitignored. Never commit
  secrets or credentials.
- `docs/` — SQL helpers. `scripts/stop.sh` + `scripts/restart.sh` — prod
  RCON wrappers (the fallback needs root).

## The Wasteland (1.3.0)

One Overworld, **not** a second dimension. Above `y=-64` the world is
vanilla; below it is the Wasteland.

- Dimension type: `min_y=-576`, `height=960`, `logical_height=960`.
- Noise settings: vanilla `final_density` for `y >= -64`; forced air in
  `[-364, -64)` (**300-block gap**); Wasteland density below.
- Surface rules: biome-gated mud / packed mud, a **gated** bedrock floor at
  `-64..-59`, then the vanilla sequence verbatim.
- Terrain: rolling mud hills over deepslate (`wasteland_hills` +
  `wasteland_terrain`), two narrow canyon/ravine carvers, ores, tall /
  medium / short pale-oak spikes.
- No lava or water anywhere below the floor.
- Owner: `wastelandOwnerName` (default `GFix0`) or the LuckPerms node
  `gravis.wasteland.owner`; singleplayer always.
- Non-owners below the floor are forced into **adventure mode** (native
  break/place refusal); their real mode is saved, restored on exit and
  persisted in `gravis-wasteland.json`.
- The bottom is a real void: a hole in the floor bedrock drops the player
  out of the world; nothing catches them.
- The Totem cancels a normal death (3-minute cooldown), is lifted out
  before `PlayerInventory#dropAll` and returned on respawn/join.
- Commands: `/wasteland`, `/wasteland spawn`, `/wasteland totem`.
  **There is no `/wasteland enter` or `/wasteland out`.**

### Nether portals

- `PortalForcerMixin` redirects `ServerWorld#getBottomY` inside
  `PortalForcer#createPortal` to `Wasteland.ROOF_Y` (-64) when the
  destination is the Overworld. Vanilla scans from the surface down to
  the world bottom, and the Wasteland surface at ~-400 is a valid 2x3
  spot, so a Nether portal could be built there instead of the surface.
- With the clamp the scan stops at the Overworld floor; if nothing is
  found above it, vanilla's fallback platform (`y >= 70`) is used.
- Existing Wasteland portals are untouched: break the destination
  portal to force a fresh one above the floor.
- Cave destinations are still possible (vanilla behaviour); the clamp
  only removes the Wasteland.

### Worldgen gotchas (do not regress)

- Mod datapacks override vanilla data. Verify with a **fresh world** and
  the self-test; never assume an existing world picks up a JSON change.
- `MultiNoiseBiomeSource.getBiome` takes **biome quart** coordinates, not
  blocks. Use `BiomeCoords.fromBlock(Wasteland.ROOF_Y)`.
- `BiomeSource.getBiomes()` must include `gravis:wasteland`, otherwise
  `generateFeatures` drops every ore and spike.
- Aquifers fill air pockets below `-54` with lava. Force them to air below
  `-64`, and keep the carvers' `lava_level` below the world.
- `minecraft:vertical_gradient` is true at and **below** its `from` anchor;
  gate the `-64` bedrock band with `minecraft:y_above`.
- `noise.min_y/height` and the dimension type must agree. Keep `min_y`
  divisible by 8 so the vanilla interpolation cells stay aligned.
- `terrainY()` and the spike feature start at `ROOF_Y` and walk down; never
  use the world heightmap (it points at the Overworld surface).

## Orbital strike

`/strike nuke [player]` and `/strike stab [player]` give a one-use fishing
rod named **Nuke** or **Stab**, plain white. The TNT lands on the block
under the crosshair: block clicks use the `BlockHitResult`, air clicks use
a `RaycastContext` with `ShapeType.COLLIDER` (never an `isAir` scan from
the eye, which used to stop on grass or water at the shooter's feet).

- **Nuke**: eight rings, radius 10, 20, … 80, spawned 50 blocks above the
  target with velocity `v = r / 75 * 1.35` outward and `-0.035` down; every
  charge gets fuse 75, so the whole pattern explodes on the same tick.
  Counts per ring: 40, 28, 32, 32, 32, 42, 42, then
  `min(48, round(2r - 1.5 * ring))` — 297 charges per density step;
  `strikeNukeDensity` 2 gives about 595, under `strikeMaxTnt` 640.
- **Stab**: two charges per y, from `target + 10` down 280 blocks, fuse 0,
  no velocity. The column stops at the first block with blast resistance
  `>= 100` (obsidian, bedrock, anvils), so a bunker is not cut open.
- **Line of sight**: `impactY` scans the corridor down from the spawn
  height and returns the highest solid block. If one exists, the whole
  pattern forms at `impact + 1` and explodes there — a roof takes the hit
  instead of the charges appearing beneath it. Corridor heights: 50 for a
  nuke, 10 for a stab. Grass, flowers, snow layers and water do not block
  (`BlockState#isSolidBlock`). Do not extend the corridor to the world top:
  the Overworld floor at `-64` would swallow every Wasteland strike.
- Rods keep the normal 64 max durability but spawn with 63 damage (one
  point left) and break via `ItemStack#damage`; `strike_used` is set first
  and a rod carrying it never fires (creative keeps it alive). No glint and
  no enchantment look. Do not go back to `decrement`.
- No cooldown: polkso asked for none on any rod. Do not reintroduce
  `UseCooldownComponent` or a timestamp map; one-use durability plus the
  quota is the limit.
- 128 Nuke + 128 Stab + **128 Cannon** rods per player per rolling 2 days,
  persisted in `gravis-strike.json`. Each rod is one use.
- `/strike info` reports the remaining budget for all three flavours and
  the wait for the next slot; it prunes expired entries in memory but
  never writes.
- **Cannon**: the datapack's 1296 charged skulls. 12x12 grid from -1.65 to
  1.65 step 0.3, 9 layers with
  `y = -(0.8 + 0.4 * hypot(x, z) + 1.2 * layer)`, spawned at `target + 70`
  (clamped to the top). Use
  `new WitherSkullEntity(EntityType.WITHER_SKULL, world)` +
  `setPosition` + `setVelocity` + `setCharged(true)`; the
  `(World, LivingEntity, Vec3d)` constructor NPEs on a null owner.
  `strikeCannonMaxSkulls` (1296) caps it, `strikeCannonLimit` (3) bills it.
- The nuke no longer adds a `Beam`; only the stab's 12-tick flash remains.
  `GRAVIS_STRIKE_SELFTEST=1` fires one cannon at 20000/350/20000 and logs
  `cannon spawned=1296 chargedFlag=true`.

## Performance notes

- The dimension is 960 tall, so the noise router has 2.5x the cells of a
  vanilla world. The 300-block gap is cheap: `final_density` is a
  `range_choice` on y and returns `-1.0` for `[-364, -64)` without
  evaluating the terrain noise.
- `gravis:wasteland_hills` is 2D (`y_scale: 0.0`) and is wrapped in
  `minecraft:cache_2d`; without the cache it is sampled once per 3D cell,
  i.e. 27 times per column cell in the Wasteland band.
- `Wasteland.tick` iterates `world.getPlayers()` directly; it used to copy
  the list twice per tick.
- C2ME is enabled on prod (`c2me-fabric-mc1.21.11-0.3.6.0.0.jar`). One
  module disables itself (chunk serializer vs Architectury); the rest
  initializes. Rollback is renaming the jar back to `.disabled` and a
  restart. `sync-chunk-writes=true`, view/simulation distance 8.
- If a future season is wiped anyway, dropping `min_y` from -576 (the
  Wasteland body ends around -485) to about -448 removes 128 blocks of
  column with no visible change.
- The y-cut prototype (branch `ycut-dev`, `1.5.1-dev`) was tested and is
  not a win: the `getChunkBlocking` on the server thread was a scheduled
  function, not worldgen, and the `range_choice` per-cell sampling costs
  more than the skipped surface noise. Do not ship it; the separate
  Wasteland dimension remains the structural fix.

## Wasteland caches

`WastelandCaches` places `wastelandCacheCount` (3) small chest ruins at
random on the deep surface, clears the previous set first, and stores
positions + `nextRefresh` in `gravis-caches.json`. The interval is
`wastelandCacheIntervalHours` (168), the search radius is
`wastelandCacheRadius` (1500). `/caches` prints the timer, `/caches
refresh` forces a set for the owner or the console. Loot includes the
**Ascender** (`gravis_ascender` on a firework rocket): levitation 10 s +
slow falling 30 s, consumed on use, no vanilla rocket behaviour because it
has no Fireworks component. `Wasteland.terrainY` is the surface finder —
do not use the heightmap.

## Wasteland hut

`WastelandStructures` places **one hut per owner** once per world, one per
tick after a 2 s delay. The list is `wastelandHuts` in the config: `owner`,
`x`, `z`, `wasteland`, `amethyst`. Defaults: `GFix0` in the deep Wasteland
at -2275 / 1040 (Y from `Wasteland.terrainY`), `polkso` at 2445 / 530,
`KzRomaKz` at -625 / -2420 and `15TACOS15` at 245 / 2490 on the normal
Overworld surface. The surface entries are requests, not fixed spots: the
noise biome source (cheap, no chunk generation) walks rings up to 1536
blocks for the nearest column that is neither ocean nor river, then the
chunk is generated once, the hut box is cleared and up to four layers of
dirt are grown under any water column. Coordinates sit about two and a
half thousand blocks from spawn, close enough to reach on foot. A placed hut is
never moved by a restart or by a config edit: the change takes effect in
the next world, or delete its entry in `gravis-structures.json` (or the
whole file) to re-place it immediately.

The template lives in the server-only data mod:
`src/wastelandData/resources/data/gravis/structure/wasteland_hut.nbt`
(10×9×8, 6 chests, 4 barrels, no structure block; the original save had
one at `[9,0,7]` and it was stripped with a script that also reindexed the
palette).

Chests/barrels are empty in the file. After placement, containers are
sorted by x, y, z and get: 1st chest `wasteland_hut_gear`, 2nd
`wasteland_hut_valuables`, 3rd `wasteland_hut_food`, rest
`wasteland_hut_supplies`, 1st barrel `wasteland_hut_barrel`. The valuables
chest rolls 6 shulker boxes; every supplies chest rolls 5 water buckets
and 5 lava buckets (each bucket is one slot). Each gets
`setLootTable(key, random.nextLong())` so it rolls on first open.
`amethyst: true` (only `GFix0` by default) materialises that chest's gear
roll at placement and puts one `minecraft:amethyst_shard` in the first
free slot. The roll is explicit because `getStack`/`setStack`/`isEmpty`
on a lootable container call `generateLoot` themselves; the first 1.5.4
cut checked slot 0, which rolled the whole chest and left the shard out.
A container that is never opened keeps its table, as before. State is a
per-owner list in `gravis-structures.json` (position, lodestone position,
`compassGiven`); delete the file with the world to place the huts again.

Each hut gets a hidden `minecraft:lodestone` three blocks under its
centre (`origin + size/2, -3`). The vanilla `LodestoneTrackerComponent`
re-checks the point of interest every tick and clears a target with no
lodestone behind it, so the block is required, not decorative. Each owner
is handed a `minecraft:compass` with that tracker once per season, on
join, if the inventory has no compass already bound to that lodestone
(`once per season`: not re-created after a death or a loss). Non-owners
get nothing.

Loot tables are in `src/wastelandData/resources/data/gravis/loot_table/`
and use `set_enchantments`, `set_components` (`base_color: black` for the
shield, `minecraft:fireworks.flight_duration: 3` for the rockets) and
`set_count`. The amethyst Eye trim was removed from the diamond
chestplate in 1.5.4. Verified with `/loot insert` on dev (1.5.7): gear has
14 pieces — armour, sword, axe, pickaxe, shovel, hoe, two tridents
(Loyalty 3 and Riptide 3, both unbreaking 3 + mending), black shield,
netherite spear and an elytra with unbreaking 3 + mending; the sword and
both maces carry fire aspect 2; valuables add 128-192 golden apples,
always 6 shulkers, 10-16 netherite upgrade templates, exactly 12 eyes
of ender and 80 ender pearls (5 stacks of 16); supplies add 256-320
cobwebs (4-5 stacks), 5 water buckets and 5 lava buckets; the barrel
has both maces, 640 breeze rods and
3 stacks of flight-duration-3 fireworks.

## In-game reports

`/report <player> <reason>` inserts into `tickets` and
`ticket_messages` as the reporter's account, with dimension and
coordinates. Only the mod writes to the site's tables, so the database
user needs `INSERT` on both (README setup). Ticket text is never logged;
the log line carries the account and target only. One report per account
per `reportCooldownSeconds` (60).
- **Only polkso may run `/strike`**: `strikeOwnerName` is the hard check,
  same as the Wasteland owner; op level does not pass.
  `strikeOwnerPermission` is an optional second name through LuckPerms.
  Singleplayer counts. The rods are not name-locked: anyone holding a
  Nuke/Stab/Cannon rod may fire it.
- **Giving rods on prod:** `sudo gravis-give-rods [-p player]
  [nuke|stab|cannon ...]` sends `strike <type> <player>` through the console
  socket (default GFix0, all three). The console has no sender, so it
  bypasses the polkso check; the target must be online.

## Unique perks

Per-player rewards are data, not code. `config/gravis-perks.json` maps a
name, a UUID or both to a set of perk ids, each with its own settings
object; `PerkRegistry` loads it at startup and re-reads it on
`/perks reload`. The file is created on the first start with the
15TACOS15 preset (`flight` + `teleport`). A malformed file is logged and
treated as empty, never fatal.

Commands: `/perks` (own), `/perks list <player>`, `/perks grant|revoke
<player> <perk>`, `/perks set <player> <perk> <key> <value>`,
`/perks reload`. The admin half needs op level 3, the
`perksAdminPermission` node (`gravis.perks.admin`) or the console.
`perksEnabled=false` stops the ticks and makes `/ptp` refuse without
touching the file. The UUID is filled in on the first real join; Carpet
fake players do not fire `ServerPlayConnectionEvents.JOIN`, so a bot
entry stays name-only.

- `flight` (`FlightPerk`): sets `abilities.allowFlying` and zeroes
  `fallDistance` every tick, and cancels `DamageTypes.FALL` in
  `ALLOW_DAMAGE`. Creative/spectator are untouched; the else branch also
  cleans up a revoked perk or an old player file. Another player's damage
  turns it off for `lockSeconds` (60).
- `teleport` (`TeleportPerk`): `/ptp <x> <y> <z> [world]`, aliases
  `overworld` / `the_nether` / `the_end` or a full id. Costs
  `pearlCost` pearls, has `cooldownSeconds`, refuses the sealed End
  (`EndGate`), refuses `y < Wasteland.ROOF_Y` in the Overworld for
  non-owners, and checks the world's build height. Uses
  `ServerPlayerEntity.teleportTo(TeleportTarget)`; do not swap it for the
  raw `teleport` overload.
- `blocks` (`BlocksPerk`): `/blocks <block> [count]` hands out placeable
  blocks only (`BlockItem`), never items, tools or NBT. The allow set is
  read at start from three vanilla creative tabs - `building_blocks`,
  `colored_blocks`, `natural_blocks` - with
  `ItemGroup#updateEntries`, because a dedicated server never fills those
  stacks on its own; it is then filtered by the deny list in
  `config/gravis-blocks.json` (deny always wins, `*_ore` style wildcards
  allowed). ~807 blocks by default, 64 per command unless the perk's
  `count` setting says otherwise, hard cap 2304 (36 stacks). Every use
  logs `Perk blocks: <name> <id> x<count>`. Never add Functional or
  Operator: ores, storage blocks and `spawner`/`command_block`/`bedrock`
  live there.
- `health` (`HealthPerk`): a persistent `gravis:perk_health` modifier on
  `MAX_HEALTH`, `maxHealth - 20` (default 40 total). Removed when the perk
  is gone. Not assigned by default.
- `PvpLock`: one "last hit" timestamp per victim from
  `ServerLivingEntityEvents.AFTER_DAMAGE`, cleared on respawn; each perk
  reads it with its own window. Any player-caused damage counts.

Keep all of it after the `isDedicatedServer()` gate: a client must not
register the commands, the tick or the damage listener.

## The Blacksmith's sight (1.7.0)

`/sight` is the owner's panopticon, deliberately bounded:

- `players` - who is online, dimension and the **512-block region cell**
  (32x32 chunks, the .mca grid). Never exact coordinates. Players the
  hide mod covers are marked `veiled` (absent from tab/count/messages/
  suggestions) and `unseen` when the body is invisible too.
- `inv <player>` - inventory (slots, armour, offhand) only within
  `sightInventoryChunks` (default 16 = 256 blocks) and the same world.
- `log [count]` / `creative [count]` - the newest record lines.

Holders come from `sightHolders` in `config/gravis.json` (default
`GFix0`); the console and the Wasteland owner always pass, **ops do
not**. `requires` is re-checked at runtime (`allowed`) because
`execute as <player>` maps the entity after parsing, which would
otherwise let a parsed-but-wrong source through.

The record is `logs/gravis-sight-YYYY-MM-DD.jsonl`, one JSON object per
line, written by `SightLog`: `command` (mixin on
`CommandManager#parseAndExecute`, so console and RCON are included),
`creative` (mixin on `ServerPlayNetworkHandler#onCreativeInventoryAction`
- the only path by which an item appears from nothing) and `sight`
(every peek is itself recorded). Arguments of `login`/`register`/
`password` style commands are stored as `****`. Retention is
`sightLogDays` (30), pruned on start. Keep it on disk, never in the site
DB, and never dump inventory NBT into it.

## End gate

`/theend` (console, game masters level 2, or the Wasteland owner) prints
or changes the gate: `status`, `open`, `close`, `auto`. `auto` follows
`endOpenAt` from `config/gravis.json`; a manual choice is written to
`world/gravis-endgate.json` and survives restarts, so a wipe resets it to
the schedule. `/gravis end` and `/gravis whoami` print the same status.
The gate only refuses the teleport, so the frame can still be built and
lit.

## Debug HUD coordinates

The owner flag arrives on `gravis:wasteland`; the client stores it in
`WastelandClient`, and `hideCoordinates()` is true for a non-owner below
`y=-64`. Vanilla: `PlayerPositionDebugHudEntryMixin` and
`PlayerSectionPositionDebugHudEntryMixin` cancel those two entries.

**BetterF3 replaces the F3 screen with its own modules**, so the vanilla
mixins never see the coordinate lines there. `BetterF3BaseModuleMixin`
is a `@Pseudo` mixin on `BaseModule#linesFormatted` that switches off the
`*_coords` lines and `chunk_file` (which names the exact chunk via
`r.X.Z.mca`). It uses reflection, not `@Shadow`, so a BetterF3 update
that renames a field leaves the lines visible instead of crashing the
client. The original `enabled` value is restored when the player leaves
the Wasteland. Other client HUD mods (Xaero, MiniHUD) are outside this.

## Environment split (client vs dedicated)

The mod is installed on clients and on the server, and the two must not
share behaviour:

- `Gravis.isDedicatedServer()` (`FabricLoader.getEnvironmentType() ==
  SERVER`) is the gate. In `Gravis.onInitialize`, a client registers the
  payload types (`GravisNetworking.initializeTypes()`), logs
  `Gravis: client install, server features stay off.` and returns. Every
  server initializer (auth, DB, commands, teams, moderation, strike,
  reports, Wasteland, caches) is registered only after that gate.
- Never register a server command or event before the gate, and never
  assume the integrated server is a server. Singleplayer is CLIENT.
- **All of `src/wastelandData/resources/data` belongs to a nested mod**
  (`gravis-wasteland-data`, `environment: server`). It is built by the
  `wastelandDataJar` task, nested by the `jar` task into
  `META-INF/jars/…` and listed in `fabric.mod.json` `jars`. Do not move
  those files back into `src/main/resources`: a client would then load
  the deep Overworld and the Wasteland in singleplayer.
- In dev runs the main jar is not used, so the same nested jar is put on
  the classpath with `modRuntimeOnly`; Fabric applies the same
  environment filter, which makes `runServer`/`runClient` a real test.
- The worldgen mixins check `isDedicatedServer()` at the injection head.
  Do not gate them on `CONFIG.enabled`: the data pack loads on any
  dedicated server, so the biome hook must run there too.
- **Static registries are the exception to the gate.** The totem item
  (`WastelandTotem.TOTEM`) and the spike feature (`WastelandFeatures`)
  are `Registry.register` entries: the server sends its static registries
  to the client during the configuration phase, and Fabric drops the
  connection with `Registry remapping failed!` when the client is missing
  one. `Gravis.onInitialize` calls `WastelandFeatures.initialize()` and
  `WastelandTotem.register()` before the `isDedicatedServer()` return;
  only the event hooks stay behind the gate. Never move a
  `Registry.register` behind it.

## Testing

- Self-test checks: floor `-576`, height `960`, bedrock at `-64`, the
  300-block air band, surface band, biome, totem and curse.
- Live checks on the dev server: `forceload`, `/tp` a second account,
  `/fill ... replace` counts for ores/spikes/fluids.
- Client check: Prism instance → `localhost:25565`.
- Website tests are separate: `D:\Projects\Gravis`, `bash tests/run.sh`.

## Rules

- Ask before `sudo` or `rm`; the owner pastes root steps himself. Never
  ask for or print database, SMTP, private keys, tokens or passwords.
- Never `Move-Item` or `Remove-Item -Recurse` on folders containing
  junctions; use `cmd /c move`, `cmd /c rmdir` or `gravis restore`.
- This repo is local. Do not push it; the site repo is the one pushed.
- Prod: 2 vCPU, 12 GB RAM, 8 GB heap, port `25500`, RCON `25501`,
  `online-mode=false`. Use `scripts/stop.sh` / `scripts/restart.sh`
  (they warn players with the 10-second "Server Restart..." title).
  `restart.sh` needs no sudo while the server is running; its start
  path (the unit inactive after a wipe) still needs root.
- 1.3.0 deploy needs a **fresh season** (worldgen is in `level.dat`), the
  new jar, and deleting `gravis-wasteland.json` and `gravis-strike.json`;
  grant `gravis.wasteland.owner` to GFix0 (only `/strike` is name-locked to
  polkso; rods work for any holder, no node needed). If `config/gravis.json` predates the perk,
  delete its `strike*` keys: Gson lays the file over the class defaults, so
  an old `"strikeCooldownSeconds": 30` overrides the new 10 s.
- `/report` needs `INSERT` on `tickets` and `ticket_messages` for the
  database user; see README setup.
- Season ops live in `deploy/`: `backup-world.sh` (root, weekly world tar,
  keeps 4), `gravis-world-backup.cron`, and `minecraft-timeout.conf`
  (`TimeoutStopSec=45`, `SendSIGKILL=yes`) for the spark shutdown hang.
  Install with root: script to `/usr/local/bin`, cron to `/etc/cron.d`,
  drop-in to `/etc/systemd/system/minecraft.service.d/`, then
  `systemctl daemon-reload`. The script is verified with a fake world and
  keeps exactly `GRAVIS_BACKUP_KEEP` archives.
- The opening toolkit: `deploy/gravis-open` (Python; `status`, `preflight`,
  `open` (unlock), `season`, `close [--maintenance]`, `restart`, `console`,
  `console-send` and `web-run`), `gravis-open.service` (oneshot, runs
  `web-run`), `gravis-open.sudoers` (only the exact `status --json`,
  `preflight --json`, `console --json`, `console-send --json` and
  `systemctl start --no-block gravis-open.service` lines) and
  `install-gravis-open.sh` (root; installs the helper to
  `/usr/local/sbin`, the unit, the sudo rule and `/var/lib/gravis-open`
  1770 root:www-data). The web panel is `/admin/server` in the site repo;
  it writes `request.json` (mode, countdown + message), `console.json` or
  `motd.json` and starts/uses the helper, so no argument from PHP ever
  reaches a shell. `open` only restores the full whitelist (from verified
  site accounts, same UUID v5 as `opening.sh`) and reloads or starts the
  server; it does not touch the MOTD and does not restart a running
  server. `season` is the full opening: whitelist + open MOTD + announce +
  restart. `close --maintenance` builds a staff whitelist from site roles
  `admin`/`support` plus the configured game owner, writes the maintenance
  MOTD (applies at the next start) and kicks everyone else; plain `close`
  stops the service; `restart` restarts with the current
  `server.properties`. MOTDs come from `/var/lib/gravis-open/motd.json`
  (`open`, `maintenance`), then `/etc/gravis/open.env`, then the defaults;
  the panel shows the active `server.properties` value and edits the JSON.
  `status --json` carries `helper_version` (v3), `capabilities`, `motd`
  and `motd_config`, which the panel checks before offering an action. The
  helper is staged in `/opt/minecraft/scripts/` (admin) but the installed
  copy must stay root-owned; re-run the installer after every helper
  change. World wipes are not exposed in the panel; they stay in
  `wipe-season.sh`.
- Moderation: no permanent bans; max 30 days for very bad chat, max 7 days
  for cheating; spawn camping over 10 minutes; 3 warnings = 3–30 day ban;
  warnings expire after 30 days. Possessing a cheat in the pack is a
  violation on its own. CPVP (crystal PvP) is banned; the first offence
  is a warning, then the normal three-warning ladder.
- Keep GrimAC alert-only (jar `.disabled`) and Carpet Shadow Legacy
  installed. The hide-mod rules are fixed: no join/leave/death messages,
  not in tab or player count, permanent invisibility without bubbles.
- `/party` is temporary, nameless, members leave on logout, and the team
  auto-deletes when the last member leaves.

## Current state (2026-12-05)

- **1.5.9** valuables: 80 ender pearls (5 stacks of 16), up from a
  16-32 roll. Ender pearls stack to 16, so 5 stacks is 80, not 320.
- **1.5.8** moves the hut defaults from ~30k to ~10k from spawn:
  `GFix0` -9200 / 4200 (deep Wasteland), `polkso` 9700 / 2100,
  `KzRomaKz` -2500 / -9700, `15TACOS15` 1000 / 10100. The live
  `config/gravis.json` predates the list and has no `wastelandHuts` key,
  so the jar defaults are what the next world gets; the current 30k huts
  stay until the wipe. A placed hut is no longer re-placed by a config
  edit (only by deleting its entry in `gravis-structures.json` or the
  file). Verified on dev with the prod seed
  -3490087055183818679: the two water requests walked to dry land
  (9745/2145 and 1064/10100), the others landed on the spot.
- **1.5.7** hut loot: a second trident (Riptide 3, Unbreaking 3, Mending),
  an elytra (Unbreaking 3 + Mending) in gear, always 4 shulker boxes and
  128-192 golden apples in valuables, and 3 stacks of flight-duration-3
  fireworks in the barrel.
- **1.5.6** makes the Wasteland coordinate hiding work with **BetterF3**:
  its `coords` module and `chunk_file` line are hidden for non-owners
  below the floor, alongside the vanilla entries.
- **1.5.5** fixes the owner's amethyst: the 1.5.4 cut checked the gear
  chest slot with `getStack`, which generated the whole roll and left the
  shard out. The roll is now explicit and the shard goes into a free slot.
- **1.5.4**: four player huts (`wastelandHuts`) at ~30k
  blocks, one per owner; the three non-owner huts are on the normal
  Overworld surface on the nearest dry land, the owner's stays in the deep
  Wasteland. Each hut gets a hidden lodestone under its centre and each
  owner one lodestone compass per season (`compassGiven`). One
  `minecraft:amethyst_shard` in the owner's gear chest; the amethyst Eye
  trim is gone from the chestplate in every hut. Totem cooldown is 3
  minutes.
- **1.5.3** fixes the RCON restart exit: `Runtime.halt(75)` in the
  restart watchdog instead of `System.exit(75)`, so spark's shutdown
  hook can no longer leave the process at status 0. `Restart=on-failure`
  now brings the unit back, and `scripts/restart.sh` works without sudo
  while the server is running.
- **1.5.2** the hut loot adds the netherite spear (sharpness
  5, lunge 3, fire aspect 2, knockback 2, looting 3, unbreaking 3,
  mending), fire aspect 2 on the sword and both maces, 10-16 netherite
  upgrade templates and exactly 12 eyes of ender in valuables, and
  256-320 cobwebs in supplies. Built and dev-verified with `/loot insert`.
- **1.5.1** fixes the client static registry: the totem item and the
  spike feature are registered on both sides before the dedicated-server
  gate, so a 1.5.1 client no longer fails `Registry remapping failed!`.
- **1.5.0** adds the per-player perk registry (`config/gravis-perks.json`,
  `/perks`, flight/teleport/health) with the 15TACOS15 preset.
- The world was wiped on 2026-12-05: the old world is
  `world-season2-20261205`, and the new world uses the 960-high Wasteland
  with the hut at -27657/-397/12657 and role-based loot.
- The y-cut prototype on `ycut-dev` is not shipped (tested, slower).
- 1.4.x added: `/strike info` + sky beam + charge sound, Wasteland caches
  with the Ascender, the hut structure with loot tables, in-game `/report`
  into site tickets, client/server split (client has no server code and no
  worldgen; data lives in the nested server-only `gravis-wasteland-data`
  mod), `deploy/` ops files.
- Site 1.4.2: `/leaderboards` and `/player/<name>` read `world/stats` via
  a 10-minute `admin` cron that mirrors them into `storage/` because
  Apache is confined to `/var/www`.
- Pending root steps: `INSERT` on `tickets` + `ticket_messages` for
  `gravisauth` (`/report`), and installing `deploy/` (backup script,
  weekly cron, `TimeoutStopSec` drop-in).
- The dev server is stopped; `gradlew runServer` is the local check, and
  its config has `enabled=false`, so the DB/auth half is off there while
  commands and the Wasteland still work.

## References

- `README.md` — user-facing behaviour and setup.
- `docs/` — SQL helpers.
- The site repo's `AGENTS.md` and `docs/code-review-*.md` for the web side.
- OpenCode skill `gravis-modding` mirrors this file for sessions outside
  the repo.

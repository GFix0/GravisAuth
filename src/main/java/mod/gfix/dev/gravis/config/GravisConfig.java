package mod.gfix.dev.gravis.config;

import java.util.ArrayList;
import java.util.List;

public class GravisConfig {

    /**
     * Master switch. When false the mod does nothing and the server
     * behaves like a normal offline-mode server.
     */
    public boolean enabled = false;

    /**
     * How long a player may stay in the configuration phase without
     * authenticating before being disconnected.
     */
    public int loginTimeoutSeconds = 120;

    /**
     * Disconnect clients that never registered the Gravis channel.
     *
     * A client with the mod announces {@code gravis:auth} as soon as
     * the configuration phase starts, so a missing channel means the mod
     * is not installed (or is not a Fabric client at all). Without this
     * check a vanilla client just sits on "Connecting to the server..."
     * until the login timeout expires.
     */
    public boolean requireMod = true;

    /**
     * How long the client gets to register its channels before it is
     * treated as missing the mod. One round trip is enough in practice;
     * the window only covers a slow or lossy connection.
     */
    public int modCheckSeconds = 8;

    /**
     * Shown to clients that do not have the mod.
     */
    public String modMissingMessage =
            "You need to have Gravis installed to join the server"
                    + "\nDownload it at https://gfix.dev/mods";

    /**
     * Refuse clients whose handshake the server cannot read.
     *
     * <p>This compares {@link mod.gfix.dev.gravis.Gravis#PROTOCOL}, not
     * the build: most releases change nothing on the wire, and refusing
     * an older build for that is what left players stuck outside with no
     * explanation. The build is still logged.
     */
    public boolean enforceVersion = true;

    /**
     * Shown when the client speaks a different protocol. {@code %s} is
     * the client build, the second {@code %s} the server build. The
     * download link is appended by the server, clickable.
     */
    public String versionMismatchMessage =
            "Your Gravis mod is out of date"
                    + "\nClient: %s, server: %s";

    /**
     * Failed password attempts allowed per connection.
     */
    public int maxAttempts = 3;

    /**
     * Failed attempts allowed per username across connections inside
     * the throttle window.
     */
    public int throttleAttempts = 10;

    public int throttleMinutes = 10;

    /**
     * Lifetime of a remembered-login token. Every use slides the expiry
     * forward by this many days.
     */
    public int tokenLifetimeDays = 30;

    /**
     * ISO-8601 instant (UTC) at which the End opens, for example
     * {@code 2026-11-19T18:00:00Z}. Empty means the End is open.
     *
     * End portals still light up and still accept eyes of ender; only
     * the teleport is refused, so the frame can be built ahead of time.
     */
    public String endOpenAt = "";

    /**
     * Action-bar line shown to a player who walks into a sealed portal.
     */
    public String endBlockedMessage = "The End is sealed until the season opens";

    /**
     * LuckPerms permission that bypasses the seal, so staff can inspect
     * the arena before the players get in. Ops (level 2 and up) bypass
     * as well.
     */
    public String endBypassPermission = "gravis.end.bypass";

    /**
     * How often the action-bar line may repeat while a player stands in
     * the portal.
     */
    public int endMessageCooldownSeconds = 5;

    /**
     * Orbital strike rod. Off leaves both the command and the item inert.
     *
     * <p>This is the perk polkso asked for: a fishing rod that calls TNT
     * down on whatever the crosshair is pointing at. The caps below exist
     * because the mod it replaces spawned 687 TNT entities per click.
     */
    public boolean strikeEnabled = true;

    /**
     * The only account that may run {@code /strike}. This is the hard
     * check, the same way the Wasteland names its owner; op level does
     * not pass, because the command belongs to one player and the dev
     * server shares op between several accounts. Singleplayer always
     * counts, since the world save is already local.
     *
     * <p>The rods are not name-locked: anybody who ends up holding a
     * Nuke/Stab/Cannon rod may fire it.
     */
    public String strikeOwnerName = "polkso";

    /**
     * Optional second way to name the {@code /strike} account through
     * LuckPerms. Leave it to one person: anybody holding this node can
     * run the command. It does not affect who may fire a rod.
     */
    public String strikeOwnerPermission = "gravis.perk.strike";

    /**
     * No strike cooldown any more: polkso asked for the rods to fire as
     * fast as they are used. The one-use durability and the two-day quota
     * are the limits.
     */

    /** Hard cap on TNT entities spawned by one nuke. */
    public int strikeMaxTnt = 640;

    /** How far the rod can reach, in blocks. */
    public double strikeRange = 256.0;

    /**
     * Rings in a nuke: 10, 20, 30... blocks out, every charge on the same
     * fuse. Eight rings are 297 charges at density 1.
     */
    public int strikeNukeRings = 8;

    /**
     * Multiplier on the charges in every nuke ring. 1 is the original
     * sparse pattern (297 charges); 2 doubles it to about 595, which is
     * why {@link #strikeMaxTnt} is 640.
     */
    public int strikeNukeDensity = 2;

    /** Charges per layer in a stab column. The original used two. */
    public int strikeStabCharges = 2;

    /**
     * Ceiling for one stab. The column runs the full world height, which
     * is 960 layers times two charges here; lower this if the host lags.
     */
    public int strikeStabMaxCharges = 2000;

    /** Nuke rods a player may receive per window. Each rod is one use. */
    public int strikeNukeLimit = 128;

    /** Stab rods a player may receive per window. Each rod is one use. */
    public int strikeStabLimit = 128;

    /**
     * Cannon rods a player may receive per window. The cannon is the
     * datapack's 1296 charged wither skulls per shot; each rod is one shot.
     */
    public int strikeCannonLimit = 128;

    /**
     * Ceiling for one cannon shot. The datapack's pattern is 12x12x9 =
     * 1296 charged wither skulls; lower this if the host cannot take it.
     */
    public int strikeCannonMaxSkulls = 1296;

    /** Length of the rolling grant window, in days. */
    public int strikeLimitDays = 2;

    /**
     * Unique perks: per-player abilities kept in
     * {@code config/gravis-perks.json} and managed with {@code /perks}.
     * Turning this off stops the flight and health ticks and makes the
     * teleport command refuse, but leaves the file untouched.
     */
    public boolean perksEnabled = true;

    /**
     * LuckPerms node that may run the admin half of {@code /perks}
     * ({@code grant}, {@code revoke}, {@code reload},
     * {@code list <player>}). Ops level 3 and the console always pass.
     */
    public String perksAdminPermission = "gravis.perks.admin";

    /**
     * In-game {@code /report <player> <reason>} files a normal support
     * ticket on the website, authored by the reporter's account.
     *
     * <p>The database user in {@code config/gravis.json} needs
     * {@code INSERT} on {@code tickets} and {@code ticket_messages}; see
     * the setup section of the README for the exact grants.
     */
    public boolean reportEnabled = true;

    /** Seconds between two reports filed by the same account. */
    public int reportCooldownSeconds = 60;

    /**
     * The Wasteland: the owner's private deep world under the Overworld.
     * Turning this off stops the spawn, the buffs, the build protection
     * and the totem; the terrain itself is part of the Overworld and is
     * already baked into the world.
     */
    public boolean wastelandEnabled = true;

    /**
     * Account name that owns the wasteland: spawn, commands, building and
     * the totem. This is the hard owner check and works on the offline
     * dev server too, where op level 4 is shared by several accounts.
     * Singleplayer always counts as the owner.
     */
    public String wastelandOwnerName = "GFix0";

    /**
     * Optional extra owner through LuckPerms. The name above is always
     * enough; this only exists so ownership can be moved without editing
     * the config. Leave it to one account.
     */
    public String wastelandOwnerPermission = "gravis.wasteland.owner";

    /**
     * Send the owner to the wasteland spawn on their first join of the
     * season and after every death.
     */
    public boolean wastelandOwnerSpawn = true;

    /** Loot caches on the deep surface, refreshed on a timer. */
    public boolean wastelandCachesEnabled = true;

    /** How many caches exist at once. */
    public int wastelandCacheCount = 3;

    /** Hours between cache refreshes. A week by default. */
    public int wastelandCacheIntervalHours = 168;

    /** Random search radius around 0,0 for cache sites, in blocks. */
    public int wastelandCacheRadius = 1500;

    /** Place the hand-built huts once per world. */
    public boolean wastelandHutEnabled = true;

    /** Structure id inside the server-only data mod. */
    public String wastelandHutStructure = "gravis:wasteland_hut";

    /**
     * One hut per player, placed once per world.
     *
     * <p>{@code wasteland} puts the hut on the deep Wasteland surface, where
     * the owner build lock applies. Otherwise the hut goes on the normal
     * Overworld surface, on the nearest dry land, because a random point
     * can be ocean. {@code amethyst} adds one amethyst shard to that hut's
     * gear chest.
     *
     * <p>Coordinates are only a rough position; the surface hunt moves the
     * hut if the spot is water. A placed hut is never moved by a restart
     * or by a config edit; the next world places it at the current value.
     * The defaults sit about two and a half thousand blocks from spawn,
     * close enough to reach on foot but still out of sight of spawn.
     */
    public List<Hut> wastelandHuts = new ArrayList<>(List.of(
            new Hut("GFix0", -2275, 1040, true, true),
            new Hut("polkso", 2445, 530, false, false),
            new Hut("KzRomaKz", -625, -2420, false, false),
            new Hut("15TACOS15", 245, 2490, false, false)
    ));

    /** One hut: its owner, a rough position and its two flags. */
    public static class Hut {
        public String owner = "";
        public int x;
        public int z;
        public boolean wasteland;
        public boolean amethyst;

        public Hut() {
        }

        public Hut(
                String owner,
                int x,
                int z,
                boolean wasteland,
                boolean amethyst
        ) {
            this.owner = owner;
            this.x = x;
            this.z = z;
            this.wasteland = wasteland;
            this.amethyst = amethyst;
        }
    }

    /**
     * Greet players on their very first join.
     */
    public boolean firstJoinWelcome = true;

    public String welcomeTitle = "Welcome to Gravis";
    public String welcomeSubtitle = "Season 1";

    /**
     * Chat lines sent after the title. {@code \n} separates lines.
     */
    public String welcomeMessage =
            "Read the rules at https://gfix.dev/rules"
                    + "\nMods and the client list: https://gfix.dev/mods"
                    + "\nHave fun, and mind the neighbours.";

    /**
     * Client side: ask gfix.dev whether a newer build is published.
     */
    public boolean updateCheck = true;

    public String updateCheckUrl =
            "https://gfix.dev/downloads/gravis-latest.txt";

    /**
     * The Blacksmith's sight ({@code /sight}): who is online and where
     * (512-block cells), inventories only within {@link #sightInventoryChunks},
     * and an append-only record of commands and creative pulls.
     *
     * <p>Holders are matched by name, case-insensitively. The console and
     * the Wasteland owner always pass; an op does not, because this is the
     * Blacksmith's authority rather than a staff tool.
     */
    public List<String> sightHolders = new ArrayList<>(List.of("GFix0"));

    /** Radius, in chunks, within which {@code /sight inv} works. */
    public int sightInventoryChunks = 16;

    /** Days of {@code logs/gravis-sight-*.jsonl} to keep. */
    public int sightLogDays = 30;

    public boolean sightLogCommands = true;

    public boolean sightLogCreative = true;

    public Database database = new Database();

    public static class Database {
        public String host = "127.0.0.1";
        public int port = 3306;
        public String database = "gravis";
        public String username = "gravis";
        public String password = "";
    }
}

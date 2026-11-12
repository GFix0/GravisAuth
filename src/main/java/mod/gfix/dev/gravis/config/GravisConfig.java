package mod.gfix.dev.gravis.config;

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
     * Refuse clients whose mod version differs from the server's.
     *
     * The handshake is versioned for a reason: a client that predates a
     * protocol change would otherwise fail in confusing ways after the
     * play phase starts. Comparing the two versions up front turns that
     * into a clear "update the mod" message.
     */
    public boolean enforceVersion = true;

    /**
     * Shown when the client and the server run different builds.
     * {@code %s} is the client version, the second {@code %s} the server
     * version.
     */
    public String versionMismatchMessage =
            "Your Gravis mod version does not match the server"
                    + "\nClient: %s, server: %s"
                    + "\nUpdate it at https://gfix.dev/mods";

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

    public Database database = new Database();

    public static class Database {
        public String host = "127.0.0.1";
        public int port = 3306;
        public String database = "gravis";
        public String username = "gravis";
        public String password = "";
    }
}

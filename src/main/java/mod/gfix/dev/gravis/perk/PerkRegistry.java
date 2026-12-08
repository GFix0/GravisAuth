package mod.gfix.dev.gravis.perk;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import com.mojang.brigadier.arguments.StringArgumentType;
import mod.gfix.dev.gravis.Gravis;
import mod.gfix.dev.gravis.compat.LuckPermsCompat;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.minecraft.command.permission.Permission;
import net.minecraft.command.permission.PermissionLevel;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.command.CommandManager;
import net.minecraft.server.command.ServerCommandSource;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.text.Text;
import net.minecraft.util.Formatting;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * The unique perks of named players: a small registry that ties an account
 * (by name, UUID, or both) to a set of perk ids and their settings.
 *
 * <p>This exists so a personal reward is data, not code. The Wasteland and
 * the orbital strike each hard-code one owner in {@code gravis.json}; adding
 * a third and a fourth that way means another restart, another key, and a
 * diff for every player. Here the list lives in {@code config/gravis-perks.json}
 * and is managed at runtime with {@code /perks}:
 *
 * <pre>
 * /perks                         your own perks
 * /perks list &lt;player&gt;           one player's perks, by name or UUID
 * /perks grant &lt;player&gt; &lt;perk&gt;   add a perk
 * /perks revoke &lt;player&gt; &lt;perk&gt;  remove a perk
 * /perks reload                  re-read the file after editing it
 * </pre>
 *
 * <p>The entry carries the perk's settings inline, so two holders can have
 * different windows and costs without a second config key:
 *
 * <pre>
 * {
 *   "players": [
 *     {
 *       "name": "15TACOS15",
 *       "uuid": "",
 *       "perks": {
 *         "flight":   { "lockSeconds": 60 },
 *         "teleport": { "pearlCost": 1, "pvpLockSeconds": 60 }
 *       }
 *     }
 *   ]
 * }
 * </pre>
 *
 * <p>{@code uuid} is filled in on the player's first join, so the entry keeps
 * working after a rename. Name matching is case-insensitive, which is what
 * the offline dev server needs: there the UUID is derived from the name.
 *
 * <p>Everything here runs on the server thread (tick, commands, join and the
 * damage event), so the maps are plain collections. A malformed file is
 * logged and treated as empty instead of stopping the server.
 */
public final class PerkRegistry {

    private static final Gson GSON = new GsonBuilder()
            .setPrettyPrinting()
            .create();

    private static final Path FILE =
            Path.of("config", "gravis-perks.json");

    private static final Pattern UUID_PATTERN = Pattern.compile(
            "[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}"
                    + "-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}"
    );

    /** Perk ids the registry understands, in the order /perks lists them. */
    private static final List<String> KNOWN = List.of(
            FlightPerk.ID,
            TeleportPerk.ID,
            BlocksPerk.ID,
            HealthPerk.ID
    );

    /**
     * Keys {@code /perks set} accepts per perk. Keeping the list here
     * means a typo is an error instead of a silent no-op, and the help
     * text prints the real names.
     */
    private static final Map<String, Set<String>> SETTINGS = Map.of(
            FlightPerk.ID, Set.of("lockSeconds"),
            TeleportPerk.ID, Set.of(
                    "pearlCost",
                    "pvpLockSeconds",
                    "cooldownSeconds"
            ),
            BlocksPerk.ID, Set.of("count"),
            HealthPerk.ID, Set.of("maxHealth")
    );

    private static final List<Entry> ENTRIES = new ArrayList<>();
    private static final Map<String, Entry> BY_UUID = new HashMap<>();
    private static final Map<String, Entry> BY_NAME = new HashMap<>();

    private PerkRegistry() {
    }

    public static void initialize() {
        load();

        registerCommand();

        ServerTickEvents.END_SERVER_TICK.register(PerkRegistry::tick);

        ServerPlayConnectionEvents.JOIN.register(
                (handler, sender, server) -> onJoin(handler.getPlayer())
        );

        ServerLifecycleEvents.SERVER_STOPPING.register(server -> save());

        FlightPerk.initialize();
        TeleportPerk.initialize();
        BlocksPerk.initialize();
        PvpLock.initialize();
    }

    /* ---------------------------------------------------------------- */
    /* Lookup                                                           */
    /* ---------------------------------------------------------------- */

    public static boolean has(ServerPlayerEntity player, String perk) {
        if (!Gravis.CONFIG.perksEnabled) {
            return false;
        }

        Entry entry = entryFor(player);

        return entry != null && entry.perks.containsKey(perk);
    }

    public static int intSetting(
            ServerPlayerEntity player,
            String perk,
            String key,
            int fallback
    ) {
        JsonObject settings = settingsFor(player, perk);

        if (settings == null || !settings.has(key)) {
            return fallback;
        }

        try {
            return settings.get(key).getAsInt();
        } catch (RuntimeException exception) {
            return fallback;
        }
    }

    public static double doubleSetting(
            ServerPlayerEntity player,
            String perk,
            String key,
            double fallback
    ) {
        JsonObject settings = settingsFor(player, perk);

        if (settings == null || !settings.has(key)) {
            return fallback;
        }

        try {
            return settings.get(key).getAsDouble();
        } catch (RuntimeException exception) {
            return fallback;
        }
    }

    private static JsonObject settingsFor(
            ServerPlayerEntity player,
            String perk
    ) {
        Entry entry = entryFor(player);

        return entry == null ? null : entry.perks.get(perk);
    }

    private static Entry entryFor(ServerPlayerEntity player) {
        Entry entry = BY_UUID.get(player.getUuidAsString());

        if (entry != null) {
            return entry;
        }

        return BY_NAME.get(
                player.getGameProfile().name().toLowerCase(Locale.ROOT)
        );
    }

    private static Entry findEntry(String target) {
        if (target == null || target.isBlank()) {
            return null;
        }

        String value = target.trim();

        if (UUID_PATTERN.matcher(value).matches()) {
            Entry byUuid = BY_UUID.get(value.toLowerCase(Locale.ROOT));

            if (byUuid != null) {
                return byUuid;
            }
        }

        return BY_NAME.get(value.toLowerCase(Locale.ROOT));
    }

    /* ---------------------------------------------------------------- */
    /* Ticking                                                          */
    /* ---------------------------------------------------------------- */

    private static void tick(MinecraftServer server) {
        if (!Gravis.CONFIG.perksEnabled) {
            return;
        }

        for (ServerPlayerEntity player : server.getPlayerManager()
                .getPlayerList()) {
            FlightPerk.tick(player);
            HealthPerk.tick(player);
        }
    }

    /**
     * A name-only entry learns the UUID on the first join and is written
     * back, so a later rename still finds the same record.
     */
    private static void onJoin(ServerPlayerEntity player) {
        if (!Gravis.CONFIG.perksEnabled) {
            return;
        }

        String uuid = player.getUuidAsString();
        Entry entry = BY_NAME.get(
                player.getGameProfile().name().toLowerCase(Locale.ROOT)
        );

        if (entry == null) {
            entry = BY_UUID.get(uuid);

            if (entry == null) {
                return;
            }
        }

        boolean changed = false;

        if (!uuid.equals(entry.uuid)) {
            entry.uuid = uuid;
            changed = true;
        }

        if (entry.name.isEmpty()) {
            entry.name = player.getGameProfile().name();
            changed = true;
        }

        if (changed) {
            save();
            reindex();
        }
    }

    /* ---------------------------------------------------------------- */
    /* Storage                                                          */
    /* ---------------------------------------------------------------- */

    private static void load() {
        ENTRIES.clear();
        BY_UUID.clear();
        BY_NAME.clear();

        if (!Files.exists(FILE)) {
            writeDefault();
        }

        try (Reader reader = Files.newBufferedReader(FILE)) {
            Data data = GSON.fromJson(reader, Data.class);

            if (data != null && data.players != null) {
                for (Entry entry : data.players) {
                    if (entry == null) {
                        continue;
                    }

                    entry.name = entry.name == null
                            ? ""
                            : entry.name.trim();
                    entry.uuid = entry.uuid == null
                            ? ""
                            : entry.uuid.trim().toLowerCase(Locale.ROOT);

                    if (entry.perks == null) {
                        entry.perks = new LinkedHashMap<>();
                    }

                    if (entry.name.isEmpty() && entry.uuid.isEmpty()) {
                        continue;
                    }

                    ENTRIES.add(entry);
                }
            }
        } catch (Exception exception) {
            Gravis.LOGGER.error(
                    "Could not read {}; unique perks start empty.",
                    FILE,
                    exception
            );
        }

        reindex();

        Gravis.LOGGER.info(
                "Unique perks loaded: {} player(s).",
                ENTRIES.size()
        );
    }

    private static void writeDefault() {
        Data data = new Data();

        Entry preset = new Entry();
        preset.name = "15TACOS15";
        preset.perks.put(FlightPerk.ID, new JsonObject());
        preset.perks.put(TeleportPerk.ID, new JsonObject());
        preset.perks.put(BlocksPerk.ID, new JsonObject());

        data.players.add(preset);

        try {
            Files.createDirectories(FILE.getParent());

            try (Writer writer = Files.newBufferedWriter(FILE)) {
                GSON.toJson(data, writer);
            }

            Gravis.LOGGER.info(
                    "Created {} with the 15TACOS15 preset.",
                    FILE
            );
        } catch (IOException exception) {
            Gravis.LOGGER.error("Could not create {}", FILE, exception);
        }
    }

    private static void save() {
        Data data = new Data();
        data.players = new ArrayList<>(ENTRIES);

        try {
            Files.createDirectories(FILE.getParent());

            try (Writer writer = Files.newBufferedWriter(FILE)) {
                GSON.toJson(data, writer);
            }
        } catch (IOException exception) {
            Gravis.LOGGER.error("Could not save {}", FILE, exception);
        }
    }

    private static void reindex() {
        BY_UUID.clear();
        BY_NAME.clear();

        for (Entry entry : ENTRIES) {
            if (!entry.uuid.isEmpty()) {
                BY_UUID.put(entry.uuid, entry);
            }

            if (!entry.name.isEmpty()) {
                BY_NAME.put(
                        entry.name.toLowerCase(Locale.ROOT),
                        entry
                );
            }
        }
    }

    /* ---------------------------------------------------------------- */
    /* Commands                                                         */
    /* ---------------------------------------------------------------- */

    private static void registerCommand() {
        CommandRegistrationCallback.EVENT.register(
                (dispatcher, registryAccess, environment) ->
                        dispatcher.register(
                                CommandManager.literal("perks")
                                        .executes(context ->
                                                own(context.getSource()))
                                        .then(CommandManager.literal("help")
                                                .executes(context ->
                                                        help(context.getSource())))
                                        .then(CommandManager.literal("list")
                                                .executes(context ->
                                                        own(context.getSource()))
                                                .then(CommandManager.argument(
                                                                "player",
                                                                StringArgumentType.word()
                                                        )
                                                        .requires(PerkRegistry::isAdmin)
                                                        .executes(context ->
                                                                list(
                                                                        context.getSource(),
                                                                        StringArgumentType.getString(
                                                                                context,
                                                                                "player"
                                                                        )
                                                                ))))
                                        .then(CommandManager.literal("grant")
                                                .requires(PerkRegistry::isAdmin)
                                                .then(CommandManager.argument(
                                                                "player",
                                                                StringArgumentType.word()
                                                        )
                                                        .then(CommandManager.argument(
                                                                        "perk",
                                                                        StringArgumentType.word()
                                                                )
                                                                .executes(context ->
                                                                        grantCommand(
                                                                                context.getSource(),
                                                                                StringArgumentType.getString(
                                                                                        context,
                                                                                        "player"
                                                                                ),
                                                                                StringArgumentType.getString(
                                                                                        context,
                                                                                        "perk"
                                                                                )
                                                                        )))))
                                        .then(CommandManager.literal("revoke")
                                                .requires(PerkRegistry::isAdmin)
                                                .then(CommandManager.argument(
                                                                "player",
                                                                StringArgumentType.word()
                                                        )
                                                        .then(CommandManager.argument(
                                                                        "perk",
                                                                        StringArgumentType.word()
                                                                )
                                                                .executes(context ->
                                                                        revokeCommand(
                                                                                context.getSource(),
                                                                                StringArgumentType.getString(
                                                                                        context,
                                                                                        "player"
                                                                                ),
                                                                                StringArgumentType.getString(
                                                                                        context,
                                                                                        "perk"
                                                                                )
                                                                        )))))
                                        .then(CommandManager.literal("set")
                                                .requires(PerkRegistry::isAdmin)
                                                .then(CommandManager.argument(
                                                                "player",
                                                                StringArgumentType.word()
                                                        )
                                                        .then(CommandManager.argument(
                                                                        "perk",
                                                                        StringArgumentType.word()
                                                                )
                                                                .then(CommandManager.argument(
                                                                                "key",
                                                                                StringArgumentType.word()
                                                                        )
                                                                        .then(CommandManager.argument(
                                                                                        "value",
                                                                                        StringArgumentType.word()
                                                                                )
                                                                                .executes(context ->
                                                                                        setCommand(
                                                                                                context.getSource(),
                                                                                                StringArgumentType.getString(
                                                                                                        context,
                                                                                                        "player"
                                                                                                ),
                                                                                                StringArgumentType.getString(
                                                                                                        context,
                                                                                                        "perk"
                                                                                                ),
                                                                                                StringArgumentType.getString(
                                                                                                        context,
                                                                                                        "key"
                                                                                                ),
                                                                                                StringArgumentType.getString(
                                                                                                        context,
                                                                                                        "value"
                                                                                                )
                                                                                        )))))))
                                        .then(CommandManager.literal("reload")
                                                .requires(PerkRegistry::isAdmin)
                                                .executes(context ->
                                                        reloadCommand(
                                                                context.getSource()
                                                        )))
                        )
        );
    }

    private static boolean isAdmin(ServerCommandSource source) {
        if (!source.isExecutedByPlayer()) {
            return true;
        }

        ServerPlayerEntity player = source.getPlayer();

        if (player == null || source.getServer().isSingleplayer()) {
            return true;
        }

        if (player.getPermissions().hasPermission(
                new Permission.Level(PermissionLevel.ADMINS)
        )) {
            return true;
        }

        String node = Gravis.CONFIG.perksAdminPermission;

        return node != null
                && !node.isBlank()
                && LuckPermsCompat.isAvailable()
                && LuckPermsCompat.hasPermission(player.getUuid(), node);
    }

    private static int own(ServerCommandSource source) {
        ServerPlayerEntity player = source.getPlayer();

        if (player == null) {
            source.sendError(Text.literal(
                    "Run this in game, or use /perks list <player>."
            ));
            return 0;
        }

        Entry entry = entryFor(player);

        if (entry == null || entry.perks.isEmpty()) {
            source.sendFeedback(
                    () -> Text.literal("You have no unique perks.")
                            .formatted(Formatting.GRAY),
                    false
            );
            return 1;
        }

        source.sendFeedback(
                () -> Text.literal("Your unique perks:")
                        .formatted(Formatting.GOLD),
                false
        );

        for (Map.Entry<String, JsonObject> perk : entry.perks.entrySet()) {
            Text line = Text.literal(" - ")
                    .append(describe(perk.getKey(), perk.getValue()));

            source.sendFeedback(() -> line, false);
        }

        return 1;
    }

    private static int list(ServerCommandSource source, String target) {
        Entry entry = findEntry(target);

        if (entry == null) {
            source.sendError(Text.literal(
                    "No perks for " + target + "."
            ));
            return 0;
        }

        source.sendFeedback(
                () -> Text.literal("Perks of " + entry.label() + ":")
                        .formatted(Formatting.GOLD),
                false
        );

        if (entry.perks.isEmpty()) {
            source.sendFeedback(
                    () -> Text.literal(" - none").formatted(Formatting.GRAY),
                    false
            );
            return 1;
        }

        for (Map.Entry<String, JsonObject> perk : entry.perks.entrySet()) {
            Text line = Text.literal(" - ")
                    .append(describe(perk.getKey(), perk.getValue()));

            source.sendFeedback(() -> line, false);
        }

        return 1;
    }

    private static Text describe(String perk, JsonObject settings) {
        if (FlightPerk.ID.equals(perk)) {
            int lock = intValue(settings, "lockSeconds",
                    FlightPerk.DEFAULT_LOCK_SECONDS);

            return Text.literal("flight")
                    .formatted(Formatting.AQUA)
                    .append(Text.literal(
                            " - creative flight, no fall damage; "
                                    + "off for " + lock + "s when hit"
                    ).formatted(Formatting.GRAY));
        }

        if (TeleportPerk.ID.equals(perk)) {
            int cost = intValue(settings, "pearlCost",
                    TeleportPerk.DEFAULT_PEARL_COST);
            int lock = intValue(settings, "pvpLockSeconds",
                    TeleportPerk.DEFAULT_LOCK_SECONDS);
            int cooldown = intValue(settings, "cooldownSeconds",
                    TeleportPerk.DEFAULT_COOLDOWN_SECONDS);

            return Text.literal("teleport")
                    .formatted(Formatting.AQUA)
                    .append(Text.literal(
                            " - /ptp <x> <y> <z> [world], "
                                    + cost + " pearl"
                                    + (cost == 1 ? "" : "s")
                                    + ", " + cooldown + "s cooldown, "
                                    + lock + "s PvP lock"
                    ).formatted(Formatting.GRAY));
        }

        if (BlocksPerk.ID.equals(perk)) {
            int count = intValue(settings, "count",
                    BlocksPerk.DEFAULT_COUNT);

            return Text.literal("blocks")
                    .formatted(Formatting.AQUA)
                    .append(Text.literal(
                            " - /blocks <block> [count], building"
                                    + " materials only, "
                                    + count + " by default"
                    ).formatted(Formatting.GRAY));
        }

        if (HealthPerk.ID.equals(perk)) {
            double max = doubleValue(settings, "maxHealth",
                    HealthPerk.DEFAULT_MAX_HEALTH);

            return Text.literal("health")
                    .formatted(Formatting.AQUA)
                    .append(Text.literal(
                            " - max health " + max
                    ).formatted(Formatting.GRAY));
        }

        return Text.literal(perk).formatted(Formatting.AQUA);
    }

    private static int grantCommand(
            ServerCommandSource source,
            String target,
            String perk
    ) {
        String id = perk.toLowerCase(Locale.ROOT);

        if (!KNOWN.contains(id)) {
            source.sendError(Text.literal(
                    "Unknown perk '" + perk + "'. Known: "
                            + String.join(", ", KNOWN) + "."
            ));
            return 0;
        }

        Entry entry = grant(target, id);

        Gravis.LOGGER.info(
                "Perks: {} granted {} to {} ({}).",
                source.getName(),
                id,
                entry.label(),
                target
        );

        source.sendFeedback(
                () -> Text.literal("Granted " + id + " to "
                        + entry.label() + "."),
                true
        );

        return 1;
    }

    private static int revokeCommand(
            ServerCommandSource source,
            String target,
            String perk
    ) {
        String id = perk.toLowerCase(Locale.ROOT);

        if (!revoke(target, id)) {
            source.sendError(Text.literal(
                    target + " does not have " + id + "."
            ));
            return 0;
        }

        Gravis.LOGGER.info(
                "Perks: {} revoked {} from {}.",
                source.getName(),
                id,
                target
        );

        source.sendFeedback(
                () -> Text.literal("Revoked " + id + " from " + target + "."),
                true
        );

        return 1;
    }

    private static int setCommand(
            ServerCommandSource source,
            String target,
            String perk,
            String key,
            String value
    ) {
        String id = perk.toLowerCase(Locale.ROOT);

        if (!KNOWN.contains(id)) {
            source.sendError(Text.literal(
                    "Unknown perk '" + perk + "'. Known: "
                            + String.join(", ", KNOWN) + "."
            ));
            return 0;
        }

        Set<String> keys = SETTINGS.getOrDefault(id, Set.of());

        if (!keys.contains(key)) {
            source.sendError(Text.literal(
                    "Unknown setting '" + key + "' for " + id
                            + ". Known: " + String.join(", ", keys) + "."
            ));
            return 0;
        }

        if (!set(target, id, key, parseValue(value))) {
            source.sendError(Text.literal(
                    target + " does not have " + id + ". Grant it first."
            ));
            return 0;
        }

        Gravis.LOGGER.info(
                "Perks: {} set {}.{}={} for {}.",
                source.getName(),
                id,
                key,
                value,
                target
        );

        source.sendFeedback(
                () -> Text.literal("Set " + id + "." + key + "=" + value
                        + " for " + target + "."),
                true
        );

        return 1;
    }

    private static int reloadCommand(ServerCommandSource source) {
        load();
        BlocksPerk.reload();

        source.sendFeedback(
                () -> Text.literal("Reloaded " + FILE + ": "
                        + ENTRIES.size() + " player(s)."),
                true
        );

        return 1;
    }

    private static int help(ServerCommandSource source) {
        source.sendFeedback(
                () -> Text.literal("/perks - your own perks").formatted(
                        Formatting.GRAY),
                false
        );
        source.sendFeedback(
                () -> Text.literal("/perks list <player> - one player's perks")
                        .formatted(Formatting.GRAY),
                false
        );
        source.sendFeedback(
                () -> Text.literal("/perks grant|revoke <player> <perk>")
                        .formatted(Formatting.GRAY),
                false
        );
        source.sendFeedback(
                () -> Text.literal("/perks set <player> <perk> <key> <value>")
                        .formatted(Formatting.GRAY),
                false
        );
        source.sendFeedback(
                () -> Text.literal("/perks reload - re-read the file")
                        .formatted(Formatting.GRAY),
                false
        );
        source.sendFeedback(
                () -> Text.literal("Perks: " + String.join(", ", KNOWN))
                        .formatted(Formatting.GRAY),
                false
        );

        return 1;
    }

    /* ---------------------------------------------------------------- */
    /* Mutations                                                        */
    /* ---------------------------------------------------------------- */

    private static Entry grant(String target, String perk) {
        Entry entry = findEntry(target);

        if (entry == null) {
            entry = new Entry();

            if (UUID_PATTERN.matcher(target).matches()) {
                entry.uuid = target.toLowerCase(Locale.ROOT);
            } else {
                entry.name = target;
            }

            ENTRIES.add(entry);
        }

        entry.perks.putIfAbsent(perk, new JsonObject());

        save();
        reindex();

        return entry;
    }

    private static boolean revoke(String target, String perk) {
        Entry entry = findEntry(target);

        if (entry == null || entry.perks.remove(perk) == null) {
            return false;
        }

        save();
        reindex();

        return true;
    }

    private static boolean set(
            String target,
            String perk,
            String key,
            JsonPrimitive value
    ) {
        Entry entry = findEntry(target);

        if (entry == null || !entry.perks.containsKey(perk)) {
            return false;
        }

        entry.perks.get(perk).add(key, value);
        save();

        return true;
    }

    private static JsonPrimitive parseValue(String raw) {
        try {
            return new JsonPrimitive(Long.parseLong(raw));
        } catch (NumberFormatException ignored) {
            // not an integer
        }

        try {
            return new JsonPrimitive(Double.parseDouble(raw));
        } catch (NumberFormatException ignored) {
            // not a decimal
        }

        return new JsonPrimitive(raw);
    }

    private static int intValue(
            JsonObject settings,
            String key,
            int fallback
    ) {
        if (settings == null || !settings.has(key)) {
            return fallback;
        }

        try {
            return settings.get(key).getAsInt();
        } catch (RuntimeException exception) {
            return fallback;
        }
    }

    private static double doubleValue(
            JsonObject settings,
            String key,
            double fallback
    ) {
        if (settings == null || !settings.has(key)) {
            return fallback;
        }

        try {
            return settings.get(key).getAsDouble();
        } catch (RuntimeException exception) {
            return fallback;
        }
    }

    /* ---------------------------------------------------------------- */
    /* Data                                                             */
    /* ---------------------------------------------------------------- */

    private static final class Entry {
        String name = "";
        String uuid = "";

        /**
         * Perk id to its settings. The object is kept as JSON so a new
         * setting does not need a field here; readers fall back to the
         * perk's default when the key is absent.
         */
        Map<String, JsonObject> perks = new LinkedHashMap<>();

        String label() {
            return name.isEmpty() ? uuid : name;
        }
    }

    private static final class Data {
        List<Entry> players = new ArrayList<>();
    }
}

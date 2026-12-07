package mod.gfix.dev.gravis.world;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import mod.gfix.dev.gravis.Gravis;
import mod.gfix.dev.gravis.compat.LuckPermsCompat;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.minecraft.command.permission.Permission;
import net.minecraft.command.permission.PermissionLevel;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.text.Text;
import net.minecraft.util.WorldSavePath;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Keeps the End shut for the first stretch of a season.
 *
 * The portal frame is untouched: players may find the stronghold, fill
 * the frame with eyes and watch it light up. Only the teleport is
 * refused, which is exactly the part that lets people farm elytra and
 * shulkers ahead of everyone else.
 *
 * The gate is time based. {@code endOpenAt} holds an ISO-8601 instant;
 * once it passes the gate opens without a restart. An empty value means
 * the End is open from the start.
 *
 * <p>{@code /theend open|close|auto} overrides the schedule without a
 * restart. The override is stored in {@code gravis-endgate.json} in the
 * world root, so it survives restarts and a fresh world starts on the
 * schedule again.</p>
 */
public final class EndGate {

    public enum Mode {
        /** Follow {@code endOpenAt}. */
        AUTO,
        /** Open now, whatever the schedule says. */
        OPEN,
        /** Sealed now, whatever the schedule says. */
        CLOSED
    }

    private static final Gson GSON = new GsonBuilder()
            .setPrettyPrinting()
            .create();

    private static final String STATE_FILE = "gravis-endgate.json";

    private static final Map<UUID, Long> NOTICE = new ConcurrentHashMap<>();

    private static Long opensAt;

    private static String opensAtIso = "";

    private static volatile Mode mode = Mode.AUTO;

    private static Path stateFile;

    private EndGate() {
    }

    public static void initialize() {
        String raw = Gravis.CONFIG.endOpenAt;
        opensAtIso = raw == null ? "" : raw.trim();

        if (opensAtIso.isBlank()) {
            opensAt = null;
            Gravis.LOGGER.info("The End is open (endOpenAt is empty).");
        } else {
            try {
                opensAt = Instant.parse(opensAtIso).toEpochMilli();

                Gravis.LOGGER.info(
                        "The End is sealed until {} ({}).",
                        opensAtIso,
                        isClosed() ? "in " + remaining() : "already open"
                );
            } catch (DateTimeParseException e) {
                /*
                 * A typo in the date must not lock players out of the End
                 * for a whole season, so fail open and complain loudly.
                 */
                opensAt = null;

                Gravis.LOGGER.error(
                        "Could not parse endOpenAt '{}'; the End stays open.",
                        raw,
                        e
                );
            }
        }

        ServerLifecycleEvents.SERVER_STARTED.register(EndGate::onServerStarted);
    }

    private static void onServerStarted(MinecraftServer server) {
        stateFile = server.getSavePath(WorldSavePath.ROOT).resolve(STATE_FILE);
        loadState();
        Gravis.LOGGER.info("End gate: {}", statusText());
    }

    public static Mode mode() {
        return mode;
    }

    public static void setMode(MinecraftServer server, Mode next) {
        mode = next == null ? Mode.AUTO : next;

        if (stateFile == null) {
            stateFile = server.getSavePath(WorldSavePath.ROOT).resolve(STATE_FILE);
        }

        State state = new State();
        state.mode = mode.name().toLowerCase(Locale.ROOT);

        try (Writer writer = Files.newBufferedWriter(stateFile)) {
            GSON.toJson(state, writer);
        } catch (IOException e) {
            Gravis.LOGGER.error("Could not save the End gate state", e);
        }
    }

    private static void loadState() {
        mode = Mode.AUTO;

        if (stateFile == null || !Files.exists(stateFile)) {
            return;
        }

        try (Reader reader = Files.newBufferedReader(stateFile)) {
            State state = GSON.fromJson(reader, State.class);

            if (state != null && state.mode != null) {
                try {
                    mode = Mode.valueOf(state.mode.trim().toUpperCase(Locale.ROOT));
                } catch (IllegalArgumentException e) {
                    Gravis.LOGGER.warn(
                            "Unknown End gate mode '{}' in {}; using auto.",
                            state.mode,
                            stateFile
                    );
                    mode = Mode.AUTO;
                }
            }
        } catch (IOException | RuntimeException e) {
            Gravis.LOGGER.warn("Could not read the End gate state; using auto.", e);
            mode = Mode.AUTO;
        }
    }

    public static boolean isClosed() {
        Mode current = mode;

        if (current == Mode.OPEN) {
            return false;
        }

        if (current == Mode.CLOSED) {
            return true;
        }

        Long at = opensAt;

        return at != null && System.currentTimeMillis() < at;
    }

    /**
     * @return a short "6d 4h" style countdown, "now" or "manual"
     */
    public static String remaining() {
        Mode current = mode;

        if (current == Mode.OPEN) {
            return "now";
        }

        if (current == Mode.CLOSED) {
            return "manual";
        }

        Long at = opensAt;

        if (at == null) {
            return "now";
        }

        long seconds = Math.max(0L, (at - System.currentTimeMillis()) / 1000L);
        Duration left = Duration.ofSeconds(seconds);

        long days = left.toDays();
        long hours = left.toHours() % 24;
        long minutes = left.toMinutes() % 60;

        if (days > 0) {
            return days + "d " + hours + "h";
        }

        if (hours > 0) {
            return hours + "h " + minutes + "m";
        }

        return minutes + "m";
    }

    public static String statusText() {
        Mode current = mode;

        if (current == Mode.OPEN) {
            return "The End is open (set manually).";
        }

        if (current == Mode.CLOSED) {
            return "The End is sealed (set manually). Use /theend open to open it.";
        }

        if (!isClosed()) {
            return "The End is open.";
        }

        return "The End is sealed until " + opensAtIso
                + " (opens in " + remaining() + ").";
    }

    /**
     * Staff need to walk the arena before the players get in.
     */
    public static boolean canBypass(ServerPlayerEntity player) {
        /*
         * 1.21.11 replaced the integer permission level with a predicate.
         * Game masters (level 2) and above may walk the arena early.
         */
        if (player.getPermissions().hasPermission(
                new Permission.Level(PermissionLevel.GAMEMASTERS)
        )) {
            return true;
        }

        String permission = Gravis.CONFIG.endBypassPermission;

        if (permission == null || permission.isBlank()) {
            return false;
        }

        return LuckPermsCompat.isAvailable()
                && LuckPermsCompat.hasPermission(player.getUuid(), permission);
    }

    public static void notifyBlocked(ServerPlayerEntity player) {
        long now = System.currentTimeMillis();
        int cooldown = Math.max(1, Gravis.CONFIG.endMessageCooldownSeconds)
                * 1000;

        Long last = NOTICE.get(player.getUuid());

        if (last != null && now - last < cooldown) {
            return;
        }

        NOTICE.put(player.getUuid(), now);

        player.sendMessage(
                Text.literal(Gravis.CONFIG.endBlockedMessage),
                true
        );
    }

    public static void forget(UUID uuid) {
        NOTICE.remove(uuid);
    }

    private static final class State {
        String mode;
    }
}

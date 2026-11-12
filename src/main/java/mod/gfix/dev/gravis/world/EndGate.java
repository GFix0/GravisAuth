package mod.gfix.dev.gravis.world;

import mod.gfix.dev.gravis.Gravis;
import mod.gfix.dev.gravis.compat.LuckPermsCompat;
import net.minecraft.command.permission.Permission;
import net.minecraft.command.permission.PermissionLevel;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.text.Text;

import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeParseException;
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
 */
public final class EndGate {

    private static final Map<UUID, Long> NOTICE = new ConcurrentHashMap<>();

    private static Long opensAt;

    private EndGate() {
    }

    public static void initialize() {
        String raw = Gravis.CONFIG.endOpenAt;

        if (raw == null || raw.isBlank()) {
            opensAt = null;
            Gravis.LOGGER.info("The End is open (endOpenAt is empty).");
            return;
        }

        try {
            opensAt = Instant.parse(raw.trim()).toEpochMilli();

            Gravis.LOGGER.info(
                    "The End is sealed until {} ({}).",
                    raw.trim(),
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

    public static boolean isClosed() {
        Long at = opensAt;

        return at != null && System.currentTimeMillis() < at;
    }

    /**
     * @return a short "6d 4h" style countdown, or "unknown"
     */
    public static String remaining() {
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
}

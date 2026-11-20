package mod.gfix.dev.gravis.moderation;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import mod.gfix.dev.gravis.Gravis;
import net.fabricmc.fabric.api.message.v1.ServerMessageEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.text.Text;

import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Bans, mutes and warnings, stored in {@code config/gravis-moderation.json}.
 *
 * <p>The rules cap every punishment: a ban is at most 30 days, a mute is
 * at most 30 days, and a warning stops counting after 30 days. Nothing
 * here can create a permanent punishment, and warnings never turn into a
 * ban on their own — the Judge decides that case by case.
 */
public final class Moderation {

    public static final long MAX_BAN_MS = TimeUnit.DAYS.toMillis(30);
    public static final long MAX_MUTE_MS = TimeUnit.DAYS.toMillis(30);
    public static final long WARNING_TTL_MS = TimeUnit.DAYS.toMillis(30);

    private static final Gson GSON = new GsonBuilder()
            .setPrettyPrinting()
            .create();

    private static final Path FILE = FabricLoader.getInstance()
            .getConfigDir()
            .resolve("gravis-moderation.json");

    private static final Pattern DURATION =
            Pattern.compile("^(\\d{1,3})([mhd])$");

    private static final List<Punishment> BANS = new ArrayList<>();
    private static final List<Punishment> MUTES = new ArrayList<>();
    private static final List<Punishment> WARNINGS = new ArrayList<>();

    /** The self-test must not touch the real file on a live server. */
    private static boolean testMode = false;

    private Moderation() {
    }

    public static void initialize() {
        load();

        ServerMessageEvents.ALLOW_CHAT_MESSAGE.register(
                (message, sender, params) -> {
                    Punishment mute = activeMute(
                            sender.getUuid(),
                            sender.getGameProfile().name()
                    );

                    if (mute == null) {
                        return true;
                    }

                    sender.sendMessage(Text.literal(muteMessage(mute)));
                    return false;
                }
        );
    }

    public record Punishment(
            UUID uuid,
            String name,
            long createdAt,
            long expiresAt,
            String reason,
            String by
    ) {

        public boolean expired(long now) {
            return expiresAt <= now;
        }
    }

    public record Outcome(boolean ok, String message) {

        public static Outcome ok(String message) {
            return new Outcome(true, message);
        }

        public static Outcome error(String message) {
            return new Outcome(false, message);
        }
    }

    // ---------------------------------------------------------------- bans

    public static Outcome ban(
            UUID uuid,
            String name,
            long durationMs,
            String reason,
            String by
    ) {
        if (name == null || name.isBlank()) {
            return Outcome.error("Player name is missing.");
        }

        if (durationMs <= 0) {
            return Outcome.error("A ban needs a positive duration.");
        }

        long now = System.currentTimeMillis();
        long capped = Math.min(durationMs, MAX_BAN_MS);

        BANS.removeIf(punishment -> matches(punishment, uuid, name));
        BANS.add(new Punishment(
                uuid,
                name,
                now,
                now + capped,
                clean(reason),
                clean(by)
        ));
        save();

        return Outcome.ok("Banned " + name + " for "
                + formatDuration(capped) + ": " + clean(reason));
    }

    public static Outcome unban(UUID uuid, String name) {
        boolean removed = BANS.removeIf(
                punishment -> matches(punishment, uuid, name)
        );

        if (!removed) {
            return Outcome.error(name + " is not banned.");
        }

        save();
        return Outcome.ok("Unbanned " + name + ".");
    }

    public static Punishment activeBan(UUID uuid, String name) {
        long now = System.currentTimeMillis();

        for (Punishment punishment : BANS) {
            if (!punishment.expired(now)
                    && matches(punishment, uuid, name)) {
                return punishment;
            }
        }

        return null;
    }

    public static List<Punishment> activeBans() {
        long now = System.currentTimeMillis();
        List<Punishment> active = new ArrayList<>();

        for (Punishment punishment : BANS) {
            if (!punishment.expired(now)) {
                active.add(punishment);
            }
        }

        return active;
    }

    // --------------------------------------------------------------- mutes

    public static Outcome mute(
            UUID uuid,
            String name,
            long durationMs,
            String reason,
            String by
    ) {
        if (name == null || name.isBlank()) {
            return Outcome.error("Player name is missing.");
        }

        if (durationMs <= 0) {
            return Outcome.error("A mute needs a positive duration.");
        }

        long now = System.currentTimeMillis();
        long capped = Math.min(durationMs, MAX_MUTE_MS);

        MUTES.removeIf(punishment -> matches(punishment, uuid, name));
        MUTES.add(new Punishment(
                uuid,
                name,
                now,
                now + capped,
                clean(reason),
                clean(by)
        ));
        save();

        return Outcome.ok("Muted " + name + " for "
                + formatDuration(capped) + ": " + clean(reason));
    }

    public static Outcome unmute(UUID uuid, String name) {
        boolean removed = MUTES.removeIf(
                punishment -> matches(punishment, uuid, name)
        );

        if (!removed) {
            return Outcome.error(name + " is not muted.");
        }

        save();
        return Outcome.ok("Unmuted " + name + ".");
    }

    public static Punishment activeMute(UUID uuid, String name) {
        long now = System.currentTimeMillis();

        for (Punishment punishment : MUTES) {
            if (!punishment.expired(now)
                    && matches(punishment, uuid, name)) {
                return punishment;
            }
        }

        return null;
    }

    public static List<Punishment> activeMutes() {
        long now = System.currentTimeMillis();
        List<Punishment> active = new ArrayList<>();

        for (Punishment punishment : MUTES) {
            if (!punishment.expired(now)) {
                active.add(punishment);
            }
        }

        return active;
    }

    // ------------------------------------------------------------ warnings

    public static Outcome warn(
            UUID uuid,
            String name,
            String reason,
            String by
    ) {
        if (name == null || name.isBlank()) {
            return Outcome.error("Player name is missing.");
        }

        long now = System.currentTimeMillis();

        WARNINGS.add(new Punishment(
                uuid,
                name,
                now,
                now + WARNING_TTL_MS,
                clean(reason),
                clean(by)
        ));
        save();

        return Outcome.ok("Warned " + name + ": " + clean(reason));
    }

    public static List<Punishment> activeWarnings(UUID uuid, String name) {
        long now = System.currentTimeMillis();
        List<Punishment> active = new ArrayList<>();

        for (Punishment punishment : WARNINGS) {
            if (!punishment.expired(now)
                    && matches(punishment, uuid, name)) {
                active.add(punishment);
            }
        }

        return active;
    }

    /**
     * Removes the newest active warning, so a warning given by mistake
     * can be taken back without wiping the ones that were meant.
     */
    public static Outcome undoWarning(UUID uuid, String name) {
        long now = System.currentTimeMillis();
        Punishment newest = null;

        for (Punishment punishment : WARNINGS) {
            if (punishment.expired(now) || !matches(punishment, uuid, name)) {
                continue;
            }

            if (newest == null || punishment.createdAt() >= newest.createdAt()) {
                newest = punishment;
            }
        }

        if (newest == null) {
            return Outcome.error(name + " has no active warnings.");
        }

        WARNINGS.remove(newest);
        save();

        return Outcome.ok("Removed the warning for " + name + ": "
                + newest.reason() + " (by " + newest.by() + ")");
    }

    public static Outcome clearWarnings(UUID uuid, String name) {
        int before = WARNINGS.size();

        WARNINGS.removeIf(
                punishment -> matches(punishment, uuid, name)
        );

        int removed = before - WARNINGS.size();

        if (removed == 0) {
            return Outcome.error(name + " has no warnings.");
        }

        save();
        return Outcome.ok("Cleared " + removed + " warning(s) for "
                + name + ".");
    }

    // -------------------------------------------------------------- texts

    public static String banMessage(Punishment ban) {
        StringBuilder builder = new StringBuilder();
        builder.append("You are banned from Gravis.");
        builder.append('\n').append("Reason: ").append(ban.reason());

        if (ban.by() != null && !ban.by().isBlank()) {
            builder.append('\n').append("By: ").append(ban.by());
        }

        builder.append('\n')
                .append("Expires in ")
                .append(remaining(ban.expiresAt()))
                .append('.');

        return builder.toString();
    }

    public static String muteMessage(Punishment mute) {
        return "You are muted for " + remaining(mute.expiresAt())
                + ": " + mute.reason();
    }

    public static String remaining(long expiresAt) {
        return formatDuration(expiresAt - System.currentTimeMillis());
    }

    /**
     * Parses {@code 30m}, {@code 12h} or {@code 7d}.
     *
     * @return milliseconds, or -1 when the input is not a duration
     */
    public static long parseDuration(String input) {
        if (input == null) {
            return -1;
        }

        Matcher matcher = DURATION.matcher(
                input.trim().toLowerCase(Locale.ROOT)
        );

        if (!matcher.matches()) {
            return -1;
        }

        long value;

        try {
            value = Long.parseLong(matcher.group(1));
        } catch (NumberFormatException exception) {
            return -1;
        }

        long unit = switch (matcher.group(2)) {
            case "m" -> TimeUnit.MINUTES.toMillis(1);
            case "h" -> TimeUnit.HOURS.toMillis(1);
            default -> TimeUnit.DAYS.toMillis(1);
        };

        return value <= 0 ? -1 : value * unit;
    }

    public static String formatDuration(long milliseconds) {
        long minutes = Math.max(1, (milliseconds + 59_999L) / 60_000L);
        long days = minutes / (24 * 60);
        long hours = (minutes % (24 * 60)) / 60;
        long rest = minutes % 60;

        if (days > 0) {
            return days + "d " + hours + "h";
        }

        if (hours > 0) {
            return hours + "h " + rest + "m";
        }

        return rest + "m";
    }

    // ------------------------------------------------------------ storage

    private static boolean matches(
            Punishment punishment,
            UUID uuid,
            String name
    ) {
        if (punishment.uuid() != null
                && uuid != null
                && punishment.uuid().equals(uuid)) {
            return true;
        }

        return punishment.name() != null
                && name != null
                && punishment.name().equalsIgnoreCase(name);
    }

    private static String clean(String value) {
        return value == null ? "" : value.trim();
    }

    private static void load() {
        BANS.clear();
        MUTES.clear();
        WARNINGS.clear();

        if (testMode || !Files.isRegularFile(FILE)) {
            return;
        }

        try (Reader reader = Files.newBufferedReader(
                FILE,
                StandardCharsets.UTF_8
        )) {
            StoredFile stored = GSON.fromJson(reader, StoredFile.class);

            if (stored == null) {
                return;
            }

            long now = System.currentTimeMillis();
            loadInto(stored.bans, BANS, now);
            loadInto(stored.mutes, MUTES, now);
            loadInto(stored.warnings, WARNINGS, now);

            Gravis.LOGGER.info(
                    "Loaded {} ban(s), {} mute(s), {} warning(s) from {}",
                    BANS.size(),
                    MUTES.size(),
                    WARNINGS.size(),
                    FILE
            );
        } catch (Exception exception) {
            Gravis.LOGGER.error("Cannot read {}", FILE, exception);
        }
    }

    private static void loadInto(
            List<StoredPunishment> source,
            List<Punishment> target,
            long now
    ) {
        if (source == null) {
            return;
        }

        for (StoredPunishment entry : source) {
            if (entry == null || entry.name == null || entry.name.isBlank()) {
                continue;
            }

            if (entry.expiresAt <= now) {
                continue;
            }

            UUID uuid = null;

            if (entry.uuid != null) {
                try {
                    uuid = UUID.fromString(entry.uuid);
                } catch (IllegalArgumentException ignored) {
                    // A hand-edited file should not stop the server.
                }
            }

            target.add(new Punishment(
                    uuid,
                    entry.name,
                    entry.createdAt,
                    entry.expiresAt,
                    entry.reason == null ? "" : entry.reason,
                    entry.by == null ? "" : entry.by
            ));
        }
    }

    private static void save() {
        if (testMode) {
            return;
        }

        StoredFile stored = new StoredFile();
        storeInto(stored.bans, BANS);
        storeInto(stored.mutes, MUTES);
        storeInto(stored.warnings, WARNINGS);

        try {
            Files.createDirectories(FILE.getParent());
            Path temporary = FILE.resolveSibling(FILE.getFileName() + ".tmp");

            try (Writer writer = Files.newBufferedWriter(
                    temporary,
                    StandardCharsets.UTF_8
            )) {
                GSON.toJson(stored, writer);
                writer.write("\n");
            }

            Files.move(
                    temporary,
                    FILE,
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE
            );
        } catch (Exception exception) {
            Gravis.LOGGER.error("Cannot write {}", FILE, exception);
        }
    }

    private static void storeInto(
            List<StoredPunishment> target,
            List<Punishment> source
    ) {
        for (Punishment punishment : source) {
            StoredPunishment entry = new StoredPunishment();
            entry.uuid = punishment.uuid() == null
                    ? null
                    : punishment.uuid().toString();
            entry.name = punishment.name();
            entry.createdAt = punishment.createdAt();
            entry.expiresAt = punishment.expiresAt();
            entry.reason = punishment.reason();
            entry.by = punishment.by();
            target.add(entry);
        }
    }

    /** Test hook: work in memory only and start from empty lists. */
    public static void beginTest() {
        testMode = true;
        BANS.clear();
        MUTES.clear();
        WARNINGS.clear();
    }

    /** Test hook: drop the test data and reload the real file. */
    public static void endTest() {
        testMode = false;
        load();
    }

    private static final class StoredFile {
        List<StoredPunishment> bans = new ArrayList<>();
        List<StoredPunishment> mutes = new ArrayList<>();
        List<StoredPunishment> warnings = new ArrayList<>();
    }

    private static final class StoredPunishment {
        String uuid;
        String name;
        long createdAt;
        long expiresAt;
        String reason;
        String by;
    }
}

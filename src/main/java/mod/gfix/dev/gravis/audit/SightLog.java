package mod.gfix.dev.gravis.audit;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import mod.gfix.dev.gravis.Gravis;
import net.minecraft.entity.Entity;
import net.minecraft.item.ItemStack;
import net.minecraft.registry.Registries;
import net.minecraft.server.command.ServerCommandSource;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * The Blacksmith's sight: an append-only record of what happens on the
 * server, kept as one JSON line per event in {@code logs/gravis-sight-<day>.jsonl}.
 *
 * <p>Three event types:
 * <ul>
 *   <li>{@code command} - every command a player or the console ran,
 *       with the dimension and the 512-block region, never coordinates;</li>
 *   <li>{@code creative} - every stack that appeared in a player's
 *       inventory through the creative packet (that is the only way an
 *       item can be created out of nothing);</li>
 *   <li>{@code sight} - the audit reading itself, so a peek is also on
 *       the record.</li>
 * </ul>
 *
 * <p>Commands whose first word is a known secret-taking name are stored
 * with the arguments replaced, so a password typed after {@code /login}
 * never reaches disk even if a plugin adds that command later.
 *
 * <p>All calls happen on the server thread. Writes are small appends and
 * are best-effort: a broken disk must never stop a command from running.
 */
public final class SightLog {

    /** Side length of a region cell in blocks: 32 chunks, the .mca grid. */
    public static final int REGION_BLOCKS = 512;

    /** Commands whose arguments may carry a secret. */
    private static final List<String> SECRET_COMMANDS = List.of(
            "login", "l", "register", "reg", "password", "changepassword",
            "passwd", "auth", "2fa", "totp"
    );

    private static final DateTimeFormatter FILE_DAY =
            DateTimeFormatter.ofPattern("yyyy-MM-dd");

    private static final DateTimeFormatter CLOCK =
            DateTimeFormatter.ofPattern("HH:mm:ss");

    private static final Pattern FILE_PATTERN =
            Pattern.compile("gravis-sight-\\d{4}-\\d{2}-\\d{2}\\.jsonl");

    private static final Gson GSON = new Gson();

    private static final Path DIR = Path.of("logs");

    private SightLog() {
    }

    /* ---------------------------------------------------------------- */
    /* Writes                                                           */
    /* ---------------------------------------------------------------- */

    public static void command(ServerCommandSource source, String raw) {
        if (!Gravis.CONFIG.sightLogCommands || raw == null) {
            return;
        }

        JsonObject line = base("command");

        if (source.getEntity() instanceof ServerPlayerEntity player) {
            actor(line, player);
            line.addProperty(
                    "region",
                    regionOf(player.getBlockPos())
            );
            line.addProperty(
                    "world",
                    worldOf(player.getEntityWorld())
            );
        } else {
            line.addProperty("actor", source.getName());
            line.addProperty("uuid", "");
        }

        line.addProperty("detail", redact(raw));
        append(line);
    }

    public static void creative(ServerPlayerEntity player, ItemStack stack) {
        if (!Gravis.CONFIG.sightLogCreative
                || player == null
                || stack == null
                || stack.isEmpty()) {
            return;
        }

        JsonObject line = base("creative");
        actor(line, player);
        line.addProperty("region", regionOf(player.getBlockPos()));
        line.addProperty("world", worldOf(player.getEntityWorld()));
        line.addProperty(
                "detail",
                Registries.ITEM.getId(stack.getItem())
                        + " x" + stack.getCount()
                        + " (creative=" + player.isCreative() + ")"
        );

        append(line);
    }

    /** Records that someone used the sight itself. */
    public static void sight(ServerCommandSource source, String what) {
        JsonObject line = base("sight");

        if (source.getEntity() instanceof ServerPlayerEntity player) {
            actor(line, player);
            line.addProperty("region", regionOf(player.getBlockPos()));
            line.addProperty("world", worldOf(player.getEntityWorld()));
        } else {
            line.addProperty("actor", source.getName());
            line.addProperty("uuid", "");
        }

        line.addProperty("detail", what == null ? "" : what);
        append(line);
    }

    /* ---------------------------------------------------------------- */
    /* Reads                                                            */
    /* ---------------------------------------------------------------- */

    /**
     * The newest {@code limit} lines, oldest first. Reads today's file and
     * yesterday's, which is enough to cover a quiet night.
     */
    public static List<JsonObject> tail(int limit) {
        List<JsonObject> all = new ArrayList<>();

        LocalDate today = LocalDate.now();
        List<LocalDate> days = List.of(
                today,
                today.minusDays(1),
                today.minusDays(2)
        );

        for (LocalDate day : days) {
            Path file = fileFor(day);

            if (!Files.isReadable(file)) {
                continue;
            }

            try {
                for (String raw : Files.readAllLines(file, StandardCharsets.UTF_8)) {
                    JsonObject parsed = parse(raw);

                    if (parsed != null) {
                        all.add(parsed);
                    }
                }
            } catch (IOException exception) {
                Gravis.LOGGER.warn("Sight: could not read {}", file, exception);
            }
        }

        if (all.size() <= limit) {
            return all;
        }

        return new ArrayList<>(all.subList(all.size() - limit, all.size()));
    }

    public static String format(JsonObject line) {
        String time = "";
        try {
            long epoch = line.get("epoch").getAsLong();
            time = LocalTime.ofInstant(
                    Instant.ofEpochMilli(epoch),
                    ZoneId.systemDefault()
            ).format(CLOCK);
        } catch (RuntimeException ignored) {
            // a line without a usable timestamp still prints
        }

        String where = text(line, "world");
        String region = text(line, "region");
        String suffix = where.isEmpty() && region.isEmpty()
                ? ""
                : " [" + (where.isEmpty() ? "?" : where)
                        + (region.isEmpty() ? "" : " " + region) + "]";

        return time + " " + text(line, "type")
                + " " + text(line, "actor")
                + ": " + text(line, "detail")
                + suffix;
    }

    /** Deletes day files older than the configured retention. */
    public static void prune() {
        int days = Math.max(1, Gravis.CONFIG.sightLogDays);
        LocalDate cutoff = LocalDate.now().minusDays(days - 1L);

        if (!Files.isDirectory(DIR)) {
            return;
        }

        try (DirectoryStream<Path> stream =
                     Files.newDirectoryStream(DIR, "gravis-sight-*.jsonl")) {
            for (Path file : stream) {
                String name = file.getFileName().toString();

                if (!FILE_PATTERN.matcher(name).matches()) {
                    continue;
                }

                String day = name.substring(
                        "gravis-sight-".length(),
                        name.length() - ".jsonl".length()
                );

                try {
                    if (LocalDate.parse(day, FILE_DAY).isBefore(cutoff)) {
                        Files.deleteIfExists(file);
                    }
                } catch (DateTimeParseException ignored) {
                    // not our file after all
                }
            }
        } catch (IOException exception) {
            Gravis.LOGGER.warn("Sight: could not prune {}", DIR, exception);
        }
    }

    /* ---------------------------------------------------------------- */
    /* Helpers                                                          */
    /* ---------------------------------------------------------------- */

    private static JsonObject base(String type) {
        JsonObject line = new JsonObject();
        line.addProperty("epoch", System.currentTimeMillis());
        line.addProperty("type", type);
        return line;
    }

    private static void actor(JsonObject line, ServerPlayerEntity player) {
        line.addProperty("actor", player.getGameProfile().name());
        line.addProperty("uuid", player.getUuidAsString());
    }

    private static String text(JsonObject line, String key) {
        try {
            return line.get(key).getAsString();
        } catch (RuntimeException exception) {
            return "";
        }
    }

    private static String redact(String raw) {
        String command = raw.startsWith("/") ? raw.substring(1) : raw;
        int space = command.indexOf(' ');

        String root = (space < 0 ? command : command.substring(0, space))
                .toLowerCase(Locale.ROOT);

        String body = SECRET_COMMANDS.contains(root)
                ? root + " ****"
                : command;

        if (body.length() > 240) {
            body = body.substring(0, 240) + "...";
        }

        return "/" + body;
    }

    /** "region x,z" of the 512-block cell that contains the position. */
    public static String regionOf(BlockPos pos) {
        int rx = Math.floorDiv(pos.getX(), REGION_BLOCKS);
        int rz = Math.floorDiv(pos.getZ(), REGION_BLOCKS);
        return rx + "," + rz;
    }

    public static String worldOf(World world) {
        return world.getRegistryKey().getValue().getPath();
    }

    /** Started in a region cell range, for the players table. */
    public static String cellOf(BlockPos pos) {
        int rx = Math.floorDiv(pos.getX(), REGION_BLOCKS);
        int rz = Math.floorDiv(pos.getZ(), REGION_BLOCKS);
        return "x " + (rx * REGION_BLOCKS) + ".." + (rx * REGION_BLOCKS + REGION_BLOCKS)
                + ", z " + (rz * REGION_BLOCKS) + ".." + (rz * REGION_BLOCKS + REGION_BLOCKS);
    }

    /** Squared distance, in the same dimension only. */
    public static boolean within(Entity from, Entity to, int chunks) {
        if (from == null || to == null
                || from.getEntityWorld() != to.getEntityWorld()) {
            return false;
        }

        double blocks = chunks * 16.0;
        return from.squaredDistanceTo(to) <= blocks * blocks;
    }

    private static void append(JsonObject line) {
        Path file = fileFor(LocalDate.now());

        try {
            Files.createDirectories(DIR);
            Files.writeString(
                    file,
                    GSON.toJson(line) + System.lineSeparator(),
                    StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE,
                    StandardOpenOption.APPEND
            );
        } catch (IOException exception) {
            /*
             * Never let the record break the game: log once per failure
             * and let the command run.
             */
            Gravis.LOGGER.warn("Sight: could not append to {}", file, exception);
        }
    }

    private static Path fileFor(LocalDate day) {
        return DIR.resolve("gravis-sight-" + day.format(FILE_DAY) + ".jsonl");
    }

    private static JsonObject parse(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }

        try {
            return GSON.fromJson(raw, JsonObject.class);
        } catch (RuntimeException exception) {
            return null;
        }
    }
}

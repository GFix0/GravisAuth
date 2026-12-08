package mod.gfix.dev.gravis.audit;

import com.google.gson.JsonObject;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.suggestion.SuggestionProvider;
import mod.gfix.dev.gravis.Gravis;
import mod.gfix.dev.gravis.world.wasteland.Wasteland;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.minecraft.command.CommandSource;
import net.minecraft.entity.player.PlayerInventory;
import net.minecraft.item.ItemStack;
import net.minecraft.registry.Registries;
import net.minecraft.server.command.CommandManager;
import net.minecraft.server.command.ServerCommandSource;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.text.MutableText;
import net.minecraft.text.Text;
import net.minecraft.util.Formatting;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

/**
 * The Blacksmith's sight, as a command: {@code /sight}.
 *
 * <pre>
 * /sight players          who is online, their dimension and 512-block cell
 * /sight inv &lt;player&gt;     their inventory, only within sightInventoryChunks
 * /sight log [count]      the newest audit lines
 * /sight creative [count] the newest creative-menu pulls
 * </pre>
 *
 * <p>The holder list is {@code sightHolders} in {@code config/gravis.json};
 * the console and the Wasteland owner always pass. Nobody else does - not
 * even an op, because this is the Blacksmith's authority, not a staff
 * tool, and the point of the log is that it has exactly one reader.
 *
 * <p>Every use writes a {@code sight} line of its own, so the reader is
 * read too.
 */
public final class SightCommands {

    private static final SuggestionProvider<ServerCommandSource> NAMES =
            (context, builder) -> CommandSource.suggestMatching(
                    context.getSource()
                            .getServer()
                            .getPlayerManager()
                            .getPlayerList()
                            .stream()
                            .map(player -> player.getGameProfile().name()),
                    builder
            );

    private SightCommands() {
    }

    public static void initialize() {
        Stealth.probe();

        ServerLifecycleEvents.SERVER_STARTED.register(server -> SightLog.prune());

        CommandRegistrationCallback.EVENT.register(
                (dispatcher, registryAccess, environment) ->
                        dispatcher.register(
                                CommandManager.literal("sight")
                                        .requires(SightCommands::canSee)
                                        .executes(context -> help(context.getSource()))
                                        .then(CommandManager.literal("players")
                                                .executes(context -> players(context.getSource())))
                                        .then(CommandManager.literal("inv")
                                                .then(CommandManager.argument(
                                                                "player",
                                                                StringArgumentType.word()
                                                        )
                                                        .suggests(NAMES)
                                                        .executes(context -> inventory(
                                                                context.getSource(),
                                                                StringArgumentType.getString(
                                                                        context,
                                                                        "player"
                                                                )
                                                        ))))
                                        .then(CommandManager.literal("log")
                                                .executes(context -> log(
                                                        context.getSource(),
                                                        25
                                                ))
                                                .then(CommandManager.argument(
                                                                "count",
                                                                IntegerArgumentType
                                                                        .integer(1, 100)
                                                        )
                                                        .executes(context -> log(
                                                                context.getSource(),
                                                                IntegerArgumentType.getInteger(
                                                                        context,
                                                                        "count"
                                                                )
                                                        ))))
                                        .then(CommandManager.literal("creative")
                                                .executes(context -> creative(
                                                        context.getSource(),
                                                        25
                                                ))
                                                .then(CommandManager.argument(
                                                                "count",
                                                                IntegerArgumentType
                                                                        .integer(1, 100)
                                                        )
                                                        .executes(context -> creative(
                                                                context.getSource(),
                                                                IntegerArgumentType.getInteger(
                                                                        context,
                                                                        "count"
                                                                )
                                                        ))))
                        )
        );
    }

    /* ---------------------------------------------------------------- */
    /* Access                                                           */
    /* ---------------------------------------------------------------- */

    private static boolean canSee(ServerCommandSource source) {
        if (!(source.getEntity() instanceof ServerPlayerEntity player)) {
            return true;
        }

        String name = player.getGameProfile().name();

        for (String holder : Gravis.CONFIG.sightHolders) {
            if (holder != null && holder.equalsIgnoreCase(name)) {
                return true;
            }
        }

        return Wasteland.isOwner(player);
    }

    /**
     * Runtime gate. {@code requires} is evaluated when the command is
     * parsed, but {@code execute as <someone>} maps the entity afterwards,
     * so the check is repeated against the source that actually runs it.
     */
    private static boolean allowed(ServerCommandSource source) {
        if (canSee(source)) {
            return true;
        }

        source.sendError(Text.literal("Only the Blacksmith can do that."));
        return false;
    }

    /* ---------------------------------------------------------------- */
    /* Commands                                                         */
    /* ---------------------------------------------------------------- */

    private static int help(ServerCommandSource source) {
        if (!allowed(source)) {
            return 0;
        }

        header(source, "Sight");
        line(source, "/sight players - who is online and where, by region");
        line(source, "/sight inv <player> - their inventory, if within "
                + Gravis.CONFIG.sightInventoryChunks + " chunks");
        line(source, "/sight log [count] - newest commands, creative pulls"
                + " and looks");
        line(source, "/sight creative [count] - newest creative-menu pulls");
        return 1;
    }

    private static int players(ServerCommandSource source) {
        if (!allowed(source)) {
            return 0;
        }

        SightLog.sight(source, "players");

        Collection<ServerPlayerEntity> online = source.getServer()
                .getPlayerManager()
                .getPlayerList();

        if (online.isEmpty()) {
            source.sendFeedback(
                    () -> Text.literal("Nobody is online.").formatted(Formatting.GRAY),
                    false
            );
            return 1;
        }

        header(source, "Online: " + online.size());

        for (ServerPlayerEntity player : online) {
            String name = player.getGameProfile().name();
            String world = SightLog.worldOf(player.getEntityWorld());
            String region = SightLog.regionOf(player.getBlockPos());
            String cell = SightLog.cellOf(player.getBlockPos());
            boolean veiled = Stealth.isVeiled(player);
            boolean unseen = veiled && Stealth.isUnseen(player);

            source.sendFeedback(
                    () -> {
                        MutableText line = Text.literal(" - ")
                                .append(Text.literal(name).formatted(
                                        Formatting.AQUA
                                ))
                                .append(Text.literal(
                                        " - " + world + ", region " + region
                                                + " (" + cell + ")"
                                ).formatted(Formatting.GRAY));

                        if (veiled) {
                            line.append(Text.literal(" veiled")
                                    .formatted(Formatting.DARK_PURPLE));
                        }

                        if (unseen) {
                            line.append(Text.literal(" unseen")
                                    .formatted(Formatting.DARK_GRAY));
                        }

                        return line;
                    },
                    false
            );
        }

        return 1;
    }

    private static int inventory(ServerCommandSource source, String target) {
        if (!allowed(source)) {
            return 0;
        }

        ServerPlayerEntity player = source.getServer()
                .getPlayerManager()
                .getPlayer(target);

        if (player == null) {
            source.sendError(Text.literal(target + " is not online."));
            return 0;
        }

        int chunks = Math.max(1, Gravis.CONFIG.sightInventoryChunks);

        if (source.getEntity() instanceof ServerPlayerEntity viewer
                && !SightLog.within(viewer, player, chunks)) {
            SightLog.sight(source, "inv " + target + " (refused, too far)");
            source.sendError(Text.literal(
                    "Too far: the sight reads an inventory only within "
                            + chunks + " chunks."
            ));
            return 0;
        }

        SightLog.sight(source, "inv " + target);

        PlayerInventory inventory = player.getInventory();
        List<String> found = new ArrayList<>();

        for (int slot = 0; slot < inventory.size(); slot++) {
            ItemStack stack = inventory.getStack(slot);

            if (stack.isEmpty()) {
                continue;
            }

            found.add(label(slot) + " " + Registries.ITEM.getId(stack.getItem())
                    + " x" + stack.getCount());
        }

        header(source, "Inventory of " + player.getGameProfile().name()
                + (Stealth.isVeiled(player)
                        ? (Stealth.isUnseen(player)
                                ? " (veiled, unseen)"
                                : " (veiled)")
                        : "")
                + " (" + found.size() + " stack(s))");

        if (found.isEmpty()) {
            line(source, "empty");
            return 1;
        }

        for (String entry : found) {
            line(source, entry);
        }

        return found.size();
    }

    private static String label(int slot) {
        return switch (slot) {
            case 36 -> "feet";
            case 37 -> "legs";
            case 38 -> "chest";
            case 39 -> "head";
            case 40 -> "offhand";
            default -> "slot " + slot;
        };
    }

    private static int log(ServerCommandSource source, int count) {
        if (!allowed(source)) {
            return 0;
        }

        SightLog.sight(source, "log");

        List<JsonObject> lines = SightLog.tail(count);

        if (lines.isEmpty()) {
            source.sendFeedback(
                    () -> Text.literal("The record is empty.").formatted(Formatting.GRAY),
                    false
            );
            return 1;
        }

        header(source, "Record: " + lines.size() + " line(s)");

        for (JsonObject entry : lines) {
            line(source, SightLog.format(entry));
        }

        return lines.size();
    }

    private static int creative(ServerCommandSource source, int count) {
        if (!allowed(source)) {
            return 0;
        }

        SightLog.sight(source, "creative");

        List<JsonObject> lines = new ArrayList<>();

        for (JsonObject entry : SightLog.tail(Math.min(100, count * 8))) {
            try {
                if ("creative".equals(entry.get("type").getAsString())) {
                    lines.add(entry);
                }
            } catch (RuntimeException ignored) {
                // a line without a type is not a creative line
            }
        }

        if (lines.size() > count) {
            lines = lines.subList(lines.size() - count, lines.size());
        }

        if (lines.isEmpty()) {
            source.sendFeedback(
                    () -> Text.literal("No creative pulls on the record.")
                            .formatted(Formatting.GRAY),
                    false
            );
            return 1;
        }

        header(source, "Creative pulls: " + lines.size());

        for (JsonObject entry : lines) {
            line(source, SightLog.format(entry));
        }

        return lines.size();
    }

    /* ---------------------------------------------------------------- */
    /* Output                                                           */
    /* ---------------------------------------------------------------- */

    private static void header(ServerCommandSource source, String text) {
        source.sendFeedback(
                () -> Text.literal(text).formatted(Formatting.GOLD),
                false
        );
    }

    private static void line(ServerCommandSource source, String text) {
        source.sendFeedback(
                () -> Text.literal(text).formatted(Formatting.GRAY),
                false
        );
    }
}

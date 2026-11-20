package mod.gfix.dev.gravis.moderation;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.tree.CommandNode;
import mod.gfix.dev.gravis.compat.LuckPermsCompat;
import mod.gfix.dev.gravis.mixin.CommandNodeAccessor;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.minecraft.command.argument.GameProfileArgumentType;
import net.minecraft.command.permission.PermissionCheck;
import net.minecraft.server.PlayerConfigEntry;
import net.minecraft.server.command.CommandManager;
import net.minecraft.server.command.ServerCommandSource;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.text.Text;

import java.time.Instant;
import java.time.ZoneId;
import java.util.Collection;
import java.util.List;
import java.util.UUID;

import static com.mojang.brigadier.arguments.StringArgumentType.getString;
import static com.mojang.brigadier.arguments.StringArgumentType.greedyString;
import static com.mojang.brigadier.arguments.StringArgumentType.word;

/**
 * {@code /ban}, {@code /mute}, {@code /warn} and their undo commands.
 *
 * <p>Vanilla already owns {@code /ban}, and it can ban permanently. The
 * rules do not allow that, so the vanilla node is removed from the root
 * before ours is registered — Brigadier merges a second registration into
 * the existing node instead of replacing it.
 *
 * <p>Warnings and mutes are staff actions. Bans are the Judge's decision;
 * the permission node is separate so staff can be given the first two
 * without the third.
 */
public final class ModerationCommands {

    private static final String WARN_NODE = "gravis.moderation.warn";
    private static final String MUTE_NODE = "gravis.moderation.mute";
    private static final String BAN_NODE = "gravis.moderation.ban";

    private ModerationCommands() {
    }

    public static void initialize() {
        CommandRegistrationCallback.EVENT.register(
                (dispatcher, registryAccess, environment) -> {
                    dropVanillaBan(dispatcher);
                    dispatcher.register(ban());
                    dispatcher.register(unban());
                    dispatcher.register(mute());
                    dispatcher.register(unmute());
                    dispatcher.register(warn());
                    dispatcher.register(unwarn());
                }
        );
    }

    private static void dropVanillaBan(
            CommandDispatcher<ServerCommandSource> dispatcher
    ) {
        CommandNode<ServerCommandSource> root = dispatcher.getRoot();
        CommandNodeAccessor accessor = (CommandNodeAccessor) root;

        accessor.gravis$getChildren().remove("ban");
        accessor.gravis$getLiterals().remove("ban");
    }

    private static LiteralArgumentBuilder<ServerCommandSource> ban() {
        return CommandManager.literal("ban")
                .requires(source -> can(source, BAN_NODE, CommandManager.ADMINS_CHECK))
                .then(CommandManager.literal("list")
                        .executes(ModerationCommands::banList))
                .then(CommandManager.argument("player", GameProfileArgumentType.gameProfile())
                        .then(CommandManager.argument("duration", word())
                                .then(CommandManager.argument("reason", greedyString())
                                        .executes(ModerationCommands::banPlayer))));
    }

    private static LiteralArgumentBuilder<ServerCommandSource> unban() {
        return CommandManager.literal("unban")
                .requires(source -> can(source, BAN_NODE, CommandManager.ADMINS_CHECK))
                .then(CommandManager.argument("player", GameProfileArgumentType.gameProfile())
                        .executes(ModerationCommands::unbanPlayer));
    }

    private static LiteralArgumentBuilder<ServerCommandSource> mute() {
        return CommandManager.literal("mute")
                .requires(source -> can(source, MUTE_NODE, CommandManager.GAMEMASTERS_CHECK))
                .then(CommandManager.literal("list")
                        .executes(ModerationCommands::muteList))
                .then(CommandManager.argument("player", GameProfileArgumentType.gameProfile())
                        .then(CommandManager.argument("duration", word())
                                .then(CommandManager.argument("reason", greedyString())
                                        .executes(ModerationCommands::mutePlayer))));
    }

    private static LiteralArgumentBuilder<ServerCommandSource> unmute() {
        return CommandManager.literal("unmute")
                .requires(source -> can(source, MUTE_NODE, CommandManager.GAMEMASTERS_CHECK))
                .then(CommandManager.argument("player", GameProfileArgumentType.gameProfile())
                        .executes(ModerationCommands::unmutePlayer));
    }

    private static LiteralArgumentBuilder<ServerCommandSource> warn() {
        return CommandManager.literal("warn")
                .requires(source -> can(source, WARN_NODE, CommandManager.GAMEMASTERS_CHECK))
                .then(CommandManager.literal("list")
                        .then(CommandManager.argument("player", GameProfileArgumentType.gameProfile())
                                .executes(ModerationCommands::warnList)))
                .then(CommandManager.literal("clear")
                        .then(CommandManager.argument("player", GameProfileArgumentType.gameProfile())
                                .executes(ModerationCommands::warnClear)))
                .then(CommandManager.argument("player", GameProfileArgumentType.gameProfile())
                        .then(CommandManager.argument("reason", greedyString())
                                .executes(ModerationCommands::warnPlayer)));
    }

    /**
     * Takes back the newest warning. Given by mistake is the usual case:
     * the command is short so it can be typed while the mistake is fresh.
     */
    private static LiteralArgumentBuilder<ServerCommandSource> unwarn() {
        return CommandManager.literal("unwarn")
                .requires(source -> can(source, WARN_NODE, CommandManager.GAMEMASTERS_CHECK))
                .then(CommandManager.argument("player", GameProfileArgumentType.gameProfile())
                        .executes(ModerationCommands::unwarnPlayer));
    }

    private static int banPlayer(CommandContext<ServerCommandSource> context) {
        PlayerRef target = resolve(context);

        if (target == null) {
            return 0;
        }

        long duration = duration(
                context,
                getString(context, "duration"),
                Moderation.MAX_BAN_MS
        );

        if (duration < 0) {
            return 0;
        }

        String reason = getString(context, "reason").trim();
        String by = context.getSource().getName();

        if (reason.isEmpty()) {
            return error(context, "A reason is required.");
        }

        Moderation.Outcome outcome = Moderation.ban(
                target.uuid(),
                target.name(),
                duration,
                reason,
                by
        );

        if (!outcome.ok()) {
            return error(context, outcome.message());
        }

        feedback(context, outcome.message());

        ServerPlayerEntity online = online(context, target);

        if (online != null) {
            Moderation.Punishment ban = Moderation.activeBan(
                    target.uuid(),
                    target.name()
            );

            if (ban != null) {
                online.networkHandler.disconnect(
                        Text.literal(Moderation.banMessage(ban))
                );
            }
        }

        return 1;
    }

    private static int unbanPlayer(CommandContext<ServerCommandSource> context) {
        PlayerRef target = resolve(context);

        if (target == null) {
            return 0;
        }

        return reply(
                context,
                Moderation.unban(target.uuid(), target.name())
        );
    }

    private static int banList(CommandContext<ServerCommandSource> context) {
        List<Moderation.Punishment> bans = Moderation.activeBans();

        if (bans.isEmpty()) {
            feedback(context, "No active bans.");
            return 0;
        }

        for (Moderation.Punishment ban : bans) {
            feedback(context, ban.name()
                    + " — " + Moderation.remaining(ban.expiresAt())
                    + " left — " + ban.reason()
                    + " (by " + ban.by() + ")");
        }

        return bans.size();
    }

    private static int mutePlayer(CommandContext<ServerCommandSource> context) {
        PlayerRef target = resolve(context);

        if (target == null) {
            return 0;
        }

        long duration = duration(
                context,
                getString(context, "duration"),
                Moderation.MAX_MUTE_MS
        );

        if (duration < 0) {
            return 0;
        }

        String reason = getString(context, "reason").trim();
        String by = context.getSource().getName();

        if (reason.isEmpty()) {
            return error(context, "A reason is required.");
        }

        Moderation.Outcome outcome = Moderation.mute(
                target.uuid(),
                target.name(),
                duration,
                reason,
                by
        );

        if (!outcome.ok()) {
            return error(context, outcome.message());
        }

        feedback(context, outcome.message());

        ServerPlayerEntity online = online(context, target);

        if (online != null) {
            Moderation.Punishment mute = Moderation.activeMute(
                    target.uuid(),
                    target.name()
            );

            if (mute != null) {
                online.sendMessage(Text.literal(Moderation.muteMessage(mute)));
            }
        }

        return 1;
    }

    private static int unmutePlayer(CommandContext<ServerCommandSource> context) {
        PlayerRef target = resolve(context);

        if (target == null) {
            return 0;
        }

        return reply(
                context,
                Moderation.unmute(target.uuid(), target.name())
        );
    }

    private static int muteList(CommandContext<ServerCommandSource> context) {
        List<Moderation.Punishment> mutes = Moderation.activeMutes();

        if (mutes.isEmpty()) {
            feedback(context, "No active mutes.");
            return 0;
        }

        for (Moderation.Punishment mute : mutes) {
            feedback(context, mute.name()
                    + " — " + Moderation.remaining(mute.expiresAt())
                    + " left — " + mute.reason()
                    + " (by " + mute.by() + ")");
        }

        return mutes.size();
    }

    private static int warnPlayer(CommandContext<ServerCommandSource> context) {
        PlayerRef target = resolve(context);

        if (target == null) {
            return 0;
        }

        String reason = getString(context, "reason").trim();
        String by = context.getSource().getName();

        if (reason.isEmpty()) {
            return error(context, "A reason is required.");
        }

        Moderation.Outcome outcome = Moderation.warn(
                target.uuid(),
                target.name(),
                reason,
                by
        );

        if (!outcome.ok()) {
            return error(context, outcome.message());
        }

        List<Moderation.Punishment> active = Moderation.activeWarnings(
                target.uuid(),
                target.name()
        );

        feedback(context, outcome.message() + " (" + active.size()
                + "/3 active warnings)");

        if (active.size() >= 3) {
            feedback(context, "Three active warnings: the Judge decides "
                    + "on a ban of 3-30 days.");
        }

        ServerPlayerEntity online = online(context, target);

        if (online != null) {
            online.sendMessage(Text.literal("Warning " + active.size()
                    + "/3 from " + by + ": " + reason));
        }

        return 1;
    }

    private static int warnList(CommandContext<ServerCommandSource> context) {
        PlayerRef target = resolve(context);

        if (target == null) {
            return 0;
        }

        List<Moderation.Punishment> warnings = Moderation.activeWarnings(
                target.uuid(),
                target.name()
        );

        if (warnings.isEmpty()) {
            feedback(context, target.name() + " has no active warnings.");
            return 0;
        }

        feedback(context, target.name() + " has " + warnings.size()
                + " active warning(s):");

        for (Moderation.Punishment warning : warnings) {
            feedback(context, "- " + date(warning.createdAt())
                    + " — " + warning.reason()
                    + " (by " + warning.by() + ", expires in "
                    + Moderation.remaining(warning.expiresAt()) + ")");
        }

        return warnings.size();
    }

    private static int warnClear(CommandContext<ServerCommandSource> context) {
        PlayerRef target = resolve(context);

        if (target == null) {
            return 0;
        }

        return reply(
                context,
                Moderation.clearWarnings(target.uuid(), target.name())
        );
    }

    private static int unwarnPlayer(CommandContext<ServerCommandSource> context) {
        PlayerRef target = resolve(context);

        if (target == null) {
            return 0;
        }

        Moderation.Outcome outcome = Moderation.undoWarning(
                target.uuid(),
                target.name()
        );

        if (!outcome.ok()) {
            return error(context, outcome.message());
        }

        int left = Moderation.activeWarnings(target.uuid(), target.name())
                .size();

        feedback(context, outcome.message() + " (" + left + " left)");

        return 1;
    }

    // ------------------------------------------------------------- helpers

    private static boolean can(
            ServerCommandSource source,
            String node,
            PermissionCheck fallback
    ) {
        ServerPlayerEntity player = source.getPlayer();

        if (player != null
                && LuckPermsCompat.isAvailable()
                && LuckPermsCompat.hasPermission(player.getUuid(), node)) {
            return true;
        }

        return fallback.allows(source.getPermissions());
    }

    private static long duration(
            CommandContext<ServerCommandSource> context,
            String input,
            long maximum
    ) {
        long milliseconds = Moderation.parseDuration(input);

        if (milliseconds < 0) {
            error(context, "Duration must look like 30m, 12h or 7d.");
            return -1;
        }

        if (milliseconds > maximum) {
            error(context, "The maximum is "
                    + Moderation.formatDuration(maximum) + ".");
            return -1;
        }

        return milliseconds;
    }

    private static PlayerRef resolve(CommandContext<ServerCommandSource> context) {
        Collection<PlayerConfigEntry> entries;

        try {
            entries = GameProfileArgumentType.getProfileArgument(
                    context,
                    "player"
            );
        } catch (CommandSyntaxException exception) {
            error(context, "Unknown player.");
            return null;
        }

        if (entries.isEmpty()) {
            error(context, "No player matched.");
            return null;
        }

        PlayerConfigEntry entry = entries.iterator().next();
        ServerPlayerEntity online = null;

        if (entry.name() != null) {
            online = context.getSource().getServer()
                    .getPlayerManager()
                    .getPlayer(entry.name());
        }

        if (online == null && entry.id() != null) {
            online = context.getSource().getServer()
                    .getPlayerManager()
                    .getPlayer(entry.id());
        }

        String name = online != null
                ? online.getGameProfile().name()
                : entry.name();

        if (name == null || name.isBlank()) {
            error(context, "That player has no name yet.");
            return null;
        }

        UUID uuid = online == null ? null : online.getUuid();
        return new PlayerRef(uuid, name);
    }

    private static ServerPlayerEntity online(
            CommandContext<ServerCommandSource> context,
            PlayerRef target
    ) {
        if (target.uuid() != null) {
            ServerPlayerEntity player = context.getSource().getServer()
                    .getPlayerManager()
                    .getPlayer(target.uuid());

            if (player != null) {
                return player;
            }
        }

        return context.getSource().getServer()
                .getPlayerManager()
                .getPlayer(target.name());
    }

    private static String date(long timestamp) {
        return Instant.ofEpochMilli(timestamp)
                .atZone(ZoneId.systemDefault())
                .toLocalDate()
                .toString();
    }

    private static int reply(
            CommandContext<ServerCommandSource> context,
            Moderation.Outcome outcome
    ) {
        if (outcome.ok()) {
            feedback(context, outcome.message());
            return 1;
        }

        return error(context, outcome.message());
    }

    private static void feedback(
            CommandContext<ServerCommandSource> context,
            String message
    ) {
        context.getSource().sendFeedback(
                () -> Text.literal(message),
                false
        );
    }

    private static int error(
            CommandContext<ServerCommandSource> context,
            String message
    ) {
        context.getSource().sendError(Text.literal(message));
        return 0;
    }

    private record PlayerRef(UUID uuid, String name) {
    }
}

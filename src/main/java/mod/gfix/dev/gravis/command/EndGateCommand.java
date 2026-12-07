package mod.gfix.dev.gravis.command;

import com.mojang.brigadier.context.CommandContext;
import mod.gfix.dev.gravis.Gravis;
import mod.gfix.dev.gravis.world.EndGate;
import mod.gfix.dev.gravis.world.wasteland.Wasteland;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.minecraft.command.permission.Permission;
import net.minecraft.command.permission.PermissionLevel;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.command.CommandManager;
import net.minecraft.server.command.ServerCommandSource;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.text.Text;
import net.minecraft.util.Formatting;

/**
 * {@code /theend status|open|close|auto} — the End gate switch.
 *
 * The schedule in {@code endOpenAt} stays the default; a manual choice is
 * written to {@code gravis-endgate.json} and survives restarts. The
 * console and game masters (level 2) may always change it, and so may the
 * Wasteland owner, who is not necessarily an op.
 */
public final class EndGateCommand {

    private EndGateCommand() {
    }

    public static void initialize() {
        CommandRegistrationCallback.EVENT.register(
                (dispatcher, registryAccess, environment) ->
                        dispatcher.register(
                                CommandManager.literal("theend")
                                        .executes(EndGateCommand::status)
                                        .then(CommandManager.literal("status")
                                                .executes(EndGateCommand::status))
                                        .then(CommandManager.literal("open")
                                                .requires(EndGateCommand::canManage)
                                                .executes(context -> change(
                                                        context,
                                                        EndGate.Mode.OPEN
                                                )))
                                        .then(CommandManager.literal("close")
                                                .requires(EndGateCommand::canManage)
                                                .executes(context -> change(
                                                        context,
                                                        EndGate.Mode.CLOSED
                                                )))
                                        .then(CommandManager.literal("auto")
                                                .requires(EndGateCommand::canManage)
                                                .executes(context -> change(
                                                        context,
                                                        EndGate.Mode.AUTO
                                                )))
                        )
        );
    }

    private static boolean canManage(ServerCommandSource source) {
        ServerPlayerEntity player = source.getPlayer();

        /* Console, RCON and the panel console have no player. */
        if (player == null) {
            return true;
        }

        if (player.getPermissions().hasPermission(
                new Permission.Level(PermissionLevel.GAMEMASTERS)
        )) {
            return true;
        }

        return Wasteland.isOwner(player);
    }

    private static int status(CommandContext<ServerCommandSource> context) {
        context.getSource().sendFeedback(
                () -> Text.literal(EndGate.statusText()),
                false
        );

        return 1;
    }

    private static int change(
            CommandContext<ServerCommandSource> context,
            EndGate.Mode mode
    ) {
        MinecraftServer server = context.getSource().getServer();

        EndGate.setMode(server, mode);

        String text = EndGate.statusText();

        server.getPlayerManager().broadcast(
                Text.literal(text).formatted(Formatting.GOLD),
                false
        );

        Gravis.LOGGER.info(
                "End gate set to {} by {}.",
                mode,
                context.getSource().getName()
        );

        return 1;
    }
}

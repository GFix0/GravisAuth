package mod.gfix.dev.gravis.command;

import com.mojang.brigadier.context.CommandContext;
import mod.gfix.dev.gravis.account.GravisAccount;
import mod.gfix.dev.gravis.account.PlayerAccounts;
import mod.gfix.dev.gravis.world.EndGate;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.minecraft.server.command.CommandManager;
import net.minecraft.server.command.ServerCommandSource;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.text.Text;

import java.util.List;

/**
 * {@code /gravis} — what the server knows about the caller.
 *
 * Useful the moment two accounts are one click apart: the pause screen
 * says nothing about which Gravis account is attached, and an admin
 * action taken from the wrong account is hard to explain afterwards.
 */
public final class GravisCommand {

    private GravisCommand() {
    }

    public static void initialize() {
        CommandRegistrationCallback.EVENT.register(
                (dispatcher, registryAccess, environment) ->
                        dispatcher.register(
                                CommandManager.literal("gravis")
                                        .executes(GravisCommand::whoami)
                                        .then(CommandManager.literal("whoami")
                                                .executes(GravisCommand::whoami))
                                        .then(CommandManager.literal("end")
                                                .executes(GravisCommand::end))
                                        .then(CommandManager.literal("accounts")
                                                .requires(
                                                        CommandManager
                                                                .requirePermissionLevel(
                                                                        CommandManager
                                                                                .GAMEMASTERS_CHECK
                                                                )
                                                )
                                                .executes(GravisCommand::accounts))
                        )
        );
    }

    private static int whoami(CommandContext<ServerCommandSource> context) {
        ServerPlayerEntity player;

        try {
            player = context.getSource().getPlayerOrThrow();
        } catch (Exception e) {
            context.getSource().sendError(
                    Text.literal("Run this in game.")
            );
            return 0;
        }

        GravisAccount account = PlayerAccounts.get(player.getUuid());

        if (account == null) {
            context.getSource().sendFeedback(
                    () -> Text.literal(
                            "This session has no Gravis account attached."
                    ),
                    false
            );
            return 0;
        }

        context.getSource().sendFeedback(
                () -> Text.literal(
                        "Gravis account: " + account.getUsername()
                                + " (#" + account.getId() + ")"
                ),
                false
        );

        context.getSource().sendFeedback(
                () -> Text.literal("UUID: " + account.getUuid()),
                false
        );

        context.getSource().sendFeedback(
                () -> Text.literal(endStatus()),
                false
        );

        return 1;
    }

    private static int end(CommandContext<ServerCommandSource> context) {
        context.getSource().sendFeedback(
                () -> Text.literal(endStatus()),
                false
        );

        return 1;
    }

    private static int accounts(CommandContext<ServerCommandSource> context) {
        List<ServerPlayerEntity> players =
                context.getSource().getServer()
                        .getPlayerManager()
                        .getPlayerList();

        if (players.isEmpty()) {
            context.getSource().sendFeedback(
                    () -> Text.literal("Nobody is online."),
                    false
            );
            return 0;
        }

        for (ServerPlayerEntity player : players) {
            GravisAccount account = PlayerAccounts.get(player.getUuid());

            String target = account == null
                    ? "(no account)"
                    : account.getUsername() + " #" + account.getId();

            String line = player.getGameProfile().name() + " -> " + target;

            context.getSource().sendFeedback(
                    () -> Text.literal(line),
                    false
            );
        }

        return players.size();
    }

    private static String endStatus() {
        if (!EndGate.isClosed()) {
            return "The End is open.";
        }

        return "The End is sealed, opens in " + EndGate.remaining() + ".";
    }
}

package mod.gfix.dev.gravis.social;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.tree.CommandNode;
import mod.gfix.dev.gravis.mixin.CommandNodeAccessor;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.minecraft.command.argument.EntityArgumentType;
import net.minecraft.server.command.CommandManager;
import net.minecraft.server.command.ServerCommandSource;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.text.Text;

import static com.mojang.brigadier.arguments.StringArgumentType.getString;
import static com.mojang.brigadier.arguments.StringArgumentType.word;

/**
 * {@code /team} and {@code /party}.
 *
 * <p>Vanilla already owns {@code /team} (scoreboard teams) and puts a
 * permission-level-2 requirement on it. Brigadier's {@code addChild}
 * merges a second registration into the existing node instead of
 * replacing it, requirement included, so the old node has to be removed
 * from the root before ours goes in. LuckPerms drives scoreboard teams
 * through its API, not through the command, so nothing on the server
 * depends on the vanilla command.
 */
public final class SocialCommands {

    private SocialCommands() {
    }

    public static void initialize() {
        CommandRegistrationCallback.EVENT.register((dispatcher, registryAccess, environment) -> {
            dropVanillaTeam(dispatcher);
            dispatcher.register(team());
            dispatcher.register(party());
        });
    }

    private static void dropVanillaTeam(CommandDispatcher<ServerCommandSource> dispatcher) {
        CommandNode<ServerCommandSource> root = dispatcher.getRoot();
        CommandNodeAccessor accessor = (CommandNodeAccessor) root;

        accessor.gravis$getChildren().remove("team");
        accessor.gravis$getLiterals().remove("team");
    }

    private static LiteralArgumentBuilder<ServerCommandSource> team() {
        return CommandManager.literal("team")
                .then(CommandManager.literal("create")
                        .then(CommandManager.argument("name", word())
                                .executes(SocialCommands::teamCreate)))
                .then(CommandManager.literal("invite")
                        .then(CommandManager.argument("player", EntityArgumentType.player())
                                .executes(SocialCommands::teamInvite)))
                .then(CommandManager.literal("leave")
                        .executes(SocialCommands::teamLeave))
                .then(CommandManager.literal("accept")
                        .executes(context -> teamAccept(context, null))
                        .then(CommandManager.argument("team", word())
                                .executes(context -> teamAccept(context, getString(context, "team")))))
                .then(CommandManager.literal("decline")
                        .executes(context -> teamDecline(context, null))
                        .then(CommandManager.argument("team", word())
                                .executes(context -> teamDecline(context, getString(context, "team")))))
                .then(CommandManager.literal("rename")
                        .then(CommandManager.argument("name", word())
                                .executes(SocialCommands::teamRename)))
                .then(CommandManager.literal("delete")
                        .executes(SocialCommands::teamDelete))
                .then(CommandManager.literal("info")
                        .executes(SocialCommands::teamInfo));
    }

    private static LiteralArgumentBuilder<ServerCommandSource> party() {
        return CommandManager.literal("party")
                .then(CommandManager.literal("create")
                        .executes(SocialCommands::partyCreate))
                .then(CommandManager.literal("invite")
                        .then(CommandManager.argument("player", EntityArgumentType.player())
                                .executes(SocialCommands::partyInvite)))
                .then(CommandManager.literal("leave")
                        .executes(SocialCommands::partyLeave))
                .then(CommandManager.literal("accept")
                        .executes(context -> partyAccept(context, null))
                        .then(CommandManager.argument("player", word())
                                .executes(context -> partyAccept(context, getString(context, "player")))))
                .then(CommandManager.literal("decline")
                        .executes(context -> partyDecline(context, null))
                        .then(CommandManager.argument("player", word())
                                .executes(context -> partyDecline(context, getString(context, "player")))))
                .then(CommandManager.literal("rename")
                        .executes(context -> {
                            context.getSource().sendError(Text.literal(
                                    "A party has no name. Nothing to rename."));
                            return 0;
                        }))
                .then(CommandManager.literal("delete")
                        .executes(SocialCommands::partyDelete))
                .then(CommandManager.literal("info")
                        .executes(SocialCommands::partyInfo));
    }

    private static int teamCreate(CommandContext<ServerCommandSource> context) {
        ServerPlayerEntity player = requirePlayer(context);

        if (player == null) {
            return 0;
        }

        return reply(context, Teams.create(
                context.getSource().getServer(),
                Member.of(player),
                getString(context, "name")
        ));
    }

    private static int teamInvite(CommandContext<ServerCommandSource> context) {
        ServerPlayerEntity player = requirePlayer(context);

        if (player == null) {
            return 0;
        }

        ServerPlayerEntity target = target(context);

        if (target == null) {
            return 0;
        }

        Result result = Teams.invite(Member.of(player), Member.of(target));

        if (result.ok()) {
            Team team = Teams.teamOf(player.getUuid());

            if (team != null) {
                String name = team.name();
                target.sendMessage(Text.literal(player.getGameProfile().name()
                        + " invited you to team " + name
                        + ". Use /team accept " + name
                        + " or /team decline " + name + "."));
            }
        }

        return reply(context, result);
    }

    private static int teamLeave(CommandContext<ServerCommandSource> context) {
        ServerPlayerEntity player = requirePlayer(context);

        if (player == null) {
            return 0;
        }

        return reply(context, Teams.leave(
                context.getSource().getServer(),
                Member.of(player)
        ));
    }

    private static int teamAccept(CommandContext<ServerCommandSource> context, String teamName) {
        ServerPlayerEntity player = requirePlayer(context);

        if (player == null) {
            return 0;
        }

        return reply(context, Teams.accept(
                context.getSource().getServer(),
                Member.of(player),
                teamName
        ));
    }

    private static int teamDecline(CommandContext<ServerCommandSource> context, String teamName) {
        ServerPlayerEntity player = requirePlayer(context);

        if (player == null) {
            return 0;
        }

        return reply(context, Teams.decline(Member.of(player), teamName));
    }

    private static int teamRename(CommandContext<ServerCommandSource> context) {
        ServerPlayerEntity player = requirePlayer(context);

        if (player == null) {
            return 0;
        }

        return reply(context, Teams.rename(
                context.getSource().getServer(),
                Member.of(player),
                getString(context, "name")
        ));
    }

    private static int teamDelete(CommandContext<ServerCommandSource> context) {
        ServerPlayerEntity player = requirePlayer(context);

        if (player == null) {
            return 0;
        }

        return reply(context, Teams.delete(
                context.getSource().getServer(),
                Member.of(player)
        ));
    }

    private static int teamInfo(CommandContext<ServerCommandSource> context) {
        ServerPlayerEntity player = requirePlayer(context);

        if (player == null) {
            return 0;
        }

        return reply(context, Teams.info(Member.of(player)));
    }

    private static int partyCreate(CommandContext<ServerCommandSource> context) {
        ServerPlayerEntity player = requirePlayer(context);

        if (player == null) {
            return 0;
        }

        return reply(context, Parties.create(Member.of(player)));
    }

    private static int partyInvite(CommandContext<ServerCommandSource> context) {
        ServerPlayerEntity player = requirePlayer(context);

        if (player == null) {
            return 0;
        }

        ServerPlayerEntity target = target(context);

        if (target == null) {
            return 0;
        }

        Result result = Parties.invite(Member.of(player), Member.of(target));

        if (result.ok()) {
            String inviter = player.getGameProfile().name();
            target.sendMessage(Text.literal(inviter
                    + " invited you to their party. Use /party accept "
                    + inviter + " or /party decline " + inviter + "."));
        }

        return reply(context, result);
    }

    private static int partyLeave(CommandContext<ServerCommandSource> context) {
        ServerPlayerEntity player = requirePlayer(context);

        if (player == null) {
            return 0;
        }

        return reply(context, Parties.leave(
                context.getSource().getServer(),
                Member.of(player)
        ));
    }

    private static int partyAccept(CommandContext<ServerCommandSource> context, String inviter) {
        ServerPlayerEntity player = requirePlayer(context);

        if (player == null) {
            return 0;
        }

        return reply(context, Parties.accept(
                context.getSource().getServer(),
                Member.of(player),
                inviter
        ));
    }

    private static int partyDecline(CommandContext<ServerCommandSource> context, String inviter) {
        ServerPlayerEntity player = requirePlayer(context);

        if (player == null) {
            return 0;
        }

        return reply(context, Parties.decline(Member.of(player), inviter));
    }

    private static int partyDelete(CommandContext<ServerCommandSource> context) {
        ServerPlayerEntity player = requirePlayer(context);

        if (player == null) {
            return 0;
        }

        return reply(context, Parties.delete(
                context.getSource().getServer(),
                Member.of(player)
        ));
    }

    private static int partyInfo(CommandContext<ServerCommandSource> context) {
        ServerPlayerEntity player = requirePlayer(context);

        if (player == null) {
            return 0;
        }

        return reply(context, Parties.info(Member.of(player)));
    }

    private static ServerPlayerEntity requirePlayer(CommandContext<ServerCommandSource> context) {
        try {
            return context.getSource().getPlayerOrThrow();
        } catch (CommandSyntaxException exception) {
            context.getSource().sendError(Text.literal("Run this in game."));
            return null;
        }
    }

    private static ServerPlayerEntity target(CommandContext<ServerCommandSource> context) {
        try {
            return EntityArgumentType.getPlayer(context, "player");
        } catch (CommandSyntaxException exception) {
            context.getSource().sendError(Text.literal("That player is not online."));
            return null;
        }
    }

    private static int reply(CommandContext<ServerCommandSource> context, Result result) {
        if (result.ok()) {
            context.getSource().sendFeedback(() -> Text.literal(result.message()), false);
            return 1;
        }

        context.getSource().sendError(Text.literal(result.message()));
        return 0;
    }
}

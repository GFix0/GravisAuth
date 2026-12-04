package mod.gfix.dev.gravis.support;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.StringArgumentType;
import mod.gfix.dev.gravis.Gravis;
import mod.gfix.dev.gravis.account.GravisAccount;
import mod.gfix.dev.gravis.account.PlayerAccounts;
import mod.gfix.dev.gravis.database.GravisDatabase;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.minecraft.command.permission.Permission;
import net.minecraft.command.permission.PermissionLevel;
import net.minecraft.server.command.CommandManager;
import net.minecraft.server.command.ServerCommandSource;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.text.ClickEvent;
import net.minecraft.text.Text;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

/**
 * {@code /report <player> <reason>} files a normal support ticket on the
 * website, authored by the reporter's Gravis account, so it lands in the
 * same inbox staff already read and the player can follow the answer at
 * {@code gfix.dev/support/<id>}.
 *
 * <p>This is the one place where the game writes into the site's tables
 * rather than only reading. The database user in {@code config/gravis.json}
 * needs {@code INSERT} on {@code tickets} and {@code ticket_messages};
 * without it the command fails with a message that points at the site
 * instead of a stack trace in chat.
 *
 * <p>Ticket contents are never logged: the logger records the account and
 * the target only.
 */
public final class Reports {

    /** Player names are 3-16 of these; the site never sees anything else. */
    private static final Pattern NAME = Pattern.compile("[A-Za-z0-9_]{3,16}");

    private static final int MAX_REASON = 1000;

    /** When each account last filed a report, to stop chat spam. */
    private static final Map<UUID, Long> LAST_REPORT =
            new ConcurrentHashMap<>();

    private Reports() {
    }

    public static void initialize() {
        CommandRegistrationCallback.EVENT.register(
                (dispatcher, registryAccess, environment) ->
                        register(dispatcher)
        );
    }

    private static void register(CommandDispatcher<ServerCommandSource> dispatcher) {
        dispatcher.register(
                CommandManager.literal("report")
                        .then(CommandManager.argument(
                                        "player",
                                        StringArgumentType.word()
                                )
                                .then(CommandManager.argument(
                                                "reason",
                                                StringArgumentType.greedyString()
                                        )
                                        .executes(context -> report(
                                                context.getSource(),
                                                StringArgumentType.getString(
                                                        context,
                                                        "player"
                                                ),
                                                StringArgumentType.getString(
                                                        context,
                                                        "reason"
                                                )
                                        ))))
        );
    }

    private static int report(
            ServerCommandSource source,
            String target,
            String reason
    ) {
        ServerPlayerEntity player = source.getPlayer();

        if (player == null) {
            source.sendError(Text.literal("Run this in game."));
            return 0;
        }

        if (!Gravis.CONFIG.reportEnabled) {
            source.sendError(Text.literal("In-game reports are disabled."));
            return 0;
        }

        GravisAccount account = PlayerAccounts.get(player.getUuid());

        if (account == null) {
            source.sendError(Text.literal(
                    "You must be signed in to your Gravis account to report."
            ));
            return 0;
        }

        if (!NAME.matcher(target).matches()) {
            source.sendError(Text.literal("That is not a player name."));
            return 0;
        }

        String text = reason == null ? "" : reason.trim();

        if (text.length() < 8) {
            source.sendError(Text.literal(
                    "Describe the problem in at least a few words."
            ));
            return 0;
        }

        if (text.length() > MAX_REASON) {
            text = text.substring(0, MAX_REASON);
        }

        long now = System.currentTimeMillis();
        int cooldown = Math.max(0, Gravis.CONFIG.reportCooldownSeconds)
                * 1000;
        Long last = LAST_REPORT.get(player.getUuid());

        if (last != null && now - last < cooldown) {
            long wait = (cooldown - (now - last)) / 1000L + 1L;

            source.sendError(Text.literal(
                    "You already filed a report; wait " + wait + "s."
            ));
            return 0;
        }

        String subject = "In-game report: " + target;

        String body = "Reported from the game by " + account.getUsername()
                + "\nTarget: " + target
                + "\nWhere: " + player.getEntityWorld().getRegistryKey()
                        .getValue()
                + " " + player.getBlockX()
                + " " + player.getBlockY()
                + " " + player.getBlockZ()
                + "\nWhen: " + Instant.now()
                + "\nReason:\n" + text;

        int id;

        try {
            id = insert(account.getId(), subject, body);
        } catch (Exception exception) {
            Gravis.LOGGER.error(
                    "Could not file a report by {} about {}",
                    account.getUsername(),
                    target,
                    exception
            );

            source.sendError(Text.literal(
                    "The report could not be saved. Open one at gfix.dev/support."
            ));
            return 0;
        }

        LAST_REPORT.put(player.getUuid(), now);

        Gravis.LOGGER.info(
                "Report #{} by {} about {}",
                id,
                account.getUsername(),
                target
        );

        source.sendFeedback(
                () -> Text.literal("Report #" + id
                                + " filed. Read the answer at gfix.dev/support/"
                                + id)
                        .styled(style -> style.withClickEvent(
                                new ClickEvent.OpenUrl(java.net.URI.create(
                                        "https://gfix.dev/support/" + id
                                ))
                        )),
                false
        );

        notifyStaff(source, id, account.getUsername(), target);

        return 1;
    }

    /**
     * One transaction: the ticket row, then its first message. The site's
     * list only needs the ticket; the message carries the detail.
     */
    private static int insert(int userId, String subject, String body)
            throws Exception {

        try (Connection connection = GravisDatabase.connect()) {
            connection.setAutoCommit(false);

            try {
                int id;

                try (PreparedStatement statement = connection.prepareStatement(
                        "INSERT INTO tickets (user_id, subject, status) "
                                + "VALUES (?, ?, 'open')",
                        Statement.RETURN_GENERATED_KEYS
                )) {
                    statement.setInt(1, userId);
                    statement.setString(2, subject);
                    statement.executeUpdate();

                    try (ResultSet keys = statement.getGeneratedKeys()) {
                        if (!keys.next()) {
                            throw new IllegalStateException(
                                    "tickets did not return an id"
                            );
                        }

                        id = keys.getInt(1);
                    }
                }

                try (PreparedStatement statement = connection.prepareStatement(
                        "INSERT INTO ticket_messages "
                                + "(ticket_id, user_id, message, is_internal) "
                                + "VALUES (?, ?, ?, 0)"
                )) {
                    statement.setInt(1, id);
                    statement.setInt(2, userId);
                    statement.setString(3, body);
                    statement.executeUpdate();
                }

                connection.commit();
                return id;
            } catch (Exception exception) {
                connection.rollback();
                throw exception;
            }
        }
    }

    /**
     * Staff online at that moment get a one-line notice. Level 2 is the
     * vanilla "can use command blocks" line, which is what the server's
     * staff accounts carry.
     */
    private static void notifyStaff(
            ServerCommandSource source,
            int id,
            String reporter,
            String target
    ) {
        Text notice = Text.literal(
                "Report #" + id + " from " + reporter + " about " + target
        );

        for (ServerPlayerEntity online : source.getServer()
                .getPlayerManager()
                .getPlayerList()) {
            if (online == source.getPlayer()) {
                continue;
            }

            if (online.getPermissions().hasPermission(
                    new Permission.Level(PermissionLevel.GAMEMASTERS)
            )) {
                online.sendMessage(notice, false);
            }
        }
    }
}

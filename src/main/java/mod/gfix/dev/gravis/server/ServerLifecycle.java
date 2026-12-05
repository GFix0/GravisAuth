package mod.gfix.dev.gravis.server;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.tree.CommandNode;
import mod.gfix.dev.gravis.Gravis;
import mod.gfix.dev.gravis.compat.LuckPermsCompat;
import mod.gfix.dev.gravis.mixin.CommandNodeAccessor;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.minecraft.network.packet.s2c.play.SubtitleS2CPacket;
import net.minecraft.network.packet.s2c.play.TitleFadeS2CPacket;
import net.minecraft.network.packet.s2c.play.TitleS2CPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.command.CommandManager;
import net.minecraft.server.command.ServerCommandSource;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.text.Text;
import net.minecraft.util.Formatting;

import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;

/**
 * {@code /stop} and {@code /restart}, both preceded by a ten second title
 * countdown so nobody loses a fight to an unexplained disconnect.
 *
 * <p>Vanilla {@code /stop} is dropped first: Brigadier merges a second
 * registration into the existing node instead of replacing it, the same
 * reason {@code /ban} is removed in {@code ModerationCommands}.
 *
 * <p>{@code /stop} leaves the process with status 0, which
 * {@code Restart=on-failure} treats as a deliberate stop. {@code /restart}
 * exits with {@link #RESTART_EXIT_CODE}, so systemd starts the server
 * again after its {@code RestartSec}. The exit happens from a separate
 * thread that waits for the server thread to finish, because the world
 * has to be saved before the process may end.
 */
public final class ServerLifecycle {

    /**
     * One node for both: whoever may stop the server may also restart it.
     * The vanilla level 4 check stays as the fallback, so operators who
     * could run {@code /stop} before still can.
     */
    private static final String NODE = "gravis.server.lifecycle";

    private static final int COUNTDOWN_SECONDS = 10;

    /** {@code EX_TEMPFAIL}; any non-zero status restarts the unit. */
    private static final int RESTART_EXIT_CODE = 75;

    /** How long the exit thread waits for the world to be saved. */
    private static final long SHUTDOWN_TIMEOUT_MS =
            TimeUnit.SECONDS.toMillis(60);

    private static volatile boolean stopping;

    private ServerLifecycle() {
    }

    public static void initialize() {
        CommandRegistrationCallback.EVENT.register(
                (dispatcher, registryAccess, environment) -> {
                    dropVanillaStop(dispatcher);
                    dispatcher.register(stop());
                    dispatcher.register(restart());
                }
        );
    }

    private static void dropVanillaStop(
            CommandDispatcher<ServerCommandSource> dispatcher
    ) {
        CommandNode<ServerCommandSource> root = dispatcher.getRoot();
        CommandNodeAccessor accessor = (CommandNodeAccessor) root;

        accessor.gravis$getChildren().remove("stop");
        accessor.gravis$getLiterals().remove("stop");
    }

    private static LiteralArgumentBuilder<ServerCommandSource> stop() {
        return CommandManager.literal("stop")
                .requires(ServerLifecycle::can)
                .executes(context -> begin(context, false));
    }

    private static LiteralArgumentBuilder<ServerCommandSource> restart() {
        return CommandManager.literal("restart")
                .requires(ServerLifecycle::can)
                .executes(context -> begin(context, true));
    }

    private static int begin(
            CommandContext<ServerCommandSource> context,
            boolean restart
    ) {
        MinecraftServer server = context.getSource().getServer();

        if (stopping) {
            context.getSource().sendError(
                    Text.literal("The server is already shutting down.")
            );
            return 0;
        }

        stopping = true;

        String action = restart ? "restart" : "stop";

        Gravis.LOGGER.info(
                "Gravis: {} requested by {}; warning players for {} seconds.",
                action,
                context.getSource().getName(),
                COUNTDOWN_SECONDS
        );

        context.getSource().sendFeedback(
                () -> Text.literal("Server " + action + " in "
                        + COUNTDOWN_SECONDS + " seconds."),
                true
        );

        server.getPlayerManager().broadcast(
                Text.literal("Server " + (restart ? "restarting" : "stopping")
                        + " in " + COUNTDOWN_SECONDS + " seconds."),
                false
        );

        Thread countdown = new Thread(
                () -> count(server, restart),
                "gravis-shutdown"
        );
        countdown.setDaemon(true);
        countdown.start();

        return 1;
    }

    private static void count(MinecraftServer server, boolean restart) {
        try {
            for (int left = COUNTDOWN_SECONDS; left >= 1; left--) {
                int seconds = left;
                later(server, () -> announce(server, seconds));
                Thread.sleep(1000L);
            }
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            return;
        }

        later(server, () -> {
            if (restart) {
                armRestartExit();
            }

            server.stop(false);
        });
    }

    private static void announce(MinecraftServer server, int seconds) {
        Text title = Text.literal("Server Restart...")
                .formatted(Formatting.GOLD, Formatting.BOLD);
        Text subtitle = Text.literal(seconds + "s")
                .formatted(Formatting.RED, Formatting.BOLD);

        for (ServerPlayerEntity player : server.getPlayerManager().getPlayerList()) {
            /*
             * Every second re-sends the whole set: the fade packet restarts
             * the timer, so the title stays on screen and only the number
             * changes.
             */
            player.networkHandler.sendPacket(new TitleFadeS2CPacket(0, 30, 5));
            player.networkHandler.sendPacket(new SubtitleS2CPacket(subtitle));
            player.networkHandler.sendPacket(new TitleS2CPacket(title));
        }
    }

    /**
     * Keeps the process alive until the server thread has finished saving,
     * then exits non-zero with {@link Runtime#halt(int)}.
     *
     * <p>{@code halt} is deliberate. {@code System.exit} enters the
     * shutdown hooks, and spark's hook hangs the JVM after a clean stop:
     * the process ended with status 0, so {@code Restart=on-failure} did
     * not bring the server back and {@code scripts/restart.sh} timed out.
     * The world is already saved by {@code server.stop(false)}; the halt
     * only sets the status and skips the hook that hangs.
     */
    private static void armRestartExit() {
        Thread serverThread = Thread.currentThread();

        Thread watchdog = new Thread(() -> {
            try {
                serverThread.join(SHUTDOWN_TIMEOUT_MS);
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
            }

            Gravis.LOGGER.info(
                    "Gravis: restart, halting with {} so systemd starts "
                            + "the server again.",
                    RESTART_EXIT_CODE
            );

            Runtime.getRuntime().halt(RESTART_EXIT_CODE);
        }, "gravis-restart-exit");

        watchdog.setDaemon(false);
        watchdog.start();
    }

    private static void later(MinecraftServer server, Runnable task) {
        try {
            server.execute(task);
        } catch (RejectedExecutionException ignored) {
            // The server is already gone; there is nobody left to warn.
        }
    }

    private static boolean can(ServerCommandSource source) {
        ServerPlayerEntity player = source.getPlayer();

        if (player != null
                && LuckPermsCompat.isAvailable()
                && LuckPermsCompat.hasPermission(player.getUuid(), NODE)) {
            return true;
        }

        return CommandManager.ADMINS_CHECK.allows(source.getPermissions());
    }
}

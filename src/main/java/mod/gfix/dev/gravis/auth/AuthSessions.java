package mod.gfix.dev.gravis.auth;

import mod.gfix.dev.gravis.Gravis;
import mod.gfix.dev.gravis.crypto.GravisCrypto;
import mod.gfix.dev.gravis.mixin.ServerCommonNetworkHandlerAccessor;
import mod.gfix.dev.gravis.network.GravisNetworking;
import mod.gfix.dev.gravis.network.GravisPayload;
import net.fabricmc.fabric.api.networking.v1.ServerConfigurationNetworking;
import net.minecraft.network.ClientConnection;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerConfigurationNetworkHandler;
import net.minecraft.text.Text;
import net.minecraft.util.Identifier;

import java.security.GeneralSecurityException;
import java.util.Collections;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/**
 * Tracks the pending login of every connection in the configuration
 * phase.
 */
public final class AuthSessions {

    /**
     * Clients drop an idle connection after 30 seconds; stay well below it.
     */
    private static final long KEEP_ALIVE_SECONDS = 10L;

    /*
     * Weak keys: once a connection is gone nothing keeps its handler
     * alive, so abandoned entries are collected automatically.
     */
    private static final Map<ServerConfigurationNetworkHandler, AuthSession>
            SESSIONS = Collections.synchronizedMap(new WeakHashMap<>());

    private static final ScheduledExecutorService TIMEOUTS =
            Executors.newSingleThreadScheduledExecutor(runnable -> {
                Thread thread = new Thread(runnable, "gravis-timeout");
                thread.setDaemon(true);
                return thread;
            });

    private AuthSessions() {
    }

    public static AuthSession create(
            ServerConfigurationNetworkHandler handler
    ) throws GeneralSecurityException {

        AuthSession session = new AuthSession(
                GravisCrypto.generateKeyPair(),
                Gravis.CONFIG.maxAttempts
        );

        SESSIONS.put(handler, session);
        return session;
    }

    public static AuthSession get(ServerConfigurationNetworkHandler handler) {
        return SESSIONS.get(handler);
    }

    public static void remove(ServerConfigurationNetworkHandler handler) {
        AuthSession session = SESSIONS.remove(handler);

        if (session != null) {
            session.close();
        }
    }

    /**
     * Keeps an unauthenticated connection alive while the player types.
     *
     * The client applies a 30 second read timeout, and the server sends
     * nothing after the challenge, so the connection used to be dropped by
     * the client after half a minute. A tiny payload every few seconds
     * resets that timer.
     */
    public static void scheduleKeepAlive(
            ServerConfigurationNetworkHandler handler,
            AuthSession session
    ) {
        ScheduledFuture<?> task = TIMEOUTS.scheduleAtFixedRate(() -> {
            if (session.isAuthenticated() || session.isClosed()) {
                return;
            }

            try {
                MinecraftServer server =
                        ((ServerCommonNetworkHandlerAccessor) handler)
                                .gravisAuth$getServer();

                server.execute(() -> {
                    if (session.isAuthenticated() || session.isClosed()) {
                        return;
                    }

                    try {
                        GravisNetworking.sendKeepAlive(handler);
                    } catch (Exception ignored) {
                        // The connection is gone; the session cleanup will
                        // follow from the disconnect callback.
                    }
                });
            } catch (Exception ignored) {
                // Handler already unusable.
            }
        }, KEEP_ALIVE_SECONDS, KEEP_ALIVE_SECONDS, TimeUnit.SECONDS);

        session.setKeepAlive(task);
    }

    /**
     * Detects clients that do not have the mod.
     *
     * The client announces its channels right after the configuration
     * phase starts, so a vanilla client is recognisable within one round
     * trip. Polling instead of a single check keeps a slow connection
     * from being mistaken for a missing mod.
     */
    public static void scheduleModCheck(
            ServerConfigurationNetworkHandler handler,
            AuthSession session
    ) {
        if (!Gravis.CONFIG.requireMod) {
            return;
        }

        int seconds = Math.max(2, Gravis.CONFIG.modCheckSeconds);
        long deadline = System.currentTimeMillis() + seconds * 1000L;

        ScheduledFuture<?> task = TIMEOUTS.scheduleAtFixedRate(() -> {
            if (session.isAuthenticated() || session.isClosed()
                    || session.hasClientMod()) {
                return;
            }

            try {
                MinecraftServer server =
                        ((ServerCommonNetworkHandlerAccessor) handler)
                                .gravisAuth$getServer();

                server.execute(
                        () -> checkClientMod(handler, session, deadline)
                );
            } catch (Exception ignored) {
                // Handler already unusable; the disconnect callback
                // removes the session.
            }
        }, 500L, 250L, TimeUnit.MILLISECONDS);

        session.setModCheck(task);
    }

    /**
     * Runs on the server thread: the channel list belongs to the
     * connection, which is owned there.
     */
    private static void checkClientMod(
            ServerConfigurationNetworkHandler handler,
            AuthSession session,
            long deadline
    ) {
        if (session.isAuthenticated() || session.isClosed()
                || session.hasClientMod()) {
            session.cancelModCheck();
            return;
        }

        /*
         * The connection can already be gone (registry sync disconnects a
         * vanilla client before this check runs). Kicking it again only
         * produces a "handleDisconnection() called twice" warning.
         */
        ClientConnection connection =
                ((ServerCommonNetworkHandlerAccessor) handler)
                        .gravisAuth$getConnection();

        if (connection == null || !connection.isOpen()) {
            session.close();
            return;
        }

        Set<Identifier> declared;

        try {
            declared = ServerConfigurationNetworking.getSendable(handler);
        } catch (Exception e) {
            declared = Set.of();
        }

        if (declared.contains(GravisPayload.ID)) {
            session.setClientModDetected(true);
            return;
        }

        /*
         * A client that answered the channel registration but did not
         * list our channel does not have the mod. That answer arrives
         * one round trip after the configuration phase starts, so this
         * is a definitive "no" and there is nothing to wait for.
         *
         * An empty set means the registration has not arrived yet; a
         * slow or lossy connection still gets the full window.
         */
        if (!declared.isEmpty()) {
            kickWithoutMod(handler, session, "client declared no channel for the mod");
            return;
        }

        if (System.currentTimeMillis() < deadline) {
            return;
        }

        kickWithoutMod(handler, session, "client never registered any channel");
    }

    private static void kickWithoutMod(
            ServerConfigurationNetworkHandler handler,
            AuthSession session,
            String reason
    ) {
        session.cancelModCheck();
        session.close();

        Gravis.LOGGER.info(
                "Disconnected {} without the mod ({})",
                GravisPayload.ID,
                reason
        );

        handler.disconnect(
                Text.literal(Gravis.CONFIG.modMissingMessage)
        );
    }

    public static void scheduleTimeout(
            ServerConfigurationNetworkHandler handler,
            AuthSession session
    ) {
        int seconds = Math.max(15, Gravis.CONFIG.loginTimeoutSeconds);

        TIMEOUTS.schedule(() -> {
            if (session.isAuthenticated() || session.isClosed()) {
                return;
            }

            session.close();

            MinecraftServer server =
                    ((ServerCommonNetworkHandlerAccessor) handler)
                            .gravisAuth$getServer();

            server.execute(() -> {
                if (session.isAuthenticated()) {
                    return;
                }

                /*
                 * A client that never registered the channel is a client
                 * without the mod, not somebody who was slow to type.
                 */
                String message = session.hasClientMod()
                        ? "Gravis: login timed out"
                        : Gravis.CONFIG.modMissingMessage;

                handler.disconnect(Text.literal(message));
            });
        }, seconds, TimeUnit.SECONDS);
    }
}

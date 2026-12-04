package mod.gfix.dev.gravis.network;

import com.mojang.authlib.GameProfile;
import mod.gfix.dev.gravis.Gravis;
import mod.gfix.dev.gravis.account.GravisAccount;
import mod.gfix.dev.gravis.account.GravisAccountManager;
import mod.gfix.dev.gravis.account.PlayerAccounts;
import mod.gfix.dev.gravis.account.AuthTokens;
import mod.gfix.dev.gravis.auth.AuthSession;
import mod.gfix.dev.gravis.auth.AuthSessions;
import mod.gfix.dev.gravis.compat.LuckPermsCompat;
import mod.gfix.dev.gravis.compat.PacketEventsCompat;
import mod.gfix.dev.gravis.crypto.GravisCrypto;
import mod.gfix.dev.gravis.mixin.ClientConnectionAccessor;
import mod.gfix.dev.gravis.mixin.ServerCommonNetworkHandlerAccessor;
import mod.gfix.dev.gravis.mixin.ServerConfigurationNetworkHandlerAccessor;
import mod.gfix.dev.gravis.moderation.Moderation;
import mod.gfix.dev.gravis.skin.SkinRegistry;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.fabric.api.networking.v1.ServerConfigurationConnectionEvents;
import net.fabricmc.fabric.api.networking.v1.ServerConfigurationNetworking;
import net.minecraft.network.ClientConnection;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerConfigurationNetworkHandler;
import net.minecraft.text.ClickEvent;
import net.minecraft.text.MutableText;
import net.minecraft.text.Text;
import net.minecraft.util.Formatting;

import javax.crypto.spec.SecretKeySpec;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.PublicKey;
import java.sql.SQLException;
import java.util.concurrent.TimeUnit;

public final class GravisNetworking {

    private static final String CHALLENGE_PREFIX = "challenge:";

    /*
     * The build this server runs, sent just before the challenge. A
     * client that predates it ignores the unknown message, so the
     * handshake stays compatible; a client that knows it can name the
     * mismatch on the login screen before the version check kicks it.
     */
    private static final String SERVER_VERSION_PREFIX = "serverversion:";

    /*
     * The wire format the server speaks. Sent as its own message so that
     * a client which predates it simply ignores an unknown line instead
     * of choking on an extended version string.
     */
    private static final String SERVER_PROTOCOL_PREFIX = "serverprotocol:";

    private static final String VERSION_PREFIX = "version:";

    /** Where an out-of-date client is sent, in the kick and on the site. */
    public static final String DOWNLOAD_URL = "https://gfix.dev/mods";
    private static final String AUTH_PREFIX = "auth:";
    private static final String TOKEN_PREFIX = "token:";
    private static final String FAIL_PREFIX = "fail:";
    private static final String OK = "ok";
    private static final String OK_PREFIX = "ok:";

    /**
     * No-op payload that only exists to keep the socket from timing out.
     */
    private static final String KEEP_ALIVE = "ping";

    /**
     * Machine-readable reason sent when a saved login is no longer valid.
     * The client replaces it with a localised message and forgets the token.
     */
    public static final String TOKEN_INVALID = "token-invalid";
    private static final GravisAccountManager ACCOUNTS =
            new GravisAccountManager();

    private GravisNetworking() {
    }

    /**
     * Payload types only. This runs on both sides: the client decodes the
     * server's challenge, the server decodes the answer. Registering the
     * type twice would throw, so it is separate from the server handlers.
     */
    public static void initializeTypes() {
        PayloadTypeRegistry.configurationS2C().register(
                GravisPayload.TYPE,
                GravisPayload.CODEC
        );

        PayloadTypeRegistry.configurationC2S().register(
                GravisPayload.TYPE,
                GravisPayload.CODEC
        );
    }

    /**
     * The server half of the handshake. Only a dedicated server registers
     * this, so a singleplayer world has no authentication gate at all.
     */
    public static void initializeServer() {
        ServerConfigurationNetworking.registerGlobalReceiver(
                GravisPayload.TYPE,
                (payload, context) -> {
                    ServerConfigurationNetworkHandler handler =
                            context.networkHandler();

                    MinecraftServer server =
                            ((ServerCommonNetworkHandlerAccessor) handler)
                                    .gravisAuth$getServer();

                    // Packet handling must run on the server thread.
                    server.execute(
                            () -> handleResponse(handler, payload.message())
                    );
                }
        );

        /*
         * Drop the session as soon as the connection goes away. Without
         * this the timeout, keep-alive and mod-check tasks keep firing at
         * a dead handler: the connection is already closed by the time
         * the mod check runs, and it tries to disconnect it a second
         * time.
         */
        ServerConfigurationConnectionEvents.DISCONNECT.register(
                (handler, server) -> {
                    if (handler instanceof ServerConfigurationNetworkHandler
                            configuration) {
                        AuthSessions.remove(configuration);
                    }
                }
        );
    }

    public static void sendChallenge(
            ServerConfigurationNetworkHandler handler,
            String publicKey
    ) {
        /*
         * Order matters: the client must know the server build before it
         * decides whether to offer the login form.
         */
        send(handler, SERVER_VERSION_PREFIX + Gravis.VERSION);
        send(handler, SERVER_PROTOCOL_PREFIX + Gravis.PROTOCOL);
        send(handler, CHALLENGE_PREFIX + publicKey);
    }

    /**
     * Resets the client's read timeout while it is still authenticating.
     */
    public static void sendKeepAlive(
            ServerConfigurationNetworkHandler handler
    ) {
        send(handler, KEEP_ALIVE);
    }

    private static void send(
            ServerConfigurationNetworkHandler handler,
            String message
    ) {
        ServerConfigurationNetworking.send(
                handler,
                new GravisPayload(message)
        );
    }

    private static void handleResponse(
            ServerConfigurationNetworkHandler handler,
            String message
    ) {
        if (!Gravis.CONFIG.enabled) {
            return;
        }

        AuthSession session = AuthSessions.get(handler);

        if (session == null
                || session.isClosed()
                || session.isAuthenticated()) {
            return;
        }

        if (message == null) {
            return;
        }

        if (message.startsWith(VERSION_PREFIX)) {
            checkVersion(
                    handler,
                    session,
                    message.substring(VERSION_PREFIX.length())
            );
            return;
        }

        boolean tokenLogin;

        if (message.startsWith(AUTH_PREFIX)) {
            tokenLogin = false;
        } else if (message.startsWith(TOKEN_PREFIX)) {
            tokenLogin = true;
        } else {
            return;
        }

        String[] parts = message.split(":", 3);

        if (parts.length != 3) {
            fail(handler, session, "Malformed authentication response");
            return;
        }

        String username;
        String secret;
        SecretKeySpec key;

        try {
            PublicKey clientKey = GravisCrypto.decodePublicKey(parts[1]);

            key = GravisCrypto.deriveKey(
                    session.getKeyPair().getPrivate(),
                    clientKey
            );

            byte[] plaintext = GravisCrypto.decrypt(key, parts[2]);

            int separator = -1;

            for (int i = 0; i < plaintext.length; i++) {
                if (plaintext[i] == 0) {
                    separator = i;
                    break;
                }
            }

            if (separator < 0) {
                fail(handler, session, "Malformed credentials");
                return;
            }

            username = new String(
                    plaintext, 0, separator, StandardCharsets.UTF_8
            );

            secret = new String(
                    plaintext,
                    separator + 1,
                    plaintext.length - separator - 1,
                    StandardCharsets.UTF_8
            );
        } catch (Exception e) {
            Gravis.LOGGER.warn(
                    "Rejected authentication response", e
            );

            fail(handler, session, "Could not read credentials");
            return;
        }

        if (tokenLogin) {
            GravisAccount account;

            try {
                account = AuthTokens.verify(secret);
            } catch (SQLException e) {
                Gravis.LOGGER.error(
                        "Database error while validating a login token", e
                );

                fail(handler, session, "Authentication unavailable");
                return;
            }

            if (account == null) {
                fail(handler, session, TOKEN_INVALID);
                return;
            }

            Gravis.LOGGER.info(
                    "Authenticated {} with a saved login",
                    account.getUsername()
            );

            succeed(handler, session, account, secret, key);
            return;
        }

        GravisAccountManager.Result result =
                ACCOUNTS.authenticate(username, secret);

        switch (result.status()) {
            case OK -> succeed(
                    handler,
                    session,
                    result.account(),
                    AuthTokens.issue(result.account().getId()),
                    key
            );
            case NOT_VERIFIED -> fail(
                    handler,
                    session,
                    "Verify your email address on gfix.dev first"
            );
            case THROTTLED -> fail(
                    handler,
                    session,
                    "Too many failed attempts, try again later"
            );
            case ERROR -> {
                Gravis.LOGGER.error(
                        "Authentication database error for {}", username
                );
                fail(handler, session, "Authentication unavailable");
            }
            default -> fail(handler, session, "Invalid username or password");
        }
    }

    /**
     * Refuses a client whose handshake is not the one this server speaks.
     *
     * <p>The build number is only logged: a client on an older build can
     * still play, and refusing it is how players end up stuck outside
     * with no idea why. What matters is the protocol — the shape of the
     * messages — so that is what gets compared.
     *
     * <p>The client sends {@code version:<build>#<protocol>}; builds
     * before 1.1.9 send only the build, and they speak protocol 1.
     */
    private static void checkVersion(
            ServerConfigurationNetworkHandler handler,
            AuthSession session,
            String raw
    ) {
        String clientVersion = raw;
        int clientProtocol = 1;

        int separator = raw.indexOf('#');

        if (separator >= 0) {
            clientVersion = raw.substring(0, separator);

            try {
                clientProtocol = Integer.parseInt(
                        raw.substring(separator + 1).trim()
                );
            } catch (NumberFormatException e) {
                Gravis.LOGGER.warn(
                        "Unreadable protocol in version message: {}",
                        raw
                );
            }
        }

        if (!clientVersion.equals(Gravis.VERSION)) {
            Gravis.LOGGER.info(
                    "Client runs Gravis {} (server runs {})",
                    clientVersion,
                    Gravis.VERSION
            );
        }

        if (!Gravis.CONFIG.enforceVersion
                || clientProtocol == Gravis.PROTOCOL) {
            return;
        }

        session.close();

        Gravis.LOGGER.warn(
                "Kicked a client speaking protocol {} (server speaks {})",
                clientProtocol,
                Gravis.PROTOCOL
        );

        handler.disconnect(kickMessage(clientVersion));
    }

    /**
     * The refusal text, with a link that opens the download page.
     *
     * <p>A kick screen is a dead end otherwise: the player is told to
     * update something they have to find themselves.
     */
    private static Text kickMessage(String clientVersion) {
        MutableText message = Text.literal(
                String.format(
                        Gravis.CONFIG.versionMismatchMessage,
                        clientVersion,
                        Gravis.VERSION
                )
        );

        return message.append(Text.literal("\n").append(
                Text.literal("Download the update")
                        .styled(style -> style
                                .withColor(Formatting.AQUA)
                                .withUnderline(true)
                                .withClickEvent(new ClickEvent.OpenUrl(
                                        URI.create(DOWNLOAD_URL)
                                ))
                        )
        ));
    }

    private static void succeed(
            ServerConfigurationNetworkHandler handler,
            AuthSession session,
            GravisAccount account,
            String token,
            SecretKeySpec key
    ) {
        Moderation.Punishment ban = Moderation.activeBan(
                account.getUuid(),
                account.getUsername()
        );

        if (ban != null) {
            session.close();

            Gravis.LOGGER.info(
                    "Refused banned account {}",
                    account.getUsername()
            );

            handler.disconnect(
                    Text.literal(Moderation.banMessage(ban))
            );
            return;
        }

        session.setAuthenticated(true);

        PlayerAccounts.put(account);

        SkinRegistry.put(
                account.getUuid(),
                account.getSkinUrl(),
                account.getSkinModel()
        );

        GameProfile profile = new GameProfile(
                account.getUuid(),
                account.getUsername()
        );

        ((ServerConfigurationNetworkHandlerAccessor) handler)
                .gravisAuth$setProfile(profile);

        /*
         * PacketEvents indexes its UUID to channel map from the login-phase
         * profile. Re-key it before the play phase starts so GrimAC can
         * resolve the native (Gravis UUID) player; otherwise its platform
         * player is never created and respawns fail.
         */
        ClientConnection connection =
                ((ServerCommonNetworkHandlerAccessor) handler)
                        .gravisAuth$getConnection();

        PacketEventsCompat.rekey(
                ((ClientConnectionAccessor) connection).gravisAuth$getChannel(),
                account.getUuid(),
                account.getUsername()
        );

        sendToken(handler, account, token, key);

        Gravis.LOGGER.info(
                "Authenticated {} as Gravis account #{}",
                account.getUsername(),
                account.getId()
        );

        MinecraftServer server =
                ((ServerCommonNetworkHandlerAccessor) handler)
                        .gravisAuth$getServer();

        if (!LuckPermsCompat.isAvailable()) {
            finishConfiguration(handler);
            return;
        }

        /*
         * LuckPerms loaded its data during the login phase, keyed by the
         * UUID the client advertised. The profile now carries the Gravis
         * UUID instead, so the record it needs is a different one. Load it
         * before the connection is allowed to reach the play phase.
         */
        LuckPermsCompat.preload(account.getUuid(), account.getUsername())
                .orTimeout(10, TimeUnit.SECONDS)
                .whenComplete((ignored, error) ->
                        server.execute(() -> {
                            if (error != null) {
                                Gravis.LOGGER.warn(
                                        "Could not load LuckPerms data for {}",
                                        account.getUsername(),
                                        error
                                );

                                handler.disconnect(Text.literal(
                                        "Gravis: permissions are unavailable, "
                                                + "please try again later"
                                ));
                                return;
                            }

                            finishConfiguration(handler);
                        })
                );
    }

    private static void finishConfiguration(
            ServerConfigurationNetworkHandler handler
    ) {
        try {
            ((ServerConfigurationNetworkHandlerAccessor) handler)
                    .gravisAuth$endConfiguration();
        } catch (Exception e) {
            Gravis.LOGGER.warn(
                    "Could not finish the configuration phase", e
            );
        }
    }

    /**
     * Sends the success response. When a token is available it is
     * encrypted with the ephemeral session key and sent together with the
     * account's current username, so a rename is picked up by the client.
     */
    private static void sendToken(
            ServerConfigurationNetworkHandler handler,
            GravisAccount account,
            String token,
            SecretKeySpec key
    ) {
        if (token == null) {
            send(handler, OK);
            return;
        }

        try {
            String payload = account.getUsername() + "\u0000" + token;

            String encrypted = GravisCrypto.encrypt(
                    key,
                    payload.getBytes(StandardCharsets.UTF_8)
            );

            send(handler, OK_PREFIX + encrypted);
        } catch (Exception e) {
            Gravis.LOGGER.warn(
                    "Could not send the saved-login token for {}",
                    account.getUsername(),
                    e
            );

            send(handler, OK);
        }
    }

    private static void fail(
            ServerConfigurationNetworkHandler handler,
            AuthSession session,
            String reason
    ) {
        boolean mayRetry = session.registerFailure();

        if (mayRetry) {
            send(handler, FAIL_PREFIX + reason);
        } else {
            session.close();
            handler.disconnect(
                    Text.literal("Gravis: " + reason)
            );
        }
    }
}

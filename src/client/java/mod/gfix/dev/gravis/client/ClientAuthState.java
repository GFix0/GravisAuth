package mod.gfix.dev.gravis.client;

import mod.gfix.dev.gravis.Gravis;
import mod.gfix.dev.gravis.crypto.GravisCrypto;
import mod.gfix.dev.gravis.mixin.client.ClientCommonNetworkHandlerAccessor;
import mod.gfix.dev.gravis.network.GravisNetworking;
import mod.gfix.dev.gravis.network.GravisPayload;
import net.fabricmc.fabric.api.client.networking.v1.ClientConfigurationNetworking;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.screen.TitleScreen;
import net.minecraft.client.gui.screen.multiplayer.MultiplayerScreen;
import net.minecraft.client.network.ClientConfigurationNetworkHandler;
import net.minecraft.network.ClientConnection;
import net.minecraft.text.Text;

import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.PublicKey;

/**
 * Client half of the login handshake.
 *
 * The active saved account is submitted automatically as soon as the
 * server sends its challenge. Passwords are only requested when there
 * is no saved account, the token was rejected, or the player asked for
 * a different account from the account manager.
 */
public final class ClientAuthState {

    private static PublicKey serverKey;
    private static KeyPair keyPair;

    /*
     * The configuration-phase connection. Kept so cancelling the login can
     * close it: until the socket goes away the server keeps the slot
     * reserved for the configured login timeout.
     */
    private static ClientConnection connection;

    private static String pendingUsername;
    private static String busyMessage;
    private static boolean tokenAttempt;

    /*
     * The build the server says it runs, sent just before its challenge.
     * Servers older than 1.1.4 never send it, so null means "unknown" and
     * nothing is claimed about versions.
     */
    private static volatile String serverVersion;

    /*
     * The handshake protocol the server speaks. Null on servers older
     * than 1.1.9, which never announced it; those speak protocol 1.
     */
    private static volatile Integer serverProtocol;

    /*
     * The last handshake ended with "ok". The login screen is already on
     * its way out; a closed socket at that point is expected, not a
     * failure worth reporting.
     */
    private static volatile boolean finished;

    /*
     * Set by the account manager before a reconnect when the player wants
     * to type credentials instead of reusing the active account.
     */
    private static boolean forcePassword;

    /*
     * Set together with forcePassword when the player pressed "Add
     * account": the login screen then starts empty and says so, instead
     * of prefilling the active account and looking like a normal login.
     * Cleared when the handshake ends, so the next ordinary join is not
     * affected.
     */
    private static boolean addAccount;

    /*
     * Credentials typed into the login screen while no server connection
     * was open, i.e. from Mod Menu. They are kept in memory only and used
     * by the next handshake; the server still has the final word, and on
     * success the token replaces them. Nothing is written to disk.
     */
    private static String offlineUsername;
    private static String offlinePassword;

    private ClientAuthState() {
    }

    public static void handle(
            String message,
            ClientConfigurationNetworkHandler handler
    ) {
        if (handler != null) {
            connection = ((ClientCommonNetworkHandlerAccessor) handler)
                    .gravisAuth$getConnection();
        }

        if (message == null) {
            return;
        }

        if (message.startsWith("serverversion:")) {
            serverVersion = message.substring("serverversion:".length());
        } else if (message.startsWith("serverprotocol:")) {
            try {
                serverProtocol = Integer.parseInt(
                        message.substring("serverprotocol:".length()).trim()
                );
            } catch (NumberFormatException e) {
                serverProtocol = null;
            }
        } else if (message.startsWith("challenge:")) {
            beginChallenge(message.substring("challenge:".length()));
        } else if (message.equals("ok")) {
            finish(null);
        } else if (message.startsWith("ok:")) {
            finish(message.substring("ok:".length()));
        } else if (message.startsWith("fail:")) {
            fail(message.substring("fail:".length()));
        }
    }

    private static void beginChallenge(String publicKeyBase64) {
        /*
         * The connection is captured first: every branch below runs on the
         * render thread, and by then the server may already have hung up
         * (a version kick is answered in the same tick as the challenge).
         * A queued screen must not replace the disconnect screen.
         */
        ClientConnection active = connection;

        reset();

        try {
            serverKey = GravisCrypto.decodePublicKey(publicKeyBase64);
            keyPair = GravisCrypto.generateKeyPair();
        } catch (Exception e) {
            GravisClient.LOGGER.error(
                    "Could not read the server challenge", e
            );
            return;
        }

        GravisClient.LOGGER.info(
                "Handshake started (client {}, server {})",
                Gravis.VERSION,
                serverVersion == null ? "unknown" : serverVersion
        );

        MinecraftClient client = MinecraftClient.getInstance();

        /*
         * A different build is refused by the server the moment it reads
         * the version below, so sending a saved token first would only be
         * rejected. The screen says why in the meantime; the version still
         * goes out, because that is what triggers the kick.
         */
        if (versionMismatch() != null) {
            client.execute(() -> {
                if (!isOpen(active)) {
                    return;
                }

                client.setScreen(new GravisLoginScreen());
                sendVersion();
            });

            return;
        }

        /*
         * An account added from Mod Menu is used before anything saved:
         * the player just typed it, so it is what they expect to sign in
         * with. Consumed only by finish() or fail(), so cancelling the
         * join does not throw the password away.
         */
        if (offlineUsername != null && offlinePassword != null) {
            String name = offlineUsername;
            String password = offlinePassword;

            forcePassword = false;
            pendingUsername = name;
            busyMessage = "Signing in as " + name + "\u2026";

            client.execute(() -> {
                if (!isOpen(active)) {
                    return;
                }

                client.setScreen(new GravisLoginScreen());
                sendVersion();
                submit(name, password);
            });
            return;
        }

        ClientAccounts.Account saved = forcePassword
                ? null
                : ClientAccounts.active();

        forcePassword = false;

        if (saved != null && saved.hasToken()) {
            pendingUsername = saved.username();
            tokenAttempt = true;
            busyMessage = "Signing in as " + saved.username() + "\u2026";

            client.execute(() -> {
                if (!isOpen(active)) {
                    return;
                }

                client.setScreen(new GravisLoginScreen());
                sendVersion();
                submitToken(saved.username(), saved.token());
            });
            return;
        }

        client.execute(() -> {
            if (!isOpen(active)) {
                return;
            }

            client.setScreen(new GravisLoginScreen());
            sendVersion();
        });
    }

    /**
     * Tells the server which build this is before any credential is
     * sent, so an outdated mod is turned away with a clear message.
     */
    private static void sendVersion() {
        if (connection == null || !connection.isOpen()) {
            return;
        }

        try {
            ClientConfigurationNetworking.send(
                    new GravisPayload(
                            "version:" + Gravis.VERSION
                                    + "#" + Gravis.PROTOCOL
                    )
            );
        } catch (Exception e) {
            GravisClient.LOGGER.warn(
                    "Could not send the mod version", e
            );
        }
    }

    private static void finish(String encryptedToken) {
        String username = pendingUsername;

        if (encryptedToken != null && !encryptedToken.isEmpty()) {
            try {
                String plaintext = new String(
                        GravisCrypto.decrypt(
                                sessionKey(),
                                encryptedToken
                        ),
                        StandardCharsets.UTF_8
                );

                int separator = plaintext.indexOf('\u0000');

                if (separator > 0) {
                    String name = plaintext.substring(0, separator);
                    String token = plaintext.substring(separator + 1);

                    if (!token.isBlank()) {
                        ClientAccounts.remember(name, token);
                        username = name;
                    }
                }
            } catch (Exception e) {
                GravisClient.LOGGER.warn(
                        "Could not read the saved-login token", e
                );
            }
        }

        busyMessage = null;
        tokenAttempt = false;
        addAccount = false;
        offlineUsername = null;
        offlinePassword = null;
        pendingUsername = username;
        connection = null;
        serverVersion = null;
        serverProtocol = null;
        finished = true;

        MinecraftClient client = MinecraftClient.getInstance();

        client.execute(() -> {
            if (client.currentScreen instanceof GravisLoginScreen) {
                client.setScreen(null);
            }
        });
    }

    /**
     * Abandons the login: closes the connection and returns to the server
     * list. Closing the socket is what releases the slot the server reserves
     * for the login handshake.
     */
    public static void cancel() {
        ClientConnection active = connection;
        connection = null;

        GravisClient.LOGGER.info("Login cancelled by the player");

        reset();
        addAccount = false;
        serverVersion = null;
        serverProtocol = null;

        MinecraftClient client = MinecraftClient.getInstance();

        if (active != null) {
            active.disconnect(Text.literal("Login cancelled"));
        }

        client.setScreen(new MultiplayerScreen(new TitleScreen()));
    }

    /**
     * A new configuration phase began, so everything the previous
     * connection left behind belongs to a socket that is already gone.
     *
     * A stale "Signing in…" is the dangerous one: the login screen reads
     * it once, disables the whole form, and never re-enables it, so the
     * next attempt would sit in front of dead fields. Saved credentials
     * and the prefilled name survive — they belong to the player, not to
     * the dead connection.
     */
    public static void onConnectionStart() {
        connection = null;
        busyMessage = null;
        tokenAttempt = false;
        serverVersion = null;
        serverProtocol = null;
        finished = false;
    }

    /**
     * The connection ended while the handshake was still going: a version
     * kick, a refusal, a timeout, a ban. Drops the state the login screen
     * reads so it cannot keep showing "Signing in…" on a dead socket.
     */
    public static void abort() {
        if (connection == null && busyMessage == null) {
            return;
        }

        GravisClient.LOGGER.info(
                "Handshake aborted, the connection closed (answer pending: {})",
                busyMessage != null
        );

        reset();
        connection = null;
        addAccount = false;

        /*
         * serverVersion and serverProtocol survive on purpose: when the
         * server kicked an incompatible client, those two are the only
         * explanation left once the socket is gone, and the login screen
         * reads them. The next connection start clears them.
         */

        /*
         * The server has already seen these; the next join should start
         * from the saved accounts instead of silently retrying them.
         */
        offlineUsername = null;
        offlinePassword = null;
    }

    private static void fail(String reason) {
        boolean rejectedToken = tokenAttempt
                && GravisNetworking.TOKEN_INVALID.equals(reason);

        if (rejectedToken) {
            /*
             * Keep the account in the list, only drop the dead token:
             * the username stays prefilled and the entry can be reused
             * after a password login.
             */
            ClientAccounts.markExpired(pendingUsername);
        }

        tokenAttempt = false;
        busyMessage = null;

        /*
         * The server rejected what was typed. Drop it so the next join
         * does not silently retry a password that is known to be wrong.
         */
        offlineUsername = null;
        offlinePassword = null;

        String shown = rejectedToken
                ? "Saved login expired. Enter your password."
                : reason;

        MinecraftClient client = MinecraftClient.getInstance();

        client.execute(() -> {
            if (client.currentScreen instanceof GravisLoginScreen screen) {
                screen.setError(shown);
            }
        });
    }

    public static boolean isReady() {
        return serverKey != null && keyPair != null;
    }

    public static String pendingUsername() {
        return pendingUsername;
    }

    public static String busyMessage() {
        return busyMessage;
    }

    /**
     * The text the login screen shows when the server speaks another
     * protocol, or null.
     *
     * <p>Only the protocol blocks a join. A different build is reported
     * by {@link #buildOutdated()} and nothing more: refusing every build
     * that differs is how players end up unable to join after an update
     * they never heard about.
     */
    public static String versionMismatch() {
        Integer server = serverProtocol;

        if (server == null || server == Gravis.PROTOCOL) {
            return null;
        }

        return "Gravis " + Gravis.VERSION + " cannot talk to this server"
                + " (protocol " + Gravis.PROTOCOL + " vs " + server + ")";
    }

    /**
     * The text the login screen shows when the server runs another build,
     * or null. Purely informational: the join is allowed.
     */
    public static String buildOutdated() {
        String server = serverVersion;

        if (server == null || server.isBlank()
                || server.equals(Gravis.VERSION)
                || versionMismatch() != null) {
            return null;
        }

        return "This server runs Gravis " + server
                + " (you have " + Gravis.VERSION + ")";
    }

    /** True once the server accepted the login and the screen is leaving. */
    public static boolean isFinished() {
        return finished;
    }

    /**
     * True while a server is actually holding the connection open for the
     * handshake. The login screen uses it to decide whether "Log in" can
     * send anything at all: without a server there is nobody to ask.
     */
    public static boolean isHandshakeActive() {
        return isReady() && connection != null && connection.isOpen();
    }

    /**
     * Keeps credentials typed in from Mod Menu until the next join. The
     * password stays in memory; only the name reaches the account file,
     * so the new entry shows up in the list straight away.
     */
    public static void rememberOffline(String username, String password) {
        if (username == null || username.isBlank()
                || password == null || password.isEmpty()) {
            return;
        }

        offlineUsername = username;
        offlinePassword = password;

        ClientAccounts.addPending(username);
    }

    /**
     * The account manager asks for a password login on the next
     * connection instead of reusing the active account.
     */
    public static void forcePasswordNextLogin() {
        forcePassword = true;
        addAccount = true;
    }

    /**
     * True while the handshake belongs to "Add account": the login screen
     * starts with empty fields and a different heading.
     */
    public static boolean isAddingAccount() {
        return addAccount;
    }

    public static void submit(String username, String password) {
        tokenAttempt = false;
        pendingUsername = username;

        sendCredentials(
                "auth:",
                username + "\u0000" + password
        );
    }

    public static void submitToken(String username, String token) {
        tokenAttempt = true;
        pendingUsername = username;
        busyMessage = "Signing in as " + username + "\u2026";

        sendCredentials(
                "token:",
                username + "\u0000" + token
        );
    }

    private static void sendCredentials(
            String prefix,
            String credentials
    ) {
        if (!isReady() || connection == null || !connection.isOpen()) {
            showError("Connection to the server was lost. Press Esc to go back.");
            return;
        }

        try {
            String encrypted = GravisCrypto.encrypt(
                    sessionKey(),
                    credentials.getBytes(StandardCharsets.UTF_8)
            );

            String clientPublicKey =
                    GravisCrypto.encodePublicKey(keyPair.getPublic());

            ClientConfigurationNetworking.send(
                    new GravisPayload(
                            prefix + clientPublicKey + ":" + encrypted
                    )
            );
        } catch (Exception e) {
            GravisClient.LOGGER.error(
                    "Could not send the authentication response", e
            );

            showError("Connection to the server was lost. Press Esc to go back.");
        }
    }

    private static SecretKeySpec sessionKey()
            throws GeneralSecurityException {

        return GravisCrypto.deriveKey(keyPair.getPrivate(), serverKey);
    }

    private static void reset() {
        serverKey = null;
        keyPair = null;
        pendingUsername = null;
        busyMessage = null;
        tokenAttempt = false;
        finished = false;
    }

    private static boolean isOpen(ClientConnection active) {
        return active != null && active.isOpen();
    }

    private static void showError(String message) {
        MinecraftClient client = MinecraftClient.getInstance();

        client.execute(() -> {
            if (client.currentScreen instanceof GravisLoginScreen screen) {
                screen.setError(message);
            }
        });
    }
}

package mod.gfix.dev.gravis.client;

import mod.gfix.dev.gravis.Gravis;
import mod.gfix.dev.gravis.config.GravisConfig;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.minecraft.client.MinecraftClient;
import net.minecraft.text.Text;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Tells the player when a newer build is published.
 *
 * The strict version check turns an outdated mod into a kick with an
 * explanation, but only at connect time. This runs once per launch, as
 * soon as the client is up, so the answer is usually known before the
 * login screen is drawn — and the login screen shows it (see
 * {@link GravisLoginScreen}). A player who was already in the world when
 * the answer arrived gets the same text in chat.
 *
 * The check is best-effort: no network, a 404 or a broken file all end
 * in silence, never in a crash or a stuck join.
 */
public final class UpdateCheck {

    private static final AtomicBoolean STARTED = new AtomicBoolean();
    private static final AtomicBoolean ANNOUNCED = new AtomicBoolean();

    /** Null while the answer is unknown or the build is current. */
    private static volatile String warning;

    private UpdateCheck() {
    }

    public static void initialize() {
        ClientPlayConnectionEvents.JOIN.register(
                (handler, sender, client) -> {
                    ensureStarted();
                    announce(client);
                }
        );
    }

    /**
     * Starts the one request this launch is allowed to make. Safe to call
     * from anywhere and any number of times.
     */
    public static void ensureStarted() {
        GravisConfig config = Gravis.CONFIG;

        if (config == null || !config.updateCheck) {
            return;
        }

        String url = config.updateCheckUrl;

        if (url == null || url.isBlank()) {
            return;
        }

        if (!STARTED.compareAndSet(false, true)) {
            return;
        }

        Thread thread = new Thread(
                () -> fetch(url),
                "Gravis update check"
        );

        thread.setDaemon(true);
        thread.start();
    }

    /**
     * The text the login screen draws, or null when there is nothing to
     * say. Read every frame, so it must stay cheap.
     */
    public static String warning() {
        return warning;
    }

    private static void fetch(String url) {
        try {
            URL target = URI.create(url).toURL();

            HttpURLConnection connection =
                    (HttpURLConnection) target.openConnection();

            connection.setConnectTimeout(3000);
            connection.setReadTimeout(3000);
            connection.setRequestProperty(
                    "User-Agent",
                    "Gravis/" + Gravis.VERSION
            );

            try {
                if (connection.getResponseCode() != 200) {
                    return;
                }

                String latest;

                try (BufferedReader reader = new BufferedReader(
                        new InputStreamReader(
                                connection.getInputStream(),
                                StandardCharsets.UTF_8
                        )
                )) {
                    latest = reader.readLine();
                }

                if (latest == null) {
                    return;
                }

                latest = latest.trim();

                if (latest.isEmpty() || latest.equals(Gravis.VERSION)) {
                    return;
                }

                warning = "Gravis " + latest + " is available (you have "
                        + Gravis.VERSION + ").";

                MinecraftClient client = MinecraftClient.getInstance();

                if (client != null) {
                    client.execute(() -> announce(client));
                }
            } finally {
                connection.disconnect();
            }
        } catch (Exception e) {
            GravisClient.LOGGER.debug("Update check failed", e);
        }
    }

    /** Prints the warning once per launch, and only to a player in game. */
    private static void announce(MinecraftClient client) {
        String message = warning;

        if (message == null || client.player == null) {
            return;
        }

        if (!ANNOUNCED.compareAndSet(false, true)) {
            return;
        }

        client.player.sendMessage(Text.literal(message), false);
        client.player.sendMessage(
                Text.literal("Download: https://gfix.dev/mods"),
                false
        );
    }
}

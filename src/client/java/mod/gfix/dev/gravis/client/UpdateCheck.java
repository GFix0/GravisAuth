package mod.gfix.dev.gravis.client;

import mod.gfix.dev.gravis.Gravis;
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
 * explanation, but only at connect time. This runs once per launch and
 * says it earlier, while the player is still in the world.
 *
 * The check is best-effort: no network, a 404 or a broken file all end
 * in silence, never in a crash or a stuck join.
 */
public final class UpdateCheck {

    private static final AtomicBoolean STARTED = new AtomicBoolean();

    private UpdateCheck() {
    }

    public static void initialize() {
        ClientPlayConnectionEvents.JOIN.register(
                (handler, sender, client) -> check(client)
        );
    }

    private static void check(MinecraftClient client) {
        if (!Gravis.CONFIG.updateCheck) {
            return;
        }

        String url = Gravis.CONFIG.updateCheckUrl;

        if (url == null || url.isBlank()) {
            return;
        }

        // One request per game launch is plenty.
        if (!STARTED.compareAndSet(false, true)) {
            return;
        }

        Thread thread = new Thread(
                () -> fetch(client, url),
                "Gravis update check"
        );

        thread.setDaemon(true);
        thread.start();
    }

    private static void fetch(MinecraftClient client, String url) {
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

                String message = "Gravis " + latest
                        + " is available (you have "
                        + Gravis.VERSION + ").";

                client.execute(() -> {
                    if (client.player != null) {
                        client.player.sendMessage(
                                Text.literal(message),
                                false
                        );
                        client.player.sendMessage(
                                Text.literal(
                                        "Download: https://gfix.dev/mods"
                                ),
                                false
                        );
                    }
                });
            } finally {
                connection.disconnect();
            }
        } catch (Exception e) {
            GravisClient.LOGGER.debug("Update check failed", e);
        }
    }
}

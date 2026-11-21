package mod.gfix.dev.gravis.client;

import mod.gfix.dev.gravis.Gravis;
import mod.gfix.dev.gravis.config.GravisConfig;
import mod.gfix.dev.gravis.network.GravisNetworking;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.toast.SystemToast;
import net.minecraft.text.ClickEvent;
import net.minecraft.text.Text;
import net.minecraft.util.Formatting;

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
 * <p>This used to be quiet: the answer was drawn on the login screen, a
 * screen most players never see until they are already joining, and in
 * chat after the world loaded. Anyone who opened the game, joined,
 * failed and closed it again learned nothing.
 *
 * <p>So the answer is now pushed where it cannot be missed: a toast as
 * soon as the check returns — the title screen is the first thing on
 * screen, and the toast is drawn over whatever is — a line on the title
 * screen for as long as the build is out of date, and the chat message
 * once in a world. A newer build is a warning, not a block: the server
 * refuses only a client that speaks a different handshake protocol.
 *
 * <p>The check is best-effort: no network, a 404 or a broken file all
 * end in silence, never in a crash or a stuck join.
 */
public final class UpdateCheck {

    private static final AtomicBoolean STARTED = new AtomicBoolean();
    private static final AtomicBoolean ANNOUNCED = new AtomicBoolean();
    private static final AtomicBoolean TOASTED = new AtomicBoolean();

    /** The published build, once known and only when it is newer. */
    private static volatile String latest;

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

    /** The newest published build, or null when this one is current. */
    public static String latest() {
        return latest;
    }

    /**
     * The text the login and title screens draw, or null when there is
     * nothing to say. Read every frame, so it must stay cheap.
     */
    public static String warning() {
        return warning;
    }

    private static void fetch(String url) {
        try {
            /*
             * The CDN caches this file for hours, so a new build would go
             * unnoticed until the entry expired. A unique query string per
             * launch reads through to the origin without touching the
             * cached copy anyone else is served.
             */
            URL target = URI.create(
                    url + (url.indexOf('?') < 0 ? "?" : "&")
                            + "t=" + System.currentTimeMillis()
            ).toURL();

            HttpURLConnection connection =
                    (HttpURLConnection) target.openConnection();

            connection.setUseCaches(false);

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

                String published;

                try (BufferedReader reader = new BufferedReader(
                        new InputStreamReader(
                                connection.getInputStream(),
                                StandardCharsets.UTF_8
                        )
                )) {
                    published = reader.readLine();
                }

                if (published == null) {
                    return;
                }

                published = published.trim();

                /*
                 * Compare, do not merely differ: a server rolled back to
                 * an older build used to be announced as an "update",
                 * which is both wrong and confusing.
                 */
                if (published.isEmpty()
                        || !isNewer(published, Gravis.VERSION)) {
                    return;
                }

                latest = published;
                warning = "Gravis " + published + " is available (you have "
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

    /**
     * Shows the toast once per launch, on whatever screen is open, and
     * the chat lines once the player is in a world.
     */
    private static void announce(MinecraftClient client) {
        if (warning == null) {
            return;
        }

        toast(client);

        if (client.player == null) {
            return;
        }

        if (!ANNOUNCED.compareAndSet(false, true)) {
            return;
        }

        client.player.sendMessage(
                Text.literal("Gravis " + latest + " is available")
                        .append(Text.literal(" (you have " + Gravis.VERSION
                                + "). "))
                        .append(Text.literal("[download]").styled(style ->
                                style.withColor(Formatting.AQUA)
                                        .withUnderline(true)
                                        .withClickEvent(new ClickEvent.OpenUrl(
                                                URI.create(
                                                        GravisNetworking.DOWNLOAD_URL
                                                )
                                        ))
                        )),
                false
        );
    }

    /**
     * The one thing a player who opens the game and immediately joins
     * will still see.
     */
    private static void toast(MinecraftClient client) {
        if (!TOASTED.compareAndSet(false, true)) {
            return;
        }

        SystemToast.add(
                client.getToastManager(),
                SystemToast.Type.PERIODIC_NOTIFICATION,
                Text.literal("Gravis update available"),
                Text.literal(latest + " — " + GravisNetworking.DOWNLOAD_URL)
        );
    }

    /**
     * True when {@code remote} is a later build than {@code local}.
     * Missing parts count as zero, so "1.2" is older than "1.2.1".
     */
    static boolean isNewer(String remote, String local) {
        int[] left = parse(remote);
        int[] right = parse(local);

        for (int i = 0; i < left.length; i++) {
            if (left[i] != right[i]) {
                return left[i] > right[i];
            }
        }

        return false;
    }

    private static int[] parse(String version) {
        int[] parts = new int[3];

        if (version == null) {
            return parts;
        }

        String[] split = version.split("[.\\-+]");

        for (int i = 0; i < parts.length && i < split.length; i++) {
            StringBuilder digits = new StringBuilder();

            for (int c = 0; c < split[i].length(); c++) {
                char ch = split[i].charAt(c);

                if (ch >= '0' && ch <= '9') {
                    digits.append(ch);
                } else {
                    break;
                }
            }

            if (digits.length() > 0) {
                try {
                    parts[i] = Integer.parseInt(digits.toString());
                } catch (NumberFormatException ignored) {
                    parts[i] = 0;
                }
            }
        }

        return parts;
    }
}

package mod.gfix.dev.gravis.client;

import mod.gfix.dev.gravis.Gravis;
import mod.gfix.dev.gravis.config.GravisConfig;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.MinecraftClient;

import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.HexFormat;

/**
 * Downloads and installs a published build.
 *
 * <p>The swap cannot happen while the game runs: on Windows the jar the
 * JVM was started from stays locked until the process exits. So this
 * only stages the new jar next to the old one and starts a small helper
 * that finishes the job after the game is gone — see
 * {@link mod.gfix.dev.gravis.update.Updater}.
 *
 * <p>The checksum is checked before anything is written, so a truncated
 * or substituted download never reaches the mods folder.
 */
public final class UpdateInstaller {

    public enum State {
        IDLE,
        RUNNING,
        READY,
        FAILED
    }

    private static volatile State state = State.IDLE;
    private static volatile String status = "";
    private static volatile String error;
    private static volatile String installed;

    /** Tries per download, so one dropped request is not a failed update. */
    private static final int DOWNLOAD_ATTEMPTS = 3;

    private UpdateInstaller() {
    }

    public static State state() {
        return state;
    }

    /** What the screen shows while the download runs. */
    public static String status() {
        return status;
    }

    public static String error() {
        return error;
    }

    /** The file the next start will run, once the swap is armed. */
    public static String installed() {
        return installed;
    }

    public static void start(String version) {
        if (state == State.RUNNING || state == State.READY) {
            return;
        }

        state = State.RUNNING;
        error = null;
        status = "Preparing\u2026";

        Thread thread = new Thread(
                () -> install(version),
                "Gravis installer"
        );

        thread.setDaemon(true);
        thread.start();
    }

    private static void install(String version) {
        try {
            GravisConfig config = Gravis.CONFIG;
            String base = baseUrl(config.updateCheckUrl);

            Path jar = ownJar();

            if (jar == null) {
                fail("This build does not run from a jar, nothing to replace");
                return;
            }

            Path directory = jar.getParent();
            Path staged = directory.resolve("gravis-" + version + ".jar.pending");
            Path target = directory.resolve("gravis-" + version + ".jar");

            status = "Downloading Gravis " + version + "\u2026";
            download(base + "gravis-" + version + ".jar?v=" + version, staged);

            status = "Checking the download\u2026";

            /*
             * The version in the query string gives the CDN a cache key
             * that has never held a 404 for this file. Without it a stale
             * negative entry for the plain path survives a publish, and
             * the download fails for hours while the origin serves it
             * fine.
             */
            String expected = readText(
                    base + "gravis-" + version + ".jar.sha256?v=" + version
            );

            if (expected == null || expected.isBlank()) {
                Files.deleteIfExists(staged);
                fail("Could not download the checksum for " + version);
                return;
            }

            if (!expected.equalsIgnoreCase(sha256(staged))) {
                Files.deleteIfExists(staged);
                fail("The download did not match the published checksum");
                return;
            }

            status = "Starting the updater\u2026";
            startHelper(jar, staged, target);

            installed = target.getFileName().toString();
            status = "";
            state = State.READY;
        } catch (Exception e) {
            GravisClient.LOGGER.warn("Could not install the update", e);
            fail(e.getMessage() == null ? e.toString() : e.getMessage());
        }
    }

    /**
     * Runs {@link mod.gfix.dev.gravis.update.Updater} from a copy of its
     * class file, so it does not keep this jar open — the whole point is
     * to delete that jar a second later.
     */
    private static void startHelper(Path jar, Path staged, Path target)
            throws IOException {

        Path classes = Files.createTempDirectory("gravis-updater-");
        Path copy = classes.resolve(
                "mod/gfix/dev/gravis/update/Updater.class"
        );

        Files.createDirectories(copy.getParent());

        try (InputStream in = Gravis.class.getResourceAsStream(
                "/mod/gfix/dev/gravis/update/Updater.class"
        )) {
            if (in == null) {
                throw new IOException("The updater class is missing");
            }

            Files.copy(in, copy, StandardCopyOption.REPLACE_EXISTING);
        }

        Path log = FabricLoader.getInstance()
                .getGameDir()
                .resolve("logs")
                .resolve("gravis-update.log");

        String java = Paths.get(
                System.getProperty("java.home"),
                "bin",
                isWindows() ? "java.exe" : "java"
        ).toString();

        ProcessBuilder builder = new ProcessBuilder(
                java,
                "-cp", classes.toString(),
                "mod.gfix.dev.gravis.update.Updater",
                String.valueOf(ProcessHandle.current().pid()),
                jar.toString(),
                staged.toString(),
                target.toString(),
                log.toString(),
                classes.toString()
        );

        builder.redirectErrorStream(true);
        builder.redirectOutput(ProcessBuilder.Redirect.appendTo(log.toFile()));
        builder.start();

        GravisClient.LOGGER.info(
                "Update staged at {}, the helper will install it after exit",
                staged.getFileName()
        );
    }

    /**
     * The running jar. Null in a development environment, where classes
     * come from a directory and there is nothing to replace.
     *
     * <p>The mod container knows its own path, which is the only answer
     * that does not depend on how the class was loaded; the code source
     * is a fallback for loaders that do not report one.
     */
    private static Path ownJar() {
        try {
            return FabricLoader.getInstance()
                    .getModContainer(Gravis.MOD_ID)
                    .flatMap(container -> container.getOrigin()
                            .getPaths()
                            .stream()
                            .filter(Files::isRegularFile)
                            .findFirst())
                    .orElse(null);
        } catch (Exception e) {
            GravisClient.LOGGER.debug("No mod origin", e);
        }

        try {
            Path path = Paths.get(
                    Gravis.class.getProtectionDomain()
                            .getCodeSource()
                            .getLocation()
                            .toURI()
            );

            return Files.isRegularFile(path) ? path : null;
        } catch (Exception e) {
            return null;
        }
    }

    /** {@code .../gravis-latest.txt} becomes {@code .../}. */
    private static String baseUrl(String updateCheckUrl) {
        if (updateCheckUrl == null) {
            return "";
        }

        int slash = updateCheckUrl.lastIndexOf('/');

        return slash < 0
                ? updateCheckUrl
                : updateCheckUrl.substring(0, slash + 1);
    }

    /**
     * A CDN edge can answer with a stale status for a moment after a
     * publish, and a home connection can drop one request in a hundred.
     * Either way the player should not have to press the button again, so
     * a failure is retried before it reaches the screen.
     */
    private static void download(String url, Path target) throws IOException {
        IOException last = null;

        for (int attempt = 1; attempt <= DOWNLOAD_ATTEMPTS; attempt++) {
            try {
                fetch(url, target);
                return;
            } catch (IOException exception) {
                last = exception;

                GravisClient.LOGGER.warn(
                        "Update download {}/{} failed: {} ({})",
                        attempt,
                        DOWNLOAD_ATTEMPTS,
                        exception.getMessage(),
                        url
                );

                if (attempt < DOWNLOAD_ATTEMPTS) {
                    try {
                        Thread.sleep(1500L);
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        throw exception;
                    }
                }
            }
        }

        throw last == null ? new IOException("Download failed") : last;
    }

    private static void fetch(String url, Path target) throws IOException {
        HttpURLConnection connection = (HttpURLConnection)
                URI.create(url).toURL().openConnection();

        connection.setConnectTimeout(5000);
        connection.setReadTimeout(20000);
        connection.setUseCaches(false);
        connection.setRequestProperty("User-Agent", "Gravis/" + Gravis.VERSION);

        try {
            int code = connection.getResponseCode();

            if (code != 200) {
                throw new IOException("Download failed with HTTP " + code);
            }

            try (InputStream in = connection.getInputStream()) {
                Files.copy(in, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            connection.disconnect();
        }
    }

    private static String readText(String url) {
        try {
            HttpURLConnection connection = (HttpURLConnection)
                    URI.create(url).toURL().openConnection();

            connection.setConnectTimeout(5000);
            connection.setReadTimeout(5000);
            connection.setUseCaches(false);

            try {
                if (connection.getResponseCode() != 200) {
                    return null;
                }

                try (InputStream in = connection.getInputStream()) {
                    String text = new String(
                            in.readAllBytes(),
                            java.nio.charset.StandardCharsets.UTF_8
                    ).trim();

                    int space = text.indexOf(' ');

                    return space < 0 ? text : text.substring(0, space);
                }
            } finally {
                connection.disconnect();
            }
        } catch (Exception e) {
            return null;
        }
    }

    private static String sha256(Path file) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");

        try (InputStream in = Files.newInputStream(file)) {
            byte[] buffer = new byte[8192];
            int read;

            while ((read = in.read(buffer)) > 0) {
                digest.update(buffer, 0, read);
            }
        }

        return HexFormat.of().formatHex(digest.digest());
    }

    private static boolean isWindows() {
        return System.getProperty("os.name", "")
                .toLowerCase()
                .contains("win");
    }

    private static void fail(String reason) {
        error = reason;
        status = "";
        state = State.FAILED;

        MinecraftClient client = MinecraftClient.getInstance();

        if (client != null) {
            client.execute(() -> {
                if (client.currentScreen instanceof UpdateScreen screen) {
                    screen.refresh();
                }
            });
        }
    }
}

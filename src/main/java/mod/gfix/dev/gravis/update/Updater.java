package mod.gfix.dev.gravis.update;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * The process that installs a downloaded build.
 *
 * <p>It exists for one reason: Windows will not let a running process
 * replace the jar it was started from. The file stays locked until the
 * JVM exits, and neither {@code Files.move} nor {@code Files.delete}
 * works before that. So the game cannot update itself in place — but a
 * second, tiny process can, a moment later.
 *
 * <p>The game extracts this class to a temporary directory and starts it
 * with the parent PID and the paths it needs. This process then waits
 * for the game to exit, moves the staged jar into place and removes the
 * old one. It never touches anything outside the directory the staged
 * jar was written to, and every failure leaves a working build behind.
 *
 * <p>Kept as a single class with no nested types on purpose: the game
 * copies exactly one {@code .class} file out of its own jar to run it.
 */
public final class Updater {

    /** How long to wait for the old jar to be released, in 250 ms steps. */
    private static final int RETRIES = 240;

    private Updater() {
    }

    public static void main(String[] args) {
        if (args.length < 5) {
            return;
        }

        Path log = Paths.get(args[4]);

        try {
            run(args, log);
        } catch (Throwable t) {
            say(log, "failed: " + t);
        } finally {
            cleanup(args);
        }
    }

    private static void run(String[] args, Path log) {
        long parent = Long.parseLong(args[0]);
        Path oldJar = Paths.get(args[1]);
        Path staged = Paths.get(args[2]);
        Path target = Paths.get(args[3]);

        say(log, "waiting for the game to exit");

        ProcessHandle.of(parent).ifPresent(handle -> handle.onExit().join());

        say(log, "the game is gone");

        if (!Files.exists(staged)) {
            say(log, "nothing staged at " + staged);
            return;
        }

        /*
         * The game may still be releasing handles for a moment after the
         * process object reports exit, so the first attempt is allowed to
         * fail.
         */
        if (!install(staged, target, log)) {
            return;
        }

        if (!removeOthers(target, log)) {
            /*
             * An old jar survived, and two Gravis jars make Fabric refuse
             * to start. Better to keep the build the player already had.
             */
            say(log, "an old jar is still locked, rolling back");

            try {
                Files.deleteIfExists(target);
            } catch (IOException e) {
                say(log, "rollback failed: " + e);
            }

            return;
        }

        say(log, "done, the next start runs " + target.getFileName());
    }

    private static boolean install(Path staged, Path target, Path log) {
        for (int attempt = 0; attempt < RETRIES; attempt++) {
            try {
                Files.move(
                        staged,
                        target,
                        StandardCopyOption.REPLACE_EXISTING
                );

                say(log, "installed " + target.getFileName());

                return true;
            } catch (IOException e) {
                if (attempt == 0) {
                    say(log, "waiting for the jar to be released");
                }

                sleep();
            }
        }

        say(log, "gave up waiting for " + staged.getFileName());

        return false;
    }

    /**
     * Deletes every other versioned Gravis jar next to the new one, so a
     * leftover cannot turn into a duplicate mod id on the next start.
     */
    private static boolean removeOthers(Path target, Path log) {
        Path directory = target.getParent();
        List<Path> candidates = new ArrayList<>();

        try (DirectoryStream<Path> stream =
                     Files.newDirectoryStream(directory, "gravis-*.jar")) {
            for (Path path : stream) {
                if (path.equals(target)) {
                    continue;
                }

                String name = path.getFileName().toString();

                if (name.matches("gravis(-\\d+\\.\\d+\\.\\d+)?\\.jar")) {
                    candidates.add(path);
                }
            }
        } catch (IOException e) {
            say(log, "cannot list the mods folder: " + e);

            return false;
        }

        if (candidates.isEmpty()) {
            return true;
        }

        for (int attempt = 0; attempt < RETRIES && !candidates.isEmpty();
             attempt++) {
            List<Path> still = new ArrayList<>();

            for (Path path : candidates) {
                try {
                    Files.deleteIfExists(path);
                } catch (IOException e) {
                    still.add(path);
                }
            }

            candidates = still;

            if (!candidates.isEmpty()) {
                sleep();
            }
        }

        if (!candidates.isEmpty()) {
            say(log, "still locked: " + candidates);

            return false;
        }

        say(log, "removed the old jar");

        return true;
    }

    private static void sleep() {
        try {
            Thread.sleep(250);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /**
     * The extracted class file is no longer needed once the swap is
     * decided; a leftover in the temp folder would just be litter.
     */
    private static void cleanup(String[] args) {
        if (args.length < 6) {
            return;
        }

        Path directory = Paths.get(args[5]);

        try {
            Files.deleteIfExists(
                    directory.resolve("mod/gfix/dev/gravis/update/Updater.class")
            );

            Files.deleteIfExists(directory.resolve("mod/gfix/dev/gravis/update"));
            Files.deleteIfExists(directory.resolve("mod/gfix/dev/gravis"));
            Files.deleteIfExists(directory.resolve("mod/gfix/dev"));
            Files.deleteIfExists(directory.resolve("mod/gfix"));
            Files.deleteIfExists(directory.resolve("mod"));
            Files.deleteIfExists(directory);
        } catch (IOException ignored) {
            // Windows can be slow to release the class file; it is temp.
        }
    }

    private static void say(Path log, String message) {
        String line = LocalDateTime.now() + " " + message
                + System.lineSeparator();

        try {
            if (log.getParent() != null) {
                Files.createDirectories(log.getParent());
            }

            Files.writeString(
                    log,
                    line,
                    StandardCharsets.UTF_8,
                    java.nio.file.StandardOpenOption.CREATE,
                    java.nio.file.StandardOpenOption.APPEND
            );
        } catch (IOException ignored) {
            // A log that cannot be written must not stop the update.
        }
    }
}

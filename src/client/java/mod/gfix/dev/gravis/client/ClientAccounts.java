package mod.gfix.dev.gravis.client;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import net.fabricmc.loader.api.FabricLoader;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermission;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;

/**
 * Saved Gravis accounts on this computer.
 *
 * Only the remember-me token is stored, never a password. The token is
 * a bearer credential, so the file is restricted to the owner on POSIX
 * systems and deleting it simply forces a password login.
 *
 * An account added from Mod Menu before it was confirmed by the server
 * is stored as a name-only "pending" entry: the typed password lives in
 * memory until the handshake replaces it with a token, so the file never
 * grows a password field.
 *
 * Several accounts can be kept side by side. One of them is "active":
 * that is the one the handshake uses automatically. Switching is one
 * click in Mod Menu plus a reconnect, which is what makes an admin
 * account and a player account usable from the same install.
 */
public final class ClientAccounts {

    public record Account(
            String username,
            String token,
            boolean expired,
            boolean pending
    ) {
        public boolean hasToken() {
            return this.token != null && !this.token.isBlank();
        }
    }

    private static final String FILE_NAME = "gravis-accounts.json";
    private static final String LEGACY_FILE_NAME = "gravisauth-client.json";

    private static final Gson GSON = new GsonBuilder()
            .setPrettyPrinting()
            .create();

    private ClientAccounts() {
    }

    private static final class Data {
        String active;
        List<Entry> accounts = new ArrayList<>();
    }

    private static final class Entry {
        String username;
        String token;
        boolean expired;

        /*
         * Written as true when the account was added from Mod Menu and the
         * server has not confirmed it yet. Null for every other entry so
         * Gson leaves the field out of the file.
         */
        Boolean pending;
    }

    private static final class Legacy {
        String username;
        String token;
    }

    private static Path file() {
        return FabricLoader.getInstance()
                .getConfigDir()
                .resolve(FILE_NAME);
    }

    public static synchronized List<Account> all() {
        List<Account> result = new ArrayList<>();
        Data data = read();

        for (Entry entry : data.accounts) {
            result.add(new Account(
                    entry.username,
                    entry.token,
                    entry.expired,
                    entry.pending != null && entry.pending
            ));
        }

        return result;
    }

    /**
     * Fresh copy of one entry, read from disk. The login screen caches
     * its button labels, so a token that expired in the meantime must be
     * re-read before it is submitted again.
     */
    public static synchronized Account find(String username) {
        if (username == null) {
            return null;
        }

        for (Account account : all()) {
            if (account.username().equalsIgnoreCase(username)) {
                return account;
            }
        }

        return null;
    }

    public static synchronized Account active() {        Data data = read();

        if (data.accounts.isEmpty()) {
            return null;
        }

        if (data.active != null) {
            for (Entry entry : data.accounts) {
                if (entry.username.equalsIgnoreCase(data.active)) {
                    return toAccount(entry);
                }
            }
        }

        for (Entry entry : data.accounts) {
            if (entry.token != null && !entry.token.isBlank()) {
                return toAccount(entry);
            }
        }

        return toAccount(data.accounts.get(0));
    }

    public static synchronized String activeName() {
        Account account = active();

        return account == null ? null : account.username();
    }

    public static synchronized void setActive(String username) {
        if (username == null) {
            return;
        }

        Data data = read();

        for (Entry entry : data.accounts) {
            if (entry.username.equalsIgnoreCase(username)) {
                data.active = entry.username;
                write(data);
                return;
            }
        }
    }

    /**
     * Registers an account that was typed in from Mod Menu and is not
     * confirmed by the server yet. Only the name is written: the password
     * stays in memory until the handshake trades it for a token, so a
     * stolen account file still contains no password.
     */
    public static synchronized void addPending(String username) {
        if (username == null || username.isBlank()) {
            return;
        }

        Data data = read();

        for (Entry entry : data.accounts) {
            if (entry.username.equalsIgnoreCase(username)) {
                entry.username = username;
                entry.pending = Boolean.TRUE;
                entry.expired = false;
                data.active = username;

                write(data);
                return;
            }
        }

        Entry entry = new Entry();
        entry.username = username;
        entry.pending = Boolean.TRUE;

        data.accounts.add(entry);
        data.active = username;

        write(data);
    }

    public static synchronized void remember(String username, String token) {
        if (username == null || username.isBlank()
                || token == null || token.isBlank()) {
            return;
        }

        Data data = read();

        for (Entry entry : data.accounts) {
            if (entry.username.equalsIgnoreCase(username)) {
                entry.username = username;
                entry.token = token;
                entry.expired = false;
                entry.pending = null;
                data.active = username;

                write(data);
                return;
            }
        }

        Entry entry = new Entry();
        entry.username = username;
        entry.token = token;

        data.accounts.add(entry);
        data.active = username;

        write(data);
    }

    /**
     * Keeps the entry but drops the token the server just rejected, so
     * the account still shows up with its username prefilled.
     */
    public static synchronized void markExpired(String username) {
        if (username == null) {
            return;
        }

        Data data = read();

        for (Entry entry : data.accounts) {
            if (entry.username.equalsIgnoreCase(username)) {
                entry.token = null;
                entry.expired = true;
                entry.pending = null;

                write(data);
                return;
            }
        }
    }

    public static synchronized void remove(String username) {
        if (username == null) {
            return;
        }

        Data data = read();

        boolean removed = data.accounts.removeIf(
                entry -> entry.username.equalsIgnoreCase(username)
        );

        if (!removed) {
            return;
        }

        if (data.active != null && data.active.equalsIgnoreCase(username)) {
            data.active = null;
        }

        write(data);
    }

    public static synchronized void forgetAll() {
        try {
            Files.deleteIfExists(file());
        } catch (IOException e) {
            GravisClient.LOGGER.warn("Could not delete {}", file(), e);
        }
    }

    private static Account toAccount(Entry entry) {
        return new Account(
                entry.username,
                entry.token,
                entry.expired,
                entry.pending != null && entry.pending
        );
    }

    private static Data read() {
        Path path = file();

        if (!Files.isRegularFile(path)) {
            return migrateLegacy();
        }

        try {
            Data data = GSON.fromJson(
                    Files.readString(path, StandardCharsets.UTF_8),
                    Data.class
            );

            if (data == null) {
                return new Data();
            }

            if (data.accounts == null) {
                data.accounts = new ArrayList<>();
            }

            data.accounts.removeIf(entry ->
                    entry == null
                            || entry.username == null
                            || entry.username.isBlank()
            );

            return data;
        } catch (Exception e) {
            GravisClient.LOGGER.warn("Could not read {}", path, e);
            return new Data();
        }
    }

    /**
     * The single-account file from the 1.0 betas becomes the first entry.
     */
    private static Data migrateLegacy() {
        Path legacy = FabricLoader.getInstance()
                .getConfigDir()
                .resolve(LEGACY_FILE_NAME);

        if (!Files.isRegularFile(legacy)) {
            return new Data();
        }

        try {
            Legacy old = GSON.fromJson(
                    Files.readString(legacy, StandardCharsets.UTF_8),
                    Legacy.class
            );

            if (old == null || old.username == null
                    || old.token == null || old.token.isBlank()) {
                return new Data();
            }

            Data data = new Data();
            Entry entry = new Entry();
            entry.username = old.username;
            entry.token = old.token;

            data.accounts.add(entry);
            data.active = old.username;

            write(data);

            GravisClient.LOGGER.info(
                    "Migrated the saved login to {}",
                    FILE_NAME
            );

            return data;
        } catch (Exception e) {
            GravisClient.LOGGER.warn("Could not migrate {}", legacy, e);
            return new Data();
        }
    }

    private static void write(Data data) {
        Path path = file();

        try {
            Path parent = path.getParent();

            if (parent != null) {
                Files.createDirectories(parent);
            }

            Path temporary = path.resolveSibling(
                    path.getFileName() + ".tmp"
            );

            Files.writeString(
                    temporary,
                    GSON.toJson(data),
                    StandardCharsets.UTF_8
            );

            restrict(temporary);

            try {
                Files.move(
                        temporary,
                        path,
                        StandardCopyOption.REPLACE_EXISTING,
                        StandardCopyOption.ATOMIC_MOVE
                );
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(
                        temporary,
                        path,
                        StandardCopyOption.REPLACE_EXISTING
                );
            }

            restrict(path);
        } catch (IOException e) {
            GravisClient.LOGGER.warn("Could not save {}", path, e);
        }
    }

    private static void restrict(Path path) {
        try {
            Files.setPosixFilePermissions(
                    path,
                    EnumSet.of(
                            PosixFilePermission.OWNER_READ,
                            PosixFilePermission.OWNER_WRITE
                    )
            );
        } catch (UnsupportedOperationException | IOException ignored) {
            // Windows or a file system without POSIX permissions.
        }
    }
}

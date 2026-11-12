package mod.gfix.dev.gravis.config;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

public class GravisConfigManager {

    private static final Gson GSON = new GsonBuilder()
            .setPrettyPrinting()
            .create();

    private static final Path CONFIG_PATH =
            Path.of("config", "gravis.json");

    /**
     * File used before the mod was renamed. Copied, not moved: an older
     * build still reads it, and a rollback must not lose the settings.
     */
    private static final Path LEGACY_CONFIG_PATH =
            Path.of("config", "gravisauth.json");

    public static GravisConfig load() {

        try {
            Files.createDirectories(CONFIG_PATH.getParent());

            migrateLegacy();

            if (!Files.exists(CONFIG_PATH)) {
                GravisConfig config = new GravisConfig();

                try (Writer writer = Files.newBufferedWriter(CONFIG_PATH)) {
                    GSON.toJson(config, writer);
                }

                System.out.println("[Gravis] Created config: " + CONFIG_PATH);

                return config;
            }

            try (Reader reader = Files.newBufferedReader(CONFIG_PATH)) {
                return GSON.fromJson(reader, GravisConfig.class);
            }

        } catch (IOException e) {
            throw new RuntimeException(
                    "Failed to load Gravis configuration",
                    e
            );
        }
    }

    /**
     * An install that ran GravisAuth keeps its database credentials and
     * settings across the rename. New keys fall back to the defaults
     * declared in {@link GravisConfig} because Gson only overwrites the
     * fields the old file actually contains.
     */
    private static void migrateLegacy() throws IOException {
        if (Files.exists(CONFIG_PATH)
                || !Files.exists(LEGACY_CONFIG_PATH)) {
            return;
        }

        Files.copy(
                LEGACY_CONFIG_PATH,
                CONFIG_PATH,
                StandardCopyOption.COPY_ATTRIBUTES
        );

        System.out.println(
                "[Gravis] Migrated config: " + LEGACY_CONFIG_PATH
                        + " -> " + CONFIG_PATH
        );
    }
}

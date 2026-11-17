package mod.gfix.dev.gravis;

import net.fabricmc.api.ModInitializer;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.block.EndPortalBlock;
import net.minecraft.entity.damage.DamageTracker;
import net.minecraft.server.network.ServerCommonNetworkHandler;
import net.minecraft.server.network.ServerConfigurationNetworkHandler;
import net.minecraft.server.network.ServerPlayNetworkHandler;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import mod.gfix.dev.gravis.account.PlayerAccounts;
import mod.gfix.dev.gravis.command.GravisCommand;
import mod.gfix.dev.gravis.config.GravisConfig;
import mod.gfix.dev.gravis.config.GravisConfigManager;
import mod.gfix.dev.gravis.database.GravisDatabase;
import mod.gfix.dev.gravis.feature.ChatPrefix;
import mod.gfix.dev.gravis.feature.ChatPrefixSelfTest;
import mod.gfix.dev.gravis.feature.FirstJoin;
import mod.gfix.dev.gravis.moderation.Moderation;
import mod.gfix.dev.gravis.moderation.ModerationCommands;
import mod.gfix.dev.gravis.moderation.ModerationSelfTest;
import mod.gfix.dev.gravis.network.GravisNetworking;
import mod.gfix.dev.gravis.skin.SkinSync;
import mod.gfix.dev.gravis.social.Parties;
import mod.gfix.dev.gravis.social.SocialCommands;
import mod.gfix.dev.gravis.social.SocialSelfTest;
import mod.gfix.dev.gravis.social.TeamGlow;
import mod.gfix.dev.gravis.social.Teams;
import mod.gfix.dev.gravis.world.EndGate;

public class Gravis implements ModInitializer {

    public static final String MOD_ID = "gravis";
    public static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);

    /**
     * The build this process runs. Sent to the other side during the
     * handshake; a mismatch is a hard stop.
     */
    public static String VERSION = "dev";

    public static GravisConfig CONFIG;

    @Override
    public void onInitialize() {
        LOGGER.info("Gravis has loaded!");

        VERSION = FabricLoader.getInstance()
                .getModContainer(MOD_ID)
                .map(container -> container.getMetadata()
                        .getVersion()
                        .getFriendlyString())
                .orElse("dev");

        GravisConfig loaded = GravisConfigManager.load();
        CONFIG = loaded == null ? new GravisConfig() : loaded;

        LOGGER.info("Gravis {} server functionality enabled: {}",
                VERSION, CONFIG.enabled);

        /*
         * Force the transformed classes to load now. Mixin applies its
         * injections at class-load time, so a bad injection point should
         * stop the server at startup instead of disconnecting players
         * during the first login.
         */
        try {
            ClassLoader loader = Gravis.class.getClassLoader();

            /*
             * Use class literals, not string names: Loom remaps literals to
             * the production intermediary names, while a hard-coded Yarn
             * name would not resolve on a real server.
             *
             * initialize=false keeps the check side-effect free.
             */
            Class.forName(
                    ServerConfigurationNetworkHandler.class.getName(),
                    false,
                    loader
            );
            Class.forName(
                    ServerCommonNetworkHandler.class.getName(),
                    false,
                    loader
            );
            Class.forName(
                    EndPortalBlock.class.getName(),
                    false,
                    loader
            );
            Class.forName(
                    DamageTracker.class.getName(),
                    false,
                    loader
            );
            Class.forName(
                    ServerPlayNetworkHandler.class.getName(),
                    false,
                    loader
            );
            LOGGER.info("Gravis mixin targets loaded successfully.");
        } catch (Throwable throwable) {
            LOGGER.error("Gravis mixins failed to apply.", throwable);
            throw new RuntimeException(
                    "Gravis mixins failed to apply",
                    throwable
            );
        }

        GravisNetworking.initialize();
        SkinSync.initialize();

        PlayerAccounts.initialize();
        GravisCommand.initialize();
        Teams.initialize();
        Parties.initialize();
        TeamGlow.initialize();
        SocialCommands.initialize();
        Moderation.initialize();
        ModerationCommands.initialize();
        ChatPrefix.initialize();

        if (System.getenv("GRAVIS_SOCIAL_SELFTEST") != null) {
            SocialSelfTest.run();
        }

        if (System.getenv("GRAVIS_MODERATION_SELFTEST") != null) {
            ModerationSelfTest.run();
        }

        if (System.getenv("GRAVIS_CHAT_SELFTEST") != null) {
            ChatPrefixSelfTest.run();
        }

        FirstJoin.initialize();
        EndGate.initialize();

        if (!CONFIG.enabled) {
            LOGGER.info("Gravis server functionality is disabled.");
            return;
        }

        LOGGER.info(
                "Database config: {}:{} / {}",
                CONFIG.database.host,
                CONFIG.database.port,
                CONFIG.database.database
        );

        try {
            GravisDatabase.connect().close();
            LOGGER.info("Successfully connected to Gravis database!");
        } catch (Exception e) {
            LOGGER.error("Failed to connect to Gravis database!", e);
        }
    }
}

package mod.gfix.dev.gravis;

import net.fabricmc.api.EnvType;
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
import mod.gfix.dev.gravis.command.EndGateCommand;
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
import mod.gfix.dev.gravis.perk.OrbitalStrike;
import mod.gfix.dev.gravis.perk.PerkRegistry;
import mod.gfix.dev.gravis.audit.SightCommands;
import mod.gfix.dev.gravis.support.Reports;
import mod.gfix.dev.gravis.server.ServerLifecycle;
import mod.gfix.dev.gravis.skin.SkinSync;
import mod.gfix.dev.gravis.social.Parties;
import mod.gfix.dev.gravis.social.SocialCommands;
import mod.gfix.dev.gravis.social.SocialSelfTest;
import mod.gfix.dev.gravis.social.TeamGlow;
import mod.gfix.dev.gravis.social.Teams;
import mod.gfix.dev.gravis.world.EndGate;
import mod.gfix.dev.gravis.world.wasteland.Wasteland;
import mod.gfix.dev.gravis.world.wasteland.WastelandCaches;
import mod.gfix.dev.gravis.world.wasteland.WastelandFeatures;
import mod.gfix.dev.gravis.world.wasteland.WastelandSelfTest;
import mod.gfix.dev.gravis.world.wasteland.WastelandStructures;
import mod.gfix.dev.gravis.world.wasteland.WastelandTotem;

public class Gravis implements ModInitializer {

    public static final String MOD_ID = "gravis";
    public static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);

    /**
     * The build this process runs. Sent to the other side during the
     * handshake for information: it no longer decides whether a client
     * may join, because most releases change nothing on the wire and a
     * player stuck on an older build has no way to learn that except by
     * being refused.
     */
    public static String VERSION = "dev";

    /**
     * The wire format of the handshake, bumped only when a message
     * changes shape or meaning.
     *
     * <p>This is what the server refuses on. A client that predates the
     * number вЂ” every build before 1.1.9 вЂ” speaks the same messages as
     * protocol 1, so a missing number is read as 1 and those clients keep
     * joining. Raise it when an older client would misread the handshake,
     * not when a build merely ships a fix.
     */
    public static final int PROTOCOL = 1;

    public static GravisConfig CONFIG;

    /**
     * True only on a dedicated server. A client - and therefore the
     * integrated server of a singleplayer world - is CLIENT, which is how
     * the mod keeps singleplayer vanilla: no commands, no auth gate, no
     * Wasteland controller, and no worldgen data (that lives in a nested
     * mod declared {@code environment: server}).
     */
    public static boolean isDedicatedServer() {
        return FabricLoader.getInstance().getEnvironmentType()
                == EnvType.SERVER;
    }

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

        boolean dedicated = isDedicatedServer();

        /*
         * Force the transformed classes to load now. Mixin applies its
         * injections at class-load time, so a bad injection point should
         * stop the server at startup instead of disconnecting players
         * during the first login. Only a dedicated server runs any of
         * these; a client never needs the check.
         */
        if (dedicated) {
            try {
                ClassLoader loader = Gravis.class.getClassLoader();

                /*
                 * Use class literals, not string names: Loom remaps literals
                 * to the production intermediary names, while a hard-coded
                 * Yarn name would not resolve on a real server.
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
        }

        /*
         * Payload types are shared: the client must decode the server's
         * challenge and the server must decode the answer. Everything
         * else is server-side and is not registered on a client at all,
         * so a singleplayer world gets no commands, no caches, no auth
         * gate and no Wasteland controller.
         */
        GravisNetworking.initializeTypes();

        /*
         * Static registries must exist on both sides. The server sends
         * its registry to the client during the configuration phase, and
         * Fabric drops the connection when the client is missing an
         * entry ("Received a registry entry that is unknown to this
         * client"). These two are the mod's only static entries; the
         * worldgen data itself lives in the nested server-only mod.
         */
        WastelandFeatures.initialize();
        WastelandTotem.register();

        if (!dedicated) {
            LOGGER.info(
                    "Gravis: client install, server features stay off."
            );
            return;
        }

        GravisNetworking.initializeServer();
        SkinSync.initialize();

        PlayerAccounts.initialize();
        GravisCommand.initialize();
        Teams.initialize();
        Parties.initialize();
        TeamGlow.initialize();
        SocialCommands.initialize();
        Moderation.initialize();
        ModerationCommands.initialize();
        OrbitalStrike.initialize();
        PerkRegistry.initialize();
        Reports.initialize();
        SightCommands.initialize();
        ServerLifecycle.initialize();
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
        EndGateCommand.initialize();

        /*
         * The feature type is registered above, on both sides, so the
         * client's registry matches the server's. The data pack that
         * uses it lives in the nested server-only jar.
         */
        Wasteland.initialize();
        WastelandTotem.initialize();
        WastelandCaches.initialize();
        WastelandStructures.initialize();

        if (System.getenv("GRAVIS_WASTELAND_SELFTEST") != null) {
            WastelandSelfTest.run();
        }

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

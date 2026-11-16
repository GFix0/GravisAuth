package mod.gfix.dev.gravis.client;

import mod.gfix.dev.gravis.network.GravisPayload;
import mod.gfix.dev.gravis.skin.GravisSkinPayload;
import mod.gfix.dev.gravis.skin.SkinSync;
import mod.gfix.dev.gravis.social.GravisTeamPayload;
import mod.gfix.dev.gravis.social.TeamGlow;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.networking.v1.ClientConfigurationConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientConfigurationNetworking;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class GravisClient implements ClientModInitializer {

    public static final Logger LOGGER =
            LoggerFactory.getLogger("gravis.client");

    @Override
    public void onInitializeClient() {
        LOGGER.info("Gravis client has loaded!");

        SkinSync.registerPayload();
        TeamGlow.registerPayload();

        ClientConfigurationNetworking.registerGlobalReceiver(
                GravisPayload.TYPE,
                (payload, context) -> ClientAuthState.handle(
                        payload.message(),
                        context.networkHandler()
                )
        );

        /*
         * A new configuration phase means the previous socket is gone.
         * Clear whatever it left behind before the server says anything,
         * otherwise a stale "Signing in…" disables the next login form.
         */
        ClientConfigurationConnectionEvents.INIT.register(
                (handler, client) -> ClientAuthState.onConnectionStart()
        );

        /*
         * A kick during the handshake — version mismatch, refusal,
         * timeout — must not leave the login screen locked on a dead
         * connection. Clearing the state lets the screen say what
         * happened instead of showing disabled fields for ever.
         */
        ClientConfigurationConnectionEvents.DISCONNECT.register(
                (handler, client) -> ClientAuthState.abort()
        );

        ClientPlayNetworking.registerGlobalReceiver(
                GravisSkinPayload.TYPE,
                (payload, context) -> GravisSkinRegistry.apply(
                        payload.entries(),
                        payload.self()
                )
        );

        ClientPlayNetworking.registerGlobalReceiver(
                GravisTeamPayload.TYPE,
                (payload, context) -> TeamGlowClient.apply(payload.members())
        );

        ClientPlayConnectionEvents.DISCONNECT.register(
                (handler, client) -> {
                    GravisSkinRegistry.clear();
                    TeamGlowClient.clear();
                    ClientAuthState.abort();
                }
        );

        UpdateCheck.initialize();

        /*
         * Ask now rather than on the first join: the answer is then ready
         * for the login screen, which is the first thing a player sees.
         */
        UpdateCheck.ensureStarted();
    }
}

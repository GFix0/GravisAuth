package mod.gfix.dev.gravis.client;

import mod.gfix.dev.gravis.network.GravisPayload;
import mod.gfix.dev.gravis.network.GravisNetworking;
import mod.gfix.dev.gravis.skin.GravisSkinPayload;
import mod.gfix.dev.gravis.skin.SkinSync;
import mod.gfix.dev.gravis.social.GravisTeamPayload;
import mod.gfix.dev.gravis.social.TeamGlow;
import mod.gfix.dev.gravis.world.wasteland.GravisWastelandPayload;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.networking.v1.ClientConfigurationConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientConfigurationNetworking;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.client.screen.v1.ScreenEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.client.gui.screen.TitleScreen;
import net.minecraft.text.Text;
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
        WastelandClient.registerPayload();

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

        ClientPlayNetworking.registerGlobalReceiver(
                GravisWastelandPayload.TYPE,
                (payload, context) -> WastelandClient.setOwner(payload.owner())
        );

        ClientPlayConnectionEvents.DISCONNECT.register(
                (handler, client) -> {
                    GravisSkinRegistry.clear();
                    TeamGlowClient.clear();
                    WastelandClient.clear();
                    ClientAuthState.abort();
                }
        );

        UpdateCheck.initialize();

        /*
         * A toast lasts a few seconds. The title screen is where a player
         * waits, so the same sentence stays in its top-left corner until
         * the build is current — drawn after the screen's own content, so
         * nothing covers it.
         */
        ScreenEvents.AFTER_INIT.register((client, screen, width, height) -> {
            if (!(screen instanceof TitleScreen)) {
                return;
            }

            ScreenEvents.afterRender(screen).register(
                    (rendered, context, mouseX, mouseY, tickDelta) -> {
                        String update = UpdateCheck.warning();

                        if (update == null) {
                            return;
                        }

                        context.drawTextWithShadow(
                                client.textRenderer,
                                Text.literal(update),
                                6,
                                6,
                                0xFFFFFF55
                        );

                        context.drawTextWithShadow(
                                client.textRenderer,
                                Text.literal(
                                        "Download: "
                                                + GravisNetworking.DOWNLOAD_URL
                                ),
                                6,
                                18,
                                0xFFA0A0A0
                        );
                    }
            );
        });

        /*
         * The popup is the one that actually stops a player from joining
         * on an old build: it appears on the title screen as soon as the
         * answer arrives, and its button downloads and arms the swap.
         * "Later" hides it until the next launch.
         */
        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            if (UpdateCheck.latest() == null
                    || UpdateScreen.wasDismissed()
                    || UpdateInstaller.state() != UpdateInstaller.State.IDLE
                    || !(client.currentScreen instanceof TitleScreen)) {
                return;
            }

            client.setScreen(new UpdateScreen(client.currentScreen));
        });

        /*
         * Ask now rather than on the first join: the answer is then ready
         * while the player is still on the title screen, which is the
         * first thing they see.
         */
        UpdateCheck.ensureStarted();
    }
}

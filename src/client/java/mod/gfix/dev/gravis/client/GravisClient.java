package mod.gfix.dev.gravis.client;

import mod.gfix.dev.gravis.network.GravisPayload;
import mod.gfix.dev.gravis.skin.GravisSkinPayload;
import mod.gfix.dev.gravis.skin.SkinSync;
import net.fabricmc.api.ClientModInitializer;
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

        ClientConfigurationNetworking.registerGlobalReceiver(
                GravisPayload.TYPE,
                (payload, context) -> ClientAuthState.handle(
                        payload.message(),
                        context.networkHandler()
                )
        );

        ClientPlayNetworking.registerGlobalReceiver(
                GravisSkinPayload.TYPE,
                (payload, context) -> GravisSkinRegistry.apply(
                        payload.entries(),
                        payload.self()
                )
        );

        ClientPlayConnectionEvents.DISCONNECT.register(
                (handler, client) -> GravisSkinRegistry.clear()
        );

        UpdateCheck.initialize();
    }
}

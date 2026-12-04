package mod.gfix.dev.gravis.mixin.client;

import mod.gfix.dev.gravis.client.WastelandClient;
import net.minecraft.client.gui.screen.world.LevelLoadingScreen;
import net.minecraft.client.network.ClientPlayNetworkHandler;
import net.minecraft.client.network.ClientPlayerEntity;
import net.minecraft.client.world.ClientWorld;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Notes the destination of a dimension change before the loading screen
 * is built.
 *
 * <p>The screen is created inside {@code startWorldLoading}, which
 * receives the new {@link ClientWorld}; reading it here is reliable,
 * whereas {@code MinecraftClient#world} at render time may still be the
 * old one.
 */
@Mixin(ClientPlayNetworkHandler.class)
public class ClientPlayNetworkHandlerMixin {

    @Inject(method = "startWorldLoading", at = @At("HEAD"))
    private void gravis$noteWastelandLoading(
            ClientPlayerEntity player,
            ClientWorld world,
            LevelLoadingScreen.WorldEntryReason reason,
            CallbackInfo callback
    ) {
        WastelandClient.setLoading(WastelandClient.isWasteland(world));
    }
}

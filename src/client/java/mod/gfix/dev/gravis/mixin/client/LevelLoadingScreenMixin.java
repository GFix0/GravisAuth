package mod.gfix.dev.gravis.mixin.client;

import mod.gfix.dev.gravis.client.WastelandClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.world.LevelLoadingScreen;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Drops the dimension-change loading screen when the destination is the
 * Wasteland, so falling through the Overworld bedrock reads as one
 * continuous movement.
 *
 * <p>The screen still exists and still ticks the chunk progress; it just
 * paints nothing. Cancelling {@code tick} as well would leave the client
 * waiting for a progress bar that never advances.
 */
@Mixin(LevelLoadingScreen.class)
public class LevelLoadingScreenMixin {

    @Inject(method = "render", at = @At("HEAD"), cancellable = true)
    private void gravis$hideWastelandScreen(
            DrawContext context,
            int mouseX,
            int mouseY,
            float delta,
            CallbackInfo callback
    ) {
        if (WastelandClient.hideLoadingScreen()) {
            callback.cancel();
        }
    }

    @Inject(method = "renderBackground", at = @At("HEAD"), cancellable = true)
    private void gravis$hideWastelandBackground(
            DrawContext context,
            int mouseX,
            int mouseY,
            float delta,
            CallbackInfo callback
    ) {
        if (WastelandClient.hideLoadingScreen()) {
            callback.cancel();
        }
    }
}

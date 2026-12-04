package mod.gfix.dev.gravis.mixin.client;

import mod.gfix.dev.gravis.client.WastelandClient;
import net.minecraft.client.MinecraftClient;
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
 * <p>The screen does not just block the view, it also blocks input until
 * the chunk section under the player has been built (with a thirty
 * second timeout). A freshly generated Wasteland column can take long
 * enough for that to read as a freeze, and the screen itself is
 * invisible, so there is nothing to explain the wait. The screen is
 * therefore closed on its first tick: the client keeps the new world and
 * the player, the fall continues, and the terrain streams in underneath.
 */
@Mixin(LevelLoadingScreen.class)
public class LevelLoadingScreenMixin {

    @Inject(method = "tick", at = @At("HEAD"), cancellable = true)
    private void gravis$skipWastelandWait(CallbackInfo callback) {
        if (WastelandClient.hideLoadingScreen()) {
            MinecraftClient.getInstance().setScreen(null);
            callback.cancel();
        }
    }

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

package mod.gfix.dev.gravis.mixin.client;

import mod.gfix.dev.gravis.client.WastelandClient;
import net.minecraft.client.gui.hud.debug.DebugHudLines;
import net.minecraft.client.gui.hud.debug.PlayerPositionDebugHudEntry;
import net.minecraft.world.World;
import net.minecraft.world.chunk.WorldChunk;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Hides the XYZ / Block / Chunk / Facing block of F3 from everybody who
 * is not the wasteland owner.
 *
 * <p>The whole section is dropped rather than the numbers rewritten:
 * the server cannot lie to the client about its own position, and the
 * point is that the coordinates are not a navigation aid down there.
 */
@Mixin(PlayerPositionDebugHudEntry.class)
public class PlayerPositionDebugHudEntryMixin {

    @Inject(method = "render", at = @At("HEAD"), cancellable = true)
    private void gravis$hideWastelandCoordinates(
            DebugHudLines lines,
            World world,
            WorldChunk clientChunk,
            WorldChunk chunk,
            CallbackInfo callback
    ) {
        if (WastelandClient.hideCoordinates(world)) {
            callback.cancel();
        }
    }
}

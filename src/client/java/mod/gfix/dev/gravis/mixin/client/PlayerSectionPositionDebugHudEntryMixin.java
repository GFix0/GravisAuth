package mod.gfix.dev.gravis.mixin.client;

import mod.gfix.dev.gravis.client.WastelandClient;
import net.minecraft.client.gui.hud.debug.DebugHudLines;
import net.minecraft.client.gui.hud.debug.PlayerSectionPositionDebugHudEntry;
import net.minecraft.world.World;
import net.minecraft.world.chunk.WorldChunk;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * The "Section-relative" line belongs to the same F3 section as the XYZ
 * readout, so it goes with it.
 */
@Mixin(PlayerSectionPositionDebugHudEntry.class)
public class PlayerSectionPositionDebugHudEntryMixin {

    @Inject(method = "render", at = @At("HEAD"), cancellable = true)
    private void gravis$hideWastelandSection(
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

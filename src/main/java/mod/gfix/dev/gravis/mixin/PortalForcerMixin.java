package mod.gfix.dev.gravis.mixin;

import mod.gfix.dev.gravis.world.wasteland.Wasteland;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.world.World;
import net.minecraft.world.dimension.PortalForcer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * Keeps Nether portals out of the Wasteland.
 *
 * <p>Vanilla {@code PortalForcer.createPortal} scans a column from the
 * surface all the way down to {@code world.getBottomY()}. The Gravis
 * Overworld extends to -576 and the Wasteland surface around -400 is a
 * perfectly valid 2x3 spot with air above it, so a portal coming from the
 * Nether (especially from the roof, where the surface search often fails)
 * could be built at y~-400 instead of the surface.</p>
 *
 * <p>Clamping the scan floor to {@link Wasteland#ROOF_Y} (-64) makes the
 * search stop at the normal Overworld floor. If nothing is found above
 * it, the vanilla fallback platform at {@code y >= 70} is used.</p>
 */
@Mixin(PortalForcer.class)
public abstract class PortalForcerMixin {

    @Redirect(
            method = "createPortal",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/server/world/ServerWorld;getBottomY()I"
            )
    )
    private int gravis$keepPortalOutOfTheWasteland(ServerWorld world) {
        int bottom = world.getBottomY();

        if (world.getRegistryKey() == World.OVERWORLD) {
            return Math.max(bottom, Wasteland.ROOF_Y);
        }

        return bottom;
    }
}

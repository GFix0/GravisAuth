package mod.gfix.dev.gravis.mixin;

import mod.gfix.dev.gravis.world.wasteland.Wasteland;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.world.gen.chunk.AquiferSampler;
import net.minecraft.world.gen.densityfunction.DensityFunction;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Keeps the empty band under the Overworld floor empty.
 *
 * <p>Vanilla aquifers fill every air pocket below y=-54 with lava, and
 * the Wasteland's band is a very large air pocket below that line, so
 * without this hook the "fall through the bedrock" entrance drops a
 * player into an ocean of lava. The aquifer decides solid versus fluid
 * from the density; anything with a positive density is left alone, so
 * this only replaces the fluid the aquifer would otherwise place. The
 * Wasteland terrain below the band is untouched and keeps its own
 * caves and lava.
 */
@Mixin(AquiferSampler.Impl.class)
public abstract class AquiferSamplerMixin {

    @Inject(method = "apply", at = @At("HEAD"), cancellable = true)
    private void gravis$airUnderTheFloor(
            DensityFunction.NoisePos pos,
            double density,
            CallbackInfoReturnable<BlockState> callback
    ) {
        if (density > 0.0D) {
            return;
        }

        int y = pos.blockY();

        if (y >= Wasteland.ROOF_Y || y < Wasteland.GAP_MIN_Y) {
            return;
        }

        callback.setReturnValue(Blocks.AIR.getDefaultState());
    }
}

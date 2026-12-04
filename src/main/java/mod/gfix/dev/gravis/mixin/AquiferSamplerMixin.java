package mod.gfix.dev.gravis.mixin;

import mod.gfix.dev.gravis.Gravis;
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
 * Keeps the Wasteland free of fluid.
 *
 * <p>Vanilla aquifers fill every air pocket below y=-54 with lava, and
 * the Wasteland is a very large air pocket below that line: without
 * this hook the "fall through the bedrock" entrance drops a player into
 * an ocean of lava. The Wasteland has no water or lava at all, so the
 * aquifer is forced to air for every fluid block under the floor,
 * including the deep caves and the carver floors. The aquifer decides
 * solid versus fluid from the density; anything with a positive density
 * is left alone, so the terrain itself is untouched.
 */
@Mixin(AquiferSampler.Impl.class)
public abstract class AquiferSamplerMixin {

    @Inject(method = "apply", at = @At("HEAD"), cancellable = true)
    private void gravis$airUnderTheFloor(
            DensityFunction.NoisePos pos,
            double density,
            CallbackInfoReturnable<BlockState> callback
    ) {
        if (!Gravis.isDedicatedServer()) {
            return;
        }

        if (density > 0.0D || pos.blockY() >= Wasteland.ROOF_Y) {
            return;
        }

        callback.setReturnValue(Blocks.AIR.getDefaultState());
    }
}

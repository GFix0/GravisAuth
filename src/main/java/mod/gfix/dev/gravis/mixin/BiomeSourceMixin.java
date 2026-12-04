package mod.gfix.dev.gravis.mixin;

import mod.gfix.dev.gravis.Gravis;
import mod.gfix.dev.gravis.world.wasteland.Wasteland;
import net.minecraft.registry.entry.RegistryEntry;
import net.minecraft.world.biome.Biome;
import net.minecraft.world.biome.source.BiomeSource;
import net.minecraft.world.biome.source.MultiNoiseBiomeSource;
import net.minecraft.world.biome.source.MultiNoiseBiomeSourceParameterLists;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.HashSet;
import java.util.Set;

/**
 * Adds the Wasteland biome to the Overworld's declared biome set.
 *
 * <p>The biome hook hands out the wasteland biome under the floor, but
 * that is not enough for the terrain to be decorated: before placing
 * features the chunk generator intersects the biomes found in the chunk
 * with {@link BiomeSource#getBiomes()}, and the multi-noise parameter
 * list never mentions the wasteland, so every ore and every spike was
 * silently dropped.
 *
 * <p>Only the Overworld list is touched. The Nether uses a multi-noise
 * source too, and the End has its own; both keep their vanilla sets.
 */
@Mixin(BiomeSource.class)
public abstract class BiomeSourceMixin {

    private static boolean gravis$logged;

    @Inject(method = "getBiomes", at = @At("RETURN"), cancellable = true)
    private void gravis$includeWasteland(
            CallbackInfoReturnable<Set<RegistryEntry<Biome>>> callback
    ) {
        if (!Gravis.isDedicatedServer()) {
            return;
        }

        if (!((Object) this instanceof MultiNoiseBiomeSource source)) {
            return;
        }

        if (!source.matchesInstance(
                MultiNoiseBiomeSourceParameterLists.OVERWORLD)) {
            return;
        }

        RegistryEntry<Biome> wasteland = Wasteland.biome();

        if (wasteland == null) {
            return;
        }

        Set<RegistryEntry<Biome>> biomes = callback.getReturnValue();

        if (biomes.contains(wasteland)) {
            return;
        }

        Set<RegistryEntry<Biome>> augmented = new HashSet<>(biomes);
        augmented.add(wasteland);

        if (!gravis$logged) {
            gravis$logged = true;
            Gravis.LOGGER.info(
                    "Wasteland: biome added to the Overworld biome set"
            );
        }

        callback.setReturnValue(augmented);
    }
}

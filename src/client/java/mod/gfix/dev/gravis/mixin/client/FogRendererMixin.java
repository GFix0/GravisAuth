package mod.gfix.dev.gravis.mixin.client;

import mod.gfix.dev.gravis.client.WastelandClient;
import net.minecraft.client.render.fog.FogRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArgs;
import org.spongepowered.asm.mixin.injection.invoke.arg.Args;

/**
 * Gives the Wasteland owner a longer view than everyone else.
 *
 * <p>The biome's {@code visual/fog_start_distance} and
 * {@code visual/fog_end_distance} are shared by every client, so they
 * cannot be per-player. The owner flag, however, is already on the
 * client ({@link WastelandClient}), and the fog is written from a small
 * number of floats right before the shader buffer is filled. Moving the
 * environmental fog past the render distance leaves the owner with only
 * the vanilla render-distance band; everybody else keeps the biome fog.
 *
 * <p>Until Voxy is disabled the vanilla render-distance fog is hidden by
 * Voxy's own renderer, so this only matters with Voxy rendering off.
 */
@Mixin(FogRenderer.class)
public abstract class FogRendererMixin {

    @ModifyArgs(
            method = "applyFog(Lnet/minecraft/client/render/Camera;I"
                    + "Lnet/minecraft/client/render/RenderTickCounter;F"
                    + "Lnet/minecraft/client/world/ClientWorld;)"
                    + "Lorg/joml/Vector4f;",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/client/render/fog/FogRenderer;"
                            + "applyFog(Ljava/nio/ByteBuffer;I"
                            + "Lorg/joml/Vector4f;FFFFFF)V"
            ),
            require = 1
    )
    private void gravis$ownerWastelandFog(Args args) {
        if (!WastelandClient.ownerInWasteland()) {
            return;
        }

        /*
         * Argument order: buffer, position, colour, environmentalStart,
         * environmentalEnd, renderDistanceStart, renderDistanceEnd,
         * skyEnd, cloudEnd. The colour stays black (set by the biome).
         */
        args.set(3, 192.0F);
        args.set(4, 512.0F);
    }
}

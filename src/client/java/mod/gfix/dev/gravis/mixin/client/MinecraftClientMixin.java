package mod.gfix.dev.gravis.mixin.client;

import mod.gfix.dev.gravis.client.TeamGlowClient;
import net.minecraft.client.MinecraftClient;
import net.minecraft.entity.Entity;
import net.minecraft.entity.effect.StatusEffects;
import net.minecraft.entity.player.PlayerEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Draws the outline of a teammate, through walls, for the local player
 * only.
 *
 * <p>{@code hasOutline} is the single gate for the outline pass: the
 * entity renderer copies its answer into the render state, and the world
 * renderer draws the glow from there. Answering "yes" here never leaves
 * this client, which is why the server sends a roster instead of setting
 * the vanilla glowing flag.
 *
 * <p>Invisible players are skipped: a staff member hiding with the
 * invisibility effect must not become visible just because they joined a
 * team.
 */
@Mixin(MinecraftClient.class)
public abstract class MinecraftClientMixin {

    @Inject(method = "hasOutline", at = @At("HEAD"), cancellable = true)
    private void gravis$teammateOutline(
            Entity entity,
            CallbackInfoReturnable<Boolean> cir
    ) {
        if (!(entity instanceof PlayerEntity player)) {
            return;
        }

        if (!TeamGlowClient.isTeammate(player.getUuid())) {
            return;
        }

        if (player.isInvisible()
                || player.hasStatusEffect(StatusEffects.INVISIBILITY)) {
            return;
        }

        cir.setReturnValue(true);
    }
}

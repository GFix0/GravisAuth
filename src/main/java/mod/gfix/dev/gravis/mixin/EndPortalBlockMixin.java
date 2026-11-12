package mod.gfix.dev.gravis.mixin;

import mod.gfix.dev.gravis.Gravis;
import mod.gfix.dev.gravis.world.EndGate;
import net.minecraft.block.BlockState;
import net.minecraft.block.EndPortalBlock;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityCollisionHandler;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Refuses the End teleport while the season is still sealed.
 *
 * Cancelling at the head of the collision hook stops the teleport, the
 * portal sound and the "you feel a push" animation in one place. The
 * frame itself is untouched, so players can still light the portal.
 *
 * Every entity is stopped, not just players: an ender pearl thrown into
 * a lit portal would otherwise carry its owner through.
 */
@Mixin(EndPortalBlock.class)
public abstract class EndPortalBlockMixin {

    @Inject(method = "onEntityCollision", at = @At("HEAD"), cancellable = true)
    private void gravis$sealEndPortal(
            BlockState state,
            World world,
            BlockPos pos,
            Entity entity,
            EntityCollisionHandler handler,
            boolean bl,
            CallbackInfo ci
    ) {
        if (!Gravis.CONFIG.enabled || world.isClient()) {
            return;
        }

        if (!EndGate.isClosed()) {
            return;
        }

        if (entity instanceof ServerPlayerEntity player) {
            if (EndGate.canBypass(player)) {
                return;
            }

            EndGate.notifyBlocked(player);
        }

        ci.cancel();
    }
}

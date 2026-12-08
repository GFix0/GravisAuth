package mod.gfix.dev.gravis.mixin;

import mod.gfix.dev.gravis.Gravis;
import mod.gfix.dev.gravis.audit.SightLog;
import net.minecraft.network.packet.c2s.play.CreativeInventoryActionC2SPacket;
import net.minecraft.server.network.ServerPlayNetworkHandler;
import net.minecraft.server.network.ServerPlayerEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * The creative packet is the only way an item appears out of nothing:
 * the client says "put this stack in this slot" and the server believes
 * it. Nothing in the command log catches that, which is exactly why an
 * "I don't know where that came from" argument is unwinnable without it.
 *
 * <p>Logged at the head, before vanilla decides to accept or disconnect,
 * so an attempt from a non-creative player is on the record too - the
 * stack's count and the player's real game mode are both in the line.
 */
@Mixin(ServerPlayNetworkHandler.class)
public abstract class CreativeLogMixin {

    @Inject(method = "onCreativeInventoryAction", at = @At("HEAD"))
    private void gravis$logCreative(
            CreativeInventoryActionC2SPacket packet,
            CallbackInfo callback
    ) {
        try {
            ServerPlayerEntity player =
                    ((ServerPlayNetworkHandler) (Object) this).getPlayer();

            SightLog.creative(player, packet.stack());
        } catch (RuntimeException exception) {
            Gravis.LOGGER.warn("Sight: could not record a creative pull", exception);
        }
    }
}

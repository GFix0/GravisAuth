package mod.gfix.dev.gravis.mixin.client;

import mod.gfix.dev.gravis.client.GravisSkinRegistry;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.AbstractClientPlayerEntity;
import net.minecraft.entity.player.SkinTextures;
import net.minecraft.world.GameMode;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Gives the local player their own Gravis skin, and their real game mode.
 *
 * <p>The player-list lookup cannot cover either case: the client renders and
 * ticks itself with the profile it logged in with, whose UUID is the offline
 * one, while the server keeps the player under the Gravis UUID. So
 * {@code getPlayerListEntry()} returns null for the local player, and vanilla
 * falls back to the default skin — and to a null game mode.
 *
 * <p>The null game mode is not cosmetic: {@code PlayerEntity.tick()} sets
 * {@code noClip = isSpectator()}, so without it spectator mode collides with
 * blocks even though the HUD, which reads the interaction manager, says
 * Spectator.
 */
@Mixin(AbstractClientPlayerEntity.class)
public abstract class AbstractClientPlayerEntityMixin {

    @Inject(method = "getSkin", at = @At("RETURN"), cancellable = true)
    private void gravisAuth$useOwnSkin(
            CallbackInfoReturnable<SkinTextures> cir
    ) {
        AbstractClientPlayerEntity self =
                (AbstractClientPlayerEntity) (Object) this;

        if (MinecraftClient.getInstance().player != self) {
            return;
        }

        SkinTextures own = GravisSkinRegistry.getSelf();

        if (own != null) {
            cir.setReturnValue(own);
        }
    }

    /**
     * The interaction manager holds the mode the server last sent in
     * {@code GameModeChangedS2CPacket} — the same value the HUD shows — so it
     * is authoritative for the local player and does not depend on the
     * player-list entry.
     */
    @Inject(method = "getGameMode", at = @At("RETURN"), cancellable = true)
    private void gravisAuth$useOwnGameMode(
            CallbackInfoReturnable<GameMode> cir
    ) {
        if (cir.getReturnValue() != null) {
            return;
        }

        MinecraftClient client = MinecraftClient.getInstance();

        if (client.player != (Object) this || client.interactionManager == null) {
            return;
        }

        cir.setReturnValue(client.interactionManager.getCurrentGameMode());
    }
}

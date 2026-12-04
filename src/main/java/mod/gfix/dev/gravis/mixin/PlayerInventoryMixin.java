package mod.gfix.dev.gravis.mixin;

import mod.gfix.dev.gravis.world.wasteland.WastelandTotem;
import net.minecraft.entity.player.PlayerInventory;
import net.minecraft.server.network.ServerPlayerEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Lifts the owner's Totem of Wasteland out of the inventory just before
 * death scatters it.
 *
 * <p>It has to be here rather than in a death event: {@code dropAll}
 * both drops and clears, so anything still in the inventory when it runs
 * is gone. The totem is marked pending in the wasteland store and handed
 * back on the next join or respawn.
 */
@Mixin(PlayerInventory.class)
public class PlayerInventoryMixin {

    @Inject(method = "dropAll", at = @At("HEAD"))
    private void gravis$keepWastelandTotem(CallbackInfo callback) {
        PlayerInventory inventory = (PlayerInventory) (Object) this;

        if (inventory.player instanceof ServerPlayerEntity player) {
            WastelandTotem.stashOnDeath(player);
        }
    }
}

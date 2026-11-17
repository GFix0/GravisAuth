package mod.gfix.dev.gravis.mixin;

import mod.gfix.dev.gravis.feature.InvisibleKiller;
import net.minecraft.entity.Entity;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.damage.DamageRecord;
import net.minecraft.entity.damage.DamageSource;
import net.minecraft.entity.damage.DamageTracker;
import net.minecraft.entity.effect.StatusEffects;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.text.Text;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.List;

/**
 * The death message is built here once and then sent both to the victim
 * and to the whole server, so this is the single place where an invisible
 * killer's name can be replaced without missing a branch.
 */
@Mixin(DamageTracker.class)
public abstract class DamageTrackerMixin {

    @Shadow
    @Final
    private List<DamageRecord> recentDamage;

    @Shadow
    @Final
    private LivingEntity entity;

    @Inject(
            method = "getDeathMessage",
            at = @At("RETURN"),
            cancellable = true
    )
    private void gravis$scrambleInvisibleKiller(
            CallbackInfoReturnable<Text> cir
    ) {
        Text message = cir.getReturnValue();

        if (message == null || recentDamage.isEmpty()) {
            return;
        }

        DamageSource source = recentDamage
                .get(recentDamage.size() - 1)
                .damageSource();
        Entity attacker = source.getAttacker();

        if (!(attacker instanceof ServerPlayerEntity killer)
                || attacker == entity
                || !killer.hasStatusEffect(StatusEffects.INVISIBILITY)) {
            return;
        }

        Text scrambled = InvisibleKiller.scramble(message, killer);

        if (scrambled != null) {
            cir.setReturnValue(scrambled);
        }
    }
}

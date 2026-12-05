package mod.gfix.dev.gravis.perk;

import mod.gfix.dev.gravis.Gravis;
import net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.damage.DamageSource;
import net.minecraft.entity.damage.DamageTypes;
import net.minecraft.entity.player.PlayerAbilities;
import net.minecraft.server.network.ServerPlayerEntity;

/**
 * Creative flight and no fall damage, for building.
 *
 * <p>The holder keeps {@code allowFlying} on and the vanilla double-jump
 * toggle works as usual; the fall damage is cancelled while the perk is
 * active and comes back the moment another player hits them, which is
 * what makes the flight useless as a combat escape.
 *
 * <p>Creative and spectator players are left alone: they already have
 * both and taking flight away from an admin would be a bug, not a perk.
 * Survival players on this server never have {@code allowFlying} except
 * through this perk, so the else branch is also what cleans up after a
 * revoked perk or an old player data file.
 */
public final class FlightPerk {

    public static final String ID = "flight";

    public static final int DEFAULT_LOCK_SECONDS = 60;

    private FlightPerk() {
    }

    public static void initialize() {
        ServerLivingEntityEvents.ALLOW_DAMAGE.register(
                FlightPerk::allowDamage
        );
    }

    /**
     * Cancels fall damage while the perk is active. The tick already
     * zeroes the fall distance, but a login, a teleport or a lag spike
     * can carry a fall into the landing tick, and that must not bill the
     * builder for a drop the perk is supposed to prevent.
     */
    private static boolean allowDamage(
            LivingEntity entity,
            DamageSource source,
            float amount
    ) {
        if (!(entity instanceof ServerPlayerEntity player)
                || !source.isOf(DamageTypes.FALL)
                || player.isCreative()
                || player.isSpectator()) {
            return true;
        }

        return !(PerkRegistry.has(player, ID)
                && !PvpLock.isLocked(player, lockSeconds(player)));
    }

    public static void tick(ServerPlayerEntity player) {
        if (!Gravis.CONFIG.perksEnabled
                || player.isCreative()
                || player.isSpectator()) {
            return;
        }

        boolean active = PerkRegistry.has(player, ID)
                && !PvpLock.isLocked(player, lockSeconds(player));

        PlayerAbilities abilities = player.getAbilities();

        if (active) {
            if (!abilities.allowFlying) {
                abilities.allowFlying = true;
                player.sendAbilitiesUpdate();
            }

            /*
             * The fall is reset every tick, so the landing never has a
             * distance to bill. Cancelling the damage type as well (see
             * allowDamage) covers a teleport or a login that happens with
             * a non-zero fall already accumulated.
             */
            player.fallDistance = 0.0F;
        } else if (abilities.allowFlying || abilities.flying) {
            abilities.allowFlying = false;
            abilities.flying = false;
            player.sendAbilitiesUpdate();
        }
    }

    static int lockSeconds(ServerPlayerEntity player) {
        return PerkRegistry.intSetting(
                player,
                ID,
                "lockSeconds",
                DEFAULT_LOCK_SECONDS
        );
    }
}

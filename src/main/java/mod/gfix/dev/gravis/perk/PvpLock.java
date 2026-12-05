package mod.gfix.dev.gravis.perk;

import net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents;
import net.fabricmc.fabric.api.entity.event.v1.ServerPlayerEvents;
import net.minecraft.entity.Entity;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.damage.DamageSource;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.text.Text;
import net.minecraft.util.Formatting;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Remembers the last time another player damaged a perk holder.
 *
 * <p>Both the flight and the teleport perk are switched off while the
 * holder is in a fight: the point of the teleport is to move around while
 * building, not to escape a losing fight, and the point of the flight is
 * to build, not to hover out of reach. A single "last hit" timestamp is
 * enough because each perk reads it with its own window.
 *
 * <p>Any player-caused damage counts, melee or projectile: a bow is still
 * PvP. Damage from mobs, the void, lava or your own arrow does not.
 */
public final class PvpLock {

    private static final Map<UUID, Long> LAST_HIT =
            new ConcurrentHashMap<>();

    private PvpLock() {
    }

    public static void initialize() {
        ServerLivingEntityEvents.AFTER_DAMAGE.register(PvpLock::afterDamage);

        /*
         * A death ends the fight. Without this, a player who respawns
         * inside the window would keep the perks off for the rest of it.
         */
        ServerPlayerEvents.AFTER_RESPAWN.register(
                (oldPlayer, newPlayer, alive) ->
                        LAST_HIT.remove(newPlayer.getUuid())
        );
    }

    private static void afterDamage(
            LivingEntity entity,
            DamageSource source,
            float baseDamage,
            float damageTaken,
            boolean blocked
    ) {
        if (blocked || damageTaken <= 0.0F) {
            return;
        }

        if (!(entity instanceof ServerPlayerEntity victim)) {
            return;
        }

        Entity attacker = source.getAttacker();

        if (!(attacker instanceof ServerPlayerEntity hitter)) {
            return;
        }

        if (hitter.getUuid().equals(victim.getUuid())) {
            return;
        }

        LAST_HIT.put(victim.getUuid(), System.currentTimeMillis());

        int seconds = 0;

        if (PerkRegistry.has(victim, FlightPerk.ID)) {
            seconds = Math.max(seconds, FlightPerk.lockSeconds(victim));
        }

        if (PerkRegistry.has(victim, TeleportPerk.ID)) {
            seconds = Math.max(seconds, TeleportPerk.lockSeconds(victim));
        }

        if (seconds <= 0) {
            return;
        }

        victim.sendMessage(
                Text.literal(
                        "PvP lock: unique perks off for " + seconds + "s."
                ).formatted(Formatting.RED),
                true
        );
    }

    public static boolean isLocked(
            ServerPlayerEntity player,
            int seconds
    ) {
        if (seconds <= 0) {
            return false;
        }

        Long last = LAST_HIT.get(player.getUuid());

        return last != null
                && System.currentTimeMillis() - last < seconds * 1000L;
    }

    /**
     * Whole seconds left in the window, rounded up, or 0.
     */
    public static int remaining(
            ServerPlayerEntity player,
            int seconds
    ) {
        Long last = LAST_HIT.get(player.getUuid());

        if (last == null || seconds <= 0) {
            return 0;
        }

        long left = seconds * 1000L
                - (System.currentTimeMillis() - last);

        return left <= 0L ? 0 : (int) Math.ceil(left / 1000.0D);
    }
}

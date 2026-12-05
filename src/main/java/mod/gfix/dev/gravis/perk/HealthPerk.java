package mod.gfix.dev.gravis.perk;

import mod.gfix.dev.gravis.Gravis;
import net.minecraft.entity.attribute.EntityAttributeInstance;
import net.minecraft.entity.attribute.EntityAttributeModifier;
import net.minecraft.entity.attribute.EntityAttributes;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.util.Identifier;

/**
 * A max-health bonus, so a "tank" reward is a number in the perk file
 * instead of a new class. The default is 40 (20 hearts); the value is the
 * player's {@code maxHealth} in half-hearts, the same unit the vanilla
 * attribute uses.
 *
 * <p>The modifier is persistent, so it survives a logout and a restart.
 * The tick removes it when the perk is gone, which also clamps the health
 * back down through the attribute's normal update.
 */
public final class HealthPerk {

    public static final String ID = "health";

    public static final double DEFAULT_MAX_HEALTH = 40.0;

    /** Vanilla max health, in half-hearts. */
    private static final double VANILLA_MAX_HEALTH = 20.0;

    private static final Identifier MODIFIER_ID =
            Identifier.of("gravis", "perk_health");

    private HealthPerk() {
    }

    public static void tick(ServerPlayerEntity player) {
        if (!Gravis.CONFIG.perksEnabled) {
            return;
        }

        EntityAttributeInstance health = player.getAttributeInstance(
                EntityAttributes.MAX_HEALTH
        );

        if (health == null) {
            return;
        }

        double bonus = 0.0;

        if (PerkRegistry.has(player, ID)) {
            double max = PerkRegistry.doubleSetting(
                    player,
                    ID,
                    "maxHealth",
                    DEFAULT_MAX_HEALTH
            );

            bonus = Math.max(0.0, max - VANILLA_MAX_HEALTH);
        }

        EntityAttributeModifier existing = health.getModifier(MODIFIER_ID);

        if (bonus <= 0.0) {
            if (existing != null) {
                health.removeModifier(MODIFIER_ID);
            }

            return;
        }

        if (existing != null
                && Math.abs(existing.value() - bonus) < 1.0E-6D) {
            return;
        }

        if (existing != null) {
            health.removeModifier(MODIFIER_ID);
        }

        health.addPersistentModifier(new EntityAttributeModifier(
                MODIFIER_ID,
                bonus,
                EntityAttributeModifier.Operation.ADD_VALUE
        ));
    }
}

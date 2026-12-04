package mod.gfix.dev.gravis.world.wasteland;

import mod.gfix.dev.gravis.Gravis;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.minecraft.block.Blocks;
import net.minecraft.enchantment.Enchantment;
import net.minecraft.item.ItemStack;
import net.minecraft.registry.Registries;
import net.minecraft.registry.RegistryKey;
import net.minecraft.registry.RegistryKeys;
import net.minecraft.registry.tag.EnchantmentTags;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.BlockPos;

/**
 * Checks the parts of the wasteland that do not need a client: the
 * dimension loaded, the totem item and its curse are in the registries,
 * the item builder produces a cursed stack, and the ground scan lands in
 * the expected band.
 *
 * <p>Off by default, enabled with {@code GRAVIS_WASTELAND_SELFTEST=1},
 * so a build can be checked on a machine that has no second account.
 */
public final class WastelandSelfTest {

    private WastelandSelfTest() {
    }

    public static void run() {
        ServerLifecycleEvents.SERVER_STARTED.register(server -> {
            ServerWorld world = server.getWorld(Wasteland.KEY);

            check("dimension loaded", world != null);

            check("totem item registered", Registries.ITEM.get(
                    Identifier.of("gravis", "totem_of_wasteland")
            ) == WastelandTotem.TOTEM);

            RegistryKey<Enchantment> curse = RegistryKey.of(
                    RegistryKeys.ENCHANTMENT,
                    Identifier.of("gravis", "curse_of_wasteland")
            );

            check("curse enchantment registered", server
                    .getRegistryManager()
                    .getOrThrow(RegistryKeys.ENCHANTMENT)
                    .getOptionalValue(curse)
                    .isPresent());

            var enchantments = server.getRegistryManager()
                    .getOrThrow(RegistryKeys.ENCHANTMENT);
            Enchantment curseValue = enchantments
                    .getOptionalValue(curse)
                    .orElse(null);

            check("curse is in the curse tag", curseValue != null
                    && enchantments.getEntry(curseValue)
                    .isIn(EnchantmentTags.CURSE));

            ItemStack totem = WastelandTotem.create(server);
            check("totem stack built", !totem.isEmpty());
            check("totem carries the curse",
                    !totem.getEnchantments().isEmpty());

            if (world != null) {
                double y = Wasteland.terrainY(world, 0, 0);
                check("surface in band", y > -170.0D && y < -130.0D);
                check("surface under the roof", y < Wasteland.TOP_Y);

                check("bedrock roof at the top", world.getBlockState(
                        new BlockPos(0, Wasteland.TOP_Y, 0)
                ).isOf(Blocks.BEDROCK));

                check("air gap under the roof", world.getBlockState(
                        new BlockPos(0, -60, 0)
                ).isAir() && world.getBlockState(
                        new BlockPos(0, -120, 0)
                ).isAir());

                check("wasteland biome at the surface", world.getBiome(
                        new BlockPos(0, (int) y - 1, 0)
                ).getKey().map(key -> key.getValue().equals(
                        Identifier.of("gravis", "wasteland")
                )).orElse(false));
            }
        });
    }

    private static void check(String name, boolean condition) {
        if (condition) {
            Gravis.LOGGER.info("selftest wasteland {}: ok", name);
        } else {
            Gravis.LOGGER.error("selftest wasteland {}: FAILED", name);
        }
    }
}

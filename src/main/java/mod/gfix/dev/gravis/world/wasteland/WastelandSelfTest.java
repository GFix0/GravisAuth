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
 * Overworld generated with the deeper height, the totem item and its
 * curse are in the registries, the item builder produces a cursed stack,
 * and the ground scan lands in the expected band with the wasteland biome
 * under the floor.
 *
 * <p>Off by default, enabled with {@code GRAVIS_WASTELAND_SELFTEST=1},
 * so a build can be checked on a machine that has no second account.
 */
public final class WastelandSelfTest {

    private WastelandSelfTest() {
    }

    public static void run() {
        ServerLifecycleEvents.SERVER_STARTED.register(server -> {
            ServerWorld world = server.getOverworld();

            check("overworld loaded", world != null);

            if (world != null) {
                check("overworld floor at y=-320",
                        world.getBottomY() == -320);
                check("overworld height 704",
                        world.getHeight() == 704);
            }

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
                check("surface in band",
                        y > Wasteland.SURFACE_MIN_Y
                                && y < Wasteland.SURFACE_MAX_Y);
                check("surface under the roof", y < Wasteland.ROOF_Y);

                check("bedrock floor at y=-64", world.getBlockState(
                        new BlockPos(0, Wasteland.ROOF_Y, 0)
                ).isOf(Blocks.BEDROCK));

                check("gap is air from -70 to -140",
                        world.getBlockState(new BlockPos(0, -70, 0)).isAir()
                                && world.getBlockState(
                                        new BlockPos(0, -100, 0)).isAir()
                                && world.getBlockState(
                                        new BlockPos(0, -140, 0)).isAir());

                Identifier surfaceBiome = world.getBiome(
                        new BlockPos(0, (int) y - 1, 0)
                ).getKey().map(key -> key.getValue()).orElse(null);

                check("wasteland biome at the surface ("
                                + surfaceBiome + ")",
                        Identifier.of("gravis", "wasteland")
                                .equals(surfaceBiome));

                check("overworld biome above the floor", world.getBiome(
                        new BlockPos(0, 100, 0)
                ).getKey().map(key -> !key.getValue().equals(
                        Identifier.of("gravis", "wasteland")
                )).orElse(false));
            }

            if (!Gravis.CONFIG.wastelandEnabled) {
                Gravis.LOGGER.warn(
                        "selftest wasteland: disabled in the config"
                );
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

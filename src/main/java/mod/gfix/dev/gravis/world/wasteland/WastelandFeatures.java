package mod.gfix.dev.gravis.world.wasteland;

import com.mojang.serialization.Codec;
import net.minecraft.block.Block;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.registry.Registries;
import net.minecraft.registry.Registry;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.random.Random;
import net.minecraft.world.StructureWorldAccess;
import net.minecraft.world.gen.feature.DefaultFeatureConfig;
import net.minecraft.world.gen.feature.Feature;
import net.minecraft.world.gen.feature.util.FeatureContext;

/**
 * Giant pale-oak spikes, the one piece of the Wasteland that JSON cannot
 * express: vanilla has no "tapered log column" feature.
 *
 * <p>The Wasteland is the bottom of the Overworld now, so the feature
 * cannot use the world heightmap: that points at the Overworld surface
 * some two hundred blocks above. It walks down from under the bedrock
 * floor until it finds the first solid block of the deep terrain, and
 * grows the spike up from there.
 *
 * <p>Everything is written inside the chunk being generated. A feature
 * that reached into a neighbour would be silently dropped by the chunk
 * region.
 */
public final class WastelandFeatures {

    public static final Feature<DefaultFeatureConfig> SPIKES =
            new Spikes();

    private WastelandFeatures() {
    }

    public static void initialize() {
        Registry.register(
                Registries.FEATURE,
                Identifier.of("gravis", "wasteland_spikes"),
                SPIKES
        );
    }

    /**
     * A cluster of tall, medium and short pale-oak spikes growing out of
     * the mud.
     */
    private static final class Spikes extends Feature<DefaultFeatureConfig> {

        private Spikes() {
            super(DefaultFeatureConfig.CODEC);
        }

        @Override
        public boolean generate(FeatureContext<DefaultFeatureConfig> context) {
            StructureWorldAccess world = context.getWorld();
            Random random = context.getRandom();
            BlockPos origin = context.getOrigin();

            int roll = random.nextInt(100);
            int height;
            double radius;
            int satellites;

            if (roll < 25) {
                /* Tall: the skyline of the wasteland. */
                height = 22 + random.nextInt(11);
                radius = 1.9 + random.nextDouble() * 0.9;
                satellites = 1 + random.nextInt(3);
            } else if (roll < 65) {
                /* Medium: the bulk of the dead forest. */
                height = 12 + random.nextInt(9);
                radius = 1.3 + random.nextDouble() * 0.7;
                satellites = 1 + random.nextInt(2);
            } else {
                /* Short: broken stumps and splinters. */
                height = 6 + random.nextInt(7);
                radius = 0.8 + random.nextDouble() * 0.6;
                satellites = random.nextInt(2);
            }

            if (!spike(world, random, origin.getX(), origin.getZ(),
                    height, radius)) {
                return false;
            }

            for (int i = 0; i < satellites; i++) {
                int dx = random.nextInt(9) - 4;
                int dz = random.nextInt(9) - 4;

                if (dx == 0 && dz == 0) {
                    continue;
                }

                spike(
                        world,
                        random,
                        origin.getX() + dx,
                        origin.getZ() + dz,
                        Math.max(5, height / 2 + random.nextInt(6)),
                        Math.max(0.6, radius * 0.6 + random.nextDouble() * 0.4)
                );
            }

            return true;
        }

        private boolean spike(
                StructureWorldAccess world,
                Random random,
                int x,
                int z,
                int height,
                double radius
        ) {
            int surface = surface(world, x, z);

            if (surface <= world.getBottomY() + 16) {
                return false;
            }

            /*
             * Keep a little air between the spike and the bedrock floor
             * above: a spike that poked through it would be a free way
             * out of the Wasteland.
             */
            height = Math.min(
                    height,
                    Wasteland.ROOF_Y - 8 - surface
            );

            if (height < 4) {
                return false;
            }

            for (int step = 0; step < height; step++) {
                double t = (double) step / (double) height;
                double current = radius * Math.pow(1.0 - t, 0.8);

                if (current < 0.5) {
                    put(world, random, x, surface + step, z);
                    continue;
                }

                int reach = (int) Math.ceil(current);

                for (int dx = -reach; dx <= reach; dx++) {
                    for (int dz = -reach; dz <= reach; dz++) {
                        if (dx * dx + dz * dz > current * current + 0.35) {
                            continue;
                        }

                        put(world, random, x + dx, surface + step, z + dz);
                    }
                }
            }

            return true;
        }

        /**
         * The first air block above the deep terrain, found by walking
         * down from the rock under the Overworld floor. Pale-oak trunks
         * already standing in the column are skipped, so a satellite
         * spike does not stack on the top of its neighbour.
         */
        private int surface(StructureWorldAccess world, int x, int z) {
            for (int y = Wasteland.ROOF_Y - 2; y > world.getBottomY(); y--) {
                BlockState state = world.getBlockState(new BlockPos(x, y, z));

                if (state.isAir()) {
                    continue;
                }

                if (state.isOf(Blocks.PALE_OAK_LOG)
                        || state.isOf(Blocks.STRIPPED_PALE_OAK_LOG)
                        || state.isOf(Blocks.PALE_OAK_LEAVES)) {
                    continue;
                }

                return y + 1;
            }

            return world.getBottomY() + 1;
        }

        private void put(
                StructureWorldAccess world,
                Random random,
                int x,
                int y,
                int z
        ) {
            BlockPos pos = new BlockPos(x, y, z);

            if (y <= world.getBottomY() || y > world.getTopYInclusive()) {
                return;
            }

            if (!world.isValidForSetBlock(pos) || !world.isAir(pos)) {
                return;
            }

            BlockState state = random.nextFloat() < 0.3F
                    ? Blocks.STRIPPED_PALE_OAK_LOG.getDefaultState()
                    : Blocks.PALE_OAK_LOG.getDefaultState();

            world.setBlockState(pos, state, Block.NOTIFY_ALL);
        }
    }
}

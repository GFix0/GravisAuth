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
import net.minecraft.world.Heightmap;
import net.minecraft.world.StructureWorldAccess;
import net.minecraft.world.gen.feature.DefaultFeatureConfig;
import net.minecraft.world.gen.feature.Feature;
import net.minecraft.world.gen.feature.util.FeatureContext;

/**
 * The two worldgen pieces the datapack cannot express: giant wooden
 * spikes and the bedrock roof.
 *
 * <p>Everything else about the wasteland (dimension type, noise
 * settings, biome, carvers, ores) is plain JSON under
 * {@code data/gravis/} and ships inside the jar, which Fabric loads as a
 * built-in datapack. Only these two need code, because vanilla has no
 * "tapered log column" or "fill the chunk ceiling" feature.
 *
 * <p>Both only ever write inside the chunk being generated. A feature
 * that reaches into a neighbour would be silently dropped by the chunk
 * region, and the result would be a roof with random holes.
 */
public final class WastelandFeatures {

    public static final Feature<DefaultFeatureConfig> SPIKES =
            new Spikes();

    public static final Feature<DefaultFeatureConfig> ROOF =
            new Roof();

    private WastelandFeatures() {
    }

    public static void initialize() {
        Registry.register(
                Registries.FEATURE,
                Identifier.of("gravis", "wasteland_spikes"),
                SPIKES
        );

        Registry.register(
                Registries.FEATURE,
                Identifier.of("gravis", "wasteland_roof"),
                ROOF
        );
    }

    /**
     * A cluster of tall, medium and short pale-oak spikes growing out of
     * the mud.
     *
     * <p>Placed at underground decoration, which runs after the surface
     * and the ores but before the roof, so the generated heightmap still
     * points at the ground rather than at the ceiling.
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
            int surface = world.getTopY(
                    Heightmap.Type.WORLD_SURFACE_WG,
                    x,
                    z
            );

            /*
             * Keep a little air between the spikes and both world edges;
             * a spike that pokes through the roof would be a free way out.
             */
            if (surface <= world.getBottomY() + 16
                    || surface >= world.getTopYInclusive() - 8) {
                return false;
            }

            height = Math.min(
                    height,
                    world.getTopYInclusive() - 8 - surface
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

    /**
     * The bedrock ceiling at the top of the world, one chunk at a time.
     *
     * <p>Sits directly under the Overworld floor: the wasteland ends at
     * y=-1 and the Overworld's own bedrock sits at y=-64, which is what
     * makes "fall through the Overworld void" land here. Nothing may
     * punch a hole in it; the way out is the owner's staircase or a
     * nether portal, not a gap in the roof.
     */
    private static final class Roof extends Feature<DefaultFeatureConfig> {

        private Roof() {
            super(DefaultFeatureConfig.CODEC);
        }

        @Override
        public boolean generate(FeatureContext<DefaultFeatureConfig> context) {
            StructureWorldAccess world = context.getWorld();
            Random random = context.getRandom();
            BlockPos origin = context.getOrigin();

            int top = world.getTopYInclusive();
            int startX = origin.getX() & ~15;
            int startZ = origin.getZ() & ~15;

            BlockState bedrock = Blocks.BEDROCK.getDefaultState();

            for (int x = startX; x < startX + 16; x++) {
                for (int z = startZ; z < startZ + 16; z++) {
                    BlockPos pos = new BlockPos(x, top, z);

                    world.setBlockState(pos, bedrock, Block.NOTIFY_ALL);

                    /*
                     * A ragged underside: every other column gets a
                     * second bedrock block so the roof does not look
                     * like a flat floor when seen from below.
                     */
                    if (random.nextBoolean()) {
                        BlockPos under = pos.down();

                        if (world.isAir(under)) {
                            world.setBlockState(
                                    under,
                                    bedrock,
                                    Block.NOTIFY_ALL
                            );
                        }
                    }
                }
            }

            return true;
        }
    }
}

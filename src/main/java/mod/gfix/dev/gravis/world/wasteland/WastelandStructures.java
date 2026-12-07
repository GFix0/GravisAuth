package mod.gfix.dev.gravis.world.wasteland;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import mod.gfix.dev.gravis.Gravis;
import mod.gfix.dev.gravis.config.GravisConfig;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.minecraft.block.Block;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.block.entity.BarrelBlockEntity;
import net.minecraft.block.entity.ChestBlockEntity;
import net.minecraft.component.DataComponentTypes;
import net.minecraft.component.type.LodestoneTrackerComponent;
import net.minecraft.inventory.LootableInventory;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.registry.RegistryKey;
import net.minecraft.registry.RegistryKeys;
import net.minecraft.registry.entry.RegistryEntry;
import net.minecraft.registry.tag.BiomeTags;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.structure.StructurePlacementData;
import net.minecraft.structure.StructureTemplate;
import net.minecraft.text.Text;
import net.minecraft.util.Formatting;
import net.minecraft.util.Identifier;
import net.minecraft.util.WorldSavePath;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.GlobalPos;
import net.minecraft.util.math.Vec3i;
import net.minecraft.world.Heightmap;
import net.minecraft.world.World;
import net.minecraft.world.biome.Biome;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * The player huts: one hand-built structure per owner, placed once per
 * world.
 *
 * <p>The owner's hut is the deep Wasteland one at fixed coordinates. The
 * other three are on the normal Overworld surface, roughly two and a
 * half thousand blocks from spawn and at separate bearings, far enough that
 * nobody stumbles on one. A surface coordinate is only a request: the
 * nearest dry land is found from the noise biome source before the chunk
 * is generated.
 *
 * <p>The template is a vanilla structure file in the server-only data mod
 * ({@code data/gravis/structure/wasteland_hut.nbt}). Its chests and
 * barrels are saved empty; this class assigns the loot tables after
 * placement, with a fresh seed each, so every container rolls on first
 * open instead of carrying baked items. The owner's hut gets one extra
 * amethyst shard in its gear chest; the shard is a real stack, so it sits
 * in the chest and the loot fills the remaining slots.
 *
 * <p>Every hut gets a hidden lodestone three blocks under its centre and
 * its owner gets a lodestone compass bound to it once per season. The
 * compass is not re-created if it is lost; the next world wipe is the
 * next season and hands out a fresh one.
 *
 * <p>Roles are assigned by container order, sorted by position: the first
 * chest gets the gear, the second the valuables, the third the food, every
 * other chest the supplies, and the first barrel the maces and breeze
 * rods. Re-saving the hut with more or fewer containers still works; the
 * extra chests simply get supplies.
 */
public final class WastelandStructures {

    private static final Gson GSON = new GsonBuilder()
            .setPrettyPrinting()
            .create();

    private static final String GEAR = "wasteland_hut_gear";
    private static final String VALUABLES = "wasteland_hut_valuables";
    private static final String FOOD = "wasteland_hut_food";
    private static final String SUPPLIES = "wasteland_hut_supplies";
    private static final String BARREL = "wasteland_hut_barrel";

    /** Two seconds after startup, so the world is fully loaded. */
    private static final int STARTUP_DELAY_TICKS = 40;

    /** How far a dry-land hunt may walk away from the requested spot. */
    private static final int LAND_SEARCH_RADIUS = 1536;
    private static final int LAND_SEARCH_STEP = 64;

    /** Owner name (lower case) to the placed or pending hut. */
    private static final Map<String, HutState> HUTS = new LinkedHashMap<>();

    private static Path file;

    private static int delay;

    private WastelandStructures() {
    }

    public static void initialize() {
        ServerLifecycleEvents.SERVER_STARTED.register(WastelandStructures::load);
        ServerTickEvents.END_SERVER_TICK.register(WastelandStructures::tick);
    }

    /* ---------------------------------------------------------------- */
    /* Placement                                                        */
    /* ---------------------------------------------------------------- */

    private static void load(MinecraftServer server) {
        file = server.getSavePath(WorldSavePath.ROOT)
                .resolve("gravis-structures.json");

        HUTS.clear();
        delay = 0;

        Data data = read();

        Set<String> owners = new HashSet<>();

        for (GravisConfig.Hut spec : huts()) {
            if (spec != null && spec.owner != null) {
                owners.add(key(spec.owner));
            }
        }

        if (data != null && data.huts != null) {
            for (HutState state : data.huts) {
                if (state != null && state.owner != null
                        && owners.contains(key(state.owner))) {
                    HUTS.put(key(state.owner), state);
                }
            }
        }

        /* Create a state for a hut the file does not know yet. */
        for (GravisConfig.Hut spec : huts()) {
            if (spec == null || spec.owner == null) {
                continue;
            }

            HutState state = stateFor(spec);
            state.owner = spec.owner;

            /*
             * Once a world has a hut, moving the request in the config
             * must not silently place a second one: the old hut, its
             * lodestone and whatever the players left in its chests would
             * still be there. The change takes effect in the next world;
             * delete this entry (or the whole file) to move one now.
             */
            if (state.placed && (state.specX != spec.x
                    || state.specZ != spec.z
                    || state.specWasteland != spec.wasteland
                    || state.specAmethyst != spec.amethyst)) {
                Gravis.LOGGER.warn(
                        "Wasteland hut: {} is already placed at {} {} {}; "
                                + "the config change takes effect in the "
                                + "next world (delete gravis-structures.json "
                                + "to re-place it now).",
                        spec.owner,
                        state.x,
                        state.y,
                        state.z
                );
            }
        }
    }

    private static void tick(MinecraftServer server) {
        if (!Gravis.CONFIG.wastelandHutEnabled) {
            return;
        }

        if (delay < STARTUP_DELAY_TICKS) {
            delay++;
            return;
        }

        /*
         * One hut per tick: placing one generates its chunk and, on the
         * surface, may walk the land hunt, which must not stack up in a
         * single tick.
         */
        for (GravisConfig.Hut spec : huts()) {
            if (spec == null || spec.owner == null) {
                continue;
            }

            HutState state = stateFor(spec);

            if (!state.placed) {
                place(server, spec, state);
                save();
                return;
            }
        }

        if (server.getTicks() % 20 == 0) {
            grantCompasses(server);
        }
    }

    private static void place(
            MinecraftServer server,
            GravisConfig.Hut spec,
            HutState state
    ) {
        ServerWorld world = server.getWorld(World.OVERWORLD);

        if (world == null) {
            return;
        }

        Identifier id = Identifier.tryParse(
                Gravis.CONFIG.wastelandHutStructure
        );

        if (id == null) {
            Gravis.LOGGER.warn(
                    "Wasteland hut: bad structure id '{}'",
                    Gravis.CONFIG.wastelandHutStructure
            );
            state.placed = true;
            return;
        }

        Optional<StructureTemplate> found = server
                .getStructureTemplateManager()
                .getTemplate(id);

        if (found.isEmpty()) {
            Gravis.LOGGER.warn(
                    "Wasteland hut: structure {} is not on the server's data pack",
                    id
            );
            state.placed = true;
            return;
        }

        StructureTemplate template = found.get();

        BlockPos origin = spec.wasteland
                ? deepOrigin(world, spec.x, spec.z)
                : surfaceOrigin(world, spec.x, spec.z);

        if (origin == null) {
            state.placed = true;
            return;
        }

        if (!spec.wasteland) {
            clearFootprint(world, template, origin);
        }

        StructurePlacementData placement = new StructurePlacementData()
                .setIgnoreEntities(false)
                .setUpdateNeighbors(false);

        boolean placed = template.place(
                world,
                origin,
                BlockPos.ORIGIN,
                placement,
                world.getRandom(),
                Block.NOTIFY_ALL
        );

        if (!placed) {
            Gravis.LOGGER.warn(
                    "Wasteland hut: could not place {} for {} at {} {} {}",
                    id,
                    spec.owner,
                    origin.getX(),
                    origin.getY(),
                    origin.getZ()
            );
            state.placed = true;
            return;
        }

        Vec3i size = template.getSize();
        BlockPos lodestone = origin.add(
                size.getX() / 2,
                -3,
                size.getZ() / 2
        );

        int lodestoneY = Math.max(
                world.getBottomY() + 1,
                Math.min(world.getTopYInclusive() - 1, lodestone.getY())
        );

        if (lodestoneY != lodestone.getY()) {
            lodestone = new BlockPos(
                    lodestone.getX(),
                    lodestoneY,
                    lodestone.getZ()
            );
        }

        /*
         * A real lodestone block, not only a bound compass: the vanilla
         * component re-checks the point-of-interest every tick and clears
         * a target that has no lodestone behind it. Placed under the
         * floor so it is out of the walking area and hard to break by
         * accident.
         */
        world.setBlockState(
                lodestone,
                Blocks.LODESTONE.getDefaultState(),
                Block.NOTIFY_ALL
        );

        stock(world, template, origin, spec.amethyst);

        state.placed = true;
        state.specX = spec.x;
        state.specZ = spec.z;
        state.specWasteland = spec.wasteland;
        state.specAmethyst = spec.amethyst;
        state.x = origin.getX();
        state.y = origin.getY();
        state.z = origin.getZ();
        state.lodestoneX = lodestone.getX();
        state.lodestoneY = lodestone.getY();
        state.lodestoneZ = lodestone.getZ();
        state.compassGiven = false;

        Gravis.LOGGER.info(
                "Wasteland hut: placed {} for {} at {} {} {} ({}x{}x{}), "
                        + "lodestone at {} {} {}",
                id,
                spec.owner,
                origin.getX(),
                origin.getY(),
                origin.getZ(),
                size.getX(),
                size.getY(),
                size.getZ(),
                lodestone.getX(),
                lodestone.getY(),
                lodestone.getZ()
        );
    }

    /** The deep Wasteland surface, the same height the owner spawns at. */
    private static BlockPos deepOrigin(ServerWorld world, int x, int z) {
        return new BlockPos(
                x,
                (int) Math.floor(Wasteland.terrainY(world, x, z)),
                z
        );
    }

    /**
     * The surface height at the nearest dry land. Biome sampling is cheap
     * and does not generate chunks, so the ocean hunt happens before the
     * one chunk that actually has to be built.
     */
    private static BlockPos surfaceOrigin(ServerWorld world, int x, int z) {
        BlockPos land = findLand(world, x, z);

        int foundX = land == null ? x : land.getX();
        int foundZ = land == null ? z : land.getZ();

        if (foundX != x || foundZ != z) {
            Gravis.LOGGER.info(
                    "Wasteland hut: {} {} is water; using dry land at {} {}",
                    x,
                    z,
                    foundX,
                    foundZ
            );
        }

        /*
         * The heightmap is only real once the chunk exists. The biome
         * hunt runs on the noise source and generates nothing, so this is
         * the one chunk the hut needs anyway.
         */
        world.getChunk(foundX >> 4, foundZ >> 4);

        int top = world.getTopY(
                Heightmap.Type.MOTION_BLOCKING_NO_LEAVES,
                foundX,
                foundZ
        );

        return new BlockPos(foundX, top, foundZ);
    }

    /**
     * Walks rings around the requested point and returns the first column
     * whose sea-level biome is neither ocean nor river.
     */
    private static BlockPos findLand(ServerWorld world, int startX, int startZ) {
        int sea = world.getSeaLevel();

        for (int radius = 0;
                radius <= LAND_SEARCH_RADIUS;
                radius += LAND_SEARCH_STEP) {
            int points = radius == 0
                    ? 1
                    : Math.max(8, (int) Math.round(
                            2.0D * Math.PI * radius / LAND_SEARCH_STEP
                    ));

            for (int i = 0; i < points; i++) {
                double angle = 2.0D * Math.PI * i / points;
                int x = startX + (int) Math.round(Math.cos(angle) * radius);
                int z = startZ + (int) Math.round(Math.sin(angle) * radius);

                RegistryEntry<Biome> biome = world.getGeneratorStoredBiome(
                        x >> 2,
                        sea >> 2,
                        z >> 2
                );

                if (biome != null
                        && !biome.isIn(BiomeTags.IS_OCEAN)
                        && !biome.isIn(BiomeTags.IS_RIVER)) {
                    return new BlockPos(x, 0, z);
                }
            }
        }

        return null;
    }

    /**
     * Clears the hut's box and grows a small dirt foundation where the
     * column is water or air, so a hut that lands on a coast does not
     * float half over the sea.
     */
    private static void clearFootprint(
            ServerWorld world,
            StructureTemplate template,
            BlockPos origin
    ) {
        Vec3i size = template.getSize();
        int margin = 2;
        BlockPos.Mutable pos = new BlockPos.Mutable();

        for (int dx = -margin; dx < size.getX() + margin; dx++) {
            for (int dz = -margin; dz < size.getZ() + margin; dz++) {
                int x = origin.getX() + dx;
                int z = origin.getZ() + dz;

                for (int dy = 0; dy < size.getY() + 8; dy++) {
                    pos.set(x, origin.getY() + dy, z);
                    world.setBlockState(
                            pos,
                            Blocks.AIR.getDefaultState(),
                            Block.NOTIFY_ALL
                    );
                }

                for (int dy = 1; dy <= 4; dy++) {
                    pos.set(x, origin.getY() - dy, z);
                    BlockState state = world.getBlockState(pos);

                    if (state.isAir() || !state.getFluidState().isEmpty()) {
                        world.setBlockState(
                                pos,
                                Blocks.DIRT.getDefaultState(),
                                Block.NOTIFY_ALL
                        );
                    }
                }
            }
        }
    }

    /* ---------------------------------------------------------------- */
    /* Loot                                                             */
    /* ---------------------------------------------------------------- */

    /**
     * Finds every chest and barrel in the placed box and gives it a loot
     * table. Order is sorted by x, then y, then z so the roles are stable.
     */
    private static void stock(
            ServerWorld world,
            StructureTemplate template,
            BlockPos origin,
            boolean amethyst
    ) {
        Vec3i size = template.getSize();

        List<BlockPos> chests = new ArrayList<>();
        List<BlockPos> barrels = new ArrayList<>();

        for (int dx = 0; dx < size.getX(); dx++) {
            for (int dy = 0; dy < size.getY(); dy++) {
                for (int dz = 0; dz < size.getZ(); dz++) {
                    BlockPos pos = origin.add(dx, dy, dz);

                    if (world.getBlockEntity(pos)
                            instanceof ChestBlockEntity) {
                        chests.add(pos);
                    } else if (world.getBlockEntity(pos)
                            instanceof BarrelBlockEntity) {
                        barrels.add(pos);
                    }
                }
            }
        }

        Comparator<BlockPos> order = Comparator
                .comparingInt(BlockPos::getX)
                .thenComparingInt(BlockPos::getY)
                .thenComparingInt(BlockPos::getZ);

        chests.sort(order);
        barrels.sort(order);

        stock(world, chests, 0, GEAR);

        if (amethyst && !chests.isEmpty()) {
            addAmethyst(world, chests.get(0));
        }

        stock(world, chests, 1, VALUABLES);
        stock(world, chests, 2, FOOD);

        for (int i = 3; i < chests.size(); i++) {
            stock(world, chests, i, SUPPLIES);
        }

        stock(world, barrels, 0, BARREL);
    }

    /**
     * Puts one amethyst shard into the first free slot of the gear chest.
     *
     * <p>{@code getStack}, {@code setStack}, {@code isEmpty} and
     * {@code removeStack} on a lootable container all call
     * {@code generateLoot} first. Checking the slot before rolling would
     * therefore materialise the gear and then fill every slot, leaving no
     * room for the shard. The roll is made explicit here and the shard
     * goes into a genuinely free slot.
     */
    private static void addAmethyst(ServerWorld world, BlockPos pos) {
        if (!(world.getBlockEntity(pos)
                instanceof LootableInventory lootable)) {
            return;
        }

        lootable.generateLoot(null);

        for (int slot = 0; slot < lootable.size(); slot++) {
            if (lootable.getStack(slot).isEmpty()) {
                lootable.setStack(
                        slot,
                        new ItemStack(Items.AMETHYST_SHARD)
                );
                return;
            }
        }

        Gravis.LOGGER.warn(
                "Wasteland hut: no free slot for the amethyst at {}",
                pos
        );
    }

    private static void stock(
            ServerWorld world,
            List<BlockPos> containers,
            int index,
            String table
    ) {
        if (index >= containers.size()) {
            return;
        }

        if (!(world.getBlockEntity(containers.get(index))
                instanceof LootableInventory lootable)) {
            return;
        }

        lootable.setLootTable(
                RegistryKey.of(
                        RegistryKeys.LOOT_TABLE,
                        Identifier.of("gravis", table)
                ),
                world.getRandom().nextLong()
        );
    }

    /* ---------------------------------------------------------------- */
    /* Compasses                                                        */
    /* ---------------------------------------------------------------- */

    private static void grantCompasses(MinecraftServer server) {
        for (ServerPlayerEntity player
                : server.getPlayerManager().getPlayerList()) {
            HutState state = hutFor(player);

            if (state == null || !state.placed) {
                continue;
            }

            if (state.compassGiven) {
                continue;
            }

            if (!hasCompass(player, state)) {
                ItemStack compass = compass(state);

                if (!player.getInventory().insertStack(compass)) {
                    player.dropItem(compass, false);
                }

                player.sendMessage(
                        Text.literal(
                                "A compass to " + state.owner
                                        + "'s hut settles in your pack."
                        ).formatted(Formatting.AQUA),
                        false
                );
            }

            state.compassGiven = true;
            save();
        }
    }

    /** The hut owned by this player, or {@code null}. */
    private static HutState hutFor(ServerPlayerEntity player) {
        String name = player.getGameProfile().name();

        if (name == null) {
            return null;
        }

        return HUTS.get(key(name));
    }

    private static boolean hasCompass(
            ServerPlayerEntity player,
            HutState state
    ) {
        GlobalPos target = target(state);

        for (int slot = 0; slot < player.getInventory().size(); slot++) {
            ItemStack stack = player.getInventory().getStack(slot);

            if (!stack.isOf(Items.COMPASS)) {
                continue;
            }

            LodestoneTrackerComponent tracker = stack.get(
                    DataComponentTypes.LODESTONE_TRACKER
            );

            if (tracker != null
                    && tracker.target().filter(target::equals).isPresent()) {
                return true;
            }
        }

        return false;
    }

    private static ItemStack compass(HutState state) {
        ItemStack stack = new ItemStack(Items.COMPASS);

        stack.set(
                DataComponentTypes.LODESTONE_TRACKER,
                new LodestoneTrackerComponent(
                        Optional.of(target(state)),
                        true
                )
        );

        stack.set(
                DataComponentTypes.CUSTOM_NAME,
                Text.literal("Compass to " + state.owner + "'s Hut")
                        .formatted(Formatting.AQUA)
        );

        return stack;
    }

    private static GlobalPos target(HutState state) {
        return GlobalPos.create(
                World.OVERWORLD,
                new BlockPos(
                        state.lodestoneX,
                        state.lodestoneY,
                        state.lodestoneZ
                )
        );
    }

    /* ---------------------------------------------------------------- */
    /* Storage                                                          */
    /* ---------------------------------------------------------------- */

    private static List<GravisConfig.Hut> huts() {
        List<GravisConfig.Hut> list = Gravis.CONFIG.wastelandHuts;

        return list == null ? List.of() : list;
    }

    private static HutState stateFor(GravisConfig.Hut spec) {
        String key = key(spec.owner);
        HutState state = HUTS.get(key);

        if (state == null) {
            state = new HutState();
            state.owner = spec.owner;
            HUTS.put(key, state);
        }

        return state;
    }

    private static String key(String owner) {
        return owner == null ? "" : owner.toLowerCase(Locale.ROOT);
    }

    private static Data read() {
        if (file == null || !Files.exists(file)) {
            return null;
        }

        try (Reader reader = Files.newBufferedReader(file)) {
            return GSON.fromJson(reader, Data.class);
        } catch (Exception exception) {
            Gravis.LOGGER.error(
                    "Could not read {}; the huts are placed again.",
                    file,
                    exception
            );
            return null;
        }
    }

    private static void save() {
        if (file == null) {
            return;
        }

        Data data = new Data();
        data.huts = new ArrayList<>(HUTS.values());

        try {
            Files.createDirectories(file.getParent());

            try (Writer writer = Files.newBufferedWriter(file)) {
                GSON.toJson(data, writer);
            }
        } catch (IOException exception) {
            Gravis.LOGGER.error("Could not save {}", file, exception);
        }
    }

    private static final class Data {
        List<HutState> huts;
    }

    private static final class HutState {
        String owner;
        boolean placed;

        int specX;
        int specZ;
        boolean specWasteland;
        boolean specAmethyst;

        int x;
        int y;
        int z;

        int lodestoneX;
        int lodestoneY;
        int lodestoneZ;

        boolean compassGiven;
    }
}

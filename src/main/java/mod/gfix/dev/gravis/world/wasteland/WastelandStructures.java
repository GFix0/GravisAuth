package mod.gfix.dev.gravis.world.wasteland;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import mod.gfix.dev.gravis.Gravis;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.minecraft.block.entity.BarrelBlockEntity;
import net.minecraft.block.entity.ChestBlockEntity;
import net.minecraft.inventory.LootableInventory;
import net.minecraft.loot.LootTable;
import net.minecraft.registry.RegistryKey;
import net.minecraft.registry.RegistryKeys;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.structure.StructurePlacementData;
import net.minecraft.structure.StructureTemplate;
import net.minecraft.util.Identifier;
import net.minecraft.util.WorldSavePath;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Vec3i;
import net.minecraft.world.World;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

/**
 * The Wasteland hut: one hand-built structure placed at fixed coordinates,
 * once per world.
 *
 * <p>The template is a vanilla structure file in the server-only data mod
 * ({@code data/gravis/structure/wasteland_hut.nbt}). Its chests and
 * barrels are saved empty; this class assigns the loot tables after
 * placement, with a fresh seed each, so every container rolls on first
 * open instead of carrying baked items.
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

    private static Path file;

    private static boolean hutPlaced;

    private static int delay;

    private WastelandStructures() {
    }

    public static void initialize() {
        ServerLifecycleEvents.SERVER_STARTED.register(WastelandStructures::load);
        ServerTickEvents.END_SERVER_TICK.register(WastelandStructures::tick);
    }

    private static void load(MinecraftServer server) {
        file = server.getSavePath(WorldSavePath.ROOT)
                .resolve("gravis-structures.json");

        hutPlaced = false;
        delay = 0;

        if (!Files.exists(file)) {
            return;
        }

        try (Reader reader = Files.newBufferedReader(file)) {
            Data data = GSON.fromJson(reader, Data.class);

            if (data != null) {
                hutPlaced = data.hutPlaced;
            }
        } catch (Exception exception) {
            Gravis.LOGGER.error(
                    "Could not read {}; the hut is placed again.",
                    file,
                    exception
            );
        }
    }

    private static void tick(MinecraftServer server) {
        if (hutPlaced || !Gravis.CONFIG.wastelandHutEnabled) {
            return;
        }

        /* Two seconds after startup, so the world is fully loaded. */
        if (++delay < 40) {
            return;
        }

        place(server);
    }

    private static void place(MinecraftServer server) {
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
            finish();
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
            finish();
            return;
        }

        StructureTemplate template = found.get();

        int x = Gravis.CONFIG.wastelandHutX;
        int z = Gravis.CONFIG.wastelandHutZ;
        int y = (int) Math.floor(Wasteland.terrainY(world, x, z));
        BlockPos origin = new BlockPos(x, y, z);

        StructurePlacementData placement = new StructurePlacementData()
                .setIgnoreEntities(false)
                .setUpdateNeighbors(false);

        boolean placed = template.place(
                world,
                origin,
                BlockPos.ORIGIN,
                placement,
                world.getRandom(),
                net.minecraft.block.Block.NOTIFY_ALL
        );

        if (!placed) {
            Gravis.LOGGER.warn(
                    "Wasteland hut: could not place {} at {} {} {}",
                    id,
                    x,
                    y,
                    z
            );
            finish();
            return;
        }

        stock(world, template, origin);

        Vec3i size = template.getSize();

        Gravis.LOGGER.info(
                "Wasteland hut: placed {} at {} {} {} ({}x{}x{})",
                id,
                x,
                y,
                z,
                size.getX(),
                size.getY(),
                size.getZ()
        );

        finish();
    }

    /**
     * Finds every chest and barrel in the placed box and gives it a loot
     * table. Order is sorted by x, then y, then z so the roles are stable.
     */
    private static void stock(
            ServerWorld world,
            StructureTemplate template,
            BlockPos origin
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
        stock(world, chests, 1, VALUABLES);
        stock(world, chests, 2, FOOD);

        for (int i = 3; i < chests.size(); i++) {
            stock(world, chests, i, SUPPLIES);
        }

        stock(world, barrels, 0, BARREL);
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

    private static void finish() {
        hutPlaced = true;
        delay = 0;
        save();
    }

    private static void save() {
        if (file == null) {
            return;
        }

        Data data = new Data();
        data.hutPlaced = hutPlaced;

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
        boolean hutPlaced;
    }
}

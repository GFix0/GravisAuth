package mod.gfix.dev.gravis.world.wasteland;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.mojang.brigadier.context.CommandContext;
import mod.gfix.dev.gravis.Gravis;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.event.player.UseItemCallback;
import net.minecraft.block.Blocks;
import net.minecraft.block.entity.ChestBlockEntity;
import net.minecraft.component.DataComponentTypes;
import net.minecraft.component.type.NbtComponent;
import net.minecraft.entity.effect.StatusEffectInstance;
import net.minecraft.entity.effect.StatusEffects;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.inventory.Inventory;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.command.CommandManager;
import net.minecraft.server.command.ServerCommandSource;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.sound.SoundCategory;
import net.minecraft.sound.SoundEvents;
import net.minecraft.text.Text;
import net.minecraft.util.ActionResult;
import net.minecraft.util.Formatting;
import net.minecraft.util.Hand;
import net.minecraft.util.WorldSavePath;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * Loot caches in the Wasteland: the reason to climb down.
 *
 * <p>A few small ruins with a chest are placed at random on the deep
 * surface, one per interval (a week by default), and the previous set is
 * removed first so the world does not fill up with old chests. The loot is
 * a fixed pool: diamonds, netherite scrap, golden apples, experience
 * bottles, and the occasional <b>Ascender</b> — a firework-labelled item
 * that lifts the player up and lets them glide back to the Overworld
 * instead of digging a staircase.
 *
 * <p>Positions and the next refresh time are stored in
 * {@code gravis-caches.json} in the world root, so a restart does not
 * reset the timer. {@code /caches} shows the state, {@code /caches refresh}
 * forces one for the owner or the console (used by tests).
 */
public final class WastelandCaches {

    private static final String ASCENDER_KEY = "gravis_ascender";

    private static final Gson GSON = new GsonBuilder()
            .setPrettyPrinting()
            .create();

    /** Where the current caches are, so the next refresh can clear them. */
    private static final List<Cache> CACHES = new ArrayList<>();

    private static long nextRefresh;

    /** Last time a deferred refresh was logged, so the log stays quiet. */
    private static long lastDeferLog;

    private static int counter;

    private static Path file;

    private WastelandCaches() {
    }

    public static void initialize() {
        CommandRegistrationCallback.EVENT.register(
                (dispatcher, registryAccess, environment) ->
                        dispatcher.register(
                                CommandManager.literal("caches")
                                        .executes(WastelandCaches::status)
                                        .then(CommandManager.literal("refresh")
                                                .executes(WastelandCaches::force))
                        )
        );

        UseItemCallback.EVENT.register(WastelandCaches::useAscender);

        ServerTickEvents.END_SERVER_TICK.register(WastelandCaches::tick);
        ServerLifecycleEvents.SERVER_STARTED.register(WastelandCaches::load);
        ServerLifecycleEvents.SERVER_STOPPING.register(server -> save());
    }

    /* ---------------------------------------------------------------- */
    /* The cycle                                                        */
    /* ---------------------------------------------------------------- */

    private static void tick(MinecraftServer server) {
        if (!Gravis.CONFIG.wastelandCachesEnabled) {
            return;
        }

        /* Ten seconds is plenty for a weekly timer and costs nothing. */
        if (++counter < 200) {
            return;
        }

        counter = 0;

        long now = System.currentTimeMillis();

        if (now < nextRefresh) {
            return;
        }

        /*
         * Each site generates a fresh 960-block-high chunk on the server
         * thread, which is a multi-second hitch on this host. The weekly
         * refresh waits for an empty server; after a day overdue with
         * players online it runs anyway rather than never.
         */
        if (server.getPlayerManager().getCurrentPlayerCount() > 0) {
            long overdue = nextRefresh == 0L ? 0L : now - nextRefresh;

            if (overdue < 24L * 60L * 60L * 1000L) {
                if (now - lastDeferLog > 600_000L) {
                    lastDeferLog = now;
                    Gravis.LOGGER.info(
                            "Wasteland caches: refresh due, waiting for an empty server"
                    );
                }

                return;
            }

            Gravis.LOGGER.warn(
                    "Wasteland caches: refresh is a day overdue, running with players online"
            );
        }

        ServerWorld world = server.getWorld(World.OVERWORLD);

        if (world == null) {
            return;
        }

        refresh(world);
        save();
    }

    private static int force(CommandContext<ServerCommandSource> context) {
        ServerPlayerEntity player = context.getSource().getPlayer();

        if (player != null && !Wasteland.isOwner(player)) {
            context.getSource().sendError(Text.literal("Owner only."));
            return 0;
        }

        MinecraftServer server = context.getSource().getServer();
        ServerWorld world = server.getWorld(World.OVERWORLD);

        if (world == null) {
            context.getSource().sendError(Text.literal("No Overworld."));
            return 0;
        }

        int placed = refresh(world);
        save();

        context.getSource().sendFeedback(
                () -> Text.literal("Caches refreshed: " + placed),
                false
        );

        return placed;
    }

    private static int status(CommandContext<ServerCommandSource> context) {
        long wait = Math.max(0L, nextRefresh - System.currentTimeMillis());

        context.getSource().sendFeedback(
                () -> Text.literal(
                        "Caches: " + CACHES.size() + " active; next refresh in "
                                + WastelandCaches.duration(wait)
                ),
                false
        );

        return CACHES.size();
    }

    /* ---------------------------------------------------------------- */
    /* Placing and clearing                                             */
    /* ---------------------------------------------------------------- */

    private static int refresh(ServerWorld world) {
        clear(world);

        int count = Math.max(1, Gravis.CONFIG.wastelandCacheCount);
        int radius = Math.max(200, Gravis.CONFIG.wastelandCacheRadius);
        Random random = new Random();
        StringBuilder placed = new StringBuilder();

        for (int attempt = 0;
                attempt < count * 10 && CACHES.size() < count;
                attempt++) {
            int x = random.nextInt(radius * 2 + 1) - radius;
            int z = random.nextInt(radius * 2 + 1) - radius;
            int y = (int) Math.floor(Wasteland.terrainY(world, x, z));

            /*
             * Stay well under the Overworld floor and above the bottom of
             * the world; terrainY already skips the gap and the spikes.
             */
            if (y > Wasteland.ROOF_Y - 40
                    || y < world.getBottomY() + 20) {
                continue;
            }

            build(world, new BlockPos(x, y, z), random);
            placed.append(placed.length() == 0 ? "" : ", ")
                    .append(x).append(' ').append(y).append(' ').append(z);
        }

        int hours = Math.max(1, Gravis.CONFIG.wastelandCacheIntervalHours);
        nextRefresh = System.currentTimeMillis()
                + hours * 60L * 60L * 1000L;

        Gravis.LOGGER.info(
                "Wasteland caches: {} at [{}], next in {}h",
                CACHES.size(),
                placed,
                hours
        );

        return CACHES.size();
    }

    private static void clear(ServerWorld world) {
        for (Cache cache : CACHES) {
            for (int dy = -1; dy <= 3; dy++) {
                for (int dx = -1; dx <= 1; dx++) {
                    for (int dz = -1; dz <= 1; dz++) {
                        world.setBlockState(
                                new BlockPos(
                                        cache.x + dx,
                                        cache.y + dy,
                                        cache.z + dz
                                ),
                                Blocks.AIR.getDefaultState(),
                                net.minecraft.block.Block.NOTIFY_ALL
                        );
                    }
                }
            }
        }

        CACHES.clear();
    }

    private static void build(
            ServerWorld world,
            BlockPos center,
            Random random
    ) {
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                world.setBlockState(
                        center.add(dx, -1, dz),
                        Blocks.DEEPSLATE_TILES.getDefaultState(),
                        net.minecraft.block.Block.NOTIFY_ALL
                );
            }
        }

        world.setBlockState(
                center.add(-1, 0, -1),
                Blocks.PALE_OAK_LOG.getDefaultState(),
                net.minecraft.block.Block.NOTIFY_ALL
        );
        world.setBlockState(
                center.add(-1, 1, -1),
                Blocks.PALE_OAK_LOG.getDefaultState(),
                net.minecraft.block.Block.NOTIFY_ALL
        );
        world.setBlockState(
                center.add(1, 0, 1),
                Blocks.PALE_OAK_LOG.getDefaultState(),
                net.minecraft.block.Block.NOTIFY_ALL
        );

        world.setBlockState(
                center,
                Blocks.CHEST.getDefaultState(),
                net.minecraft.block.Block.NOTIFY_ALL
        );

        if (world.getBlockEntity(center) instanceof ChestBlockEntity chest) {
            fill(chest, random);
        }

        CACHES.add(new Cache(center.getX(), center.getY(), center.getZ()));
    }

    private static void fill(Inventory chest, Random random) {
        int slot = 0;

        slot = add(chest, slot, stack(Items.DIAMOND, 1, 3, random));
        slot = add(chest, slot, stack(Items.NETHERITE_SCRAP, 1, 2, random));
        slot = add(chest, slot, stack(Items.GOLDEN_APPLE, 1, 3, random));

        if (random.nextInt(6) == 0) {
            slot = add(chest, slot, new ItemStack(Items.ENCHANTED_GOLDEN_APPLE));
        }

        slot = add(chest, slot, stack(Items.EXPERIENCE_BOTTLE, 4, 12, random));
        slot = add(chest, slot, stack(Items.EMERALD, 2, 6, random));
        slot = add(chest, slot, stack(Items.IRON_INGOT, 4, 10, random));

        if (random.nextInt(4) == 0) {
            slot = add(chest, slot, stack(Items.ANCIENT_DEBRIS, 1, 2, random));
        }

        add(chest, slot, ascender(random.nextInt(2) + 1));
    }

    private static int add(Inventory chest, int slot, ItemStack stack) {
        if (slot < chest.size()) {
            chest.setStack(slot, stack);
            return slot + 1;
        }

        return slot;
    }

    private static ItemStack stack(
            net.minecraft.item.Item item,
            int min,
            int max,
            Random random
    ) {
        int count = min + random.nextInt(max - min + 1);

        return new ItemStack(item, count);
    }

    /* ---------------------------------------------------------------- */
    /* The Ascender                                                     */
    /* ---------------------------------------------------------------- */

    private static ItemStack ascender(int count) {
        ItemStack rocket = new ItemStack(Items.FIREWORK_ROCKET, count);

        rocket.set(
                DataComponentTypes.CUSTOM_NAME,
                Text.literal("Ascender")
                        .styled(style -> style.withItalic(false))
                        .formatted(Formatting.AQUA)
        );

        NbtCompound data = new NbtCompound();
        data.putBoolean(ASCENDER_KEY, true);
        rocket.set(DataComponentTypes.CUSTOM_DATA, NbtComponent.of(data));

        return rocket;
    }

    private static boolean isAscender(ItemStack stack) {
        if (stack.isEmpty() || !stack.isOf(Items.FIREWORK_ROCKET)) {
            return false;
        }

        NbtComponent component = stack.get(DataComponentTypes.CUSTOM_DATA);

        return component != null
                && component.copyNbt().getBoolean(ASCENDER_KEY).orElse(false);
    }

    private static ActionResult useAscender(
            PlayerEntity player,
            World world,
            Hand hand
    ) {
        ItemStack stack = player.getStackInHand(hand);

        if (!isAscender(stack)) {
            return ActionResult.PASS;
        }

        if (!(world instanceof ServerWorld serverWorld)
                || !(player instanceof ServerPlayerEntity serverPlayer)) {
            /* SUCCESS makes Fabric send the interaction packet. */
            return ActionResult.SUCCESS;
        }

        serverPlayer.addStatusEffect(new StatusEffectInstance(
                StatusEffects.LEVITATION,
                200,
                2,
                false,
                true,
                true
        ));
        serverPlayer.addStatusEffect(new StatusEffectInstance(
                StatusEffects.SLOW_FALLING,
                600,
                0,
                false,
                true,
                true
        ));

        serverWorld.playSound(
                null,
                serverPlayer.getBlockPos(),
                SoundEvents.ENTITY_FIREWORK_ROCKET_LAUNCH,
                SoundCategory.PLAYERS,
                1.0F,
                1.2F
        );

        stack.decrement(1);

        serverPlayer.sendMessage(
                Text.literal("Ascender: hold on."),
                true
        );

        return ActionResult.SUCCESS;
    }

    /* ---------------------------------------------------------------- */
    /* Storage                                                          */
    /* ---------------------------------------------------------------- */

    private static void load(MinecraftServer server) {
        file = server.getSavePath(WorldSavePath.ROOT)
                .resolve("gravis-caches.json");

        CACHES.clear();
        nextRefresh = 0L;

        if (!Files.exists(file)) {
            return;
        }

        try (Reader reader = Files.newBufferedReader(file)) {
            Data data = GSON.fromJson(reader, Data.class);

            if (data != null) {
                nextRefresh = data.nextRefresh;

                if (data.caches != null) {
                    CACHES.addAll(data.caches);
                }
            }
        } catch (Exception exception) {
            Gravis.LOGGER.error(
                    "Could not read {}; the cache timer starts over.",
                    file,
                    exception
            );
        }
    }

    private static void save() {
        if (file == null) {
            return;
        }

        Data data = new Data();
        data.nextRefresh = nextRefresh;
        data.caches = new ArrayList<>(CACHES);

        try {
            Files.createDirectories(file.getParent());

            try (Writer writer = Files.newBufferedWriter(file)) {
                GSON.toJson(data, writer);
            }
        } catch (IOException exception) {
            Gravis.LOGGER.error("Could not save {}", file, exception);
        }
    }

    private static String duration(long millis) {
        long seconds = Math.max(0L, millis / 1000L);
        long days = seconds / 86400L;
        long hours = (seconds % 86400L) / 3600L;
        long minutes = (seconds % 3600L) / 60L;

        if (days > 0L) {
            return days + "d " + hours + "h";
        }

        if (hours > 0L) {
            return hours + "h " + minutes + "m";
        }

        return Math.max(1L, minutes) + "m";
    }

    private static final class Data {
        long nextRefresh;
        List<Cache> caches = new ArrayList<>();
    }

    private static final class Cache {
        int x;
        int y;
        int z;

        Cache() {
        }

        Cache(int x, int y, int z) {
            this.x = x;
            this.y = y;
            this.z = z;
        }
    }
}

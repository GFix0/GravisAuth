package mod.gfix.dev.gravis.world.wasteland;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.context.CommandContext;
import mod.gfix.dev.gravis.Gravis;
import mod.gfix.dev.gravis.compat.LuckPermsCompat;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.entity.event.v1.ServerEntityWorldChangeEvents;
import net.fabricmc.fabric.api.entity.event.v1.ServerPlayerEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.event.player.PlayerBlockBreakEvents;
import net.fabricmc.fabric.api.event.player.UseBlockCallback;
import net.fabricmc.fabric.api.event.player.UseItemCallback;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.block.entity.BlockEntity;
import net.minecraft.entity.attribute.EntityAttributeInstance;
import net.minecraft.entity.attribute.EntityAttributeModifier;
import net.minecraft.entity.attribute.EntityAttributes;
import net.minecraft.entity.effect.StatusEffectInstance;
import net.minecraft.entity.effect.StatusEffects;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.item.BlockItem;
import net.minecraft.item.BucketItem;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.registry.Registry;
import net.minecraft.registry.RegistryKey;
import net.minecraft.registry.RegistryKeys;
import net.minecraft.registry.entry.RegistryEntry;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.command.CommandManager;
import net.minecraft.server.command.ServerCommandSource;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.text.Text;
import net.minecraft.util.ActionResult;
import net.minecraft.util.Formatting;
import net.minecraft.util.Hand;
import net.minecraft.util.Identifier;
import net.minecraft.util.WorldSavePath;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.GameMode;
import net.minecraft.world.World;
import net.minecraft.world.WorldProperties;
import net.minecraft.world.biome.Biome;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The Wasteland: the bottom of the Overworld.
 *
 * <p>There is no second dimension. The Overworld is generated from
 * y=-320 up instead of from y=-64, the vanilla terrain above the old
 * floor is untouched, the space from the old floor down to the terrain
 * is left empty, and the Wasteland fills everything below it. Falling
 * through a hole in the Overworld bedrock is therefore a plain fall into
 * the bottom of the same world: no teleport, no loading screen and no
 * dimension change.
 *
 * <p>Membership is a depth, not a world key: {@link #ROOF_Y} and below is
 * the Wasteland. A mixin on the multi-noise biome source hands out the
 * wasteland biome under the floor, and the buffs, the build lock and the
 * hidden coordinates all key off the same depth.
 *
 * <p>Only the owner ({@code gravis.wasteland.owner}, or op level 4 when
 * LuckPerms is absent) may place and break blocks. Everybody else can
 * fall in, but has to find something the owner built to get back out.
 */
public final class Wasteland {

    /** The Overworld floor; everything below is the Wasteland. */
    public static final int ROOF_Y = -64;

    /**
     * Bottom of the empty band between the floor and the terrain. The
     * band is deliberately deep: three hundred blocks of darkness
     * between the bedrock and the first mud.
     */
    public static final int GAP_MIN_Y = -364;

    /** The band the generated Wasteland surface is expected in. */
    public static final int SURFACE_MIN_Y = -470;
    public static final int SURFACE_MAX_Y = -355;

    public static final RegistryKey<Biome> BIOME = RegistryKey.of(
            RegistryKeys.BIOME,
            Identifier.of("gravis", "wasteland")
    );

    /**
     * Resolved lazily from the live registry the first time the biome
     * source asks for a block under the floor. It cannot be resolved at
     * {@code SERVER_STARTING}: that event fires before {@code initServer}
     * loads the data-pack registries, so the wasteland biome is not in
     * the registry yet. By generation time it is.
     */
    private static volatile RegistryEntry<Biome> biome;

    /** The server, captured when it starts, for the lazy biome lookup. */
    private static volatile MinecraftServer server;

    private static final Identifier HEALTH_ID =
            Identifier.of("gravis", "wasteland_health");

    private static final EntityAttributeModifier HEALTH_MODIFIER =
            new EntityAttributeModifier(
                    HEALTH_ID,
                    10.0D,
                    EntityAttributeModifier.Operation.ADD_VALUE
            );

    private static final Gson GSON = new GsonBuilder()
            .setPrettyPrinting()
            .create();

    private static final Set<String> PENDING_TOTEM = new HashSet<>();
    private static final Set<String> SPAWNED = new HashSet<>();

    /**
     * Player UUID to the wall-clock millisecond at which the Totem of
     * Wasteland may save them again. It lives in the store rather than on
     * the item because the cooldown manager is not saved and the item is
     * rebuilt when the totem is handed back after a death.
     */
    private static final java.util.Map<String, Long> TOTEM_COOLDOWN =
            new ConcurrentHashMap<>();

    private static final java.util.Map<java.util.UUID, Long> NOTICE =
            new ConcurrentHashMap<>();

    /**
     * Non-owner UUID to the game mode they had before the Wasteland put
     * them into adventure. Restored when they leave. Persisted so a
     * restart inside the Wasteland does not strand them in adventure.
     */
    private static final java.util.Map<String, GameMode> FORCED_GAME_MODE =
            new ConcurrentHashMap<>();

    private static Path file;
    private static boolean hasSpawn;
    private static double spawnX;
    private static double spawnY;
    private static double spawnZ;
    private static boolean totemGranted;

    private Wasteland() {
    }

    public static void initialize() {
        PayloadTypeRegistry.playS2C().register(
                GravisWastelandPayload.TYPE,
                GravisWastelandPayload.CODEC
        );

        ServerLifecycleEvents.SERVER_STARTING.register(Wasteland::captureServer);
        ServerLifecycleEvents.SERVER_STARTED.register(server -> {
            resolveBiome(server);
            load(server);
        });
        ServerLifecycleEvents.SERVER_STOPPING.register(server -> save());
        ServerTickEvents.END_WORLD_TICK.register(Wasteland::tick);
        ServerPlayConnectionEvents.JOIN.register(
                (handler, sender, server) ->
                        server.execute(() -> onJoin(handler.getPlayer()))
        );
        ServerPlayerEvents.AFTER_RESPAWN.register(
                (oldPlayer, player, alive) -> onRespawn(player)
        );
        ServerEntityWorldChangeEvents.AFTER_PLAYER_CHANGE_WORLD.register(
                (player, origin, destination) ->
                        onWorldChange(player, destination)
        );

        PlayerBlockBreakEvents.BEFORE.register(Wasteland::beforeBreak);
        UseBlockCallback.EVENT.register(Wasteland::useBlock);
        UseItemCallback.EVENT.register(Wasteland::useItem);

        CommandRegistrationCallback.EVENT.register(
                (dispatcher, registryAccess, environment) ->
                        register(dispatcher)
        );
    }

    /* ---------------------------------------------------------------- */
    /* Where the Wasteland is                                           */
    /* ---------------------------------------------------------------- */

    /** The biome entry the worldgen hook hands out under {@link #ROOF_Y}. */
    public static RegistryEntry<Biome> biome() {
        RegistryEntry<Biome> resolved = biome;

        if (resolved != null) {
            return resolved;
        }

        MinecraftServer current = server;

        if (current == null) {
            return null;
        }

        return resolveBiome(current);
    }

    public static boolean inWasteland(ServerPlayerEntity player) {
        return player != null
                && !player.isSpectator()
                && player.getEntityWorld().getRegistryKey()
                .equals(World.OVERWORLD)
                && player.getY() < ROOF_Y;
    }

    private static void captureServer(MinecraftServer current) {
        server = current;
    }

    private static RegistryEntry<Biome> resolveBiome(MinecraftServer current) {
        RegistryEntry<Biome> resolved = biome;

        if (resolved != null) {
            return resolved;
        }

        try {
            Registry<Biome> registry = current.getRegistryManager()
                    .getOrThrow(RegistryKeys.BIOME);

            resolved = registry.getEntry(BIOME.getValue()).orElse(null);

            if (resolved != null) {
                biome = resolved;
                Gravis.LOGGER.info(
                        "Wasteland: biome {} resolved",
                        BIOME.getValue()
                );
            }
        } catch (Exception exception) {
            Gravis.LOGGER.error(
                    "Wasteland: could not resolve the biome; "
                            + "the deep Overworld stays vanilla.",
                    exception
            );
        }

        return resolved;
    }

    /* ---------------------------------------------------------------- */
    /* Permissions                                                      */
    /* ---------------------------------------------------------------- */

    public static boolean isOwner(ServerPlayerEntity player) {
        MinecraftServer server = player.getEntityWorld().getServer();

        if (server == null) {
            return false;
        }

        if (server.isSingleplayer()) {
            return true;
        }

        String name = Gravis.CONFIG.wastelandOwnerName;

        if (name != null
                && name.equalsIgnoreCase(player.getGameProfile().name())) {
            return true;
        }

        /*
         * The account name above is the hard check and works on the
         * offline dev server where every op is level 4. The LuckPerms
         * node is only a second way to name the same person on prod.
         */
        return LuckPermsCompat.isAvailable()
                && hasNode(player, Gravis.CONFIG.wastelandOwnerPermission);
    }

    public static boolean mayBuild(ServerPlayerEntity player) {
        if (!Gravis.CONFIG.wastelandEnabled || player.isSpectator()) {
            return true;
        }

        return isOwner(player);
    }

    private static boolean hasNode(ServerPlayerEntity player, String node) {
        return node != null
                && !node.isBlank()
                && LuckPermsCompat.isAvailable()
                && LuckPermsCompat.hasPermission(player.getUuid(), node);
    }

    /* ---------------------------------------------------------------- */
    /* Storage                                                          */
    /* ---------------------------------------------------------------- */

    private static void load(MinecraftServer server) {
        file = server.getSavePath(WorldSavePath.ROOT)
                .resolve("gravis-wasteland.json");

        PENDING_TOTEM.clear();
        SPAWNED.clear();
        TOTEM_COOLDOWN.clear();
        FORCED_GAME_MODE.clear();
        hasSpawn = false;
        totemGranted = false;

        if (Files.exists(file)) {
            try (Reader reader = Files.newBufferedReader(file)) {
                Data data = GSON.fromJson(reader, Data.class);

                if (data != null) {
                    if (data.hasSpawn) {
                        hasSpawn = true;
                        spawnX = data.spawnX;
                        spawnY = data.spawnY;
                        spawnZ = data.spawnZ;
                    }

                    totemGranted = data.totemGranted;

                    if (data.pendingTotem != null) {
                        PENDING_TOTEM.addAll(data.pendingTotem);
                    }

                    if (data.spawned != null) {
                        SPAWNED.addAll(data.spawned);
                    }

                    if (data.totemCooldown != null) {
                        TOTEM_COOLDOWN.putAll(data.totemCooldown);
                    }

                    if (data.forcedGameModes != null) {
                        data.forcedGameModes.forEach((uuid, name) -> {
                            try {
                                FORCED_GAME_MODE.put(
                                        uuid,
                                        GameMode.valueOf(name)
                                );
                            } catch (Exception ignored) {
                                /* old or hand-edited entry */
                            }
                        });
                    }
                }
            } catch (Exception exception) {
                Gravis.LOGGER.error(
                        "Could not read {}; the wasteland starts empty.",
                        file,
                        exception
                );
            }
        }

        Gravis.LOGGER.info(
                "Wasteland: deep Overworld, spawn {}, totem {}",
                hasSpawn ? "set" : "default",
                totemGranted ? "granted" : "pending"
        );
    }

    private static void save() {
        if (file == null) {
            return;
        }

        Data data = new Data();
        data.hasSpawn = hasSpawn;
        data.spawnX = spawnX;
        data.spawnY = spawnY;
        data.spawnZ = spawnZ;
        data.totemGranted = totemGranted;
        data.pendingTotem = new HashSet<>(PENDING_TOTEM);
        data.spawned = new HashSet<>(SPAWNED);
        data.totemCooldown = new java.util.HashMap<>(TOTEM_COOLDOWN);
        data.forcedGameModes = new java.util.HashMap<>();

        FORCED_GAME_MODE.forEach(
                (uuid, mode) -> data.forcedGameModes.put(uuid, mode.name())
        );

        try {
            Files.createDirectories(file.getParent());

            try (Writer writer = Files.newBufferedWriter(file)) {
                GSON.toJson(data, writer);
            }
        } catch (IOException exception) {
            Gravis.LOGGER.error("Could not save {}", file, exception);
        }
    }

    static void markTotemPending(String uuid) {
        PENDING_TOTEM.add(uuid);
        save();
    }

    /** When the totem may save this player again, as epoch millis. */
    static long totemCooldownUntil(String uuid) {
        Long until = TOTEM_COOLDOWN.get(uuid);

        return until == null ? 0L : until;
    }

    static void markTotemCooldown(String uuid, long until) {
        if (until <= System.currentTimeMillis()) {
            TOTEM_COOLDOWN.remove(uuid);
        } else {
            TOTEM_COOLDOWN.put(uuid, until);
        }

        save();
    }

    /* ---------------------------------------------------------------- */
    /* Ticking: the fall in, the climb out, the owner's buffs           */
    /* ---------------------------------------------------------------- */

    private static void tick(ServerWorld world) {
        if (!Gravis.CONFIG.wastelandEnabled) {
            return;
        }

        if (!world.getRegistryKey().equals(World.OVERWORLD)) {
            /*
             * The buffs are ours and must not follow the owner into
             * another dimension; the depth check only means something in
             * the Overworld. A forced adventure mode is undone here too.
             */
            for (ServerPlayerEntity player
                    : new ArrayList<>(world.getPlayers())) {
                restoreGameMode(player);
                removeBuffs(player);
            }

            return;
        }

        for (ServerPlayerEntity player
                : new ArrayList<>(world.getPlayers())) {
            enforceGameMode(player);

            if (!inWasteland(player)) {
                removeBuffs(player);
                continue;
            }

            /*
             * The bottom of the Wasteland is a real void: a hole in the
             * floor bedrock drops the player out of the world rather than
             * yanking them back to the surface. Nothing is caught here.
             */
            if (isOwner(player)) {
                applyBuffs(player);
            } else {
                removeBuffs(player);
            }
        }
    }

    /**
     * Puts every non-owner under the floor into adventure mode, which is
     * what actually stops block breaking and placing: the vanilla
     * interaction manager refuses both before any mod event runs. The
     * owner keeps their normal mode. Leaving restores the saved mode.
     */
    private static void enforceGameMode(ServerPlayerEntity player) {
        if (!Gravis.CONFIG.wastelandEnabled
                || !inWasteland(player)
                || isOwner(player)
                || player.isSpectator()) {
            restoreGameMode(player);
            return;
        }

        String uuid = player.getUuidAsString();
        GameMode current = player.interactionManager.getGameMode();

        if (!FORCED_GAME_MODE.containsKey(uuid)) {
            FORCED_GAME_MODE.put(uuid, current);
            save();
        }

        if (current != GameMode.ADVENTURE) {
            player.changeGameMode(GameMode.ADVENTURE);
        }
    }

    private static void restoreGameMode(ServerPlayerEntity player) {
        if (player.isSpectator()) {
            /*
             * Do not fight an admin who put the player into spectator.
             * The saved mode stays until they come back out of it.
             */
            return;
        }

        GameMode original = FORCED_GAME_MODE.remove(
                player.getUuidAsString()
        );

        if (original == null) {
            return;
        }

        save();

        if (!player.isRemoved()
                && player.interactionManager.getGameMode() != original) {
            player.changeGameMode(original);
        }
    }

    private static void teleportToSpawn(ServerPlayerEntity player) {
        if (player.isRemoved()) {
            return;
        }

        ServerWorld overworld = player.getEntityWorld()
                .getServer()
                .getOverworld();

        double x = hasSpawn ? spawnX : 0.5D;
        double z = hasSpawn ? spawnZ : 0.5D;
        double y = hasSpawn ? spawnY : terrainY(overworld, 0, 0);

        overworld.getChunk(
                (int) Math.floor(x) >> 4,
                (int) Math.floor(z) >> 4
        );

        player.teleport(
                overworld,
                x,
                y,
                z,
                Set.of(),
                player.getYaw(),
                player.getPitch(),
                false
        );

        player.setVelocity(Vec3d.ZERO);
        player.fallDistance = 0.0D;

        sendPayload(player);

        if (isOwner(player)) {
            applyBuffs(player);
            anchorSpawn(player, x, y, z);
        }
    }

    /**
     * Points the owner's vanilla respawn at the Wasteland spawn.
     *
     * <p>The spawn is a forced Overworld spawn under the floor. Vanilla
     * respawns straight there with no teleport, so there is no frame in
     * the wrong place. The forced flag is what lets a plain air block be
     * a spawn point, the same way {@code /spawnpoint} does.
     */
    private static void anchorSpawn(
            ServerPlayerEntity player,
            double x,
            double y,
            double z
    ) {
        BlockPos pos = BlockPos.ofFloored(x, y, z);

        player.setSpawnPoint(
                new ServerPlayerEntity.Respawn(
                        WorldProperties.SpawnPoint.create(
                                World.OVERWORLD,
                                pos,
                                player.getYaw(),
                                0.0F
                        ),
                        true
                ),
                false
        );
    }

    private static void onJoin(ServerPlayerEntity player) {
        if (player == null || !Gravis.CONFIG.wastelandEnabled) {
            return;
        }

        sendPayload(player);
        enforceGameMode(player);

        if (!isOwner(player)) {
            return;
        }

        String uuid = player.getUuidAsString();

        if (PENDING_TOTEM.contains(uuid) || !totemGranted) {
            WastelandTotem.give(player);
            PENDING_TOTEM.remove(uuid);
            totemGranted = true;
            save();
        }

        WastelandTotem.restoreCooldown(player);

        if (!Gravis.CONFIG.wastelandOwnerSpawn) {
            return;
        }

        /*
         * Only the first join of the season drops the owner into the
         * wasteland. A later relog leaves them wherever they were: the
         * spawn point is theirs, not a leash that yanks them back every
         * time they reconnect.
         */
        if (!SPAWNED.contains(uuid)) {
            SPAWNED.add(uuid);
            save();

            /*
             * Always move to the spawn on the first join of the
             * season, even if the saved position is already under the
             * floor: the spawn is the season's starting point.
             */
            teleportToSpawn(player);
        } else if (inWasteland(player)) {
            applyBuffs(player);
        }
    }

    private static void onRespawn(ServerPlayerEntity player) {
        if (player == null || !Gravis.CONFIG.wastelandEnabled) {
            return;
        }

        sendPayload(player);
        enforceGameMode(player);

        if (!isOwner(player)) {
            return;
        }

        String uuid = player.getUuidAsString();

        if (PENDING_TOTEM.contains(uuid)) {
            WastelandTotem.give(player);
            PENDING_TOTEM.remove(uuid);
            save();
        }

        WastelandTotem.restoreCooldown(player);

        if (Gravis.CONFIG.wastelandOwnerSpawn) {
            MinecraftServer server = player.getEntityWorld().getServer();

            /*
             * Defer the move until the respawn packet has been written;
             * teleporting from inside the event races the placement.
             */
            server.execute(() -> teleportToSpawn(player));
        }
    }

    private static void onWorldChange(
            ServerPlayerEntity player,
            ServerWorld destination
    ) {
        sendPayload(player);
        enforceGameMode(player);

        if (destination.getRegistryKey().equals(World.OVERWORLD)
                && player.getY() < ROOF_Y
                && isOwner(player)) {
            applyBuffs(player);
        } else {
            removeBuffs(player);
        }
    }

    /* ---------------------------------------------------------------- */
    /* The owner's buffs                                                */
    /* ---------------------------------------------------------------- */

    private static void applyBuffs(ServerPlayerEntity player) {
        EntityAttributeInstance health = player.getAttributeInstance(
                EntityAttributes.MAX_HEALTH
        );

        if (health != null && !health.hasModifier(HEALTH_ID)) {
            health.addPersistentModifier(HEALTH_MODIFIER);
            player.setHealth(player.getHealth() + 10.0F);
        }

        refresh(player, StatusEffects.STRENGTH);
        refresh(player, StatusEffects.SATURATION);
    }

    private static void refresh(
            ServerPlayerEntity player,
            net.minecraft.registry.entry.RegistryEntry<
                    net.minecraft.entity.effect.StatusEffect> effect
    ) {
        StatusEffectInstance current = player.getStatusEffect(effect);

        if (current == null || current.getDuration() < 200) {
            player.addStatusEffect(new StatusEffectInstance(
                    effect,
                    20 * 60,
                    0,
                    true,
                    false,
                    true
            ));
        }
    }

    private static void removeBuffs(ServerPlayerEntity player) {
        EntityAttributeInstance health = player.getAttributeInstance(
                EntityAttributes.MAX_HEALTH
        );

        /*
         * The health modifier is the marker that these buffs are ours.
         * A player who never had it keeps any Strength or Saturation
         * from a potion; only the owner's buffs are taken back on the
         * way out.
         */
        if (health == null || !health.hasModifier(HEALTH_ID)) {
            return;
        }

        health.removeModifier(HEALTH_ID);
        player.setHealth(Math.min(
                player.getHealth(),
                player.getMaxHealth()
        ));

        player.removeStatusEffect(StatusEffects.STRENGTH);
        player.removeStatusEffect(StatusEffects.SATURATION);
    }

    /* ---------------------------------------------------------------- */
    /* Building protection                                              */
    /* ---------------------------------------------------------------- */

    private static boolean beforeBreak(
            World world,
            PlayerEntity player,
            BlockPos pos,
            BlockState state,
            BlockEntity blockEntity
    ) {
        if (!(world instanceof ServerWorld)
                || !world.getRegistryKey().equals(World.OVERWORLD)
                || pos.getY() >= ROOF_Y
                || !(player instanceof ServerPlayerEntity serverPlayer)) {
            return true;
        }

        if (mayBuild(serverPlayer)) {
            return true;
        }

        notice(serverPlayer);
        return false;
    }

    private static ActionResult useBlock(
            PlayerEntity player,
            World world,
            Hand hand,
            BlockHitResult hit
    ) {
        if (!world.getRegistryKey().equals(World.OVERWORLD)
                || hit.getBlockPos().getY() >= ROOF_Y
                || !(world instanceof ServerWorld)
                || !(player instanceof ServerPlayerEntity serverPlayer)) {
            return ActionResult.PASS;
        }

        if (!mayBuild(serverPlayer)
                && placesBlocks(player.getStackInHand(hand))) {
            notice(serverPlayer);
            return ActionResult.FAIL;
        }

        return ActionResult.PASS;
    }

    private static ActionResult useItem(
            PlayerEntity player,
            World world,
            Hand hand
    ) {
        ItemStack stack = player.getStackInHand(hand);

        if (world.getRegistryKey().equals(World.OVERWORLD)
                && player.getY() < ROOF_Y
                && world instanceof ServerWorld
                && player instanceof ServerPlayerEntity serverPlayer
                && !mayBuild(serverPlayer)
                && placesBlocks(stack)) {
            notice(serverPlayer);
            return ActionResult.FAIL;
        }

        return ActionResult.PASS;
    }

    private static boolean placesBlocks(ItemStack stack) {
        return stack.getItem() instanceof BlockItem
                || stack.getItem() instanceof BucketItem
                || stack.isOf(Items.FLINT_AND_STEEL)
                || stack.isOf(Items.BONE_MEAL);
    }

    private static void notice(ServerPlayerEntity player) {
        long now = System.currentTimeMillis();
        Long last = NOTICE.get(player.getUuid());

        if (last != null && now - last < 2000L) {
            return;
        }

        NOTICE.put(player.getUuid(), now);

        player.sendMessage(
                Text.literal("The Wasteland is not yours to shape.")
                        .formatted(Formatting.RED),
                true
        );
    }

    /* ---------------------------------------------------------------- */
    /* Commands                                                         */
    /* ---------------------------------------------------------------- */

    private static void register(
            CommandDispatcher<ServerCommandSource> dispatcher
    ) {
        dispatcher.register(
                CommandManager.literal("wasteland")
                        .executes(Wasteland::infoCommand)
                        .then(CommandManager.literal("spawn")
                                .executes(Wasteland::spawnCommand))
                        .then(CommandManager.literal("totem")
                                .executes(Wasteland::totemCommand))
        );
    }

    private static int infoCommand(
            CommandContext<ServerCommandSource> context
    ) {
        ServerPlayerEntity player = player(context);

        if (player == null) {
            return 0;
        }

        String spawn = hasSpawn
                ? String.format("%.1f %.1f %.1f", spawnX, spawnY, spawnZ)
                : "default";

        context.getSource().sendFeedback(
                () -> Text.literal(
                        "Wasteland: below y=" + ROOF_Y
                                + ", spawn " + spawn
                                + ", owner " + (isOwner(player) ? "yes" : "no")
                                + ", you " + (inWasteland(player) ? "in" : "out")
                ),
                false
        );

        return 1;
    }

    private static int spawnCommand(
            CommandContext<ServerCommandSource> context
    ) {
        ServerPlayerEntity player = player(context);

        if (player == null) {
            return 0;
        }

        if (!isOwner(player)) {
            context.getSource().sendError(Text.literal("Owner only."));
            return 0;
        }

        if (!inWasteland(player)) {
            context.getSource().sendError(
                    Text.literal("Stand in the Wasteland first.")
            );
            return 0;
        }

        hasSpawn = true;
        spawnX = player.getX();
        spawnY = player.getY();
        spawnZ = player.getZ();
        save();

        anchorSpawn(player, spawnX, spawnY, spawnZ);

        context.getSource().sendFeedback(
                () -> Text.literal(String.format(
                        "Wasteland spawn set to %.1f %.1f %.1f",
                        spawnX,
                        spawnY,
                        spawnZ
                )),
                true
        );

        return 1;
    }

    private static int totemCommand(
            CommandContext<ServerCommandSource> context
    ) {
        ServerPlayerEntity player = player(context);

        if (player == null) {
            return 0;
        }

        if (!isOwner(player)) {
            context.getSource().sendError(Text.literal("Owner only."));
            return 0;
        }

        WastelandTotem.give(player);
        totemGranted = true;
        save();

        return 1;
    }

    /* ---------------------------------------------------------------- */
    /* Helpers                                                          */
    /* ---------------------------------------------------------------- */

    private static void sendPayload(ServerPlayerEntity player) {
        try {
            ServerPlayNetworking.send(
                    player,
                    new GravisWastelandPayload(isOwner(player))
            );
        } catch (Exception exception) {
            Gravis.LOGGER.warn(
                    "Could not send the wasteland payload to {}",
                    player.getName().getString(),
                    exception
            );
        }
    }

    /**
     * The first free block above the deep terrain, scanning down from
     * under the Overworld floor so the floor is not mistaken for the
     * surface. The empty gap and the pale-oak spikes are skipped.
     */
    static double terrainY(ServerWorld world, int x, int z) {
        world.getChunk(x >> 4, z >> 4);

        for (int y = ROOF_Y - 2; y > world.getBottomY(); y--) {
            BlockState state = world.getBlockState(new BlockPos(x, y, z));

            if (state.isAir() || !state.getFluidState().isEmpty()) {
                continue;
            }

            /*
             * The pale-oak spikes are decoration, not ground: scanning
             * straight down would stop on a spike top and leave the
             * owner perched in the air, so they are skipped.
             */
            if (state.isOf(Blocks.PALE_OAK_LOG)
                    || state.isOf(Blocks.STRIPPED_PALE_OAK_LOG)
                    || state.isOf(Blocks.PALE_OAK_LEAVES)) {
                continue;
            }

            /*
             * First free block above the ground. If a spike stands on
             * this column, the scan walks up past it instead of placing
             * the player inside the trunk.
             */
            for (int above = y + 1; above <= ROOF_Y - 2; above++) {
                if (world.getBlockState(new BlockPos(x, above, z)).isAir()) {
                    return above;
                }
            }

            return y + 1.0D;
        }

        return world.getBottomY() + 2.0D;
    }

    private static ServerPlayerEntity player(
            CommandContext<ServerCommandSource> context
    ) {
        ServerPlayerEntity player = context.getSource().getPlayer();

        if (player == null) {
            context.getSource().sendError(
                    Text.literal("Run this in game.")
            );
        }

        return player;
    }

    private static final class Data {
        boolean hasSpawn;
        double spawnX;
        double spawnY;
        double spawnZ;
        boolean totemGranted;
        Set<String> pendingTotem = new HashSet<>();
        Set<String> spawned = new HashSet<>();
        java.util.Map<String, Long> totemCooldown = new java.util.HashMap<>();
        java.util.Map<String, String> forcedGameModes =
                new java.util.HashMap<>();
    }
}

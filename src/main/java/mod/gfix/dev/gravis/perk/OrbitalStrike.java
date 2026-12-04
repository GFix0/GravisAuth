package mod.gfix.dev.gravis.perk;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.mojang.brigadier.context.CommandContext;
import mod.gfix.dev.gravis.Gravis;
import mod.gfix.dev.gravis.compat.LuckPermsCompat;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.player.UseBlockCallback;
import net.fabricmc.fabric.api.event.player.UseItemCallback;
import net.minecraft.command.permission.Permission;
import net.minecraft.command.permission.PermissionLevel;
import net.minecraft.component.DataComponentTypes;
import net.minecraft.component.type.NbtComponent;
import net.minecraft.component.type.UseCooldownComponent;
import net.minecraft.entity.TntEntity;
import net.minecraft.entity.player.PlayerEntity;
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
import net.minecraft.util.Hand;
import net.minecraft.util.Identifier;
import net.minecraft.util.WorldSavePath;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.RaycastContext;
import net.minecraft.world.World;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * The orbital strike rod: the perk polkso asked for.
 *
 * <p>A fishing rod with our own data component. Right click at a surface
 * up to {@code strikeRange} blocks away and TNT rains on that column. Two
 * flavours, copied from the orbitalstrike mod polkso saw in a video:
 * <ul>
 *   <li>{@code nuke} - eight concentric rings that all go off on the same
 *       tick, five blocks above the ground;</li>
 *   <li>{@code stab} - two charges per layer from the top of the world to
 *       the bottom, fuse zero, so the whole column detonates at once.</li>
 * </ul>
 *
 * <p>The original mod hardcoded two account names and spawned hundreds of
 * TNT entities per click, which is a freeze on a two-core server. The
 * shapes are kept because they are the perk, but the count, range,
 * cooldown and permission are configuration, every strike is logged, and
 * the caps can be lowered without touching the code.
 *
 * <p>The rod is not a registry item: it is a vanilla fishing rod carrying
 * {@code gravis_strike_type}. That keeps the client free of new models and
 * means an old client build can still hold it. Each rod has one point of
 * durability and breaks on the strike, and {@code strike_used} marks it
 * before that so a rod that somehow survives cannot be fired twice. The
 * ten-second cooldown is the vanilla
 * {@link net.minecraft.entity.player.ItemCooldownManager} group, so the
 * overlay is the familiar one.
 */
public final class OrbitalStrike {

    private static final String TYPE_KEY = "gravis_strike_type";

    /**
     * Set on the rod the moment a strike fires. The rod breaks on the same
     * tick, so this only matters if something keeps it alive (creative, a
     * cancelled break): a rod with {@code strike_used} never fires again.
     */
    private static final String USED_KEY = "strike_used";

    private static final String NUKE = "nuke";
    private static final String STAB = "stab";

    /**
     * One item-cooldown group for both rods, so switching from a Nuke to a
     * Stab does not let a player skip the ten seconds.
     */
    private static final Identifier STRIKE_GROUP =
            Identifier.of("gravis", "strike");

    private static final Gson GSON = new GsonBuilder()
            .setPrettyPrinting()
            .create();

    /**
     * {@code uuid|type} to the wall-clock times rods were handed out, so
     * the five-day window is a rolling one and survives a restart.
     */
    private static final Map<String, List<Long>> GRANTS = new HashMap<>();

    private static Path file;

    private OrbitalStrike() {
    }

    public static void initialize() {
        CommandRegistrationCallback.EVENT.register(
                (dispatcher, registryAccess, environment) ->
                        dispatcher.register(
                                CommandManager.literal("strike")
                                        .then(CommandManager.literal(NUKE)
                                                .executes(context -> give(context, NUKE, false))
                                                .then(CommandManager.argument(
                                                                "player",
                                                                net.minecraft.command.argument
                                                                        .EntityArgumentType
                                                                        .player()
                                                        )
                                                        .executes(context -> give(context, NUKE, true))))
                                        .then(CommandManager.literal(STAB)
                                                .executes(context -> give(context, STAB, false))
                                                .then(CommandManager.argument(
                                                                "player",
                                                                net.minecraft.command.argument
                                                                        .EntityArgumentType
                                                                        .player()
                                                        )
                                                        .executes(context -> give(context, STAB, true))))
                        )
        );

        UseItemCallback.EVENT.register(OrbitalStrike::useItem);
        UseBlockCallback.EVENT.register(OrbitalStrike::useBlock);

        ServerLifecycleEvents.SERVER_STARTED.register(OrbitalStrike::load);
        ServerLifecycleEvents.SERVER_STOPPING.register(server -> save());
    }

    /**
     * Whether this player may call a strike. The LuckPerms node is the
     * real switch; op level 2 stays as a fallback so the owner can hand
     * themselves a rod before the node exists on the server.
     */
    public static boolean mayUse(ServerPlayerEntity player) {
        if (!Gravis.CONFIG.strikeEnabled) {
            return false;
        }

        /*
         * A singleplayer world runs the mod on its integrated server with
         * the same config file, and without cheats the owner is permission
         * level 0. The perk is not a moderation tool and the owner already
         * has the world save, so there is nothing to protect here.
         */
        if (player.getEntityWorld().getServer().isSingleplayer()) {
            return true;
        }

        if (player.getPermissions().hasPermission(
                new Permission.Level(PermissionLevel.GAMEMASTERS)
        )) {
            return true;
        }

        String node = Gravis.CONFIG.strikePermission;

        return node != null
                && !node.isBlank()
                && LuckPermsCompat.isAvailable()
                && LuckPermsCompat.hasPermission(player.getUuid(), node);
    }

    /* ---------------------------------------------------------------- */
    /* Giving rods                                                      */
    /* ---------------------------------------------------------------- */

    private static int give(
            CommandContext<ServerCommandSource> context,
            String type,
            boolean targetSpecified
    ) {
        ServerPlayerEntity target;

        try {
            if (targetSpecified) {
                target = net.minecraft.command.argument.EntityArgumentType
                        .getPlayer(context, "player");
            } else {
                target = context.getSource().getPlayerOrThrow();
            }
        } catch (Exception e) {
            context.getSource().sendError(Text.literal("Run this in game."));
            return 0;
        }

        if (!mayUse(target)) {
            context.getSource().sendError(
                    Text.literal(target.getName().getString() + " has no strike permission.")
            );
            return 0;
        }

        /*
         * A perk holder may hand themselves a rod; giving one to somebody
         * else is an operator action, otherwise any player could burn
         * polkso's quota.
         */
        ServerPlayerEntity sender = context.getSource().getPlayer();

        if (sender != null
                && !sender.getUuid().equals(target.getUuid())
                && !sender.getPermissions().hasPermission(
                        new Permission.Level(PermissionLevel.GAMEMASTERS))) {
            context.getSource().sendError(
                    Text.literal("Only an operator can give a rod to someone else.")
            );
            return 0;
        }

        if (!allowGrant(context.getSource(), target, type)) {
            return 0;
        }

        ItemStack rod = createRod(type);

        if (!target.getInventory().insertStack(rod)) {
            target.dropItem(rod, false);
            target.sendMessage(
                    Text.literal("Inventory full; the rod was dropped at your feet."),
                    false
            );
        }

        context.getSource().sendFeedback(
                () -> Text.literal(
                        "Gave " + target.getName().getString() + " the " + type + " rod."
                ),
                true
        );

        return 1;
    }

    /**
     * Rolling five-day quota, per player and per flavour. Each rod is one
     * use, so this is also the number of strikes that flavour allows in
     * the window.
     */
    private static boolean allowGrant(
            ServerCommandSource source,
            ServerPlayerEntity target,
            String type
    ) {
        boolean nuke = NUKE.equals(type);
        int limit = nuke
                ? Gravis.CONFIG.strikeNukeLimit
                : Gravis.CONFIG.strikeStabLimit;
        int days = Math.max(1, Gravis.CONFIG.strikeLimitDays);

        if (limit <= 0) {
            source.sendError(
                    Text.literal(capitalised(type) + " rods are disabled.")
            );
            return false;
        }

        long now = System.currentTimeMillis();
        long window = days * 24L * 60L * 60L * 1000L;
        String key = target.getUuidAsString() + "|" + type;

        List<Long> times = GRANTS.computeIfAbsent(
                key,
                ignored -> new ArrayList<>()
        );

        times.removeIf(time -> now - time >= window);

        if (times.size() >= limit) {
            long wait = times.get(0) + window - now;

            source.sendError(
                    Text.literal(target.getName().getString()
                            + ": " + times.size() + "/" + limit + " "
                            + capitalised(type) + " rods in the last "
                            + days + " days; next in " + formatDuration(wait))
            );
            return false;
        }

        times.add(now);
        save();
        return true;
    }

    private static String capitalised(String type) {
        return NUKE.equals(type) ? "Nuke" : "Stab";
    }

    private static String formatDuration(long millis) {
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

    private static ItemStack createRod(String type) {
        ItemStack stack = new ItemStack(Items.FISHING_ROD);

        boolean nuke = NUKE.equals(type);

        /* Plain white, no colour and no italics: just the word. */
        stack.set(
                DataComponentTypes.CUSTOM_NAME,
                Text.literal(nuke ? "Nuke" : "Stab")
                        .styled(style -> style.withItalic(false))
        );

        /*
         * One point of durability. The strike breaks the rod through the
         * vanilla damage path, so the client hears the item-break sound
         * instead of the rod silently vanishing.
         */
        stack.set(DataComponentTypes.MAX_DAMAGE, 1);
        stack.set(DataComponentTypes.DAMAGE, 0);

        NbtCompound data = new NbtCompound();
        data.putString(TYPE_KEY, type);
        data.putBoolean(USED_KEY, false);
        stack.set(DataComponentTypes.CUSTOM_DATA, NbtComponent.of(data));

        /*
         * The vanilla item-cooldown group gives the same overlay and the
         * same client-side block as an ender pearl. Everything with this
         * group shares the ten seconds, including a fresh rod after the
         * used one is consumed.
         */
        stack.set(
                DataComponentTypes.USE_COOLDOWN,
                new UseCooldownComponent(
                        Math.max(1, Gravis.CONFIG.strikeCooldownSeconds),
                        Optional.of(STRIKE_GROUP)
                )
        );

        /*
         * Glint is cosmetic and free; it also makes the rod impossible to
         * confuse with a plain fishing rod in a hotbar full of clutter.
         */
        stack.set(DataComponentTypes.ENCHANTMENT_GLINT_OVERRIDE, true);

        return stack;
    }

    private static NbtCompound rodData(ItemStack stack) {
        NbtComponent component = stack.get(DataComponentTypes.CUSTOM_DATA);

        return component == null ? null : component.copyNbt();
    }

    private static String rodType(ItemStack stack) {
        if (stack.isEmpty() || !stack.isOf(Items.FISHING_ROD)) {
            return null;
        }

        NbtCompound data = rodData(stack);

        if (data == null) {
            return null;
        }

        String type = data.getString(TYPE_KEY).orElse("");

        return NUKE.equals(type) || STAB.equals(type) ? type : null;
    }

    private static boolean rodUsed(ItemStack stack) {
        NbtCompound data = rodData(stack);

        return data != null && data.getBoolean(USED_KEY).orElse(false);
    }

    /**
     * Marks the rod before it breaks, so a second interaction in the same
     * tick (or a rod that survives in creative) cannot fire again.
     */
    private static void markUsed(ItemStack stack) {
        NbtCompound data = rodData(stack);

        if (data == null) {
            data = new NbtCompound();
        }

        data.putBoolean(USED_KEY, true);
        stack.set(DataComponentTypes.CUSTOM_DATA, NbtComponent.of(data));
    }

    /* ---------------------------------------------------------------- */
    /* Using the rod                                                    */
    /* ---------------------------------------------------------------- */

    private static ActionResult useItem(
            PlayerEntity player,
            World world,
            Hand hand
    ) {
        ItemStack stack = player.getStackInHand(hand);
        String type = rodType(stack);

        if (type == null) {
            return ActionResult.PASS;
        }

        /*
         * The event runs on the client before the vanilla cast. SUCCESS
         * both keeps the click off the fishing rod and makes Fabric send
         * the interaction packet itself, so the server still gets the
         * call. FAIL would send nothing and the strike would never run.
         */
        if (!(world instanceof ServerWorld serverWorld)
                || !(player instanceof ServerPlayerEntity serverPlayer)) {
            return ActionResult.SUCCESS;
        }

        BlockPos target = findTarget(serverWorld, serverPlayer);

        return fire(serverPlayer, serverWorld, type, stack, hand, target)
                ? ActionResult.SUCCESS
                : ActionResult.FAIL;
    }

    private static ActionResult useBlock(
            PlayerEntity player,
            World world,
            Hand hand,
            BlockHitResult hit
    ) {
        ItemStack stack = player.getStackInHand(hand);
        String type = rodType(stack);

        if (type == null) {
            return ActionResult.PASS;
        }

        /* Same reason as above: the client must not open the chest. */
        if (!(world instanceof ServerWorld serverWorld)
                || !(player instanceof ServerPlayerEntity serverPlayer)) {
            return ActionResult.SUCCESS;
        }

        /*
         * The hit result is the exact block under the crosshair, so use it
         * instead of re-raycasting from the eye. This is the case that was
         * landing on the player when they stood in grass or water.
         */
        return fire(serverPlayer, serverWorld, type, stack, hand, hit.getBlockPos())
                ? ActionResult.SUCCESS
                : ActionResult.FAIL;
    }

    private static boolean fire(
            ServerPlayerEntity player,
            ServerWorld world,
            String type,
            ItemStack stack,
            Hand hand,
            BlockPos target
    ) {
        if (!mayUse(player)) {
            player.sendMessage(
                    Text.literal("You do not have the orbital strike perk."),
                    true
            );
            return false;
        }

        /*
         * A spent rod is inert. The tag is set before the break and copied
         * with the stack, so holding a rod that survived in creative does
         * not hand out free strikes.
         */
        if (rodUsed(stack)) {
            player.sendMessage(
                    Text.literal("This rod has already been used."),
                    true
            );
            return false;
        }

        if (player.getItemCooldownManager().isCoolingDown(stack)) {
            /* The vanilla overlay is already telling the player why. */
            return false;
        }

        if (target == null) {
            player.sendMessage(Text.literal("No target in range"), true);
            return false;
        }

        int spawned = NUKE.equals(type)
                ? nuke(world, target)
                : stab(world, target);

        if (spawned == 0) {
            player.sendMessage(Text.literal("Nothing to hit there"), true);
            return false;
        }

        /*
         * Set the cooldown before the rod is consumed: the item-cooldown
         * manager stores the group, so the next rod inherits the ten
         * seconds even though this one is about to break.
         */
        int ticks = Math.max(
                1,
                Gravis.CONFIG.strikeCooldownSeconds * 20
        );

        player.getItemCooldownManager().set(stack, ticks);

        /*
         * The tag goes on first, then the rod takes more damage than it
         * has durability and breaks through the vanilla path (sound, hand
         * cleared, client told).
         */
        markUsed(stack);
        stack.damage(9999, player, hand);

        world.playSound(
                null,
                target,
                SoundEvents.ENTITY_LIGHTNING_BOLT_THUNDER,
                SoundCategory.PLAYERS,
                0.6F,
                1.4F
        );

        player.sendMessage(
                Text.literal("Orbital " + type + ": " + spawned + " charges"),
                true
        );

        Gravis.LOGGER.info(
                "Orbital {} by {} at {} {} {} in {} ({} charges)",
                type,
                player.getName().getString(),
                target.getX(),
                target.getY(),
                target.getZ(),
                world.getRegistryKey().getValue(),
                spawned
        );

        return true;
    }

    /**
     * The crosshair target, found with the vanilla collider raycast. A
     * hand-rolled air scan used to stop on tall grass or water at the
     * player's own feet, which is why the charges landed on the shooter.
     */
    private static BlockPos findTarget(
            ServerWorld world,
            ServerPlayerEntity player
    ) {
        double range = Math.max(1.0, Gravis.CONFIG.strikeRange);
        Vec3d start = player.getEyePos();
        Vec3d direction = player.getRotationVec(1.0F).normalize();
        Vec3d end = start.add(direction.multiply(range));

        BlockHitResult hit = world.raycast(new RaycastContext(
                start,
                end,
                RaycastContext.ShapeType.COLLIDER,
                RaycastContext.FluidHandling.NONE,
                player
        ));

        return hit.getType() == HitResult.Type.BLOCK
                ? hit.getBlockPos()
                : null;
    }

    /* ---------------------------------------------------------------- */
    /* The two patterns                                                 */
    /* ---------------------------------------------------------------- */

    /** Fuse of every nuke charge: same tick for the whole pattern. */
    private static final int NUKE_FUSE = 75;

    /** Downward velocity the charges start with, as in the original. */
    private static final double NUKE_FALL = -0.035;

    /** Horizontal velocity multiplier: the rings spread while falling. */
    private static final double NUKE_SPREAD = 1.35;

    /** Spawn height above the target block. */
    private static final int NUKE_HEIGHT = 50;

    /** Radius step between rings: 10, 20, 30... */
    private static final int NUKE_RING_STEP = 10;

    private static int ringCount(int ring, int radius) {
        if (ring == 0) {
            return 40;
        }

        if (ring == 1) {
            return 28;
        }

        if (ring <= 4) {
            return 32;
        }

        if (ring <= 6) {
            return 42;
        }

        return Math.min(48, Math.round(radius * 2 - ring * 1.5F));
    }

    /**
     * Eight concentric rings, all with the same fuse, so the whole pattern
     * detonates on one tick. Geometry and counts are the original mod's,
     * including the ten-block radius step and the 1.35 spread.
     */
    private static int nuke(ServerWorld world, BlockPos target) {
        int cap = Math.max(1, Gravis.CONFIG.strikeMaxTnt);
        int rings = Math.max(1, Gravis.CONFIG.strikeNukeRings);

        double x = target.getX() + 0.5;
        double y = Math.min(
                target.getY() + NUKE_HEIGHT,
                world.getTopYInclusive()
        );
        double z = target.getZ() + 0.5;

        int spawned = spawnCharge(world, x, y, z, 0.0, NUKE_FALL, 0.0);

        for (int ring = 0; ring < rings && spawned < cap; ring++) {
            int radius = NUKE_RING_STEP * (ring + 1);
            int count = ringCount(ring, radius);
            double speed = (double) radius / NUKE_FUSE * NUKE_SPREAD;

            for (int i = 0; i < count && spawned < cap; i++) {
                double angle = world.getRandom().nextDouble() * Math.PI * 2.0;

                spawned += spawnCharge(
                        world,
                        x,
                        y,
                        z,
                        Math.cos(angle) * speed,
                        NUKE_FALL,
                        Math.sin(angle) * speed
                );
            }
        }

        return spawned;
    }

    /**
     * Two charges per layer from the top of the world to the bottom, fuse
     * zero, so the whole column goes off at once and drills a shaft. In
     * this Overworld that is 960 layers; {@code strikeStabMaxCharges} is
     * the emergency brake if that proves too heavy for the host.
     */
    private static int stab(ServerWorld world, BlockPos target) {
        int perLayer = Math.max(1, Gravis.CONFIG.strikeStabCharges);
        int cap = Math.max(1, Gravis.CONFIG.strikeStabMaxCharges);
        int top = world.getTopYInclusive();
        int bottom = world.getBottomY();

        int spawned = 0;

        for (int y = top; y >= bottom && spawned < cap; y--) {
            for (int i = 0; i < perLayer && spawned < cap; i++) {
                TntEntity tnt = new TntEntity(
                        world,
                        target.getX() + 0.5,
                        y,
                        target.getZ() + 0.5,
                        null
                );

                tnt.setVelocity(0.0, 0.0, 0.0);
                tnt.setFuse(0);
                world.spawnEntity(tnt);
                spawned++;
            }
        }

        return spawned;
    }

    private static int spawnCharge(
            ServerWorld world,
            double x,
            double y,
            double z,
            double vx,
            double vy,
            double vz
    ) {
        TntEntity tnt = new TntEntity(world, x, y, z, null);

        tnt.setVelocity(vx, vy, vz);
        tnt.setFuse(NUKE_FUSE);
        world.spawnEntity(tnt);

        return 1;
    }

    /* ---------------------------------------------------------------- */
    /* Storage                                                          */
    /* ---------------------------------------------------------------- */

    private static void load(MinecraftServer server) {
        file = server.getSavePath(WorldSavePath.ROOT)
                .resolve("gravis-strike.json");

        GRANTS.clear();

        if (!Files.exists(file)) {
            return;
        }

        try (Reader reader = Files.newBufferedReader(file)) {
            Data data = GSON.fromJson(reader, Data.class);

            if (data != null && data.grants != null) {
                GRANTS.putAll(data.grants);
            }
        } catch (Exception exception) {
            Gravis.LOGGER.error(
                    "Could not read {}; the strike quotas start empty.",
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
        data.grants = new HashMap<>(GRANTS);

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
        Map<String, List<Long>> grants = new HashMap<>();
    }
}

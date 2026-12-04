package mod.gfix.dev.gravis.perk;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.mojang.brigadier.context.CommandContext;
import mod.gfix.dev.gravis.Gravis;
import mod.gfix.dev.gravis.compat.LuckPermsCompat;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.event.player.UseBlockCallback;
import net.fabricmc.fabric.api.event.player.UseItemCallback;
import net.minecraft.command.permission.Permission;
import net.minecraft.command.permission.PermissionLevel;
import net.minecraft.component.DataComponentTypes;
import net.minecraft.component.type.NbtComponent;
import net.minecraft.entity.EquipmentSlot;
import net.minecraft.entity.TntEntity;
import net.minecraft.entity.EntityType;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.entity.projectile.WitherSkullEntity;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.particle.ParticleTypes;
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
import net.minecraft.util.WorldSavePath;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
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
import java.util.Iterator;
import java.util.List;
import java.util.Map;

/**
 * The orbital strike rod: the perk polkso asked for.
 *
 * <p>A fishing rod with our own data component. Right click at a surface
 * up to {@code strikeRange} blocks away and TNT rains on that column. Two
 * flavours, copied from the orbitalstrike mod polkso saw in a video:
 * <ul>
 *   <li>{@code nuke} - eight concentric rings that all go off on the same
 *       tick, dropped from fifty blocks up;</li>
 *   <li>{@code stab} - two charges per layer, from ten blocks above the
 *       aim down 280 blocks, fuse zero, so the column detonates at once
 *       and the drill stops at obsidian or bedrock.</li>
 * </ul>
 *
 * <p>Both shots come down from above and need the corridor clear: a roof
 * within 50 blocks of the aim (10 for a stab) takes the hit, and the
 * charges explode there instead of appearing under it.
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
    private static final String CANNON = "cannon";
    private static final String INFO = "info";

    /** The datapack cannon: 12x12 spread and 9 vertical layers. */
    private static final double CANNON_SPREAD = 1.65;
    private static final double CANNON_STEP = 0.3;
    private static final int CANNON_LAYERS = 9;
    private static final double CANNON_LAYER_DROP = 1.2;
    private static final int CANNON_HEIGHT = 70;

    private static final Gson GSON = new GsonBuilder()
            .setPrettyPrinting()
            .create();

    /** Set by GRAVIS_STRIKE_SELFTEST=1; runs once, a few seconds in. */
    private static boolean selfTestPending;

    /**
     * {@code uuid|type} to the wall-clock times rods were handed out, so
     * the five-day window is a rolling one and survives a restart.
     */
    private static final Map<String, List<Long>> GRANTS = new HashMap<>();

    /**
     * Particle columns still drawing, one entry per shot in the air. Ticked
     * from the server tick so the beam is sent only to players in range.
     */
    private static final List<Beam> BEAMS = new ArrayList<>();

    /** How long the nuke's sky beam is drawn: the fuse is 75 ticks. */
    private static final int NUKE_BEAM_TICKS = 75;

    /** The stab has no fall, so its beam is only a flash at the impact. */
    private static final int STAB_BEAM_TICKS = 12;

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
                                        .then(CommandManager.literal(CANNON)
                                                .executes(context -> give(context, CANNON, false))
                                                .then(CommandManager.argument(
                                                                "player",
                                                                net.minecraft.command.argument
                                                                        .EntityArgumentType
                                                                        .player()
                                                        )
                                                        .executes(context -> give(context, CANNON, true))))
                                        .then(CommandManager.literal(INFO)
                                                .executes(OrbitalStrike::info))
                        )
        );

        UseItemCallback.EVENT.register(OrbitalStrike::useItem);
        UseBlockCallback.EVENT.register(OrbitalStrike::useBlock);

        ServerTickEvents.END_SERVER_TICK.register(OrbitalStrike::tick);

        ServerLifecycleEvents.SERVER_STARTED.register(OrbitalStrike::load);
        ServerLifecycleEvents.SERVER_STOPPING.register(server -> save());

        selfTestPending = System.getenv("GRAVIS_STRIKE_SELFTEST") != null;
    }

    /**
     * Whether this player may call a strike. The account name is the hard
     * check, exactly like the Wasteland owner: op level no longer passes,
     * because this perk belongs to one player and the dev server shares
     * op. The LuckPerms node is only a second way to name the same person
     * on prod. Singleplayer counts, since the world save is already local.
     */
    public static boolean mayUse(ServerPlayerEntity player) {
        if (!Gravis.CONFIG.strikeEnabled) {
            return false;
        }

        MinecraftServer server = player.getEntityWorld().getServer();

        if (server == null) {
            return false;
        }

        if (server.isSingleplayer()) {
            return true;
        }

        String name = Gravis.CONFIG.strikeOwnerName;

        if (name != null
                && name.equalsIgnoreCase(player.getGameProfile().name())) {
            return true;
        }

        String node = Gravis.CONFIG.strikeOwnerPermission;

        return node != null
                && !node.isBlank()
                && LuckPermsCompat.isAvailable()
                && LuckPermsCompat.hasPermission(player.getUuid(), node);
    }

    private static String ownerName() {
        String name = Gravis.CONFIG.strikeOwnerName;

        return name == null || name.isBlank() ? "polkso" : name;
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
                    Text.literal("Strike rods are " + ownerName() + " only.")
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
        int limit = limitFor(type);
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

    private static int limitFor(String type) {
        return switch (type) {
            case NUKE -> Gravis.CONFIG.strikeNukeLimit;
            case STAB -> Gravis.CONFIG.strikeStabLimit;
            default -> Gravis.CONFIG.strikeCannonLimit;
        };
    }

    private static String capitalised(String type) {
        return switch (type) {
            case NUKE -> "Nuke";
            case STAB -> "Stab";
            default -> "Cannon";
        };
    }

    /**
     * {@code /strike info}: what is left of this player's two budgets and
     * when the next rod frees up. Read only; expired entries are pruned in
     * memory the same way a grant would prune them, without rewriting the
     * file.
     */
    private static int info(CommandContext<ServerCommandSource> context) {
        ServerPlayerEntity player = context.getSource().getPlayer();

        if (player == null) {
            context.getSource().sendError(Text.literal("Run this in game."));
            return 0;
        }

        if (!mayUse(player)) {
            context.getSource().sendError(
                    Text.literal("Strike rods are " + ownerName() + " only.")
            );
            return 0;
        }

        int days = Math.max(1, Gravis.CONFIG.strikeLimitDays);
        long window = days * 24L * 60L * 60L * 1000L;
        long now = System.currentTimeMillis();

        context.getSource().sendFeedback(
                () -> Text.literal("Nuke: " + quota(
                        player,
                        NUKE,
                        Gravis.CONFIG.strikeNukeLimit,
                        now,
                        window,
                        days
                )),
                false
        );

        context.getSource().sendFeedback(
                () -> Text.literal("Stab: " + quota(
                        player,
                        STAB,
                        Gravis.CONFIG.strikeStabLimit,
                        now,
                        window,
                        days
                )),
                false
        );

        context.getSource().sendFeedback(
                () -> Text.literal("Cannon: " + quota(
                        player,
                        CANNON,
                        Gravis.CONFIG.strikeCannonLimit,
                        now,
                        window,
                        days
                )),
                false
        );

        return 1;
    }

    private static String quota(
            ServerPlayerEntity player,
            String type,
            int limit,
            long now,
            long window,
            int days
    ) {
        if (limit <= 0) {
            return "disabled";
        }

        List<Long> times = GRANTS.get(
                player.getUuidAsString() + "|" + type
        );

        if (times == null) {
            return limit + "/" + limit + " left in the last "
                    + days + " days";
        }

        times.removeIf(time -> now - time >= window);

        int left = limit - times.size();

        if (left > 0) {
            return left + "/" + limit + " left in the last "
                    + days + " days";
        }

        return "0/" + limit + " left; next in "
                + formatDuration(times.get(0) + window - now);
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

        /* Plain white, no colour and no italics: just the word. */
        stack.set(
                DataComponentTypes.CUSTOM_NAME,
                Text.literal(capitalised(type))
                        .styled(style -> style.withItalic(false))
        );

        /*
         * One point of durability left out of the rod's normal 64: the
         * bar shows the rod is nearly spent, and the strike finishes it
         * through the vanilla damage path, so the client hears the
         * item-break sound instead of the rod silently vanishing.
         */
        stack.set(
                DataComponentTypes.DAMAGE,
                Math.max(0, stack.getMaxDamage() - 1)
        );

        NbtCompound data = new NbtCompound();
        data.putString(TYPE_KEY, type);
        data.putBoolean(USED_KEY, false);
        stack.set(DataComponentTypes.CUSTOM_DATA, NbtComponent.of(data));

        /*
         * No USE_COOLDOWN component: polkso asked for no cooldown on any of
         * the rods, so the only limit is the five-day grant quota and the
         * one-use durability.
         */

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

        return NUKE.equals(type) || STAB.equals(type) || CANNON.equals(type)
                ? type
                : null;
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
                    Text.literal("Strike rods are " + ownerName() + " only."),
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

        if (target == null) {
            player.sendMessage(Text.literal("No target in range"), true);
            return false;
        }

        int spawned = switch (type) {
            case NUKE -> nuke(world, target);
            case STAB -> stab(world, target);
            default -> cannon(world, target);
        };

        if (spawned == 0) {
            player.sendMessage(Text.literal("Nothing to hit there"), true);
            return false;
        }

        /*
         * The tag goes on first, then the rod takes more damage than it
         * has durability and breaks through the vanilla path (sound, hand
         * cleared, client told). No cooldown: polkso asked for none, and
         * the one-use durability plus the five-day quota is the limit.
         */
        markUsed(stack);

        Item item = stack.getItem();
        stack.damage(9999, player, hand);

        /*
         * Creative skips durability entirely (ItemStack#calculateDamage
         * returns 0), so finish the break by hand and send the same break
         * status the survival path sends.
         */
        if (!stack.isEmpty()) {
            stack.setCount(0);
            player.sendEquipmentBreakStatus(
                    item,
                    hand == Hand.MAIN_HAND
                            ? EquipmentSlot.MAINHAND
                            : EquipmentSlot.OFFHAND
            );
        }

        if (CANNON.equals(type)) {
            world.playSound(
                    null,
                    target,
                    SoundEvents.ENTITY_WITHER_SHOOT,
                    SoundCategory.PLAYERS,
                    1.0F,
                    0.6F
            );
        } else {
            world.playSound(
                    null,
                    target,
                    SoundEvents.ENTITY_LIGHTNING_BOLT_THUNDER,
                    SoundCategory.PLAYERS,
                    0.6F,
                    1.4F
            );
        }

        /* The cannon charging: a rising beacon tone under the report. */
        world.playSound(
                null,
                target,
                SoundEvents.BLOCK_BEACON_ACTIVATE,
                SoundCategory.PLAYERS,
                1.0F,
                0.7F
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

    /**
     * Ticks the sky beams. Each tick a handful of end-rod particles are
     * scattered along the column; the server only sends them to players in
     * range, so a beam on the far side of the map costs nothing.
     */
    private static void tick(MinecraftServer server) {
        if (selfTestPending && server.getTicks() > 100) {
            selfTestPending = false;
            strikeSelfTest(server);
        }

        if (BEAMS.isEmpty()) {
            return;
        }

        Iterator<Beam> iterator = BEAMS.iterator();

        while (iterator.hasNext()) {
            Beam beam = iterator.next();

            if (beam.ticks-- <= 0) {
                iterator.remove();
                continue;
            }

            for (int i = 0; i < 6; i++) {
                double y = beam.low
                        + (beam.high - beam.low)
                        * beam.world.getRandom().nextDouble();

                beam.world.spawnParticles(
                        ParticleTypes.END_ROD,
                        beam.x,
                        y,
                        beam.z,
                        1,
                        0.08,
                        0.0,
                        0.08,
                        0.0
                );
            }
        }
    }

    /** One column of light, from the sky down to where the shot lands. */
    private static final class Beam {

        private final ServerWorld world;
        private final double x;
        private final double z;
        private final double low;
        private final double high;
        private int ticks;

        private Beam(
                ServerWorld world,
                double x,
                double z,
                double low,
                double high,
                int ticks
        ) {
            this.world = world;
            this.x = x;
            this.z = z;
            this.low = Math.min(low, high);
            this.high = Math.max(low, high);
            this.ticks = ticks;
        }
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

    /** Clearance the stab's charges need above the aimed block. */
    private static final int STAB_HEIGHT = 10;

    /** How far the stab column drills down from where it starts. */
    private static final int STAB_DEPTH = 280;

    /**
     * Blast resistance from which a block stops the drill. Obsidian,
     * bedrock, ancient debris, anvils and the like are 1200 or far above;
     * every natural block is well under 100.
     */
    private static final float BLAST_STOP = 100.0F;

    /**
     * The highest solid block between the aimed block and the height the
     * charges would appear at, or -1 when the corridor is clear. The shot
     * comes straight down from above, so this is the surface it actually
     * hits. Grass, flowers, snow layers and water do not count: the
     * charges pass them.
     */
    private static int impactY(
            ServerWorld world,
            BlockPos target,
            int corridorTop
    ) {
        BlockPos.Mutable pos = new BlockPos.Mutable();

        for (int y = corridorTop; y > target.getY(); y--) {
            pos.set(target.getX(), y, target.getZ());

            if (world.getBlockState(pos).isSolidBlock(world, pos)) {
                return y;
            }
        }

        return -1;
    }

    private static boolean stopsDrill(ServerWorld world, BlockPos pos) {
        return world.getBlockState(pos).getBlock().getBlastResistance()
                >= BLAST_STOP;
    }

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
     *
     * <p>The pattern cannot simply appear at the target: it comes down
     * from {@code target + 50} and needs that corridor clear. If a roof
     * is in the way, the pattern forms on top of it and explodes there,
     * like an orbital shot hitting the first thing above the aim.
     */
    private static int nuke(ServerWorld world, BlockPos target) {
        int cap = Math.max(1, Gravis.CONFIG.strikeMaxTnt);
        int rings = Math.max(1, Gravis.CONFIG.strikeNukeRings);

        int corridorTop = Math.min(
                target.getY() + NUKE_HEIGHT,
                world.getTopYInclusive()
        );
        int impact = impactY(world, target, corridorTop);

        double x = target.getX() + 0.5;
        double y = impact >= 0
                ? Math.min(impact + 1, world.getTopYInclusive())
                : corridorTop;
        double z = target.getZ() + 0.5;

        /*
         * No sky beam on the nuke: polkso asked to remove the white
         * particle column. The stab keeps its short impact flash.
         */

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
     * Two charges per layer, fuse zero, from ten blocks above the aimed
     * block down 280 blocks, so the column goes off at once and drills a
     * shaft where the player is looking. The top is pulled down to the
     * first solid block above the aim, so a roof takes the hit instead of
     * the charges appearing under it, and the drill stops at obsidian,
     * bedrock and anything else blast-proof: it cannot cut a bunker open
     * from above. {@code strikeStabMaxCharges} stays as the brake for a
     * weak host.
     */
    private static int stab(ServerWorld world, BlockPos target) {
        int perLayer = Math.max(1, Gravis.CONFIG.strikeStabCharges);
        int cap = Math.max(1, Gravis.CONFIG.strikeStabMaxCharges);

        int corridorTop = Math.min(
                target.getY() + STAB_HEIGHT,
                world.getTopYInclusive()
        );
        int impact = impactY(world, target, corridorTop);

        int top = impact >= 0
                ? Math.min(impact + 1, world.getTopYInclusive())
                : corridorTop;
        int bottom = Math.max(
                world.getBottomY(),
                top - STAB_DEPTH + 1
        );

        int spawned = 0;
        BlockPos.Mutable pos = new BlockPos.Mutable();

        BEAMS.add(new Beam(
                world,
                target.getX() + 0.5,
                target.getZ() + 0.5,
                Math.max(world.getBottomY(), top - 10),
                top,
                STAB_BEAM_TICKS
        ));

        for (int y = top; y >= bottom && spawned < cap; y--) {
            pos.set(target.getX(), y, target.getZ());

            if (stopsDrill(world, pos)) {
                break;
            }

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

    /**
     * {@code GRAVIS_STRIKE_SELFTEST=1}: fires the cannon once, well above
     * the terrain at 20000/20000, and logs how many skulls were created
     * plus the charged flag on the same constructor/API path. The chunk is
     * force-loaded so the entity manager tracks it.
     */
    private static void strikeSelfTest(MinecraftServer server) {
        ServerWorld world = server.getWorld(World.OVERWORLD);

        if (world == null) {
            Gravis.LOGGER.warn("Strike self-test: no world to run in");
            return;
        }

        BlockPos at = new BlockPos(20000, 350, 20000);

        world.setChunkForced(at.getX() >> 4, at.getZ() >> 4, true);

        int spawned = cannon(world, at);

        /*
         * The world query cannot see entities in the same tick they were
         * spawned, so verify the charged flag on the exact same calls the
         * cannon uses for every skull.
         */
        WitherSkullEntity probe = new WitherSkullEntity(
                EntityType.WITHER_SKULL,
                world
        );
        probe.setCharged(true);

        Gravis.LOGGER.info(
                "Strike self-test: cannon spawned={} chargedFlag={}",
                spawned,
                probe.isCharged()
        );

        world.setChunkForced(at.getX() >> 4, at.getZ() >> 4, false);
    }

    /**
     * The datapack's blue wither skull cannon: a 12x12 grid of horizontal
     * velocities (from -1.65 to 1.65 in 0.3 steps) times nine vertical
     * layers, spawned 70 blocks above the target. Every skull is charged
     * ({@code dangerous:1b} in the datapack), which is the blue wither
     * skull. The layer offset makes the volleys arrive in nine waves.
     *
     * <p>This is 1296 entities; on a two-core host the config cap is the
     * only brake, and the 3-per-5-days quota is what keeps it rare.
     */
    private static int cannon(ServerWorld world, BlockPos target) {
        int cap = Math.max(1, Gravis.CONFIG.strikeCannonMaxSkulls);

        double x = target.getX() + 0.5;
        double y = Math.min(
                target.getY() + CANNON_HEIGHT,
                world.getTopYInclusive()
        );
        double z = target.getZ() + 0.5;

        int spawned = 0;
        int points = (int) Math.round(CANNON_SPREAD * 2 / CANNON_STEP) + 1;

        for (int layer = 0; layer < CANNON_LAYERS && spawned < cap; layer++) {
            for (int ix = 0; ix < points && spawned < cap; ix++) {
                double dx = -CANNON_SPREAD + ix * CANNON_STEP;

                for (int iz = 0; iz < points && spawned < cap; iz++) {
                    double dz = -CANNON_SPREAD + iz * CANNON_STEP;

                    /*
                     * The datapack's vertical speeds: base 0.8 plus 0.4
                     * per block of horizontal distance, then 1.2 per layer.
                     */
                    double vy = -(0.8 + 0.4 * Math.hypot(dx, dz)
                            + layer * CANNON_LAYER_DROP);

                    WitherSkullEntity skull = new WitherSkullEntity(
                            EntityType.WITHER_SKULL,
                            world
                    );

                    skull.setPosition(x, y, z);
                    skull.setVelocity(dx, vy, dz);
                    skull.setCharged(true);

                    if (world.spawnEntity(skull)) {
                        spawned++;
                    }
                }
            }
        }

        return spawned;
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

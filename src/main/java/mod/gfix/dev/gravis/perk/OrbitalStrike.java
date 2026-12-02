package mod.gfix.dev.gravis.perk;

import com.mojang.brigadier.context.CommandContext;
import mod.gfix.dev.gravis.Gravis;
import mod.gfix.dev.gravis.compat.LuckPermsCompat;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.event.player.UseBlockCallback;
import net.fabricmc.fabric.api.event.player.UseItemCallback;
import net.minecraft.command.permission.Permission;
import net.minecraft.command.permission.PermissionLevel;
import net.minecraft.component.DataComponentTypes;
import net.minecraft.component.type.NbtComponent;
import net.minecraft.entity.TntEntity;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.nbt.NbtCompound;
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
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.World;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The orbital strike rod: the perk polkso asked for.
 *
 * <p>A fishing rod with our own data component. Right click at a surface
 * up to {@code strikeRange} blocks away and TNT rains on that column. Two
 * flavours, both from the mod polkso saw in a video:
 * <ul>
 *   <li>{@code nuke} вЂ” a ring of TNT falls from above and closes in;</li>
 *   <li>{@code stab} вЂ” a column of TNT drills straight down.</li>
 * </ul>
 *
 * <p>The original mod hardcoded two account names and spawned 687 TNT
 * entities per click, which is a freeze on a two-core server. Here the
 * count, range, cooldown and permission are configuration, every strike is
 * logged, and the caps are deliberately low.
 *
 * <p>The rod is not a registry item: it is a vanilla fishing rod carrying
 * {@code gravis_strike_type}. That keeps the client free of new models and
 * means an old client build can still hold it.
 */
public final class OrbitalStrike {

    private static final String TYPE_KEY = "gravis_strike_type";

    private static final String NUKE = "nuke";
    private static final String STAB = "stab";

    /** Last use per player, in milliseconds. */
    private static final Map<UUID, Long> LAST_USE = new ConcurrentHashMap<>();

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

    private static ItemStack createRod(String type) {
        ItemStack stack = new ItemStack(Items.FISHING_ROD);

        boolean nuke = NUKE.equals(type);

        stack.set(
                DataComponentTypes.CUSTOM_NAME,
                Text.literal(nuke ? "Orbital Nuke" : "Orbital Stab")
                        .formatted(nuke ? Formatting.GOLD : Formatting.RED)
        );

        NbtCompound data = new NbtCompound();
        data.putString(TYPE_KEY, type);
        stack.set(DataComponentTypes.CUSTOM_DATA, NbtComponent.of(data));

        /*
         * Glint is cosmetic and free; it also makes the rod impossible to
         * confuse with a plain fishing rod in a hotbar full of clutter.
         */
        stack.set(DataComponentTypes.ENCHANTMENT_GLINT_OVERRIDE, true);

        return stack;
    }

    private static String rodType(ItemStack stack) {
        if (stack.isEmpty() || !stack.isOf(Items.FISHING_ROD)) {
            return null;
        }

        NbtComponent component = stack.get(DataComponentTypes.CUSTOM_DATA);

        if (component == null) {
            return null;
        }

        NbtCompound data = component.copyNbt();
        String type = data.getString(TYPE_KEY).orElse("");

        return NUKE.equals(type) || STAB.equals(type) ? type : null;
    }

    private static ActionResult useItem(
            net.minecraft.entity.player.PlayerEntity player,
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

        return fire(serverPlayer, serverWorld, type)
                ? ActionResult.SUCCESS
                : ActionResult.FAIL;
    }

    private static ActionResult useBlock(
            net.minecraft.entity.player.PlayerEntity player,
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

        return fire(serverPlayer, serverWorld, type)
                ? ActionResult.SUCCESS
                : ActionResult.FAIL;
    }

    private static boolean fire(
            ServerPlayerEntity player,
            ServerWorld world,
            String type
    ) {
        if (!mayUse(player)) {
            player.sendMessage(
                    Text.literal("You do not have the orbital strike perk."),
                    true
            );
            return false;
        }

        long now = System.currentTimeMillis();
        long cooldown = Math.max(0, Gravis.CONFIG.strikeCooldownSeconds) * 1000L;
        Long last = LAST_USE.get(player.getUuid());

        if (last != null && now - last < cooldown) {
            long left = (cooldown - (now - last) + 999) / 1000;
            player.sendMessage(
                    Text.literal("Strike recharging: " + left + "s"),
                    true
            );
            return false;
        }

        BlockPos target = findTarget(
                world,
                player.getEyePos(),
                player.getRotationVec(1.0F)
        );

        if (target == null) {
            player.sendMessage(Text.literal("No target in range"), true);
            return false;
        }

        LAST_USE.put(player.getUuid(), now);

        int spawned = NUKE.equals(type)
                ? nuke(world, target)
                : stab(world, target);

        if (spawned == 0) {
            player.sendMessage(Text.literal("Nothing to hit there"), true);
            return false;
        }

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
     * March along the view ray and return the first non-air block. Stops
     * at an unloaded chunk instead of loading the world from a click.
     */
    private static BlockPos findTarget(
            ServerWorld world,
            Vec3d start,
            Vec3d direction
    ) {
        double range = Math.max(1.0, Gravis.CONFIG.strikeRange);

        for (double distance = 0.0; distance <= range; distance += 0.5) {
            Vec3d point = start.add(direction.multiply(distance));

            int x = (int) Math.floor(point.x);
            int y = (int) Math.floor(point.y);
            int z = (int) Math.floor(point.z);

            if (!world.getChunkManager().isChunkLoaded(x >> 4, z >> 4)) {
                return null;
            }

            BlockPos pos = new BlockPos(x, y, z);

            if (world.isOutOfHeightLimit(pos)) {
                continue;
            }

            if (!world.getBlockState(pos).isAir()) {
                return pos;
            }
        }

        return null;
    }

    private static int nuke(ServerWorld world, BlockPos target) {
        int cap = Math.max(1, Gravis.CONFIG.strikeMaxTnt);

        /*
         * Four rings, radius 3 to 12. If the cap is lower than the number
         * of charges the rings would hold, shrink every ring by the same
         * fraction instead of filling the inner ones and leaving the outer
         * one as a few stray charges.
         */
        int rings = 4;
        int[] sizes = new int[rings];
        int total = 0;

        for (int i = 0; i < rings; i++) {
            sizes[i] = (int) Math.ceil(Math.PI * 2 * (3 * (i + 1)));
            total += sizes[i];
        }

        int spawned = 0;

        for (int i = 0; i < rings && spawned < cap; i++) {
            int radius = 3 * (i + 1);
            int count = cap >= total
                    ? sizes[i]
                    : Math.max(1, (int) Math.round((double) sizes[i] * cap / total));

            count = Math.min(count, cap - spawned);

            double speed = radius * 0.02 / (1.0 - Math.pow(0.98, 60.0));

            for (int j = 0; j < count; j++) {
                double angle = Math.PI * 2 * j / count;

                TntEntity tnt = new TntEntity(
                        world,
                        target.getX() + 0.5,
                        target.getY() + 40.0,
                        target.getZ() + 0.5,
                        null
                );

                tnt.setVelocity(
                        speed * Math.cos(angle),
                        0.0,
                        speed * Math.sin(angle)
                );
                tnt.setFuse(60 + world.getRandom().nextInt(20));
                world.spawnEntity(tnt);
                spawned++;
            }
        }

        return spawned;
    }

    private static int stab(ServerWorld world, BlockPos target) {
        /*
         * A vertical column of charges that goes off at once: the original
         * drilled from the top of the world to bedrock, which is 384
         * explosions on one tick. Twenty-four is enough to punch a shaft
         * and stays readable in the log.
         */
        int count = Math.max(1, Math.min(Gravis.CONFIG.strikeMaxTnt, 24));

        for (int i = 0; i < count; i++) {
            TntEntity tnt = new TntEntity(
                    world,
                    target.getX() + 0.5,
                    target.getY() + 24.0 - i,
                    target.getZ() + 0.5,
                    null
            );

            tnt.setVelocity(0.0, 0.0, 0.0);
            tnt.setFuse(2);
            world.spawnEntity(tnt);
        }

        return count;
    }
}

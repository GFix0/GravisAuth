package mod.gfix.dev.gravis.perk;

import com.mojang.brigadier.arguments.DoubleArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.context.CommandContext;
import mod.gfix.dev.gravis.Gravis;
import mod.gfix.dev.gravis.world.EndGate;
import mod.gfix.dev.gravis.world.wasteland.Wasteland;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.minecraft.entity.player.PlayerInventory;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.registry.RegistryKey;
import net.minecraft.registry.RegistryKeys;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.command.CommandManager;
import net.minecraft.server.command.ServerCommandSource;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.text.Text;
import net.minecraft.util.Formatting;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.TeleportTarget;
import net.minecraft.world.World;

import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Paid teleport to any coordinates and dimension: {@code /ptp}.
 *
 * <p>The cost is an ender pearl, consumed only after every check passed,
 * so a refused teleport never eats one. The command is deliberately not
 * called {@code /tp}: vanilla already owns that name, and a perk must not
 * change what an operator's {@code /tp} does.
 *
 * <p>Guards:
 * <ul>
 *   <li>another player hit the holder within {@code pvpLockSeconds}
 *       (default 60) - no escaping a fight;</li>
 *   <li>a short cooldown (default 10s) so a pearl is not a chunk-loading
 *       lever;</li>
 *   <li>the End gate, so the perk cannot do what the sealed portal
 *       refuses;</li>
 *   <li>the Wasteland for anyone but its owner;</li>
 *   <li>the world's build height, which here is 960 blocks tall.</li>
 * </ul>
 */
public final class TeleportPerk {

    public static final String ID = "teleport";

    public static final int DEFAULT_PEARL_COST = 1;
    public static final int DEFAULT_LOCK_SECONDS = 60;
    public static final int DEFAULT_COOLDOWN_SECONDS = 10;

    private static final Map<UUID, Long> COOLDOWN =
            new ConcurrentHashMap<>();

    private TeleportPerk() {
    }

    public static void initialize() {
        CommandRegistrationCallback.EVENT.register(
                (dispatcher, registryAccess, environment) ->
                        dispatcher.register(
                                CommandManager.literal("ptp")
                                        .then(CommandManager.argument(
                                                        "x",
                                                        DoubleArgumentType.doubleArg()
                                                )
                                                .then(CommandManager.argument(
                                                                "y",
                                                                DoubleArgumentType.doubleArg()
                                                        )
                                                        .then(CommandManager.argument(
                                                                        "z",
                                                                        DoubleArgumentType.doubleArg()
                                                                )
                                                                .executes(context ->
                                                                        use(context, null))
                                                                .then(CommandManager.argument(
                                                                                "world",
                                                                                StringArgumentType.word()
                                                                        )
                                                                        .executes(context ->
                                                                                use(
                                                                                        context,
                                                                                        StringArgumentType.getString(
                                                                                                context,
                                                                                                "world"
                                                                                        )
                                                                                ))))))
                        )
        );
    }

    static int lockSeconds(ServerPlayerEntity player) {
        return PerkRegistry.intSetting(
                player,
                ID,
                "pvpLockSeconds",
                DEFAULT_LOCK_SECONDS
        );
    }

    private static int use(
            CommandContext<ServerCommandSource> context,
            String dimension
    ) {
        ServerCommandSource source = context.getSource();
        ServerPlayerEntity player;

        try {
            player = source.getPlayerOrThrow();
        } catch (Exception exception) {
            source.sendError(Text.literal("Run this in game."));
            return 0;
        }

        if (!Gravis.CONFIG.perksEnabled
                || !PerkRegistry.has(player, ID)) {
            source.sendError(Text.literal(
                    "You do not have the teleport perk."
            ));
            return 0;
        }

        int lock = lockSeconds(player);
        int left = PvpLock.remaining(player, lock);

        if (left > 0) {
            source.sendError(Text.literal(
                    "PvP lock: teleport is off for " + left + "s."
            ));
            return 0;
        }

        long now = System.currentTimeMillis();
        Long ready = COOLDOWN.get(player.getUuid());

        if (ready != null && now < ready) {
            source.sendError(Text.literal(
                    "Wait " + ((ready - now + 999L) / 1000L) + "s."
            ));
            return 0;
        }

        double x = DoubleArgumentType.getDouble(context, "x");
        double y = DoubleArgumentType.getDouble(context, "y");
        double z = DoubleArgumentType.getDouble(context, "z");

        ServerWorld world = dimension == null
                ? player.getEntityWorld()
                : resolve(source.getServer(), dimension);

        if (world == null) {
            source.sendError(Text.literal(
                    "Unknown world '" + dimension
                            + "'. Use overworld, the_nether, the_end"
                            + " or a full world id."
            ));
            return 0;
        }

        if (world.getRegistryKey().equals(World.END)
                && EndGate.isClosed()
                && !EndGate.canBypass(player)) {
            EndGate.notifyBlocked(player);
            source.sendError(Text.literal("The End is sealed."));
            return 0;
        }

        if (world.getRegistryKey().equals(World.OVERWORLD)
                && y < Wasteland.ROOF_Y
                && !Wasteland.isOwner(player)) {
            source.sendError(Text.literal("The Wasteland is private."));
            return 0;
        }

        double minY = world.getBottomY() + 1;
        double maxY = world.getTopYInclusive() - 1;

        if (y < minY || y > maxY) {
            source.sendError(Text.literal(
                    "Y must be between " + (int) minY + " and "
                            + (int) maxY + " in "
                            + world.getRegistryKey().getValue() + "."
            ));
            return 0;
        }

        int cost = PerkRegistry.intSetting(
                player,
                ID,
                "pearlCost",
                DEFAULT_PEARL_COST
        );

        if (cost > 0 && !takePearls(player, cost)) {
            source.sendError(Text.literal(
                    "You need " + cost + " ender pearl"
                            + (cost == 1 ? "" : "s") + "."
            ));
            return 0;
        }

        /*
         * TeleportTarget, not the raw teleport call: it handles the
         * dimension change, the chunk ticket and the client packet in
         * one place, which is also how the End portal moves a player.
         */
        player.teleportTo(new TeleportTarget(
                world,
                new Vec3d(x, y, z),
                Vec3d.ZERO,
                player.getYaw(),
                player.getPitch(),
                TeleportTarget.NO_OP
        ));

        player.fallDistance = 0.0F;

        int cooldown = PerkRegistry.intSetting(
                player,
                ID,
                "cooldownSeconds",
                DEFAULT_COOLDOWN_SECONDS
        );

        if (cooldown > 0) {
            COOLDOWN.put(player.getUuid(), now + cooldown * 1000L);
        }

        Gravis.LOGGER.info(
                "Perk teleport: {} -> {} {} {} {}",
                player.getGameProfile().name(),
                world.getRegistryKey().getValue(),
                x,
                y,
                z
        );

        player.sendMessage(
                Text.literal(
                        "Teleported to " + format(x) + ", " + format(y)
                                + ", " + format(z) + " in "
                                + world.getRegistryKey().getValue()
                                + (cost > 0
                                ? " (-" + cost + " pearl"
                                        + (cost == 1 ? "" : "s") + ")"
                                : "")
                ).formatted(Formatting.AQUA),
                true
        );

        return 1;
    }

    private static ServerWorld resolve(
            MinecraftServer server,
            String raw
    ) {
        String value = raw.trim().toLowerCase(Locale.ROOT);

        value = switch (value) {
            case "overworld", "world", "ow" -> "minecraft:overworld";
            case "nether", "the_nether", "n" -> "minecraft:the_nether";
            case "end", "the_end", "e" -> "minecraft:the_end";
            default -> value.contains(":") ? value : "minecraft:" + value;
        };

        Identifier id = Identifier.tryParse(value);

        if (id == null) {
            return null;
        }

        return server.getWorld(RegistryKey.of(RegistryKeys.WORLD, id));
    }

    private static boolean takePearls(
            ServerPlayerEntity player,
            int cost
    ) {
        PlayerInventory inventory = player.getInventory();
        int have = 0;

        for (int slot = 0; slot < inventory.size(); slot++) {
            ItemStack stack = inventory.getStack(slot);

            if (stack.isOf(Items.ENDER_PEARL)) {
                have += stack.getCount();
            }
        }

        if (have < cost) {
            return false;
        }

        int left = cost;

        for (int slot = 0; slot < inventory.size() && left > 0; slot++) {
            ItemStack stack = inventory.getStack(slot);

            if (!stack.isOf(Items.ENDER_PEARL)) {
                continue;
            }

            int take = Math.min(left, stack.getCount());
            stack.decrement(take);
            left -= take;

            if (stack.isEmpty()) {
                inventory.setStack(slot, ItemStack.EMPTY);
            }
        }

        return true;
    }

    private static String format(double value) {
        return String.format(Locale.ROOT, "%.1f", value);
    }
}

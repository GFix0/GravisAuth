package mod.gfix.dev.gravis.perk;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.suggestion.SuggestionProvider;
import mod.gfix.dev.gravis.Gravis;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.minecraft.command.CommandRegistryAccess;
import net.minecraft.item.BlockItem;
import net.minecraft.item.Item;
import net.minecraft.item.ItemGroup;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.registry.Registries;
import net.minecraft.resource.featuretoggle.FeatureSet;
import net.minecraft.server.command.CommandManager;
import net.minecraft.server.command.ServerCommandSource;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.text.Text;
import net.minecraft.util.Formatting;
import net.minecraft.util.Identifier;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Building materials on demand: {@code /blocks <block> [count]}.
 *
 * <p>The perk exists so a builder does not spend a season mining, without
 * handing out creative mode. The holder stays in survival, so the command
 * can only add <em>placeable blocks</em> to the inventory - no items, no
 * tools, no NBT, no creative menu.
 *
 * <p>What counts as a "building block" is not a hand-written list of every
 * item in the game (that list would rot on the first update). The allow
 * set is read from three vanilla creative tabs - Building Blocks, Colored
 * Blocks and Natural Blocks - at runtime, then filtered by a short deny
 * list in {@code config/gravis-blocks.json}. Deny always wins. Colored
 * Blocks is not optional: concrete, wool and terracotta are not in the
 * Building tab.
 *
 * <p>Everything the tabs do not contain (ores, storage blocks, spawners,
 * technical blocks, operator items) is refused by the tab filter, and the
 * deny list covers the handful that do sit in those tabs but would still
 * be worth more as a resource than as a wall.
 *
 * <p>Every use is logged. The perk is revoked with
 * {@code /perks revoke <player> blocks}; there is no restart and no
 * world data involved.
 */
public final class BlocksPerk {

    public static final String ID = "blocks";

    /** One stack, so a forgotten count argument is not a shulker. */
    public static final int DEFAULT_COUNT = 64;

    /** 36 stacks; a fat-finger guard, not a budget. */
    public static final int MAX_COUNT = 64 * 36;

    private static final Path FILE =
            Path.of("config", "gravis-blocks.json");

    private static final Gson GSON = new GsonBuilder()
            .setPrettyPrinting()
            .disableHtmlEscaping()
            .create();

    private static final List<String> DEFAULT_TABS = List.of(
            "building_blocks",
            "colored_blocks",
            "natural_blocks"
    );

    /**
     * Ids (or {@code *_suffix} / {@code prefix_*}) that are refused even
     * though their tab allows them. Kept short and readable on purpose:
     * storage blocks, ores, and the three "portable resource" blocks.
     */
    private static final List<String> DEFAULT_DENY = List.of(
            // ores, including every deepslate variant
            "*_ore",
            "minecraft:ancient_debris",
            "minecraft:raw_copper_block",
            "minecraft:raw_gold_block",
            "minecraft:raw_iron_block",

            // storage blocks: nine ingots or gems in one slot
            "minecraft:coal_block",
            "minecraft:copper_block",
            "minecraft:diamond_block",
            "minecraft:emerald_block",
            "minecraft:gold_block",
            "minecraft:iron_block",
            "minecraft:lapis_block",
            "minecraft:netherite_block",
            "minecraft:redstone_block",
            "minecraft:amethyst_block",

            // not a building material, or a farm in a box
            "minecraft:bedrock",
            "minecraft:reinforced_deepslate",
            "minecraft:budding_amethyst",
            "minecraft:large_amethyst_bud",
            "minecraft:medium_amethyst_bud",
            "minecraft:small_amethyst_bud",
            "minecraft:amethyst_cluster",
            "minecraft:sculk_catalyst",
            "minecraft:sculk_shrieker",
            "minecraft:sponge",
            "minecraft:wet_sponge",
            "minecraft:sniffer_egg"
    );

    /** Registry access handed to the command registration, used for the tabs. */
    private static CommandRegistryAccess lookup;

    private static Rules rules;

    /** The computed allow set; {@code null} until the first use or reload. */
    private static Set<Item> allowed;

    private static final SuggestionProvider<ServerCommandSource>
            BLOCK_SUGGESTIONS = (context, builder) -> {
        Set<Item> set = allowedBlocks();

        if (!set.isEmpty()) {
            String typed = builder.getRemainingLowerCase();
            List<String> ids = new ArrayList<>(set.size());

            for (Item item : set) {
                ids.add(Registries.ITEM.getId(item).toString());
            }

            Collections.sort(ids);

            for (String id : ids) {
                if (typed.isEmpty() || id.startsWith(typed)) {
                    builder.suggest(id);
                }
            }
        }

        return builder.buildFuture();
    };

    private BlocksPerk() {
    }

    public static void initialize() {
        CommandRegistrationCallback.EVENT.register(
                (dispatcher, registryAccess, environment) -> {
                    lookup = registryAccess;

                    dispatcher.register(
                            CommandManager.literal("blocks")
                                    .then(CommandManager.argument(
                                                    "block",
                                                    StringArgumentType.word()
                                            )
                                            .suggests(BLOCK_SUGGESTIONS)
                                            .executes(context -> give(
                                                    context.getSource(),
                                                    StringArgumentType.getString(
                                                            context,
                                                            "block"
                                                    ),
                                                    -1
                                            ))
                                            .then(CommandManager.argument(
                                                            "count",
                                                            IntegerArgumentType
                                                                    .integer(
                                                                            1,
                                                                            MAX_COUNT
                                                                    )
                                                    )
                                                    .executes(context -> give(
                                                            context.getSource(),
                                                            StringArgumentType.getString(
                                                                    context,
                                                                    "block"
                                                            ),
                                                            IntegerArgumentType.getInteger(
                                                                    context,
                                                                    "count"
                                                            )
                                                    ))))
                    );
                }
        );

        /*
         * Warm the allow set once the server is up, so the log line and
         * the tab read happen at start, not on the holder's first command.
         */
        ServerLifecycleEvents.SERVER_STARTED.register(
                server -> allowedBlocks()
        );
    }

    /** Drops the cached allow set so a config edit is picked up by /perks reload. */
    public static void reload() {
        rules = null;
        allowed = null;
    }

    /** How many blocks the perk would hand out right now; used by tests. */
    public static int allowedCount() {
        return allowedBlocks().size();
    }

    /* ---------------------------------------------------------------- */
    /* The command                                                      */
    /* ---------------------------------------------------------------- */

    private static int give(
            ServerCommandSource source,
            String raw,
            int requested
    ) {
        ServerPlayerEntity player = source.getPlayer();

        if (player == null) {
            source.sendError(Text.literal("Run this in game."));
            return 0;
        }

        if (!PerkRegistry.has(player, ID)) {
            source.sendError(Text.literal(
                    "You do not have the blocks perk."
            ));
            return 0;
        }

        Item item = resolve(raw);

        if (item == null) {
            source.sendError(Text.literal(
                    "Unknown block '" + raw + "'."
            ));
            return 0;
        }

        if (!(item instanceof BlockItem)) {
            source.sendError(Text.literal(
                    "'" + raw + "' is not a block. This perk only gives"
                            + " blocks."
            ));
            return 0;
        }

        Set<Item> set = allowedBlocks();

        if (!set.contains(item)) {
            source.sendError(Text.literal(
                    Registries.ITEM.getId(item) + " is not a building"
                            + " material. Ask an admin to add it to"
                            + " config/gravis-blocks.json."
            ));
            return 0;
        }

        int count = requested > 0
                ? requested
                : PerkRegistry.intSetting(
                        player,
                        ID,
                        "count",
                        DEFAULT_COUNT
                );

        count = Math.max(1, Math.min(count, MAX_COUNT));

        give(player, item, count);

        Gravis.LOGGER.info(
                "Perk blocks: {} {} x{}",
                player.getGameProfile().name(),
                Registries.ITEM.getId(item),
                count
        );

        player.sendMessage(
                Text.literal(
                        "Gave " + count + " " + item.getName().getString()
                ).formatted(Formatting.AQUA),
                true
        );

        return count;
    }

    private static void give(
            ServerPlayerEntity player,
            Item item,
            int count
    ) {
        int left = count;

        while (left > 0) {
            int size = Math.min(left, item.getMaxCount());

            /*
             * offerOrDrop, not insertStack: a full inventory must not
             * silently eat the request. The stack lands on the ground.
             */
            player.getInventory().offerOrDrop(new ItemStack(item, size));

            left -= size;
        }
    }

    private static Item resolve(String raw) {
        String value = raw.trim().toLowerCase(Locale.ROOT);

        Identifier id = Identifier.tryParse(
                value.contains(":") ? value : "minecraft:" + value
        );

        if (id == null) {
            return null;
        }

        Item item = Registries.ITEM.get(id);

        return item == Items.AIR ? null : item;
    }

    /* ---------------------------------------------------------------- */
    /* The allow set                                                    */
    /* ---------------------------------------------------------------- */

    /**
     * Reads the vanilla tabs once. {@code updateEntries} is the same call
     * the creative screen makes; on a dedicated server nothing fills the
     * stacks otherwise, which is why it is called here.
     */
    private static synchronized Set<Item> allowedBlocks() {
        if (allowed != null) {
            return allowed;
        }

        Set<Item> set = new HashSet<>();

        if (lookup == null) {
            /*
             * Too early (no command registration yet). Do not cache the
             * empty set: the warm-up on SERVER_STARTED comes right after.
             */
            return Set.of();
        }

        Rules config = rules();
        FeatureSet features = lookup.getEnabledFeatures();
        ItemGroup.DisplayContext context =
                new ItemGroup.DisplayContext(features, true, lookup);

        for (String tab : config.tabs) {
            Identifier tabId = Identifier.tryParse(
                    tab.contains(":") ? tab : "minecraft:" + tab
            );

            ItemGroup group = tabId == null
                    ? null
                    : Registries.ITEM_GROUP.get(tabId);

            if (group == null) {
                Gravis.LOGGER.warn(
                        "Blocks perk: unknown creative tab '{}', skipped.",
                        tab
                );
                continue;
            }

            try {
                group.updateEntries(context);
            } catch (RuntimeException exception) {
                Gravis.LOGGER.error(
                        "Blocks perk: could not read tab '{}'.",
                        tab,
                        exception
                );
                continue;
            }

            for (ItemStack stack : group.getDisplayStacks()) {
                Item item = stack.getItem();

                if (item instanceof BlockItem && !isDenied(config, item)) {
                    set.add(item);
                }
            }
        }

        for (String extra : config.allow) {
            Identifier id = Identifier.tryParse(extra.trim());

            if (id == null) {
                continue;
            }

            Item item = Registries.ITEM.get(id);

            if (item != Items.AIR
                    && item instanceof BlockItem
                    && !isDenied(config, item)) {
                set.add(item);
            }
        }

        allowed = set;

        Gravis.LOGGER.info(
                "Blocks perk: {} block(s) allowed from {} tab(s).",
                set.size(),
                config.tabs.size()
        );

        return set;
    }

    private static boolean isDenied(Rules config, Item item) {
        String full = Registries.ITEM.getId(item).toString();

        for (String raw : config.deny) {
            String pattern = raw == null ? "" : raw.trim();

            if (pattern.isEmpty()) {
                continue;
            }

            if (pattern.startsWith("*")) {
                if (full.endsWith(pattern.substring(1))) {
                    return true;
                }
            } else if (pattern.endsWith("*")) {
                if (full.startsWith(
                        pattern.substring(0, pattern.length() - 1)
                )) {
                    return true;
                }
            } else if (pattern.equals(full)) {
                return true;
            }
        }

        return false;
    }

    /* ---------------------------------------------------------------- */
    /* Config                                                           */
    /* ---------------------------------------------------------------- */

    private static Rules rules() {
        if (rules != null) {
            return rules;
        }

        if (!Files.exists(FILE)) {
            writeDefault();
        }

        try (Reader reader = Files.newBufferedReader(FILE)) {
            Rules loaded = GSON.fromJson(reader, Rules.class);

            if (loaded != null) {
                rules = loaded.normalised();
                return rules;
            }
        } catch (Exception exception) {
            Gravis.LOGGER.error(
                    "Could not read {}; the blocks perk uses the defaults.",
                    FILE,
                    exception
            );
        }

        rules = new Rules();
        return rules;
    }

    private static void writeDefault() {
        try {
            Files.createDirectories(FILE.getParent());

            try (Writer writer = Files.newBufferedWriter(FILE)) {
                GSON.toJson(new Rules(), writer);
            }

            Gravis.LOGGER.info("Created {}.", FILE);
        } catch (IOException exception) {
            Gravis.LOGGER.error("Could not create {}", FILE, exception);
        }
    }

    private static final class Rules {
        List<String> tabs = new ArrayList<>(DEFAULT_TABS);
        List<String> deny = new ArrayList<>(DEFAULT_DENY);
        List<String> allow = new ArrayList<>();

        Rules normalised() {
            if (tabs == null || tabs.isEmpty()) {
                tabs = new ArrayList<>(DEFAULT_TABS);
            }

            if (deny == null) {
                deny = new ArrayList<>(DEFAULT_DENY);
            }

            if (allow == null) {
                allow = new ArrayList<>();
            }

            return this;
        }
    }
}

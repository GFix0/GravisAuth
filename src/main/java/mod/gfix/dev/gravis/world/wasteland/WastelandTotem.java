package mod.gfix.dev.gravis.world.wasteland;

import mod.gfix.dev.gravis.Gravis;
import net.fabricmc.fabric.api.entity.event.v1.ServerPlayerEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.minecraft.component.DataComponentTypes;
import net.minecraft.component.type.DeathProtectionComponent;
import net.minecraft.entity.damage.DamageSource;
import net.minecraft.entity.effect.StatusEffectInstance;
import net.minecraft.entity.effect.StatusEffects;
import net.minecraft.entity.player.PlayerInventory;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.registry.Registries;
import net.minecraft.registry.Registry;
import net.minecraft.registry.RegistryKey;
import net.minecraft.registry.RegistryKeys;
import net.minecraft.registry.tag.DamageTypeTags;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.text.Text;
import net.minecraft.util.Formatting;
import net.minecraft.util.Identifier;
import net.minecraft.util.Rarity;

/**
 * The Totem of Wasteland and its curse.
 *
 * <p>The item is deliberately not a vanilla death protector: vanilla
 * consumes the totem and there is no hook between "found it" and
 * "decremented the stack". A plain item plus
 * {@link ServerPlayerEvents#ALLOW_DEATH} gives the owner a totem that
 * survives the pop and only goes on a three-minute cooldown.
 *
 * <p>Death is also the one moment the inventory is scattered, so the
 * owner's totem is lifted out before {@code PlayerInventory#dropAll}
 * runs and marked pending in the wasteland store. It is handed back on
 * the next join or respawn, which also survives a restart while the
 * death screen is up.
 */
public final class WastelandTotem {

    public static final RegistryKey<Item> KEY = RegistryKey.of(
            RegistryKeys.ITEM,
            Identifier.of("gravis", "totem_of_wasteland")
    );

    public static final Item TOTEM = Registry.register(
            Registries.ITEM,
            KEY,
            new Item(new Item.Settings()
                    .registryKey(KEY)
                    .maxCount(1)
                    .rarity(Rarity.EPIC)
                    .fireproof())
    );

    private static final Identifier CURSE = Identifier.of(
            "gravis",
            "curse_of_wasteland"
    );

    private static final int COOLDOWN_TICKS = 20 * 60 * 3;
    private static final long COOLDOWN_MILLIS = 3L * 60L * 1000L;

    private WastelandTotem() {
    }

    public static void initialize() {
        ServerPlayerEvents.ALLOW_DEATH.register(WastelandTotem::allowDeath);
        ServerTickEvents.END_WORLD_TICK.register(WastelandTotem::tick);
    }

    /**
     * Loads this class on the client as well, which runs the static
     * {@link #TOTEM} registration above.
     *
     * <p>The item is a static registry entry: the server sends its
     * registry to the client during the configuration phase, and Fabric
     * disconnects a client that is missing an entry before Gravis can
     * send its challenge. The event hooks stay in {@link #initialize()},
     * which only a dedicated server calls.
     */
    public static void register() {
        // The static TOTEM field does the work.
    }

    /* ---------------------------------------------------------------- */
    /* The item                                                         */
    /* ---------------------------------------------------------------- */

    public static ItemStack create(MinecraftServer server) {
        ItemStack stack = new ItemStack(TOTEM);

        stack.set(DataComponentTypes.ENCHANTMENT_GLINT_OVERRIDE, true);

        try {
            var enchantments = server.getRegistryManager()
                    .getOrThrow(RegistryKeys.ENCHANTMENT);

            stack.addEnchantment(
                    enchantments.getOrThrow(RegistryKey.of(
                            RegistryKeys.ENCHANTMENT,
                            CURSE
                    )),
                    1
            );
        } catch (Exception exception) {
            Gravis.LOGGER.error(
                    "Could not apply the Curse of Wasteland; is the datapack loaded?",
                    exception
            );
        }

        return stack;
    }

    public static void give(ServerPlayerEntity player) {
        /*
         * Idempotent: the owner must never end up with two totems if a
         * grant is retried, and the item is capped at one by design.
         */
        if (!find(player).isEmpty()) {
            return;
        }

        ItemStack stack = create(player.getEntityWorld().getServer());

        if (!player.getInventory().insertStack(stack)) {
            player.dropItem(stack, false);
        }

        player.sendMessage(
                Text.literal("The Totem of Wasteland settles in your pack.")
                        .formatted(Formatting.DARK_PURPLE),
                false
        );
    }

    public static boolean isTotem(ItemStack stack) {
        return !stack.isEmpty() && stack.isOf(TOTEM);
    }

    /** The totem anywhere in the inventory, or {@link ItemStack#EMPTY}. */
    public static ItemStack find(ServerPlayerEntity player) {
        PlayerInventory inventory = player.getInventory();

        for (int slot = 0; slot < inventory.size(); slot++) {
            ItemStack stack = inventory.getStack(slot);

            if (isTotem(stack)) {
                return stack;
            }
        }

        return ItemStack.EMPTY;
    }

    /* ---------------------------------------------------------------- */
    /* Death                                                            */
    /* ---------------------------------------------------------------- */

    private static boolean allowDeath(
            ServerPlayerEntity player,
            DamageSource source,
            float amount
    ) {
        if (!Gravis.CONFIG.wastelandEnabled
                || source.isIn(DamageTypeTags.BYPASSES_INVULNERABILITY)) {
            return true;
        }

        ItemStack stack = find(player);

        if (stack.isEmpty()
                || onCooldown(player)
                || player.getItemCooldownManager().isCoolingDown(stack)) {
            return true;
        }

        player.setHealth(1.0F);
        DeathProtectionComponent.TOTEM_OF_UNDYING.applyDeathEffects(
                stack,
                player
        );
        player.getEntityWorld().sendEntityStatus(player, (byte) 35);
        markCooldown(player);
        player.getItemCooldownManager().set(stack, COOLDOWN_TICKS);

        player.sendMessage(
                Text.literal("The Totem of Wasteland refuses to let you go.")
                        .formatted(Formatting.LIGHT_PURPLE),
                true
        );

        return false;
    }

    /**
     * The cooldown lives in the wasteland store, not only in the
     * transient cooldown manager: the manager is not saved and the totem
     * stack is rebuilt when it is handed back after a death, so either
     * one alone would reset the three minutes.
     */
    private static boolean onCooldown(ServerPlayerEntity player) {
        return System.currentTimeMillis() < Wasteland.totemCooldownUntil(
                player.getUuidAsString()
        );
    }

    private static void markCooldown(ServerPlayerEntity player) {
        Wasteland.markTotemCooldown(
                player.getUuidAsString(),
                System.currentTimeMillis() + COOLDOWN_MILLIS
        );
    }

    /**
     * Puts the item-cooldown overlay back after a relog, so the owner can
     * see the totem is still resting even though the manager was reset.
     */
    public static void restoreCooldown(ServerPlayerEntity player) {
        ItemStack stack = find(player);

        if (stack.isEmpty()) {
            return;
        }

        long remaining = Wasteland.totemCooldownUntil(
                player.getUuidAsString()
        ) - System.currentTimeMillis();

        if (remaining > 0L) {
            player.getItemCooldownManager().set(
                    stack,
                    (int) Math.max(1L, remaining / 50L)
            );
        }
    }

    /**
     * Called from the {@code PlayerInventory#dropAll} mixin, before the
     * inventory is scattered. Only the owner gets the totem back; anybody
     * else who took it loses it like any other item.
     */
    public static void stashOnDeath(ServerPlayerEntity player) {
        if (!Wasteland.isOwner(player)) {
            return;
        }

        PlayerInventory inventory = player.getInventory();
        boolean found = false;

        for (int slot = 0; slot < inventory.size(); slot++) {
            if (isTotem(inventory.getStack(slot))) {
                inventory.setStack(slot, ItemStack.EMPTY);
                found = true;
            }
        }

        if (found) {
            Wasteland.markTotemPending(player.getUuidAsString());
        }
    }

    /* ---------------------------------------------------------------- */
    /* The curse                                                        */
    /* ---------------------------------------------------------------- */

    private static void tick(ServerWorld world) {
        if (!Gravis.CONFIG.wastelandEnabled
                || world.getTime() % 20L != 0L) {
            return;
        }

        for (ServerPlayerEntity player : world.getPlayers()) {
            if (player.isSpectator() || find(player).isEmpty()) {
                continue;
            }

            if (Wasteland.isOwner(player)) {
                continue;
            }

            curse(player);
        }
    }

    private static void curse(ServerPlayerEntity player) {
        StatusEffectInstance darkness = player.getStatusEffect(
                StatusEffects.DARKNESS
        );

        if (darkness == null || darkness.getDuration() < 40) {
            player.addStatusEffect(new StatusEffectInstance(
                    StatusEffects.DARKNESS,
                    100,
                    0,
                    true,
                    false,
                    true
            ));
        }

        StatusEffectInstance wither = player.getStatusEffect(
                StatusEffects.WITHER
        );

        if (wither == null || wither.getDuration() < 40) {
            player.addStatusEffect(new StatusEffectInstance(
                    StatusEffects.WITHER,
                    100,
                    0,
                    true,
                    true,
                    true
            ));
        }
    }
}

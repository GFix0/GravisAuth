package mod.gfix.dev.gravis.client;

import mod.gfix.dev.gravis.world.wasteland.GravisWastelandPayload;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.minecraft.client.MinecraftClient;
import net.minecraft.world.World;

/**
 * The client half of the wasteland: remembers whether the local player
 * owns the place, so the debug HUD can hide the coordinates from
 * everybody else.
 *
 * <p>The Wasteland is the bottom of the Overworld, not a dimension, so
 * membership is a depth: everything below y=-64 is the Wasteland. The
 * owner flag is a LuckPerms node and only the server can read it; it
 * arrives on {@code gravis:wasteland} on join and whenever the player
 * changes world.
 */
public final class WastelandClient {

    /** The Overworld floor; everything below is the Wasteland. */
    public static final int ROOF_Y = -64;

    private static boolean owner;

    private WastelandClient() {
    }

    /**
     * Registers the payload type on the client. The server registers the
     * same type in {@code Wasteland.initialize()}, which no longer runs
     * on a client, and a receiver cannot be registered without it.
     */
    public static synchronized void registerPayload() {
        PayloadTypeRegistry.playS2C().register(
                GravisWastelandPayload.TYPE,
                GravisWastelandPayload.CODEC
        );
    }

    public static void setOwner(boolean value) {
        owner = value;
    }

    public static void clear() {
        owner = false;
    }

    /**
     * True when the local player is in the Overworld under the floor.
     * Membership is a depth, not a dimension, but other dimensions can
     * go that low too, so the world key is checked as well.
     */
    public static boolean inWasteland() {
        MinecraftClient client = MinecraftClient.getInstance();

        return client != null
                && client.world != null
                && client.player != null
                && client.world.getRegistryKey().equals(World.OVERWORLD)
                && client.player.getY() < ROOF_Y;
    }

    /** True when the local player is the owner and is in the Wasteland. */
    public static boolean ownerInWasteland() {
        return owner && inWasteland();
    }

    /**
     * True when the local player is under the Overworld floor and is not
     * the owner. Checked against the player's own position because there
     * is no separate world to key on any more.
     */
    public static boolean hideCoordinates() {
        if (owner) {
            return false;
        }

        MinecraftClient client = MinecraftClient.getInstance();

        return client != null
                && client.player != null
                && client.player.getY() < ROOF_Y;
    }
}

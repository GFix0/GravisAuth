package mod.gfix.dev.gravis.client;

import net.minecraft.client.MinecraftClient;
import net.minecraft.util.Identifier;
import net.minecraft.world.World;

/**
 * The client half of the wasteland: remembers whether the local player
 * owns the dimension, so the debug HUD can hide the coordinates from
 * everybody else, and whether the next loading screen is a wasteland
 * entry, so the transition can be painted as one continuous fall.
 *
 * <p>The owner flag is a LuckPerms node and only the server can read it;
 * it arrives on {@code gravis:wasteland} on join and whenever the player
 * changes dimension.
 */
public final class WastelandClient {

    private static final Identifier WASTELAND =
            Identifier.of("gravis", "wasteland");

    private static boolean owner;
    private static boolean loading;

    private WastelandClient() {
    }

    public static void setOwner(boolean value) {
        owner = value;
    }

    public static void setLoading(boolean value) {
        loading = value;
    }

    public static void clear() {
        owner = false;
        loading = false;
    }

    public static boolean isWasteland(World world) {
        return world != null
                && world.getRegistryKey().getValue().equals(WASTELAND);
    }

    public static boolean hideCoordinates(World world) {
        return isWasteland(world) && !owner;
    }

    /**
     * True when the loading screen belongs to a wasteland entry. The
     * network handler knows the destination before the screen is built;
     * the screen itself does not, so the flag is set on the way in and
     * cleared by the next dimension change.
     */
    public static boolean hideLoadingScreen() {
        return loading || isWasteland(MinecraftClient.getInstance().world);
    }
}

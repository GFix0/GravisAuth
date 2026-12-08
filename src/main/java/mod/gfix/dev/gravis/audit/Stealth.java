package mod.gfix.dev.gravis.audit;

import mod.gfix.dev.gravis.Gravis;
import net.minecraft.server.network.ServerPlayerEntity;

import java.lang.reflect.Method;

/**
 * Reads the {@code gravis-hide} mod without depending on it.
 *
 * <p>The sight must not have a blind spot: a player the veil hides from
 * the tab list, the player count and the command suggestions is still
 * online, still has an inventory and still runs commands. The record
 * already covers the commands on its own; this only adds the marker that
 * tells the reader "this one is veiled right now", so a name that appears
 * in {@code /sight players} is not mistaken for a player everyone can see.
 *
 * <p>The lookup is reflective and cached: the mod is optional, this class
 * must still load when it is absent, and a rollback of either side must
 * not take the other down. A missing class simply means nobody is veiled.
 */
final class Stealth {

    private static Method isHidden;
    private static Method isVisible;
    private static boolean resolved;

    private Stealth() {
    }

    /**
     * @return true when the hide mod hides this player and the player has
     *         not toggled themselves visible with {@code /hide}
     */
    static boolean isVeiled(ServerPlayerEntity player) {
        if (player == null) {
            return false;
        }

        resolve();

        if (isHidden == null || isVisible == null) {
            return false;
        }

        String name = player.getGameProfile().name();

        try {
            Object hidden = isHidden.invoke(null, name);

            if (!(hidden instanceof Boolean flag) || !flag) {
                return false;
            }

            Object visible = isVisible.invoke(null, name);

            return !(visible instanceof Boolean shown) || !shown;
        } catch (ReflectiveOperationException | RuntimeException exception) {
            return false;
        }
    }

    private static synchronized void resolve() {
        if (resolved) {
            return;
        }

        resolved = true;

        try {
            Class<?> config = Class.forName("mod.gfix.dev.hide.HideConfig");

            isHidden = config.getMethod("isHidden", String.class);
            isVisible = config.getMethod("isVisible", String.class);

            Gravis.LOGGER.info("Sight: gravis-hide found, veiled players are marked.");
        } catch (ReflectiveOperationException | RuntimeException exception) {
            isHidden = null;
            isVisible = null;

            Gravis.LOGGER.info("Sight: gravis-hide not present, no veiled marker.");
        }
    }

    /**
     * Resolves the optional mod once at start, so the log says whether
     * the marker is live before anybody needs it.
     */
    static void probe() {
        resolve();
    }
}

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
 * already covers the commands on its own; this only adds the markers that
 * tell the reader what the other players can and cannot see.
 *
 * <p>Two separate states, because {@code /hide} only toggles one of them:
 * <ul>
 *   <li><b>veiled</b> - on the hidden list: absent from tab, the player
 *       count, join/leave messages and the command suggestions. Always
 *       true for that player.</li>
 *   <li><b>unseen</b> - the body is invisible too. {@code /hide} turns
 *       this on and off; the list hiding above stays either way.</li>
 * </ul>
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

    /** On the hidden list: absent from tab, count, messages, suggestions. */
    static boolean isVeiled(ServerPlayerEntity player) {
        if (player == null) {
            return false;
        }

        resolve();

        if (isHidden == null) {
            return false;
        }

        return invoke(isHidden, player.getGameProfile().name());
    }

    /** Body invisible as well; {@code /hide} toggles exactly this. */
    static boolean isUnseen(ServerPlayerEntity player) {
        if (!isVeiled(player) || isVisible == null) {
            return false;
        }

        return !invoke(isVisible, player.getGameProfile().name());
    }

    private static boolean invoke(Method method, String name) {
        try {
            Object result = method.invoke(null, name);
            return result instanceof Boolean flag && flag;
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

            Gravis.LOGGER.info(
                    "Sight: gravis-hide found, veiled players are marked."
            );
        } catch (ReflectiveOperationException | RuntimeException exception) {
            isHidden = null;
            isVisible = null;

            Gravis.LOGGER.info(
                    "Sight: gravis-hide not present, no veiled marker."
            );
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

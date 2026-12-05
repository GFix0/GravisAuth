package mod.gfix.dev.gravis.mixin.client;

import mod.gfix.dev.gravis.client.WastelandClient;
import net.minecraft.text.Text;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

/**
 * Hides BetterF3's position lines for non-owners under the Wasteland
 * floor.
 *
 * <p>BetterF3 replaces the vanilla F3 screen with its own modules, so the
 * vanilla {@code PlayerPositionDebugHudEntry} mixins never see the
 * coordinate lines there. Every module goes through
 * {@code BaseModule#linesFormatted(boolean)} before it is drawn; this hook
 * turns off the lines that reveal an absolute position:
 *
 * <ul>
 *   <li>{@code player_coords}, {@code block_coords},
 *       {@code chunk_relative_coords} and {@code chunk_coords} in the
 *       {@code coords} module;</li>
 *   <li>{@code chunk_file}, which prints {@code r.X.Z.mca (dx, dz)} and
 *       together with the region file names the exact chunk.</li>
 * </ul>
 *
 * <p>Reflection instead of {@code @Shadow}: BetterF3 is a third-party mod
 * and an update that renames a field must not crash the client. A failed
 * lookup simply leaves the lines alone. The original {@code enabled} value
 * is remembered, so a line the player switched off in BetterF3's own menu
 * stays off when the player leaves the Wasteland.
 *
 * <p>Pseudo mixin: a client without BetterF3 never loads this class.
 */
@Pseudo
@Mixin(targets = "me.cominixo.betterf3.modules.BaseModule")
public abstract class BetterF3BaseModuleMixin {

    /** Line instance to the {@code enabled} value seen before hiding. */
    private static final Map<Object, Boolean> GRAVIS_SAVED_ENABLED =
            new IdentityHashMap<>();

    @Inject(method = "linesFormatted", at = @At("HEAD"), require = 0)
    private void gravis$hideWastelandLines(
            boolean reducedDebugInfo,
            CallbackInfoReturnable<List<Text>> callback
    ) {
        boolean hide = WastelandClient.hideCoordinates();

        try {
            Field linesField = findField(this.getClass(), "lines");

            if (linesField == null) {
                return;
            }

            linesField.setAccessible(true);

            if (!(linesField.get(this) instanceof List<?> lines)) {
                return;
            }

            for (Object line : lines) {
                String id = lineId(line);

                if (!isPositionLine(id)) {
                    continue;
                }

                Field enabled = findField(line.getClass(), "enabled");

                if (enabled == null) {
                    continue;
                }

                enabled.setAccessible(true);

                if (hide) {
                    GRAVIS_SAVED_ENABLED.putIfAbsent(
                            line,
                            enabled.getBoolean(line)
                    );
                    enabled.setBoolean(line, false);
                } else {
                    Boolean saved = GRAVIS_SAVED_ENABLED.remove(line);

                    if (saved != null) {
                        enabled.setBoolean(line, saved);
                    }
                }
            }
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            /*
             * A BetterF3 update changed a name: show the lines rather than
             * crash the client. The vanilla debug-hud mixins still cover
             * the unmodified screen.
             */
        }
    }

    private static String lineId(Object line) {
        try {
            Method id = line.getClass().getMethod("id");
            Object value = id.invoke(line);
            return value instanceof String string ? string : null;
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            return null;
        }
    }

    private static boolean isPositionLine(String id) {
        return id != null
                && (id.endsWith("_coords") || id.equals("chunk_file"));
    }

    private static Field findField(Class<?> type, String name) {
        Class<?> candidate = type;

        while (candidate != null) {
            try {
                return candidate.getDeclaredField(name);
            } catch (NoSuchFieldException ignored) {
                candidate = candidate.getSuperclass();
            }
        }

        return null;
    }
}

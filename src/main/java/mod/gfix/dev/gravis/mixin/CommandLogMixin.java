package mod.gfix.dev.gravis.mixin;

import mod.gfix.dev.gravis.Gravis;
import mod.gfix.dev.gravis.audit.SightLog;
import net.minecraft.server.command.CommandManager;
import net.minecraft.server.command.ServerCommandSource;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Every command, from a player, the console or RCON, passes through
 * {@code CommandManager#parseAndExecute}. One line per call is what makes
 * the record complete; the alternative (a Fabric event per command root)
 * would only ever see the commands somebody remembered to wrap.
 *
 * <p>Nothing is cancelled and the source is untouched, so this cannot
 * change what a command does.
 */
@Mixin(CommandManager.class)
public abstract class CommandLogMixin {

    @Inject(method = "parseAndExecute", at = @At("HEAD"))
    private void gravis$logCommand(
            ServerCommandSource source,
            String command,
            CallbackInfo callback
    ) {
        try {
            SightLog.command(source, command);
        } catch (RuntimeException exception) {
            Gravis.LOGGER.warn("Sight: could not record a command", exception);
        }
    }
}

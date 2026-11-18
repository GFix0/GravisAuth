package mod.gfix.dev.gravis.mixin;

import mod.gfix.dev.gravis.feature.ChatPrefix;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.text.Text;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * The tab list entry carries {@code getPlayerListName()}, so the same
 * LuckPerms prefix that goes in front of the chat name also goes in front
 * of the tab entry.
 *
 * <p>The entry is sent when the player joins and whenever the player list
 * is rebuilt, so a group change mid-session only shows up after the next
 * rebuild (or a relog). That is a display delay, not a permission one.
 */
@Mixin(ServerPlayerEntity.class)
public abstract class ServerPlayerEntityMixin {

    @Inject(
            method = "getPlayerListName",
            at = @At("RETURN"),
            cancellable = true
    )
    private void gravis$prefixPlayerListName(
            CallbackInfoReturnable<Text> cir
    ) {
        ServerPlayerEntity self = (ServerPlayerEntity) (Object) this;
        Text name = cir.getReturnValue();
        Text decorated = ChatPrefix.decorate(self, name);

        if (decorated != name) {
            cir.setReturnValue(decorated);
        }
    }
}

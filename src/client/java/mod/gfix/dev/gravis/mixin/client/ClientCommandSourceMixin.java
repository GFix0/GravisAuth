package mod.gfix.dev.gravis.mixin.client;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.network.ClientCommandSource;
import net.minecraft.client.network.ClientPlayNetworkHandler;
import net.minecraft.client.network.PlayerListEntry;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Keeps players who are not on the tab list out of tab completion.
 *
 * <p>Completion is computed on the client: the chat input runs the synced
 * command tree against {@code ClientCommandSource}, so a filter on the
 * server's {@code ServerCommandSource} never sees the keystrokes. The
 * client does know the difference — the network handler keeps the listed
 * entries in their own set — so the same rule can be applied here.
 *
 * <p>This is what makes {@code gravis-hide} complete: it sends the hidden
 * player with {@code listed = false}, and from then on the name is gone
 * from both the tab list and the suggestions.
 */
@Mixin(ClientCommandSource.class)
public abstract class ClientCommandSourceMixin {

    @Inject(method = "getPlayerNames", at = @At("RETURN"), cancellable = true)
    private void gravis$skipUnlisted(
            CallbackInfoReturnable<Collection<String>> cir
    ) {
        ClientPlayNetworkHandler handler =
                MinecraftClient.getInstance().getNetworkHandler();

        if (handler == null) {
            return;
        }

        Collection<String> names = cir.getReturnValue();

        if (names == null || names.isEmpty()) {
            return;
        }

        Set<String> listed = new HashSet<>();

        for (PlayerListEntry entry : handler.getListedPlayerListEntries()) {
            listed.add(entry.getProfile().name());
        }

        if (listed.size() == names.size()) {
            return;
        }

        List<String> kept = new ArrayList<>(names.size());

        for (String name : names) {
            if (listed.contains(name)) {
                kept.add(name);
            }
        }

        if (kept.size() != names.size()) {
            cir.setReturnValue(kept);
        }
    }
}

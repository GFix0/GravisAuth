package mod.gfix.dev.gravis.mixin;

import mod.gfix.dev.gravis.feature.ChatPrefix;
import net.minecraft.entity.Entity;
import net.minecraft.network.message.MessageType;
import net.minecraft.registry.RegistryKey;
import net.minecraft.server.network.ServerPlayNetworkHandler;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.text.Text;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * Vanilla builds the chat parameters here and broadcasts them straight
 * away. Only the display name in those parameters is replaced, so the
 * signed message itself is untouched: the client still verifies the
 * signature, reports keep working, and the spam check after the
 * broadcast still runs as usual.
 */
@Mixin(ServerPlayNetworkHandler.class)
public abstract class ChatPrefixMixin {

    @Redirect(
            method = "handleDecoratedMessage",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/network/message/MessageType;"
                            + "params(Lnet/minecraft/registry/RegistryKey;"
                            + "Lnet/minecraft/entity/Entity;)"
                            + "Lnet/minecraft/network/message/"
                            + "MessageType$Parameters;"
            )
    )
    private static MessageType.Parameters gravis$prefixChatName(
            RegistryKey<MessageType> type,
            Entity entity
    ) {
        MessageType.Parameters params = MessageType.params(type, entity);

        if (!(entity instanceof ServerPlayerEntity player)) {
            return params;
        }

        Text name = params.name();
        Text decorated = ChatPrefix.decorate(player, name);

        if (decorated == name) {
            return params;
        }

        return new MessageType.Parameters(
                params.type(),
                decorated,
                params.targetName()
        );
    }
}

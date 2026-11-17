package mod.gfix.dev.gravis.feature;

import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.text.MutableText;
import net.minecraft.text.Text;
import net.minecraft.util.Formatting;
import net.minecraft.text.TranslatableTextContent;

/**
 * Hides an invisible killer's name in the death message.
 *
 * <p>The hide mod keeps invisible players out of tab and the player count
 * but the death message still spelled out the killer. Replacing the name
 * with obfuscated text ({@code §k}) keeps the message readable while the
 * killer stays unknown.
 */
public final class InvisibleKiller {

    private InvisibleKiller() {
    }

    /**
     * @return the rewritten message, or null when there was nothing to hide
     */
    public static Text scramble(Text message, ServerPlayerEntity killer) {
        if (killer == null) {
            return null;
        }

        return scramble(message, killer.getDisplayName().getString());
    }

    /**
     * @return the rewritten message, or null when there was nothing to hide
     */
    public static Text scramble(Text message, String killerName) {
        if (message == null
                || killerName == null
                || !(message.getContent() instanceof TranslatableTextContent content)) {
            return null;
        }

        Object[] arguments = content.getArgs().clone();
        boolean changed = false;

        for (int index = 0; index < arguments.length; index++) {
            if (arguments[index] instanceof Text argument
                    && argument.getString().equals(killerName)) {
                arguments[index] = Text.literal(argument.getString())
                        .formatted(Formatting.OBFUSCATED);
                changed = true;
            }
        }

        if (!changed) {
            return null;
        }

        MutableText rebuilt = Text.translatable(content.getKey(), arguments);
        rebuilt.setStyle(message.getStyle());

        return rebuilt;
    }
}

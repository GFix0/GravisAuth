package mod.gfix.dev.gravis.feature;

import mod.gfix.dev.gravis.Gravis;
import mod.gfix.dev.gravis.compat.LuckPermsCompat;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.text.MutableText;
import net.minecraft.text.Style;
import net.minecraft.text.Text;
import net.minecraft.text.TextColor;
import net.minecraft.util.Formatting;

/**
 * Puts the LuckPerms chat prefix in front of the sender's name.
 *
 * <p>Vanilla builds the chat line from {@code MessageType.Parameters.name},
 * which is the sender's display name. The prefix is prepended to that text
 * instead of the whole message being cancelled and re-broadcast, so chat
 * signing, reporting and the sender's own echo keep working. The chat type
 * still wraps the name in {@code <>}: the line reads {@code <Mod KzR> hi}.
 *
 * <p>The prefix is the raw LuckPerms string, so legacy {@code &} codes are
 * translated here; {@code &#RRGGBB} and {@code &x&r&r&g&g&b&b} are accepted
 * for hex colours.
 */
public final class ChatPrefix {

    private ChatPrefix() {
    }

    public static void initialize() {
        Gravis.LOGGER.info(
                "Chat prefixes: {}",
                isEnabled()
                        ? "LuckPerms found"
                        : "LuckPerms missing, names stay plain"
        );
    }

    public static boolean isEnabled() {
        return LuckPermsCompat.isAvailable();
    }

    /**
     * @return a new text with the prefix in front of {@code name}, or
     *         {@code name} itself when the player has no prefix
     */
    public static Text decorate(ServerPlayerEntity player, Text name) {
        if (player == null || name == null || !isEnabled()) {
            return name;
        }

        String prefix = LuckPermsCompat.getPrefix(player.getUuid());

        if (prefix == null) {
            return name;
        }

        MutableText parsed = parse(prefix.stripTrailing());

        if (parsed.getString().isEmpty()) {
            return name;
        }

        return Text.empty()
                .append(parsed)
                .append(Text.literal(" "))
                .append(name);
    }

    /**
     * Translates a legacy-formatted string into chat text. Unknown codes
     * stay literal, so a stray {@code &} cannot eat the next character.
     */
    public static MutableText parse(String legacy) {
        MutableText root = Text.empty();
        StringBuilder buffer = new StringBuilder();
        Style style = Style.EMPTY;

        for (int index = 0; index < legacy.length(); index++) {
            char current = legacy.charAt(index);

            if ((current != '&' && current != '\u00a7')
                    || index + 1 >= legacy.length()) {
                buffer.append(current);
                continue;
            }

            char code = Character.toLowerCase(legacy.charAt(index + 1));

            if (code == '#') {
                String hex = index + 7 < legacy.length()
                        ? legacy.substring(index + 2, index + 8)
                        : null;

                if (hex != null && hex.matches("[0-9A-Fa-f]{6}")) {
                    flush(root, buffer, style);
                    style = Style.EMPTY.withColor(
                            TextColor.fromRgb(Integer.parseInt(hex, 16))
                    );
                    index += 7;
                    continue;
                }

                buffer.append(current).append(legacy.charAt(index + 1));
                index++;
                continue;
            }

            if (code == 'x' && hasHexSequence(legacy, index)) {
                flush(root, buffer, style);
                style = Style.EMPTY.withColor(
                        TextColor.fromRgb(readHexSequence(legacy, index))
                );
                index += 13;
                continue;
            }

            Formatting formatting = Formatting.byCode(code);

            if (formatting == null) {
                buffer.append(current).append(legacy.charAt(index + 1));
                index++;
                continue;
            }

            flush(root, buffer, style);

            if (formatting == Formatting.RESET) {
                style = Style.EMPTY;
            } else if (formatting.isColor()) {
                // A colour code also clears bold/italic/... in vanilla.
                style = Style.EMPTY.withColor(formatting);
            } else {
                style = style.withFormatting(formatting);
            }

            index++;
        }

        flush(root, buffer, style);
        return root;
    }

    /** {@code &x&r&r&g&g&b&b}: 12 characters after the leading {@code &x}. */
    private static boolean hasHexSequence(String input, int start) {
        if (start + 13 >= input.length()) {
            return false;
        }

        for (int offset = 0; offset < 6; offset++) {
            char marker = input.charAt(start + 2 + offset * 2);
            char digit = input.charAt(start + 3 + offset * 2);

            if ((marker != '&' && marker != '\u00a7')
                    || Character.digit(digit, 16) < 0) {
                return false;
            }
        }

        return true;
    }

    private static int readHexSequence(String input, int start) {
        int value = 0;

        for (int offset = 0; offset < 6; offset++) {
            value = (value << 4)
                    | Character.digit(input.charAt(start + 3 + offset * 2), 16);
        }

        return value;
    }

    private static void flush(
            MutableText root,
            StringBuilder buffer,
            Style style
    ) {
        if (buffer.isEmpty()) {
            return;
        }

        root.append(Text.literal(buffer.toString()).setStyle(style));
        buffer.setLength(0);
    }
}

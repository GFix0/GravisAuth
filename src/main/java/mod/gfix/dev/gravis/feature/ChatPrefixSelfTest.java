package mod.gfix.dev.gravis.feature;

import mod.gfix.dev.gravis.Gravis;
import net.minecraft.text.Text;
import net.minecraft.text.TextColor;
import net.minecraft.util.Formatting;

import java.util.Objects;

/**
 * Checks the legacy-code parser without a client or LuckPerms. Enabled
 * with {@code GRAVIS_CHAT_SELFTEST=1}.
 */
public final class ChatPrefixSelfTest {

    private ChatPrefixSelfTest() {
    }

    public static void run() {
        Text green = ChatPrefix.parse("&aMod");

        check("green text", green.getString().equals("Mod"));
        check("green colour", Objects.equals(
                colour(green),
                TextColor.fromFormatting(Formatting.GREEN)
        ));

        Text red = ChatPrefix.parse("&cAdmin");

        check("red text", red.getString().equals("Admin"));
        check("red colour", Objects.equals(
                colour(red),
                TextColor.fromFormatting(Formatting.RED)
        ));

        Text aqua = ChatPrefix.parse("&bJudge");

        check("aqua text", aqua.getString().equals("Judge"));
        check("aqua colour", Objects.equals(
                colour(aqua),
                TextColor.fromFormatting(Formatting.AQUA)
        ));

        Text hex = ChatPrefix.parse("&#12AB34Hex");

        check("hex text", hex.getString().equals("Hex"));
        check("hex colour", Objects.equals(
                colour(hex),
                TextColor.fromRgb(0x12AB34)
        ));

        Text sequence = ChatPrefix.parse("&x&1&2&a&b&3&4Seq");

        check("hex sequence text", sequence.getString().equals("Seq"));
        check("hex sequence colour", Objects.equals(
                colour(sequence),
                TextColor.fromRgb(0x12AB34)
        ));

        Text bold = ChatPrefix.parse("&lBold");

        check("bold text", bold.getString().equals("Bold"));
        check("bold style", Boolean.TRUE.equals(bold.getSiblings().get(0)
                .getStyle()
                .isBold()));

        Text mixed = ChatPrefix.parse("&a[&cMod&a]");

        check("mixed text", mixed.getString().equals("[Mod]"));
        check("mixed keeps both colours",
                mixed.getSiblings().size() == 3
                        && Objects.equals(
                                colour(mixed.getSiblings().get(1)),
                                TextColor.fromFormatting(Formatting.RED)
                        ));

        Text unknown = ChatPrefix.parse("&zName");

        check("unknown code stays literal",
                unknown.getString().equals("&zName"));

        Text plain = ChatPrefix.parse("Mod");

        check("plain text", plain.getString().equals("Mod"));
        check("plain has no colour", colour(plain) == null);

        Text tagGreen = ChatPrefix.parse("<green>Mod");

        check("tag green text", tagGreen.getString().equals("Mod"));
        check("tag green colour", Objects.equals(
                colour(tagGreen),
                TextColor.fromFormatting(Formatting.GREEN)
        ));

        Text tagHex = ChatPrefix.parse("<color:#12AB34>Hex");

        check("tag hex text", tagHex.getString().equals("Hex"));
        check("tag hex colour", Objects.equals(
                colour(tagHex),
                TextColor.fromRgb(0x12AB34)
        ));

        Text tagClosed = ChatPrefix.parse("<red>A</red>B");

        check("tag close text", tagClosed.getString().equals("AB"));
        check("tag close drops the tag", Objects.equals(
                colour(tagClosed),
                TextColor.fromFormatting(Formatting.RED)
        ));

        Text tagUnknown = ChatPrefix.parse("<bogus>X");

        check("unknown tag stays literal",
                tagUnknown.getString().equals("<bogus>X"));

        Text name = Text.literal("KzR");

        check("no player, no change",
                ChatPrefix.decorate(null, name) == name);
    }

    private static TextColor colour(Text text) {
        TextColor own = text.getStyle().getColor();

        if (own != null || text.getSiblings().isEmpty()) {
            return own;
        }

        return text.getSiblings().get(0).getStyle().getColor();
    }

    private static void check(String name, boolean condition) {
        if (condition) {
            Gravis.LOGGER.info("selftest chat {}: ok", name);
        } else {
            Gravis.LOGGER.error("selftest chat {}: FAILED", name);
        }
    }
}

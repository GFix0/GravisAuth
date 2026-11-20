package mod.gfix.dev.gravis.moderation;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.tree.CommandNode;
import mod.gfix.dev.gravis.Gravis;
import mod.gfix.dev.gravis.feature.InvisibleKiller;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.minecraft.server.command.ServerCommandSource;
import net.minecraft.text.Text;
import net.minecraft.text.TranslatableTextContent;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/**
 * Exercises duration parsing, expiry and the command tree without a
 * client. Enabled with {@code GRAVIS_MODERATION_SELFTEST=1}.
 */
public final class ModerationSelfTest {

    private ModerationSelfTest() {
    }

    public static void run() {
        ServerLifecycleEvents.SERVER_STARTED.register(server -> {
            CommandDispatcher<ServerCommandSource> dispatcher =
                    server.getCommandManager().getDispatcher();
            CommandNode<ServerCommandSource> ban =
                    dispatcher.getRoot().getChild("ban");
            CommandNode<ServerCommandSource> mute =
                    dispatcher.getRoot().getChild("mute");
            CommandNode<ServerCommandSource> warn =
                    dispatcher.getRoot().getChild("warn");

            check("ban command registered", ban != null);
            check("ban replaced vanilla", ban != null
                    && ban.getChild("list") != null);
            check("mute command registered", mute != null);
            check("warn command registered", warn != null);
            check("unwarn command registered",
                    dispatcher.getRoot().getChild("unwarn") != null);
            check("unban command registered",
                    dispatcher.getRoot().getChild("unban") != null);
            check("unmute command registered",
                    dispatcher.getRoot().getChild("unmute") != null);
        });

        Moderation.beginTest();

        UUID alice = UUID.randomUUID();
        UUID bob = UUID.randomUUID();

        check("duration 30m",
                Moderation.parseDuration("30m")
                        == TimeUnit.MINUTES.toMillis(30));
        check("duration 12h",
                Moderation.parseDuration("12h")
                        == TimeUnit.HOURS.toMillis(12));
        check("duration 7d",
                Moderation.parseDuration("7d")
                        == TimeUnit.DAYS.toMillis(7));
        check("duration rejects perm", Moderation.parseDuration("perm") < 0);
        check("duration rejects zero", Moderation.parseDuration("0d") < 0);

        check("ban", Moderation.ban(
                alice,
                "Alice",
                TimeUnit.DAYS.toMillis(7),
                "cheating",
                "Judge"
        ).ok());
        check("ban is active",
                Moderation.activeBan(alice, "Alice") != null);
        check("ban matches by name",
                Moderation.activeBan(null, "alice") != null);
        check("ban is capped", Moderation.activeBan(alice, "Alice") != null
                && Moderation.activeBan(alice, "Alice").expiresAt()
                        - Moderation.activeBan(alice, "Alice").createdAt()
                        <= Moderation.MAX_BAN_MS);
        check("ban does not hit another player",
                Moderation.activeBan(bob, "Bob") == null);
        check("unban", Moderation.unban(alice, "Alice").ok());
        check("unban clears",
                Moderation.activeBan(alice, "Alice") == null);
        check("unban twice fails", !Moderation.unban(alice, "Alice").ok());

        check("mute", Moderation.mute(
                alice,
                "Alice",
                TimeUnit.HOURS.toMillis(1),
                "spam",
                "Staff"
        ).ok());
        check("mute is active",
                Moderation.activeMute(alice, "Alice") != null);
        check("unmute", Moderation.unmute(alice, "Alice").ok());
        check("unmute clears",
                Moderation.activeMute(alice, "Alice") == null);

        check("warn 1", Moderation.warn(alice, "Alice", "one", "Staff").ok());
        check("warn 2", Moderation.warn(alice, "Alice", "two", "Staff").ok());
        check("warn 3", Moderation.warn(alice, "Alice", "three", "Staff").ok());
        check("three active warnings",
                Moderation.activeWarnings(alice, "Alice").size() == 3);
        check("warnings are per player",
                Moderation.activeWarnings(bob, "Bob").isEmpty());
        check("unwarn removes the newest",
                Moderation.undoWarning(alice, "Alice").ok());
        check("unwarn leaves two",
                Moderation.activeWarnings(alice, "Alice").size() == 2);
        check("unwarn keeps the older ones",
                Moderation.activeWarnings(alice, "Alice").stream()
                        .noneMatch(warning -> warning.reason().equals("three")));
        check("unwarn twice",
                Moderation.undoWarning(alice, "Alice").ok());
        check("unwarn on an empty list fails",
                !Moderation.undoWarning(bob, "Bob").ok());
        check("clear warnings",
                Moderation.clearWarnings(alice, "Alice").ok());
        check("clear removes all",
                Moderation.activeWarnings(alice, "Alice").isEmpty());

        check("expired punishment",
                new Moderation.Punishment(
                        alice,
                        "Alice",
                        0,
                        System.currentTimeMillis() - 1,
                        "",
                        ""
                ).expired(System.currentTimeMillis()));

        Text deathMessage = Text.translatable(
                "death.attack.player",
                Text.literal("Victim"),
                Text.literal("Killer")
        );
        Text scrambled = InvisibleKiller.scramble(deathMessage, "Killer");

        check("death message rewritten", scrambled != null);
        check("death message keeps text", scrambled != null
                && scrambled.getString().equals(deathMessage.getString()));
        check("victim name untouched", isObfuscated(scrambled, 0, false));
        check("killer name obfuscated", isObfuscated(scrambled, 1, true));
        check("other killer leaves message alone",
                InvisibleKiller.scramble(deathMessage, "Someone") == null);

        Moderation.endTest();
    }

    private static boolean isObfuscated(Text text, int index, boolean expected) {
        if (text == null
                || !(text.getContent() instanceof TranslatableTextContent content)) {
            return false;
        }

        Object[] args = content.getArgs();

        if (index >= args.length || !(args[index] instanceof Text argument)) {
            return false;
        }

        return argument.getStyle().isObfuscated() == expected;
    }

    private static void check(String name, boolean condition) {
        if (condition) {
            Gravis.LOGGER.info("selftest moderation {}: ok", name);
        } else {
            Gravis.LOGGER.error("selftest moderation {}: FAILED", name);
        }
    }
}

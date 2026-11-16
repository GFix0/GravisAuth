package mod.gfix.dev.gravis.social;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.tree.CommandNode;
import mod.gfix.dev.gravis.Gravis;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.minecraft.server.command.ServerCommandSource;

import java.util.UUID;

/**
 * Exercises the team and party rules without a client. Off by default,
 * enabled with {@code GRAVIS_SOCIAL_SELFTEST=1}, so a build can be checked
 * on a machine that has no second account to log in with.
 */
public final class SocialSelfTest {

    private SocialSelfTest() {
    }

    public static void run() {
        ServerLifecycleEvents.SERVER_STARTED.register(server -> {
            CommandDispatcher<ServerCommandSource> dispatcher =
                    server.getCommandManager().getDispatcher();
            CommandNode<ServerCommandSource> team = dispatcher.getRoot().getChild("team");
            CommandNode<ServerCommandSource> party = dispatcher.getRoot().getChild("party");

            check("team command registered", team != null);
            check("team has create", team != null && team.getChild("create") != null);
            check("team has no vanilla add", team == null || team.getChild("add") == null);
            check("party command registered", party != null);
            check("party has create", party != null && party.getChild("create") != null);
        });

        Teams.beginTest();
        Parties.beginTest();

        Member alice = new Member(UUID.randomUUID(), "Alice");
        Member bob = new Member(UUID.randomUUID(), "Bob");
        Member carol = new Member(UUID.randomUUID(), "Carol");

        check("team create", Teams.create(null, alice, "Builders").ok());
        check("team duplicate", !Teams.create(null, bob, "builders").ok());
        check("team invite", Teams.invite(alice, bob).ok());
        check("team accept", Teams.accept(null, bob, "Builders").ok());
        check("team member", Teams.teamOf(bob.uuid()) != null);
        check("team roster size", TeamGlow.roster(Teams.teamOf(bob.uuid())).size() == 2);
        check("team roster has both",
                TeamGlow.roster(Teams.teamOf(bob.uuid())).contains(alice.uuid())
                        && TeamGlow.roster(Teams.teamOf(bob.uuid())).contains(bob.uuid()));
        check("team rename non-owner", !Teams.rename(null, bob, "Miners").ok());
        check("team rename owner", Teams.rename(null, alice, "Miners").ok());
        check("team owner leaves", Teams.leave(null, alice).ok());
        check("team ownership", Teams.teamOf(bob.uuid()) != null
                && Teams.teamOf(bob.uuid()).isOwner(bob.uuid()));
        check("team last leaves", Teams.leave(null, bob).ok());
        check("team auto-delete", Teams.byName("Miners") == null);
        check("team roster empty without team", TeamGlow.roster(null).isEmpty());

        check("party create", Parties.create(alice).ok());
        check("party invite", Parties.invite(alice, carol).ok());
        check("party accept", Parties.accept(null, carol, "Alice").ok());
        check("party member", Parties.partyOf(carol.uuid()) != null);
        check("party owner leaves", Parties.leave(null, alice).ok());
        check("party ownership", Parties.partyOf(carol.uuid()) != null
                && Parties.partyOf(carol.uuid()).isOwner(carol.uuid()));
        check("party last leaves", Parties.leave(null, carol).ok());
        check("party auto-delete", Parties.partyOf(carol.uuid()) == null);

        Teams.endTest();
        Parties.beginTest();
    }

    private static void check(String name, boolean condition) {
        if (condition) {
            Gravis.LOGGER.info("selftest social {}: ok", name);
        } else {
            Gravis.LOGGER.error("selftest social {}: FAILED", name);
        }
    }
}

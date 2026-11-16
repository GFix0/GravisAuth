package mod.gfix.dev.gravis.social;

import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.text.Text;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/**
 * Temporary parties. Nothing is persisted: a party exists only while at
 * least one member is online, and a logout counts as leaving. That is the
 * whole difference from {@link Teams}, plus the missing name.
 */
public final class Parties {

    private static final long INVITE_TTL_MS = TimeUnit.MINUTES.toMillis(5);

    private static final Map<UUID, Party> BY_OWNER = new LinkedHashMap<>();
    private static final Map<UUID, Party> BY_MEMBER = new LinkedHashMap<>();

    private Parties() {
    }

    public static void initialize() {
        ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> {
            ServerPlayerEntity player = handler.getPlayer();

            if (player != null) {
                onDisconnect(server, Member.of(player));
            }
        });
    }

    public static Party partyOf(UUID uuid) {
        return BY_MEMBER.get(uuid);
    }

    public static Result create(Member player) {
        if (BY_MEMBER.containsKey(player.uuid())) {
            return Result.error("You are already in a party. Leave it first.");
        }

        Party party = new Party(player.uuid(), player.name());
        BY_OWNER.put(player.uuid(), party);
        BY_MEMBER.put(player.uuid(), party);

        return Result.ok("Party created. Invite players with /party invite <player>.");
    }

    public static Result invite(Member inviter, Member target) {
        Party party = BY_MEMBER.get(inviter.uuid());

        if (party == null) {
            return Result.error("You are not in a party. Create one with /party create.");
        }

        if (party.isMember(target.uuid())) {
            return Result.error(target.name() + " is already in your party.");
        }

        if (BY_MEMBER.containsKey(target.uuid())) {
            return Result.error(target.name() + " is already in another party.");
        }

        long now = System.currentTimeMillis();
        party.pruneInvites(now);
        party.invite(target.uuid(), new PartyInvite(
                inviter.uuid(),
                inviter.name(),
                now + INVITE_TTL_MS
        ));

        return Result.ok("Invited " + target.name() + " to your party.");
    }

    public static Result accept(MinecraftServer server, Member player, String inviterName) {
        if (BY_MEMBER.containsKey(player.uuid())) {
            return Result.error("You are already in a party. Leave it first.");
        }

        long now = System.currentTimeMillis();
        Party party;
        PartyInvite invite;

        if (inviterName != null) {
            party = null;
            invite = null;

            for (Party candidate : BY_OWNER.values()) {
                candidate.pruneInvites(now);
                PartyInvite found = candidate.inviteFor(player.uuid(), now);

                if (found != null && found.inviterName().equalsIgnoreCase(inviterName)) {
                    party = candidate;
                    invite = found;
                    break;
                }
            }

            if (party == null || invite == null) {
                return Result.error("No pending party invite from " + inviterName + ".");
            }
        } else {
            List<Party> invited = new ArrayList<>();
            List<PartyInvite> invites = new ArrayList<>();

            for (Party candidate : BY_OWNER.values()) {
                candidate.pruneInvites(now);
                PartyInvite found = candidate.inviteFor(player.uuid(), now);

                if (found != null) {
                    invited.add(candidate);
                    invites.add(found);
                }
            }

            if (invited.isEmpty()) {
                return Result.error("You have no pending party invites.");
            }

            if (invited.size() > 1) {
                return Result.error("You have several invites (" + inviterNames(invites)
                        + "). Use /party accept <player>.");
            }

            party = invited.get(0);
            invite = invites.get(0);
        }

        party.clearInvite(player.uuid());
        party.addMember(player.uuid(), player.name());
        BY_MEMBER.put(player.uuid(), party);

        broadcast(server, party, player.uuid(), player.name() + " joined the party.");

        return Result.ok("You joined " + ownerName(server, party) + "'s party.");
    }

    public static Result decline(Member player, String inviterName) {
        long now = System.currentTimeMillis();
        Party party;
        PartyInvite invite;

        if (inviterName != null) {
            party = null;
            invite = null;

            for (Party candidate : BY_OWNER.values()) {
                candidate.pruneInvites(now);
                PartyInvite found = candidate.inviteFor(player.uuid(), now);

                if (found != null && found.inviterName().equalsIgnoreCase(inviterName)) {
                    party = candidate;
                    invite = found;
                    break;
                }
            }

            if (party == null || invite == null) {
                return Result.error("No pending party invite from " + inviterName + ".");
            }
        } else {
            List<Party> invited = new ArrayList<>();
            List<PartyInvite> invites = new ArrayList<>();

            for (Party candidate : BY_OWNER.values()) {
                candidate.pruneInvites(now);
                PartyInvite found = candidate.inviteFor(player.uuid(), now);

                if (found != null) {
                    invited.add(candidate);
                    invites.add(found);
                }
            }

            if (invited.isEmpty()) {
                return Result.error("You have no pending party invites.");
            }

            if (invited.size() > 1) {
                return Result.error("You have several invites (" + inviterNames(invites)
                        + "). Use /party decline <player>.");
            }

            party = invited.get(0);
            invite = invites.get(0);
        }

        party.clearInvite(player.uuid());

        return Result.ok("Declined " + invite.inviterName() + "'s party invite.");
    }

    public static Result leave(MinecraftServer server, Member player) {
        Party party = BY_MEMBER.get(player.uuid());

        if (party == null) {
            return Result.error("You are not in a party.");
        }

        leaveInternal(server, party, player.uuid(), player.name());

        return Result.ok("You left the party.");
    }

    public static Result delete(MinecraftServer server, Member player) {
        Party party = BY_MEMBER.get(player.uuid());

        if (party == null) {
            return Result.error("You are not in a party.");
        }

        if (!party.isOwner(player.uuid())) {
            return Result.error("Only the owner can disband the party.");
        }

        for (UUID member : new ArrayList<>(party.members().keySet())) {
            BY_MEMBER.remove(member);
        }

        BY_OWNER.remove(player.uuid());
        broadcast(server, party, player.uuid(), "The party was disbanded by "
                + player.name() + ".");

        return Result.ok("Party disbanded.");
    }

    public static Result info(Member player) {
        Party party = BY_MEMBER.get(player.uuid());

        if (party == null) {
            return Result.error("You are not in a party.");
        }

        StringBuilder builder = new StringBuilder();
        builder.append("Party (owner: ").append(memberName(party, party.owner())).append(")\n");

        for (Map.Entry<UUID, String> member : party.members().entrySet()) {
            builder.append("- ").append(member.getValue());

            if (member.getKey().equals(party.owner())) {
                builder.append(" (owner)");
            }

            builder.append('\n');
        }

        return Result.ok(builder.toString().stripTrailing());
    }

    /** Test hook: start from an empty map. Parties are never persisted. */
    public static void beginTest() {
        BY_OWNER.clear();
        BY_MEMBER.clear();
    }

    private static void onDisconnect(MinecraftServer server, Member player) {
        Party party = BY_MEMBER.get(player.uuid());

        if (party == null) {
            return;
        }

        leaveInternal(server, party, player.uuid(), player.name());
    }

    private static void leaveInternal(
            MinecraftServer server,
            Party party,
            UUID uuid,
            String name
    ) {
        boolean wasOwner = party.isOwner(uuid);

        party.removeMember(uuid);
        BY_MEMBER.remove(uuid);

        if (party.members().isEmpty()) {
            BY_OWNER.remove(uuid);
            return;
        }

        if (wasOwner) {
            UUID next = party.members().keySet().iterator().next();
            BY_OWNER.remove(uuid);
            party.setOwner(next);
            BY_OWNER.put(next, party);
            broadcast(server, party, uuid, name + " left the party. Ownership passed to "
                    + memberName(party, next) + ".");
            return;
        }

        broadcast(server, party, uuid, name + " left the party.");
    }

    private static void broadcast(
            MinecraftServer server,
            Party party,
            UUID except,
            String message
    ) {
        if (server == null) {
            return;
        }

        Text text = Text.literal(message);

        for (UUID member : party.members().keySet()) {
            if (member.equals(except)) {
                continue;
            }

            ServerPlayerEntity online = server.getPlayerManager().getPlayer(member);

            if (online != null) {
                online.sendMessage(text);
            }
        }
    }

    private static String ownerName(MinecraftServer server, Party party) {
        if (server == null) {
            return memberName(party, party.owner());
        }

        ServerPlayerEntity online = server.getPlayerManager().getPlayer(party.owner());

        if (online != null) {
            return online.getGameProfile().name();
        }

        return memberName(party, party.owner());
    }

    private static String memberName(Party party, UUID uuid) {
        return party.members().getOrDefault(uuid, "?");
    }

    private static String inviterNames(List<PartyInvite> invites) {
        List<String> names = new ArrayList<>(invites.size());

        for (PartyInvite invite : invites) {
            names.add(invite.inviterName());
        }

        return String.join(", ", names);
    }
}

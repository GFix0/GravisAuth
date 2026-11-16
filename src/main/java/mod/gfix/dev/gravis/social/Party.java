package mod.gfix.dev.gravis.social;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * One temporary party: an owner, the online members and the pending
 * invites. Nothing here is written to disk; the whole object disappears
 * when the last member logs off.
 */
public final class Party {

    private UUID owner;
    private final Map<UUID, String> members = new LinkedHashMap<>();
    private final Map<UUID, PartyInvite> invites = new LinkedHashMap<>();

    public Party(UUID owner, String ownerName) {
        this.owner = owner;
        this.members.put(owner, ownerName);
    }

    public UUID owner() {
        return owner;
    }

    public Map<UUID, String> members() {
        return members;
    }

    public Map<UUID, PartyInvite> invites() {
        return invites;
    }

    public boolean isMember(UUID uuid) {
        return members.containsKey(uuid);
    }

    public boolean isOwner(UUID uuid) {
        return owner.equals(uuid);
    }

    public void addMember(UUID uuid, String name) {
        members.put(uuid, name);
    }

    public void removeMember(UUID uuid) {
        members.remove(uuid);
    }

    public void setOwner(UUID uuid) {
        owner = uuid;
    }

    public void invite(UUID uuid, PartyInvite invite) {
        invites.put(uuid, invite);
    }

    public void clearInvite(UUID uuid) {
        invites.remove(uuid);
    }

    public PartyInvite inviteFor(UUID uuid, long now) {
        PartyInvite invite = invites.get(uuid);
        return invite != null && invite.expiresAt() > now ? invite : null;
    }

    public void pruneInvites(long now) {
        invites.entrySet().removeIf(entry -> entry.getValue().expiresAt() <= now);
    }
}

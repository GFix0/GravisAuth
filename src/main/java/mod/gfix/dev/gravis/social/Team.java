package mod.gfix.dev.gravis.social;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * One persistent team: a name, an owner, the members and the pending
 * invites. Invites are deliberately not persisted — they expire in
 * minutes and a restart is as good a reason as any to forget them.
 */
public final class Team {

    private String name;
    private UUID owner;
    private final Map<UUID, String> members = new LinkedHashMap<>();
    private final Map<UUID, Long> invites = new LinkedHashMap<>();

    public Team(String name, UUID owner, String ownerName) {
        this.name = name;
        this.owner = owner;
        this.members.put(owner, ownerName);
    }

    public String name() {
        return name;
    }

    public UUID owner() {
        return owner;
    }

    public Map<UUID, String> members() {
        return members;
    }

    public Map<UUID, Long> invites() {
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

    public void rename(String newName) {
        name = newName;
    }

    public void invite(UUID uuid, long expiresAt) {
        invites.put(uuid, expiresAt);
    }

    public void clearInvite(UUID uuid) {
        invites.remove(uuid);
    }

    public boolean hasInvite(UUID uuid, long now) {
        Long expiry = invites.get(uuid);
        return expiry != null && expiry > now;
    }

    public void pruneInvites(long now) {
        invites.entrySet().removeIf(entry -> entry.getValue() <= now);
    }
}

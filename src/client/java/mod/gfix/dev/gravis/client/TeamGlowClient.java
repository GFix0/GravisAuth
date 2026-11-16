package mod.gfix.dev.gravis.client;

import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The teammates whose outline this client draws.
 *
 * <p>The server owns the list; the client only renders it. Keeping the
 * decision here is what makes the glow local — the vanilla glowing flag
 * would be synced to everyone who can see the entity.
 */
public final class TeamGlowClient {

    private static final Set<UUID> TEAMMATES = ConcurrentHashMap.newKeySet();

    private TeamGlowClient() {
    }

    /** Replaces the set; the payload always carries the full roster. */
    public static void apply(Collection<UUID> members) {
        TEAMMATES.clear();

        if (members != null) {
            TEAMMATES.addAll(members);
        }
    }

    public static boolean isTeammate(UUID uuid) {
        return uuid != null && TEAMMATES.contains(uuid);
    }

    /** Called on disconnect: the next server has its own teams. */
    public static void clear() {
        TEAMMATES.clear();
    }

    /** Test hook. */
    public static List<UUID> snapshot() {
        return List.copyOf(TEAMMATES);
    }
}

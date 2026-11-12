package mod.gfix.dev.gravis.account;

import mod.gfix.dev.gravis.world.EndGate;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.minecraft.server.network.ServerPlayerEntity;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Which Gravis account each authenticated UUID belongs to.
 *
 * The mapping is filled during the configuration phase and only read
 * afterwards, so staff can ask the server "who is this player, really"
 * without querying the website.
 */
public final class PlayerAccounts {

    private static final Map<UUID, GravisAccount> ACCOUNTS =
            new ConcurrentHashMap<>();

    private PlayerAccounts() {
    }

    public static void initialize() {
        ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> {
            ServerPlayerEntity player = handler.getPlayer();

            if (player == null) {
                return;
            }

            ACCOUNTS.remove(player.getUuid());
            EndGate.forget(player.getUuid());
        });
    }

    public static void put(GravisAccount account) {
        ACCOUNTS.put(account.getUuid(), account);
    }

    public static GravisAccount get(UUID uuid) {
        return ACCOUNTS.get(uuid);
    }

    public static Map<UUID, GravisAccount> all() {
        return ACCOUNTS;
    }
}

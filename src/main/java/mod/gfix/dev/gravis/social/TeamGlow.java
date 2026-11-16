package mod.gfix.dev.gravis.social;

import mod.gfix.dev.gravis.Gravis;
import net.fabricmc.api.EnvType;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerPlayerEntity;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.UUID;

/**
 * Tells each client who its teammates are, so the client can draw their
 * outline locally.
 *
 * <p>Every membership change pushes the full roster to every online
 * member; a player who joins the server receives theirs on the way in.
 * Nothing is sent to players outside the team, so the glow stays a
 * private affair between teammates.
 */
public final class TeamGlow {

    private static boolean payloadRegistered;

    private TeamGlow() {
    }

    /**
     * Registers the S2C payload. Safe to call from both entry points.
     */
    public static synchronized void registerPayload() {
        if (payloadRegistered) {
            return;
        }

        PayloadTypeRegistry.playS2C().register(
                GravisTeamPayload.TYPE,
                GravisTeamPayload.CODEC
        );

        payloadRegistered = true;
    }

    public static void initialize() {
        registerPayload();

        if (FabricLoader.getInstance().getEnvironmentType()
                != EnvType.SERVER) {
            return;
        }

        ServerPlayConnectionEvents.JOIN.register((handler, sender, server) -> {
            ServerPlayerEntity player = handler.getPlayer();

            if (player != null) {
                send(player, Teams.teamOf(player.getUuid()));
            }
        });
    }

    /** The UUIDs a client in this team should glow. */
    public static List<UUID> roster(Team team) {
        if (team == null) {
            return List.of();
        }

        return new ArrayList<>(team.members().keySet());
    }

    /** Pushes the current roster to every online member of the team. */
    public static void sync(MinecraftServer server, Team team) {
        if (server == null || team == null) {
            return;
        }

        List<UUID> roster = roster(team);

        for (UUID member : roster) {
            ServerPlayerEntity online = server.getPlayerManager().getPlayer(member);

            if (online != null) {
                send(online, roster);
            }
        }
    }

    /**
     * Clears the outline set of players who are no longer in a team. Used
     * when a team is deleted or a player leaves it: the roster they hold
     * would otherwise keep glowing players they can no longer coordinate
     * with.
     */
    public static void clear(MinecraftServer server, Collection<UUID> players) {
        if (server == null) {
            return;
        }

        for (UUID uuid : players) {
            ServerPlayerEntity online = server.getPlayerManager().getPlayer(uuid);

            if (online != null) {
                send(online, List.of());
            }
        }
    }

    private static void send(ServerPlayerEntity player, Team team) {
        send(player, roster(team));
    }

    private static void send(ServerPlayerEntity player, List<UUID> roster) {
        try {
            ServerPlayNetworking.send(
                    player,
                    new GravisTeamPayload(roster)
            );
        } catch (Exception exception) {
            /*
             * A client that has not registered the channel (an older build
             * mid-rollout) must not break the command that triggered the
             * sync.
             */
            Gravis.LOGGER.warn(
                    "Could not send the team roster to {}",
                    player.getGameProfile().name(),
                    exception
            );
        }
    }
}

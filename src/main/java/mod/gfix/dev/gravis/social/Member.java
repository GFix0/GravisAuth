package mod.gfix.dev.gravis.social;

import net.minecraft.server.network.ServerPlayerEntity;

import java.util.UUID;

/**
 * The two things the social managers need from a player. Keeping this
 * separate from {@code ServerPlayerEntity} lets the self-test exercise
 * the managers on a machine with no client and no server.
 */
public record Member(UUID uuid, String name) {

    public static Member of(ServerPlayerEntity player) {
        return new Member(player.getUuid(), player.getGameProfile().name());
    }
}

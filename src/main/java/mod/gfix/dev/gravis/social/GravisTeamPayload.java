package mod.gfix.dev.gravis.social;

import net.minecraft.network.RegistryByteBuf;
import net.minecraft.network.codec.PacketCodec;
import net.minecraft.network.codec.PacketCodecs;
import net.minecraft.network.packet.CustomPayload;
import net.minecraft.util.Identifier;
import net.minecraft.util.Uuids;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * The players whose outline a client should draw.
 *
 * <p>Vanilla's glowing flag is stored per entity and synced to every
 * tracker, so setting it on a team member would make them glow for the
 * whole server. Instead the server says "these are your teammates" and
 * the client decides what to draw, which keeps the effect local.
 *
 * <p>The list is the full roster, not a delta: a client replaces its set
 * with what arrives, so a lost or duplicated packet cannot leave a stale
 * name behind.
 */
public record GravisTeamPayload(List<UUID> members) implements CustomPayload {

    public static final Identifier ID =
            Identifier.of("gravis", "team");

    public static final CustomPayload.Id<GravisTeamPayload> TYPE =
            new CustomPayload.Id<>(ID);

    private static final PacketCodec<RegistryByteBuf, List<UUID>> LIST_CODEC =
            PacketCodecs.collection(
                    ArrayList::new,
                    Uuids.PACKET_CODEC,
                    64
            );

    public static final PacketCodec<RegistryByteBuf, GravisTeamPayload> CODEC =
            PacketCodec.tuple(
                    LIST_CODEC,
                    GravisTeamPayload::members,
                    GravisTeamPayload::new
            );

    @Override
    public CustomPayload.Id<? extends CustomPayload> getId() {
        return TYPE;
    }
}

package mod.gfix.dev.gravis.world.wasteland;

import net.minecraft.network.RegistryByteBuf;
import net.minecraft.network.codec.PacketCodec;
import net.minecraft.network.codec.PacketCodecs;
import net.minecraft.network.packet.CustomPayload;
import net.minecraft.util.Identifier;

/**
 * Tells a client whether the player is the wasteland owner.
 *
 * <p>The client already knows which dimension it is in, so this only
 * carries the one fact it cannot see: whether the local player owns the
 * place. The debug HUD mixin uses it to hide the coordinates from
 * everybody else, and the owner check is a LuckPerms node, which only
 * the server can read.
 */
public record GravisWastelandPayload(boolean owner) implements CustomPayload {

    public static final Identifier ID =
            Identifier.of("gravis", "wasteland");

    public static final CustomPayload.Id<GravisWastelandPayload> TYPE =
            new CustomPayload.Id<>(ID);

    public static final PacketCodec<RegistryByteBuf, GravisWastelandPayload>
            CODEC = PacketCodec.tuple(
                    PacketCodecs.BOOLEAN,
                    GravisWastelandPayload::owner,
                    GravisWastelandPayload::new
            );

    @Override
    public CustomPayload.Id<? extends CustomPayload> getId() {
        return TYPE;
    }
}

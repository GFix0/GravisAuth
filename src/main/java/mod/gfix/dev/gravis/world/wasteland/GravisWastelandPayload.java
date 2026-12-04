package mod.gfix.dev.gravis.world.wasteland;

import net.minecraft.network.RegistryByteBuf;
import net.minecraft.network.codec.PacketCodec;
import net.minecraft.network.codec.PacketCodecs;
import net.minecraft.network.packet.CustomPayload;
import net.minecraft.util.Identifier;

/**
 * Tells a client whether the player is the wasteland owner.
 *
 * <p>The client can see its own depth, but not whether the player owns
 * the place: that is a LuckPerms node, which only the server can read.
 * The debug HUD mixin uses this flag to decide whether to show the
 * coordinates under the Overworld floor.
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

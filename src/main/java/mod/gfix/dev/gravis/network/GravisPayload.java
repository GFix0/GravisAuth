package mod.gfix.dev.gravis.network;

import net.minecraft.network.PacketByteBuf;
import net.minecraft.network.codec.PacketCodec;
import net.minecraft.network.codec.PacketCodecs;
import net.minecraft.network.packet.CustomPayload;
import net.minecraft.util.Identifier;

public record GravisPayload(String message) implements CustomPayload {

    public static final Identifier ID =
            Identifier.of("gravis", "auth");

    public static final CustomPayload.Id<GravisPayload> TYPE =
            new CustomPayload.Id<>(ID);

    public static final PacketCodec<PacketByteBuf, GravisPayload> CODEC =
            PacketCodec.tuple(
                    PacketCodecs.string(32767),
                    GravisPayload::message,
                    GravisPayload::new
            );

    @Override
    public CustomPayload.Id<? extends CustomPayload> getId() {
        return TYPE;
    }
}
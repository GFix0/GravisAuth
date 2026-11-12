package mod.gfix.dev.gravis.feature;

import mod.gfix.dev.gravis.Gravis;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.minecraft.network.packet.s2c.play.SubtitleS2CPacket;
import net.minecraft.network.packet.s2c.play.TitleFadeS2CPacket;
import net.minecraft.network.packet.s2c.play.TitleS2CPacket;
import net.minecraft.server.network.ServerPlayNetworkHandler;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.stat.Stats;
import net.minecraft.text.Text;

/**
 * Greets a player on the very first join of a season.
 *
 * "First" is read from the vanilla statistic that counts quits: a fresh
 * player data file has zero, and it becomes one the moment they leave.
 * A client that crashes before ever disconnecting is greeted twice,
 * which is the harmless direction to be wrong in.
 */
public final class FirstJoin {

    private FirstJoin() {
    }

    public static void initialize() {
        ServerPlayConnectionEvents.JOIN.register(
                (handler, sender, server) -> welcome(handler)
        );
    }

    private static void welcome(ServerPlayNetworkHandler handler) {
        if (!Gravis.CONFIG.enabled || !Gravis.CONFIG.firstJoinWelcome) {
            return;
        }

        ServerPlayerEntity player = handler.getPlayer();

        if (player == null) {
            return;
        }

        int quits = player.getStatHandler()
                .getStat(Stats.CUSTOM, Stats.LEAVE_GAME);

        if (quits > 0) {
            return;
        }

        player.networkHandler.sendPacket(new TitleFadeS2CPacket(10, 70, 20));
        player.networkHandler.sendPacket(new TitleS2CPacket(
                Text.literal(Gravis.CONFIG.welcomeTitle)
        ));
        player.networkHandler.sendPacket(new SubtitleS2CPacket(
                Text.literal(Gravis.CONFIG.welcomeSubtitle)
        ));

        for (String line : Gravis.CONFIG.welcomeMessage.split("\n")) {
            if (!line.isBlank()) {
                player.sendMessage(Text.literal(line), false);
            }
        }
    }
}

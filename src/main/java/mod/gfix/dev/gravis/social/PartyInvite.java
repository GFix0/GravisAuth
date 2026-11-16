package mod.gfix.dev.gravis.social;

import java.util.UUID;

/** Who invited a player to a party, and until when the invite is valid. */
public record PartyInvite(UUID inviter, String inviterName, long expiresAt) {
}

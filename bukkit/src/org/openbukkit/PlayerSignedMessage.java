// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import java.time.Instant;
import java.util.UUID;
import net.kyori.adventure.chat.SignedMessage;
import net.kyori.adventure.identity.Identity;
import net.kyori.adventure.text.Component;

/**
 * A chat message as the chat events hand it out: what the player wrote, with the signature that
 * deletes it later. {@code signature} is null for an unsigned message, {@code unsignedContent}
 * for one whose text no decoration changed.
 */
record PlayerSignedMessage(
        Identity identity, Instant timestamp, long salt, String message, Signature signature, Component unsignedContent)
        implements SignedMessage {
    /** The signed message of {@code player}, shown as {@code decorated}. */
    static PlayerSignedMessage signed(
            UUID player, String message, Component decorated, byte[] signature, Instant timestamp, long salt) {
        return new PlayerSignedMessage(
                Identity.identity(player),
                timestamp,
                salt,
                message,
                SignedMessage.signature(signature),
                changed(message, decorated));
    }

    /** The unsigned message of {@code player}: written now, without salt, as in Vanilla. */
    static PlayerSignedMessage unsigned(UUID player, String message, Component decorated) {
        return new PlayerSignedMessage(
                Identity.identity(player), Instant.now(), 0, message, null, changed(message, decorated));
    }

    private static Component changed(String message, Component decorated) {
        return decorated.equals(Component.text(message)) ? null : decorated;
    }

    /** A line a plugin lets a player say ({@code Player.chat}): a system message, as on Paper. */
    static PlayerSignedMessage system(String message) {
        return new PlayerSignedMessage(Identity.nil(), Instant.now(), 0, message, null, null);
    }
}

// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import java.util.UUID;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TranslatableComponent;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;

/**
 * #746: what the layer builds itself for the events (the chat message of the chat events, the
 * unknown command message) and the world difficulty, which reaches the server's worlds 1.11
 * property when available.
 */
final class SelfTest746 {
    private SelfTest746() {}

    private static void check(boolean ok, String what) {
        if (!ok) {
            throw new AssertionError(what);
        }
    }

    static void run(VWorld world) {
        signedMessage();
        unknownCommand();
        difficulty(world);
    }

    private static void signedMessage() {
        UUID id = UUID.randomUUID();
        var m = PlayerSignedMessage.unsigned(id, "hi", Component.text("hi"));
        check(m.identity().uuid().equals(id), "signed message: sender identity");
        check(m.message().equals("hi") && !m.isSystem(), "signed message: text, not a system message");
        check(!m.canDelete() && m.signature() == null && m.unsignedContent() == null, "signed message: unsigned");
        check(m.timestamp() != null, "signed message: timestamp");
        check(PlayerSignedMessage.system("hi").isSystem(), "signed message: a plugin's line is a system message");
    }

    private static void unknownCommand() {
        Component error = Component.translatable("command.unknown.command");
        Component m = ClientEvents.unknownMessage(error, "nope 1");
        check(m.color() == NamedTextColor.RED && m.children().size() == 3, "unknown command: red composite");
        check(m.children().get(0).equals(error), "unknown command: the error first");
        Component context = m.children().get(2);
        check(
                context.color() == NamedTextColor.GRAY
                        && context.clickEvent() != null
                        && context.clickEvent().action() == ClickEvent.Action.SUGGEST_COMMAND
                        && context.clickEvent().payload() instanceof ClickEvent.Payload.Text p
                        && p.value().equals("/nope 1"),
                "unknown command: context suggests the line");
        check(
                context.children().get(0).hasDecoration(TextDecoration.UNDERLINED)
                        && context.children().get(1) instanceof TranslatableComponent t
                        && t.key().equals("command.context.here"),
                "unknown command: marked input and 'here'");
        Component other = Component.translatable("command.unknown.argument");
        check(ClientEvents.unknownMessage(other, "x") == other, "unknown command: other errors unchanged");
    }

    private static void difficulty(VWorld world) {
        if (NativeProps.hasDifficulty()) {
            var before = world.getDifficulty();
            world.setDifficulty(org.bukkit.Difficulty.HARD);
            check(world.getDifficulty() == org.bukkit.Difficulty.HARD, "difficulty: set through the world property");
            world.setDifficulty(before);
            check(world.getDifficulty() == before, "difficulty: set back");
        } else {
            try {
                world.getDifficulty();
                throw new AssertionError("Missing world difficulty was reported as available");
            } catch (UnsupportedOperationException expected) {
                // Older hosts cannot report the live value.
            }
        }
    }
}

// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.event.HoverEvent;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextColor;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.openbukkit.abi.SoulCore;
import org.openbukkit.jvm.Native;

/**
 * What the layer says in the server's name (answers of {@code /soulshale plugins}, which Paper
 * does not have), in the look of the server's own commands: grey text, values white, commands
 * gold, mistakes red, and {@code Soulshale » } in front.
 */
final class Notice {
    private static final TextColor ACCENT = TextColor.color(0xe6b04a);

    private Notice() {}

    /** Plain text. */
    static Component text(String text) {
        return Component.text(text, NamedTextColor.GRAY);
    }

    /** A name or a number. */
    static Component value(String text) {
        return Component.text(text, NamedTextColor.WHITE);
    }

    /** What went wrong. */
    static Component error(String text) {
        return Component.text(text, NamedTextColor.RED);
    }

    /** The part of a mistake that is wrong. */
    static Component faulty(String text) {
        return error(text).decorate(TextDecoration.UNDERLINED);
    }

    /** A command to type as it stands; a click puts it into the chat field. */
    static Component command(String command) {
        return Component.text(command, ACCENT)
                .clickEvent(ClickEvent.suggestCommand(command))
                .hoverEvent(HoverEvent.showText(text("Fills in " + command)));
    }

    /** The message of these parts with the name in front. */
    static Component message(Component... parts) {
        return Component.text()
                .append(Component.text("Soulshale", ACCENT))
                .append(Component.text(" » ", NamedTextColor.DARK_GRAY))
                .append(parts)
                .build();
    }

    /** Answers the sender, the console without colours; a player's answer goes to the log as well. */
    static void tell(CommandSender who, Component... parts) {
        Component message = message(parts);
        if (!(who instanceof Player)) {
            who.sendMessage(Component.text(plain(message)));
            return;
        }
        who.sendMessage(message);
        boolean problem = parts.length > 0 && NamedTextColor.RED.equals(parts[0].color());
        Native.log(
                problem ? SoulCore.LOG_LEVEL_WARN : SoulCore.LOG_LEVEL_INFO,
                "[" + who.getName() + "] "
                        + plain(Component.text().append(parts).build()));
    }

    private static String plain(Component text) {
        return PlainTextComponentSerializer.plainText().serialize(text);
    }
}

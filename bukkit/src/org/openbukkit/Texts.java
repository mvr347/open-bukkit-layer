// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.gson.GsonComponentSerializer;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import net.kyori.adventure.translation.GlobalTranslator;

/** Text conversion between Bukkit's forms and the host's (plain or JSON). */
public final class Texts {
    private Texts() {}

    /** JSON of a component (the host's texts: plugin translations are rendered per player from now on). */
    public static String json(Component c) {
        PacketTranslations.check();
        return GsonComponentSerializer.gson().serialize(c);
    }

    /**
     * A component for a player of a locale: the translations plugins registered with Adventure's
     * global translator rendered into it, as Paper renders them on sending (unchanged while none are).
     */
    public static Component translated(Component c, java.util.Locale locale) {
        if (c == null || !GlobalTranslator.translator().sources().iterator().hasNext()) {
            return c;
        }
        PacketTranslations.check();
        return GlobalTranslator.render(c, locale);
    }

    /** A legacy string with section-sign codes as a component. */
    public static Component legacy(String s) {
        return LegacyComponentSerializer.legacySection().deserialize(s == null ? "" : s);
    }

    /** JSON of a legacy string with section-sign codes. */
    public static String legacyJson(String s) {
        return json(LegacyComponentSerializer.legacySection().deserialize(s));
    }

    /**
     * The console's serializer: section-sign codes with hex colours as {@code §x§r§r§g§g§b§b}, which
     * the server log shows as terminal colours (or strips where colours are off, and in log files).
     */
    private static final LegacyComponentSerializer CONSOLE = LegacyComponentSerializer.builder()
            .character(LegacyComponentSerializer.SECTION_CHAR)
            .hexColors()
            .useUnusualXRepeatedCharacterHexFormat()
            .build();

    /** A component as a console line, colours as section-sign codes. */
    public static String console(Component c) {
        return CONSOLE.serialize(c);
    }

    /**
     * {@code ComponentLogger}'s service: components logged by plugins keep their colours on the
     * console, with the plugins' translations for the default locale as on Paper.
     */
    public static final class ConsoleLoggers implements net.kyori.adventure.text.logger.slf4j.ComponentLoggerProvider {
        @Override
        public net.kyori.adventure.text.logger.slf4j.ComponentLogger logger(LoggerHelper helper, String name) {
            return helper.delegating(
                    org.slf4j.LoggerFactory.getLogger(name),
                    c -> console(GlobalTranslator.render(c, java.util.Locale.getDefault())));
        }
    }

    /**
     * BungeeCord's serializer of the format since 1.21.5, as Paper's {@code CraftChatMessage}: plugins that
     * bring their own component classes (WorldEdit) make this one know them, not the default (1.16).
     */
    private static final class Bungee {
        static final net.md_5.bungee.chat.VersionedComponentSerializer SERIALIZER =
                net.md_5.bungee.chat.VersionedComponentSerializer.forVersion(net.md_5.bungee.chat.ChatVersion.V1_21_5);
    }

    /** A component as BungeeCord chat components. */
    static net.md_5.bungee.api.chat.BaseComponent[] toBungee(Component c) {
        return Bungee.SERIALIZER.parse(json(c));
    }

    /** BungeeCord chat components (Spigot's {@code spigot().sendMessage}) as one component. */
    public static Component bungee(net.md_5.bungee.api.chat.BaseComponent... components) {
        if (components == null || components.length == 0) {
            return Component.empty();
        }
        try {
            return GsonComponentSerializer.gson().deserialize(Bungee.SERIALIZER.toString(components));
        } catch (RuntimeException e) {
            // JSON Adventure cannot read (a plugin's own component class): the text with its colours.
            return LegacyComponentSerializer.legacySection()
                    .deserialize(net.md_5.bungee.api.chat.BaseComponent.toLegacyText(components));
        }
    }
}

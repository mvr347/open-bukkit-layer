// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TextComponent;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.Style;
import net.kyori.adventure.text.format.TextColor;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.serializer.gson.GsonComponentSerializer;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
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

    /** Code characters of the named colours, in the order of their values. */
    private static final NamedTextColor[] COLORS = {
        NamedTextColor.BLACK, NamedTextColor.DARK_BLUE, NamedTextColor.DARK_GREEN, NamedTextColor.DARK_AQUA,
        NamedTextColor.DARK_RED, NamedTextColor.DARK_PURPLE, NamedTextColor.GOLD, NamedTextColor.GRAY,
        NamedTextColor.DARK_GRAY, NamedTextColor.BLUE, NamedTextColor.GREEN, NamedTextColor.AQUA,
        NamedTextColor.RED, NamedTextColor.LIGHT_PURPLE, NamedTextColor.YELLOW, NamedTextColor.WHITE
    };

    private static final String HEX_DIGITS = "0123456789abcdef";

    /** The decorations by {@link #DECORATION_CODES}, in the order CraftBukkit writes them. */
    private static final TextDecoration[] DECORATIONS = {
        TextDecoration.BOLD,
        TextDecoration.ITALIC,
        TextDecoration.UNDERLINED,
        TextDecoration.STRIKETHROUGH,
        TextDecoration.OBFUSCATED
    };

    private static final String DECORATION_CODES = "lonmk";

    /** The index of a decoration by its name in a text, -1 for none; {@link #decorationCodes} takes the bits. */
    static int decoration(String name) {
        for (int i = 0; i < DECORATIONS.length; i++) {
            if (DECORATIONS[i].toString().equals(name)) {
                return i;
            }
        }
        return -1;
    }

    static String decorationCodes(int decorations) {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < DECORATIONS.length; i++) {
            if ((decorations & 1 << i) != 0) {
                out.append('§').append(DECORATION_CODES.charAt(i));
            }
        }
        return out.toString();
    }

    /** Web addresses, which CraftBukkit makes clickable. */
    private static final Pattern LINK = Pattern.compile(
            "(?:https?://)?[-\\w.]{2,}\\.[a-z]{2,4}.*?(?=[.?!,;:]?(?:[ §]|$))", Pattern.CASE_INSENSITIVE);

    /**
     * A name, title or lore line set as a legacy string, as CraftBukkit's {@code CraftChatMessage} reads it:
     * its first line, one child with its whole style for every run between codes. The first colour turns
     * the decorations off, so that an item's name is not italic.
     */
    public static Component fromString(String s) {
        int line = s.indexOf('\n');
        return fromText(line < 0 ? s : s.substring(0, line));
    }

    private static final Pattern FORMAT = Pattern.compile("(?i)§x(?:§[0-9a-f]){6}|§[0-9a-fk-or]");

    /**
     * The lines of {@code text} that get a component in CraftBukkit's {@code CraftChatMessage}: the first always, others only with
     * text or a format nothing was written in yet. A line starts in the format the last one ended in.
     */
    public static java.util.List<String> lines(String text) {
        var lines = new java.util.ArrayList<String>();
        String format = "";
        boolean unused = false;
        for (String line : (text == null ? "" : text).split("\n", -1)) {
            String start = format;
            boolean written = false;
            int at = 0;
            var codes = FORMAT.matcher(line);
            while (codes.find()) {
                if (codes.start() > at) {
                    written = true;
                }
                at = codes.end();
                unused = true;
                String code = codes.group();
                boolean adds = code.length() == 2 && "klmno".indexOf(Character.toLowerCase(code.charAt(1))) >= 0;
                format = adds ? format + code : code;
            }
            if (at < line.length()) {
                written = true;
                unused = false;
            }
            if (lines.isEmpty() || written || unused) {
                lines.add(start + line);
            }
        }
        return lines;
    }

    /** {@link #fromString} of a text that keeps its lines (boss bars, book pages, text displays). */
    public static Component fromText(String s) {
        TextComponent.Builder out = Component.text();
        Style style = Style.empty();
        StringBuilder hex = null;
        boolean reset = false;
        boolean open = false;
        int from = 0;
        for (int i = s.indexOf('§'); i >= 0 && i + 1 < s.length(); i = s.indexOf('§', i)) {
            char code = Character.toLowerCase(s.charAt(i + 1));
            int color = HEX_DIGITS.indexOf(code);
            int decoration = DECORATION_CODES.indexOf(code);
            if (color < 0 && decoration < 0 && code != 'r' && code != 'x') {
                i++;
                continue;
            }
            if (i > from) {
                open = runs(out, s, from, i, style, open);
            }
            i += 2;
            from = i;
            open = true;
            if (code == 'x') {
                hex = new StringBuilder("#");
            } else if (hex != null) {
                if (hex.append(code).length() == 7) {
                    style = plain(Style.empty(), true).color(TextColor.fromHexString(hex.toString()));
                    hex = null;
                }
            } else if (decoration >= 0) {
                style = style.decorate(DECORATIONS[decoration]);
            } else {
                style = plain(style, !reset).color(color < 0 ? null : COLORS[color]);
                reset = true;
            }
        }
        if (from < s.length()) {
            open = runs(out, s, from, s.length(), style, open);
        }
        if (open) {
            out.append(Component.text("", style));
        }
        return out.build();
    }

    /** The style a colour starts from: italic and the decorations of {@code before} off, or {@code all} of them. */
    private static Style plain(Style before, boolean all) {
        Style.Builder out = Style.style();
        for (TextDecoration d : DECORATIONS) {
            if (all || d == TextDecoration.ITALIC || before.hasDecoration(d)) {
                out.decoration(d, false);
            }
        }
        return out.build();
    }

    /** Adds a run of one style, its links apart; whether an empty run has to end the text ({@code open}: a code came before). */
    private static boolean runs(TextComponent.Builder out, String s, int from, int to, Style style, boolean open) {
        if (s.indexOf('.', from, to) >= 0) {
            Matcher link = LINK.matcher(s).useTransparentBounds(true).useAnchoringBounds(false);
            link.region(from, to);
            while (link.find()) {
                if (link.start() > from) {
                    out.append(Component.text(s.substring(from, link.start()), style));
                    open = false;
                }
                out.append(Component.text(link.group(), link(style, link.group())));
                from = link.end();
            }
        }
        if (from == to) {
            return open;
        }
        out.append(Component.text(s.substring(from, to), style));
        return false;
    }

    private static Style link(Style style, String text) {
        String url = text.startsWith("http://") || text.startsWith("https://") ? text : "http://" + text;
        try {
            return style.clickEvent(ClickEvent.openUrl(new java.net.URI(url).toString()));
        } catch (java.net.URISyntaxException e) {
            return style;
        }
    }

    /**
     * A text as the legacy string CraftBukkit's getters return ({@code CraftChatMessage.fromComponent}):
     * every part writes its own style, also what it shares with the part before.
     */
    public static String toLegacy(Component c) {
        StringBuilder out = new StringBuilder();
        toLegacy(c, out, false);
        return out.toString();
    }

    /** Writes a part and its children; whether a format is on after them ({@code styled}: before them). */
    private static boolean toLegacy(Component c, StringBuilder out, boolean styled) {
        TextColor color = c.color();
        if (color != null) {
            NamedTextColor named = NamedTextColor.namedColor(color.value());
            if (named != null) {
                out.append('§')
                        .append(HEX_DIGITS.charAt(
                                java.util.Arrays.asList(COLORS).indexOf(named)));
            } else {
                out.append("§x");
                String hex = String.format(java.util.Locale.ROOT, "%06X", color.value());
                hex.chars().forEach(digit -> out.append('§').append((char) digit));
            }
            styled = true;
        } else if (styled && !(c instanceof TextComponent t && t.content().isEmpty())) {
            out.append("§r");
            styled = false;
        }
        for (int i = 0; i < DECORATIONS.length; i++) {
            if (c.hasDecoration(DECORATIONS[i])) {
                out.append('§').append(DECORATION_CODES.charAt(i));
                styled = true;
            }
        }
        out.append(
                c instanceof TextComponent t
                        ? t.content()
                        : PlainTextComponentSerializer.plainText().serialize(c.children(java.util.List.of())));
        for (Component child : c.children()) {
            styled = toLegacy(child, out, styled);
        }
        return styled;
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

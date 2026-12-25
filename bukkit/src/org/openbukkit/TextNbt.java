// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import com.google.gson.JsonElement;
import com.google.gson.JsonPrimitive;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TextComponent;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.Style;
import net.kyori.adventure.text.format.TextColor;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.serializer.gson.GsonComponentSerializer;

/**
 * Texts as the NBT values {@link Snbt} uses, equal to the text's JSON form read as SNBT. Plain
 * texts with colours and decorations, as item names and lore are, take no way through JSON.
 */
final class TextNbt {
    private TextNbt() {}

    /** In the order of the JSON form. */
    private static final TextDecoration[] DECORATIONS = {
        TextDecoration.BOLD,
        TextDecoration.ITALIC,
        TextDecoration.UNDERLINED,
        TextDecoration.STRIKETHROUGH,
        TextDecoration.OBFUSCATED
    };

    static Object of(Component text) {
        Object plain = plain(text);
        return plain != null ? plain : value(GsonComponentSerializer.gson().serializeToTree(text));
    }

    /** A text of literal parts with colours and decorations alone; null for any other. */
    private static Object plain(Component c) {
        if (!(c instanceof TextComponent text)) {
            return null;
        }
        Style style = c.style();
        List<Component> children = c.children();
        if (style.isEmpty() && children.isEmpty()) {
            return text.content();
        }
        if (style.font() != null
                || style.shadowColor() != null
                || style.clickEvent() != null
                || style.hoverEvent() != null
                || style.insertion() != null) {
            return null;
        }
        Map<String, Object> out = new LinkedHashMap<>(8);
        for (TextDecoration d : DECORATIONS) {
            TextDecoration.State state = style.decoration(d);
            if (state != TextDecoration.State.NOT_SET) {
                out.put(d.toString(), state == TextDecoration.State.TRUE);
            }
        }
        TextColor color = style.color();
        if (color != null) {
            out.put("color", color instanceof NamedTextColor named ? named.toString() : color.asHexString());
        }
        if (!children.isEmpty()) {
            List<Object> extra = new ArrayList<>(children.size());
            for (Component child : children) {
                Object v = plain(child);
                if (v == null) {
                    return null;
                }
                extra.add(v);
            }
            out.put("extra", extra);
        }
        out.put("text", text.content());
        return out;
    }

    /** A JSON value as {@link Snbt#parse} reads its text. */
    private static Object value(JsonElement json) {
        if (json.isJsonObject()) {
            Map<String, Object> out = new LinkedHashMap<>();
            for (var e : json.getAsJsonObject().entrySet()) {
                if (!e.getValue().isJsonNull()) {
                    out.put(e.getKey(), value(e.getValue()));
                }
            }
            return out;
        }
        if (json.isJsonArray()) {
            List<Object> out = new ArrayList<>(json.getAsJsonArray().size());
            json.getAsJsonArray().forEach(x -> out.add(value(x)));
            return out;
        }
        if (json instanceof JsonPrimitive p) {
            return p.isString() ? p.getAsString() : p.isBoolean() ? p.getAsBoolean() : Snbt.parse(p.getAsString());
        }
        return "null";
    }
}

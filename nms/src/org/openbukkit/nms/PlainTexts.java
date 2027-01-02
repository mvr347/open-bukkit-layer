// SPDX-License-Identifier: Apache-2.0
package org.openbukkit.nms;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.nio.charset.StandardCharsets;
import java.util.List;
import net.minecraft.nbt.ByteTag;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.FontDescription;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.Style;
import net.minecraft.network.chat.TextColor;
import net.minecraft.network.chat.contents.PlainTextContents;

/**
 * The NBT of texts of plain letters, colours and decorations, without Mojang's codec, whose general
 * way costs several times as much. Plugins send such texts, often long ones with a colour per letter,
 * to every player many times a second. Anything else is left to the codec.
 */
final class PlainTexts {
    private PlainTexts() {}

    /** Deeper texts are left to the codec, which decides what it does with them. */
    private static final int DEPTH = 64;

    private static final VarHandle COLOR, SHADOW, BOLD, ITALIC, UNDERLINED, STRIKETHROUGH, OBFUSCATED;
    private static final VarHandle CLICK, HOVER, INSERTION, FONT;
    /** The name of a color that has one. */
    private static final VarHandle COLOR_NAME;

    static {
        try {
            MethodHandles.Lookup style = MethodHandles.privateLookupIn(Style.class, MethodHandles.lookup());
            COLOR = style.findVarHandle(Style.class, "color", TextColor.class);
            SHADOW = style.findVarHandle(Style.class, "shadowColor", Integer.class);
            BOLD = style.findVarHandle(Style.class, "bold", Boolean.class);
            ITALIC = style.findVarHandle(Style.class, "italic", Boolean.class);
            UNDERLINED = style.findVarHandle(Style.class, "underlined", Boolean.class);
            STRIKETHROUGH = style.findVarHandle(Style.class, "strikethrough", Boolean.class);
            OBFUSCATED = style.findVarHandle(Style.class, "obfuscated", Boolean.class);
            CLICK = style.findVarHandle(Style.class, "clickEvent", ClickEvent.class);
            HOVER = style.findVarHandle(Style.class, "hoverEvent", HoverEvent.class);
            INSERTION = style.findVarHandle(Style.class, "insertion", String.class);
            COLOR_NAME = MethodHandles.privateLookupIn(TextColor.class, MethodHandles.lookup())
                    .findVarHandle(TextColor.class, "name", String.class);
            FONT = style.findVarHandle(Style.class, "font", FontDescription.class);
        } catch (ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    /** What Mojang's codec makes of {@code text}; null when it has to do it itself. */
    static Tag tag(Component text) {
        return tag(text, 0);
    }

    private static Tag tag(Component text, int depth) {
        if (depth > DEPTH
                || !(text instanceof MutableComponent)
                || !(text.getContents() instanceof PlainTextContents contents)) {
            return null;
        }
        String letters = contents.text();
        Style style = text.getStyle();
        List<Component> siblings = text.getSiblings();
        if (letters == null || style == null) {
            return null;
        }
        boolean alone = siblings.isEmpty();
        if (alone && style.isEmpty()) {
            return StringTag.valueOf(letters);
        }
        if ((Integer) SHADOW.get(style) != null
                || (ClickEvent) CLICK.get(style) != null
                || (HoverEvent) HOVER.get(style) != null
                || (String) INSERTION.get(style) != null
                || (FontDescription) FONT.get(style) != null) {
            return null;
        }
        // The order of a compound's fields on the wire follows from the order they come in here.
        CompoundTag tag = new CompoundTag();
        tag.put("text", StringTag.valueOf(letters));
        if (!alone) {
            ListTag extra = new ListTag();
            for (Component sibling : siblings) {
                Tag one = tag(sibling, depth + 1);
                if (one == null) {
                    return null;
                }
                extra.add(one);
            }
            tag.put("extra", extra);
        }
        TextColor color = (TextColor) COLOR.get(style);
        if (color != null) {
            tag.put("color", StringTag.valueOf(name(color)));
        }
        put(tag, "bold", (Boolean) BOLD.get(style));
        put(tag, "italic", (Boolean) ITALIC.get(style));
        put(tag, "underlined", (Boolean) UNDERLINED.get(style));
        put(tag, "strikethrough", (Boolean) STRIKETHROUGH.get(style));
        put(tag, "obfuscated", (Boolean) OBFUSCATED.get(style));
        return tag;
    }

    /** {@link TextColor#serialize}, whose formatter costs more than the rest of a text. */
    private static String name(TextColor color) {
        int value = color.getValue();
        if ((String) COLOR_NAME.get(color) != null || value >>> 24 != 0) {
            return color.serialize();
        }
        byte[] hex = {'#', 0, 0, 0, 0, 0, 0};
        for (int i = 6; i > 0; i--, value >>>= 4) {
            hex[i] = (byte) "0123456789ABCDEF".charAt(value & 15);
        }
        return new String(hex, StandardCharsets.ISO_8859_1);
    }

    private static void put(CompoundTag tag, String name, Boolean value) {
        if (value != null) {
            tag.put(name, ByteTag.valueOf(value));
        }
    }
}

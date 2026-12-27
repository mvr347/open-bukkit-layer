// SPDX-License-Identifier: GPL-3.0-only
package org.bukkit.craftbukkit.util;

import io.papermc.paper.adventure.PaperAdventure;
import org.openbukkit.NmsMode;
import org.openbukkit.Texts;

/** Compatibility name: texts between legacy strings, JSON and Mojang's {@code Component} (NMS mode). */
public final class CraftChatMessage {
    private CraftChatMessage() {}

    public static net.minecraft.network.chat.Component fromStringOrNull(String text) {
        return fromStringOrNull(text, false);
    }

    public static net.minecraft.network.chat.Component fromStringOrNull(String text, boolean keepNewlines) {
        return text == null || text.isEmpty() ? null : fromString(text, keepNewlines)[0];
    }

    public static net.minecraft.network.chat.Component fromStringOrEmpty(String text) {
        return text == null ? net.minecraft.network.chat.Component.empty() : fromString(text)[0];
    }

    public static net.minecraft.network.chat.Component[] fromString(String text) {
        return fromString(text, false);
    }

    /** Legacy text as one component with its new lines, or without them as one component per line. */
    public static net.minecraft.network.chat.Component[] fromString(String text, boolean keepNewlines) {
        NmsMode.require("CraftChatMessage.fromString");
        if (keepNewlines) {
            return new net.minecraft.network.chat.Component[] {PaperAdventure.asVanilla(Texts.fromText(text))};
        }
        String[] lines = text.split("\n", -1);
        var out = new net.minecraft.network.chat.Component[lines.length];
        for (int i = 0; i < lines.length; i++) {
            out[i] = PaperAdventure.asVanilla(Texts.fromString(lines[i]));
        }
        return out;
    }

    public static net.minecraft.network.chat.Component[] fromString(String text, boolean keepNewlines, boolean plain) {
        return fromString(text, keepNewlines);
    }

    public static net.minecraft.network.chat.Component fromJSON(String json) {
        NmsMode.require("CraftChatMessage.fromJSON");
        return org.openbukkit.nms.Values.text(json);
    }

    public static net.minecraft.network.chat.Component fromJSONOrNull(String json) {
        return json == null ? null : fromJSON(json);
    }

    public static String toJSON(net.minecraft.network.chat.Component text) {
        return org.openbukkit.nms.Values.toJson(text);
    }

    public static String fromComponent(net.minecraft.network.chat.Component text) {
        return text == null ? "" : Texts.toLegacy(PaperAdventure.asAdventure(text));
    }
}

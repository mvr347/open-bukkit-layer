// SPDX-License-Identifier: GPL-3.0-only
package org.bukkit.craftbukkit.util;

import dev.soulshale.bukkit.NmsMode;
import io.papermc.paper.adventure.PaperAdventure;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;

/** Compatibility name: texts between legacy strings, JSON and Mojang's {@code Component} (NMS mode). */
public final class CraftChatMessage {
    private CraftChatMessage() {}

    public static net.minecraft.network.chat.Component fromStringOrNull(String text) {
        return text == null || text.isEmpty() ? null : fromString(text)[0];
    }

    public static net.minecraft.network.chat.Component fromStringOrNull(String text, boolean keepNewlines) {
        return text == null || text.isEmpty() ? null : fromString(text, keepNewlines)[0];
    }

    public static net.minecraft.network.chat.Component fromStringOrEmpty(String text) {
        return text == null ? net.minecraft.network.chat.Component.empty() : fromString(text)[0];
    }

    public static net.minecraft.network.chat.Component[] fromString(String text) {
        NmsMode.require("CraftChatMessage.fromString");
        return new net.minecraft.network.chat.Component[] {
            PaperAdventure.asVanilla(LegacyComponentSerializer.legacySection().deserialize(text))
        };
    }

    /** As {@link #fromString(String)}: legacy text is one component here, new lines kept or not. */
    public static net.minecraft.network.chat.Component[] fromString(String text, boolean keepNewlines) {
        return fromString(keepNewlines ? text : text.replace("\n", ""));
    }

    public static net.minecraft.network.chat.Component[] fromString(String text, boolean keepNewlines, boolean plain) {
        return fromString(text, keepNewlines);
    }

    public static net.minecraft.network.chat.Component fromJSON(String json) {
        NmsMode.require("CraftChatMessage.fromJSON");
        return dev.soulshale.nms.Values.text(json);
    }

    public static net.minecraft.network.chat.Component fromJSONOrNull(String json) {
        return json == null ? null : fromJSON(json);
    }

    public static String toJSON(net.minecraft.network.chat.Component text) {
        return dev.soulshale.nms.Values.toJson(text);
    }

    public static String fromComponent(net.minecraft.network.chat.Component text) {
        return text == null ? "" : LegacyComponentSerializer.legacySection().serialize(PaperAdventure.asAdventure(text));
    }
}

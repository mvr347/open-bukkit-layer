// SPDX-License-Identifier: GPL-3.0-only
package org.bukkit.craftbukkit;

import dev.soulshale.bukkit.NmsMode;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.sounds.SoundEvent;
import org.bukkit.NamespacedKey;
import org.bukkit.Registry;
import org.bukkit.Sound;
import org.bukkit.craftbukkit.util.CraftNamespacedKey;

/** Compatibility name: converts between Mojang's {@link SoundEvent} and Bukkit's {@link Sound} (NMS mode). */
public final class CraftSound {
    private CraftSound() {}

    public static Sound minecraftToBukkit(SoundEvent minecraft) {
        if (minecraft == null) {
            return null;
        }
        NmsMode.require("CraftSound.minecraftToBukkit");
        Identifier id = BuiltInRegistries.SOUND_EVENT.getKey(minecraft);
        if (id == null) {
            return null;
        }
        NamespacedKey key = NamespacedKey.fromString(id.toString());
        return key == null ? null : Registry.SOUNDS.get(key);
    }

    public static SoundEvent bukkitToMinecraft(Sound bukkit) {
        if (bukkit == null) {
            return null;
        }
        NmsMode.require("CraftSound.bukkitToMinecraft");
        return BuiltInRegistries.SOUND_EVENT.getValue(CraftNamespacedKey.toMinecraft(bukkit.getKey()));
    }
}

// SPDX-License-Identifier: GPL-3.0-only
package org.bukkit.craftbukkit.entity;

import dev.soulshale.bukkit.VWorld;
import java.util.UUID;
import org.bukkit.entity.Slime;

/** Compatibility name of slime entities (NMS mode). */
public abstract class CraftSlime extends CraftMob implements Slime {
    protected CraftSlime(VWorld world, UUID uuid) {
        super(world, uuid);
    }

    @Override
    public net.minecraft.world.entity.monster.cubemob.Slime getHandle() {
        return (net.minecraft.world.entity.monster.cubemob.Slime) super.getHandle();
    }
}

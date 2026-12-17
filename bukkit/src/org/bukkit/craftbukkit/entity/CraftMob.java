// SPDX-License-Identifier: GPL-3.0-only
package org.bukkit.craftbukkit.entity;

import dev.soulshale.bukkit.VWorld;
import java.util.UUID;
import org.bukkit.entity.Mob;

/** Compatibility name of mob entities (NMS mode). */
public abstract class CraftMob extends CraftLivingEntity implements Mob {
    protected CraftMob(VWorld world, UUID uuid) {
        super(world, uuid);
    }

    @Override
    public net.minecraft.world.entity.Mob getHandle() {
        return (net.minecraft.world.entity.Mob) super.getHandle();
    }
}

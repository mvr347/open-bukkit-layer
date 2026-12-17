// SPDX-License-Identifier: GPL-3.0-only
package org.bukkit.craftbukkit.block;

/**
 * Compatibility name of a skull block state (NMS mode): exposes Paper's {@code profile} field
 * for reflection-based skull helpers such as XSeries.
 */
public abstract class CraftSkull extends CraftBlockEntityState<net.minecraft.world.level.block.entity.SkullBlockEntity>
        implements org.bukkit.block.Skull {
    protected CraftSkull() {}

    /** Paper's field of the owner as Mojang's resolvable profile, null without an owner. */
    public net.minecraft.world.item.component.ResolvableProfile profile;
}

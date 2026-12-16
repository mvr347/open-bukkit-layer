// SPDX-License-Identifier: GPL-3.0-only
package org.bukkit.craftbukkit.inventory;

/**
 * Compatibility name of a player head's meta in NMS mode (the base of
 * {@code VSkullMetaHandle}): plugins look Paper's {@code profile} field up on this class by name
 * (InteractiveChat) or on the meta's own class, which declares it again.
 */
public abstract class CraftMetaSkull extends dev.soulshale.bukkit.VSkullMeta {
    protected CraftMetaSkull() {}

    /** Paper's field of the owner as Mojang's resolvable profile, null without an owner. */
    @dev.soulshale.bukkit.Impl.Mirrored
    public net.minecraft.world.item.component.ResolvableProfile profile;

    /** Paper's setter of the owner as Mojang's resolvable profile (declared here for reflection lookups). */
    public abstract void setProfile(net.minecraft.world.item.component.ResolvableProfile profile);
}

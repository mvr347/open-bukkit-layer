// SPDX-License-Identifier: GPL-3.0-only
package org.bukkit.craftbukkit.inventory;

/**
 * Compatibility name of a player head's meta in NMS mode (the base of
 * {@code VSkullMetaHandle}): plugins look Paper's {@code profile} field up on this class by name
 * (InteractiveChat) or on the meta's own class, which declares it again, and Paper's setter of it
 * (XSeries, shaded by many plugins, sets every head's owner through it).
 */
public abstract class CraftMetaSkull extends org.openbukkit.VSkullMeta {
    protected CraftMetaSkull() {}

    /** Paper's field of the owner as Mojang's resolvable profile, null without an owner. */
    @org.openbukkit.Impl.Mirrored
    public net.minecraft.world.item.component.ResolvableProfile profile;

    /** Paper's setter of the owner as Mojang's resolvable profile (its partial profile counts), null for none. */
    @org.openbukkit.Impl.Mirrored
    public void setProfile(net.minecraft.world.item.component.ResolvableProfile profile) {
        setPlayerProfile(
                profile == null ? null : org.openbukkit.VSkullMetaHandle.bukkitProfile(profile.partialProfile()));
    }
}

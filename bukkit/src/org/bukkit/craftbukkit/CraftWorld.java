// SPDX-License-Identifier: GPL-3.0-only
package org.bukkit.craftbukkit;

import org.bukkit.World;
import org.openbukkit.NmsMode;

/** Compatibility name of worlds: {@link #getHandle()} is the world's shadow {@code ServerLevel} (NMS mode). */
public abstract class CraftWorld implements World {
    protected CraftWorld() {}

    /** Declared again by the world's class (Orebfuscator looks it up there only, not in superclasses). */
    @org.openbukkit.Impl.Mirrored
    public net.minecraft.server.level.ServerLevel getHandle() {
        NmsMode.require("CraftWorld.getHandle");
        return (net.minecraft.server.level.ServerLevel) NmsMode.level(this);
    }

    /**
     * A new Mojang entity of a Bukkit entity class at {@code location}, not added to the world
     * (plugins send it to players as a packet-only entity); {@code randomizeData}: a mob gets its
     * spawn data as Vanilla gives it (NMS mode).
     */
    public net.minecraft.world.entity.Entity createEntity(
            org.bukkit.Location location, Class<? extends org.bukkit.entity.Entity> type, boolean randomizeData) {
        NmsMode.require("CraftWorld.createEntity");
        return (net.minecraft.world.entity.Entity) NmsMode.createEntity(this, location, type, randomizeData);
    }

    /** Mojang's entities of the world: the mirror of each of its entities (NMS mode). */
    public Iterable<net.minecraft.world.entity.Entity> getNMSEntities() {
        NmsMode.require("CraftWorld.getNMSEntities");
        return getEntities().stream()
                .map(e -> (net.minecraft.world.entity.Entity) NmsMode.handle(e))
                .toList();
    }
}

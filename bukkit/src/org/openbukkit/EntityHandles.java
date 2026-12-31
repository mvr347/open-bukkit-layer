// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import java.util.UUID;
import org.bukkit.Location;
import org.bukkit.entity.Entity;
import org.openbukkit.nms.Nms;
import org.openbukkit.nms.NmsHost;

/**
 * NMS mode: the Mojang entity of a Bukkit entity object ({@code CraftEntity.getHandle()}), and
 * plugins' own Bukkit objects of Mojang entities ({@link OpenEntity}, {@link OpenLivingEntity},
 * {@link OpenMob}): the object a plugin's entity class gives as {@code getBukkitEntity()} is that
 * entity's object everywhere in the layer (as on Paper, where events and lookups hand out {@code
 * getBukkitEntity()}) until the entity is removed.
 */
final class EntityHandles {
    private EntityHandles() {}

    /** The Mojang entity of a Bukkit entity object: its own handle, a player's or the entity's mirror. */
    static Object of(VEntity entity) {
        Object shadow = entity.shadow;
        if (shadow != null) {
            return shadow;
        }
        var draft = VWorldGaps.Unspawned.state(entity);
        if (draft != null) {
            return NmsEntities.draft(entity, draft);
        }
        if (entity instanceof DetachedHuman d) {
            return d.entity;
        }
        if (entity instanceof DetachedPlayer d) {
            return d.entity;
        }
        if (entity instanceof OpenEntity o) {
            return o.entity;
        }
        if (entity instanceof OpenLivingEntity o) {
            return o.entity;
        }
        if (entity instanceof OpenMob o) {
            return o.entity;
        }
        if (entity instanceof VPlayer p) {
            // After quit (as on Paper): the last mirror, also once the player is back with a new object.
            if (p.nmsHandle != null && Layer.server.joining(p.getUniqueId()) != p) {
                return p.nmsHandle;
            }
            net.minecraft.server.level.ServerPlayer mirror = Nms.player(p.getUniqueId());
            if (mirror == null) {
                throw new IllegalStateException("CraftPlayer.getHandle: " + p.getName() + " is offline");
            }
            p.nmsHandle = mirror;
            return mirror;
        }
        Location at = entity.getLocation();
        net.minecraft.world.entity.Entity mirror = Nms.entity(new NmsHost.Entity(
                entity.getUniqueId(),
                entity.getType().getKey().toString(),
                entity.getEntityId(),
                ((VWorld) at.getWorld()).dimensionKey(),
                at.getX(),
                at.getY(),
                at.getZ(),
                at.getYaw(),
                at.getPitch()));
        if (mirror == null) {
            throw new UnsupportedOperationException("CraftEntity.getHandle: no Mojang class for " + entity.getType());
        }
        return mirror;
    }

    private static boolean opened(Object e) {
        return e instanceof OpenEntity || e instanceof OpenLivingEntity || e instanceof OpenMob;
    }

    /**
     * An entity a plugin's Mojang entity spawned that the server queued (a player's interaction
     * lends the world's entities only): it is added once the callback returns and its mirror
     * takes the network id then; until then the host knows it by network id 0 at the asked
     * position. Null when the entity is in the world already.
     */
    static NmsHost.Entity queuedSpawn(Entity e, String type, VWorld world, double x, double y, double z) {
        int[] status = new int[1];
        org.openbukkit.jvm.Native.scratch();
        Api.prop(e.getUniqueId(), org.openbukkit.abi.SoulEntities.PROP_NETWORK_ID, status);
        if (status[0] != org.openbukkit.abi.SoulCore.STATUS_NOT_FOUND) {
            return null;
        }
        UUID uuid = e.getUniqueId();
        Layer.server.scheduler.onWorld(world.id, () -> {
            int[] found = new int[1];
            org.openbukkit.jvm.Native.scratch();
            double id = Api.prop(uuid, org.openbukkit.abi.SoulEntities.PROP_NETWORK_ID, found);
            if (found[0] == org.openbukkit.abi.SoulCore.STATUS_OK && id > 0) {
                Nms.numbered(uuid, (int) id);
            }
        });
        return new NmsHost.Entity(uuid, type, 0, world.dimensionKey(), x, y, z, 0, 0);
    }

    /** A plugin's Mojang entity became the mirror of a new entity of Soulshale's world ({@link NmsHost#adopted}). */
    static void adopted(net.minecraft.world.entity.Entity e) {
        NmsEntities.adopted(e);
        if (e.getClass().getClassLoader() == net.minecraft.world.entity.Entity.class.getClassLoader()) {
            return; // Mojang's own class: the layer's object
        }
        Object own;
        try {
            // Paper's member, added to Mojang's Entity at load time: the call reaches the plugin's override.
            own = net.minecraft.world.entity.Entity.class
                    .getMethod("getBukkitEntity")
                    .invoke(e);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError x) {
            return;
        }
        // A view the plugin made before the entity had its UUID names another entity: not handed out.
        if (opened(own) && ((Entity) own).getUniqueId().equals(e.getUUID())) {
            Npcs.register((Entity) own);
        }
    }

    /** The entity was removed: its plugin object is no longer handed out. */
    static void forget(UUID uuid) {
        Entity own = Npcs.facade(uuid);
        if (opened(own)) {
            Npcs.unregister(own);
        }
    }
}

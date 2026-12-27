// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import java.util.UUID;
import org.bukkit.Location;
import org.bukkit.entity.EntityType;

/**
 * Paper's {@code PlayerUntrackEntityEvent} of an entity that left its world (despawned,
 * unloaded) comes from the server's tracker with the place it was last and its network id: the
 * event's facade answers as Paper's removed entity from there, without asking the server (here
 * without a server, where every host call fails), and another facade of it answers alike.
 */
final class SelfTestTracking {
    private SelfTestTracking() {}

    private static void check(boolean ok, String what) {
        if (!ok) {
            throw new AssertionError(what);
        }
    }

    static void run(VWorld world) {
        UUID id = UUID.randomUUID();
        var cod = (VEntity) VEntity.create(world, id, EntityType.COD);
        // made while the entity was there: a later one asks the server whether it is back
        var other = (VEntity) VEntity.create(world, id, EntityType.COD);
        Location last = new Location(world, 1.5, 64, -2.25, 90, -45);
        cod.networkIdIs(7);
        cod.leftWorld(last);
        check(cod.getLocation().equals(last), "the removed entity is where it was last: " + cod.getLocation());
        check(cod.getEntityId() == 7, "its network id stays: " + cod.getEntityId());
        check(!cod.isValid(), "it is not valid");
        check(cod.getVelocity().isZero(), "it does not move");
        // as the guard of a read the server refuses for the gone entity does
        check(other.adoptRemoved(), "another facade of it takes its state");
        check(other.getLocation().equals(last), "and answers alike: " + other.getLocation());
        // Paper's container lives with the entity object: it takes changes after the removal
        var level = new org.bukkit.NamespacedKey("test", "level");
        var type = org.bukkit.persistence.PersistentDataType.INTEGER;
        check(cod.getPersistentDataContainer().isEmpty(), "a removed entity without persistent data");
        cod.getPersistentDataContainer().set(level, type, 5);
        check(other.getPersistentDataContainer().getOrDefault(level, type, 0) == 5, "its persistent data is written");
        other.getPersistentDataContainer().remove(level);
        check(!cod.getPersistentDataContainer().has(level, type), "and removed");
        // a player that changes worlds leaves its viewers' sight too, but its object lives on
        UUID traveller = UUID.randomUUID();
        ((VEntity) VEntity.create(world, traveller, EntityType.PLAYER)).leftWorld(last);
        var player = (VEntity) VPlayer.create(world, traveller, "Traveller");
        check(!player.adoptRemoved() && player.removedData == null, "a player never answers as a removed entity");
        nearbyWhereItIs(world);
    }

    /** {@code Entity.getNearbyEntities} asks the world of the entity's location, not the facade's first. */
    private static void nearbyWhereItIs(VWorld world) {
        VWorld nether;
        try {
            nether = (VWorld) VWorld.NEW.invokeExact(1L, "minecraft:the_nether", "world_nether");
        } catch (Throwable e) {
            throw new AssertionError(e);
        }
        var cod = (VEntity) VEntity.create(world, UUID.randomUUID(), EntityType.COD);
        cod.leftWorld(new Location(world, 0.5, 64, 0.5));
        // where the server reports it now, read off the callback's thread (no remembered world)
        cod.lastWorld = nether;
        try {
            cod.getNearbyEntities(1, 1, 1);
        } catch (IllegalArgumentException e) {
            check(!"Location is from different world".equals(e.getMessage()), "nearby in the facade's first world");
        } catch (RuntimeException | LinkageError e) {
            // the host call of the world it is in, which fails without a server
        }
    }
}

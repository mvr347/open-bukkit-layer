// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.JAVA_DOUBLE;
import static java.lang.foreign.ValueLayout.JAVA_INT;

import java.lang.foreign.MemorySegment;
import java.util.Map;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.Registry;
import org.bukkit.damage.DamageSource;
import org.bukkit.damage.DamageType;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Vehicle;
import org.bukkit.event.Event;
import org.bukkit.event.vehicle.VehicleBlockCollisionEvent;
import org.bukkit.event.vehicle.VehicleCollisionEvent;
import org.bukkit.event.vehicle.VehicleCreateEvent;
import org.bukkit.event.vehicle.VehicleDamageEvent;
import org.bukkit.event.vehicle.VehicleDestroyEvent;
import org.bukkit.event.vehicle.VehicleEntityCollisionEvent;
import org.bukkit.event.vehicle.VehicleMoveEvent;
import org.bukkit.event.vehicle.VehicleUpdateEvent;
import org.bukkit.util.Vector;
import org.openbukkit.abi.SoulCore;
import org.openbukkit.abi.SoulEvents;

/**
 * Native vehicle events → Bukkit events: boats and minecarts placed, damaged, destroyed, moving,
 * ticking and colliding with blocks and entities. Moves and ticks come every tick: nothing is
 * built unless a listener exists.
 */
final class VehicleEvents {
    private VehicleEvents() {}

    static void kinds(Map<Class<? extends Event>, Integer> m) {
        // Paper fires it from addFreshEntity instead of the spawn event, for every way a boat or
        // minecart enters the world (item, dispenser, /summon, structure, plugin): the spawn event.
        m.put(VehicleCreateEvent.class, SoulEvents.EVENT_ENTITY_SPAWN);
        m.put(VehicleDamageEvent.class, SoulEvents.EVENT_VEHICLE_DAMAGE);
        m.put(VehicleDestroyEvent.class, SoulEvents.EVENT_VEHICLE_DESTROY);
        m.put(VehicleMoveEvent.class, SoulEvents.EVENT_VEHICLE_MOVE);
        m.put(VehicleUpdateEvent.class, SoulEvents.EVENT_VEHICLE_UPDATE);
        m.put(VehicleBlockCollisionEvent.class, SoulEvents.EVENT_VEHICLE_BLOCK_COLLISION);
        m.put(VehicleEntityCollisionEvent.class, SoulEvents.EVENT_VEHICLE_ENTITY_COLLISION);
        // Its handler list is the two collision events' (EventStates.implied adds the block one).
        m.put(VehicleCollisionEvent.class, SoulEvents.EVENT_VEHICLE_ENTITY_COLLISION);
    }

    static Events.State create(int kind, MemorySegment h) {
        return switch (kind) {
            case SoulEvents.EVENT_VEHICLE_DAMAGE, SoulEvents.EVENT_VEHICLE_DESTROY ->
                damage(kind, h.reinterpret(SoulEvents.VehicleDamageEvent.SIZE));
            case SoulEvents.EVENT_VEHICLE_MOVE -> move(h.reinterpret(SoulEvents.VehicleMoveEvent.SIZE));
            case SoulEvents.EVENT_VEHICLE_UPDATE -> update(h.reinterpret(SoulEvents.VehicleEvent.SIZE));
            case SoulEvents.EVENT_VEHICLE_BLOCK_COLLISION -> block(h.reinterpret(SoulEvents.VehicleBlockEvent.SIZE));
            case SoulEvents.EVENT_VEHICLE_ENTITY_COLLISION ->
                collide(h.reinterpret(SoulEvents.VehicleCollisionEvent.SIZE));
            default -> null;
        };
    }

    private static Vehicle vehicle(MemorySegment e, long offset) {
        return EntityEvents.entity(e, offset) instanceof Vehicle v ? v : null;
    }

    /** A damage source of a damage type key with the entity responsible and the one that hit. */
    private static DamageSource source(String typeKey, Entity causing, Entity direct) {
        NamespacedKey k = NamespacedKey.fromString(typeKey);
        DamageType type = k == null ? null : Registry.DAMAGE_TYPE.get(k);
        DamageSource.Builder source = DamageSource.builder(type != null ? type : DamageType.GENERIC);
        if (causing != null) {
            source.withCausingEntity(causing);
        }
        if (direct != null) {
            source.withDirectEntity(direct);
        }
        return source.build();
    }

    private static Events.State damage(int kind, MemorySegment e) {
        boolean destroy = kind == SoulEvents.EVENT_VEHICLE_DESTROY;
        if (!Events.listens(destroy ? VehicleDestroyEvent.class : VehicleDamageEvent.class)) {
            return null;
        }
        Vehicle v = vehicle(e, SoulEvents.VehicleDamageEvent.vehicle);
        if (v == null) {
            return null;
        }
        // Paper's attacker is the entity that hit: the arrow, not who shot it.
        Entity causing = EntityEvents.entity(e, SoulEvents.VehicleDamageEvent.attacker);
        Entity attacker =
                NativeProps.hasEvents49() ? EntityEvents.entity(e, SoulEvents.VehicleDamageEvent.direct) : causing;
        DamageSource source = source(WorldEvents.key(e, SoulEvents.VehicleDamageEvent.damage_type), causing, attacker);
        if (destroy) {
            return EventStates.Fire.of(e, new VehicleDestroyEvent(v, source, attacker));
        }
        double amount = e.get(JAVA_DOUBLE, SoulEvents.VehicleDamageEvent.damage);
        VehicleDamageEvent event = new VehicleDamageEvent(v, source, attacker, amount);
        return EventStates.Fire.of(
                        e, event, () -> e.set(JAVA_DOUBLE, SoulEvents.VehicleDamageEvent.damage, event.getDamage()))
                .follows(JAVA_DOUBLE, SoulEvents.VehicleDamageEvent.damage, event::setDamage);
    }

    private static Events.State move(MemorySegment e) {
        if (!Events.listens(VehicleMoveEvent.class)) {
            return null;
        }
        Vehicle v = vehicle(e, SoulEvents.VehicleMoveEvent.vehicle);
        if (v == null) {
            return null;
        }
        Location to = Events.location(e, SoulEvents.VehicleMoveEvent.to);
        if (v instanceof VEntity ve) {
            ve.cacheLocation(to);
        }
        return EventStates.Fire.of(
                e, new VehicleMoveEvent(v, Events.location(e, SoulEvents.VehicleMoveEvent.from), to));
    }

    private static Events.State update(MemorySegment e) {
        if (!Events.listens(VehicleUpdateEvent.class)) {
            return null;
        }
        Vehicle v = vehicle(e, SoulEvents.VehicleEvent.vehicle);
        return v == null ? null : EventStates.Fire.of(e, new VehicleUpdateEvent(v));
    }

    private static Events.State block(MemorySegment e) {
        if (!Events.listens(VehicleBlockCollisionEvent.class)) {
            return null;
        }
        Vehicle v = vehicle(e, SoulEvents.VehicleBlockEvent.vehicle);
        if (v == null || !(v.getWorld() instanceof VWorld w)) {
            return null;
        }
        long vel = SoulEvents.VehicleBlockEvent.velocity;
        Vector velocity = new Vector(
                e.get(JAVA_DOUBLE, vel + SoulCore.Vec3.x),
                e.get(JAVA_DOUBLE, vel + SoulCore.Vec3.y),
                e.get(JAVA_DOUBLE, vel + SoulCore.Vec3.z));
        return EventStates.Fire.of(
                e,
                new VehicleBlockCollisionEvent(
                        v, WorldEvents.block(w, WorldEvents.pos(e, SoulEvents.VehicleBlockEvent.pos)), velocity));
    }

    /** Cancelling it stops both; the pick-up and the push can each be cancelled alone. */
    private static Events.State collide(MemorySegment e) {
        if (!Events.listens(VehicleEntityCollisionEvent.class)) {
            return null;
        }
        Vehicle v = vehicle(e, SoulEvents.VehicleCollisionEvent.vehicle);
        Entity other = EntityEvents.entity(e, SoulEvents.VehicleCollisionEvent.entity);
        if (v == null || other == null) {
            return null;
        }
        int flags = e.get(JAVA_INT, SoulEvents.VehicleCollisionEvent.flags);
        VehicleEntityCollisionEvent event = new VehicleEntityCollisionEvent(v, other);
        event.setPickupCancelled((flags & SoulEvents.VEHICLE_COLLISION_NO_PICKUP) != 0);
        event.setCollisionCancelled((flags & SoulEvents.VEHICLE_COLLISION_NO_COLLISION) != 0);
        return EventStates.Fire.of(e, event, () -> {
                    int now = e.get(JAVA_INT, SoulEvents.VehicleCollisionEvent.flags)
                            & ~(SoulEvents.VEHICLE_COLLISION_NO_PICKUP | SoulEvents.VEHICLE_COLLISION_NO_COLLISION);
                    if (event.isPickupCancelled()) {
                        now |= SoulEvents.VEHICLE_COLLISION_NO_PICKUP;
                    }
                    if (event.isCollisionCancelled()) {
                        now |= SoulEvents.VEHICLE_COLLISION_NO_COLLISION;
                    }
                    e.set(JAVA_INT, SoulEvents.VehicleCollisionEvent.flags, now);
                })
                .follows(JAVA_INT, SoulEvents.VehicleCollisionEvent.flags, now -> {
                    event.setPickupCancelled(((int) now & SoulEvents.VEHICLE_COLLISION_NO_PICKUP) != 0);
                    event.setCollisionCancelled(((int) now & SoulEvents.VEHICLE_COLLISION_NO_COLLISION) != 0);
                });
    }
}

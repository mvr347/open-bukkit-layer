// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.JAVA_DOUBLE;
import static java.lang.foreign.ValueLayout.JAVA_INT;

import java.lang.foreign.MemorySegment;
import java.util.Map;
import java.util.UUID;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.Registry;
import org.bukkit.damage.DamageSource;
import org.bukkit.damage.DamageType;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Vehicle;
import org.bukkit.event.Event;
import org.bukkit.event.EventPriority;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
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
            case SoulEvents.EVENT_VEHICLE_STEER -> Steer.of(h.reinterpret(SoulEvents.VehicleSteerEvent.SIZE));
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

    /** The step whose listeners run now (under the layer's lock); null outside one. */
    private static Steer steering;

    /**
     * Where listeners of a step find its rider or vehicle: Paper has taken the step already, the
     * server takes it after the event. Null for any other entity, and once a listener moved it.
     */
    static Location steppedTo(UUID entity) {
        Steer s = steering;
        if (s == null) return null;
        return entity.equals(s.vehicle) ? s.vehicleAt : entity.equals(s.player.uuid) ? s.riderAt : null;
    }

    /** Where a listener of a step finds the seat of its rider, as {@link #steppedTo}; null for any other entity. */
    static Location seated(UUID entity) {
        Steer s = steering;
        return s == null || s.riderAt == null || !entity.equals(s.player.uuid)
                ? null
                : s.riderAt.clone().add(s.player.seat);
    }

    /** A listener moved {@code entity}, or took it off its vehicle: it is where the server says. */
    static void moved(UUID entity) {
        VPlayer player = Layer.server.players.get(entity);
        if (player != null) player.steered = null;
        Steer s = steering;
        if (s == null) return;
        boolean vehicle = entity.equals(s.vehicle);
        if (vehicle) s.vehicleAt = null;
        if (vehicle || entity.equals(s.player.uuid)) s.riderAt = null;
    }

    /**
     * A step of the vehicle a player steers: Paper's {@code PlayerMoveEvent} of a vehicle packet.
     * Its {@code from} is where the last event left the player (first the seat, where getting on
     * put it), its {@code to} the place and look of the vehicle. Cancelling it does not stop the
     * vehicle, as on Paper: the player goes back to {@code from} until the vehicle seats it again,
     * and steps count again once its client confirmed that.
     */
    private static final class Steer extends Events.State {
        private final VPlayer player;
        private final UUID vehicle;
        private final PlayerMoveEvent event;
        private final Location to;
        private Location riderAt;
        private Location vehicleAt;

        private Steer(MemorySegment e, VPlayer player, UUID vehicle, Location from, Location to, Location riderAt) {
            super(e);
            this.player = player;
            this.to = to;
            this.riderAt = riderAt;
            this.vehicle = vehicle;
            vehicleAt = to;
            event = new PlayerMoveEvent(player, from.clone(), to.clone());
            event.setCancelled(cancelled());
        }

        static Steer of(MemorySegment e) {
            if (!Events.listens(PlayerMoveEvent.class)) {
                return null;
            }
            VPlayer player = Layer.server.players.get(Events.uuid(e, SoulEvents.VehicleSteerEvent.player));
            if (player == null) {
                return null;
            }
            Location to = Events.location(e, SoulEvents.VehicleSteerEvent.to);
            Location from = player.moveEventAt;
            Location rider = null;
            UUID vehicle = Events.uuid(e, SoulEvents.VehicleSteerEvent.vehicle);
            Location at = Events.location(e, SoulEvents.VehicleSteerEvent.from);
            // Getting on is a teleport as well. A ridden vehicle moves with its rider's steps only.
            boolean placed = NativeProps.hasEvents87();
            int teleport = placed ? e.get(JAVA_INT, SoulEvents.VehicleSteerEvent.teleport) : 0;
            if (placed
                    ? from == null || teleport != player.steerTeleport
                    : from == null
                            || player.movePacketTo != null
                            || !vehicle.equals(player.steered)
                            || at.toVector().distanceSquared(player.steeredTo.toVector()) > 1.0E-6) {
                rider = player.getLocation();
                from = placed ? Events.location(e, SoulEvents.VehicleSteerEvent.placed) : rider.clone();
                player.moveEventAt = from;
                player.steered = vehicle;
            }
            player.steerTeleport = teleport;
            player.steeredTo = to;
            // Its next move on foot starts where it got off.
            player.movePacketTo = null;
            if (!WorldEvents.moved(from, to)) {
                return null;
            }
            if (rider == null) rider = player.getLocation();
            seat(player, rider, at, to);
            rider.set(to.getX(), to.getY(), to.getZ());
            return new Steer(e, player, vehicle, from, to, rider);
        }

        /**
         * Notes the seat of the rider at {@code rider} on its vehicle, which turns with it from {@code
         * at} to {@code to}. The rider follows in the vehicle's tick: further steps of a tick go on
         * from the seat of the first.
         */
        private static void seat(VPlayer player, Location rider, Location at, Location to) {
            int tick = Layer.server.getCurrentTick();
            if (player.seat == null || player.seatTick != tick) {
                player.seat = rider.toVector().subtract(at.toVector());
                player.seatTick = tick;
            }
            player.seat.rotateAroundY(Math.toRadians(at.getYaw() - to.getYaw()));
        }

        @Override
        void adopt(boolean cancelled) {
            event.setCancelled(cancelled);
        }

        @Override
        void stage(EventPriority p) {
            Steer outer = steering;
            steering = this;
            try {
                Layer.server.pluginManager.call(event, p);
            } finally {
                steering = outer;
            }
            // Another plugin of the server refused the step, a listener allows it.
            if (p != EventPriority.MONITOR && cancelled() && !event.isCancelled()) {
                cancel(false);
            }
        }

        @Override
        void done() {
            if (cancelled()) {
                player.steeredTo = Events.location(header, SoulEvents.VehicleSteerEvent.from);
                return;
            }
            if (event.isCancelled()) {
                player.moveEventAt = event.getFrom().clone();
                player.teleportSilently(event.getFrom());
                player.steered = vehicle;
                return;
            }
            player.moveEventAt = to;
            if (!event.getTo().equals(to)) {
                Steer outer = steering;
                steering = this;
                try {
                    player.teleport(event.getTo(), PlayerTeleportEvent.TeleportCause.PLUGIN);
                } finally {
                    steering = outer;
                }
            }
        }
    }
}

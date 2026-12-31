// SPDX-License-Identifier: Apache-2.0
package org.openbukkit.nms;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.world.entity.Entity;

/**
 * Mojang entities a plugin only sends as packets (CMI's chat bubbles) that ride an entity of
 * Soulshale. The server cannot seat what it does not have: the mirror keeps them here, and the
 * server names their network ids in the vehicle's passenger packets ({@link
 * EntityHost#showPassengers}). They get off when the server no longer shows them: the vehicle was
 * removed, respawned or changed worlds. No events, which Paper fires only for a rider in a world.
 */
final class PacketRiders {
    private PacketRiders() {}

    /** How long the server may take to show riders it was told of from another world's or no callback. */
    private static final long SETTLE_NANOS = 1_000_000_000L;

    /** Who rides a mirror; {@code shown} once the server was seen to show them. */
    private record Seats(List<Entity> riders, boolean shown, long since) {}

    /** The field {@code boot.MirrorMembers} adds to {@code Entity}: a mirror's {@link Seats}, or the mirror such a rider is on. */
    private static final VarHandle FIELD;

    static {
        try {
            FIELD = MethodHandles.publicLookup().findVarHandle(Entity.class, "openbukkitPacketRiders", Object.class);
        } catch (ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    private static Seats seats(Entity vehicle) {
        return FIELD.getVolatile(vehicle) instanceof Seats seats ? seats : null;
    }

    /** {@code rider} sits on the mirror {@code vehicle} now; false (and it does not) when the server cannot show it. */
    static boolean mount(Entity rider, Entity vehicle, EntityHost host) {
        synchronized (PacketRiders.class) {
            Seats before = seats(vehicle);
            List<Entity> riders = before == null ? new ArrayList<>() : new ArrayList<>(before.riders);
            riders.add(rider);
            FIELD.setVolatile(vehicle, new Seats(List.copyOf(riders), false, System.nanoTime()));
            FIELD.setVolatile(rider, vehicle);
        }
        if (show(vehicle, host)) {
            return true;
        }
        rider.stopRiding();
        return false;
    }

    /** {@code rider}, which Mojang's code took off its vehicle, is no longer shown on it. */
    static void left(Entity rider) {
        Entity vehicle;
        synchronized (PacketRiders.class) {
            if (!(FIELD.getVolatile(rider) instanceof Entity on)) {
                return;
            }
            vehicle = on;
            FIELD.setVolatile(rider, null);
            Seats before = seats(vehicle);
            if (before == null) {
                return;
            }
            List<Entity> riders = new ArrayList<>(before.riders);
            riders.removeIf(r -> r == rider);
            FIELD.setVolatile(
                    vehicle, riders.isEmpty() ? null : new Seats(List.copyOf(riders), before.shown, before.since));
        }
        EntityHost host = Nms.host().entityData();
        if (host != null && Mirrors.isMirror(vehicle)) {
            show(vehicle, host);
        }
    }

    /** {@code rider} is about to be added to the world, with another network id: the clients no longer see it ride. */
    static void adopted(Entity rider) {
        if (FIELD.getVolatile(rider) instanceof Entity) {
            rider.stopRiding();
        }
    }

    /** Tells the server who rides {@code vehicle}, again when another thread changed it meanwhile. */
    private static boolean show(Entity vehicle, EntityHost host) {
        while (true) {
            Seats now = seats(vehicle);
            int[] ids = now == null
                    ? new int[0]
                    : now.riders.stream().mapToInt(Entity::getId).toArray();
            if (!host.showPassengers(vehicle.getUUID(), ids)) {
                return false;
            }
            if (seats(vehicle) == now) {
                return true;
            }
        }
    }

    /** Who rides the mirror {@code vehicle}, as far as the server still shows them. */
    static List<Entity> of(Entity vehicle, EntityHost host) {
        Seats seats = seats(vehicle);
        if (seats == null) {
            return List.of();
        }
        int shown = host.shownPassengers(vehicle.getUUID());
        if (shown == 0 && (seats.shown || System.nanoTime() - seats.since > SETTLE_NANOS)) {
            end(vehicle);
            return List.of();
        }
        if (shown > 0 && !seats.shown) {
            FIELD.compareAndSet(vehicle, seats, new Seats(seats.riders, true, seats.since));
        }
        return seats.riders;
    }

    /** Takes {@code rider} off its mirror when the server no longer shows it there. */
    static void settle(Entity rider, EntityHost host) {
        if (FIELD.getVolatile(rider) instanceof Entity vehicle && Mirrors.isMirror(vehicle)) {
            of(vehicle, host);
        }
    }

    /** All get off {@code vehicle}, which left its world: the clients dropped it. */
    @SuppressWarnings("unchecked")
    static void end(Entity vehicle) {
        synchronized (PacketRiders.class) {
            Seats seats = seats(vehicle);
            if (seats == null) {
                return;
            }
            FIELD.setVolatile(vehicle, null);
            for (Entity rider : seats.riders) {
                FIELD.setVolatile(rider, null);
                Fields.set(rider, Entity.class, "vehicle", null);
            }
            // the field: the getter asks the server
            List<Entity> others = new ArrayList<>((List<Entity>) Fields.get(vehicle, Entity.class, "passengers"));
            others.removeAll(seats.riders);
            Fields.set(vehicle, Entity.class, "passengers", com.google.common.collect.ImmutableList.copyOf(others));
        }
    }
}

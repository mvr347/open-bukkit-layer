// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.JAVA_DOUBLE;
import static java.lang.foreign.ValueLayout.JAVA_INT;

import java.lang.foreign.MemorySegment;
import java.lang.invoke.MethodHandle;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.WorldBorder;
import org.openbukkit.abi.*;
import org.openbukkit.jvm.Native;

/** A world's border, read from the server on every call and changed as {@code /worldborder} changes it. */
public abstract class VWorldBorder implements WorldBorder {
    private static final MethodHandle NEW = Impl.constructor(VWorldBorder.class, VWorld.class);

    private final VWorld world;

    protected VWorldBorder(VWorld world) {
        this.world = world;
    }

    static WorldBorder create(VWorld world) {
        try {
            return (VWorldBorder) NEW.invokeExact(world);
        } catch (Throwable t) {
            throw Native.rethrow(t);
        }
    }

    private MemorySegment read() {
        MemorySegment info = Native.scratch().alloc(SoulWorlds.BorderInfo.SIZE);
        info.set(JAVA_INT, SoulWorlds.BorderInfo.size, (int) SoulWorlds.BorderInfo.SIZE);
        Ctx.check(SoulWorlds.border(Ctx.current(), Api.world(world.id), info), "WorldBorder");
        return info;
    }

    @Override
    public World getWorld() {
        return world;
    }

    @Override
    public double getSize() {
        return read().get(JAVA_DOUBLE, SoulWorlds.BorderInfo.diameter);
    }

    @Override
    public Location getCenter() {
        MemorySegment info = read();
        return new Location(
                world,
                info.get(JAVA_DOUBLE, SoulWorlds.BorderInfo.center_x),
                0,
                info.get(JAVA_DOUBLE, SoulWorlds.BorderInfo.center_z));
    }

    @Override
    public double getDamageBuffer() {
        return read().get(JAVA_DOUBLE, SoulWorlds.BorderInfo.safe_zone);
    }

    @Override
    public double getDamageAmount() {
        return read().get(JAVA_DOUBLE, SoulWorlds.BorderInfo.damage_per_block);
    }

    @Override
    public int getWarningDistance() {
        return read().get(JAVA_INT, SoulWorlds.BorderInfo.warning_blocks);
    }

    @Override
    public int getWarningTimeTicks() {
        int seconds = read().get(JAVA_INT, SoulWorlds.BorderInfo.warning_time);
        int ticks = world.borderWarningTicks;
        return ticks >= 0 && ticks / 20 == seconds ? ticks : seconds * 20;
    }

    @Override
    public int getWarningTime() {
        return read().get(JAVA_INT, SoulWorlds.BorderInfo.warning_time);
    }

    @Override
    public boolean isInside(Location location) {
        VEntityKinds.notNull(location, "location");
        MemorySegment info = read();
        double half = info.get(JAVA_DOUBLE, SoulWorlds.BorderInfo.diameter) / 2;
        double cx = info.get(JAVA_DOUBLE, SoulWorlds.BorderInfo.center_x);
        double cz = info.get(JAVA_DOUBLE, SoulWorlds.BorderInfo.center_z);
        // WorldBorder.isWithinBounds: min inclusive, max exclusive.
        return location.getWorld() == world
                && location.getX() >= cx - half
                && location.getX() < cx + half
                && location.getZ() >= cz - half
                && location.getZ() < cz + half;
    }

    // ----- Changes: the border as it is with one part changed, set at once.

    /** Changes the border (on the world's owner): the current values, changed by {@code change}, set at once. */
    private void change(java.util.function.Consumer<MemorySegment> change) {
        MemorySegment info = read();
        MemorySegment next = Native.scratchKept().alloc(SoulWorlds.BorderInfo.SIZE);
        MemorySegment.copy(info, 0, next, 0, SoulWorlds.BorderInfo.SIZE);
        next.set(JAVA_INT, SoulWorlds.BorderInfo.size, (int) SoulWorlds.BorderInfo.SIZE);
        change.accept(next);
        int status = SoulWorlds.set_border(Ctx.current(), Api.world(world.id), next);
        if (status == SoulCore.STATUS_INVALID_ARGUMENT) {
            throw new IllegalArgumentException("WorldBorder: a value is outside the border's limits");
        }
        Ctx.check(status, "WorldBorder");
    }

    /** A size that stays (no movement). */
    private static void fixedSize(MemorySegment info, double size) {
        info.set(JAVA_DOUBLE, SoulWorlds.BorderInfo.diameter, size);
        info.set(JAVA_DOUBLE, SoulWorlds.BorderInfo.target, size);
        info.set(java.lang.foreign.ValueLayout.JAVA_LONG, SoulWorlds.BorderInfo.lerp_ticks, 0L);
    }

    @Override
    public void setSize(double size) {
        checkSize(size);
        var event = bounds(io.papermc.paper.event.world.border.WorldBorderBoundsChangeEvent.Type.INSTANT_MOVE, size, 0);
        if (event == null) {
            change(i -> fixedSize(i, size));
        } else if (!event.isCancelled()) {
            change(i -> fixedSize(i, event.getNewSize()));
        }
    }

    /** Paper's event of a size change; null when nobody listens (it is fired). */
    private io.papermc.paper.event.world.border.WorldBorderBoundsChangeEvent bounds(
            io.papermc.paper.event.world.border.WorldBorderBoundsChangeEvent.Type type, double size, long ticks) {
        if (!Events.listens(io.papermc.paper.event.world.border.WorldBorderBoundsChangeEvent.class)) {
            return null;
        }
        var event = new io.papermc.paper.event.world.border.WorldBorderBoundsChangeEvent(
                world, this, type, getSize(), size, ticks);
        ApiEvents.call(event);
        return event;
    }

    /** Paper's event of a center change; null when nobody listens (it is fired). */
    private io.papermc.paper.event.world.border.WorldBorderCenterChangeEvent center(double x, double z) {
        if (!Events.listens(io.papermc.paper.event.world.border.WorldBorderCenterChangeEvent.class)) {
            return null;
        }
        var event = new io.papermc.paper.event.world.border.WorldBorderCenterChangeEvent(
                world, this, getCenter(), new Location(world, x, 0, z));
        ApiEvents.call(event);
        return event;
    }

    /** Moves the border from its current size to {@code size} over {@code ticks} ticks. */
    @Override
    public void changeSize(double size, long ticks) {
        checkSize(size);
        if (ticks < 0) {
            throw new IllegalArgumentException("Ticks must not be negative");
        }
        if (ticks == 0) {
            setSize(size);
            return;
        }
        var event =
                bounds(io.papermc.paper.event.world.border.WorldBorderBoundsChangeEvent.Type.STARTED_MOVE, size, ticks);
        if (event != null && event.isCancelled()) {
            return;
        }
        double target = event != null ? event.getNewSize() : size;
        long duration = event != null ? event.getDurationTicks() : ticks;
        change(i -> {
            i.set(JAVA_DOUBLE, SoulWorlds.BorderInfo.target, target);
            i.set(java.lang.foreign.ValueLayout.JAVA_LONG, SoulWorlds.BorderInfo.lerp_ticks, duration);
        });
    }

    private static void checkSize(double size) {
        if (!(size >= 1 && size <= 5.9999968E7)) {
            throw new IllegalArgumentException("The border's size must be between 1 and 59999968 (" + size + ")");
        }
    }

    @Override
    public void setCenter(double x, double z) {
        if (Math.abs(x) > 2.9999984E7 || Math.abs(z) > 2.9999984E7) {
            throw new IllegalArgumentException("The border's center must be within 29999984 blocks");
        }
        var event = center(x, z);
        if (event != null && event.isCancelled()) {
            return;
        }
        double cx = event != null ? event.getNewCenter().getX() : x;
        double cz = event != null ? event.getNewCenter().getZ() : z;
        change(i -> {
            i.set(JAVA_DOUBLE, SoulWorlds.BorderInfo.center_x, cx);
            i.set(JAVA_DOUBLE, SoulWorlds.BorderInfo.center_z, cz);
        });
    }

    @Override
    public void setCenter(Location location) {
        setCenter(location.getX(), location.getZ());
    }

    @Override
    public void setDamageBuffer(double blocks) {
        change(i -> i.set(JAVA_DOUBLE, SoulWorlds.BorderInfo.safe_zone, blocks));
    }

    @Override
    public void setDamageAmount(double damage) {
        // Paper takes an infinite amount; the server keeps the largest finite one
        double amount = damage == Double.POSITIVE_INFINITY ? Double.MAX_VALUE : damage;
        change(i -> i.set(JAVA_DOUBLE, SoulWorlds.BorderInfo.damage_per_block, amount));
    }

    @Override
    public void setWarningDistance(int distance) {
        change(i -> i.set(JAVA_INT, SoulWorlds.BorderInfo.warning_blocks, distance));
    }

    /** The warning time; the server keeps whole seconds. */
    @Override
    public void setWarningTimeTicks(int ticks) {
        if (ticks < 0) {
            throw new IllegalArgumentException("warning time ticks cannot be lower than 0");
        }
        change(i -> i.set(JAVA_INT, SoulWorlds.BorderInfo.warning_time, Math.max(0, ticks) / 20));
        world.borderWarningTicks = ticks;
    }

    /** Vanilla's border of a new world. */
    @Override
    public void reset() {
        // As Paper: the center's event, then the size's; a cancelled one keeps its part.
        var moved = center(0, 0);
        var sized = bounds(
                io.papermc.paper.event.world.border.WorldBorderBoundsChangeEvent.Type.INSTANT_MOVE, getMaxSize(), 0);
        Location oldCenter = moved != null && moved.isCancelled() ? getCenter() : null;
        double newSize = sized == null ? getMaxSize() : sized.isCancelled() ? getSize() : sized.getNewSize();
        Location newCenter =
                moved == null ? new Location(world, 0, 0, 0) : oldCenter != null ? oldCenter : moved.getNewCenter();
        change(i -> {
            i.set(JAVA_DOUBLE, SoulWorlds.BorderInfo.center_x, newCenter.getX());
            i.set(JAVA_DOUBLE, SoulWorlds.BorderInfo.center_z, newCenter.getZ());
            fixedSize(i, newSize);
            i.set(JAVA_DOUBLE, SoulWorlds.BorderInfo.damage_per_block, 0.2);
            i.set(JAVA_DOUBLE, SoulWorlds.BorderInfo.safe_zone, 5);
            i.set(JAVA_INT, SoulWorlds.BorderInfo.warning_blocks, 5);
            i.set(JAVA_INT, SoulWorlds.BorderInfo.warning_time, 15);
        });
    }

    /** {@code initialize_border} with this border as the server has it now (a player's own border removed). */
    ClientPackets.Packet initializePacket() {
        MemorySegment info = read();
        return ClientPackets.of(
                "minecraft:initialize_border",
                new ClientPackets.Buf()
                        .f64(info.get(JAVA_DOUBLE, SoulWorlds.BorderInfo.center_x))
                        .f64(info.get(JAVA_DOUBLE, SoulWorlds.BorderInfo.center_z))
                        .f64(info.get(JAVA_DOUBLE, SoulWorlds.BorderInfo.diameter))
                        .f64(info.get(JAVA_DOUBLE, SoulWorlds.BorderInfo.target))
                        .varLong(info.get(java.lang.foreign.ValueLayout.JAVA_LONG, SoulWorlds.BorderInfo.lerp_ticks))
                        .varInt(Layer.server.getMaxWorldSize())
                        .varInt(info.get(JAVA_INT, SoulWorlds.BorderInfo.warning_blocks))
                        .varInt(info.get(JAVA_INT, SoulWorlds.BorderInfo.warning_time) * 20));
    }

    @Override
    public double getMaxSize() {
        return 5.9999968E7;
    }

    @Override
    public double getMaxCenterCoordinate() {
        return 2.9999984E7;
    }
}

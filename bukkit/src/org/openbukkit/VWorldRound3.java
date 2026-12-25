// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.JAVA_FLOAT;
import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;

import io.papermc.paper.entity.poi.PoiSearchResult;
import io.papermc.paper.entity.poi.PoiType;
import io.papermc.paper.world.WorldClock;
import java.lang.foreign.MemorySegment;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.openbukkit.abi.SoulCore;
import org.openbukkit.abi.SoulWorlds;
import org.openbukkit.jvm.Native;

/**
 * The world calls of {@code soulshale.worlds} 1.10 (#739): world clocks, points of interest,
 * structure checks and the hardcore flag. A server without worlds 1.10 answers them with an
 * {@link UnsupportedOperationException}.
 */
interface VWorldRound3 extends World {
    int HARDCORE = 6;

    /** Whether the server has worlds 1.10 (asked once). */
    final class On {
        private On() {}

        static final boolean ON =
                !Native.table(SoulWorlds.NAME, SoulWorlds.MAJOR, 10).equals(MemorySegment.NULL);
    }

    private static void need(String what) {
        if (!On.ON) {
            throw new UnsupportedOperationException(
                    "Open Bukkit Layer: " + what + " needs a newer server (worlds 1.10)");
        }
    }

    private int worldId() {
        return ((VWorld) this).id;
    }

    /** A pos record of the scratch memory. */
    private static MemorySegment pos(Native.Scratch s, Location l) {
        return s.pos(l.getBlockX(), l.getBlockY(), l.getBlockZ());
    }

    // ----- Clocks

    /** The clock's state: total ticks, rate, paused. */
    private Object[] clock(WorldClock clock, String what) {
        need(what);
        VEntityKinds.notNull(clock, "Clock");
        var s = Native.scratch();
        MemorySegment out = s.alloc(SoulWorlds.ClockInfo.SIZE);
        out.fill((byte) 0);
        out.set(JAVA_INT, SoulWorlds.ClockInfo.size, (int) SoulWorlds.ClockInfo.SIZE);
        int key = Api.key(clock.getKey().toString());
        int status = key == 0
                ? SoulCore.STATUS_NOT_FOUND
                : SoulWorlds.clock(Ctx.current(), s.world(Api.handle(worldId())), key, out);
        if (status == SoulCore.STATUS_NOT_FOUND) {
            throw new IllegalArgumentException("This world has no clock " + clock.getKey());
        }
        Ctx.check(status, what);
        return new Object[] {
            out.get(JAVA_LONG, SoulWorlds.ClockInfo.total_ticks),
            out.get(JAVA_FLOAT, SoulWorlds.ClockInfo.rate),
            out.get(JAVA_INT, SoulWorlds.ClockInfo.paused) != 0
        };
    }

    private void setClock(WorldClock clock, long ticks, float rate, boolean paused, String what) {
        var s = Native.scratch();
        MemorySegment info = s.alloc(SoulWorlds.ClockInfo.SIZE);
        info.fill((byte) 0);
        info.set(JAVA_INT, SoulWorlds.ClockInfo.size, (int) SoulWorlds.ClockInfo.SIZE);
        info.set(JAVA_LONG, SoulWorlds.ClockInfo.total_ticks, ticks);
        info.set(JAVA_FLOAT, SoulWorlds.ClockInfo.rate, rate);
        info.set(JAVA_INT, SoulWorlds.ClockInfo.paused, paused ? 1 : 0);
        int key = Api.key(clock.getKey().toString());
        Ctx.check(SoulWorlds.set_clock(Ctx.current(), s.world(Api.handle(worldId())), key, info), what);
    }

    @Override
    default long getFullTime(WorldClock clock) {
        return (long) clock(clock, "World.getFullTime")[0];
    }

    @Override
    default void setFullTime(WorldClock clock, long time) {
        if (time < 0) {
            throw new IllegalArgumentException("The time must not be negative");
        }
        Object[] c = clock(clock, "World.setFullTime");
        setClock(clock, time, (float) c[1], (boolean) c[2], "World.setFullTime");
    }

    @Override
    default boolean isClockPaused(WorldClock clock) {
        return (boolean) clock(clock, "World.isClockPaused")[2];
    }

    @Override
    default void setClockPaused(WorldClock clock, boolean paused) {
        Object[] c = clock(clock, "World.setClockPaused");
        setClock(clock, (long) c[0], (float) c[1], paused, "World.setClockPaused");
    }

    @Override
    default float getClockRate(WorldClock clock) {
        return (float) clock(clock, "World.getClockRate")[1];
    }

    @Override
    default void setClockRate(WorldClock clock, float rate) {
        if (!(rate > 0) || Float.isInfinite(rate)) {
            throw new IllegalArgumentException("The rate must be positive");
        }
        Object[] c = clock(clock, "World.setClockRate");
        setClock(clock, (long) c[0], rate, (boolean) c[2], "World.setClockRate");
    }

    // ----- Hardcore and structures

    @Override
    default void setHardcore(boolean hardcore) {
        need("World.setHardcore");
        NativeProps.setWorld(this, HARDCORE, () -> NativeProps.flag(hardcore), "World.setHardcore");
    }

    @Override
    default boolean hasStructureAt(
            io.papermc.paper.math.Position position, org.bukkit.generator.structure.Structure structure) {
        VEntityKinds.notNull(position, "Position");
        VEntityKinds.notNull(structure, "Structure");
        need("World.hasStructureAt");
        var s = Native.scratch();
        MemorySegment out = s.alloc(4);
        int status = SoulWorlds.structure_at(
                Ctx.current(),
                s.world(Api.handle(worldId())),
                s.pos(position.blockX(), position.blockY(), position.blockZ()),
                s.str(structure.getKey().toString()),
                out);
        if (status == SoulCore.STATUS_NOT_FOUND) {
            return false;
        }
        Ctx.check(status, "World.hasStructureAt");
        return out.get(JAVA_INT, 0) != 0;
    }

    // ----- Points of interest

    /** A point of interest found. */
    record PoiResult(PoiType poiType, Location location) implements PoiSearchResult {}

    private List<PoiSearchResult> poi(Location origin, int radius, PoiType.Occupancy occupancy, String what) {
        VEntityKinds.notNull(origin, "Origin");
        VEntityKinds.notNull(occupancy, "Occupancy");
        if (origin.getWorld() != null && !origin.getWorld().equals(this)) {
            throw new IllegalArgumentException("The origin is in another world");
        }
        if (radius <= 0) {
            throw new IllegalArgumentException("The radius must be positive");
        }
        need(what);
        PaperRefusals.POI.check();
        int occ = switch (((VBridge.Occupancy) occupancy).name()) {
            case "HAS_SPACE" -> 0;
            case "IS_OCCUPIED" -> 1;
            default -> 2;
        };
        var s = Native.scratch();
        List<PoiSearchResult> out = new ArrayList<>();
        int status = Native.forEach(
                sink -> SoulWorlds.poi(
                        Ctx.current(), s.world(Api.handle(worldId())), pos(s, origin), radius, occ, sink),
                item -> {
                    String key = Api.keyName(item.get(JAVA_INT, SoulWorlds.PoiHit.kind));
                    NamespacedKey k = key == null ? null : NamespacedKey.fromString(key);
                    PoiType type = k == null
                            ? null
                            : io.papermc.paper.registry.RegistryAccess.registryAccess()
                                    .getRegistry(io.papermc.paper.registry.RegistryKey.POINT_OF_INTEREST_TYPE)
                                    .get(k);
                    if (type != null) {
                        out.add(new PoiResult(
                                type,
                                new Location(
                                        this,
                                        item.get(JAVA_INT, SoulWorlds.PoiHit.pos + SoulCore.BlockPos.x),
                                        item.get(JAVA_INT, SoulWorlds.PoiHit.pos + SoulCore.BlockPos.y),
                                        item.get(JAVA_INT, SoulWorlds.PoiHit.pos + SoulCore.BlockPos.z))));
                    }
                });
        Ctx.check(status, what);
        return out;
    }

    @Override
    default Location locateNearestPoi(Location origin, PoiType poiType, int radius, PoiType.Occupancy occupancy) {
        VEntityKinds.notNull(poiType, "Poi type");
        for (PoiSearchResult r : poi(origin, radius, occupancy, "World.locateNearestPoi")) {
            if (r.poiType().getKey().equals(poiType.getKey())) {
                return r.location();
            }
        }
        return null;
    }

    @Override
    default List<PoiSearchResult> locateAllPoiInRange(
            Location origin, Predicate<PoiType> poiTypePredicate, int radius, PoiType.Occupancy occupancy) {
        VEntityKinds.notNull(poiTypePredicate, "Predicate");
        List<PoiSearchResult> out = new ArrayList<>();
        for (PoiSearchResult r : poi(origin, radius, occupancy, "World.locateAllPoiInRange")) {
            if (poiTypePredicate.test(r.poiType())) {
                out.add(r);
            }
        }
        return out;
    }
}

// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.JAVA_FLOAT;
import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;

import java.lang.foreign.MemorySegment;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.bukkit.Location;
import org.bukkit.Raid;
import org.bukkit.boss.BossBar;
import org.bukkit.entity.Raider;
import org.bukkit.persistence.PersistentDataContainer;
import org.openbukkit.abi.SoulCore;
import org.openbukkit.abi.SoulRaids;
import org.openbukkit.jvm.Native;

/**
 * A raid of a world. Its getters read the current state from the owner.
 */
public final class VRaid implements Raid {
    /** Vanilla's {@code Raid.MAX_RAID_OMEN_LEVEL}. */
    static final int MAX_BAD_OMEN = 5;

    private final VWorld world;
    private final int id;
    private final Info info;

    private record Info(
            int x,
            int y,
            int z,
            int status,
            int badOmen,
            int spawnedGroups,
            int totalGroups,
            boolean started,
            long activeTicks,
            float totalHealth) {}

    private VRaid(VWorld world, int id, Info info) {
        this.world = world;
        this.id = id;
        this.info = info;
    }

    /** The raids of a world ({@code World.getRaids}). */
    static List<Raid> list(VWorld world) {
        List<Raid> out = new ArrayList<>();
        if (!SoulRaids.available()) throw new UnsupportedOperationException("World.getRaids");
        int status = Native.forEach(
                sink -> SoulRaids.list(Ctx.current(), Api.world(world.id()), sink),
                rec -> out.add(new VRaid(world, rec.get(JAVA_INT, SoulRaids.RaidInfo.id), info(rec))));
        Ctx.check(status, "World.getRaids");
        return out;
    }

    /** The raid with this id ({@code World.getRaid}), null when there is none. */
    static Raid byId(VWorld world, int id) {
        for (Raid raid : list(world)) {
            if (raid.getId() == id) {
                return raid;
            }
        }
        return null;
    }

    /**
     * Vanilla's {@code Raids.getNearbyRaid}: the closest raid that is not stopped whose center is
     * less than {@code radius} blocks from {@code at}.
     */
    static Raid nearest(VWorld world, Location at, int radius) {
        if (at == null) {
            throw new IllegalArgumentException("Location cannot be null");
        }
        if (radius < 0) {
            throw new IllegalArgumentException("Radius must be >= 0");
        }
        double best = (double) radius * radius;
        Raid found = null;
        for (Raid raid : list(world)) {
            VRaid r = (VRaid) raid;
            double dx = r.info.x - at.getBlockX();
            double dy = r.info.y - at.getBlockY();
            double dz = r.info.z - at.getBlockZ();
            double d = dx * dx + dy * dy + dz * dz;
            if (r.info.status != SoulRaids.RAID_STATUS_STOPPED && d < best) {
                best = d;
                found = raid;
            }
        }
        return found;
    }

    private static Info info(MemorySegment rec) {
        long c = SoulRaids.RaidInfo.center;
        return new Info(
                rec.get(JAVA_INT, c + SoulCore.BlockPos.x),
                rec.get(JAVA_INT, c + SoulCore.BlockPos.y),
                rec.get(JAVA_INT, c + SoulCore.BlockPos.z),
                rec.get(JAVA_INT, SoulRaids.RaidInfo.status),
                rec.get(JAVA_INT, SoulRaids.RaidInfo.bad_omen_level),
                rec.get(JAVA_INT, SoulRaids.RaidInfo.groups_spawned),
                rec.get(JAVA_INT, SoulRaids.RaidInfo.total_groups),
                rec.get(JAVA_INT, SoulRaids.RaidInfo.started) != 0,
                rec.get(JAVA_LONG, SoulRaids.RaidInfo.active_ticks),
                rec.get(JAVA_FLOAT, SoulRaids.RaidInfo.total_health));
    }

    /** The raid's state as it is now. */
    private Info now() {
        Info current = current();
        if (current == null) throw new IllegalStateException("Raid has ended");
        return current;
    }

    private Info current() {
        Info[] found = new Info[1];
        int status = Native.forEach(sink -> SoulRaids.list(Ctx.current(), Api.world(world.id()), sink), rec -> {
            if (rec.get(JAVA_INT, SoulRaids.RaidInfo.id) == id) {
                found[0] = info(rec);
            }
        });
        Ctx.check(status, "Raid state");
        return found[0];
    }

    @Override
    public boolean isStarted() {
        return now().started;
    }

    @Override
    public long getActiveTicks() {
        return now().activeTicks;
    }

    @Override
    public int getBadOmenLevel() {
        return now().badOmen;
    }

    @Override
    public void setBadOmenLevel(int level) {
        if (level < 0 || level > MAX_BAD_OMEN) {
            throw new IllegalArgumentException("Bad Omen level must be between 0 and " + MAX_BAD_OMEN);
        }
        MemorySegment out = Native.scratch().alloc(4);
        Ctx.check(SoulRaids.set_bad_omen(Ctx.current(), Api.world(world.id()), id, level, out), "Raid.setBadOmenLevel");
    }

    @Override
    public Location getLocation() {
        Info i = now();
        return new Location(world, i.x, i.y, i.z);
    }

    @Override
    public RaidStatus getStatus() {
        Info current = current();
        if (current == null) return RaidStatus.STOPPED;
        return switch (current.status) {
            case SoulRaids.RAID_STATUS_VICTORY -> RaidStatus.VICTORY;
            case SoulRaids.RAID_STATUS_LOSS -> RaidStatus.LOSS;
            case SoulRaids.RAID_STATUS_STOPPED -> RaidStatus.STOPPED;
            default -> RaidStatus.ONGOING;
        };
    }

    @Override
    public int getSpawnedGroups() {
        return now().spawnedGroups;
    }

    /** The waves with the bonus wave a bad omen level above 1 adds. */
    @Override
    public int getTotalGroups() {
        Info i = now();
        return i.totalGroups + (i.badOmen > 1 ? 1 : 0);
    }

    @Override
    public int getTotalWaves() {
        return now().totalGroups;
    }

    @Override
    public void setTotalWaves(int waves) {
        throw new UnsupportedOperationException("Raid.setTotalWaves is not supported by this server");
    }

    @Override
    public float getTotalHealth() {
        return now().totalHealth;
    }

    @Override
    public Set<UUID> getHeroes() {
        List<UUID> heroes = Native.uuids(sink -> SoulRaids.heroes(Ctx.current(), Api.world(world.id()), id, sink));
        if (heroes == null) throw new IllegalStateException("Cannot read raid heroes");
        return java.util.Collections.unmodifiableSet(new LinkedHashSet<>(heroes));
    }

    @Override
    public List<Raider> getRaiders() {
        List<UUID> ids = Native.uuids(sink -> SoulRaids.raiders(Ctx.current(), Api.world(world.id()), id, sink));
        List<Raider> out = new ArrayList<>();
        if (ids == null) throw new IllegalStateException("Cannot read raiders");
        for (UUID raider : ids) {
            if (!(world.getEntity(raider) instanceof Raider r))
                throw new IllegalStateException("Cannot resolve raider");
            out.add(r);
        }
        return out;
    }

    @Override
    public int getId() {
        return id;
    }

    @Override
    public BossBar getBossBar() {
        throw new UnsupportedOperationException("Raid.getBossBar is not supported by this server");
    }

    @Override
    public PersistentDataContainer getPersistentDataContainer() {
        throw new UnsupportedOperationException("Raid.getPersistentDataContainer is not supported by this server");
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof VRaid r && r.id == id && r.world.id() == world.id();
    }

    @Override
    public int hashCode() {
        return world.id() * 31 + id;
    }
}

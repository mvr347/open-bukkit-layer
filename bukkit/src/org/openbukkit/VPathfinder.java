// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.JAVA_INT;

import com.destroystokyo.paper.entity.Pathfinder;
import java.lang.foreign.MemorySegment;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Mob;
import org.openbukkit.abi.*;
import org.openbukkit.jvm.Native;

/**
 * Paper's {@link Pathfinder} of a mob on {@code soulshale.ai}: the mob's own navigation finds
 * and follows paths on the mob's owner.
 */
final class VPathfinder implements Pathfinder {
    private final Mob mob;

    VPathfinder(Mob mob) {
        this.mob = mob;
    }

    /** A path: its points, the next one, whether it reaches its target, and where it was asked to go. */
    private record Result(List<Location> points, int next, boolean reaches, Location target) implements PathResult {
        @Override
        public List<Location> getPoints() {
            return points;
        }

        @Override
        public int getNextPointIndex() {
            return next;
        }

        @Override
        public Location getNextPoint() {
            return next >= 0 && next < points.size() ? points.get(next) : null;
        }

        @Override
        public Location getFinalPoint() {
            return points.isEmpty() ? null : points.get(points.size() - 1);
        }

        @Override
        public boolean canReachFinalPoint() {
            return reaches;
        }
    }

    private UUID uuid() {
        VEntityBase.checkLiveHandle(mob);
        return mob.getUniqueId();
    }

    /** The points of a path result; null when there is none. */
    private PathResult points(java.util.function.Function<MemorySegment, Integer> call, Location target) {
        World world = mob.getWorld();
        List<Location> points = new ArrayList<>();
        int[] next = {-1};
        boolean[] reaches = {false};
        int status = Native.forEach(call, item -> {
            int flags = item.get(JAVA_INT, SoulAi.PathPoint.flags);
            long pos = SoulAi.PathPoint.pos;
            if ((flags & SoulAi.PATH_POINT_NEXT) != 0) {
                next[0] = points.size();
            }
            reaches[0] = (flags & SoulAi.PATH_POINT_REACHES) != 0;
            points.add(new Location(
                    world,
                    item.get(JAVA_INT, pos + SoulCore.BlockPos.x),
                    item.get(JAVA_INT, pos + SoulCore.BlockPos.y),
                    item.get(JAVA_INT, pos + SoulCore.BlockPos.z)));
        });
        if (status == SoulCore.STATUS_NOT_FOUND && VEntityBase.there(mob)) return null;
        Ctx.check(status, "Pathfinder path");
        return new Result(List.copyOf(points), next[0] < 0 ? points.size() : next[0], reaches[0], target);
    }

    @Override
    public Mob getEntity() {
        return mob;
    }

    @Override
    public void stopPathfinding() {
        var s = Native.scratch();
        Ctx.check(SoulAi.navigate(Ctx.current(), s.uuid(uuid()), s.vec3(0, 0, 0), 0), "Pathfinder.stopPathfinding");
    }

    @Override
    public boolean hasPath() {
        PathResult p = getCurrentPath();
        return p != null && !p.getPoints().isEmpty();
    }

    @Override
    public PathResult getCurrentPath() {
        var s = Native.scratch();
        return points(sink -> SoulAi.path(Ctx.current(), s.uuid(uuid()), sink), null);
    }

    @Override
    public PathResult findPath(Location loc, int radius) {
        if (loc == null) {
            return null;
        }
        var s = Native.scratch();
        return points(
                sink -> SoulAi.find_path(
                        Ctx.current(),
                        s.uuid(uuid()),
                        s.vec3(loc.getX(), loc.getY(), loc.getZ()),
                        Math.max(0, Math.min(256, radius)),
                        sink),
                loc.clone());
    }

    @Override
    public PathResult findPath(Entity target, int radius) {
        return target == null ? null : findPath(target.getLocation(), radius);
    }

    /** Follows a path: the mob's navigation walks to where it leads. */
    @Override
    public boolean moveTo(PathResult path, double speed) {
        if (path == null || !Double.isFinite(speed) || speed <= 0) {
            return false;
        }
        Location to = path instanceof Result r && r.target != null ? r.target : path.getFinalPoint();
        if (to == null) {
            return false;
        }
        UUID id = uuid();
        double x = to.getX();
        double y = to.getY();
        double z = to.getZ();
        var s = Native.scratch();
        return SoulAi.navigate(Ctx.current(), s.uuid(id), s.vec3(x, y, z), speed) == SoulCore.STATUS_OK;
    }

    private int navFlags() {
        var s = Native.scratch();
        MemorySegment out = s.alloc(4);
        Ctx.check(SoulAi.nav_flags(Ctx.current(), s.uuid(uuid()), out), "Pathfinder flags");
        return out.get(JAVA_INT, 0);
    }

    private void setNavFlag(int flag, boolean on) {
        int flags = navFlags();
        int next = on ? flags | flag : flags & ~flag;
        Ctx.check(SoulAi.set_nav_flags(Ctx.current(), Native.scratch().uuid(uuid()), next), "Pathfinder flags");
    }

    @Override
    public boolean canOpenDoors() {
        return (navFlags() & SoulAi.NAV_FLAG_OPEN_DOORS) != 0;
    }

    @Override
    public void setCanOpenDoors(boolean on) {
        setNavFlag(SoulAi.NAV_FLAG_OPEN_DOORS, on);
    }

    @Override
    public boolean canPassDoors() {
        return (navFlags() & SoulAi.NAV_FLAG_PASS_DOORS) != 0;
    }

    @Override
    public void setCanPassDoors(boolean on) {
        setNavFlag(SoulAi.NAV_FLAG_PASS_DOORS, on);
    }

    @Override
    public boolean canFloat() {
        return (navFlags() & SoulAi.NAV_FLAG_FLOAT) != 0;
    }

    @Override
    public void setCanFloat(boolean on) {
        setNavFlag(SoulAi.NAV_FLAG_FLOAT, on);
    }

    /** {@code Mob.lookAt}: the mob's look control turns its head; negative values take the mob's own speed and pitch. */
    static void lookAt(Mob mob, double x, double y, double z, float yawSpeed, float pitchMax) {
        var s = Native.scratch();
        Ctx.check(
                SoulAi.look_at(Ctx.current(), s.uuid(mob.getUniqueId()), s.vec3(x, y, z), yawSpeed, pitchMax),
                "Mob.lookAt");
    }
}

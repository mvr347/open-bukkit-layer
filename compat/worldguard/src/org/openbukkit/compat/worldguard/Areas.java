// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit.compat.worldguard;

import com.sk89q.worldedit.math.BlockVector3;
import com.sk89q.worldedit.util.Location;
import com.sk89q.worldedit.world.World;
import com.sk89q.worldguard.WorldGuard;
import com.sk89q.worldguard.protection.ApplicableRegionSet;
import com.sk89q.worldguard.protection.RegionResultSet;
import com.sk89q.worldguard.protection.association.RegionAssociable;
import com.sk89q.worldguard.protection.flags.Flags;
import com.sk89q.worldguard.protection.flags.StateFlag;
import com.sk89q.worldguard.protection.managers.RegionManager;
import com.sk89q.worldguard.protection.regions.ProtectedCuboidRegion;
import com.sk89q.worldguard.protection.regions.ProtectedPolygonalRegion;
import com.sk89q.worldguard.protection.regions.ProtectedRegion;
import com.sk89q.worldguard.protection.regions.RegionQuery;
import java.util.BitSet;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.openbukkit.abi.SoulServices;

/**
 * WorldGuard's answer for a whole box. The blocks in the same regions have the same answer: the box is
 * cut at the regions' borders, and WorldGuard is asked once for each set of regions that occurs. Runs
 * on any thread: the region index is replaced as a whole when regions change, and the tables
 * WorldGuard fills per chunk in the background are not used.
 */
final class Areas {
    /** The most cells times regions looked at without a mask, where the answer may be left open. */
    private static final long MAX_WORK = 1 << 17;

    private final World world;
    /** All of them must be allowed (an offline player whose groups are unknown counts as two). */
    private final List<? extends RegionAssociable> as;

    private final StateFlag flag;

    Areas(World world, List<? extends RegionAssociable> as, StateFlag flag) {
        this.world = world;
        this.as = as;
        this.flag = flag;
    }

    /** See {@code NativeServices.AreaProtection}. */
    int check(BlockVector3 min, BlockVector3 max, long[] denied) {
        var container = WorldGuard.getInstance().getPlatform().getRegionContainer();
        ApplicableRegionSet corner =
                container.createQuery().getApplicableRegions(new Location(world, min.x(), min.y(), min.z()));
        if (corner.isVirtual()) {
            // regions are off in this world, or could not be loaded: everywhere the same
            return allowed(corner) ? SoulServices.PROTECTION_ANSWER_ABSTAIN : SoulServices.PROTECTION_ANSWER_DENY;
        }
        RegionManager manager = container.get(world);
        ProtectedRegion[] regions = manager.getApplicableRegions(new Box(min, max), RegionQuery.QueryOption.NONE)
                .getRegions()
                .toArray(ProtectedRegion[]::new);
        long most = denied != null ? Long.MAX_VALUE : MAX_WORK / Math.max(1, regions.length);
        int[][] cuts = cuts(regions, min, max, most);
        if (cuts == null) {
            // With a mask only a box at the end of the numbers: no block there is one of the world.
            return denied == null ? SoulServices.PROTECTION_ANSWER_MIXED : SoulServices.PROTECTION_ANSWER_DENY;
        }
        return check(manager.getRegion(ProtectedRegion.GLOBAL_REGION), regions, cuts, denied);
    }

    private int check(ProtectedRegion global, ProtectedRegion[] regions, int[][] cuts, long[] denied) {
        int[] xs = cuts[0];
        int[] ys = cuts[1];
        int[] zs = cuts[2];
        long sizeX = (long) xs[xs.length - 1] - xs[0];
        long sizeZ = (long) zs[zs.length - 1] - zs[0];
        Map<BitSet, Boolean> known = new HashMap<>();
        BitSet in = new BitSet(regions.length);
        boolean anyAllowed = false;
        boolean anyDenied = false;
        for (int y = 0; y < ys.length - 1; y++) {
            for (int z = 0; z < zs.length - 1; z++) {
                for (int x = 0; x < xs.length - 1; x++) {
                    BlockVector3 at = BlockVector3.at(xs[x], ys[y], zs[z]);
                    in.clear();
                    for (int r = 0; r < regions.length; r++) {
                        if (regions[r].contains(at)) {
                            in.set(r);
                        }
                    }
                    Boolean allowed = known.get(in);
                    if (allowed == null) {
                        allowed = allowed(applicable(global, regions, in));
                        known.put((BitSet) in.clone(), allowed);
                    }
                    if (allowed) {
                        anyAllowed = true;
                    } else {
                        anyDenied = true;
                        if (denied != null) {
                            for (long py = (long) ys[y] - ys[0]; py < (long) ys[y + 1] - ys[0]; py++) {
                                for (long pz = (long) zs[z] - zs[0]; pz < (long) zs[z + 1] - zs[0]; pz++) {
                                    long row = (py * sizeZ + pz) * sizeX - xs[0];
                                    set(denied, (int) (row + xs[x]), (int) (row + xs[x + 1]));
                                }
                            }
                        }
                    }
                    if (denied == null && anyAllowed && anyDenied) {
                        return SoulServices.PROTECTION_ANSWER_MIXED;
                    }
                }
            }
        }
        return !anyDenied
                ? SoulServices.PROTECTION_ANSWER_ABSTAIN
                : anyAllowed ? SoulServices.PROTECTION_ANSWER_MIXED : SoulServices.PROTECTION_ANSWER_DENY;
    }

    /** Sets the bits from {@code from} to before {@code to}. */
    static void set(long[] bits, int from, int to) {
        for (int word = from >> 6; word <= to - 1 >> 6; word++) {
            long mask = -1L;
            if (word == from >> 6) {
                mask &= -1L << from;
            }
            if (word == to - 1 >> 6) {
                mask &= -1L >>> -to;
            }
            bits[word] |= mask;
        }
    }

    /**
     * Where the box is cut along x, y and z, from its lowest corner to one past its highest: no region
     * begins or ends inside a cell. Null for more than {@code most} cells.
     */
    private static int[][] cuts(ProtectedRegion[] regions, BlockVector3 min, BlockVector3 max, long most) {
        int[][] cuts = new int[3][];
        long cells = 1;
        for (int axis = 0; axis < 3; axis++) {
            long from = along(min, axis);
            long to = along(max, axis) + 1;
            TreeSet<Long> at = new TreeSet<>(List.of(from, to));
            for (ProtectedRegion region : regions) {
                long begin = Math.max(from, along(region.getMinimumPoint(), axis));
                long end = Math.min(to, along(region.getMaximumPoint(), axis) + 1);
                boolean straight = region instanceof ProtectedCuboidRegion
                        || axis == 1 && region instanceof ProtectedPolygonalRegion;
                if (!straight && end - begin > most) {
                    return null;
                }
                for (long cut = begin; cut < end; cut += straight ? end - begin : 1) {
                    at.add(cut);
                }
                at.add(end);
            }
            cells *= at.size() - 1;
            // One past the highest block there can be has no number of its own.
            if (cells > most || at.last() > Integer.MAX_VALUE) {
                return null;
            }
            cuts[axis] = at.stream().mapToInt(Long::intValue).toArray();
        }
        return cuts;
    }

    private static long along(BlockVector3 at, int axis) {
        return axis == 0 ? at.x() : axis == 1 ? at.y() : at.z();
    }

    /** The regions of {@code in} with their parents, as WorldGuard has them for a block in these regions. */
    private static ApplicableRegionSet applicable(ProtectedRegion global, ProtectedRegion[] regions, BitSet in) {
        Set<ProtectedRegion> applicable = new HashSet<>();
        for (int r = in.nextSetBit(0); r >= 0; r = in.nextSetBit(r + 1)) {
            for (ProtectedRegion region = regions[r]; region != null; region = region.getParent()) {
                applicable.add(region);
            }
        }
        return new RegionResultSet(applicable, global);
    }

    /** The flag decides where it is set, else whether they may build. */
    private boolean allowed(ApplicableRegionSet set) {
        for (RegionAssociable who : as) {
            StateFlag.State state = set.queryState(who, flag);
            if (state == null ? !set.testState(who, Flags.BUILD) : state == StateFlag.State.DENY) {
                return false;
            }
        }
        return true;
    }

    /**
     * The box as WorldGuard's index is asked for it. Every region whose bounds touch the box counts:
     * WorldGuard's own test compares outlines, and a polygon contains the blocks on its outline too.
     */
    private static final class Box extends ProtectedCuboidRegion {
        Box(BlockVector3 min, BlockVector3 max) {
            super("openbukkit", true, min, max);
        }

        @Override
        public List<ProtectedRegion> getIntersectingRegions(Collection<ProtectedRegion> regions) {
            return regions.stream()
                    .filter(region -> region.isPhysicalArea()
                            && region.getMinimumPoint().x() <= getMaximumPoint().x()
                            && region.getMaximumPoint().x() >= getMinimumPoint().x()
                            && region.getMinimumPoint().y() <= getMaximumPoint().y()
                            && region.getMaximumPoint().y() >= getMinimumPoint().y()
                            && region.getMinimumPoint().z() <= getMaximumPoint().z()
                            && region.getMaximumPoint().z() >= getMinimumPoint().z())
                    .toList();
        }
    }
}

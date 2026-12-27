// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;

import java.lang.foreign.MemorySegment;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import org.bukkit.Location;
import org.openbukkit.abi.SoulCore;
import org.openbukkit.abi.SoulMenuStorage;
import org.openbukkit.abi.SoulMenuTargets;
import org.openbukkit.abi.SoulMenuTargets.MenuTarget;
import org.openbukkit.jvm.Native;

/** Captured before the opening event. Coordinates alone would bind a replacement chest. */
record VMenuTarget(int kind, long world, UUID owner, Location pos, Location other, int first, int second) {
    private static final AtomicLong NEXT = new AtomicLong();

    static VMenuTarget capture(VInventory top) {
        if (top instanceof VMenuInventory m && m.trader != null) {
            return entity(SoulMenuTargets.MENU_OWNER_TRADER, m.trader);
        }
        if (top instanceof VPlayerInventory p) return entity(SoulMenuTargets.MENU_OWNER_PLAYER, p.getHolder());
        if (SoulMenuTargets.hostMinor() >= 1) {
            if (top instanceof VMountInventory m) return entity(SoulMenuTargets.MENU_OWNER_MOUNT, m.mount);
            if (top instanceof VMobInventory m && m.containerEntity() != null)
                return entity(SoulMenuTargets.MENU_OWNER_ENTITY, m.containerEntity());
        }
        if (top instanceof VEnderChest e) return entity(SoulMenuTargets.MENU_OWNER_ENDER, (VPlayer) e.getHolder());
        if (top instanceof VContainerState.VDoubleChest chest) {
            if (!((VBlockInventory) chest.getLeftSide()).live() || !((VBlockInventory) chest.getRightSide()).live())
                return null;
            return block(
                    SoulMenuTargets.MENU_OWNER_DOUBLE,
                    chest.getLeftSide().getLocation(),
                    chest.getRightSide().getLocation());
        }
        if (top instanceof VBlockInventory b && b.live())
            return block(SoulMenuTargets.MENU_OWNER_BLOCK, b.getLocation(), null);
        if (top instanceof VMenuInventory m && m.bound != null) {
            return block(
                    m.getType() == org.bukkit.event.inventory.InventoryType.BEACON
                            ? SoulMenuTargets.MENU_OWNER_BLOCK
                            : SoulMenuTargets.MENU_OWNER_STATION,
                    m.bound.clone(),
                    null);
        }
        return null;
    }

    private static VMenuTarget entity(int kind, org.bukkit.entity.Entity entity) {
        return new VMenuTarget(
                kind, Api.handle(((VWorld) entity.getWorld()).id), entity.getUniqueId(), null, null, 0, 0);
    }

    private static VMenuTarget block(int kind, Location pos, Location other) {
        long world = Api.handle(((VWorld) pos.getWorld()).id);
        return new VMenuTarget(
                kind,
                world,
                null,
                pos,
                other,
                kind == SoulMenuTargets.MENU_OWNER_STATION ? 0 : identity(world, pos),
                other == null ? 0 : identity(world, other));
    }

    /** The identity of the block entity there, 0 without one or on a server that has none. */
    static int entityAt(VWorld world, int x, int y, int z) {
        if (!SoulMenuTargets.available()) return 0;
        var s = Native.scratch();
        var out = s.alloc(4);
        int status = SoulMenuTargets.identity(Ctx.current(), s.world(world.handle), s.pos(x, y, z), out);
        return status == SoulCore.STATUS_OK ? out.get(JAVA_INT, 0) : 0;
    }

    static boolean original(VirtualStorage.Block block) {
        var s = Native.scratch();
        var out = s.alloc(4);
        int status = SoulMenuTargets.identity(
                Ctx.current(), s.world(block.world()), s.pos(block.x(), block.y(), block.z()), out);
        if (status == SoulCore.STATUS_NOT_FOUND || status == SoulCore.STATUS_NOT_LOADED) return false;
        Ctx.check(status, "bound block identity");
        return out.get(JAVA_INT, 0) == block.identity();
    }

    void reserve(VInventoryView view) {
        if (!SoulMenuStorage.available()) return;
        if (view.top instanceof VBlockInventory block && block.live()) {
            view.fallback = new VCustomInventory[] {block.reserve(world, first)};
        } else if (view.top instanceof VContainerState.VDoubleChest chest) {
            view.fallback = new VCustomInventory[] {
                ((VBlockInventory) chest.getLeftSide()).reserve(world, first),
                ((VBlockInventory) chest.getRightSide()).reserve(world, second)
            };
        }
    }

    static boolean attach(VInventoryView view) {
        if (view.checkReachable || view.fallback == null || view.target == null) return true;
        long first = view.fallback[0].container();
        long second = view.fallback.length == 2 ? view.fallback[1].container() : 0;
        return SoulMenuStorage.attach(
                        Ctx.current(), Native.scratch().uuid(view.player.getUniqueId()), view.session, first, second)
                == SoulCore.STATUS_OK;
    }

    static int identity(long world, Location at) {
        var s = Native.scratch();
        var out = s.alloc(4);
        Ctx.check(
                SoulMenuTargets.identity(
                        Ctx.current(), s.world(world), s.pos(at.getBlockX(), at.getBlockY(), at.getBlockZ()), out),
                "menu block entity");
        return out.get(JAVA_INT, 0);
    }

    /**
     * What Paper does before a container's menu asks {@code InventoryOpenEvent}: a block's lock, the
     * loot table, and a crafter's first results. False when it stays shut.
     */
    boolean prepare(VInventoryView view, String name) {
        boolean block = kind == SoulMenuTargets.MENU_OWNER_BLOCK || kind == SoulMenuTargets.MENU_OWNER_DOUBLE;
        if (!block && kind != SoulMenuTargets.MENU_OWNER_ENTITY) return true;
        if (SoulMenuTargets.hostMinor() >= 2 && (int) world == view.player.worldId()) {
            view.prepared = NEXT.incrementAndGet();
            var s = Native.scratchKept();
            var opens = s.alloc(4);
            int status = SoulMenuTargets.prepare_target(
                    Ctx.current(),
                    s.uuid(view.player.getUniqueId()),
                    struct(view, s, view.prepared),
                    s.str(name),
                    opens);
            if (status == SoulCore.STATUS_OK) return opens.get(JAVA_INT, 0) != 0;
            view.prepared = 0;
        }
        // Inside an event that has the player, or across worlds: the lock's event now, the lock
        // itself and a crafter's results as the menu opens.
        return !block || MenuLocks.opens(view, pos) && (other == null || MenuLocks.opens(view, other));
    }

    int open(VInventoryView view, String name, String title, MemorySegment out) {
        var s = Native.scratchKept();
        long session = view.prepared != 0 ? view.prepared : NEXT.incrementAndGet();
        view.prepared = 0;
        var target = struct(view, s, session);
        view.remote = (int) world != view.player.worldId();
        int status = view.remote
                ? SoulMenuTargets.open_remote(
                        Ctx.current(),
                        s.uuid(view.player.getUniqueId()),
                        target,
                        s.str(name),
                        EntityApi.json(s, title),
                        out)
                : SoulMenuTargets.open_target(
                        Ctx.current(),
                        s.uuid(view.player.getUniqueId()),
                        target,
                        s.str(name),
                        EntityApi.json(s, title),
                        out);
        if (status == SoulCore.STATUS_OK) view.session = session;
        return status;
    }

    private MemorySegment struct(VInventoryView view, Native.Scratch s, long session) {
        var target = s.alloc(MenuTarget.SIZE);
        target.fill((byte) 0);
        target.set(JAVA_INT, MenuTarget.size, (int) MenuTarget.SIZE);
        target.set(JAVA_INT, MenuTarget.kind, kind);
        target.asSlice(MenuTarget.world, SoulCore.WorldHandle.SIZE).copyFrom(s.world(world));
        if (owner != null) target.asSlice(MenuTarget.entity, SoulCore.Uuid.SIZE).copyFrom(s.uuid(owner));
        if (pos != null)
            target.asSlice(MenuTarget.pos, SoulCore.BlockPos.SIZE)
                    .copyFrom(s.pos(pos.getBlockX(), pos.getBlockY(), pos.getBlockZ()));
        if (other != null)
            target.asSlice(MenuTarget.other, SoulCore.BlockPos.SIZE)
                    .copyFrom(s.pos(other.getBlockX(), other.getBlockY(), other.getBlockZ()));
        target.set(JAVA_INT, MenuTarget.first, first);
        target.set(JAVA_INT, MenuTarget.second, second);
        target.set(JAVA_INT, MenuTarget.reachable, view.checkReachable ? 1 : 0);
        target.set(JAVA_LONG, MenuTarget.session, session);
        return target;
    }
}

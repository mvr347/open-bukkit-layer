// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import io.papermc.paper.entity.TeleportFlag;
import java.lang.foreign.MemorySegment;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import org.bukkit.Location;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.openbukkit.abi.SoulCore;
import org.openbukkit.abi.SoulEntities;
import org.openbukkit.abi.SoulPlayers;
import org.openbukkit.jvm.Native;

/**
 * What {@code Entity.teleport} does on the server: the motion ends unless a flag keeps it, what
 * rides the entity comes along, and an entity may go to another world.
 */
final class Teleports {
    private Teleports() {}

    /** The flags that keep motion: the only ones that count across worlds. */
    static final int VELOCITY = SoulEntities.TELEPORT_FLAG_VELOCITY_X
            | SoulEntities.TELEPORT_FLAG_VELOCITY_Y
            | SoulEntities.TELEPORT_FLAG_VELOCITY_Z
            | SoulEntities.TELEPORT_FLAG_VELOCITY_ROTATION;

    private static int bit(TeleportFlag.Relative flag) {
        return switch (flag) {
            case VELOCITY_X -> SoulEntities.TELEPORT_FLAG_VELOCITY_X;
            case VELOCITY_Y -> SoulEntities.TELEPORT_FLAG_VELOCITY_Y;
            case VELOCITY_Z -> SoulEntities.TELEPORT_FLAG_VELOCITY_Z;
            case VELOCITY_ROTATION -> SoulEntities.TELEPORT_FLAG_VELOCITY_ROTATION;
            case POSITION_X -> SoulEntities.TELEPORT_FLAG_POSITION_X;
            case POSITION_Y -> SoulEntities.TELEPORT_FLAG_POSITION_Y;
            case POSITION_Z -> SoulEntities.TELEPORT_FLAG_POSITION_Z;
        };
    }

    /** The host's flags ({@code teleport_flag}) of Paper's; the entity states have none. */
    static int bits(TeleportFlag... flags) {
        int bits = 0;
        for (TeleportFlag flag : flags) {
            if (flag instanceof TeleportFlag.Relative r) bits |= bit(r);
        }
        return bits;
    }

    /** Paper's relative flags of the host's. */
    static Set<TeleportFlag.Relative> relatives(int bits) {
        Set<TeleportFlag.Relative> set = EnumSet.noneOf(TeleportFlag.Relative.class);
        for (TeleportFlag.Relative flag : TeleportFlag.Relative.values()) {
            if ((bits & bit(flag)) != 0) set.add(flag);
        }
        return set;
    }

    /** Teleports {@code e} within its world; an older host knows no flags. */
    static int within(Native.Scratch s, VEntity e, MemorySegment to, int flags) {
        if (SoulEntities.hostMinor() < 24) flags &= ~SoulEntities.TELEPORT_FLAG_VEHICLE;
        VehicleEvents.moved(e.uuid);
        return flags != 0 && SoulEntities.hostMinor() >= 23
                ? SoulEntities.teleport_with(Ctx.current(), s.uuid(e.uuid), to, flags)
                : SoulEntities.teleport(Ctx.current(), s.uuid(e.uuid), to);
    }

    /** Moves {@code e} to another world at once; an older host moves only players, without flags. */
    static int moveNow(Native.Scratch s, VEntity e, MemorySegment to, int flags) {
        if (SoulEntities.hostMinor() >= 23 && (flags != 0 || !(e instanceof Player))) {
            return SoulEntities.move_now(Ctx.current(), s.uuid(e.uuid), to, flags);
        }
        return e instanceof Player
                ? SoulPlayers.move_now(Ctx.current(), s.uuid(e.uuid), to)
                : SoulCore.STATUS_UNSUPPORTED;
    }

    /**
     * Teleports {@code e}, not a player, whose event went through. What rides it fires its own
     * events: a rider whose event is cancelled stays behind when the world changes, else it
     * keeps riding.
     */
    static boolean move(VEntity e, Location to, PlayerTeleportEvent.TeleportCause cause, int flags) {
        Location from = e.getLocation();
        boolean crossWorld = to.getWorld() != from.getWorld();
        if (crossWorld) {
            if (SoulEntities.hostMinor() < 23 || !(to.getWorld() instanceof VWorld)) return false;
            flags &= VELOCITY;
        }
        List<Entity> riders = new ArrayList<>();
        // Within a world the riders come along by themselves: only their events need them
        if (crossWorld
                || Events.listens(PlayerTeleportEvent.class)
                || Events.listens(org.bukkit.event.entity.EntityTeleportEvent.class)) {
            riderEvents(e, from, to, cause, flags, crossWorld, riders);
        }
        int world = ((VWorld) from.getWorld()).id;
        int status;
        if (crossWorld) {
            status = moveWithRiders(e, to, world, flags);
        } else {
            var s = Native.scratch();
            status = within(s, e, EntityApi.location(s, to, world), flags);
        }
        if (crossWorld && status == SoulCore.STATUS_WRONG_OWNER) {
            return defer(e, to, flags);
        }
        if (status != SoulCore.STATUS_OK) return false;
        if (crossWorld) arrived(e, riders);
        return true;
    }

    /**
     * {@link #moveNow} of a vehicle whose riders had their events here: a newer server fires the
     * players' once more, for native plugins, and Java plugins must not see them twice.
     * A teleport of such a player by a native plugin's handler during the call is silent too.
     */
    private static int moveWithRiders(VEntity e, Location to, int world, int flags) {
        List<VPlayer> asked = new ArrayList<>();
        ridingPlayers(e, asked);
        asked.removeIf(player -> player.localTeleport);
        for (VPlayer player : asked) player.localTeleport = true;
        try {
            // Taken after the riders are read: their calls use the same scratch memory
            var s = Native.scratch();
            return moveNow(s, e, EntityApi.location(s, to, world), flags);
        } finally {
            for (VPlayer player : asked) player.localTeleport = false;
        }
    }

    private static void ridingPlayers(Entity vehicle, List<VPlayer> into) {
        for (Entity rider : vehicle.getPassengers()) {
            if (rider instanceof VPlayer player) into.add(player);
            ridingPlayers(rider, into);
        }
    }

    /** The facades plugins hold answer with the new world at once. */
    private static void arrived(VEntity e, List<Entity> riders) {
        e.getLocation();
        for (Entity rider : riders) {
            if (VEntityBase.there(rider)) rider.getLocation();
        }
    }

    private static void riderEvents(
            Entity vehicle,
            Location from,
            Location to,
            PlayerTeleportEvent.TeleportCause cause,
            int flags,
            boolean crossWorld,
            List<Entity> riders) {
        for (Entity rider : vehicle.getPassengers()) {
            if (rider instanceof VEntity v && v.packetOnly()) continue;
            Location seat = VehicleEvents.seated(rider.getUniqueId());
            Location at = seat != null ? seat : rider.getLocation();
            Location goes = to.clone().add(at.getX() - from.getX(), at.getY() - from.getY(), at.getZ() - from.getZ());
            goes.setYaw(to.getYaw() + (at.getYaw() - from.getYaw()));
            goes.setPitch(to.getPitch() + (at.getPitch() - from.getPitch()));
            boolean goesAlong;
            if (rider instanceof Player p) {
                goesAlong = !Events.listens(PlayerTeleportEvent.class)
                        || ApiEvents.call(new PlayerTeleportEvent(p, at, goes, cause, relatives(flags)));
            } else {
                goesAlong = ApiEvents.teleport(rider, goes) != null;
            }
            if (goesAlong) {
                riders.add(rider);
                riderEvents(rider, at, goes, cause, flags, crossWorld, riders);
            } else if (crossWorld) {
                rider.leaveVehicle();
            }
        }
    }

    /**
     * A change of world asked for where the server cannot move the entity between worlds (an
     * event handler on a world's owner) runs at the next safe point, as a player's does
     * ({@link VPlayer}).
     */
    private static boolean defer(VEntity e, Location to, int flags) {
        Location target = to.clone();
        try {
            Layer.server.scheduler.onMain(() -> {
                if (!e.there() || e.getLocation().getWorld() == target.getWorld()) return;
                List<Entity> riders = e.getPassengers();
                if (moveWithRiders(e, target, ((VWorld) e.getWorld()).id, flags) == SoulCore.STATUS_OK) {
                    arrived(e, riders);
                } else {
                    Layer.server
                            .getLogger()
                            .warning("The world change of " + e.getUniqueId() + " to "
                                    + target.getWorld().getName() + " was refused at the next tick");
                }
            });
        } catch (RuntimeException x) {
            return false;
        }
        return true;
    }
}

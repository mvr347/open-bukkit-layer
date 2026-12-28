// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.JAVA_INT;

import com.destroystokyo.paper.event.player.PlayerPostRespawnEvent;
import java.lang.foreign.MemorySegment;
import java.util.Set;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.event.EventPriority;
import org.bukkit.event.entity.ArrowBodyCountChangeEvent;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.event.player.PlayerRespawnEvent.RespawnReason;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.openbukkit.abi.SoulCore;
import org.openbukkit.abi.SoulEvents;
import org.openbukkit.jvm.Native;

/**
 * A respawn as on Paper: {@code PlayerRespawnEvent} for the dead player, still where it died, before
 * the server places it anywhere, then the new player's {@code ArrowBodyCountChangeEvent}, {@code
 * PlayerChangedWorldEvent} and {@code PlayerPostRespawnEvent}. A server that does not ask for the
 * place (events before 1.45) reports the respawn only: the player is teleported then.
 */
final class RespawnEvents {
    private RespawnEvents() {}

    /** Whether the server asks where a player respawns. */
    private static final boolean ASKED = NativeProps.hasEvents45() && fires(SoulEvents.EVENT_PLAYER_RESPAWN_LOCATION);

    /** The native event behind {@code PlayerRespawnEvent}. */
    static final int KIND = ASKED ? SoulEvents.EVENT_PLAYER_RESPAWN_LOCATION : SoulEvents.EVENT_PLAYER_RESPAWN;

    /**
     * Both events of a respawn go together: the one after it tells what the choice of the place knew.
     * A teleport needs the choice too: only a player that leaves the End by itself has one.
     */
    static void imply(Set<Integer> kinds) {
        if (ASKED && kinds.contains(SoulEvents.EVENT_PLAYER_TELEPORT)) {
            kinds.add(KIND);
        }
        if (kinds.contains(SoulEvents.EVENT_PLAYER_RESPAWN) || kinds.contains(KIND)) {
            kinds.add(KIND);
            kinds.add(SoulEvents.EVENT_PLAYER_RESPAWN);
        }
    }

    private static boolean fires(int kind) {
        boolean[] found = new boolean[1];
        Native.forEach(
                sink -> SoulEvents.fired_kinds(Native.plugin, sink), k -> found[0] |= k.get(JAVA_INT, 0) == kind);
        return found[0];
    }

    /** What the choice of the place knew, kept on the player for the events after the respawn. */
    record Choice(boolean bed, boolean anchor, boolean missing, RespawnReason reason, Location place) {}

    /** Whether a portal at {@code from} is the End's way out. */
    static boolean isEnd(Location from) {
        return from != null && from.getWorld() != null && from.getWorld().getEnvironment() == World.Environment.THE_END;
    }

    /**
     * The cause of a teleport through an End portal at {@code from}, as Paper: a player leaves the End
     * by a respawn, whose teleport names none, but one that rides out goes with its vehicle's.
     */
    static PlayerTeleportEvent.TeleportCause endPortal(VPlayer player, Location from) {
        boolean respawns = player.leavesEnd || !ASKED;
        player.leavesEnd = false;
        return isEnd(from) && respawns
                ? PlayerTeleportEvent.TeleportCause.UNKNOWN
                : PlayerTeleportEvent.TeleportCause.END_PORTAL;
    }

    /** The server asks where a player respawns. */
    static Events.State place(MemorySegment e) {
        VPlayer player = Layer.server.players.get(Events.uuid(e, SoulEvents.RespawnLocationEvent.player));
        if (player == null) {
            return null;
        }
        RespawnReason reason = switch (e.get(JAVA_INT, SoulEvents.RespawnLocationEvent.reason)) {
            case SoulEvents.RESPAWN_REASON_END_PORTAL -> RespawnReason.END_PORTAL;
            case SoulEvents.RESPAWN_REASON_PLUGIN -> RespawnReason.PLUGIN;
            default -> RespawnReason.DEATH;
        };
        Choice choice = new Choice(
                e.get(JAVA_INT, SoulEvents.RespawnLocationEvent.bed) != 0,
                e.get(JAVA_INT, SoulEvents.RespawnLocationEvent.anchor) != 0,
                e.get(JAVA_INT, SoulEvents.RespawnLocationEvent.missing) != 0,
                reason,
                Events.location(e, SoulEvents.RespawnLocationEvent.location));
        player.respawning = choice;
        player.leavesEnd = reason == RespawnReason.END_PORTAL;
        return Events.listens(PlayerRespawnEvent.class) ? new Place(e, player, choice) : null;
    }

    private static final class Place extends Events.State {
        private final VPlayer player;
        private final PlayerRespawnEvent event;
        private Location at;

        private Place(MemorySegment e, VPlayer player, Choice choice) {
            super(e);
            this.player = player;
            at = choice.place;
            event = new PlayerRespawnEvent(
                    player, at.clone(), choice.bed, choice.anchor, choice.missing, choice.reason);
        }

        @Override
        void stage(EventPriority p) {
            Layer.server.pluginManager.call(event, p);
            Location to = event.getRespawnLocation();
            if (!to.equals(at)) {
                at = to;
                Events.writeLocation(header, SoulEvents.RespawnLocationEvent.location, to);
                Choice c = player.respawning;
                if (c != null) {
                    player.respawning = new Choice(c.bed, c.anchor, c.missing, c.reason, to);
                }
            }
        }
    }

    /** A player respawned. */
    static Events.State done(MemorySegment e) {
        VPlayer player = Layer.server.players.get(Events.uuid(e, SoulEvents.PlayerWorldEvent.player));
        if (player == null) {
            return null;
        }
        // Vanilla's respawn takes the player out of the player list and adds the new one at its end
        Layer.server.joinOrder.remove(player);
        Layer.server.joinOrder.add(player);
        player.arrived();
        Respawned r = ASKED ? new Respawned(e, player) : new Late(e, player);
        player.resetCompassTarget();
        return r;
    }

    private static class Respawned extends Events.State {
        final VPlayer player;
        final Location at;
        /** The world the player died in; null when it is gone. */
        final VWorld died;

        private Choice choice;

        Respawned(MemorySegment e, VPlayer player) {
            super(e);
            this.player = player;
            died = Events.world(e, SoulEvents.PlayerWorldEvent.from);
            VWorld world = Events.world(e, SoulEvents.PlayerWorldEvent.to + SoulCore.Location.world);
            if (world != null) {
                player.world = world;
            }
            at = player.getLocation();
            choice = player.respawning;
            player.respawning = null;
        }

        @Override
        void stage(EventPriority p) {}

        @Override
        void done() {
            // Paper: the new player entity starts without arrows in its body, then the respawn is done.
            if (Events.listens(ArrowBodyCountChangeEvent.class)) {
                Layer.server.pluginManager.fire(new ArrowBodyCountChangeEvent(player, 0, 0, true));
            }
            if (ASKED && died != null && died != player.world && Events.listens(PlayerChangedWorldEvent.class)) {
                Layer.server.pluginManager.fire(new PlayerChangedWorldEvent(player, died));
            }
            if (Events.listens(PlayerPostRespawnEvent.class)) {
                Choice c = choice == null ? new Choice(false, false, false, RespawnReason.DEATH, at) : choice;
                Layer.server.pluginManager.fire(
                        new PlayerPostRespawnEvent(player, c.place.clone(), c.bed, c.anchor, c.missing, c.reason));
            }
        }

        /** Where the listeners sent the player, for the event after the respawn. */
        final void sent(Location to) {
            choice = new Choice(false, false, false, RespawnReason.DEATH, to);
        }
    }

    /** On a server that does not ask: {@code PlayerRespawnEvent} once the player is back, which a teleport moves. */
    private static final class Late extends Respawned {
        private final PlayerRespawnEvent event;
        /** Where the player died; null when that world is gone. */
        private final Location diedAt;

        private Late(MemorySegment e, VPlayer player) {
            super(e, player);
            Location last = died == null ? null : player.getLastDeathLocation();
            diedAt =
                    died == null ? null : last != null && died.equals(last.getWorld()) ? last : died.getSpawnLocation();
            event = new PlayerRespawnEvent(player, at.clone(), false, false, false, RespawnReason.DEATH);
        }

        @Override
        void stage(EventPriority p) {
            if (diedAt == null) {
                Layer.server.pluginManager.call(event, p);
                return;
            }
            // Paper: the event's player is the dead one, still where it died (world plugins pick
            // the respawn world from its world).
            player.movedOnGround = player.isOnGround();
            player.movedFrom = diedAt;
            player.diedAt = diedAt;
            try {
                Layer.server.pluginManager.call(event, p);
            } finally {
                player.movedFrom = null;
                player.diedAt = null;
            }
        }

        @Override
        void done() {
            if (!event.getRespawnLocation().equals(at)) {
                player.teleport(event.getRespawnLocation(), PlayerTeleportEvent.TeleportCause.PLUGIN);
            }
            sent(event.getRespawnLocation());
            super.done();
        }
    }
}

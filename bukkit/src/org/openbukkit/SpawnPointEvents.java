// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_INT;

import com.destroystokyo.paper.event.player.PlayerSetSpawnEvent;
import java.lang.foreign.MemorySegment;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import net.kyori.adventure.text.Component;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.player.PlayerSpawnChangeEvent;
import org.openbukkit.abi.SoulCore;
import org.openbukkit.abi.SoulEvents;

/**
 * The events of a player's respawn point about to be set, as Paper's {@code
 * ServerPlayer.setRespawnPosition} calls them: {@code PlayerSpawnChangeEvent}, then {@code
 * PlayerSetSpawnEvent}, which starts with what the first one left and decides.
 */
@SuppressWarnings("deprecation")
final class SpawnPointEvents {
    private static final Component TOLD = Component.translatable("block.minecraft.set_spawn");

    private final PlayerSpawnChangeEvent change;
    private final PlayerSetSpawnEvent set;
    /** What {@link #set} started with. */
    private Location handed;

    private boolean handedForced;

    private SpawnPointEvents(
            Player player, PlayerSetSpawnEvent.Cause cause, Location at, boolean forced, boolean notify) {
        // the older event calls a respawn without its bed a reset
        var why = cause == PlayerSetSpawnEvent.Cause.PLAYER_RESPAWN
                ? PlayerSpawnChangeEvent.Cause.RESET
                : PlayerSpawnChangeEvent.Cause.valueOf(cause.name());
        change = new PlayerSpawnChangeEvent(player, at, forced, why);
        set = new PlayerSetSpawnEvent(player, cause, at, forced, notify, notify ? TOLD : null);
        handed = copy(at);
        handedForced = forced;
    }

    private static Location copy(Location at) {
        return at == null ? null : at.clone();
    }

    /** {@link #change} is done: {@link #set} starts with it. */
    private void hand() {
        set.setLocation(change.getNewSpawn());
        set.setForced(change.isForced());
        set.setCancelled(change.isCancelled());
        handed = copy(change.getNewSpawn());
        handedForced = change.isForced();
    }

    /** The point the events leave; null for the one they were asked about. */
    Location location() {
        return Objects.equals(set.getLocation(), handed) ? change.getNewSpawn() : set.getLocation();
    }

    boolean forced() {
        return set.isForced() == handedForced ? change.isForced() : set.isForced();
    }

    /** What the player is told; null for nothing. */
    Component told() {
        return location() != null && set.willNotifyPlayer() ? set.getNotification() : null;
    }

    /** A plugin sets the point {@code at} (null: clears it); null when the events cancel it. */
    static SpawnPointEvents call(Player player, Location at, boolean forced) {
        var events = new SpawnPointEvents(player, PlayerSetSpawnEvent.Cause.PLUGIN, at, forced, false);
        if (Events.listens(PlayerSpawnChangeEvent.class)) {
            events.change.callEvent();
            events.hand();
        }
        if (Events.listens(PlayerSetSpawnEvent.class)) {
            events.set.callEvent();
        }
        return events.set.isCancelled() ? null : events;
    }

    /**
     * {@code PLAYER_SPAWN_CHANGE}: the player uses a bed or anchor, a command or a native plugin
     * sets its point, or it respawns without the bed or anchor of its point. A point that is
     * cleared has no location.
     */
    static Events.State create(MemorySegment e, VPlayer player, VWorld world) {
        List<Event> fired = new ArrayList<>(2);
        boolean known = NativeProps.hasEvents81();
        boolean cleared = NativeProps.hasEvents87() && e.get(JAVA_INT, SoulEvents.PlayerBlockEvent.spawn_cleared) != 0;
        Location at = cleared
                ? null
                : known
                        ? Events.location(e, SoulEvents.PlayerBlockEvent.spawn)
                        : WorldEvents.block(world, WorldEvents.pos(e, SoulEvents.PlayerBlockEvent.pos))
                                .getLocation();
        PlayerSetSpawnEvent.Cause cause =
                switch (known ? e.get(JAVA_INT, SoulEvents.PlayerBlockEvent.spawn_cause) : -1) {
                    case -1 ->
                        at.getBlock().getType() == Material.RESPAWN_ANCHOR
                                ? PlayerSetSpawnEvent.Cause.RESPAWN_ANCHOR
                                : PlayerSetSpawnEvent.Cause.BED;
                    case SoulEvents.SPAWN_CHANGE_CAUSE_BED -> PlayerSetSpawnEvent.Cause.BED;
                    case SoulEvents.SPAWN_CHANGE_CAUSE_RESPAWN_ANCHOR -> PlayerSetSpawnEvent.Cause.RESPAWN_ANCHOR;
                    case SoulEvents.SPAWN_CHANGE_CAUSE_COMMAND -> PlayerSetSpawnEvent.Cause.COMMAND;
                    case SoulEvents.SPAWN_CHANGE_CAUSE_RESPAWN -> PlayerSetSpawnEvent.Cause.PLAYER_RESPAWN;
                    case SoulEvents.SPAWN_CHANGE_CAUSE_OTHER -> PlayerSetSpawnEvent.Cause.PLUGIN;
                    default -> PlayerSetSpawnEvent.Cause.UNKNOWN;
                };
        boolean forced = known && !cleared && e.get(JAVA_INT, SoulEvents.PlayerBlockEvent.spawn_forced) != 0;
        boolean notify = !known || e.get(JAVA_INT, SoulEvents.PlayerBlockEvent.spawn_notify) != 0;
        var events = new SpawnPointEvents(player, cause, at, forced, notify);
        if (Events.listens(PlayerSpawnChangeEvent.class)) {
            fired.add(events.change);
        }
        if (Events.listens(PlayerSetSpawnEvent.class)) {
            fired.add(events.set);
        }
        if (fired.isEmpty()) {
            return null;
        }
        Location first = copy(at);
        var fire = new EventStates.Fire(e, fired, null).inTurn().lastDecides().beginning(event -> {
            if (event == events.set && fired.size() > 1) {
                events.hand();
            }
        });
        return known ? fire.then(() -> events.write(e, first, forced)) : fire;
    }

    /** Writes what the events changed into the server's record. */
    private void write(MemorySegment e, Location first, boolean was) {
        Location to = location();
        Component told = told();
        e.set(JAVA_INT, SoulEvents.PlayerBlockEvent.spawn_notify, told == null ? 0 : 1);
        if (told != null && !told.equals(TOLD)) {
            Events.setText(
                    e.get(ADDRESS, SoulEvents.PlayerBlockEvent.spawn_message_out),
                    Texts.json(told),
                    SoulCore.TEXT_FORMAT_JSON);
        }
        if (NativeProps.hasEvents87() && (to == null) != (first == null)) {
            e.set(JAVA_INT, SoulEvents.PlayerBlockEvent.spawn_cleared, to == null ? 1 : 0);
        }
        if (to == null) {
            return;
        }
        if (first == null || forced() != was) {
            e.set(JAVA_INT, SoulEvents.PlayerBlockEvent.spawn_forced, forced() ? 1 : 0);
        }
        if (!to.equals(first) && to.getWorld() instanceof VWorld) {
            Events.writeLocation(e, SoulEvents.PlayerBlockEvent.spawn, to);
        }
    }
}

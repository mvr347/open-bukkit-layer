package org.openbukkit;

import java.lang.foreign.MemorySegment;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import net.kyori.adventure.text.Component;
import org.bukkit.entity.Player;
import org.openbukkit.abi.SoulPlayers;
import org.openbukkit.jvm.Native;

/**
 * Players the server placed whose join event is still to come: from their {@code
 * EntityAddToWorldEvent} on they are online for the plugins, as on Paper.
 */
final class ArrivingPlayers {
    private ArrivingPlayers() {}

    /** A player that is online, and the kick message of its join checks (null when they let it in). */
    record Arrived(VPlayer player, Component denied) {}

    private static final Map<UUID, Arrived> BEFORE_JOIN = new ConcurrentHashMap<>();

    /**
     * The player {@code id} of an arrival: one that joins gets online here. Null when it is none of
     * the server's players.
     */
    static Player placed(UUID id) {
        VPlayer online = Layer.server.players.get(id);
        if (online != null) {
            return online;
        }
        MemorySegment uuid = Native.scratch().uuid(id);
        String name = Native.readString(buf -> SoulPlayers.name(Native.plugin, uuid, buf));
        if (name == null) {
            return null;
        }
        Arrived arrived = arrive(id, name, WorldEvents.contextWorld());
        BEFORE_JOIN.put(id, arrived);
        return arrived.player();
    }

    /** The player of a join event, online since its arrival or from now on. */
    static Arrived joins(UUID id, String name, VWorld world) {
        Arrived before = BEFORE_JOIN.remove(id);
        return before != null && Layer.server.players.get(id) == before.player() ? before : arrive(id, name, world);
    }

    private static Arrived arrive(UUID id, String name, VWorld world) {
        Component denied = ClientEvents.joinChecks(id, name);
        VScheduler.joinBegins(id);
        VPlayer player = Layer.server.joined(id, name, world);
        try {
            player.getLocation();
        } catch (RuntimeException ex) {
            // not readable here; the first move tells it
        }
        player.joinCompass();
        return new Arrived(player, denied);
    }
}

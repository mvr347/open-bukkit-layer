// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.event.player.PlayerTeleportEvent;

/**
 * A bot plugin's player that Soulshale places at its world's next phase boundary: {@code placeNewPlayer}
 * in an event in the middle of the world's step, which cannot have the whole world before it returns. Its
 * player object answers from the data it was placed with until it joins, and keeps the writes made
 * meanwhile (a teleport, a game mode), made after its join event as they are made after Paper's.
 */
final class FakeSpawn {
    private volatile Location at;
    private volatile boolean moved;
    private volatile GameMode mode;

    FakeSpawn(Location at) {
        this.at = at;
    }

    /** An online player, else a player that waits to be placed; null for others. */
    static VPlayer player(java.util.UUID id) {
        VPlayer p = Layer.server.players.get(id);
        if (p == null && Layer.server.joining(id) instanceof VPlayer j && j.placing != null) {
            return j;
        }
        return p;
    }

    /** The data of {@code player} while it waits to be placed, null when it does not. */
    static FakeSpawn of(VPlayer player) {
        FakeSpawn s = player.placing;
        return s != null && !player.isOnline() ? s : null;
    }

    Location location() {
        return at.clone();
    }

    void teleport(Location to) {
        Location target = to.clone();
        if (target.getWorld() == null) {
            target.setWorld(at.getWorld());
        }
        at = target;
        moved = true;
    }

    GameMode gameMode() {
        GameMode m = mode;
        return m != null ? m : org.bukkit.Bukkit.getDefaultGameMode();
    }

    void setGameMode(GameMode mode) {
        this.mode = mode;
    }

    /** The player joined: the writes made while it waited, after its join event. */
    static void joined(VPlayer player) {
        FakeSpawn s = player.placing;
        if (s == null) {
            return;
        }
        player.placing = null;
        if (s.moved) {
            player.teleport(s.at, PlayerTeleportEvent.TeleportCause.PLUGIN);
        }
        if (s.mode != null) {
            player.setGameMode(s.mode);
        }
    }
}

// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_BYTE;
import static java.lang.foreign.ValueLayout.JAVA_LONG;

import java.lang.foreign.MemorySegment;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.openbukkit.abi.SoulCore;
import org.openbukkit.abi.SoulPlayers;
import org.openbukkit.abi.SoulSlots;
import org.openbukkit.jvm.Native;

/** The saved data of a player as uncompressed NBT with a named root, in the current format. */
final class SavedPlayer {
    private SavedPlayer() {}

    /**
     * Orders the saves of plugins and their end. Worlds take it too: under it, only a change with
     * keys that leave the data reads the player's file.
     */
    private static final Object SAVES = new Object();

    /**
     * What plugins saved of players that just left while the server still saves them: it would refuse
     * them, and its own save would undo them. They follow that save ({@link #closed}); every read has
     * them already. Changed under {@link #SAVES}.
     */
    private static final Map<UUID, List<Change>> WAITING = new ConcurrentHashMap<>();

    /** Top-level keys of a player's data that replace those it has, and keys that leave it. */
    private record Change(byte[] nbt, List<String> gone) {
        /** Makes it in {@code data}. */
        void in(Map<String, Object> data) {
            data.keySet().removeAll(gone);
            data.putAll(BinaryNbt.read(nbt));
        }
    }

    /** The server took what waited for the last time ({@link #stop}). */
    private static boolean stopped;

    /**
     * The player's data; null when it has none. Of one that just left and that the server still saves,
     * it is what it is saved with ({@link OfflineStats#leaving}) and what plugins saved since: a plugin
     * may keep what it reads and save it later, which must not bring back an older state.
     */
    static byte[] read(UUID player) {
        Map<String, Object> data = leaving(player);
        return data == null ? stored(player) : BinaryNbt.write(data);
    }

    /** {@link #read} as values. */
    static Map<String, Object> data(UUID player) {
        Map<String, Object> data = leaving(player);
        if (data != null) return data;
        byte[] stored = stored(player);
        return stored == null ? null : BinaryNbt.read(stored);
    }

    /** The data of a player the server still saves; null for every other one. */
    private static Map<String, Object> leaving(UUID player) {
        VPlayerProps.Left left;
        List<Change> later;
        synchronized (SAVES) {
            settled(player);
            left = OfflineStats.leaving(player);
            later = List.copyOf(WAITING.getOrDefault(player, List.of()));
        }
        boolean known = left != null && left.nbt() != null;
        if (!known && later.isEmpty()) return null;
        byte[] before = stored(player);
        Map<String, Object> last = before == null ? new HashMap<>() : BinaryNbt.read(before);
        Map<String, Object> data = known ? left.saved() : last;
        for (String key : SERVER_KEYS) {
            if (last.get(key) instanceof Object value) data.putIfAbsent(key, value);
        }
        for (Change change : later) {
            change.in(data);
        }
        return data;
    }

    /** Its name and when it was here: the server writes them with a save, the live player has none. */
    private static final List<String> SERVER_KEYS = List.of("bukkit", "Paper");

    private static byte[] stored(UUID player) {
        var s = Native.scratch();
        return Ctx.found(SoulPlayers.saved_data(Native.plugin, s.uuid(player), Native.sink(s)), "saved player data")
                ? Native.sunkBytes()
                : null;
    }

    /**
     * Replaces the top-level keys of an offline player's data by those of {@code nbt} and removes the
     * keys {@code gone}, for one that is still being saved right after that save. False when the player
     * is online or joins, or the server has stopped.
     */
    static boolean merge(UUID player, byte[] nbt, List<String> gone) {
        Change change = new Change(nbt, gone);
        synchronized (SAVES) {
            // Twice: the server may let go of the player between its refusal and the look at it.
            for (int i = 0; i < 2; i++) {
                if (settled(player) && store(player, change)) return true;
                if (!stopped && OfflineStats.leaving(player) != null) {
                    List<Change> all = WAITING.computeIfAbsent(player, p -> new ArrayList<>());
                    all.add(change);
                    if (all.size() == 1) later(player);
                    return true;
                }
            }
            return false;
        }
    }

    /** Players whose file a plugin replaced while they join: the server may have read it already. */
    private static final java.util.Set<UUID> REPLACED = ConcurrentHashMap.newKeySet();

    /**
     * A plugin replaces the player's file itself ({@code NmsHost.playerFileReplaced}). True when the
     * server took the data: a save of the player it may still write would undo a change of the file.
     */
    static boolean replaced(UUID player, byte[] nbt, List<String> gone) {
        if (merge(player, nbt, gone)) return true;
        if (!Layer.server.players.containsKey(player) && Layer.server.joining(player) != null) REPLACED.add(player);
        return false;
    }

    /** Makes the waiting saves as soon as they can be made, if no {@link #closed} comes for the player. */
    private static void later(UUID player) {
        Layer.server.scheduler.betweenTicks(() -> {
            if (!closed(player)) Layer.server.scheduler.onMain(() -> later(player));
        });
    }

    /**
     * Gives the server the waiting saves of a player it has saved and let go of, before the player can
     * join again and read its data. False while the server still has the player.
     */
    static boolean closed(UUID player) {
        synchronized (SAVES) {
            OfflineStats.leaving(player); // a join from now on is another session
            return settled(player);
        }
    }

    /** Whether no save waits any more, after trying to make them in their order. */
    private static boolean settled(UUID player) {
        List<Change> all = WAITING.get(player);
        if (all == null) return true;
        while (!all.isEmpty()) {
            try {
                if (!store(player, all.getFirst())) return false;
            } catch (RuntimeException e) {
                lost(player, e.getMessage());
            }
            all.removeFirst();
        }
        WAITING.remove(player);
        return true;
    }

    /** The player is in the world with the data it joined with, which would be saved over what waits. */
    static void joined(VPlayer joined) {
        UUID player = joined.getUniqueId();
        if (REPLACED.remove(player)) joined.loadData();
        if (!WAITING.containsKey(player)) return;
        synchronized (SAVES) {
            if (WAITING.remove(player) != null) lost(player, "the player joined before the server took it");
        }
    }

    /** The server stops: no tick comes that would make the waiting saves. */
    static void stop() {
        synchronized (SAVES) {
            stopped = true;
            for (UUID player : WAITING.keySet()) {
                if (!settled(player)) lost(player, "the server did not take it");
            }
        }
    }

    private static void lost(UUID player, String why) {
        Native.log(SoulCore.LOG_LEVEL_WARN, "Player data a plugin changed of " + player + " not saved: " + why);
    }

    /** What a server without {@code replace_record} takes for none of a key that leaves the data. */
    private static final Map<String, Object> NONE = Map.of(
            "equipment", Map.of(),
            "ShoulderEntityLeft", Map.of(),
            "ShoulderEntityRight", Map.of(),
            "active_effects", List.of(),
            "Tags", List.of());

    /** Whether the server took the change of the player's data. */
    private static boolean store(UUID player, Change change) {
        if (change.gone.isEmpty()) return saved(player, change.nbt);
        Map<String, Object> data = before(player);
        if (data != null && java.util.Collections.disjoint(data.keySet(), change.gone)) {
            return saved(player, change.nbt);
        }
        if (data != null && SoulPlayers.hostMinor() >= 39) {
            change.in(data);
            var s = Native.scratch();
            int status = SoulPlayers.replace_record(
                    Native.plugin, s.uuid(player), SoulSlots.PLAYER_RECORD_DATA, bytes(s, BinaryNbt.write(data)));
            if (status == SoulCore.STATUS_WRONG_PHASE) return false;
            if (status == SoulCore.STATUS_OK) return true;
            // a record that is not whole: its keys can still be replaced
        }
        Map<String, Object> keys = BinaryNbt.read(change.nbt);
        for (String key : change.gone) {
            if (NONE.get(key) instanceof Object none) keys.put(key, none);
        }
        return saved(player, BinaryNbt.write(keys));
    }

    /** The data a change is made to; null for none and for one that cannot be read. */
    private static Map<String, Object> before(UUID player) {
        try {
            byte[] stored = stored(player);
            return stored == null ? null : BinaryNbt.read(stored);
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static boolean saved(UUID player, byte[] nbt) {
        var s = Native.scratch();
        int status = SoulPlayers.save_data(Native.plugin, s.uuid(player), bytes(s, nbt));
        if (status == SoulCore.STATUS_WRONG_PHASE) {
            return false;
        }
        Ctx.check(status, "save_data");
        return true;
    }

    private static MemorySegment bytes(Native.Scratch s, byte[] nbt) {
        MemorySegment data = s.alloc(Math.max(nbt.length, 1));
        MemorySegment.copy(nbt, 0, data, JAVA_BYTE, 0, nbt.length);
        MemorySegment bytes = s.alloc(SoulCore.Bytes.SIZE);
        bytes.set(ADDRESS, SoulCore.Bytes.ptr, data);
        bytes.set(JAVA_LONG, SoulCore.Bytes.len, nbt.length);
        return bytes;
    }
}

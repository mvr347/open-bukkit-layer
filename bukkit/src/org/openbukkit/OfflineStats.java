// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import java.io.IOException;
import java.lang.foreign.MemorySegment;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.IntUnaryOperator;
import org.openbukkit.abi.SoulCore;
import org.openbukkit.abi.SoulPlayers;
import org.openbukkit.abi.SoulSlots;
import org.openbukkit.jvm.Native;

/**
 * The statistics of players who are not online. The server reads and replaces the record (players
 * 1.39), so what still waits to be saved counts and the record is found where the server keeps it. An
 * older server has only the file {@code players/stats/<uuid>.json} (Vanilla's {@code
 * ServerStatsCounter}).
 */
final class OfflineStats {
    private OfflineStats() {}

    /** One change at a time: each replaces the whole record it read. */
    private static final Object CHANGE = new Object();

    private record Change(String criteria, IntUnaryOperator by) {}

    /**
     * The changes the server does not take yet, as it saves or loads the player's live state ({@link
     * #change}); every read has them already. Written under {@link #CHANGE}.
     */
    private static final Map<UUID, List<Change>> WAITING = new ConcurrentHashMap<>();

    /** A statistic, 0 for one the record does not name or a record nobody can read, as on Paper. */
    static int get(UUID player, String criteria) {
        if (!WAITING.containsKey(player)) {
            return saved(player, criteria);
        }
        synchronized (CHANGE) {
            return withWaiting(player, criteria);
        }
    }

    private static int withWaiting(UUID player, String criteria) {
        int value = saved(player, criteria);
        for (Change c : WAITING.getOrDefault(player, List.of())) {
            if (c.criteria.equals(criteria)) value = c.by.applyAsInt(value);
        }
        return value;
    }

    /**
     * What a player that just left is saved with, while the server still saves it: its record is the
     * one of the last save until then. Null for every other player.
     */
    static VPlayerProps.Left leaving(UUID id) {
        VPlayer player = Layer.server.leaver(id);
        VPlayerProps.Left left = player == null ? null : player.left;
        if (left != null && !listed(id)) {
            player.left = left = null;
        }
        return left;
    }

    /** The statistic a player that leaves is saved with, else the one of its record. */
    private static int saved(UUID player, String criteria) {
        VPlayerProps.Left left = leaving(player);
        if (left != null && left.records() != null) {
            return left.records().statistic(criteria);
        }
        JsonObject root;
        try {
            root = read(player);
        } catch (IOException | JsonParseException e) {
            Native.log(SoulCore.LOG_LEVEL_WARN, "Could not read the statistics of " + player + ": " + e.getMessage());
            return 0;
        }
        return root == null ? 0 : value(root, criteria);
    }

    /**
     * Changes a statistic. While the player joins or leaves, the server refuses it, as the player's live
     * state is saved over it: then it is made as soon as that is over, on the player if it is online.
     * Reads have it at once, as on Paper, whose record is changed when this returns.
     */
    static void change(UUID player, String criteria, IntUnaryOperator by) {
        VPlayer online;
        synchronized (CHANGE) {
            if (made(player) && changed(player, List.of(new Change(criteria, by)))) {
                return;
            }
            online = Layer.server.players.get(player);
            if (online == null) {
                var _ = by.applyAsInt(withWaiting(player, criteria)); // refuses what Paper refuses
                boolean first = !WAITING.containsKey(player);
                WAITING.computeIfAbsent(player, p -> new CopyOnWriteArrayList<>())
                        .add(new Change(criteria, by));
                if (first) later(player);
            }
        }
        // Not under the lock: another thread waits for the world here.
        if (online != null) online.changeStatistic(criteria, by);
    }

    private static void later(UUID player) {
        Layer.server.scheduler.onMain(() -> {
            VPlayer online = Layer.server.players.get(player);
            if (online != null) {
                joined(online);
            } else if (!made(player)) {
                later(player);
            }
        });
    }

    /** Makes the waiting changes of a player on its record; false while the server refuses them. */
    static boolean made(UUID player) {
        synchronized (CHANGE) {
            List<Change> all = WAITING.get(player);
            if (all == null) return true;
            try {
                if (!changed(player, all)) return false;
            } catch (RuntimeException e) {
                failed(player, e);
            }
            WAITING.remove(player);
            return true;
        }
    }

    /** The player is in the world, on its thread: it takes the changes that met its join. */
    static void joined(VPlayer player) {
        if (!WAITING.containsKey(player.getUniqueId())) return;
        synchronized (CHANGE) {
            List<Change> all = WAITING.get(player.getUniqueId());
            if (all == null) return;
            for (Change c : all) {
                try {
                    player.changeStatistic(c.criteria, c.by);
                } catch (RuntimeException e) {
                    failed(player.getUniqueId(), e);
                }
            }
            WAITING.remove(player.getUniqueId());
        }
    }

    /** The server stops: no tick comes that would make the waiting changes. */
    static void stop() {
        for (UUID player : WAITING.keySet()) {
            if (!made(player)) failed(player, new IllegalStateException("the server did not take them"));
        }
    }

    private static void failed(UUID player, RuntimeException e) {
        Native.log(SoulCore.LOG_LEVEL_WARN, "Could not change the statistics of " + player + ": " + e.getMessage());
    }

    /** Whether the changes are made; false while the server has the player. */
    private static boolean changed(UUID player, List<Change> changes) {
        // Before the record is read: a player that leaves is saved until the server lets go of it, and
        // a record read earlier would undo that save.
        if (served() && listed(player)) {
            return false;
        }
        JsonObject root;
        try {
            root = read(player);
        } catch (IOException | JsonParseException e) {
            throw new IllegalStateException("Could not read the statistics of " + player + ": " + e.getMessage(), e);
        }
        for (Change c : changes) {
            root = with(root, c.criteria, c.by.applyAsInt(root == null ? 0 : value(root, c.criteria)));
        }
        return write(player, root.toString());
    }

    private static boolean served() {
        return SoulPlayers.hostMinor() >= 39;
    }

    /** Whether the server lists the player as online. */
    private static boolean listed(UUID player) {
        var s = Native.scratch();
        MemorySegment info = s.alloc(SoulPlayers.PlayerInfo.SIZE);
        info.set(
                java.lang.foreign.ValueLayout.JAVA_INT, SoulPlayers.PlayerInfo.size, (int) SoulPlayers.PlayerInfo.SIZE);
        return SoulPlayers.info(Native.plugin, s.uuid(player), info) == SoulCore.STATUS_OK;
    }

    /** The record; null when the player has none. */
    private static JsonObject read(UUID player) throws IOException {
        String text;
        if (served()) {
            var s = Native.scratch();
            int status = SoulPlayers.saved_record(
                    Native.plugin, s.uuid(player), SoulSlots.PLAYER_RECORD_STATS, Native.sink(s));
            if (status == SoulCore.STATUS_NOT_FOUND) return null;
            if (status != SoulCore.STATUS_OK) throw new IOException("the server cannot read them (" + status + ")");
            text = new String(Native.sunkBytes(), StandardCharsets.UTF_8);
        } else {
            Path file = file(player);
            if (!Files.exists(file)) return null;
            text = Files.readString(file);
        }
        if (JsonParser.parseString(text) instanceof JsonObject root) return root;
        throw new JsonParseException("no JSON object");
    }

    /** Replaces the record; false while the server refuses it for a player that joins or leaves. */
    private static boolean write(UUID player, String text) {
        if (!served()) {
            Path file = file(player);
            try {
                Files.createDirectories(file.getParent());
                Files.writeString(file, text);
                return true;
            } catch (IOException e) {
                throw new IllegalStateException(
                        "Could not write the statistics of " + player + ": " + e.getMessage(), e);
            }
        }
        var s = Native.scratch();
        int status = SoulPlayers.replace_record(
                Native.plugin,
                s.uuid(player),
                SoulSlots.PLAYER_RECORD_STATS,
                EntityApi.bytes(s, text.getBytes(StandardCharsets.UTF_8)));
        if (status == SoulCore.STATUS_WRONG_PHASE) return false;
        Ctx.check(status, "OfflinePlayer.setStatistic");
        return true;
    }

    private static Path file(UUID player) {
        return Layer.server
                .getLevelDirectory()
                .resolve("players")
                .resolve("stats")
                .resolve(player + ".json");
    }

    /** {@code minecraft.custom:minecraft.jump} as the record's type and key ({@code minecraft:custom}, {@code minecraft:jump}). */
    private static String[] key(String criteria) {
        int colon = criteria.indexOf(':');
        return new String[] {
            criteria.substring(0, colon).replaceFirst("\\.", ":"),
            criteria.substring(colon + 1).replaceFirst("\\.", ":")
        };
    }

    static int value(JsonObject root, String criteria) {
        String[] k = key(criteria);
        return root.get("stats") instanceof JsonObject stats
                        && stats.get(k[0]) instanceof JsonObject type
                        && type.get(k[1]) instanceof JsonPrimitive v
                        && v.isNumber()
                ? v.getAsInt()
                : 0;
    }

    /**
     * The record with a statistic set, everything else as it was. Refuses one from before Minecraft
     * 1.13, whose statistics have other names: the server upgrades it when the player joins.
     */
    static JsonObject with(JsonObject record, String criteria, int value) {
        JsonObject root = record == null ? new JsonObject() : record;
        if (!root.isEmpty() && !(root.get("stats") instanceof JsonObject)) {
            throw new IllegalStateException("The statistics are of an old Minecraft version");
        }
        if (!root.has("DataVersion")) {
            root.addProperty("DataVersion", org.bukkit.Bukkit.getUnsafe().getDataVersion());
        }
        String[] k = key(criteria);
        child(child(root, "stats"), k[0]).addProperty(k[1], value);
        return root;
    }

    private static JsonObject child(JsonObject parent, String key) {
        if (parent.get(key) instanceof JsonObject o) {
            return o;
        }
        JsonObject o = new JsonObject();
        parent.add(key, o);
        return o;
    }
}

// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.*;

import java.io.File;
import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.MemorySegment;
import java.util.List;
import java.util.UUID;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Pig;
import org.openbukkit.abi.SoulCore;
import org.openbukkit.abi.SoulData;
import org.openbukkit.abi.SoulEntities;
import org.openbukkit.abi.SoulPlayers;
import org.openbukkit.abi.SoulScheduler;
import org.openbukkit.abi.SoulServer;
import org.openbukkit.abi.SoulWorlds;
import org.openbukkit.jvm.Native;

/**
 * Values the server has at hand are read from it alone: the host of this test has the properties of
 * entities and the pause of the empty server, and no saved data of an entity.
 */
final class SelfTestDirectReads {
    private SelfTestDirectReads() {}

    private static void check(boolean ok, String what) {
        if (!ok) throw new AssertionError(what);
    }

    private static final Arena ARENA = Arena.global();
    private static final UUID HOLDER = new UUID(1, 2);
    private static MemorySegment entities;
    private static MemorySegment server;
    private static MemorySegment data;
    private static MemorySegment worlds;
    private static MemorySegment players;
    private static MemorySegment scheduler;
    /** The record of statistics the server has: with what still waits to be saved. */
    private static String stats;
    /** Whether the server lists the player. */
    private static boolean listed;

    private static int replaced = SoulCore.STATUS_OK;
    private static int silentSpawns;
    private static String proxyOnline = "true";
    private static int pause = 60;
    private static UUID leash = new UUID(0, 0);
    private static long pose;
    private static long age;

    @SuppressWarnings("unused")
    private static MemorySegment find(int plugin, MemorySegment name, short major, short minor, MemorySegment found) {
        String n = Native.string(name);
        MemorySegment t = n.equals(SoulEntities.NAME)
                ? entities
                : n.equals(SoulServer.NAME)
                        ? server
                        : n.equals(SoulData.NAME)
                                ? data
                                : n.equals(SoulWorlds.NAME)
                                        ? worlds
                                        : n.equals(SoulPlayers.NAME)
                                                ? players
                                                : n.equals(SoulScheduler.NAME) ? scheduler : null;
        if (t == null) return MemorySegment.NULL;
        found.reinterpret(2).set(JAVA_SHORT, 0, (short) 99);
        return t;
    }

    @SuppressWarnings("unused")
    private static int lastError(MemorySegment out) {
        return SoulCore.STATUS_ERROR;
    }

    @SuppressWarnings("unused")
    private static void log(int plugin, int level, MemorySegment text) {
        if (level == SoulCore.LOG_LEVEL_WARN) warnings.add(Native.string(text));
    }

    private static final List<String> warnings = new java.util.concurrent.CopyOnWriteArrayList<>();

    @SuppressWarnings("unused")
    private static int worldInfo(int plugin, MemorySegment world, MemorySegment sink) {
        return SoulCore.STATUS_OK; // nothing to tell
    }

    @SuppressWarnings("unused")
    private static int playerInfo(int plugin, MemorySegment player, MemorySegment out) {
        if (!listed) return SoulCore.STATUS_NOT_FOUND;
        out.reinterpret(SoulPlayers.PlayerInfo.SIZE)
                .asSlice(SoulPlayers.PlayerInfo.world, SoulCore.WorldHandle.SIZE)
                .copyFrom(Native.scratchKept().world(Api.handle(0)));
        return SoulCore.STATUS_OK;
    }

    @SuppressWarnings("unused")
    private static int savedRecord(int plugin, MemorySegment player, int record, MemorySegment out) throws Throwable {
        check(record == org.openbukkit.abi.SoulSlots.PLAYER_RECORD_STATS, "the statistics");
        if (stats == null) return SoulCore.STATUS_NOT_FOUND;
        if (stats.isEmpty()) return SoulCore.STATUS_ERROR;
        return sink(out, stats.getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    private static int sink(MemorySegment out, byte[] b) throws Throwable {
        MemorySegment bytes = ARENA.allocate(SoulCore.Bytes.SIZE, 8);
        bytes.set(ADDRESS, SoulCore.Bytes.ptr, ARENA.allocateFrom(JAVA_BYTE, b));
        bytes.set(JAVA_LONG, SoulCore.Bytes.len, b.length);
        MemorySegment sink = out.reinterpret(SoulCore.ByteSink.SIZE);
        java.lang.foreign.Linker.nativeLinker()
                .downcallHandle(
                        sink.get(ADDRESS, SoulCore.ByteSink.write),
                        FunctionDescriptor.ofVoid(ADDRESS, SoulCore.Bytes.LAYOUT))
                .invoke(sink.get(ADDRESS, SoulCore.ByteSink.state), bytes);
        return SoulCore.STATUS_OK;
    }

    /** Whether the player joins: the server reads its data and takes no other. */
    private static boolean joins;

    /** Whether the server cannot take data at all. */
    private static boolean failing;

    /** The player's data the server has. */
    private static java.util.Map<String, Object> saved;

    @SuppressWarnings("unused")
    private static int savedData(int plugin, MemorySegment player, MemorySegment out) throws Throwable {
        return saved == null ? SoulCore.STATUS_NOT_FOUND : sink(out, BinaryNbt.write(saved));
    }

    @SuppressWarnings("unused")
    private static int saveData(int plugin, MemorySegment player, MemorySegment data) {
        if (listed || joins) return SoulCore.STATUS_WRONG_PHASE;
        if (failing) return SoulCore.STATUS_ERROR;
        long n = data.get(JAVA_LONG, SoulCore.Bytes.len);
        saved = new java.util.HashMap<>(saved);
        saved.putAll(BinaryNbt.read(
                data.get(ADDRESS, SoulCore.Bytes.ptr).reinterpret(n).toArray(JAVA_BYTE)));
        return SoulCore.STATUS_OK;
    }

    @SuppressWarnings("unused")
    private static int replaceRecord(int plugin, MemorySegment player, int record, MemorySegment data) {
        byte[] nbt = data.get(ADDRESS, SoulCore.Bytes.ptr)
                .reinterpret(data.get(JAVA_LONG, SoulCore.Bytes.len))
                .toArray(JAVA_BYTE);
        if (record == org.openbukkit.abi.SoulSlots.PLAYER_RECORD_DATA) {
            if (listed || joins) return SoulCore.STATUS_WRONG_PHASE;
            saved = BinaryNbt.read(nbt);
            return SoulCore.STATUS_OK;
        }
        if (replaced == SoulCore.STATUS_OK) stats = new String(nbt, java.nio.charset.StandardCharsets.UTF_8);
        return replaced;
    }

    /** This host has no ticks: the test makes the waiting changes itself. */
    @SuppressWarnings("unused")
    private static int schedule(int a0, MemorySegment a1, MemorySegment a2) {
        return SoulCore.STATUS_OK;
    }

    /** The statistics of a player who is not online are the server's record, whole and never an older one. */
    private static void offlineStatistics(VPlayer leaver, VWorld world) {
        var player = VOfflinePlayer.create(new UUID(7, 8), "Away");
        var jump = org.bukkit.Statistic.JUMP;
        check(player.getStatistic(jump) == 0, "a player without a record");
        player.setStatistic(jump, 3);
        check(player.getStatistic(jump) == 3 && stats.contains("\"DataVersion\":"), "a new record: " + stats);
        stats = "{\"stats\":{\"minecraft:custom\":{\"minecraft:jump\":5,\"x:y\":1}},\"DataVersion\":4000,\"z\":2}";
        player.incrementStatistic(jump, 2);
        check(
                stats.equals(
                        "{\"stats\":{\"minecraft:custom\":{\"minecraft:jump\":7,\"x:y\":1}},\"DataVersion\":4000,\"z\":2}"),
                "the rest of the record stays: " + stats);
        check(
                SelfTest.refuses(() -> player.decrementStatistic(jump, 8), IllegalArgumentException.class),
                "no statistic below zero");
        leavingPlayer(player, leaver, world);
        for (String unreadable : new String[] {"", "{\"stat.jump\":4}"}) {
            stats = unreadable;
            check(player.getStatistic(jump) == 0, "an unreadable record has no statistics");
            check(
                    SelfTest.refuses(() -> player.setStatistic(jump, 1), IllegalStateException.class)
                            && stats.equals(unreadable),
                    "and is not written over");
        }
        stats = null;
    }

    /**
     * Between a quit and the end of its save another thread reads what it changed, on top of what the
     * player is saved with, and neither that save nor a join at once loses the change.
     */
    private static void leavingPlayer(VOfflinePlayer player, VPlayer leaver, VWorld world) {
        var jump = org.bukkit.Statistic.JUMP;
        UUID id = player.getUniqueId();
        String older = "{\"stats\":{\"minecraft:custom\":{\"minecraft:jump\":5}},\"DataVersion\":4000}";
        String last = older.replace(":5}", ":50}");
        for (boolean rejoins : new boolean[] {false, true}) {
            stats = older; // the last autosave
            leaver.left = new VPlayerProps.Left(
                    new PlayerRecords("{\"stats\":{\"minecraft.custom:minecraft.jump\":50},\"advancements\":{}}"),
                    java.util.Map.of("a:b", 7),
                    "{XpLevel:3}",
                    world);
            Layer.server.left(leaver);
            listed = true;
            java.util.concurrent.CompletableFuture.runAsync(() -> {
                        check(player.getStatistic(jump) == 50, "what it is saved with");
                        check(
                                player.getPersistentDataContainer()
                                                .get(
                                                        new org.bukkit.NamespacedKey("a", "b"),
                                                        org.bukkit.persistence.PersistentDataType.INTEGER)
                                        == 7,
                                "also its persistent data");
                        player.incrementStatistic(jump, 2);
                        check(player.getStatistic(jump) == 52, "its own change at once");
                        check(
                                SelfTest.refuses(
                                        () -> player.decrementStatistic(jump, 53), IllegalArgumentException.class),
                                "no statistic below zero");
                    })
                    .join();
            check(stats.equals(older), "the server still saves it");
            stats = last;
            listed = false;
            if (rejoins) {
                replaced = SoulCore.STATUS_WRONG_PHASE;
                check(!OfflineStats.made(id) && player.getStatistic(jump) == 52, "it joins");
                replaced = SoulCore.STATUS_OK;
            }
            player.incrementStatistic(jump);
            check(
                    stats.equals(last.replace(":50}", ":53}")) && player.getStatistic(jump) == 53,
                    "every change is on the last save: " + stats);
        }
    }

    /**
     * What a plugin loads right after a quit is what the player is saved with, so saving it later
     * brings back nothing older; a player that is back keeps its own state.
     */
    private static void loadedWhileLeaving(VPlayer leaver, VWorld world) {
        UUID id = leaver.getUniqueId();
        for (boolean rejoins : new boolean[] {false, true}) {
            saved = java.util.Map.of(
                    "XpLevel", 1, "active_effects", java.util.List.of(), "Kept", 4, "Paper", 5); // the autosave
            leaver.left = new VPlayerProps.Left(null, java.util.Map.of("a:b", 7), "{XpLevel:3}", world);
            Layer.server.left(leaver);
            listed = true;
            byte[] loaded = java.util.concurrent.CompletableFuture.supplyAsync(() -> SavedPlayer.read(id))
                    .join();
            var state = BinaryNbt.read(loaded);
            check(
                    state.get("XpLevel").equals(3)
                            && !state.containsKey("active_effects")
                            && state.get("Paper").equals(5)
                            && state.get("BukkitValues").equals(java.util.Map.of("a:b", 7)),
                    "what it is saved with: " + state);
            saved = java.util.Map.of("XpLevel", 3, "Kept", 4);
            if (rejoins) {
                leaver.left = null; // as its login does
                saved = java.util.Map.of("XpLevel", 9, "Kept", 4); // its next autosave
                check(
                        !SavedPlayer.merge(id, loaded, List.of())
                                && BinaryNbt.read(SavedPlayer.read(id))
                                        .get("XpLevel")
                                        .equals(9),
                        "a player that is back keeps its state");
                listed = false;
            } else {
                listed = false;
                check(
                        SavedPlayer.merge(id, loaded, List.of())
                                && saved.get("XpLevel").equals(3)
                                && saved.get("Kept").equals(4),
                        "a later save has the last state: " + saved);
            }
        }
        saved = null;
    }

    private static byte[] level(int level) {
        return BinaryNbt.write(new java.util.HashMap<>(java.util.Map.of("XpLevel", level)));
    }

    private static Object savedLevel(UUID id) {
        return BinaryNbt.read(SavedPlayer.read(id)).get("XpLevel");
    }

    /** A player that just left, which the server still saves: its last autosave has level 1, it left with 3. */
    private static void leaves(VPlayer leaver, VWorld world) {
        saved = java.util.Map.of("XpLevel", 1, "Kept", 4);
        leaver.left = new VPlayerProps.Left(null, java.util.Map.of(), "{XpLevel:3}", world);
        Layer.server.left(leaver);
        listed = true;
        warnings.clear();
    }

    /** The server's own save, then it lets go of the player. */
    private static void serverSaves() {
        saved = java.util.Map.of("XpLevel", 3, "Kept", 4);
        listed = false;
    }

    /**
     * What plugins save between a quit and the end of the server's save comes after that save, in
     * their order, and before a join reads it. What the server does not take is told.
     */
    private static void savedWhileLeaving(VPlayer leaver, VWorld world) {
        UUID id = leaver.getUniqueId();
        leaves(leaver, world);
        java.util.concurrent.CompletableFuture.runAsync(() -> {
                    check(
                            SavedPlayer.merge(id, level(5), List.of())
                                    && savedLevel(id).equals(5),
                            "read back at once");
                    check(
                            SavedPlayer.merge(id, level(6), List.of())
                                    && savedLevel(id).equals(6),
                            "a second plugin's is the last");
                })
                .join();
        check(saved.get("XpLevel").equals(1) && !SavedPlayer.closed(id), "the server still saves it");
        serverSaves();
        check(SavedPlayer.closed(id) && saved.get("XpLevel").equals(6), "after the server's save: " + saved);
        check(saved.get("Kept").equals(4) && leaver.left == null, "the rest of the record stays");
        joins = true;
        check(
                !SavedPlayer.merge(id, level(7), List.of())
                        && saved.get("XpLevel").equals(6),
                "a player that joins refuses it");
        joins = false;

        leaves(leaver, world);
        SavedPlayer.merge(id, level(5), List.of());
        serverSaves();
        check(
                SavedPlayer.merge(id, level(6), List.of())
                        && saved.get("XpLevel").equals(6),
                "a later save stays the last");
        check(SavedPlayer.closed(id) && saved.get("XpLevel").equals(6), "and nothing follows it: " + saved);

        leaves(leaver, world);
        SavedPlayer.merge(id, level(5), List.of("Kept", "Never"));
        check(!BinaryNbt.read(SavedPlayer.read(id)).containsKey("Kept"), "a key that leaves is read as gone");
        serverSaves();
        check(
                SavedPlayer.closed(id) && saved.equals(java.util.Map.of("XpLevel", 5)),
                "and is gone after the save: " + saved);

        leaves(leaver, world);
        SavedPlayer.merge(id, level(5), List.of());
        serverSaves();
        check(savedLevel(id).equals(5) && saved.get("XpLevel").equals(5), "a read makes it too: " + saved);

        leaves(leaver, world);
        SavedPlayer.merge(id, level(5), List.of());
        serverSaves();
        SavedPlayer.joined(leaver);
        check(saved.get("XpLevel").equals(3) && warnings.size() == 1, "one that missed the join is told: " + warnings);

        leaves(leaver, world);
        SavedPlayer.merge(id, level(5), List.of());
        serverSaves();
        failing = true;
        check(SavedPlayer.closed(id) && warnings.size() == 1, "a save that fails is told: " + warnings);
        failing = false;

        leaves(leaver, world);
        SavedPlayer.merge(id, level(5), List.of());
        serverSaves();
        SavedPlayer.stop();
        check(saved.get("XpLevel").equals(5) && warnings.isEmpty(), "a stop makes it: " + saved);
        leaves(leaver, world);
        check(!SavedPlayer.merge(id, level(5), List.of()), "nothing is kept after a stop");
        serverSaves();
        leaver.left = null;
        saved = null;
    }

    /** Scoreboard tags and the name of the player in the login events, before the server has it. */
    private static void loginValues(VPlayer player, VWorld world) {
        player.beginLogin(world);
        check(player.addScoreboardTag("a") && player.addScoreboardTag("b") && !player.addScoreboardTag("a"), "tags");
        check(
                player.removeScoreboardTag("a") && player.getScoreboardTags().equals(java.util.Set.of("b")),
                "the tags of a login");
        var name = net.kyori.adventure.text.Component.text("Named");
        player.customName(name);
        check(name.equals(player.customName()), "the name of a login");
        player.customName(null);
        check(player.customName() == null && player.getHealth() == 20, "and none again");
    }

    @SuppressWarnings("unused")
    private static int spawnSilently(MemorySegment ctx, MemorySegment world, MemorySegment to) {
        silentSpawns++;
        return SoulCore.STATUS_OK;
    }

    @SuppressWarnings("unused")
    private static int pauseWhenEmpty(int plugin, MemorySegment out) {
        out.reinterpret(4).set(JAVA_INT, 0, pause);
        return SoulCore.STATUS_OK;
    }

    @SuppressWarnings("unused")
    private static int get(MemorySegment ctx, MemorySegment entity, int prop, MemorySegment out) {
        MemorySegment v = out.reinterpret(SoulCore.Value.SIZE);
        if (prop == SoulEntities.PROP_LEASH_HOLDER) {
            v.set(JAVA_INT, SoulCore.Value.tag, SoulCore.VALUE_TAG_UUID);
            v.asSlice(SoulCore.Value.uuid, SoulCore.Uuid.SIZE)
                    .copyFrom(Native.scratchKept().uuid(leash));
            return SoulCore.STATUS_OK;
        }
        long value = prop == SoulEntities.PROP_POSE
                ? pose
                : prop == SoulEntities.PROP_AGE
                        ? age
                        : prop == SoulEntities.PROP_NETWORK_ID
                                ? Native.uuid(entity).getLeastSignificantBits()
                                : 0;
        v.set(JAVA_INT, SoulCore.Value.tag, SoulCore.VALUE_TAG_INT);
        v.set(JAVA_LONG, SoulCore.Value.i, value);
        v.set(JAVA_DOUBLE, SoulCore.Value.f, value);
        return SoulCore.STATUS_OK;
    }

    @SuppressWarnings("unused")
    private static int serverRule(int plugin, MemorySegment name, MemorySegment out) {
        String value = switch (Native.string(name)) {
            case "proxy.bungeecord" -> "true";
            case "proxy.online-mode" -> proxyOnline;
            default -> throw new AssertionError("a rule no plugin needs");
        };
        byte[] b = value.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        MemorySegment buf = out.reinterpret(SoulCore.StrBuf.SIZE);
        buf.get(ADDRESS, SoulCore.StrBuf.ptr).reinterpret(b.length).copyFrom(MemorySegment.ofArray(b));
        buf.set(JAVA_LONG, SoulCore.StrBuf.len, b.length);
        return SoulCore.STATUS_OK;
    }

    /** {@code proxy.bungeecord} is on in soulshale.toml alone; spigot.yml says off and stays so. */
    private static void proxy() throws java.io.IOException {
        check(org.spigotmc.SpigotConfig.bungee, "SpigotConfig.bungee");
        check(org.spigotmc.SpigotConfig.config.getBoolean("settings.bungeecord"), "settings.bungeecord");
        check(ProxySettings.onlineMode(false, true), "a proxy that checks the accounts");
        check(!ProxySettings.onlineMode(false, false), "no proxy, offline mode");
        proxyOnline = "false";
        check(!ProxySettings.onlineMode(false, true) && ProxySettings.onlineMode(true, true), "an offline proxy");

        java.nio.file.Path file = java.nio.file.Files.createTempFile("spigot", ".yml");
        try {
            for (String text : new String[] {"settings:\n  bungeecord: false\n", "world-settings:\n  a: 1\n"}) {
                java.nio.file.Files.writeString(file, text);
                var seen = ProxySettings.spigot(file.toFile());
                check(seen.getBoolean("settings.bungeecord"), "seen by plugins");
                check(ProxySettings.forFile(seen, file.toFile()).saveToString().equals(text), "written: " + text);
            }
        } finally {
            java.nio.file.Files.delete(file);
        }
    }

    /** The entity sounds this host was asked for: who hears it (or the world), the entity's network id. */
    private static final List<String> sounds = new java.util.ArrayList<>();

    @SuppressWarnings("unused")
    private static int playerSound(int plugin, MemorySegment player, int entity, MemorySegment spec) {
        sounds.add(Native.uuid(player) + " " + entity);
        return SoulCore.STATUS_OK;
    }

    @SuppressWarnings("unused")
    private static int worldSound(
            int plugin, MemorySegment world, int entity, MemorySegment spec, MemorySegment broadcast) {
        MemorySegment pos = spec.reinterpret(SoulPlayers.SoundSpec.SIZE).asSlice(SoulPlayers.SoundSpec.pos);
        sounds.add("world " + entity + " " + pos.get(JAVA_DOUBLE, SoulCore.Vec3.x));
        return SoulCore.STATUS_OK;
    }

    /** The host's pig is seen by the players {@code viewers}. */
    private static UUID[] viewers = {};

    @SuppressWarnings("unused")
    private static int viewers(MemorySegment ctx, MemorySegment entity, MemorySegment out) throws Throwable {
        MemorySegment sink = out.reinterpret(SoulCore.ListSink.SIZE);
        var push = java.lang.foreign.Linker.nativeLinker()
                .downcallHandle(sink.get(ADDRESS, SoulCore.ListSink.push), SoulCore.ListSink.PUSH);
        for (UUID viewer : viewers) {
            MemorySegment id = ARENA.allocate(SoulCore.Uuid.LAYOUT);
            id.copyFrom(Native.scratchKept().uuid(viewer));
            push.invoke(sink.get(ADDRESS, SoulCore.ListSink.state), id);
        }
        return SoulCore.STATUS_OK;
    }

    /** Sounds of an entity move along with it, for the players Paper sends them to. */
    private static void entitySounds(VPlayer a, VPlayer b, VWorld world) {
        var adventure = net.kyori.adventure.sound.Sound.sound()
                .type(net.kyori.adventure.key.Key.key("entity.pig.ambient"))
                .build();
        var self = net.kyori.adventure.sound.Sound.Emitter.self();
        var voice = org.bukkit.SoundCategory.VOICE;
        VEntity pig = (VEntity) VEntity.create(world, new UUID(3, 5), EntityType.PIG);
        pig.networkIdIs(42);
        Layer.server.players.put(a.getUniqueId(), a);
        Layer.server.players.put(b.getUniqueId(), b);
        viewers = new UUID[] {b.getUniqueId()};
        listed = true;

        a.playSound(pig, "my:voice", voice, 1, 1);
        a.playSound(adventure, pig);
        a.playSound(adventure, self);
        heard("one player", a.getUniqueId() + " 42", a.getUniqueId() + " 42", a.getUniqueId() + " 6");
        world.playSound(pig, "my:voice", voice, 1, 1);
        heard("who tracks the pig", b.getUniqueId() + " 42");
        world.playSound(a, "my:voice", voice, 1, 1);
        heard("who tracks the player, and itself", b.getUniqueId() + " 6", a.getUniqueId() + " 6");
        a.playSound((org.bukkit.entity.Entity) null, "my:voice", voice, 1, 1);
        world.playSound(pig, "my:voice", null, 1, 1);
        heard("nobody without an entity or a category");
        pig.leftWorld(new org.bukkit.Location(world, 1.5, 64, 2));
        world.playSound(adventure, pig);
        heard("in range of where it is", "world 42 1.5");
        check(
                SelfTest.refuses(
                                () -> a.playSound(adventure, new net.kyori.adventure.sound.Sound.Emitter() {}),
                                IllegalArgumentException.class)
                        && SelfTest.refuses(
                                () -> world.playSound(adventure, new net.kyori.adventure.sound.Sound.Emitter() {}),
                                IllegalArgumentException.class),
                "no other emitter");
        listed = false;
        Layer.server.players.remove(a.getUniqueId());
        Layer.server.players.remove(b.getUniqueId());
    }

    private static void heard(String what, String... expected) {
        check(sounds.equals(List.of(expected)), what + ": " + sounds);
        sounds.clear();
    }

    private static MemorySegment stub(String method, FunctionDescriptor type) {
        return Native.upcall(SelfTestDirectReads.class, method, type);
    }

    private static void put(MemorySegment table, long offset, MemorySegment function) {
        // abi-literal: this test's host makes the tables, the bindings have no constants for their functions
        table.set(ADDRESS, offset, function);
    }

    private static MemorySegment table() {
        MemorySegment t = ARENA.allocate(1024, 8);
        t.set(JAVA_INT, 0, 1024);
        return t;
    }

    private static void host() {
        entities = table();
        put(
                entities,
                72,
                stub("get", FunctionDescriptor.of(JAVA_INT, ADDRESS, SoulCore.Uuid.LAYOUT, JAVA_INT, ADDRESS)));
        put(entities, 240, stub("viewers", FunctionDescriptor.of(JAVA_INT, ADDRESS, SoulCore.Uuid.LAYOUT, ADDRESS)));
        server = table();
        put(server, 344, stub("pauseWhenEmpty", FunctionDescriptor.of(JAVA_INT, JAVA_INT, ADDRESS)));
        data = table();
        data.set(JAVA_INT, 0, 80); // nothing after server_rule
        put(data, 72, stub("serverRule", FunctionDescriptor.of(JAVA_INT, JAVA_INT, SoulCore.Str.LAYOUT, ADDRESS)));
        worlds = table();
        put(
                worlds,
                16,
                stub("worldInfo", FunctionDescriptor.of(JAVA_INT, JAVA_INT, SoulCore.WorldHandle.LAYOUT, ADDRESS)));
        put(
                worlds,
                544,
                stub("spawnSilently", FunctionDescriptor.of(JAVA_INT, ADDRESS, SoulCore.WorldHandle.LAYOUT, ADDRESS)));
        put(
                worlds,
                552,
                stub(
                        "worldSound",
                        FunctionDescriptor.of(
                                JAVA_INT, JAVA_INT, SoulCore.WorldHandle.LAYOUT, JAVA_INT, ADDRESS, ADDRESS)));
        players = table();
        put(
                players,
                656,
                stub(
                        "playerSound",
                        FunctionDescriptor.of(JAVA_INT, JAVA_INT, SoulCore.Uuid.LAYOUT, JAVA_INT, ADDRESS)));
        put(players, 32, stub("playerInfo", FunctionDescriptor.of(JAVA_INT, JAVA_INT, SoulCore.Uuid.LAYOUT, ADDRESS)));
        put(players, 128, stub("savedData", FunctionDescriptor.of(JAVA_INT, JAVA_INT, SoulCore.Uuid.LAYOUT, ADDRESS)));
        put(
                players,
                136,
                stub(
                        "saveData",
                        FunctionDescriptor.of(JAVA_INT, JAVA_INT, SoulCore.Uuid.LAYOUT, SoulCore.Bytes.LAYOUT)));
        put(
                players,
                640,
                stub(
                        "savedRecord",
                        FunctionDescriptor.of(JAVA_INT, JAVA_INT, SoulCore.Uuid.LAYOUT, JAVA_INT, ADDRESS)));
        put(
                players,
                648,
                stub(
                        "replaceRecord",
                        FunctionDescriptor.of(
                                JAVA_INT, JAVA_INT, SoulCore.Uuid.LAYOUT, JAVA_INT, SoulCore.Bytes.LAYOUT)));
        scheduler = table();
        put(scheduler, 8, stub("schedule", FunctionDescriptor.of(JAVA_INT, JAVA_INT, ADDRESS, ADDRESS)));
        MemorySegment root = ARENA.allocate(SoulCore.HostRoot.SIZE, 8);
        root.set(
                ADDRESS,
                SoulCore.HostRoot.interface_,
                stub(
                        "find",
                        FunctionDescriptor.of(
                                ADDRESS, JAVA_INT, SoulCore.Str.LAYOUT, JAVA_SHORT, JAVA_SHORT, ADDRESS)));
        root.set(
                ADDRESS,
                SoulCore.HostRoot.log,
                stub("log", FunctionDescriptor.ofVoid(JAVA_INT, JAVA_INT, SoulCore.Str.LAYOUT)));
        root.set(ADDRESS, SoulCore.HostRoot.last_error, stub("lastError", FunctionDescriptor.of(JAVA_INT, ADDRESS)));
        Native.host = root;
    }

    public static void main(String[] args) throws Throwable {
        MemorySegment none = Native.host;
        host();
        proxy();
        check(
                SoulWorlds.available() && SoulPlayers.available(),
                "the interfaces, looked up once: before the server starts");
        Native.host = none; // the server and its player are made without one
        Layer.server = Impl.create(org.bukkit.craftbukkit.CraftServerBase.class);
        org.bukkit.Bukkit.setServer(Layer.server);
        Layer.server.init(new File("."));
        Api.publishWorlds(new long[] {0L});
        VWorld world = (VWorld) VWorld.NEW.invokeExact(0L, "minecraft:overworld", "world");
        Layer.server.worlds = List.of(world);
        VPlayer player = VPlayer.create(world, new UUID(5, 6), "Awake");
        VPlayer arriving = VPlayer.create(world, new UUID(9, 10), "New");
        VPlayer leaver = VPlayer.create(world, new UUID(7, 8), "Away");
        host();
        Ctx.set(ARENA.allocate(8));

        // This host has no set_spawn, which moves the compasses of the players online.
        check(world.setSpawnLocation(1, 64, 2) && silentSpawns == 1, "a spawn no client is told");

        offlineStatistics(leaver, world);
        loadedWhileLeaving(leaver, world);
        savedWhileLeaving(leaver, world);
        loginValues(arriving, world);
        entitySounds(player, leaver, world);

        check(Layer.server.getPauseWhenEmptyTime() == 60, "the pause of the empty server");
        pause = 5; // a native plugin
        check(Layer.server.getPauseWhenEmptyTime() == 5, "the pause a native plugin set");

        VEntity pig = (VEntity) VEntity.create(world, new UUID(3, 4), EntityType.PIG);
        pig.watched = true;
        check(((Pig) pig).isAdult() && !pig.isLeashed(), "a grown pig without a lead");
        check(SelfTest.refuses(pig::getLeashHolder, IllegalStateException.class), "no holder without a lead");
        age = -5;
        leash = HOLDER;
        check(!((Pig) pig).isAdult() && pig.isLeashed(), "a leashed piglet");
        Layer.server.players.put(player.getUniqueId(), player);
        check(!player.isSleeping(), "a player who stands is not asleep");
        pose = org.bukkit.entity.Pose.SLEEPING.ordinal();
        boolean asked = false;
        try {
            player.isSleeping();
        } catch (RuntimeException | LinkageError e) {
            asked = true; // this host has no saved data
        }
        check(asked, "a player in the pose of a sleeper is asked for the bed");
    }
}

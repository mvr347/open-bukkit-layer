// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.JAVA_DOUBLE;
import static java.lang.foreign.ValueLayout.JAVA_INT;

import java.lang.foreign.Arena;
import java.util.List;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextColor;
import org.bukkit.Material;
import org.bukkit.Statistic;
import org.bukkit.entity.EntityType;
import org.bukkit.event.EventPriority;
import org.bukkit.event.server.ServerListPingEvent;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.RegisteredListener;
import org.openbukkit.abi.SoulCore;
import org.openbukkit.abi.SoulEvents;

/** The names of the server list while a plugin reloads, the lines of a sign, and the discs a jukebox swaps. */
final class SelfTestSmallThings {
    private SelfTestSmallThings() {}

    private static void check(boolean ok, String what) {
        if (!ok) {
            throw new AssertionError(what);
        }
    }

    /** The JVM takes another free heap ratio while it runs. */
    private static void freeHeapRatio() {
        var jvm = java.lang.management.ManagementFactory.getPlatformMXBean(
                com.sun.management.HotSpotDiagnosticMXBean.class);
        String before = jvm.getVMOption("MaxHeapFreeRatio").getValue();
        for (String percent : List.of("83", before)) {
            IdleGc.freeHeap(Integer.parseInt(percent));
            check(percent.equals(jvm.getVMOption("MaxHeapFreeRatio").getValue()), "free heap ratio " + percent);
        }
    }

    /** Plugins get the plugins folder by Paper's short name where it leads there, else by its full path. */
    private static void pluginFolders() throws java.io.IOException {
        var here = java.nio.file.Path.of("").toAbsolutePath();
        var plugins = java.nio.file.Files.createTempDirectory(here, "plugins");
        var elsewhere = java.nio.file.Files.createTempDirectory("server").resolve(plugins.getFileName());
        String before = System.getProperty("openbukkit.jvm.dir");
        try {
            for (var dir : List.of(plugins, elsewhere)) {
                java.nio.file.Files.createDirectories(dir.resolve("openbukkit"));
                System.setProperty(
                        "openbukkit.jvm.dir", dir.resolve("openbukkit").toString());
                var shown = dir == plugins ? plugins.getFileName() : elsewhere;
                check(Layer.pluginsDir().equals(shown), "plugins folder " + Layer.pluginsDir());
                for (var jar : List.of(shown.resolve("A.jar"), dir.resolve("A.jar"))) {
                    var data = Layer.dataFolder(jar.toFile(), "A").toPath();
                    check(data.equals(shown.resolve("A")), "data folder " + data + " of " + jar);
                }
                var own = dir.resolve("openbukkit/compat/B.jar").toFile();
                check(
                        Layer.dataFolder(own, "B").equals(new java.io.File(own.getParentFile(), "B")),
                        "a jar of another folder keeps its files there");
            }
        } finally {
            if (before == null) {
                System.clearProperty("openbukkit.jvm.dir");
            } else {
                System.setProperty("openbukkit.jvm.dir", before);
            }
            for (var dir : List.of(plugins, elsewhere)) {
                java.nio.file.Files.deleteIfExists(dir.resolve("openbukkit"));
                java.nio.file.Files.deleteIfExists(dir);
            }
            java.nio.file.Files.deleteIfExists(elsewhere.getParent());
        }
    }

    /** A plugin that reads a player's every statistic off the world's thread takes few copies, none of them an old one. */
    private static void sharedRecords() {
        long[] now = {0};
        int[] value = {1};
        int[] taken = {0};
        var shared = new SharedRecords();
        java.util.function.Supplier<PlayerRecords> take = () -> {
            taken[0]++;
            now[0] += 3 * SharedRecords.KEPT; // the wait for a slow world
            return value[0] < 0
                    ? null
                    : new PlayerRecords("{\"stats\":{\"jump\":" + value[0] + "},\"advancements\":{}}");
        };
        for (int i = 0; i < SharedRecords.SINGLE; i++) {
            check(shared.read(take, () -> now[0]) == null, "a single read answered from a copy");
        }
        for (int i = 0; i < 10_000; i++) {
            check(shared.read(take, () -> now[0]).statistic("jump") == 1, "a wrong statistic");
        }
        check(taken[0] == 1, taken[0] + " copies for reads in one tick");
        value[0] = 2;
        shared.changed();
        check(shared.read(take, () -> now[0]).statistic("jump") == 2, "a statistic from before a plugin's change");
        value[0] = 3;
        SharedRecords.allChanged();
        check(shared.read(take, () -> now[0]).statistic("jump") == 3, "a statistic from before a command");
        value[0] = 4;
        now[0] += SharedRecords.KEPT;
        check(shared.read(take, () -> now[0]).statistic("jump") == 4, "a statistic from a tick before");
        value[0] = -1;
        shared.changed();
        check(shared.read(take, () -> now[0]) == null, "a refused copy answered a read");
    }

    /** A plugin that reads every statistic of every player makes no new name for each read. */
    private static void statisticNames() {
        String used = VStatistics.criteria(Statistic.USE_ITEM, Material.STONE);
        check(used.equals("minecraft.used:minecraft.stone"), "the name of an item's statistic: " + used);
        check(used == VStatistics.criteria(Statistic.USE_ITEM, Material.STONE), "a second name of a statistic");
        String dropped = VStatistics.criteria(Statistic.DROP, Material.STONE);
        check(dropped.equals("minecraft.dropped:minecraft.stone"), "the name of another statistic: " + dropped);
        String killed = VStatistics.criteria(Statistic.KILL_ENTITY, EntityType.COW);
        check(killed.equals("minecraft.killed:minecraft.cow"), "the name of an entity's statistic: " + killed);
        check(
                new PlayerRecords("{\"stats\":{},\"advancements\":{}}").statistic(used) == 0,
                "a statistic never counted");
    }

    /** The memory report counts each part of the heap once and names the setting that limits it. */
    private static void memoryUsage() {
        var serial = MemoryUsage.ranges("""
            DefNew     total 9K, used 6K [0x1000, 0x3000, 0x4000)
             eden space 7K,  22% used [0x1000, 0x1800, 0x2000)
             from space 3K,   0% used [0x2000,0x2000,0x3000)
            Tenured    total 6K, used 1K [0x8000, 0x9000, 0xa000)
            """);
        check(serial.equals(java.util.Map.of(0x1000L, 0x4000L, 0x8000L, 0xa000L)), "heap ranges " + serial);
        check(MemoryUsage.ranges("ZHeap used 88M, capacity 1024M").isEmpty(), "a heap without addresses");
        check(MemoryUsage.heapSetting(List.of("-Xmx64m")).equals("max-heap"), "the layer's own limit");
        check(MemoryUsage.heapSetting(List.of("-Xmx64m", "-Xmx1g")).equals("options"), "a limit in options");
        var usage = MemoryUsage.usage();
        check(usage.get("heap_resident").isJsonNull(), "unknown without the native library");
        for (String part : List.of("heap_used", "heap_reserved", "heap_limit", "classes", "code", "threads")) {
            check(usage.get(part).getAsLong() > 0, part + " of " + usage);
        }
    }

    static void run() {
        memoryUsage();
        pingWhileReloading();
        statisticNames();
        noticeLook();
        jukeboxDiscs();
        generatorSpawn();
        sharedRecords();
        try {
            pluginFolders();
            freeHeapRatio();
            SelfTestPluginUpdates.run();
        } catch (java.io.IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
        check(
                BlockEvents.signLine(Component.text("a"), true).toString().equals("{\"text\":\"a\"}"),
                "an unformatted sign line takes the old style off");
        check(
                BlockEvents.signLine(Component.text("a"), false).toString().equals("\"a\""),
                "servers that tell no style keep it");
        check(
                BlockEvents.signLine(Component.text("a", NamedTextColor.RED), true)
                        .isJsonObject(),
                "a formatted sign line has its own style");
    }

    /** A generator's fixed spawn keeps both angles, as on Paper; one that names none leaves the search. */
    private static void generatorSpawn() {
        var fixed = new org.bukkit.generator.ChunkGenerator() {
            @Override
            public org.bukkit.Location getFixedSpawnLocation(org.bukkit.World world, java.util.Random random) {
                return new org.bukkit.Location(world, 1.5, 70, -2.5, 90, -30);
            }
        };
        var normal = org.bukkit.World.Environment.NORMAL;
        check(
                java.util.Arrays.equals(
                        Generators.fixedSpawn(fixed, "w", normal, 1), new double[] {1.5, 70, -2.5, 90, -30}),
                "the fixed spawn with yaw and pitch");
        check(
                Generators.fixedSpawn(new org.bukkit.generator.ChunkGenerator() {}, "w", normal, 1) == null,
                "no fixed spawn");
        var nowhere = new org.bukkit.generator.ChunkGenerator() {
            @Override
            public org.bukkit.Location getFixedSpawnLocation(org.bukkit.World world, java.util.Random random) {
                return new org.bukkit.Location(null, 1.5, 70, -2.5);
            }
        };
        check(Generators.fixedSpawn(nowhere, "w", normal, 1) == null, "a fixed spawn without a world is none");
    }

    /** Only a jukebox's own swap with the chest above has no event: hoppers at a jukebox keep theirs. */
    private static void jukeboxDiscs() {
        check(jukeboxSwaps(Material.CHEST, Material.JUKEBOX, 0), "a disc from the chest into the jukebox");
        check(jukeboxSwaps(Material.JUKEBOX, Material.CHEST, 1), "a disc from the jukebox back into the chest");
        check(!jukeboxSwaps(Material.HOPPER, Material.JUKEBOX, 1), "a hopper pushes into a jukebox");
        check(!jukeboxSwaps(Material.JUKEBOX, Material.HOPPER, 0), "a hopper pulls out of a jukebox");
    }

    private static boolean jukeboxSwaps(Material from, Material to, int pushed) {
        try (Arena arena = Arena.ofConfined()) {
            var e = arena.allocate(SoulEvents.ItemMoveEvent.SIZE, 8);
            e.set(JAVA_INT, SoulCore.EventHeader.size, (int) SoulEvents.ItemMoveEvent.SIZE);
            e.set(JAVA_INT, SoulEvents.ItemMoveEvent.pushed, pushed);
            e.set(JAVA_DOUBLE, SoulEvents.ItemMoveEvent.from + SoulCore.Vec3.y, 70.5);
            e.set(JAVA_DOUBLE, SoulEvents.ItemMoveEvent.to + SoulCore.Vec3.y, 69.5);
            return ContainerEvents.jukeboxSwaps(e, (x, y, z) -> y == 70 ? from : to);
        }
    }

    private static void noticeLook() {
        var message = Notice.message(Notice.text("Type "), Notice.command("/soulshale plugins"));
        var parts = message.children();
        check(
                parts.size() == 4
                        && parts.get(0).equals(Component.text("Soulshale", TextColor.color(0xe6b04a)))
                        && parts.get(1).equals(Component.text(" » ", NamedTextColor.DARK_GRAY)),
                "the name stands in front of the layer's own messages: " + message);
        check(
                ClickEvent.suggestCommand("/soulshale plugins")
                        .equals(parts.get(3).clickEvent()),
                "a command only goes into the chat field: " + message);
    }

    private static Plugin plugin(String name) {
        return (Plugin) java.lang.reflect.Proxy.newProxyInstance(
                SelfTestSmallThings.class.getClassLoader(),
                new Class<?>[] {Plugin.class},
                (proxy, m, a) -> switch (m.getName()) {
                    case "getName" -> name;
                    case "equals" -> proxy == a[0];
                    case "hashCode" -> name.hashCode();
                    default -> null;
                });
    }

    private static void pingWhileReloading() {
        Plugin vanish = plugin("Vanish");
        var listener = new RegisteredListener(
                new org.bukkit.event.Listener() {}, (l, e) -> {}, EventPriority.NORMAL, vanish, false);
        ServerListPingEvent.getHandlerList().register(listener);
        try {
            int before = ServerPing.begun();
            ServerPing.reloading(
                    List.of(plugin("Other")),
                    () -> check(!ServerPing.withheld(before), "another plugin's reload changes no ping"));
            ServerPing.reloading(List.of(vanish), () -> {
                // its listener is gone now
                ServerListPingEvent.getHandlerList().unregister(listener);
                check(ServerPing.withheld(before) && ServerPing.withheld(ServerPing.begun()), "no names meanwhile");
            });
            check(ServerPing.withheld(before), "a ping that began before the reload names nobody");
            check(!ServerPing.withheld(ServerPing.begun()), "names are back after the reload");
        } finally {
            ServerListPingEvent.getHandlerList().unregister(listener);
        }
    }
}

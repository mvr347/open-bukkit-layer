// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit.examples.behave;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.Location;
import org.bukkit.Particle;
import org.bukkit.World;
import org.bukkit.WorldCreator;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.block.Block;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.generator.BlockPopulator;
import org.bukkit.generator.ChunkGenerator;
import org.bukkit.generator.LimitedRegion;
import org.bukkit.generator.WorldInfo;
import org.bukkit.inventory.Inventory;
import org.bukkit.scheduler.BukkitTask;

/**
 * What a plugin typically does with the game's objects on each way its code runs: it reads them and
 * writes them back without effect. Paper allows all of it where the probe does it; any exception is
 * recorded with the way, the call and its message, so the comparison finds every call that only one
 * server rejects (a listener of the wrong owner, a world not lent, a call "not possible in this
 * phase").
 *
 * <p>The ways ("paths", the first word of a failure's key):
 * <ul>
 *   <li>the listener of every event ({@link #on}): the event's own entities, blocks, worlds,
 *       inventories and chunks, and the players and spawn blocks of the other worlds
 *       ({@code <event>(other-world)}); asynchronous events ({@code <event>(async)}) only read;
 *   <li>{@code PluginMessage}: the listener of {@link #CHANNEL} (Paper's main thread) and an
 *       asynchronous task it starts, as a plugin's own Netty decoder reads the player
 *       ({@code PluginMessage(async)});
 *   <li>{@code Console}, {@code Task}, {@code TaskTimer}, {@code GlobalScheduler},
 *       {@code RegionScheduler}, {@code EntityScheduler} (main thread on Paper), {@code AsyncTask}
 *       and {@code Thread} (only read) ({@link #paths});
 *   <li>{@code PlayerCommand}, {@code CommandBlock}: a plugin command's executor ({@link #command});
 *   <li>{@code Generator}, {@code Populator}: a plugin generator's chunk data and limited region,
 *       and {@code PlayerCommandPreprocessEvent createWorld}: a world created and unloaded inside a
 *       listener ({@link #world});
 *   <li>{@code onLoad}, {@code onEnable}, {@code onDisable}: the plugin's phases ({@link #phase}).
 * </ul>
 *
 * <p>The writes change no game state on Paper, and none can copy or lose an item:
 * <ul>
 *   <li>{@code setVelocity(getVelocity())} only on entities that are no player: the same motion,
 *       marked to be sent again (a player's would reset the client's own motion and fire
 *       PlayerVelocityEvent).
 *   <li>{@code setFireTicks(getFireTicks())}, {@code setFoodLevel(getFoodLevel())}: the same value.
 *   <li>{@code setHealth(getHealth())} only on living non-players with health above 0 (0 would
 *       kill them again) and at most their maximum (Paper throws above it).
 *   <li>{@code Block.setBlockData(getBlockData(), false)}: the same state without physics, which
 *       Paper's level leaves untouched (no block entity is replaced). Never {@code BlockState.update}:
 *       a snapshot can be older than the block and would revert it.
 *   <li>{@code Inventory.setItem(slot, null)} only on a slot that is empty: no item is written,
 *       replaced or taken (writing an item back would replace the stack the event's code still
 *       holds and duplicate it, e.g. the placed block of BlockPlaceEvent).
 *   <li>{@code World.spawnParticle} of one particle: packets only (also off the main thread).
 *   <li>Chunk data and limited regions of the probe's own generator world: the same block again.
 * </ul>
 * Off Paper's main thread (asynchronous events and tasks, own threads) the probe writes only what
 * the tick does not race with: a particle, the fire time of an entity that does not burn, a
 * player's food level. Other writes of the value just read could undo the tick's change there, and
 * the empty slot could be filled by the tick in between. The events the probe's own calls
 * cause are left out. Each path is probed at most {@link #PER_EVENT} times between two
 * {@link #begin()}s.
 */
final class Probe {
    static final int PER_EVENT = 40;
    /** The plugin channel whose messages the probe answers with its calls on the sender. */
    static final String CHANNEL = "behave:probe";

    private static final int MAX_OBJECTS = 6;
    private static final int MAX_FRAMES = 8;
    private static final String PROBE_WORLD = "bh_probe_world";
    /**
     * {@code -Dbehave.probe.skip=<regex>}, or the environment variable {@code BEHAVE_PROBE_SKIP} that reaches Paper
     * as well: calls whose name it finds are left out (to tell which call causes an effect); {@code
     * \.set|spawnParticle|createWorld} leaves out every write, {@code .} every call.
     */
    private static final java.util.regex.Pattern SKIP = skip();

    private static final List<String> ENTITIES = List.of("pig", "zombie", "villager", "stand", "cart");

    private final Map<String, Integer> probed = new ConcurrentHashMap<>();
    private final Map<String, Integer> counts = new ConcurrentHashMap<>();
    private final Map<String, Integer> failures = new ConcurrentHashMap<>();
    private final Map<String, String> traces = new ConcurrentHashMap<>();
    private final ThreadLocal<Boolean> inside = ThreadLocal.withInitial(() -> false);
    private final BehavePlugin plugin;

    Probe(BehavePlugin plugin) {
        this.plugin = plugin;
    }

    /** A new scenario: every path may be probed again. */
    void begin() {
        probed.clear();
    }

    private boolean due(String path) {
        if (inside.get() || probed.merge(path, 1, Integer::sum) > PER_EVENT) {
            return false;
        }
        counts.merge(path, 1, Integer::sum);
        return true;
    }

    // ---------------------------------------------------------------- the paths

    void on(Event e) {
        boolean writes = !e.isAsynchronous();
        String event = Norm.eventName(e.getClass()) + (writes ? "" : "(async)");
        if (!due(event)) {
            return;
        }
        inside.set(true);
        try {
            World own = null;
            for (Object o : involved(e)) {
                own = own != null ? own : worldOf(o);
                probe(event, o, writes);
            }
            if (writes
                    && e instanceof PlayerCommandPreprocessEvent c
                    && c.getMessage().equals("/bcmd probe-world")) {
                world(event);
            }
            others(event + "(other-world)", own, writes);
        } finally {
            inside.set(false);
        }
    }

    /** A plugin message of {@link #CHANNEL}: the sender on the listener's thread, then read from another thread. */
    void pluginMessage(Player p) {
        run("PluginMessage", () -> {
            probe("PluginMessage", p, true);
            targets("PluginMessage", true);
        });
        Bukkit.getScheduler()
                .runTaskAsynchronously(
                        plugin,
                        () -> run("PluginMessage(async)", () -> {
                            probe("PluginMessage(async)", p, false);
                            targets("PluginMessage(async)", false);
                        }));
    }

    /** The console command {@code probe-paths}: here, and on each scheduler and thread. */
    void paths() {
        run("Console", () -> targets("Console", true));
        Bukkit.getScheduler().runTask(plugin, () -> run("Task", () -> targets("Task", true)));
        BukkitTask[] timer = new BukkitTask[1];
        timer[0] = Bukkit.getScheduler()
                .runTaskTimer(
                        plugin,
                        () -> {
                            run("TaskTimer", () -> targets("TaskTimer", true));
                            if (timer[0] != null) {
                                timer[0].cancel();
                            }
                        },
                        1,
                        1);
        read(
                "Console",
                "GlobalRegionScheduler.run",
                () -> Bukkit.getGlobalRegionScheduler()
                        .run(plugin, t -> run("GlobalScheduler", () -> targets("GlobalScheduler", true))));
        World main = plugin.fixture.world();
        read(
                "Console",
                "RegionScheduler.run",
                () -> Bukkit.getRegionScheduler()
                        .run(plugin, main, 0, 0, t -> run("RegionScheduler", () -> targets("RegionScheduler", true))));
        Entity pig = plugin.fixture.entity("pig");
        if (pig != null) {
            read(
                    "Console",
                    "EntityScheduler.run",
                    () -> pig.getScheduler()
                            .run(plugin, t -> run("EntityScheduler", () -> targets("EntityScheduler", true)), null));
        }
        Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> run("AsyncTask", () -> targets("AsyncTask", false)));
        Thread t = new Thread(() -> run("Thread", () -> targets("Thread", false)), "behave-probe");
        t.setDaemon(true);
        t.start();
    }

    /** {@code /bcmd probe} of a player or a command block. */
    void command(String path) {
        run(path, () -> targets(path, true));
    }

    /** The plugin's phases: the server's state there, and the game's objects where they exist. */
    void phase(String path) {
        run(path, () -> {
            read(path, "Bukkit.getWorlds", Bukkit::getWorlds);
            read(path, "Bukkit.getOnlinePlayers", Bukkit::getOnlinePlayers);
            read(path, "Bukkit.getScheduler", Bukkit::getScheduler);
            targets(path, true);
        });
    }

    private void run(String path, Runnable r) {
        if (!due(path)) {
            return;
        }
        inside.set(true);
        try {
            r.run();
        } catch (Throwable t) {
            fail(path, "(path)", t);
        } finally {
            inside.set(false);
        }
    }

    /** The test's objects: every player, the still mobs, the chest, the spawn block of every world. */
    private void targets(String path, boolean writes) {
        for (Player p : Bukkit.getOnlinePlayers()) {
            probe(path, p, writes);
        }
        Fixture fixture = plugin.fixture;
        if (fixture != null) {
            for (String name : ENTITIES) {
                Entity e = fixture.entity(name);
                if (e != null) {
                    probe(path, e, writes);
                }
            }
        }
        for (World w : Bukkit.getWorlds()) {
            probe(path, w, writes);
            read(path, "World.getBlockAt", () -> {
                probe(path, w.getBlockAt(w.getSpawnLocation()), writes);
                return null;
            });
        }
        if (fixture != null && !Bukkit.getWorlds().isEmpty()) {
            Block chest = fixture.world().getBlockAt(2, Fixture.Y, 2);
            probe(path, chest, writes);
            read(path, "Chest.getInventory", () -> {
                if (chest.getState() instanceof org.bukkit.block.Chest c) {
                    inventory(path, "Inventory", c.getInventory(), writes);
                }
                return null;
            });
        }
    }

    /** The players and spawn blocks of the worlds other than the event's own. */
    private void others(String path, World own, boolean writes) {
        for (World w : Bukkit.getWorlds()) {
            if (w.equals(own)) {
                continue;
            }
            read(path, "World.getBlockAt", () -> {
                // Only a loaded chunk: Paper loads an unloaded one synchronously, which can hang its main thread.
                Block spawn = w.getBlockAt(w.getSpawnLocation());
                if (w.isChunkLoaded(spawn.getX() >> 4, spawn.getZ() >> 4)) {
                    probe(path, spawn, writes);
                }
                return null;
            });
            for (Player p : w.getPlayers()) {
                probe(path, p, writes);
            }
        }
    }

    /** A world of the probe's generator created inside a listener, its spawn probed, then unloaded unsaved. */
    private void world(String event) {
        World w = read(
                event,
                "createWorld",
                () -> Bukkit.createWorld(new WorldCreator(PROBE_WORLD).seed(1).generator(new Gen())));
        if (w != null) {
            read(event, "World.getBlockAt", () -> {
                probe(event, w.getBlockAt(0, 64, 0), true);
                return null;
            });
            if (Boolean.FALSE.equals(read(event, "unloadWorld", () -> Bukkit.unloadWorld(w, false)))) {
                fail(event, "unloadWorld", new IllegalStateException("returned false"));
            }
        }
    }

    // ---------------------------------------------------------------- the calls

    /** The entities, blocks, worlds, inventories and chunks the event's getters give. */
    private static List<Object> involved(Event e) {
        List<Object> out = new ArrayList<>();
        for (Method m : Recorder.gettersOf(Norm.apiClass(e.getClass()))) {
            Object v;
            try {
                v = m.invoke(e);
            } catch (ReflectiveOperationException | RuntimeException | LinkageError ex) {
                continue;
            }
            if (v instanceof Collection<?> c) {
                int n = 0;
                for (Object x : c) {
                    if (n++ >= 2) {
                        break;
                    }
                    add(out, x);
                }
            } else {
                add(out, v);
            }
            if (out.size() >= MAX_OBJECTS) {
                break;
            }
        }
        return out;
    }

    private static void add(List<Object> out, Object v) {
        if ((v instanceof Entity
                        || v instanceof Block
                        || v instanceof World
                        || v instanceof Inventory
                        || v instanceof Chunk)
                && out.stream().noneMatch(x -> x == v || x.equals(v))
                && out.size() < MAX_OBJECTS) {
            out.add(v);
        }
    }

    private static World worldOf(Object o) {
        try {
            if (o instanceof Entity e) {
                return e.getWorld();
            } else if (o instanceof Block b) {
                return b.getWorld();
            } else if (o instanceof World w) {
                return w;
            } else if (o instanceof Chunk c) {
                return c.getWorld();
            }
        } catch (RuntimeException e) {
            return null;
        }
        return null;
    }

    private void probe(String path, Object o, boolean writes) {
        if (o instanceof Entity en) {
            entity(path, en, writes);
        } else if (o instanceof Block b) {
            read(path, "Block.getType", b::getType);
            read(path, "Block.getBlockData", b::getBlockData);
            read(path, "Block.getLightLevel", b::getLightLevel);
            read(path, "Block.getState", () -> b.getState().getType());
            if (writes) {
                write(path, "Block.setBlockData(same,false)", () -> b.setBlockData(b.getBlockData(), false));
            }
        } else if (o instanceof World w) {
            read(path, "World.getFullTime", w::getFullTime);
            read(path, "World.getPlayers", w::getPlayers);
            read(path, "World.hasStorm", w::hasStorm);
            read(path, "World.getSpawnLocation", w::getSpawnLocation);
        } else if (o instanceof Inventory inv) {
            inventory(path, "Inventory", inv, writes);
        } else if (o instanceof Chunk c) {
            read(path, "Chunk.isLoaded", c::isLoaded);
            read(
                    path,
                    "Chunk.getBlock",
                    () -> c.getBlock(0, c.getWorld().getMinHeight(), 0).getType());
        }
    }

    private void entity(String path, Entity en, boolean writes) {
        read(path, "Entity.getEntityId", en::getEntityId);
        read(path, "Entity.getType", en::getType);
        read(path, "Entity.getLocation", en::getLocation);
        read(path, "Entity.getVelocity", en::getVelocity);
        read(path, "Entity.getFireTicks", en::getFireTicks);
        read(path, "Entity.isValid", en::isValid);
        read(
                path,
                "Entity.getNearbyEntities",
                () -> en.getNearbyEntities(2, 2, 2).size());
        read(path, "Entity.getTrackedBy", () -> en.getTrackedBy().size());
        write(path, "World.spawnParticle", () -> {
            Location l = en.getLocation();
            l.getWorld().spawnParticle(Particle.CRIT, l, 1, 0, 0, 0, 0);
        });
        if (!writes) {
            // Off the main thread only writes the tick does not race with: a fire time that stays
            // (not burning) and a player's food level (it changes only when the player acts).
            write(path, "Entity.setFireTicks(same,notBurning)", () -> {
                int ticks = en.getFireTicks();
                if (ticks <= 0) {
                    en.setFireTicks(ticks);
                }
            });
            if (en instanceof Player p) {
                read(path, "Player.getHealth", p::getHealth);
                write(path, "Player.setFoodLevel(same)", () -> p.setFoodLevel(p.getFoodLevel()));
                inventory(path, "PlayerInventory", p.getInventory(), false);
            }
            return;
        }
        write(path, "Entity.setFireTicks(same)", () -> en.setFireTicks(en.getFireTicks()));
        if (en instanceof Player p) {
            read(path, "Player.getHealth", p::getHealth);
            read(path, "Player.getFoodLevel", p::getFoodLevel);
            write(path, "Player.setFoodLevel(same)", () -> p.setFoodLevel(p.getFoodLevel()));
            inventory(path, "PlayerInventory", p.getInventory(), true);
            return;
        }
        write(path, "Entity.setVelocity(same)", () -> en.setVelocity(en.getVelocity()));
        if (en instanceof LivingEntity le) {
            read(path, "LivingEntity.getHealth", le::getHealth);
            read(path, "LivingEntity.getEyeLocation", le::getEyeLocation);
            write(path, "LivingEntity.setHealth(same)", () -> {
                double h = le.getHealth();
                AttributeInstance max = le.getAttribute(Attribute.MAX_HEALTH);
                if (h > 0 && !le.isDead() && max != null && h <= max.getValue()) {
                    le.setHealth(h);
                }
            });
        }
    }

    private void inventory(String path, String kind, Inventory inv, boolean writes) {
        read(path, kind + ".getSize", inv::getSize);
        read(path, kind + ".getContents", inv::getContents);
        read(path, kind + ".getViewers", inv::getViewers);
        if (!writes) {
            return;
        }
        write(path, kind + ".setItem(emptySlot,null)", () -> {
            int slot = inv.firstEmpty();
            if (slot >= 0) {
                inv.setItem(slot, null);
            }
        });
    }

    private static java.util.regex.Pattern skip() {
        String re = System.getProperty("behave.probe.skip", System.getenv("BEHAVE_PROBE_SKIP"));
        return re == null || re.isEmpty() ? null : java.util.regex.Pattern.compile(re);
    }

    private void write(String path, String what, Runnable r) {
        read(path, what, () -> {
            r.run();
            return null;
        });
    }

    private <T> T read(String path, String what, Supplier<T> r) {
        if (SKIP != null && SKIP.matcher(what).find()) {
            return null;
        }
        try {
            return r.get();
        } catch (Throwable t) {
            fail(path, what, t);
            return null;
        }
    }

    private void fail(String path, String what, Throwable t) {
        // Numbers and an object's own text ("CraftBlock{...}") vary by server and run.
        String msg =
                String.valueOf(t.getMessage()).replaceAll("\\w*\\{.*", "{}").replaceAll("-?[0-9]+(\\.[0-9]+)?", "#");
        String key = path + " " + what + " " + t.getClass().getSimpleName() + ": "
                + (msg.length() > 160 ? msg.substring(0, 160) : msg);
        if (failures.merge(key, 1, Integer::sum) == 1) {
            StringBuilder sb = new StringBuilder();
            StackTraceElement[] at = t.getStackTrace();
            for (int i = 0; i < Math.min(MAX_FRAMES, at.length); i++) {
                sb.append(i == 0 ? "" : " < ").append(at[i]);
            }
            traces.put(key, sb.toString());
        }
    }

    /**
     * The failures since the last take (key: path, call, exception and message; count and first
     * stack) and the paths probed; forgets them.
     */
    Map<String, Object> take() {
        Map<String, Object> out = new LinkedHashMap<>();
        Map<String, Object> f = new TreeMap<>();
        for (Map.Entry<String, Integer> x : failures.entrySet()) {
            f.put(x.getKey(), Map.of("n", x.getValue(), "at", traces.getOrDefault(x.getKey(), "")));
        }
        out.put("failures", f);
        out.put("probed", new TreeMap<>(counts));
        f.keySet().forEach(k -> {
            failures.remove(k);
            traces.remove(k);
        });
        counts.clear();
        return out;
    }

    /**
     * The probe world's generator: an empty world whose chunk data and limited regions get the
     * probe's reads and writes of the same block (Paper runs both on its generation threads).
     */
    private final class Gen extends ChunkGenerator {
        @Override
        public void generateNoise(WorldInfo info, Random random, int x, int z, ChunkData data) {
            int y = info.getMinHeight();
            read("Generator", "ChunkData.getType", () -> data.getType(0, y, 0));
            write("Generator", "ChunkData.setBlock(same)", () -> data.setBlock(0, y, 0, data.getBlockData(0, y, 0)));
            read("Generator", "WorldInfo.getName", info::getName);
        }

        @Override
        public List<BlockPopulator> getDefaultPopulators(World world) {
            return List.of(new BlockPopulator() {
                @Override
                public void populate(WorldInfo info, Random random, int x, int z, LimitedRegion region) {
                    int bx = x << 4;
                    int by = info.getMinHeight();
                    int bz = z << 4;
                    read("Populator", "LimitedRegion.getType", () -> region.getType(bx, by, bz));
                    write(
                            "Populator",
                            "LimitedRegion.setBlockData(same)",
                            () -> region.setBlockData(bx, by, bz, region.getBlockData(bx, by, bz)));
                    read(
                            "Populator",
                            "LimitedRegion.getEntities",
                            () -> region.getEntities().size());
                }
            });
        }
    }
}

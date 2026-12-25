// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit.examples.writeload;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicLongArray;
import java.util.concurrent.atomic.LongAdder;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;

/**
 * Write load for load tests: writes to the world from frequent events (move, interact, place,
 * break, damage), from a synchronous task in its own world, from an asynchronous task into
 * another world and from an overworld listener into another world, the way protection, logging
 * and gameplay plugins do. Every write that throws is counted (with its message) instead of
 * stopping the plugin. Once a second it writes the totals so far to {@code stats.json} in its
 * data folder: per kind the callbacks, writes, failed writes and the nanoseconds spent in the
 * callbacks (including any wait for another thread), and a log2 histogram of all callback times.
 */
public final class WriteLoadPlugin extends JavaPlugin implements Listener {
    /** The totals of one kind of callback. */
    static final class Kind {
        final LongAdder calls = new LongAdder();
        final LongAdder writes = new LongAdder();
        final LongAdder errors = new LongAdder();
        final LongAdder nanos = new LongAdder();
        final AtomicLong maxNanos = new AtomicLong();
    }

    /** Kinds in the order of stats.json. */
    private static final String[] KINDS = {
        "join",
        "move",
        "interact",
        "interact_entity",
        "place",
        "break",
        "damage",
        "sync_task",
        "async_other_world",
        "listener_other_world"
    };
    /** Distinct failure messages kept at most (more are counted under one entry). */
    private static final int MAX_MESSAGES = 100;

    private final Map<String, Kind> kinds = new LinkedHashMap<>();
    private final AtomicLongArray histogram = new AtomicLongArray(64);
    private final ConcurrentHashMap<String, LongAdder> messages = new ConcurrentHashMap<>();
    private final AtomicLong moves = new AtomicLong();
    private final AtomicLong toggles = new AtomicLong();
    private final Map<UUID, UUID> mobs = new HashMap<>();
    private NamespacedKey key;
    private volatile World other;
    private volatile boolean running = true;
    private Thread writer;
    private int next;
    private long ticks;

    @Override
    public void onEnable() {
        for (String name : KINDS) {
            kinds.put(name, new Kind());
        }
        key = new NamespacedKey(this, "moves");
        getDataFolder().mkdirs();
        getServer().getPluginManager().registerEvents(this, this);
        getServer().getScheduler().runTaskTimer(this, this::syncTask, 1L, 1L);
        getServer().getScheduler().runTaskTimerAsynchronously(this, this::asyncTask, 20L, 2L);
        Path stats = getDataFolder().toPath().resolve("stats.json");
        writer = new Thread(
                () -> {
                    while (running) {
                        writeStats(stats);
                        try {
                            Thread.sleep(1000);
                        } catch (InterruptedException e) {
                            return;
                        }
                    }
                },
                "WriteLoad stats");
        writer.setDaemon(true);
        writer.start();
    }

    @Override
    public void onDisable() {
        running = false;
        for (UUID mob : mobs.values()) {
            Entity cow = getServer().getEntity(mob);
            if (cow != null) {
                cow.remove();
            }
        }
        if (writer != null) {
            writer.interrupt();
        }
        writeStats(getDataFolder().toPath().resolve("stats.json"));
    }

    /** Runs {@code body} as one callback of {@code kind} and records its time. */
    private void timed(String kind, Runnable body) {
        Kind k = kinds.get(kind);
        long start = System.nanoTime();
        try {
            body.run();
        } catch (Throwable e) {
            failed(k, e);
        } finally {
            long nanos = System.nanoTime() - start;
            k.calls.increment();
            k.nanos.add(nanos);
            k.maxNanos.accumulateAndGet(nanos, Math::max);
            histogram.incrementAndGet(64 - Long.numberOfLeadingZeros(Math.max(nanos, 1)) - 1);
        }
    }

    /** One write of {@code kind}: a failure is counted, the callback goes on. */
    private void write(String kind, Runnable body) {
        Kind k = kinds.get(kind);
        k.writes.increment();
        try {
            body.run();
        } catch (Throwable e) {
            failed(k, e);
        }
    }

    private void failed(Kind k, Throwable e) {
        k.errors.increment();
        String message = e.getClass().getSimpleName() + ": " + String.valueOf(e.getMessage());
        message = message.replaceAll("[0-9]+", "#")
                .replace('"', '\'')
                .replace('\\', '/')
                .replaceAll("\\p{Cntrl}", " ");
        if (message.length() > 160) {
            message = message.substring(0, 160);
        }
        if (!messages.containsKey(message) && messages.size() >= MAX_MESSAGES) {
            message = "(other messages)";
        }
        messages.computeIfAbsent(message, m -> new LongAdder()).increment();
    }

    /** The other world of the cross-world writes: the Nether, else any second world. */
    private World other() {
        World world = other;
        if (world != null) {
            return world;
        }
        List<World> worlds = getServer().getWorlds();
        for (World w : worlds) {
            if (w.getEnvironment() == World.Environment.NETHER) {
                world = w;
            }
        }
        if (world == null && worlds.size() > 1) {
            world = worlds.get(1);
        }
        other = world;
        return world;
    }

    /** Swaps a block between two materials (a real change every time). */
    private void toggle(Block block, Material a, Material b) {
        block.setType(block.getType() == a ? b : a);
    }

    /** Swaps a dirt-like block between dirt and coarse dirt; leaves other blocks alone. */
    private void toggleGround(Block block) {
        Material type = block.getType();
        if (type == Material.DIRT || type == Material.GRASS_BLOCK) {
            block.setType(Material.COARSE_DIRT);
        } else if (type == Material.COARSE_DIRT) {
            block.setBlockData(Material.DIRT.createBlockData());
        }
    }

    private void writePlayer(String kind, Player player, boolean all) {
        write(kind, () -> player.getPersistentDataContainer().set(key, PersistentDataType.LONG, moves.get()));
        if (all) {
            write(kind, () -> player.setVelocity(player.getVelocity()));
            write(kind, () -> player.addPotionEffect(new PotionEffect(PotionEffectType.SPEED, 40, 0, true, false)));
        }
    }

    /** Writes into the other world: reads a block of its spawn chunk and changes it. */
    private void writeOther(String kind, int x) {
        World world = other();
        if (world == null) {
            return;
        }
        write(kind, () -> toggle(world.getBlockAt(x, 100, 8), Material.NETHERRACK, Material.BLACKSTONE));
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        timed("join", () -> write("join", () -> event.getPlayer().setGameMode(GameMode.SURVIVAL)));
    }

    @EventHandler
    public void onMove(PlayerMoveEvent event) {
        long n = moves.incrementAndGet();
        Player player = event.getPlayer();
        timed("move", () -> writePlayer("move", player, n % 10 == 0));
        World world = other();
        if (n % 50 == 0 && world != null && !player.getWorld().equals(world)) {
            timed("listener_other_world", () -> writeOther("listener_other_world", 9));
        }
    }

    @EventHandler
    public void onInteract(PlayerInteractEvent event) {
        timed("interact", () -> writePlayer("interact", event.getPlayer(), true));
    }

    @EventHandler
    public void onInteractEntity(PlayerInteractEntityEvent event) {
        timed("interact_entity", () -> {
            writePlayer("interact_entity", event.getPlayer(), true);
            Entity target = event.getRightClicked();
            write(
                    "interact_entity",
                    () -> target.getPersistentDataContainer().set(key, PersistentDataType.LONG, moves.get()));
        });
    }

    @EventHandler
    public void onPlace(BlockPlaceEvent event) {
        Block below = event.getBlockPlaced().getRelative(BlockFace.DOWN);
        timed("place", () -> write("place", () -> toggleGround(below)));
    }

    @EventHandler
    public void onBreak(BlockBreakEvent event) {
        Block below = event.getBlock().getRelative(BlockFace.DOWN);
        timed("break", () -> write("break", () -> toggleGround(below)));
    }

    @EventHandler
    public void onDamage(EntityDamageEvent event) {
        if (!(event.getEntity() instanceof LivingEntity living)) {
            return;
        }
        timed(
                "damage",
                () -> write("damage", () -> {
                    AttributeInstance max = living.getAttribute(Attribute.MAX_HEALTH);
                    double cap = max == null ? living.getHealth() : max.getValue();
                    living.setHealth(Math.min(cap, living.getHealth() + 0.5));
                }));
    }

    /**
     * Every tick in its own world: feeds up to 32 players (round robin) and changes a block above
     * the spawn; every 5 s gives dirt to players low on it (what survival load bots place) and
     * puts a cow next to every eighth player without one (what they attack).
     */
    private void syncTask() {
        ticks++;
        timed("sync_task", () -> {
            List<Player> players = new ArrayList<>(getServer().getOnlinePlayers());
            World world = getServer().getWorlds().get(0);
            if (ticks == 1) {
                World w = other();
                if (w != null) {
                    write("sync_task", () -> w.addPluginChunkTicket(0, 0, this));
                }
            }
            Location spawn = world.getSpawnLocation();
            write(
                    "sync_task",
                    () -> toggle(
                            world.getBlockAt(
                                    spawn.getBlockX(),
                                    Math.min(spawn.getBlockY() + 20, world.getMaxHeight() - 1),
                                    spawn.getBlockZ()),
                            Material.AIR,
                            Material.GLASS));
            for (int i = 0; i < Math.min(32, players.size()); i++) {
                Player p = players.get(next++ % players.size());
                write("sync_task", () -> {
                    p.setFoodLevel(20);
                    p.setSaturation(5.0f);
                });
            }
            if (ticks % 100 == 0) {
                supply(players);
            }
        });
    }

    private void supply(List<Player> players) {
        for (Player p : players) {
            if (!p.getWorld().equals(getServer().getWorlds().get(0))) {
                continue;
            }
            write("sync_task", () -> {
                if (!p.getInventory().contains(Material.DIRT, 16)) {
                    p.getInventory().addItem(new ItemStack(Material.DIRT, 64));
                }
            });
            // Every eighth player only: a load bot chases any mob within 16 blocks before it builds.
            if ((p.getUniqueId().hashCode() & 7) != 0) {
                continue;
            }
            UUID mob = mobs.get(p.getUniqueId());
            Entity alive = mob == null ? null : getServer().getEntity(mob);
            if (alive == null || alive.isDead()) {
                write("sync_task", () -> {
                    Location at = p.getLocation().add(3, 0, 0);
                    at.setY(p.getWorld().getHighestBlockYAt(at) + 1);
                    Entity cow = p.getWorld().spawnEntity(at, EntityType.COW);
                    // Not saved with the world: a test leaves no mobs behind for later runs.
                    cow.setPersistent(false);
                    mobs.put(p.getUniqueId(), cow.getUniqueId());
                });
            }
        }
    }

    /** Every 2 ticks off the main thread: reads and changes a block in the other world. */
    private void asyncTask() {
        timed(
                "async_other_world",
                () -> writeOther("async_other_world", 8 + (int) (toggles.incrementAndGet() % 2) * 2));
    }

    private void writeStats(Path file) {
        StringBuilder out = new StringBuilder("{\"time_ms\":").append(System.currentTimeMillis());
        out.append(",\"kinds\":{");
        boolean first = true;
        for (Map.Entry<String, Kind> e : kinds.entrySet()) {
            Kind k = e.getValue();
            out.append(first ? "" : ",")
                    .append('"')
                    .append(e.getKey())
                    .append("\":{")
                    .append("\"calls\":")
                    .append(k.calls.sum())
                    .append(",\"writes\":")
                    .append(k.writes.sum())
                    .append(",\"errors\":")
                    .append(k.errors.sum())
                    .append(",\"ns\":")
                    .append(k.nanos.sum())
                    .append(",\"max_ns\":")
                    .append(k.maxNanos.get())
                    .append('}');
            first = false;
        }
        out.append("},\"hist_log2_ns\":[");
        for (int i = 0; i < histogram.length(); i++) {
            out.append(i == 0 ? "" : ",").append(histogram.get(i));
        }
        out.append("],\"errors\":{");
        first = true;
        for (Map.Entry<String, LongAdder> e : messages.entrySet()) {
            out.append(first ? "" : ",")
                    .append('"')
                    .append(e.getKey())
                    .append("\":")
                    .append(e.getValue().sum());
            first = false;
        }
        out.append("}}\n");
        try {
            Path tmp = file.resolveSibling("stats.json.tmp");
            Files.writeString(tmp, out, StandardCharsets.UTF_8);
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            getLogger().warning("stats.json: " + e);
        }
    }
}

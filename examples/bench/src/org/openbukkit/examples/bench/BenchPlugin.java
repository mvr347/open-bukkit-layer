// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit.examples.bench;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.function.LongUnaryOperator;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.EventHandler;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * {@code /vbench}: per-call costs of common Bukkit API calls (median of 5 rounds after 3 warm-ups);
 * {@code /vbench items}: those of item writes alone.
 */
public final class BenchPlugin extends JavaPlugin implements Listener {
    /** A custom event with one listener. */
    public static final class BenchEvent extends Event {
        private static final HandlerList HANDLERS = new HandlerList();

        @Override
        public HandlerList getHandlers() {
            return HANDLERS;
        }

        public static HandlerList getHandlerList() {
            return HANDLERS;
        }
    }

    private static volatile long sink;

    @Override
    public void onEnable() {
        getServer().getPluginManager().registerEvents(this, this);
    }

    @EventHandler
    public void onBench(BenchEvent event) {
        sink++;
    }

    /** Counts the {@code EntityDamageEvent}s it gets: the one trivial listener of {@code /vbench events}. */
    public static final class DamageCounter implements Listener {
        long events;

        @EventHandler
        public void onDamage(org.bukkit.event.entity.EntityDamageEvent event) {
            events++;
        }
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (args.length > 0 && args[0].equals("events")) {
            getServer().getScheduler().runTask(this, () -> events(sender));
            return true;
        }
        if (args.length > 0 && args[0].equals("mem")) {
            getServer().getScheduler().runTask(this, () -> say(sender, memory()));
            return true;
        }
        if (args.length > 0 && args[0].equals("items")) {
            getServer().getScheduler().runTask(this, () -> {
                List<String> out = new ArrayList<>();
                items(out, getServer().getName(), getServer().getWorlds().get(0));
                out.forEach(line -> say(sender, line));
                say(sender, getServer().getName() + " vbench done");
            });
            return true;
        }
        getServer().getScheduler().runTask(this, () -> {
            for (String line : run()) {
                sender.sendMessage(line);
                getLogger().info(line);
            }
            perTick(sender);
        });
        return true;
    }

    private static double median(long n, LongUnaryOperator round) {
        double[] r = new double[5];
        for (int i = 0; i < 8; i++) {
            long start = System.nanoTime();
            var _ = round.applyAsLong(n);
            long ns = System.nanoTime() - start;
            if (i >= 3) {
                r[i - 3] = (double) ns / n;
            }
        }
        Arrays.sort(r);
        return r[2];
    }

    private void say(CommandSender sender, String line) {
        sender.sendMessage(line);
        getLogger().info(line);
    }

    /** The Java heap: in use now and after a full collection, committed, the limit, the collectors. */
    private String memory() {
        Runtime rt = Runtime.getRuntime();
        long used = rt.totalMemory() - rt.freeMemory();
        System.gc();
        long live = rt.totalMemory() - rt.freeMemory();
        String gcs = java.lang.management.ManagementFactory.getGarbageCollectorMXBeans().stream()
                .map(java.lang.management.GarbageCollectorMXBean::getName)
                .reduce((a, b) -> a + "/" + b)
                .orElse("?");
        double mib = 1024.0 * 1024.0;
        return String.format(
                "%s vbench mem: heap used %.1f MiB, after GC %.1f MiB, committed %.1f MiB, max %.1f MiB, gc %s",
                getServer().getName(), used / mib, live / mib, rt.totalMemory() / mib, rt.maxMemory() / mib, gcs);
    }

    /**
     * {@code /vbench events}: the cost of a synchronous, cancellable server event that reaches the
     * plugins. {@code Damageable.damage} on an iron golem without AI (out_of_world damage of
     * 0.0005, no armor; its invulnerability ticks set to 0 before each call and its health back to
     * full before each round, so every call fires {@code EntityDamageEvent}) runs the server's
     * damage code, which fires the event; on the layer that event comes from the native server,
     * through the event upcall into the JVM. After 20 warm-up rounds, measured with the listeners
     * the server has at the start (none, or those of the installed plugins); then three times with
     * one trivial listener more and without it again (on the layer the server keeps delivering the
     * event: the crossing without a Bukkit listener). The differences are the event's cost. 5000
     * calls per round, timed in the thread's CPU time; median and range of the rounds in ns per call.
     */
    private void events(CommandSender sender) {
        World world = getServer().getWorlds().get(0);
        String server = getServer().getName();
        Golem golem = golem(world);
        LongUnaryOperator round = golem.round();
        var handlers = org.bukkit.event.entity.EntityDamageEvent.getHandlerList();
        say(
                sender,
                server + " vbench events: EntityDamageEvent listeners at the start: "
                        + handlers.getRegisteredListeners().length);
        rounds(round, 20);
        say(sender, line(server, "Damageable.damage (listeners at the start)", rounds(round, 7)));
        DamageCounter counter = new DamageCounter();
        List<Double> with = new ArrayList<>();
        List<Double> without = new ArrayList<>();
        for (int k = 0; k < 3; k++) {
            getServer().getPluginManager().registerEvents(counter, this);
            rounds(round, 3);
            with.addAll(rounds(round, 7));
            HandlerList.unregisterAll(counter);
            rounds(round, 3);
            without.addAll(rounds(round, 7));
        }
        say(sender, line(server, "Damageable.damage (+1 trivial listener)", with));
        say(sender, line(server, "Damageable.damage (listener removed again)", without));
        say(sender, server + " vbench events: the trivial listener got " + counter.events + " of 150000 events");
        golem.remove(this);
        say(sender, server + " vbench events done");
    }

    /**
     * An iron golem without AI at 8.5 250 8.5 (its chunk held by a ticket) and a round of
     * {@code n} {@code Damageable.damage} calls on it: out_of_world damage of 0.0005, its
     * invulnerability ticks set to 0 before each call and its health back to full before the
     * round, so that every call fires {@code EntityDamageEvent}.
     */
    private record Golem(LivingEntity entity, LongUnaryOperator round) {
        void remove(JavaPlugin plugin) {
            entity.remove();
            entity.getWorld().getChunkAt(0, 0).removePluginChunkTicket(plugin);
        }
    }

    private Golem golem(World world) {
        world.getChunkAt(0, 0).addPluginChunkTicket(this);
        LivingEntity golem =
                (LivingEntity) world.spawnEntity(new Location(world, 8.5, 250, 8.5), EntityType.IRON_GOLEM);
        golem.setAI(false);
        golem.setGravity(false);
        golem.setSilent(true);
        var source = org.bukkit.damage.DamageSource.builder(org.bukkit.damage.DamageType.OUT_OF_WORLD)
                .build();
        double full = golem.getHealth();
        return new Golem(golem, n -> {
            golem.setHealth(full);
            for (long i = 0; i < n; i++) {
                golem.setNoDamageTicks(0);
                golem.damage(0.0005, source);
            }
            return n;
        });
    }

    /** `count` rounds of 5000 calls: ns per call of each, in the thread's CPU time. */
    private static List<Double> rounds(LongUnaryOperator round, int count) {
        int n = 5000;
        List<Double> r = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            long start = CPU.getCurrentThreadCpuTime();
            var _ = round.applyAsLong(n);
            r.add((double) (CPU.getCurrentThreadCpuTime() - start) / n);
        }
        return r;
    }

    private static double middle(List<Double> rounds) {
        List<Double> r = new ArrayList<>(rounds);
        r.sort(null);
        return r.get(r.size() / 2);
    }

    private static String line(String server, String name, List<Double> rounds) {
        List<Double> r = new ArrayList<>(rounds);
        r.sort(null);
        return String.format(
                "%s vbench %s: %.1f ns (range %.1f-%.1f)",
                server, name, r.get(r.size() / 2), r.get(0), r.get(r.size() - 1));
    }

    /**
     * Bulk reads as world scanners make them: every block of 14 × 14 loaded chunks (19.3 M
     * {@code World.getBlockAt(..).getType()} calls) layer by layer (y outermost, as VoxelBench's
     * cleanup) and column by column (y innermost), each once to warm up and once timed; then the
     * same layers with every water block set to stone and back (reads between writes).
     */
    private void scan(List<String> out, String server, World world) {
        for (int cx = -7; cx < 7; cx++) {
            for (int cz = -7; cz < 7; cz++) {
                world.getChunkAt(cx, cz).addPluginChunkTicket(this);
            }
        }
        int min = world.getMinHeight();
        int max = world.getMaxHeight();
        for (int order = 0; order < 2; order++) {
            long ns = 0;
            long solid = 0;
            for (int round = 0; round < 2; round++) {
                long start = System.nanoTime();
                solid = 0;
                if (order == 0) {
                    for (int y = max - 1; y >= min; y--) {
                        for (int x = -112; x < 112; x++) {
                            for (int z = -112; z < 112; z++) {
                                solid += world.getBlockAt(x, y, z).getType().isAir() ? 0 : 1;
                            }
                        }
                    }
                } else {
                    for (int x = -112; x < 112; x++) {
                        for (int z = -112; z < 112; z++) {
                            for (int y = min; y < max; y++) {
                                solid += world.getBlockAt(x, y, z).getType().isAir() ? 0 : 1;
                            }
                        }
                    }
                }
                ns = System.nanoTime() - start;
            }
            long calls = 224L * 224 * (max - min);
            if (order == 0) {
                long snapshot = 0;
                for (int cx = -7; cx < 7; cx++) {
                    for (int cz = -7; cz < 7; cz++) {
                        org.bukkit.ChunkSnapshot chunk =
                                world.getChunkAt(cx, cz).getChunkSnapshot();
                        for (int y = min; y < max; y++) {
                            for (int x = 0; x < 16; x++) {
                                for (int z = 0; z < 16; z++) {
                                    snapshot += chunk.getBlockType(x, y, z).isAir() ? 0 : 1;
                                }
                            }
                        }
                    }
                }
                out.add(server + " vbench scan check: chunk snapshots have " + snapshot + " blocks not air");
            }
            out.add(String.format(
                    "%s vbench scan %s (%d getType, %d not air): %d ms, %.1f ns per call",
                    server, order == 0 ? "y outer" : "y inner", calls, solid, ns / 1_000_000, (double) ns / calls));
        }
        long start = System.nanoTime();
        long reads = 0;
        long writes = 0;
        for (int y = 70; y >= 50; y--) {
            for (int x = -112; x < 112; x++) {
                for (int z = -112; z < 112; z++) {
                    Block block = world.getBlockAt(x, y, z);
                    reads++;
                    if (block.getType() == Material.WATER) {
                        block.setType(Material.STONE, false);
                        block.setType(Material.WATER, false);
                        writes += 2;
                    }
                }
            }
        }
        out.add(String.format(
                "%s vbench scan with writes (%d getType, %d setType): %d ms",
                server, reads, writes, (System.nanoTime() - start) / 1_000_000));
        for (int cx = -7; cx < 7; cx++) {
            for (int cz = -7; cz < 7; cz++) {
                world.getChunkAt(cx, cz).removePluginChunkTicket(this);
            }
        }
    }

    /** A getter read once per entity and tick, as plugins read entities from tick handlers. */
    private record TickProbe(String name, java.util.function.ToDoubleFunction<Entity> read) {}

    private static final java.lang.management.ThreadMXBean CPU =
            java.lang.management.ManagementFactory.getThreadMXBean();

    private static final List<TickProbe> TICK_PROBES = List.of(
            new TickProbe("Entity.getLocation", e -> {
                Location at = e.getLocation();
                if (at == null) {
                    throw new IllegalStateException(
                            "getLocation is null: " + e.getClass().getName() + " " + e);
                }
                return at.getY();
            }),
            new TickProbe("Entity.isValid", e -> e.isValid() ? 1 : 0),
            new TickProbe("Entity.getType", e -> e.getType().ordinal()),
            new TickProbe("Entity.getVelocity", e -> e.getVelocity().getY()),
            new TickProbe("Entity.isOnGround", e -> e.isOnGround() ? 1 : 0),
            new TickProbe("LivingEntity.getHealth", e -> e instanceof LivingEntity l ? l.getHealth() : 0));

    /**
     * Per tick: every probe once on each entity a plugin holds across ticks (the players and 100
     * armor stands spawned at 0 65 0), and the main world's entities from {@code getEntities}
     * with {@code getLocation} each, as plugins look at all entities every tick; one probe per
     * tick, 40 times each after 5 warm-up ticks, the median counts, in ns per entity. A new tick starts with
     * nothing the server cached for the previous one, so this is the cost of a first read, unlike
     * the loops above that read one entity again and again. Timed in the thread's CPU time: a
     * busy machine that takes the CPU away mid-loop does not count.
     */
    private void perTick(CommandSender sender) {
        World world = getServer().getWorlds().get(0);
        List<Entity> held = new ArrayList<>(getServer().getOnlinePlayers());
        for (int i = 0; i < 100; i++) {
            held.add(
                    world.spawnEntity(new Location(world, (i % 10) - 4.5, 65, (i / 10) - 4.5), EntityType.ARMOR_STAND));
        }
        String server = getServer().getName();
        double[][] ns = new double[TICK_PROBES.size() + 1][40];
        int[] tick = {0};
        long[] entities = {0};
        getServer()
                .getScheduler()
                .runTaskTimer(
                        this,
                        task -> {
                            int t = tick[0]++;
                            if (t < 5) {
                                return;
                            }
                            int probes = TICK_PROBES.size() + 1;
                            if (t < 5 + 40 * probes) {
                                // One probe per tick, so none reads what another one cached in the same tick.
                                int p = (t - 5) % probes;
                                int sample = (t - 5) / probes;
                                double h = 0;
                                if (p < TICK_PROBES.size()) {
                                    var read = TICK_PROBES.get(p).read();
                                    long start = CPU.getCurrentThreadCpuTime();
                                    for (Entity e : held) {
                                        h += read.applyAsDouble(e);
                                    }
                                    ns[p][sample] = (double) (CPU.getCurrentThreadCpuTime() - start) / held.size();
                                } else {
                                    long start = CPU.getCurrentThreadCpuTime();
                                    List<Entity> all = world.getEntities();
                                    for (Entity e : all) {
                                        h += e.getLocation().getY();
                                    }
                                    ns[p][sample] =
                                            (double) (CPU.getCurrentThreadCpuTime() - start) / Math.max(1, all.size());
                                    entities[0] = all.size();
                                }
                                sink += (long) h;
                                return;
                            }
                            task.cancel();
                            held.subList(held.size() - 100, held.size()).forEach(Entity::remove);
                            getLogger()
                                    .info(server + " vbench: " + held.size() + " held entities, " + entities[0]
                                            + " in the world");
                            for (int p = 0; p <= TICK_PROBES.size(); p++) {
                                Arrays.sort(ns[p]);
                                String name = p < TICK_PROBES.size()
                                        ? "per tick " + TICK_PROBES.get(p).name()
                                        : "per tick World.getEntities + Entity.getLocation";
                                String line = String.format("%s vbench %s: %.1f ns", server, name, ns[p][20]);
                                sender.sendMessage(line);
                                getLogger().info(line);
                            }
                            getLogger().info(server + " vbench done");
                        },
                        1,
                        1);
    }

    /**
     * A chest's live inventory (14 of 27 slots filled) read whole and written slot by slot, the
     * highest block of columns around 0 0, and particles for the world's players.
     */
    private void containers(List<String> out, String server, World world) {
        Block chest = world.getBlockAt(2, 300, 2);
        chest.setType(Material.CHEST);
        org.bukkit.inventory.Inventory inv = ((org.bukkit.block.Container) chest.getState()).getInventory();
        for (int i = 0; i < 27; i += 2) {
            inv.setItem(i, new org.bukkit.inventory.ItemStack(i % 4 == 0 ? Material.STONE : Material.DIAMOND, 1 + i));
        }
        out.add(String.format(
                "%s vbench Inventory.getContents (chest): %.1f ns",
                server, median(10_000, n -> {
                    long h = 0;
                    for (long i = 0; i < n; i++) {
                        h += inv.getContents().length;
                    }
                    return sink = h;
                })));
        org.bukkit.inventory.ItemStack dirt = new org.bukkit.inventory.ItemStack(Material.DIRT, 3);
        out.add(String.format(
                "%s vbench Inventory.setItem (chest): %.1f ns",
                server, median(10_000, n -> {
                    for (long i = 0; i < n; i++) {
                        inv.setItem(1 + 2 * (int) (i % 13), (i & 1) == 0 ? dirt : null);
                    }
                    return n;
                })));
        inv.clear();
        chest.setType(Material.AIR);
        out.add(String.format(
                "%s vbench World.getHighestBlockYAt: %.1f ns",
                server, median(100_000, n -> {
                    long h = 0;
                    for (long i = 0; i < n; i++) {
                        h += world.getHighestBlockYAt((int) (i & 15), (int) ((i >> 4) & 15));
                    }
                    return sink = h;
                })));
        out.add(String.format(
                "%s vbench World.spawnParticle: %.1f ns",
                server, median(10_000, n -> {
                    for (long i = 0; i < n; i++) {
                        world.spawnParticle(org.bukkit.Particle.FLAME, 0.5, 66, 0.5, 1);
                    }
                    return n;
                })));
    }

    /** An item as plugin menus show it: name, lore, a hidden enchantment, model data and a plugin's own value. */
    private org.bukkit.inventory.ItemStack dataItem(int i) {
        var item = new org.bukkit.inventory.ItemStack(Material.DIAMOND_SWORD);
        var meta = item.getItemMeta();
        meta.displayName(net.kyori.adventure.text.Component.text(
                "Menu item " + i, net.kyori.adventure.text.format.NamedTextColor.GOLD));
        List<net.kyori.adventure.text.Component> lore = new ArrayList<>();
        for (int k = 0; k < 4; k++) {
            lore.add(net.kyori.adventure.text.Component.text(
                    "Line " + k + " of item " + i, net.kyori.adventure.text.format.NamedTextColor.GRAY));
        }
        meta.lore(lore);
        meta.addEnchant(org.bukkit.enchantments.Enchantment.SHARPNESS, 5, true);
        meta.addItemFlags(org.bukkit.inventory.ItemFlag.HIDE_ENCHANTS);
        meta.setCustomModelData(1000 + i);
        meta.getPersistentDataContainer()
                .set(
                        new org.bukkit.NamespacedKey(this, "id"),
                        org.bukkit.persistence.PersistentDataType.STRING,
                        "menu-" + i);
        item.setItemMeta(meta);
        return item;
    }

    /** {@link #median} with as many calls per round as fill 20 ms. */
    private static double timed(LongUnaryOperator round) {
        long n = 1;
        while (true) {
            long start = System.nanoTime();
            var _ = round.applyAsLong(n);
            if (System.nanoTime() - start >= 20_000_000) {
                return median(n, round);
            }
            n *= 2;
        }
    }

    private void writes(
            List<String> out,
            String server,
            String where,
            org.bukkit.inventory.Inventory inv,
            String kind,
            org.bukkit.inventory.ItemStack[] items) {
        int size = inv.getSize();
        org.bukkit.inventory.ItemStack[] part = Arrays.copyOf(items, size);
        out.add(String.format(
                "%s vbench setContents %s (%s): %.1f ns",
                server, kind, where, timed(n -> {
                    for (long i = 0; i < n; i++) {
                        inv.setContents(part);
                    }
                    return n;
                })));
        out.add(String.format(
                "%s vbench setItem %s (%s): %.1f ns",
                server, kind, where, timed(n -> {
                    for (long i = 0; i < n; i++) {
                        inv.setItem((int) (i % size), part[(int) (i % size)]);
                    }
                    return n;
                })));
        inv.clear();
    }

    /** Item writes into a menu nobody has open, one a player has open, and a chest, with and without item data. */
    private void items(List<String> out, String server, World world) {
        org.bukkit.inventory.ItemStack[] plain = new org.bukkit.inventory.ItemStack[54];
        org.bukkit.inventory.ItemStack[] data = new org.bukkit.inventory.ItemStack[54];
        for (int i = 0; i < 54; i++) {
            plain[i] = new org.bukkit.inventory.ItemStack(Material.STONE, 1 + i);
            data[i] = dataItem(i);
        }
        var menu = getServer().createInventory(null, 54, net.kyori.adventure.text.Component.text("Menu"));
        writes(out, server, "menu", menu, "plain", plain);
        writes(out, server, "menu", menu, "data", data);
        out.add(String.format(
                "%s vbench build one item with data: %.1f ns",
                server, timed(n -> {
                    for (long i = 0; i < n; i++) {
                        sink = dataItem((int) (i % 54)).getAmount();
                    }
                    return n;
                })));
        LongUnaryOperator refill = n -> {
            for (long i = 0; i < n; i++) {
                org.bukkit.inventory.ItemStack[] fresh = new org.bukkit.inventory.ItemStack[54];
                Arrays.setAll(fresh, this::dataItem);
                menu.setContents(fresh);
            }
            return n;
        };
        out.add(String.format(
                "%s vbench build 54 items with data and setContents (menu): %.1f ns", server, timed(refill)));
        Player player = getServer().getOnlinePlayers().stream().findFirst().orElse(null);
        if (player != null) {
            player.openInventory(menu);
            writes(out, server, "open menu", menu, "plain", plain);
            writes(out, server, "open menu", menu, "data", data);
            out.add(String.format(
                    "%s vbench build 54 items with data and setContents (open menu): %.1f ns", server, timed(refill)));
            int[] next = {54};
            out.add(String.format(
                    "%s vbench build 54 items with new data and setContents (open menu): %.1f ns",
                    server, timed(n -> {
                        for (long i = 0; i < n; i++) {
                            org.bukkit.inventory.ItemStack[] fresh = new org.bukkit.inventory.ItemStack[54];
                            Arrays.setAll(fresh, k -> dataItem(next[0]++));
                            menu.setContents(fresh);
                        }
                        return n;
                    })));
            player.closeInventory();
        }
        Block chest = world.getBlockAt(2, 300, 2);
        chest.setType(Material.CHEST);
        var inv = ((org.bukkit.block.Container) chest.getState()).getInventory();
        writes(out, server, "chest", inv, "plain", plain);
        writes(out, server, "chest", inv, "data", data);
        chest.setType(Material.AIR);
    }

    private List<String> run() {
        List<String> out = new ArrayList<>();
        String server = getServer().getName();
        World world = getServer().getWorlds().get(0);
        Block block = world.getBlockAt(0, 64, 0);
        out.add(server + " vbench: block at 0 64 0 is " + block.getType());
        out.add(String.format(
                "%s vbench Block.getType (same Block): %.1f ns",
                server, median(1_000_000, n -> {
                    long h = 0;
                    for (long i = 0; i < n; i++) {
                        h += block.getType().ordinal();
                    }
                    return sink = h;
                })));
        out.add(String.format(
                "%s vbench World.getBlockAt(..).getType: %.1f ns",
                server, median(1_000_000, n -> {
                    long h = 0;
                    for (long i = 0; i < n; i++) {
                        h += world.getBlockAt((int) (i & 15), 64, (int) ((i >> 4) & 15))
                                .getType()
                                .ordinal();
                    }
                    return sink = h;
                })));
        scan(out, server, world);
        Block high = world.getBlockAt(0, 300, 0);
        out.add(String.format(
                "%s vbench Block.setType (physics on): %.1f ns",
                server, median(20_000, n -> {
                    for (long i = 0; i < n; i++) {
                        high.setType((i & 1) == 0 ? Material.STONE : Material.DIRT);
                    }
                    return n;
                })));
        high.setType(Material.AIR);
        containers(out, server, world);
        items(out, server, world);
        Location center = new Location(world, 0.5, 65, 0.5);
        Collection<Entity> near = world.getNearbyEntities(center, 8, 8, 8);
        Entity entity =
                near.stream().filter(e -> !(e instanceof Player)).findFirst().orElse(null);
        out.add(server + " vbench: " + near.size() + " entities near 0 65 0");
        if (entity != null) {
            out.add(String.format(
                    "%s vbench Entity.getLocation: %.1f ns",
                    server, median(1_000_000, n -> {
                        double h = 0;
                        for (long i = 0; i < n; i++) {
                            h += entity.getLocation().getY();
                        }
                        return sink = (long) h;
                    })));
        }
        out.add(String.format(
                "%s vbench World.getNearbyEntities(8): %.1f ns",
                server, median(100_000, n -> {
                    long h = 0;
                    for (long i = 0; i < n; i++) {
                        h += world.getNearbyEntities(center, 8, 8, 8).size();
                    }
                    return sink = h;
                })));
        Player player = getServer().getOnlinePlayers().stream().findFirst().orElse(null);
        if (player != null) {
            out.add(String.format(
                    "%s vbench Player.sendMessage: %.1f ns",
                    server, median(10_000, n -> {
                        for (long i = 0; i < n; i++) {
                            player.sendMessage("vbench " + i);
                        }
                        return n;
                    })));
        }
        out.add(String.format(
                "%s vbench callEvent (1 listener): %.1f ns",
                server, median(1_000_000, n -> {
                    for (long i = 0; i < n; i++) {
                        getServer().getPluginManager().callEvent(new BenchEvent());
                    }
                    return n;
                })));
        // A cancellable server event with one trivial listener and with none, in turns and in the
        // thread's CPU time: on the layer the event crosses from the native server into the JVM
        // (see /vbench events); the ratio of the two is its cost on this machine. The other
        // plugins' listeners are off meanwhile, so that it measures the event, not what they do.
        Golem golem = golem(world);
        HandlerList handlers = org.bukkit.event.entity.EntityDamageEvent.getHandlerList();
        List<org.bukkit.plugin.RegisteredListener> others = Arrays.asList(handlers.getRegisteredListeners());
        others.forEach(handlers::unregister);
        DamageCounter counter = new DamageCounter();
        List<Double> with = new ArrayList<>();
        List<Double> without = new ArrayList<>();
        try {
            for (int k = 0; k < 6; k++) {
                getServer().getPluginManager().registerEvents(counter, this);
                rounds(golem.round(), k == 0 ? 10 : 1);
                with.addAll(rounds(golem.round(), 3));
                HandlerList.unregisterAll(counter);
                rounds(golem.round(), k == 0 ? 10 : 1);
                without.addAll(rounds(golem.round(), 3));
            }
        } finally {
            HandlerList.unregisterAll(counter);
            handlers.registerAll(others);
            golem.remove(this);
        }
        out.add(String.format("%s vbench Damageable.damage (1 damage listener): %.1f ns", server, middle(with)));
        out.add(String.format("%s vbench Damageable.damage (no damage listener): %.1f ns", server, middle(without)));
        return out;
    }
}

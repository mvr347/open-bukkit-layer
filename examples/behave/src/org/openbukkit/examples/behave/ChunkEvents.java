// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit.examples.behave;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.WorldCreator;
import org.bukkit.attribute.Attribute;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Interaction;
import org.bukkit.entity.Marker;
import org.bukkit.entity.Pig;
import org.bukkit.entity.TextDisplay;
import org.bukkit.entity.Zombie;
import org.bukkit.entity.minecart.StorageMinecart;
import org.bukkit.event.EventHandler;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.world.ChunkLoadEvent;
import org.bukkit.event.world.ChunkUnloadEvent;
import org.bukkit.event.world.EntitiesLoadEvent;
import org.bukkit.event.world.EntitiesUnloadEvent;
import org.bukkit.event.world.WorldSaveEvent;
import org.bukkit.generator.ChunkGenerator;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.util.EulerAngle;

/**
 * What plugins find and may do in the events of a chunk that loads and unloads, in an empty world
 * of its own: {@code chunkevents start} fills three chunks, {@code unload} lets them go, {@code
 * load} gets them back (each with a save in its load event), {@code flush} too with a save that waits for the disk, {@code raise <x>} makes a chunk that
 * is only a neighbour's border full and reads it at once, {@code moved} has a pig load one in its
 * own tick, {@code said} answers what was seen since the last answer, {@code reopen} saves and drops the world and opens
 * it from its files, {@code open} does that after a restart, {@code end} drops the world. {@code removes}
 * puts entities into a chunk {@code World.loadChunk} loaded and into one whose ticket goes at once, and
 * removes those of the second three ticks later, when one of a third is needed again; {@code removes-kept} removes those of the first, and
 * {@code removes-back} loads both chunks again. {@code changes} changes entities in a chunk that is not
 * loaded any more, {@code changes-back} loads it again.
 */
final class ChunkEvents implements Listener {
    private static final int[] CHUNKS = {10, 20, 30};
    /** A chunk only {@code World.loadChunk} loads, and one that leaves two ticks before its entities are removed. */
    private static final int KEPT = 60;

    private static final int LEFT = 90;
    private static final int BACK = 120;
    /** A chunk whose entities are changed once it is not loaded. */
    private static final int CHANGED = 150;

    /** A chunk whose entities are teleported and ride once it is not loaded. */
    private static final int MOVED = 180;

    private static ChunkEvents active;

    private final JavaPlugin plugin = JavaPlugin.getPlugin(BehavePlugin.class);
    private final NamespacedKey key = new NamespacedKey(plugin, "chunkevents");
    private final World world;
    private final Map<String, List<Object>> seen = new TreeMap<>();
    private final Map<Integer, List<Entity>> held = new HashMap<>();
    private boolean saves;
    /** Whether a save was asked for whose event did not come yet: the server saves the world by itself, too. */
    private boolean asked;

    private boolean flush;
    private boolean moved;

    private ChunkEvents(World world) {
        this.world = world;
    }

    static Object run(String[] a) {
        if (a[0].equals("start") || a[0].equals("open")) {
            open();
            if (a[0].equals("start")) active.fill();
            return "ok";
        }
        ChunkEvents now = active;
        switch (a[0]) {
            case "unload" -> now.world.removePluginChunkTickets(now.plugin);
            case "load" -> now.load(false);
            case "flush" -> now.load(true);
            case "raise" -> now.raise(Integer.parseInt(a[1]));
            case "moved" -> now.moved = true;
            case "removes" -> now.removes();
            case "changes" -> now.changes();
            case "changes-back" -> now.changesBack();
            case "removes-kept" -> now.remove(KEPT);
            case "removes-back" -> now.removesBack();
            case "reopen" -> {
                now.close(true);
                open();
            }
            case "moves" -> now.moves();
            case "moves-back" -> now.movesBack();
            case "end" -> now.close(false);
            default -> {
                Map<String, Object> out = new TreeMap<>(now.seen);
                now.seen.clear();
                BehavePlugin.INSTANCE.recorder.take();
                return Map.of("call", "chunkevents " + String.join(" ", a), "args", List.of(), "r", out);
            }
        }
        return "ok";
    }

    private static void open() {
        active = new ChunkEvents(
                Bukkit.createWorld(new WorldCreator("bh_chunkevents").generator(new ChunkGenerator() {})));
        Bukkit.getPluginManager().registerEvents(active, active.plugin);
    }

    private void close(boolean save) {
        HandlerList.unregisterAll(this);
        active = null;
        if (Bukkit.getWorld(world.getUID()) == null) return;
        world.removePluginChunkTickets(plugin);
        if (!Bukkit.unloadWorld(world, save)) throw new IllegalStateException("the world stayed");
    }

    private void fill() {
        for (int x : CHUNKS) {
            world.addPluginChunkTicket(x, 0, plugin);
            world.getChunkAt(x, 0);
            for (String name : List.of("a", "b", "c")) {
                world.spawn(new Location(world, x * 16 + 8.5, 100, name.charAt(0) - 'a' + 4.5), ArmorStand.class, s -> {
                    s.setGravity(false);
                    s.setCustomName(name);
                });
            }
        }
    }

    private void load(boolean flush) {
        saves = true;
        this.flush = flush;
        for (int x : CHUNKS) {
            world.addPluginChunkTicket(x, 0, plugin);
            Chunk chunk = world.getChunkAt(x, 0);
            note(x, "after getChunkAt " + names(Arrays.asList(chunk.getEntities())));
        }
        saves = false;
    }

    private void removes() {
        world.loadChunk(KEPT, 0);
        world.addPluginChunkTicket(LEFT, 0, plugin);
        for (int x : new int[] {KEPT, LEFT}) {
            Location at = new Location(world, x * 16 + 8.5, 100, 8.5);
            held.put(
                    x,
                    List.of(
                            world.spawn(at, ArmorStand.class, s -> s.setGravity(false)),
                            world.spawn(at, TextDisplay.class),
                            world.spawn(at, Interaction.class),
                            world.spawn(at, Marker.class)));
        }
        world.removePluginChunkTicket(LEFT, 0, plugin);
        world.addPluginChunkTicket(BACK, 0, plugin);
        Entity back = world.spawn(new Location(world, BACK * 16 + 8.5, 100, 8.5), ArmorStand.class);
        world.removePluginChunkTicket(BACK, 0, plugin);
        Bukkit.getScheduler()
                .runTaskLater(
                        plugin,
                        () -> {
                            remove(LEFT);
                            // The chunk is needed again before it left memory, and its entity is the same one.
                            note(BACK, "hidden: valid " + back.isValid() + " dead " + back.isDead());
                            world.addPluginChunkTicket(BACK, 0, plugin);
                            boolean same = Arrays.asList(
                                            world.getChunkAt(BACK, 0).getEntities())
                                    .contains(back);
                            note(BACK, "back: valid " + back.isValid() + " dead " + back.isDead() + " same " + same);
                            note(
                                    BACK,
                                    "teleport "
                                            + back.teleport(back.getLocation().add(1, 0, 0)));
                            back.remove();
                            note(BACK, "left " + world.getChunkAt(BACK, 0).getEntities().length);
                        },
                        3);
    }

    /**
     * Changes entities three ticks after their chunk lost its ticket, near a loaded one: in every way
     * plugins write, on the entity, its equipment, inventory, attributes and data.
     */
    private void changes() {
        world.addPluginChunkTicket(CHANGED + 8, 0, plugin);
        world.addPluginChunkTicket(CHANGED, 0, plugin);
        Location at = new Location(world, CHANGED * 16 + 8.5, 100, 8.5);
        ArmorStand stand = world.spawn(at, ArmorStand.class, s -> s.setGravity(false));
        ArmorStand rider = world.spawn(at, ArmorStand.class);
        StorageMinecart cart = world.spawn(at, StorageMinecart.class, c -> c.setGravity(false));
        cart.getInventory().setItem(3, new ItemStack(Material.DIAMOND, 7));
        cart.addPassenger(rider);
        held.put(CHANGED, List.of(stand, cart, rider));
        world.removePluginChunkTicket(CHANGED, 0, plugin);
        Bukkit.getScheduler()
                .runTaskLater(
                        plugin,
                        () -> {
                            note(CHANGED, "valid " + stand.isValid() + " dead " + stand.isDead());
                            stand.setCustomName("changed");
                            stand.setCustomNameVisible(true);
                            stand.setSmall(true);
                            stand.setHeadPose(new EulerAngle(1, 0, 0));
                            stand.addScoreboardTag("tagged");
                            stand.getPersistentDataContainer().set(key, PersistentDataType.STRING, "kept");
                            stand.getEquipment().setHelmet(new ItemStack(Material.STONE));
                            stand.getAttribute(Attribute.MAX_HEALTH).setBaseValue(30);
                            stand.setHealth(25);
                            cart.setCustomName("cart");
                            cart.getInventory().setItem(3, null);
                            cart.getInventory().setItem(4, new ItemStack(Material.EMERALD, 2));
                            rider.setGlowing(true);
                            note(CHANGED, "read " + changed(stand) + " " + changed(cart) + " " + changed(rider));
                            note(CHANGED, "still valid " + stand.isValid() + " " + cart.isValid());
                        },
                        3);
    }

    private static String changed(Entity e) {
        String all = e.getType() + " " + e.getCustomName() + " " + e.isCustomNameVisible() + " "
                + new ArrayList<>(e.getScoreboardTags()) + " glows " + e.isGlowing();
        if (e instanceof ArmorStand s) {
            all += " small " + s.isSmall() + " " + s.getHeadPose().getX() + " "
                    + s.getEquipment().getHelmet().getType() + " " + s.getHealth() + "/"
                    + s.getAttribute(Attribute.MAX_HEALTH).getBaseValue() + " data "
                    + s.getPersistentDataContainer().getKeys().size();
        }
        if (e instanceof StorageMinecart c)
            all += " " + Arrays.toString(c.getInventory().getContents());
        return all;
    }

    /** Everything in the chunk once it loads again: each entity once, with what was changed. */
    private void changesBack() {
        world.addPluginChunkTicket(CHANGED, 0, plugin);
        List<String> back = new ArrayList<>();
        for (Entity e : world.getChunkAt(CHANGED, 0).getEntities())
            back.add(changed(e) + " rides " + e.isInsideVehicle());
        back.sort(null);
        note(CHANGED, "back " + back);
    }

    /**
     * Teleports and rides of entities whose chunk just left: the zombie to the main world and the cart a block
     * further (Paper refuses both), one stand gets off its cart and one on it.
     */
    private void moves() {
        world.addPluginChunkTicket(MOVED + 8, 0, plugin);
        world.addPluginChunkTicket(MOVED, 0, plugin);
        Location at = new Location(world, MOVED * 16 + 8.5, 100, 8.5);
        Zombie zombie = world.spawn(at, Zombie.class, z -> {
            z.setAI(false);
            z.setRemoveWhenFarAway(false);
            z.getEquipment().setItemInMainHand(new ItemStack(Material.DIAMOND_SWORD));
            z.addScoreboardTag("bh_moved");
        });
        List<StorageMinecart> carts = new ArrayList<>();
        List<ArmorStand> stands = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            StorageMinecart cart = world.spawn(at, StorageMinecart.class, c -> c.setGravity(false));
            cart.setCustomName("cart " + i);
            cart.getInventory().setItem(3, new ItemStack(Material.DIAMOND, 7));
            ArmorStand stand = world.spawn(at, ArmorStand.class, s -> s.setGravity(false));
            stand.setCustomName("stand " + i);
            if (i < 2) cart.addPassenger(stand);
            carts.add(cart);
            stands.add(stand);
        }
        world.removePluginChunkTicket(MOVED, 0, plugin);
        Bukkit.getScheduler()
                .runTaskLater(
                        plugin,
                        () -> {
                            note(MOVED, "before " + zombie.isValid() + " " + rides(carts, stands));
                            Location there = Bukkit.getWorlds().get(0).getSpawnLocation();
                            boolean moved = zombie.teleport(there);
                            note(
                                    MOVED,
                                    "world " + moved + " " + zombie.isValid() + " "
                                            + zombie.getWorld().equals(there.getWorld()));
                            moved = carts.get(0).teleport(at.clone().add(1, 0, 0));
                            note(
                                    MOVED,
                                    "within " + moved + " " + carts.get(0).isValid() + " "
                                            + (carts.get(0).getLocation().getX() - at.getX()) + " "
                                            + rides(carts, stands));
                            note(MOVED, "off " + stands.get(1).leaveVehicle() + " " + rides(carts, stands));
                            note(MOVED, "on " + carts.get(2).addPassenger(stands.get(2)) + " " + rides(carts, stands));
                        },
                        3);
        held.put(MOVED, List.of(zombie, carts.get(0), stands.get(0)));
    }

    private static String rides(List<StorageMinecart> carts, List<ArmorStand> stands) {
        List<String> all = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            Entity vehicle = stands.get(i).getVehicle();
            all.add((vehicle == null ? null : vehicle.getCustomName()) + " "
                    + stands.get(i).isInsideVehicle() + " "
                    + carts.get(i).getPassengers().size());
        }
        return all.toString();
    }

    /** The chunk loads again and the world goes: what was held takes changes without an exception. */
    private void movesBack() {
        world.addPluginChunkTicket(MOVED, 0, plugin);
        List<String> back = new ArrayList<>();
        for (Entity e : world.getChunkAt(MOVED, 0).getEntities())
            back.add(changed(e) + " rides " + e.isInsideVehicle() + " x "
                    + (e.getLocation().getX() - MOVED * 16 - 8.5));
        back.sort(null);
        note(MOVED, "back " + back);
        List<String> main = new ArrayList<>();
        for (Entity e : Bukkit.getWorlds().get(0).getEntitiesByClass(Zombie.class)) {
            if (!e.getScoreboardTags().contains("bh_moved")) continue;
            main.add(((Zombie) e).getEquipment().getItemInMainHand().getType() + " same "
                    + held.get(MOVED).get(0).isValid());
            e.remove();
        }
        note(MOVED, "main " + main);
        Entity cart = held.get(MOVED).get(1);
        note(MOVED, "unloads " + Bukkit.unloadWorld(world, false));
        note(MOVED, "after it: valid " + cart.isValid() + " dead " + cart.isDead() + " " + changed(cart));
        cart.setCustomName("late");
        ((StorageMinecart) cart).getInventory().setItem(5, new ItemStack(Material.STONE));
        note(MOVED, "late " + cart.getCustomName() + " valid " + cart.isValid());
        cart.remove();
        note(MOVED, "removed: valid " + cart.isValid() + " dead " + cart.isDead());
        // what was done to the held one is in no world
        World again = Bukkit.createWorld(new WorldCreator("bh_chunkevents").generator(new ChunkGenerator() {}));
        again.addPluginChunkTicket(MOVED, 0, plugin);
        long late = Arrays.stream(again.getChunkAt(MOVED, 0).getEntities())
                .filter(e -> changed(e).contains("late") || changed(e).contains("STONE"))
                .count();
        note(MOVED, "stored " + late + " held valid " + cart.isValid());
        again.removePluginChunkTicket(MOVED, 0, plugin);
        note(MOVED, "unloads " + Bukkit.unloadWorld(again, false));
    }

    private void remove(int x) {
        note(x, "loaded " + world.isChunkLoaded(x, 0));
        for (Entity e : held.get(x)) {
            String before = "valid " + e.isValid() + " dead " + e.isDead();
            e.remove();
            note(x, e.getType() + " " + before + ", removed: valid " + e.isValid() + " dead " + e.isDead());
        }
    }

    private void removesBack() {
        for (int x : new int[] {KEPT, LEFT}) {
            world.addPluginChunkTicket(x, 0, plugin);
            note(x, "ticket loads it " + world.isChunkLoaded(x, 0));
            note(x, "back " + world.getChunkAt(x, 0).getEntities().length);
            for (Entity e : held.get(x)) note(x, e.getType() + " valid " + e.isValid() + " dead " + e.isDead());
        }
    }

    private void raise(int x) {
        note(x, "loaded before " + world.isChunkLoaded(x, 0));
        world.addPluginChunkTicket(x, 0, plugin);
        Chunk chunk = world.getChunkAt(x, 0);
        note(x, "raised " + names(Arrays.asList(chunk.getEntities())) + " " + chunk.isEntitiesLoaded());
    }

    private void note(int x, Object what) {
        // When a chunk without a ticket unloads is a setting of the server.
        if ((x >= LEFT || x == 0) && what.toString().startsWith("Chunk")) return;
        seen.computeIfAbsent("chunk " + x, k -> new ArrayList<>()).add(what);
    }

    /** Their names, with a + for what a listener wrote into the data on the way out. */
    private String names(Collection<? extends Entity> entities) {
        return entities.stream()
                .map(e -> name(e) + (e.getPersistentDataContainer().has(key) ? "+" : ""))
                .sorted()
                .toList()
                .toString();
    }

    /** What the chunk, the world and the server know of the chunk in its event. */
    private String state(Chunk c) {
        return "chunk " + names(Arrays.asList(c.getEntities()))
                + " loaded " + c.isLoaded() + " " + world.isChunkLoaded(c.getX(), c.getZ()) + " " + c.isEntitiesLoaded()
                + " world "
                + names(world.getEntities().stream()
                        .filter(e -> e.getLocation().getBlockX() >> 4 == c.getX())
                        .toList())
                + " near "
                + names(world.getNearbyEntities(new Location(world, c.getX() * 16 + 8, 100, 8), 8, 8, 8));
    }

    private static String name(Entity e) {
        return e.getCustomName() == null ? e.getType().name() : e.getCustomName();
    }

    private static String state(Entity e) {
        return name(e) + " valid " + e.isValid() + " dead " + e.isDead() + " in world " + e.isInWorld() + " found "
                + (Bukkit.getEntity(e.getUniqueId()) != null) + " at "
                + e.getLocation().getBlockX();
    }

    @EventHandler
    void on(ChunkLoadEvent e) {
        if (e.getWorld() != world || e.getChunk().getZ() != 0) return;
        int x = e.getChunk().getX();
        if (x % 10 != 0) return;
        note(x, "ChunkLoad new " + e.isNewChunk() + " " + state(e.getChunk()));
        if (!saves) return;
        asked = true;
        try {
            world.save(flush);
            note(x, "saved");
        } catch (RuntimeException t) {
            asked = false;
            note(x, "refused " + t.getClass().getSimpleName());
        }
    }

    @EventHandler
    void on(EntitiesLoadEvent e) {
        if (e.getWorld() == world && !e.getEntities().isEmpty()) {
            note(e.getChunk().getX(), "EntitiesLoad " + names(e.getEntities()) + " " + state(e.getChunk()));
        }
    }

    @EventHandler
    void on(EntitiesUnloadEvent e) {
        if (e.getWorld() != world || e.getEntities().isEmpty()) return;
        int x = e.getChunk().getX();
        note(x, "EntitiesUnload " + names(e.getEntities()) + " " + state(e.getChunk()));
        for (Entity entity : e.getEntities().stream()
                .sorted(java.util.Comparator.comparing(ChunkEvents::name))
                .toList()) {
            note(x, state(entity));
            // What a listener writes on the way out is what comes back.
            if (x == 20) {
                if (name(entity).equals("a")) entity.remove();
                if (name(entity).equals("b")) entity.setCustomName("b2");
                if (name(entity).equals("c"))
                    entity.getPersistentDataContainer().set(key, PersistentDataType.STRING, "kept");
                note(x, "then " + state(entity));
            }
        }
    }

    @EventHandler
    void on(ChunkUnloadEvent e) {
        int x = e.getChunk().getX();
        if (e.getWorld() == world && e.getChunk().getZ() == 0 && x % 10 == 0) {
            note(x, "ChunkUnload " + state(e.getChunk()));
        }
    }

    @EventHandler
    void on(WorldSaveEvent e) {
        // One save here may answer all that were asked for in one tick.
        if (e.getWorld() != world || !asked) return;
        asked = false;
        seen.put("saves", List.of("WorldSave"));
    }

    /** A chunk that loads in the middle of a pig's own tick. */
    @EventHandler
    void on(io.papermc.paper.event.entity.EntityMoveEvent e) {
        if (!moved || !(e.getEntity() instanceof Pig)) return;
        moved = false;
        try {
            Chunk chunk = world.getChunkAt(30, 0);
            note(30, "in a tick " + names(Arrays.asList(chunk.getEntities())) + " " + chunk.isEntitiesLoaded());
        } catch (RuntimeException t) {
            note(30, "refused " + t.getClass().getSimpleName());
        }
    }
}

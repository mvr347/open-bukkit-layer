// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit.examples.serverapi;

import com.destroystokyo.paper.event.server.AsyncTabCompleteEvent;
import com.destroystokyo.paper.event.server.PaperServerListPingEvent;
import com.destroystokyo.paper.event.server.ServerTickEndEvent;
import com.destroystokyo.paper.event.server.ServerTickStartEvent;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import net.kyori.adventure.chat.ChatType;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.attribute.Attribute;
import org.bukkit.block.Chest;
import org.bukkit.block.structure.Mirror;
import org.bukkit.block.structure.StructureRotation;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.entity.Rabbit;
import org.bukkit.entity.Snowball;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.CreatureSpawnEvent;
import org.bukkit.event.player.PlayerHarvestBlockEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.structure.Structure;
import org.bukkit.structure.StructureManager;
import org.bukkit.util.BlockVector;
import org.bukkit.util.Vector;

/**
 * Server calls plugins use, step by step from the console ({@code sa <step>}): structure
 * templates copied from the world, saved, loaded and placed rotated (with a chest's contents),
 * Vanilla's own templates, chat of chat types, and what the server list ping, tab completion,
 * berry harvest and tick events delivered; the scenario test compares the results on both servers.
 */
public final class ServerApiPlugin extends JavaPlugin implements Listener {
    private static final NamespacedKey KEY = new NamespacedKey("scenario", "house");
    private final AtomicInteger tickStarts = new AtomicInteger();
    private final AtomicInteger tickEnds = new AtomicInteger();
    private final List<String> seen = new ArrayList<>();
    private Player departing;
    private String quitState;
    private volatile String afterQuit = "not run";
    private volatile String quitOtherThread = "not run";
    private java.util.UUID preparing;
    private int spawns;
    private boolean complete;
    private final DropCopies dropCopies = new DropCopies();
    private final BlockRegen blockRegen = new BlockRegen(this);
    private final RideExits rideExits = new RideExits();
    private final PlacedMobs placedMobs = new PlacedMobs();
    private final AsyncHeights asyncHeights = new AsyncHeights(this);

    private static boolean configured(Rabbit mob) {
        return mob.isInvisible()
                && mob.getHealth() == 12
                && mob.getMaxHealth() == 24
                && mob.getAttribute(Attribute.MAX_HEALTH).getBaseValue() == 24
                && mob.getEquipment().getItemInMainHand().getType() == Material.CARROT;
    }

    @EventHandler
    public void rabbit(CreatureSpawnEvent event) {
        if (event.getEntity() instanceof Rabbit mob && mob.getUniqueId().equals(preparing)) {
            spawns++;
            complete = configured(mob);
            if (spawns == 2) event.setCancelled(true);
        }
    }

    /**
     * Calls CMI makes: the attribute key by reflection on CraftBukkit's attribute class (CMILib),
     * a player's own view and simulation distance dropped again (-1) and a chat bubble, a text
     * display hidden by default and not saved, spawned at a player.
     */
    private static String cmiCalls(World world) {
        Player a = player("pt00000");
        try {
            Object key = Class.forName("org.bukkit.craftbukkit.attribute.CraftAttribute")
                    .getMethod("getKey")
                    .invoke(Attribute.MAX_HEALTH);
            a.setViewDistance(5);
            a.setViewDistance(-1);
            a.setSimulationDistance(-1);
            var bubble = world.spawn(a.getLocation().add(0, 2.5, 0), org.bukkit.entity.TextDisplay.class, d -> {
                d.setVisibleByDefault(false);
                d.setInvisible(true);
                d.setPersistent(false);
                d.setBillboard(org.bukkit.entity.Display.Billboard.CENTER);
                d.setLineWidth(120);
                d.setText("bubble");
            });
            String out = key + " " + bubble.isVisibleByDefault() + " " + bubble.isInvisible() + " "
                    + bubble.isPersistent() + " " + bubble.getLineWidth() + " " + bubble.isValid() + " "
                    + a.canSee(bubble);
            bubble.remove();
            return out;
        } catch (ReflectiveOperationException | RuntimeException e) {
            return e.toString();
        }
    }

    /** Whether the player's view and simulation distance are its world's again (after the reset). */
    private static String worldDistances(World world) {
        Player a = player("pt00000");
        return (a.getViewDistance() == world.getViewDistance()) + " "
                + (a.getSimulationDistance() == world.getSimulationDistance());
    }

    private static boolean projectile(World world) {
        Player shooter = player("pt00000");
        var key = new NamespacedKey("scenario", "damage");
        var ball = world.spawn(new Location(world, 2.5, 202, 2.5), Snowball.class, snowball -> {
            snowball.setItem(new ItemStack(Material.ICE));
            snowball.setShooter(shooter);
            snowball.setGravity(false);
            snowball.setPersistent(false);
            snowball.getPersistentDataContainer().set(key, PersistentDataType.DOUBLE, 3.5);
        });
        try {
            var velocity = new Vector(0.5, 0, 0);
            ball.setVelocity(velocity);
            return world.getEntity(ball.getUniqueId()) instanceof Snowball live
                    && !live.isPersistent()
                    && !live.hasGravity()
                    && shooter.equals(live.getShooter())
                    && live.getItem().getType() == Material.ICE
                    && live.getVelocity().equals(velocity)
                    && Double.valueOf(3.5)
                            .equals(live.getPersistentDataContainer().get(key, PersistentDataType.DOUBLE));
        } finally {
            ball.remove();
        }
    }

    private boolean creatures(World world) {
        spawns = 0;
        var at = new Location(world, 2.5, 202, 2.5);
        for (int i = 0; i < 2; i++) {
            complete = false;
            Rabbit mob = world.spawn(at, Rabbit.class, rabbit -> {
                preparing = rabbit.getUniqueId();
                rabbit.setInvisible(true);
                rabbit.getEquipment().clear();
                rabbit.getEquipment().setItemInMainHand(new ItemStack(Material.CARROT));
                rabbit.getAttribute(Attribute.MAX_HEALTH).setBaseValue(24);
                rabbit.setHealth(12);
                if (rabbit.isValid() || !configured(rabbit)) throw new IllegalStateException("Incomplete mob");
            });
            try {
                if (!complete || spawns != i + 1 || !mob.getUniqueId().equals(preparing)) return false;
                if (i == 0 && (!mob.isValid() || !configured(mob))) return false;
                if (i == 1 && (mob.isValid() || world.getEntity(preparing) != null)) return false;
            } finally {
                preparing = null;
                if (mob.isValid()) mob.remove();
            }
        }
        IllegalStateException abort = new IllegalStateException("Abort before insertion");
        try {
            world.spawn(at, Rabbit.class, rabbit -> {
                preparing = rabbit.getUniqueId();
                rabbit.getEquipment().setItemInMainHand(new ItemStack(Material.CARROT));
                throw abort;
            });
            return false;
        } catch (IllegalStateException failure) {
            return failure == abort && spawns == 2 && world.getEntity(preparing) == null;
        } finally {
            preparing = null;
        }
    }

    @Override
    public void onEnable() {
        getServer().getPluginManager().registerEvents(this, this);
        getServer().getPluginManager().registerEvents(dropCopies, this);
        getServer().getPluginManager().registerEvents(blockRegen, this);
        getServer().getPluginManager().registerEvents(rideExits, this);
        getServer().getPluginManager().registerEvents(placedMobs, this);
    }

    @EventHandler
    public void ping(PaperServerListPingEvent e) {
        e.motd(Component.text("Scenario MOTD"));
        e.setMaxPlayers(42);
        e.getListedPlayers().clear();
        e.getListedPlayers()
                .add(new PaperServerListPingEvent.ListedPlayerInfo(
                        "scenario", UUID.fromString("00000000-0000-0000-0000-00000000abcd")));
    }

    @EventHandler
    public void tab(AsyncTabCompleteEvent e) {
        String buffer = e.getBuffer();
        if (buffer.startsWith("/time ")) {
            e.completions(List.of(
                    AsyncTabCompleteEvent.Completion.completion("scenario", Component.text("from the plugin")),
                    AsyncTabCompleteEvent.Completion.completion("set")));
            e.setHandled(true);
        } else if (buffer.startsWith("/weather ")) {
            e.setCancelled(true);
        }
        synchronized (seen) {
            seen.add("tab " + buffer + " async=" + e.isAsynchronous());
        }
    }

    @EventHandler
    public void harvest(PlayerHarvestBlockEvent e) {
        List<String> items = new ArrayList<>();
        for (ItemStack i : e.getItemsHarvested()) {
            items.add(i.getType().getKey() + "x" + i.getAmount());
        }
        // Plugins create worlds from player events; Paper returns the new world there.
        String created;
        try {
            World w = Bukkit.createWorld(new org.bukkit.WorldCreator("sa_callback").type(org.bukkit.WorldType.FLAT));
            created = w == null ? "null" : w.getName();
        } catch (RuntimeException failed) {
            created = "failed: " + failed;
        }
        synchronized (seen) {
            seen.add("harvest " + e.getHarvestedBlock().getType().getKey() + " " + e.getHand() + " " + items);
            seen.add("callback world " + created);
        }
    }

    @EventHandler(priority = org.bukkit.event.EventPriority.MONITOR)
    public void quit(PlayerQuitEvent event) {
        Player p = event.getPlayer();
        if (p == departing) {
            quitState = p.getWorld().getName() + " " + p.getGameMode() + " " + p.getLevel() + " " + p.getWalkSpeed()
                    + " " + p.getHealth() + " " + p.getFoodLevel();
            // Simple Voice Chat reads the player on its packet thread while the quit listeners run.
            Thread reader = new Thread(
                    () -> {
                        try {
                            quitOtherThread = p.getGameMode() + " " + p.getHealth() + " " + p.getWalkSpeed() + " "
                                    + (p.getLocation().getWorld() == p.getWorld());
                        } catch (RuntimeException failed) {
                            quitOtherThread = "failed: " + failed;
                        }
                    },
                    "sa-quit-reader");
            reader.start();
            try {
                reader.join(2000);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
            // AuthMe restores the walking speed here and reads it again in a task after the quit;
            // CMI reads the flight state in a task after the quit.
            p.setWalkSpeed(0.2f);
            getServer().getScheduler().runTask(this, () -> afterQuit = afterQuit(p));
        }
    }

    /** What Paper's player object of a quit player still answers: its final state. */
    private static String afterQuit(Player p) {
        org.bukkit.inventory.ItemStack first = p.getInventory().getItem(0);
        return p.getWalkSpeed() + " " + p.isFlying() + " " + p.getWorld().getName() + " " + p.getGameMode() + " "
                + p.getHealth() + " " + p.getLocation().getBlockY() + " "
                + (first == null ? "none" : first.getType() + " x" + first.getAmount()) + " "
                + p.getEnderChest().getItem(0) + " " + p.getClientBrandName() + " "
                + (p.getVirtualHost() == null ? "null" : p.getVirtualHost().getHostString()) + " "
                + p.getItemOnCursor().getType() + " " + (p.getPing() >= 0);
    }

    @EventHandler
    public void tickStart(ServerTickStartEvent e) {
        tickStarts.incrementAndGet();
    }

    @EventHandler
    public void tickEnd(ServerTickEndEvent e) {
        tickEnds.incrementAndGet();
    }

    private static Player player(String name) {
        Player p = Bukkit.getPlayerExact(name);
        if (p == null) {
            throw new IllegalStateException(name + " is not online");
        }
        return p;
    }

    private static boolean liveMenu(Player player, org.bukkit.inventory.Inventory inventory) {
        var view = player.openInventory(inventory);
        if (view == null) {
            return false;
        }
        try {
            var top = view.getTopInventory();
            int slot = top.getSize() - 1;
            if (top.getItem(slot) != null) {
                return false;
            }
            top.setItem(slot, new ItemStack(Material.STONE));
            boolean shared = inventory.contains(Material.STONE);
            inventory.clear(slot);
            return shared && top.getItem(slot) == null;
        } finally {
            player.closeInventory();
        }
    }

    private String chest(World w, int x, int y, int z) {
        return w.getBlockAt(x, y, z).getState() instanceof Chest c
                ? String.valueOf(c.getBlockInventory().all(Material.DIAMOND).values().stream()
                        .mapToInt(ItemStack::getAmount)
                        .sum())
                : "no chest";
    }

    /**
     * A block with physics at the world's last chunk: its neighbour chunk does not exist, Paper
     * still sets it (and physics listeners make the layer load neighbours).
     */
    private Material edge(World w) {
        org.bukkit.event.Listener physics = new org.bukkit.event.Listener() {};
        getServer()
                .getPluginManager()
                .registerEvent(
                        org.bukkit.event.block.BlockPhysicsEvent.class,
                        physics,
                        org.bukkit.event.EventPriority.NORMAL,
                        (l, e) -> {},
                        this);
        try {
            var edge = w.getBlockAt(29_999_999, 100, 0);
            edge.setType(Material.STONE);
            return edge.getType();
        } finally {
            org.bukkit.event.HandlerList.unregisterAll(physics);
        }
    }

    private void prepareQuit() {
        departing = player("pt00001");
        departing.setLevel(11);
        departing.setWalkSpeed(0.3f);
        departing.setFoodLevel(13);
        departing.setHealth(7);
        departing.getInventory().setItem(0, new org.bukkit.inventory.ItemStack(Material.STONE, 5));
    }

    /** The commands of the listeners that act on the next event: arm one, log what it did. */
    private void listenerCommand(String name, World w) {
        switch (name) {
            case "dropcopy", "dropcopycancel" -> dropCopies.arm(name.equals("dropcopycancel"));
            case "dropcopied" ->
                getLogger().info("drop copies: " + dropCopies.report(w, new Location(w, 6.5, 200, -2.5)));
            case "regen" -> blockRegen.arm();
            default -> getLogger().info("regen: " + blockRegen.result());
        }
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (args.length == 0) return false;
        World w = Bukkit.getWorlds().get(0);
        StructureManager structures = Bukkit.getStructureManager();
        File file = new File(getDataFolder(), "house.nbt");
        try {
            switch (args[0]) {
                case "projectile" -> getLogger().info("temporary projectile " + projectile(w));
                case "creatures" -> getLogger().info("prepared creatures " + creatures(w));
                case "cmi" -> getLogger().info("cmi: " + cmiCalls(w));
                case "cmiview" -> getLogger().info("cmi view: " + worldDistances(w));
                case "build" -> {
                    for (int x = 0; x < 3; x++) {
                        for (int z = -3; z < 0; z++) {
                            w.getBlockAt(x, 205, z).setType(Material.STONE_BRICKS);
                        }
                    }
                    w.getBlockAt(0, 206, -3).setBlockData(Bukkit.createBlockData("minecraft:oak_stairs[facing=east]"));
                    w.getBlockAt(2, 206, -1)
                            .setBlockData(Bukkit.createBlockData("minecraft:lever[face=floor,facing=north]"));
                    w.getBlockAt(1, 206, -2).setType(Material.CHEST);
                    if (w.getBlockAt(1, 206, -2).getState() instanceof Chest c) {
                        c.getBlockInventory().addItem(new ItemStack(Material.DIAMOND, 3));
                    }
                    getLogger().info("built");
                }
                case "capture" -> {
                    var p = player("pt00000");
                    var built = org.bukkit.inventory.MenuType.GENERIC_9X3
                            .builder()
                            .location(w.getBlockAt(1, 206, -2).getLocation())
                            .checkReachable(true)
                            .build(p);
                    sender.sendMessage("Bound view " + built.getTopInventory().contains(Material.DIAMOND));
                    var inventory = ((Chest) w.getBlockAt(1, 206, -2).getState()).getInventory();
                    sender.sendMessage(
                            "Live inventories " + liveMenu(p, inventory) + " " + liveMenu(p, p.getEnderChest()));
                    sender.sendMessage("Difficulty "
                            + org.bukkit.damage.DamageSource.builder(org.bukkit.damage.DamageType.EXPLOSION)
                                    .build()
                                    .scalesWithDifficulty()
                            + " "
                            + org.bukkit.damage.DamageSource.builder(org.bukkit.damage.DamageType.FALL)
                                    .build()
                                    .scalesWithDifficulty());
                    Structure s = structures.createStructure();
                    s.fill(new Location(w, 0, 205, -3), new BlockVector(3, 3, 3), false);
                    getDataFolder().mkdirs();
                    structures.saveStructure(file, s);
                    structures.registerStructure(KEY, s);
                    getLogger()
                            .info("captured size " + s.getSize() + ", palettes " + s.getPaletteCount()
                                    + ", blocks " + s.getPalettes().get(0).getBlockCount() + ", entities "
                                    + s.getEntityCount());
                }
                case "place" -> {
                    Structure s = structures.loadStructure(file);
                    s.place(
                            new Location(w, 10, 205, -3),
                            false,
                            StructureRotation.CLOCKWISE_90,
                            Mirror.NONE,
                            0,
                            1.0F,
                            new Random(1));
                    Structure registered = structures.getStructure(KEY);
                    registered.place(
                            new Location(w, 0, 205, 10),
                            false,
                            StructureRotation.NONE,
                            Mirror.LEFT_RIGHT,
                            0,
                            1.0F,
                            new Random(1));
                    getLogger()
                            .info("placed: source chest " + chest(w, 1, 206, -2) + ", rotated chest "
                                    + chest(w, 9, 206, -2) + " "
                                    + w.getBlockAt(10, 206, -3).getBlockData().getAsString()
                                    + ", mirrored chest " + chest(w, 1, 206, 9) + " "
                                    + w.getBlockAt(0, 206, 10).getBlockData().getAsString());
                }
                case "vanilla" -> {
                    Structure igloo = structures.loadStructure(NamespacedKey.minecraft("igloo/top"));
                    getLogger()
                            .info("igloo/top: "
                                    + (igloo == null
                                            ? "none"
                                            : "size " + igloo.getSize() + ", blocks "
                                                    + igloo.getPalettes().get(0).getBlockCount()));
                    if (igloo != null) {
                        igloo.place(
                                new Location(w, 20, 205, 10),
                                false,
                                StructureRotation.NONE,
                                Mirror.NONE,
                                0,
                                1.0F,
                                new Random(1));
                    }
                }
                case "forget" -> {
                    Structure removed = structures.unregisterStructure(KEY);
                    getLogger().info("unregistered " + (removed != null) + ", now " + structures.getStructure(KEY));
                }
                case "chat" -> {
                    Player a = player("pt00000");
                    a.sendMessage(
                            Component.text("said by the server"), ChatType.SAY_COMMAND.bind(Component.text("Server")));
                    a.sendMessage(
                            Component.text("whispered"),
                            ChatType.MSG_COMMAND_INCOMING.bind(Component.text("Sender"), Component.text("pt00000")));
                    getLogger().info("chat sent");
                }
                case "berries" -> {
                    w.getBlockAt(1, 199, 2).setType(Material.GRASS_BLOCK);
                    w.getBlockAt(1, 200, 2).setBlockData(Bukkit.createBlockData("minecraft:sweet_berry_bush[age=3]"));
                    player("pt00000").getInventory().setItemInMainHand(null);
                    getLogger().info("bush planted");
                }
                case "edge" -> getLogger().info("edge: " + edge(w));
                case "dropcopy", "dropcopycancel", "dropcopied", "regen", "regenerated" -> listenerCommand(args[0], w);
                case "mobplace", "mobplaced", "mobremoved" -> placedMobs.command(args[0], w, getLogger());
                case "heights", "locate", "searched" -> asyncHeights.command(args[0], w);
                case "ride" -> rideExits.run(w, args[1], args.length > 2 ? args[2] : "");
                case "rides" -> getLogger().info("rides: " + rideExits.report(w));
                case "preparequit" -> prepareQuit();
                case "quit" ->
                    getLogger()
                            .info("quit: " + quitState + ", online after: " + departing.isOnline() + ", after quit: "
                                    + afterQuit + ", other thread: " + quitOtherThread);
                case "seen" -> {
                    synchronized (seen) {
                        getLogger().info("seen: " + seen);
                        seen.clear();
                    }
                    getLogger().info("ticks seen: " + (tickStarts.get() > 0) + " " + (tickEnds.get() > 0));
                }
                default -> {
                    return false;
                }
            }
        } catch (IOException e) {
            getLogger().warning(args[0] + " failed: " + e);
        }
        return true;
    }
}

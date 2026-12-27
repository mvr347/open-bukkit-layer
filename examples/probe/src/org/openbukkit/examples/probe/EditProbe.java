// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit.examples.probe;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeModifier;
import org.bukkit.block.Block;
import org.bukkit.block.Chest;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.Cow;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Slime;
import org.bukkit.entity.Zombie;
import org.bukkit.event.EventHandler;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.CreatureSpawnEvent;
import org.bukkit.event.entity.EntityAirChangeEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.inventory.EquipmentSlotGroup;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;

/**
 * {@code edits <player>}: what a listener reads of a cow right after it changed it, in the cow's
 * spawn and damage events, itself and in a thread the listener waits for. {@code refuse_mobs},
 * {@code refuse} and {@code refused}: what calls off the main thread that change an entity, give
 * items or set blocks answer; {@code refused_left <mobs|items|blocks>}: what is there afterwards.
 */
final class EditProbe implements Listener {
    private static final long WAIT_MILLIS = 2000;

    private final ProbePlugin plugin;
    private final NamespacedKey key;
    private final Map<String, Object> seen = new LinkedHashMap<>();
    private Player player;
    private boolean listening;

    private Cow cow;
    private Cow calf;
    private Zombie zombie;
    private Slime slime;
    private ArmorStand stand;
    private Location home;
    private volatile Map<String, Object> answers = Map.of();

    EditProbe(ProbePlugin plugin) {
        this.plugin = plugin;
        this.key = new NamespacedKey(plugin, "edit");
    }

    // ----- Reads after writes in a listener

    Object edits(Player player) {
        this.player = player;
        seen.clear();
        Bukkit.getPluginManager().registerEvents(this, plugin);
        listening = true;
        try {
            Location at = player.getLocation().add(3, 0, 0);
            Cow first = at.getWorld().spawn(at, Cow.class);
            first.damage(1);
            first.remove();
        } finally {
            listening = false;
            HandlerList.unregisterAll(this);
        }
        return new LinkedHashMap<>(seen);
    }

    @EventHandler
    public void onSpawn(CreatureSpawnEvent event) {
        in("spawn", event.getEntity());
    }

    @EventHandler
    public void onDamage(EntityDamageEvent event) {
        if (event.getEntity() instanceof LivingEntity e) in("damage", e);
    }

    private void in(String event, LivingEntity e) {
        if (!listening || !(e instanceof Cow c)) return;
        seen.put(event, changed(c, event + "_main"));
        seen.put(event + "_thread", waited(() -> changed(c, event + "_thread")));
        // What the player does not have is no reason to wait for the event's end either.
        seen.put(
                event + "_none",
                waited(() -> List.of(
                        player.getPersistentDataContainer().has(key),
                        String.valueOf(player.getVehicle()),
                        String.valueOf(player.customName()))));
    }

    /** What a new thread answers while this one waits for it. */
    private static Object waited(Callable<Object> body) {
        Object[] out = {"waited for the event's end"};
        Thread thread = new Thread(() -> out[0] = answer(body), "edit-probe");
        thread.start();
        try {
            thread.join(WAIT_MILLIS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        return out[0];
    }

    private static Object answer(Callable<Object> body) {
        try {
            return body.call();
        } catch (Exception e) {
            String message = String.valueOf(e.getMessage());
            // Paper names the thread and the entity in its own check's message.
            message = message.replace("Thread failed main thread check: ", "").replaceAll("(?s), context=.*", "");
            return e.getClass().getSimpleName() + ": " + message;
        }
    }

    private Object changed(Cow e, String name) {
        List<Object> out = new ArrayList<>();
        e.setCustomName(name);
        out.add(e.getCustomName());
        e.setCustomNameVisible(true);
        e.setGravity(false);
        e.setInvisible(true);
        e.setCanPickupItems(true);
        out.add(List.of(e.isCustomNameVisible(), e.hasGravity(), e.isInvisible(), e.getCanPickupItems()));
        e.addScoreboardTag(name);
        out.add(e.getScoreboardTags().contains(name));
        var health = e.getAttribute(Attribute.MAX_HEALTH);
        health.setBaseValue(30);
        var more = new AttributeModifier(
                new NamespacedKey(plugin, name), 4, AttributeModifier.Operation.ADD_NUMBER, EquipmentSlotGroup.ANY);
        health.addModifier(more);
        out.add(answer(() -> {
            health.addModifier(more);
            return "added twice";
        }));
        out.add(List.of(health.getValue(), health.getModifiers().size()));
        e.setHealth(25);
        out.add(e.getHealth());
        var data = e.getPersistentDataContainer();
        data.set(key, PersistentDataType.STRING, name);
        String stored = data.get(key, PersistentDataType.STRING);
        data.remove(key);
        out.add(List.of(stored, data.has(key), data.getKeys().contains(key)));
        e.setBaby();
        out.add(List.of(e.isAdult(), e.getAge()));
        e.setBreed(true);
        out.add(List.of(e.canBreed(), e.getAge()));
        e.setRotation(45, 10);
        out.add(Math.round(e.getLocation().getYaw()));
        e.getEquipment().setHelmet(new ItemStack(Material.IRON_HELMET));
        e.getEquipment().setHelmetDropChance(0.5f);
        out.add(List.of(e.getEquipment().getHelmet().getType(), e.getEquipment().getHelmetDropChance()));
        if (Bukkit.isPrimaryThread()) {
            e.addPotionEffect(new PotionEffect(PotionEffectType.SPEED, 200, 1));
            out.add(e.getPotionEffect(PotionEffectType.SPEED).getAmplifier());
        }
        return out;
    }

    // ----- Refusals off the main thread

    Object mobs(Player player) {
        this.player = player;
        home = player.getLocation().toCenterLocation().add(3, 10.5, 0);
        var world = home.getWorld();
        for (int x = -2; x <= 2; x++) {
            for (int z = -2; z <= 10; z++) {
                home.clone().add(x, -1, z).getBlock().setType(Material.STONE, false);
            }
        }
        // The cow and the stand are on the ground, where nothing moves them when they grow.
        cow = world.spawn(home, Cow.class, e -> e.setAI(false));
        calf = world.spawn(home.clone().add(0, 3, 2), Cow.class, e -> e.setAI(false));
        zombie = world.spawn(home.clone().add(0, 3, 4), Zombie.class, e -> e.setAI(false));
        slime = world.spawn(home.clone().add(0, 3, 6), Slime.class, e -> e.setAI(false));
        stand = world.spawn(home.clone().add(0, 0, 8), ArmorStand.class);
        cow.setBaby();
        calf.setBaby();
        zombie.setBaby();
        slime.setSize(1);
        stand.setSmall(true);
        player.setGameMode(GameMode.SURVIVAL);
        for (var it = Bukkit.advancementIterator(); it.hasNext(); ) {
            var progress = player.getAdvancementProgress(it.next());
            for (String criterion : List.copyOf(progress.getAwardedCriteria())) progress.revokeCriteria(criterion);
        }
        for (int i = 0; i < 36; i++) player.getInventory().setItem(i, new ItemStack(Material.BEDROCK, 64));
        block(0).setType(Material.STONE, false);
        block(0).getRelative(0, 1, 0).setType(Material.TORCH, false);
        block(1).setType(Material.CHEST, false);
        ((Chest) block(1).getState()).getInventory().setItem(0, new ItemStack(Material.EMERALD, 5));
        return "ready";
    }

    private Block block(int n) {
        return home.getWorld().getBlockAt(home.getBlockX() + 2 * n, home.getBlockY() + 8, home.getBlockZ());
    }

    Object refuse() {
        Thread thread = new Thread(this::offMain, "edit-probe");
        thread.start();
        return "started";
    }

    private void offMain() {
        Map<String, Object> out = new LinkedHashMap<>();
        call(out, "cow adult", () -> cow.setAdult());
        call(out, "calf adult", () -> calf.setAdult());
        // Paper has made the calf an adult by now.
        call(out, "calf younger", () -> calf.setAge(-1000));
        call(out, "calf age", () -> calf.setAge(5));
        call(out, "calf younger again", () -> calf.setAge(-1000));
        call(out, "calf breed", () -> calf.setBreed(true));
        call(out, "zombie adult", () -> zombie.setAdult());
        call(out, "slime larger", () -> slime.setSize(3));
        call(out, "stand larger", () -> stand.setSmall(false));
        call(out, "cow air", () -> cow.setRemainingAir(44));
        Listener air = new Listener() {
            @EventHandler
            public void onAir(EntityAirChangeEvent event) {}
        };
        Bukkit.getPluginManager().registerEvents(air, plugin);
        call(out, "cow air with a listener", () -> cow.setRemainingAir(33));
        HandlerList.unregisterAll(air);
        out.put("spawnAt moved", answer(() -> cow.spawnAt(home.clone().add(0, 3, 0))));
        out.put("spawnAt same", answer(() -> cow.spawnAt(cow.getLocation())));
        call(out, "give more than fits", () -> player.give(new ItemStack(Material.EMERALD, 3)));
        player.getInventory().clear();
        call(out, "give what advances", () -> give(new ItemStack(Material.STICK, 3)));
        call(out, "give", () -> give(new ItemStack(Material.BEDROCK, 3)));
        call(out, "give air", () -> player.give(new ItemStack(Material.AIR)));
        call(out, "give a stack too large", () -> player.give(new ItemStack(Material.BEDROCK, 65)));
        call(out, "support", () -> block(0).setType(Material.AIR));
        call(out, "chest", () -> block(1).setType(Material.STONE));
        answers = out;
    }

    /** Gives a stack; again where Paper's own tick happened to walk the same collection. */
    private void give(ItemStack stack) {
        for (int i = 0; ; i++) {
            try {
                player.give(stack.clone());
                return;
            } catch (java.util.ConcurrentModificationException e) {
                if (i == 4 || !Bukkit.getName().equals("Paper")) {
                    throw e;
                }
            }
        }
    }

    private static void call(Map<String, Object> out, String name, Runnable call) {
        out.put(name, answer(() -> {
            call.run();
            return "done";
        }));
    }

    Object refused() {
        return answers;
    }

    Object left(String what) {
        return switch (what) {
            case "mobs" -> List.of(cow.isAdult(), calf.isAdult(), zombie.isAdult(), slime.getSize(), stand.isSmall());
            case "items" -> List.of(count(Material.EMERALD), count(Material.STICK), count(Material.BEDROCK));
            case "blocks" -> {
                Object chest = block(1).getState() instanceof Chest c
                        ? String.valueOf(c.getInventory().getItem(0).getAmount())
                        : "gone";
                yield List.of(block(0).getType(), block(0).getRelative(0, 1, 0).getType(), block(1).getType(), chest);
            }
            // On the main thread the entity is moved, without a teleport event, and not spawned again.
            case "spawn_at" -> {
                boolean spawned = cow.spawnAt(home.clone().add(0, 0, -3));
                yield List.of(spawned, Math.round(cow.getZ() - home.getZ()));
            }
            default -> throw new IllegalArgumentException(what);
        };
    }

    private int count(Material material) {
        int n = 0;
        for (ItemStack item : player.getInventory().getContents()) {
            if (item != null && item.getType() == material) n += item.getAmount();
        }
        return n;
    }
}

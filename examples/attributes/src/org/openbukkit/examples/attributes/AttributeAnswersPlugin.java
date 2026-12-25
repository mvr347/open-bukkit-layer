// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit.examples.attributes;

import java.util.List;
import java.util.TreeSet;
import java.util.UUID;
import java.util.regex.Pattern;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.attribute.AttributeModifier;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.Cow;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Husk;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Pig;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.CreatureSpawnEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerLoginEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.event.world.EntitiesUnloadEvent;
import org.bukkit.inventory.EquipmentSlotGroup;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Gives players and mobs transient modifiers (names ending in {@code _t}) and permanent ones
 * ({@code _p}) wherever a plugin can, and logs which are there: {@code live <step>/<who> <value>
 * <names>} from the attribute, {@code saved <step>/<who> <names>} from the entity's saved data.
 */
public final class AttributeAnswersPlugin extends JavaPlugin implements Listener {
    private static final Pattern SAVED = Pattern.compile("attributeanswers:([a-z_]+)");
    private String session = "none";
    private Player last;

    @Override
    public void onEnable() {
        getServer().getPluginManager().registerEvents(this, this);
        mobs().addPluginChunkTicket(this);
        log("enabled");
    }

    private static Chunk mobs() {
        return Bukkit.getWorlds().getFirst().getChunkAt(40, 40);
    }

    private static Location place(int x) {
        return new Location(Bukkit.getWorlds().getFirst(), 640.5 + x, -60, 648.5);
    }

    private static Attribute attribute(LivingEntity e) {
        return e instanceof Player ? Attribute.LUCK : Attribute.ARMOR_TOUGHNESS;
    }

    private AttributeModifier modifier(String name, double amount) {
        return new AttributeModifier(
                new NamespacedKey(this, name), amount, AttributeModifier.Operation.ADD_NUMBER, EquipmentSlotGroup.ANY);
    }

    /** Adds a modifier; logs {@code refused} when the attribute refuses it. */
    private void add(String step, LivingEntity e, String name, double amount, boolean permanent) {
        AttributeInstance a = e.getAttribute(attribute(e));
        try {
            if (permanent) a.addModifier(modifier(name, amount));
            else a.addTransientModifier(modifier(name, amount));
        } catch (RuntimeException x) {
            log("refused " + step + "/" + name + " " + x.getClass().getSimpleName() + " " + x.getMessage());
        }
    }

    private void both(String step, LivingEntity e, String name, double amount) {
        add(step, e, name + "_t", amount, false);
        add(step, e, name + "_p", amount, true);
    }

    private void log(String line) {
        getLogger().info(line);
    }

    /** The names of our modifiers; the random ones without their number. */
    private String names(java.util.stream.Stream<String> all) {
        List<String> sorted =
                all.map(n -> n.replaceAll("random_\\w+", "random")).sorted().toList();
        return sorted.isEmpty() ? "-" : String.join(",", sorted);
    }

    private void show(String step, String who, LivingEntity e) {
        AttributeInstance a = e.getAttribute(attribute(e));
        log("live " + step + "/" + who + " " + a.getValue() + " "
                + names(a.getModifiers().stream()
                        .filter(m -> m.getKey().getNamespace().equals("attributeanswers"))
                        .map(m -> m.getKey().getKey())));
        String data = e instanceof Player ? null : e.getAsString();
        if (data != null) {
            int at = data.indexOf("attributes:[");
            var found = new TreeSet<String>();
            var m = SAVED.matcher(at < 0 ? "" : data.substring(at));
            while (m.find()) found.add(m.group(1));
            log("saved " + step + "/" + who + " " + names(found.stream()));
        }
    }

    @EventHandler
    public void onLogin(PlayerLoginEvent e) {
        both("login-" + session, e.getPlayer(), "login", 1);
        add("login-" + session, e.getPlayer(), "random_" + random(), 1, false);
        show("login-" + session, "player", e.getPlayer());
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent e) {
        last = e.getPlayer();
        both("join-" + session, e.getPlayer(), "join", 1);
        add("join-" + session, e.getPlayer(), "random_" + random(), 1, false);
        show("join-" + session, "player", e.getPlayer());
    }

    private static String random() {
        return UUID.randomUUID().toString().substring(0, 8);
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        show("quit-" + session, "player", e.getPlayer());
    }

    @EventHandler
    public void onRespawn(PlayerRespawnEvent e) {
        show("respawn-event", "player", e.getPlayer());
    }

    @EventHandler
    public void onSpawn(CreatureSpawnEvent e) {
        if (e.getEntity() instanceof Pig) both("spawn-event", e.getEntity(), "event", 1);
        if (e.getEntity().getScoreboardTags().contains("consumer")) show("spawn-event", "consumer", e.getEntity());
    }

    private void mark(LivingEntity e, String name) {
        e.addScoreboardTag("answers");
        e.addScoreboardTag(name);
        e.setPersistent(true);
        e.setRemoveWhenFarAway(false);
        if (!(e instanceof ArmorStand)) e.setAI(false);
    }

    private void showMobs(String step) {
        for (Entity e : mobs().getEntities()) {
            if (e.getScoreboardTags().contains("answers")) {
                var name = new TreeSet<>(e.getScoreboardTags());
                name.remove("answers");
                show(step, name.first(), (LivingEntity) e);
            }
        }
        for (Entity e : mobs().getEntities()) {
            if (e.getScoreboardTags().contains("health")) {
                LivingEntity l = (LivingEntity) e;
                double max = l.getAttribute(Attribute.MAX_HEALTH).getValue();
                log("live " + step + "/health-points " + l.getHealth() + " " + max);
            }
        }
    }

    private void done(String step, int ticks, Runnable after) {
        Bukkit.getScheduler()
                .runTaskLater(
                        this,
                        () -> {
                            after.run();
                            log("done: " + step);
                        },
                        ticks);
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        String step = args[0];
        Player p = Bukkit.getOnlinePlayers().stream().findFirst().orElse(null);
        World world = Bukkit.getWorlds().getFirst();
        switch (step) {
            case "session" -> {
                session = args[1];
                log("session " + session);
            }
            case "give" -> {
                both(step, p, "give", 1);
                add(step, p, "give_t", 1, true);
                add(step, p, "give_t", 1, false);
                add(step, p, "give_p", 1, false);
                AttributeInstance luck = p.getAttribute(Attribute.LUCK);
                add(step, p, "gone_t", 1, false);
                luck.removeModifier(modifier("gone_t", 1));
                add(step, p, "gone_p", 1, true);
                luck.removeModifier(new NamespacedKey(this, "gone_p"));
                // The permanent one keeps nothing of the transient one that had its name.
                add(step, p, "second_p", 1, false);
                luck.removeModifier(modifier("second_p", 1));
                add(step, p, "second_p", 1, true);
                add(step, p, "second_t", 1, true);
                luck.removeModifier(modifier("second_t", 1));
                add(step, p, "second_t", 1, false);
                ItemStack hat = new ItemStack(Material.STICK);
                var meta = hat.getItemMeta();
                meta.addAttributeModifier(Attribute.LUCK, modifier("item_t", 1));
                hat.setItemMeta(meta);
                p.getInventory().setItemInOffHand(hat);
                done(step, 5, () -> show(step, "player", p));
            }
            case "mobs" -> {
                world.spawn(place(0), Husk.class, e -> {
                    mark(e, "consumer");
                    both("consumer", e, "consumer", 1);
                    show("consumer", "consumer", e);
                });
                Cow cow = world.spawn(place(1), Cow.class);
                mark(cow, "later");
                both(step, cow, "later", 1);
                show("copy", "copy", (LivingEntity) cow.copy());
                show("copy", "snapshot", (LivingEntity) cow.createSnapshot().createEntity(world));
                world.spawn(place(2), ArmorStand.class, e -> {
                    mark(e, "stand");
                    both(step, e, "stand", 1);
                    show("consumer", "stand", e);
                });
                Husk made = world.createEntity(place(3), Husk.class);
                mark(made, "created");
                both(step, made, "created", 1);
                show("created", "created", made);
                world.addEntity(made);
                mark(world.spawn(place(4), Pig.class), "event");
                world.spawn(place(5), Husk.class, e -> {
                    mark(e, "health");
                    e.setAdult();
                    AttributeInstance max = e.getAttribute(Attribute.MAX_HEALTH);
                    max.getModifiers().forEach(max::removeModifier);
                    max.addTransientModifier(modifier("health_t", 20));
                    e.setHealth(40);
                });
                done(step, 5, () -> showMobs(step));
            }
            case "world" -> {
                World nether = Bukkit.getWorlds().get(1);
                Location there = new Location(nether, 0.5, 250, 0.5);
                p.setAllowFlight(true);
                p.teleport(there);
                for (Entity e : mobs().getEntities()) {
                    if (e.getScoreboardTags().contains("later")) {
                        UUID id = e.getUniqueId();
                        nether.getChunkAt(0, 0).addPluginChunkTicket(this);
                        log("moved " + e.teleport(there));
                        done(step, 20, () -> {
                            show(step, "player", p);
                            show(step, "later", (LivingEntity) nether.getEntity(id));
                        });
                    }
                }
            }
            case "back" -> {
                p.teleport(world.getSpawnLocation());
                done(step, 20, () -> show(step, "player", p));
            }
            case "death" -> {
                p.setHealth(0);
                Bukkit.getScheduler()
                        .runTaskLater(
                                this,
                                () -> {
                                    if (p.isDead()) p.spigot().respawn();
                                },
                                5);
                done(step, 30, () -> show(step, "player", Bukkit.getPlayer(p.getUniqueId())));
            }
            case "show" ->
                done(args[1], 5, () -> {
                    if (p != null) show(args[1], "player", p);
                    showMobs(args[1]);
                });
            case "reload" -> Bukkit.getScheduler().runTask(this, Bukkit::reload);
            case "unload" -> mobs().removePluginChunkTicket(this);
            case "held" -> done(step, 1, () -> show(step, "player", last));
            default -> {
                return false;
            }
        }
        return true;
    }

    /** Loads the mobs' chunk again once its entities are gone. */
    @EventHandler
    public void onUnload(EntitiesUnloadEvent e) {
        if (e.getChunk().getX() != 40 || e.getChunk().getZ() != 40) return;
        Bukkit.getScheduler()
                .runTaskLater(
                        this,
                        () -> {
                            mobs().addPluginChunkTicket(this);
                            done("unload", 20, () -> showMobs("unload"));
                        },
                        20);
    }
}

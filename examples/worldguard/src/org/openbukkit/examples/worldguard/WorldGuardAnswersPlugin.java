// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit.examples.worldguard;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.damage.DamageSource;
import org.bukkit.damage.DamageType;
import org.bukkit.entity.Arrow;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Item;
import org.bukkit.entity.ItemFrame;
import org.bukkit.entity.Mob;
import org.bukkit.entity.Player;
import org.bukkit.entity.Tameable;
import org.bukkit.event.Cancellable;
import org.bukkit.event.Event;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Test plugin of scripts/worldguard-test.sh: logs WorldGuard's own answer ({@code worldguard <key>
 * <0|1>}, whether it leaves the event of an action alone) and has the native plugin ask the server's
 * protection contract about the same action ({@code bridge <key> <0|1>}).
 */
public final class WorldGuardAnswersPlugin extends JavaPlugin {
    private static final int BREAK = 2;
    private static final int DAMAGE = 4;

    /** The regions of scripts/worldguard_test.py and a block column in each. */
    private static final Map<String, Integer> REGIONS = new LinkedHashMap<>();

    static {
        REGIONS.put("none", 4);
        REGIONS.put("member", 24);
        REGIONS.put("foreign", 44);
        REGIONS.put("allow", 64);
        REGIONS.put("deny", 84);
    }

    /** The regions with flags about entities, only for {@link #ENTITIES}. */
    private static final Map<String, Integer> ENTITY_REGIONS = new LinkedHashMap<>(REGIONS);

    static {
        ENTITY_REGIONS.put("animals", 104);
        ENTITY_REGIONS.put("spared", 124);
        ENTITY_REGIONS.put("open", 144);
        ENTITY_REGIONS.put("closed", 164);
        ENTITY_REGIONS.put("used", 184);
    }

    /** One entity of each kind WorldGuard tells apart, and those near its borders. */
    private static final List<EntityType> ENTITIES = List.of(
            EntityType.ZOMBIE,
            EntityType.SLIME,
            EntityType.GHAST,
            EntityType.SHULKER,
            EntityType.BAT,
            EntityType.COW,
            EntityType.WOLF,
            EntityType.VILLAGER,
            EntityType.IRON_GOLEM,
            EntityType.SQUID,
            EntityType.ALLAY,
            EntityType.HAPPY_GHAST,
            EntityType.ARMOR_STAND,
            EntityType.ITEM_FRAME,
            EntityType.END_CRYSTAL,
            EntityType.MINECART,
            EntityType.CHEST_MINECART,
            EntityType.OAK_BOAT,
            EntityType.ITEM,
            EntityType.INTERACTION);

    /** The arrows of the players who leave, by the region they leave from. */
    private final Map<String, Arrow> arrows = new LinkedHashMap<>();
    /** Those players' UUIDs. */
    private final Map<String, UUID> shooters = new LinkedHashMap<>();

    /** Whether the native plugin is there to ask. */
    private boolean bridge;

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        Player attacker = Bukkit.getPlayerExact(args[1]);
        Player target = Bukkit.getPlayerExact(args[2]);
        World world = Bukkit.getWorlds().get(0);
        bridge = args.length > 3;
        List<Runnable> steps = new ArrayList<>();
        if (args[0].equals("leaving")) {
            // args[1] leaves from no region, args[2] from one that denies PvP.
            leave("none", attacker, world);
            leave("deny", target, world);
            getLogger().info("done: leaving");
            return true;
        }
        if (args[0].equals("left")) {
            left(steps, target, world);
        } else {
            online(steps, args[0], attacker, target, world);
        }
        steps.add(() -> getLogger().info("done: " + args[0]));
        // The contract answers with the positions of the last tick: each question two ticks after the teleport.
        for (int i = 0; i < steps.size(); i++) {
            getServer().getScheduler().runTaskLater(this, steps.get(i), 2L * i + 1);
        }
        return true;
    }

    private void online(List<Runnable> steps, String phase, Player attacker, Player target, World world) {
        for (var from : REGIONS.entrySet()) {
            for (var to : REGIONS.entrySet()) {
                steps.add(() -> {
                    attacker.teleport(new Location(world, from.getValue() + 0.5, -60, 4.5));
                    target.teleport(new Location(world, to.getValue() + 0.5, -60, 5.5));
                });
                steps.add(() -> hit(
                        phase + "/pvp/" + from.getKey() + "/" + to.getKey(), attacker, attacker.getUniqueId(), target));
            }
            steps.add(() -> {
                Block block = world.getBlockAt(from.getValue(), -61, 4);
                var event = new BlockBreakEvent(block, attacker);
                answer(phase + "/break/" + from.getKey(), event, BREAK, attacker.getUniqueId(), block, null);
                hit(phase + "/self/" + from.getKey(), attacker, attacker.getUniqueId(), attacker);
            });
        }
        List<Entity> spawned = new ArrayList<>();
        steps.add(() -> spawn(world, target, spawned));
        steps.add(() -> {
            for (Entity entity : spawned) {
                hit(
                        phase + "/" + entity.getScoreboardTags().iterator().next(),
                        attacker,
                        attacker.getUniqueId(),
                        entity);
            }
            spawned.forEach(Entity::remove);
        });
    }

    /** What an arrow may do whose shooter is no longer on the server. */
    private void left(List<Runnable> steps, Player target, World world) {
        for (var to : REGIONS.entrySet()) {
            steps.add(() -> target.teleport(new Location(world, to.getValue() + 0.5, -60, 5.5)));
            steps.add(() -> arrows.forEach(
                    (from, arrow) -> hit("left/pvp/" + from + "/" + to.getKey(), arrow, shooters.get(from), target)));
        }
        List<Entity> spawned = new ArrayList<>();
        steps.add(() -> spawn(world, target, spawned));
        steps.add(() -> {
            arrows.forEach((from, arrow) -> getLogger().info("shooter " + from + " " + arrow.getShooter()));
            for (Entity entity : spawned) {
                hit(
                        "left/" + entity.getScoreboardTags().iterator().next(),
                        arrows.get("none"),
                        shooters.get("none"),
                        entity);
            }
            spawned.forEach(Entity::remove);
        });
    }

    /** Has a player shoot an arrow that stays, in the region the player leaves from. */
    private void leave(String region, Player player, World world) {
        player.teleport(new Location(world, REGIONS.get(region) + 0.5, -60, 4.5));
        Arrow arrow = world.spawn(new Location(world, 4.5, -50, 4.5), Arrow.class, a -> {
            a.setGravity(false);
            a.setShooter(player);
        });
        arrows.put(region, arrow);
        shooters.put(region, player.getUniqueId());
    }

    /** One of each of {@link #ENTITIES} in each of {@link #ENTITY_REGIONS}, tagged with its key, away from the players. */
    private static void spawn(World world, Player owner, List<Entity> into) {
        for (var region : ENTITY_REGIONS.entrySet()) {
            for (int i = 0; i < ENTITIES.size(); i++) {
                EntityType type = ENTITIES.get(i);
                var at = new Location(world, region.getValue() - 3.5 + i % 5 * 2, -60, 12.5 + i / 5 * 2);
                into.add(world.spawn(at, type.getEntityClass(), entity -> {
                    entity.setGravity(false);
                    entity.addScoreboardTag(type.getKey().getKey() + "/" + region.getKey());
                    switch (entity) {
                        case Tameable pet -> pet.setOwner(owner);
                        case ItemFrame frame -> frame.setFacingDirection(BlockFace.UP);
                        case Item item -> item.setItemStack(new ItemStack(Material.STONE));
                        default -> {}
                    }
                    if (entity instanceof Mob mob) {
                        mob.setAI(false);
                    }
                }));
            }
        }
    }

    /** Has {@code damager}, the player {@code attacker} or an arrow of that player, hit {@code target}. */
    private void hit(String key, Entity damager, UUID attacker, Entity target) {
        boolean shot = damager instanceof Arrow;
        DamageSource source = DamageSource.builder(shot ? DamageType.ARROW : DamageType.PLAYER_ATTACK)
                .withCausingEntity(damager)
                .withDirectEntity(damager)
                .build();
        var cause = shot ? EntityDamageEvent.DamageCause.PROJECTILE : EntityDamageEvent.DamageCause.ENTITY_ATTACK;
        var event = new EntityDamageByEntityEvent(damager, target, cause, source, 1.0);
        answer(key, event, DAMAGE, attacker, target.getLocation().getBlock(), target);
    }

    private <E extends Event & Cancellable> void answer(
            String key, E event, int action, UUID player, Block at, Entity target) {
        getServer().getPluginManager().callEvent(event);
        getLogger().info("worldguard " + key + " " + (event.isCancelled() ? 0 : 1));
        if (bridge) {
            getServer()
                    .dispatchCommand(
                            getServer().getConsoleSender(),
                            "protectionask " + key + " " + action + " " + at.getX() + " " + at.getY() + " " + at.getZ()
                                    + " " + hex(player) + " " + (target == null ? "0" : hex(target.getUniqueId())));
        }
    }

    private static String hex(UUID id) {
        return id.toString().replace("-", "");
    }
}

// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit.examples.behave;

import com.destroystokyo.paper.entity.ai.Goal;
import com.destroystokyo.paper.entity.ai.GoalKey;
import com.destroystokyo.paper.entity.ai.GoalType;
import com.destroystokyo.paper.entity.ai.MobGoals;
import com.destroystokyo.paper.entity.ai.VanillaGoal;
import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumSet;
import java.util.List;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.attribute.Attribute;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.IronGolem;
import org.bukkit.entity.Mob;
import org.bukkit.entity.Player;
import org.bukkit.entity.Skeleton;
import org.bukkit.entity.Villager;
import org.bukkit.entity.Zombie;
import org.bukkit.inventory.ItemStack;

/**
 * {@code MobGoals}: {@code goals kinds} tells the goals of a new mob of every type, {@code goals
 * keys} asks and removes the goals of a zombie by key, object and type, {@code goals spawn} in the
 * spawn's consumer, {@code goals own} gives an iron golem and a villager goals of a plugin and
 * {@code goals ran} tells what they did and removes them, {@code goals back} removes Vanilla goals and
 * adds them back, {@code goals returned} tells whether they run, {@code goals weapon} changes a
 * skeleton's weapon. The goals are sorted: Paper keeps them in
 * a hash set.
 */
final class Goals {
    private Goals() {}

    private static final List<String> TOLD = new ArrayList<>();
    private static IronGolem golem;
    private static Villager villager;
    private static Own<IronGolem> look;
    private static Zombie prey;

    /** A goal of a plugin that tells when it starts and stops. */
    private record Own<T extends Mob>(GoalKey<T> key, EnumSet<GoalType> types, boolean on) implements Goal<T> {
        static <T extends Mob> Own<T> of(Class<T> type, String name, boolean on, GoalType... types) {
            EnumSet<GoalType> set = EnumSet.noneOf(GoalType.class);
            set.addAll(List.of(types));
            return new Own<>(GoalKey.of(type, new NamespacedKey("behave", name)), set, on);
        }

        @Override
        public boolean shouldActivate() {
            return on;
        }

        @Override
        public void start() {
            TOLD.add("start " + key.getNamespacedKey().getKey());
        }

        @Override
        public void stop() {
            TOLD.add("stop " + key.getNamespacedKey().getKey());
        }

        @Override
        public GoalKey<T> getKey() {
            return key;
        }

        @Override
        public EnumSet<GoalType> getTypes() {
            return types;
        }
    }

    /** The answer, which the player gets as chat too: that is compared. */
    static Object run(String[] a, Player player, World world) {
        List<String> out = switch (a[0]) {
            case "kinds" -> kinds(world);
            case "keys" -> keys(world);
            case "spawn" -> spawn(world);
            case "own" -> own(world);
            case "back" -> back(world);
            case "returned" -> returned();
            case "weapon" -> weapon(world);
            default -> ran();
        };
        out.forEach(player::sendMessage);
        return out;
    }

    private static MobGoals goals() {
        return Bukkit.getMobGoals();
    }

    private static <T extends Mob> GoalKey<T> key(Class<T> type, GoalKey<?> as) {
        return GoalKey.of(type, as.getNamespacedKey());
    }

    private static <T extends Mob> String tell(Collection<Goal<T>> goals) {
        return goals.size()
                + goals.stream()
                        .map(g -> " " + g.getKey().getEntityClass().getSimpleName() + ":"
                                + g.getKey().getNamespacedKey().getKey() + g.getTypes())
                        .sorted()
                        .reduce("", String::concat);
    }

    private static <T extends Mob> int count(T mob) {
        return goals().getAllGoals(mob).size();
    }

    private static List<String> kinds(World world) {
        List<String> out = new ArrayList<>();
        for (EntityType type : EntityType.values()) {
            if (type.getEntityClass() != null && Mob.class.isAssignableFrom(type.getEntityClass())) {
                Mob mob = (Mob) world.spawnEntity(new Location(world, 8.5, 205, 8.5), type);
                out.add(type + " " + tell(goals().getAllGoals(mob)));
                mob.getPassengers().forEach(Entity::remove);
                // The chicken of a baby zombie (Vanilla's random jockey).
                if (mob.getVehicle() != null) mob.getVehicle().remove();
                mob.remove();
            }
        }
        return out;
    }

    private static List<String> keys(World world) {
        List<String> out = new ArrayList<>();
        Zombie zombie = world.spawn(new Location(world, 8.5, 205, 8.5), Zombie.class, z -> z.setAI(false));
        MobGoals g = goals();
        Goal<Zombie> attack = g.getGoal(zombie, VanillaGoal.ZOMBIE_ATTACK);
        out.add("constant " + attack.getKey().equals(VanillaGoal.ZOMBIE_ATTACK) + " "
                + g.hasGoal(zombie, VanillaGoal.ZOMBIE_ATTACK) + " same "
                + (attack == g.getGoal(zombie, VanillaGoal.ZOMBIE_ATTACK)));
        out.add("other class " + g.hasGoal(zombie, key(Zombie.class, VanillaGoal.HURT_BY)) + " "
                + g.getGoal(zombie, key(Zombie.class, VanillaGoal.HURT_BY)));
        for (GoalType type : GoalType.values()) {
            out.add(type + " " + tell(g.getAllGoals(zombie, type)) + " without "
                    + g.getAllGoalsWithout(zombie, type).size());
        }
        g.removeGoal(zombie, key(Zombie.class, VanillaGoal.HURT_BY));
        out.add("removed by another class " + count(zombie));
        g.removeGoal(zombie, VanillaGoal.ZOMBIE_ATTACK);
        out.add("removed by key " + g.hasGoal(zombie, VanillaGoal.ZOMBIE_ATTACK) + " " + count(zombie));
        g.removeGoal(zombie, attack);
        g.removeGoal(zombie, VanillaGoal.ZOMBIE_ATTACK);
        out.add("removed again " + count(zombie));
        for (Goal<Zombie> goal : g.getAllGoals(zombie)) {
            if (goal.getKey().getNamespacedKey().equals(VanillaGoal.NEAREST_ATTACKABLE.getNamespacedKey())) {
                g.removeGoal(zombie, goal);
                break;
            }
        }
        out.add("removed one of four " + tell(g.getAllGoals(zombie, GoalType.TARGET)));
        g.removeAllGoals(zombie, GoalType.MOVE);
        out.add("removed MOVE " + tell(g.getAllGoals(zombie)));
        g.removeAllGoals(zombie);
        out.add("removed all " + count(zombie));
        zombie.remove();
        return out;
    }

    private static List<String> spawn(World world) {
        List<String> out = new ArrayList<>();
        Location at = new Location(world, 8.5, 205, 8.5);
        out.add("created " + tell(goals().getAllGoals(world.createEntity(at, Zombie.class))));
        Zombie zombie = world.spawn(at, Zombie.class, z -> {
            out.add("before " + count(z));
            goals().removeGoal(z, VanillaGoal.ZOMBIE_ATTACK);
            goals().removeAllGoals(z, GoalType.TARGET);
            goals().addGoal(z, 1, Own.of(Zombie.class, "early", false, GoalType.MOVE));
            out.add("changed " + count(z));
        });
        out.add("spawned " + tell(goals().getAllGoals(zombie)));
        zombie.remove();
        zombie = world.spawn(at, Zombie.class, goals()::removeAllGoals);
        out.add("cleared " + count(zombie));
        zombie.remove();
        return out;
    }

    /** Vanilla goals removed and added back, one of them twice; {@link #returned} tells which of them ran since. */
    private static List<String> back(World world) {
        List<String> out = new ArrayList<>();
        Location at = new Location(world, 5.5, 200, -3.5);
        golem = world.spawn(at, IronGolem.class);
        Zombie zombie = world.spawn(at.clone().add(2, 0, 0), Zombie.class, z -> {
            z.setShouldBurnInDay(false);
            Goal<Zombie> attack = goals().getGoal(z, VanillaGoal.ZOMBIE_ATTACK);
            goals().removeGoal(z, attack);
            out.add("early " + goals().hasGoal(z, VanillaGoal.ZOMBIE_ATTACK));
            goals().addGoal(z, 2, attack);
        });
        out.add("spawned " + goals().hasGoal(zombie, VanillaGoal.ZOMBIE_ATTACK));
        MobGoals g = goals();
        Collection<Goal<IronGolem>> all = g.getAllGoals(golem);
        g.removeAllGoals(golem);
        out.add("cleared " + count(golem));
        all.forEach(goal -> g.addGoal(golem, 5, goal));
        out.add("back " + g.getAllGoals(golem).equals(all) + " " + tell(g.getAllGoals(golem)));
        all.forEach(goal -> g.removeGoal(golem, goal));
        out.add("cleared " + count(golem));
        all.stream()
                .filter(goal -> !goal.getTypes().contains(GoalType.LOOK)
                        || goal.getTypes().contains(GoalType.MOVE))
                // the attack before strolling and looking around, which else keep it from starting at random
                .forEach(goal -> g.addGoal(golem, attacks(goal) ? 1 : 2, goal));
        out.add("some back " + tell(g.getAllGoals(golem)));
        zombie.remove();
        out.add("removed " + tell(g.getAllGoals(zombie)));
        g.removeGoal(zombie, VanillaGoal.ZOMBIE_ATTACK);
        out.add("removed without one " + count(zombie));
        // the nearest target, and it outlives the golem's hits: no other mob is attacked
        prey = world.spawn(at.clone().add(1, 0, 0), Zombie.class, z -> {
            z.setAI(false);
            z.getAttribute(Attribute.MAX_HEALTH).setBaseValue(1000);
            z.setHealth(1000);
        });
        return out;
    }

    private static boolean attacks(Goal<?> goal) {
        return goal.getTypes().contains(GoalType.TARGET)
                || goal.getKey().getNamespacedKey().getKey().equals("melee_attack");
    }

    /** The golem attacked with the goals it got back. */
    private static List<String> returned() {
        List<String> out = new ArrayList<>();
        out.add("attacked " + (prey.getHealth() < 1000));
        prey.remove();
        golem.remove();
        prey = null;
        golem = null;
        return out;
    }

    private static List<String> weapon(World world) {
        List<String> out = new ArrayList<>();
        Skeleton skeleton = world.spawn(new Location(world, 8.5, 205, 8.5), Skeleton.class);
        for (Material item : List.of(Material.STONE_SWORD, Material.BOW, Material.AIR, Material.BOW)) {
            skeleton.getEquipment().setItemInMainHand(new ItemStack(item));
            out.add(item + " " + tell(goals().getAllGoals(skeleton, GoalType.MOVE)));
        }
        goals().removeAllGoals(skeleton);
        skeleton.getEquipment().setItemInMainHand(new ItemStack(Material.BOW));
        out.add("cleared, then a bow " + tell(goals().getAllGoals(skeleton)));
        skeleton.remove();
        return out;
    }

    private static List<String> own(World world) {
        TOLD.clear();
        List<String> out = new ArrayList<>();
        golem = world.spawn(new Location(world, 5.5, 200, -3.5), IronGolem.class);
        villager = world.spawn(new Location(world, -4.5, 200, -3.5), Villager.class);
        MobGoals g = goals();
        g.removeAllGoals(golem);
        out.add("cleared " + count(golem) + " " + tell(g.getAllGoalsWithout(golem, GoalType.MOVE)));
        look = Own.of(IronGolem.class, "look", true, GoalType.LOOK);
        g.addGoal(golem, 3, look);
        g.addGoal(golem, 1, look);
        g.addGoal(golem, 2, Own.of(IronGolem.class, "look", false, GoalType.MOVE));
        g.addGoal(golem, 2, Own.of(IronGolem.class, "none", true));
        g.addGoal(golem, 2, Own.of(IronGolem.class, "both", false, GoalType.JUMP, GoalType.TARGET));
        out.add("golem " + tell(g.getAllGoals(golem)));
        for (GoalType type : GoalType.values()) {
            out.add(type + " " + tell(g.getAllGoals(golem, type)) + " without "
                    + tell(g.getAllGoalsWithout(golem, type)));
        }
        out.add("other class "
                + g.hasGoal(golem, GoalKey.of(IronGolem.class, look.key().getNamespacedKey())) + " "
                + g.getGoals((Mob) golem, GoalKey.of(Mob.class, look.key().getNamespacedKey())));
        out.add("villager " + g.getAllGoals(villager) + g.getGoal(villager, key(Villager.class, VanillaGoal.FLOAT)));
        g.removeAllGoals(villager);
        g.addGoal(villager, 1, Own.of(Villager.class, "stay", true, GoalType.MOVE));
        out.add("villager " + tell(g.getAllGoals(villager)));
        return out;
    }

    private static List<String> ran() {
        MobGoals g = goals();
        TOLD.sort(null);
        List<String> out = new ArrayList<>();
        out.add("golem runs " + tell(g.getRunningGoals(golem)) + " LOOK "
                + tell(g.getRunningGoals(golem, GoalType.LOOK)) + " without "
                + tell(g.getRunningGoalsWithout(golem, GoalType.LOOK)));
        out.add("villager runs " + tell(g.getRunningGoals(villager)));
        g.removeGoal(golem, GoalKey.of(IronGolem.class, look.key().getNamespacedKey()));
        out.add("golem " + tell(g.getAllGoals(golem)));
        g.removeAllGoals(villager);
        out.add("villager " + tell(g.getAllGoals(villager)));
        g.removeAllGoals(golem);
        out.addAll(TOLD);
        golem.remove();
        villager.remove();
        golem = null;
        villager = null;
        return out;
    }
}

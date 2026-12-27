// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit.examples.behave;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.LivingEntity;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;

/**
 * Entities a plugin made but did not add yet ({@code World.createEntity}): {@code draft reads
 * <type>} calls every query of one, {@code draft writes <type>} every setter with the query that
 * belongs to it, and {@code draft adds <type>} sets a few values, adds the entity and says what it
 * is and carries then, and how often what it carried is there.
 */
final class Drafts {
    private static final EquipmentSlot[] SLOTS = {
        EquipmentSlot.HAND,
        EquipmentSlot.OFF_HAND,
        EquipmentSlot.FEET,
        EquipmentSlot.LEGS,
        EquipmentSlot.CHEST,
        EquipmentSlot.HEAD
    };
    private static final Material[] ITEMS = {
        Material.IRON_SWORD,
        Material.SHIELD,
        Material.GOLDEN_BOOTS,
        Material.IRON_LEGGINGS,
        Material.DIAMOND_CHESTPLATE,
        Material.LEATHER_HELMET
    };

    /** Random or the identity of the one entity: they differ between two runs of one server. */
    private static final Set<String> RANDOM = Set.of(
            "getAsString", "getPossibleExperienceReward", "getScoreboardEntryName", "pointers", "teamDisplayName");

    private Drafts() {}

    static List<Object> run(String[] a, Fuzz fuzz, World world) {
        EntityType type = EntityType.valueOf(a[1]);
        String name = "draft " + type;
        List<Object> out = new ArrayList<>();
        Entity e = make(world, type);
        List<Method> all = fuzz.methodsOf(type.getEntityClass());
        List<Method> queries = all.stream()
                .filter(m -> Fuzz.isQuery(m) && !RANDOM.contains(m.getName()))
                .toList();
        switch (a[0]) {
            case "reads" -> queries.forEach(m -> out.add(fuzz.call(name, e, m, fuzz.args(m, null))));
            case "writes" -> {
                for (Method m : all) {
                    if (!m.getName().startsWith("set")) {
                        continue;
                    }
                    // Each on an entity of its own: one that fails or breaks it says nothing of the next.
                    Entity fresh = make(world, type);
                    out.add(fuzz.call(name, fresh, m, fuzz.args(m, null)));
                    for (Method q : queries) {
                        String n = q.getName().replaceFirst("^(get|is|has)", "");
                        if (q.getParameterCount() == 0
                                && !n.isEmpty()
                                && m.getName().endsWith(n)) {
                            Map<String, Object> after = fuzz.call(name, fresh, q, new Object[0]);
                            after.put("after", Fuzz.sig(m));
                            out.add(after);
                        }
                    }
                }
            }
            case "adds" -> out.add(Map.of("call", "draft adds " + type, "args", List.of(), "r", adds(e, world)));
            default -> throw new IllegalArgumentException(a[0]);
        }
        return out;
    }

    private static Entity make(World world, EntityType type) {
        return world.createEntity(new Location(world, 4.5, Fixture.Y, 4.5), type.getEntityClass());
    }

    private static List<String> adds(Entity e, World world) {
        List<String> out = new ArrayList<>();
        out.add("new " + look(e));
        e.addScoreboardTag("bdraft");
        if (e instanceof LivingEntity living) {
            var max = living.getAttribute(org.bukkit.attribute.Attribute.MAX_HEALTH);
            if (max != null) {
                max.setBaseValue(30);
            }
            living.setHealth(7);
            living.setAI(false);
            var equipment = living.getEquipment();
            for (int i = 0; equipment != null && i < SLOTS.length; i++) {
                if (living.canUseEquipmentSlot(SLOTS[i])) {
                    equipment.setItem(SLOTS[i], new ItemStack(ITEMS[i]));
                }
            }
        }
        out.add("set " + look(e));
        out.add("added " + (world.addEntity(e) == e));
        out.add("now " + look(e));
        int there = 0;
        for (Entity other : world.getEntities()) {
            if (other.getScoreboardTags().contains("bdraft")) {
                there++;
                out.add("found " + look(other));
            }
        }
        out.add("there " + there);
        e.remove();
        return out;
    }

    /** What the entity is and carries. */
    private static String look(Entity e) {
        StringBuilder out = new StringBuilder("valid " + e.isValid() + " dead " + e.isDead());
        if (e instanceof LivingEntity living) {
            var max = living.getAttribute(org.bukkit.attribute.Attribute.MAX_HEALTH);
            out.append(" health ").append(living.getHealth()).append('/').append(max == null ? null : max.getValue());
            out.append(" ai ").append(living.hasAI());
            var equipment = living.getEquipment();
            for (EquipmentSlot slot : equipment == null ? new EquipmentSlot[0] : SLOTS) {
                try {
                    ItemStack item = equipment.getItem(slot);
                    out.append(' ').append(slot).append('=').append(item.getType());
                    out.append('x').append(item.getAmount());
                } catch (RuntimeException ex) {
                    out.append(' ')
                            .append(slot)
                            .append('!')
                            .append(ex.getClass().getSimpleName());
                }
            }
        }
        return out.toString();
    }
}

// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.openbukkit.abi.SoulEntities;

/**
 * What plugins change of the player of the login events ({@code PlayerLoginEvent}, {@code
 * PlayerSpawnLocationEvent}) before the server has it. Paper hands out Mojang's new player there
 * and reads the saved one over it when it enters the world: the changes stay only on a player
 * without saved data, and on every player the persistent values, attribute modifiers and
 * attributes the saved ones do not name and the statistics.
 */
final class LoginPlayer {
    private final Map<Integer, Double> props = new ConcurrentHashMap<>();
    private final Map<String, String> slots = new ConcurrentHashMap<>();
    private final Map<String, Double> bases = new ConcurrentHashMap<>();
    private final Map<String, List<VEntity.Modifier>> modifiers = new ConcurrentHashMap<>();
    /** The saved statistics, which Paper's player has here already, with the changes of plugins. */
    final PlayerRecords statistics;
    /** How much plugins changed each statistic by. */
    private final Map<String, Long> counted = new ConcurrentHashMap<>();

    final Map<PotionEffectType, PotionEffect> effects = new ConcurrentHashMap<>();
    /** The velocity a plugin gave it; null for none. */
    volatile org.bukkit.util.Vector velocity;

    final Map<String, Object> data = new ConcurrentHashMap<>();
    /** Its other saved values that plugins changed: scoreboard tags and the custom name. */
    private final Map<String, Object> saved = new java.util.LinkedHashMap<>();

    LoginPlayer(java.util.UUID player) {
        statistics = PlayerRecords.saved(player);
    }

    /** The changes of a player of the login events; null for every other entity. */
    static LoginPlayer of(Object entity) {
        return entity instanceof VPlayerProps p ? p.login() : null;
    }

    /** What Mojang's new player holds before its saved data is read. */
    static double fresh(int prop) {
        return switch (prop) {
            case SoulEntities.PROP_HEALTH, SoulEntities.PROP_MAX_HEALTH, SoulEntities.PROP_PLAYER_FOOD -> 20;
            case SoulEntities.PROP_MAX_NO_DAMAGE_TICKS -> 20;
            case SoulEntities.PROP_AIR, SoulEntities.PROP_MAX_AIR -> 300;
            case SoulEntities.PROP_PLAYER_SATURATION -> 5;
            case SoulEntities.PROP_PLAYER_SATURATED_REGEN_RATE -> 10;
            case SoulEntities.PROP_PLAYER_UNSATURATED_REGEN_RATE, SoulEntities.PROP_PLAYER_STARVATION_RATE -> 80;
            case SoulEntities.PROP_PLAYER_FLY_SPEED -> 0.05F;
            case SoulEntities.PROP_PLAYER_WALK_SPEED -> 0.1F;
            case SoulEntities.PROP_WIDTH -> 0.6F;
            case SoulEntities.PROP_HEIGHT -> 1.8F;
            case SoulEntities.PROP_COLLIDABLE,
                    SoulEntities.PROP_MOB_PICKUP,
                    SoulEntities.PROP_VISIBLE_BY_DEFAULT,
                    SoulEntities.PROP_PLAYER_AFFECTS_SPAWNING -> 1;
            default -> 0;
        };
    }

    /** Changes the values {@link #saved}; false for every other entity than the player of the login events. */
    static boolean edit(Object entity, java.util.function.Consumer<Map<String, Object>> change) {
        LoginPlayer login = of(entity);
        if (login == null) return false;
        synchronized (login.saved) {
            change.accept(login.saved);
        }
        ((VPlayerProps) entity).loginChanged();
        return true;
    }

    void prop(int prop, double value) {
        props.put(prop, value);
    }

    void slot(String slot, String snbt) {
        slots.put(slot, snbt);
    }

    void base(String attribute, double value) {
        bases.put(attribute, value);
    }

    void modifiers(String attribute, List<VEntity.Modifier> all) {
        modifiers.put(attribute, all);
    }

    void statistic(String criteria, int value) {
        counted.merge(criteria, (long) value - statistics.statistic(criteria), Long::sum);
        statistics.statistic(criteria, value);
    }

    /** What Vanilla saves of a new player at {@code yaw}, with the effects it got here (SNBT). */
    String nbt(float yaw) {
        Map<String, Object> out = new java.util.LinkedHashMap<>();
        out.put("Pos", List.of(0.0, 0.0, 0.0));
        var motion = velocity;
        out.put(
                "Motion",
                motion == null ? List.of(0.0, 0.0, 0.0) : List.of(motion.getX(), motion.getY(), motion.getZ()));
        out.put("Rotation", List.of(yaw, 0F));
        out.put("Health", 20F);
        out.put("Air", (short) 300);
        out.put("Fire", (short) 0);
        out.put("foodLevel", 20);
        out.put("foodSaturationLevel", 5F);
        out.put("foodExhaustionLevel", 0F);
        out.put("XpLevel", 0);
        out.put("XpP", 0F);
        out.put("XpTotal", 0);
        List<Object> list = new ArrayList<>();
        for (PotionEffect e : effects.values()) {
            list.add(Map.of(
                    "id", e.getType().getKey().toString(),
                    "duration", e.isInfinite() ? -1 : e.getDuration(),
                    "amplifier", (byte) e.getAmplifier(),
                    "ambient", (byte) (e.isAmbient() ? 1 : 0),
                    "show_particles", (byte) (e.hasParticles() ? 1 : 0),
                    "show_icon", (byte) (e.hasIcon() ? 1 : 0)));
        }
        if (!list.isEmpty()) out.put("active_effects", list);
        synchronized (saved) {
            out.putAll(saved);
        }
        return Snbt.write(out);
    }

    private static org.bukkit.attribute.Attribute attribute(String name) {
        return org.bukkit.Registry.ATTRIBUTE.get(org.bukkit.NamespacedKey.fromString(name));
    }

    /** The attributes the player's data names. */
    private static Set<String> savedAttributes(VPlayer player) {
        Set<String> names = new java.util.HashSet<>();
        if (player.savedPlayer().get("attributes") instanceof List<?> list) {
            for (Object o : list) {
                if (o instanceof Map<?, ?> m && m.get("id") instanceof String id) names.add(id);
            }
        }
        return names;
    }

    /** The player is in the world: it takes what stays of the changes (class comment). */
    void apply(VPlayer player) {
        var values = VEntityData.of(player);
        if (!data.isEmpty()) {
            var names = values.names();
            data.forEach((name, value) -> {
                if (!names.contains(name)) values.setNbt(name, value);
            });
        }
        counted.forEach(player::count);
        boolean known = player.hasPlayedBefore();
        Set<String> named = known && !bases.isEmpty() ? savedAttributes(player) : Set.of();
        bases.forEach((name, value) -> {
            var attribute = attribute(name);
            if (attribute != null && !named.contains(name)) ((VEntity) player).setAttributeBase(attribute, value);
        });
        modifiers.forEach((name, all) -> {
            var attribute = attribute(name);
            if (attribute == null) return;
            var there = ((VEntity) player).attributeModifiers(attribute);
            for (VEntity.Modifier m : all) {
                if (there.stream().noneMatch(t -> t.id().equals(m.id()))) {
                    ((VEntity) player).addAttributeModifier(attribute, m);
                }
            }
        });
        if (known) return;
        props.forEach((prop, value) -> {
            // Vanilla gives a new player the server's mode when it enters the world
            if (prop != SoulEntities.PROP_PLAYER_GAME_MODE) player.set(prop, value, true);
        });
        slots.forEach((slot, snbt) -> MenuStates.checkInventory(
                EntityApi.setSlot(player.getUniqueId(), slot, snbt), "PlayerInventory.setItem"));
        player.addPotionEffects(effects.values());
        if (velocity != null) player.setVelocity(velocity);
        Map<String, Object> rest;
        synchronized (saved) {
            rest = new java.util.LinkedHashMap<>(saved);
        }
        if (rest.remove("CustomName") instanceof Object name) player.customName(VTileState.textOf(name));
        if (!rest.isEmpty()) VEntityKinds.merge(player, rest);
    }
}

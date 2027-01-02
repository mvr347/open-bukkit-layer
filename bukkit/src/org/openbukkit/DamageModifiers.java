// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.JAVA_FLOAT;
import static java.lang.foreign.ValueLayout.JAVA_INT;

import com.google.common.base.Function;
import java.lang.foreign.MemorySegment;
import java.util.Collection;
import java.util.Collections;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.damage.DamageType;
import org.bukkit.entity.LivingEntity;
import org.bukkit.event.entity.EntityDamageEvent.DamageModifier;
import org.bukkit.inventory.EntityEquipment;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.tag.DamageTypeTags;
import org.openbukkit.abi.SoulEvents;

/**
 * The damage modifiers of an {@code EntityDamageEvent} the way the server reduces a hit after the
 * plugins saw it ({@code LivingEntity.hurtServer} and {@code actuallyHurt}): a helmet against
 * falling blocks, armour, the Resistance effect and absorption, each as a function of the damage
 * left before it, so that {@code getFinalDamage} tells what the entity takes and a changed base
 * damage moves them along. The protection of enchantments ({@code MAGIC}) is the one the server
 * reports with the event.
 */
final class DamageModifiers {
    private DamageModifiers() {}

    private static final Double ZERO = -0.0;
    private static final Function<Double, Double> NONE = d -> ZERO;

    /** The modifiers an event of the server has, in the order the server takes them. */
    private static final Set<DamageModifier> KEYS = Collections.unmodifiableSet(EnumSet.of(
            DamageModifier.BASE,
            DamageModifier.HARD_HAT,
            DamageModifier.BLOCKING,
            DamageModifier.ARMOR,
            DamageModifier.RESISTANCE,
            DamageModifier.MAGIC,
            DamageModifier.ABSORPTION));

    private static final DamageModifier[] ORDER = KEYS.toArray(DamageModifier[]::new);

    /**
     * An {@code EnumMap} whose key set, while it holds exactly {@link #KEYS}, is that one shared
     * set: the event's constructor compares the key sets of the values and the functions, which
     * is then the same set (it only reads them; Bukkit's events never add or remove a modifier).
     * Its null checks of the values and the functions are plain loops ({@link CheckedValues}).
     */
    static final class ModifierMap<V> extends EnumMap<DamageModifier, V> {
        ModifierMap(EnumMap<DamageModifier, ? extends V> m) {
            super(m);
        }

        @Override
        public Set<DamageModifier> keySet() {
            if (size() == ORDER.length) {
                boolean all = true;
                for (DamageModifier k : ORDER) {
                    all &= containsKey(k);
                }
                if (all) {
                    return KEYS;
                }
            }
            return super.keySet();
        }

        @Override
        public Collection<V> values() {
            return new CheckedValues<>(super.values()) {
                @Override
                boolean all(Predicate<? super V> p) {
                    if (size() != ORDER.length) {
                        return super.all(p);
                    }
                    for (DamageModifier k : ORDER) {
                        V v = ModifierMap.this.get(k);
                        if (v == null && !containsKey(k)) {
                            return super.all(p);
                        }
                        if (!p.test(v)) {
                            return false;
                        }
                    }
                    return true;
                }
            };
        }
    }

    /** Empty maps of the modifiers: copies of them skip looking up the enum's constants. */
    private static final EnumMap<DamageModifier, Double> EMPTY = new EnumMap<>(DamageModifier.class);

    private static final EnumMap<DamageModifier, Function<Double, Double>> EMPTY_FUNCTIONS =
            new EnumMap<>(DamageModifier.class);

    /** The functions where none applies; events get copies, as they keep the functions for setDamage. */
    private static final ModifierMap<Function<Double, Double>> DEFAULTS =
            functions(false, false, 0f, 0f, -1, false, 0f, 0.0);

    /** Bits of {@link #tags}: the damage type tags that decide which modifiers apply. */
    private static final int DAMAGES_HELMET = 1;

    private static final int BYPASSES_ARMOR = 2;
    private static final int BYPASSES_EFFECTS = 4;
    private static final int BYPASSES_RESISTANCE = 8;
    private static final int BYPASSES_ENCHANTMENTS = 16;
    private static final int BYPASSES_COOLDOWN = 32;

    /** The tags of {@code type} that decide which modifiers apply, as bits; none for no type. */
    static int tags(DamageType type) {
        if (type == null) {
            return 0;
        }
        return (DamageTypeTags.DAMAGES_HELMET.isTagged(type) ? DAMAGES_HELMET : 0)
                | (DamageTypeTags.BYPASSES_ARMOR.isTagged(type) ? BYPASSES_ARMOR : 0)
                | (DamageTypeTags.BYPASSES_EFFECTS.isTagged(type) ? BYPASSES_EFFECTS : 0)
                | (DamageTypeTags.BYPASSES_RESISTANCE.isTagged(type) ? BYPASSES_RESISTANCE : 0)
                | (DamageTypeTags.BYPASSES_ENCHANTMENTS.isTagged(type) ? BYPASSES_ENCHANTMENTS : 0)
                | (DamageTypeTags.BYPASSES_COOLDOWN.isTagged(type) ? BYPASSES_COOLDOWN : 0);
    }

    record Modifiers(Map<DamageModifier, Double> values, Map<DamageModifier, Function<Double, Double>> functions) {}

    /** What the server takes off {@code amount} damage to {@code living}, as its damage event reports it. */
    static Modifiers reported(MemorySegment e, LivingEntity living, DamageType type, int tags, double amount) {
        float protection = NativeProps.hasEvents21() ? e.get(JAVA_FLOAT, SoulEvents.EntityDamageEvent.protection) : 0f;
        Modifiers m = NativeProps.hasEvents41()
                ? of(
                        tags,
                        amount,
                        protection,
                        e.get(JAVA_INT, SoulEvents.EntityDamageEvent.helmet) != 0,
                        e.get(JAVA_FLOAT, SoulEvents.EntityDamageEvent.armor),
                        e.get(JAVA_FLOAT, SoulEvents.EntityDamageEvent.toughness),
                        e.get(JAVA_INT, SoulEvents.EntityDamageEvent.resistance),
                        e.get(JAVA_FLOAT, SoulEvents.EntityDamageEvent.absorption))
                : of(living, type, amount, protection);
        return withCooldown(
                m,
                NativeProps.hasEvents57()
                        ? e.get(JAVA_FLOAT, SoulEvents.EntityDamageEvent.last_hurt)
                        : cooldownReduction(living, tags));
    }

    /**
     * What a hit within the cool-down of the victim's last hit does not deal: that hit's damage
     * ({@code LivingEntity.hurtServer}); 0 outside the cool-down or for a type that ignores it. Asks
     * the server, for one before events 1.57.
     */
    static double cooldownReduction(LivingEntity victim, int tags) {
        if ((tags & BYPASSES_COOLDOWN) != 0) {
            return 0.0;
        }
        try {
            int ticks = victim.getNoDamageTicks();
            return ticks > 0 && ticks > victim.getMaximumNoDamageTicks() / 2 ? victim.getLastDamage() : 0.0;
        } catch (RuntimeException e) {
            return 0.0;
        }
    }

    /** {@code m} with {@code dealt} ({@link #cooldownReduction}) taken off the base damage first. */
    static Modifiers withCooldown(Modifiers m, double dealt) {
        if (dealt <= 0.0) {
            return m;
        }
        EnumMap<DamageModifier, Function<Double, Double>> f = new EnumMap<>(m.functions());
        f.put(DamageModifier.INVULNERABILITY_REDUCTION, d -> -Math.min(d, dealt));
        EnumMap<DamageModifier, Double> v = new EnumMap<>(DamageModifier.class);
        double left = m.values().get(DamageModifier.BASE);
        v.put(DamageModifier.BASE, left);
        for (var entry : f.entrySet()) {
            if (entry.getKey() != DamageModifier.BASE) {
                double reduction = entry.getValue().apply(left);
                v.put(entry.getKey(), reduction);
                left += reduction;
            }
        }
        return new Modifiers(v, f);
    }

    /**
     * The modifiers of {@code amount} damage of {@code type} to {@code victim}, whose enchantments
     * protect it by {@code protection} ({@code EnchantmentHelper.getDamageProtection}), with the
     * rest read from the entity (a server before events 1.41).
     */
    static Modifiers of(LivingEntity victim, DamageType type, double amount, float protection) {
        boolean helmet = type != null && DamageTypeTags.DAMAGES_HELMET.isTagged(type) && hasHelmet(victim);
        boolean armor = type == null || !DamageTypeTags.BYPASSES_ARMOR.isTagged(type);
        float points = armor ? (float) value(victim, Attribute.ARMOR) : 0f;
        float toughness = armor ? (float) value(victim, Attribute.ARMOR_TOUGHNESS) : 0f;
        boolean effects = type == null || !DamageTypeTags.BYPASSES_EFFECTS.isTagged(type);
        PotionEffect resistance = effects && (type == null || !DamageTypeTags.BYPASSES_RESISTANCE.isTagged(type))
                ? effect(victim, PotionEffectType.RESISTANCE)
                : null;
        return of(
                type,
                amount,
                protection,
                helmet,
                points,
                toughness,
                resistance == null ? -1 : resistance.getAmplifier(),
                absorption(victim));
    }

    /**
     * The modifiers of {@code amount} damage of {@code type} to an entity as the damage event
     * reports it: its enchantments' {@code protection}, whether it wears a {@code helmet}, its
     * armour {@code points} and {@code toughness}, the amplifier of its {@code resistance} (-1 for
     * none) and its {@code absorption}. The damage type decides which of them apply.
     */
    static Modifiers of(
            DamageType type,
            double amount,
            float protection,
            boolean helmet,
            float points,
            float toughness,
            int resistance,
            double absorption) {
        return of(tags(type), amount, protection, helmet, points, toughness, resistance, absorption);
    }

    /** {@link #of(DamageType, double, float, boolean, float, float, int, double)} with the type's {@link #tags}. */
    static Modifiers of(
            int tags,
            double amount,
            float protection,
            boolean helmet,
            float points,
            float toughness,
            int resistance,
            double absorption) {
        helmet = helmet && (tags & DAMAGES_HELMET) != 0;
        boolean armor = (tags & BYPASSES_ARMOR) == 0;
        boolean effects = (tags & BYPASSES_EFFECTS) == 0;
        int resisted = resistance >= 0 && effects && (tags & BYPASSES_RESISTANCE) == 0 ? resistance : -1;
        boolean enchants = effects && protection > 0f && (tags & BYPASSES_ENCHANTMENTS) == 0;
        var f = helmet || armor || resisted >= 0 || enchants || absorption != 0.0
                ? functions(helmet, armor, points, toughness, resisted, enchants, protection, absorption)
                : new ModifierMap<>(DEFAULTS);
        ModifierMap<Double> v = new ModifierMap<>(EMPTY);
        v.put(DamageModifier.BASE, amount);
        double left = amount;
        for (DamageModifier modifier : ORDER) {
            if (modifier == DamageModifier.BASE) {
                continue;
            }
            var function = f.get(modifier);
            Double reduction = function == NONE ? ZERO : function.apply(left);
            v.put(modifier, reduction);
            left += reduction;
        }
        return new Modifiers(v, f);
    }

    private static ModifierMap<Function<Double, Double>> functions(
            boolean helmet,
            boolean armor,
            float points,
            float toughness,
            int resistance,
            boolean enchants,
            float protection,
            double absorption) {
        ModifierMap<Function<Double, Double>> f = new ModifierMap<>(EMPTY_FUNCTIONS);
        // setDamage starts at the base amount and adds each function's result, including BASE.
        f.put(DamageModifier.BASE, NONE);
        f.put(DamageModifier.HARD_HAT, helmet ? d -> -(d - (double) ((float) (double) d * 0.75f)) : NONE);
        f.put(DamageModifier.BLOCKING, NONE);
        f.put(DamageModifier.ARMOR, armor ? d -> -(d - afterArmor((float) (double) d, points, toughness)) : NONE);
        f.put(
                DamageModifier.RESISTANCE,
                resistance < 0 ? NONE : d -> -(d - afterResistance((float) (double) d, resistance)));
        f.put(
                DamageModifier.MAGIC,
                enchants ? d -> d <= 0 ? -0.0 : -(d - afterProtection((float) (double) d, protection)) : NONE);
        f.put(DamageModifier.ABSORPTION, d -> -Math.max(d - Math.max(d - absorption, 0.0), 0.0));
        return f;
    }

    /** {@code CombatRules.getDamageAfterAbsorb}. */
    static double afterArmor(float damage, float armor, float toughness) {
        float f = 2.0f + toughness / 4.0f;
        float g = Math.clamp(armor - damage / f, armor * 0.2f, 20.0f);
        return damage * (1.0f - g / 25.0f);
    }

    /** {@code getDamageAfterMagicAbsorb}: Resistance takes a fifth per level. */
    static double afterResistance(float damage, int amplifier) {
        int i = (amplifier + 1) * 5;
        return Math.max(damage * (25 - i) / 25.0f, 0.0f);
    }

    /** {@code CombatRules.getDamageAfterMagicAbsorb}: each point of protection takes 4 %, at most 20 points. */
    static double afterProtection(float damage, float protection) {
        float f = Math.clamp(protection, 0.0f, 20.0f);
        return damage * (1.0f - f / 25.0f);
    }

    private static boolean hasHelmet(LivingEntity victim) {
        try {
            EntityEquipment eq = victim.getEquipment();
            return eq != null && !eq.getHelmet().isEmpty();
        } catch (RuntimeException e) {
            return false;
        }
    }

    private static double value(LivingEntity victim, Attribute attribute) {
        try {
            AttributeInstance a = VEntity.attributeQuiet(victim, attribute);
            return a == null ? 0.0 : a.getValue();
        } catch (RuntimeException e) {
            return 0.0;
        }
    }

    private static PotionEffect effect(LivingEntity victim, PotionEffectType type) {
        try {
            return victim.getPotionEffect(type);
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static double absorption(LivingEntity victim) {
        try {
            return victim.getAbsorptionAmount();
        } catch (RuntimeException e) {
            return 0.0;
        }
    }
}

// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.JAVA_INT;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BooleanSupplier;
import org.bukkit.NamespacedKey;
import org.bukkit.Registry;
import org.bukkit.event.entity.EntityPotionEffectEvent;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.openbukkit.abi.SoulCore;
import org.openbukkit.abi.SoulEntities;
import org.openbukkit.jvm.Native;

/** The effects of an entity as Bukkit's, with those hidden behind them: read from the server or from saved data. */
final class PotionEffects {
    private PotionEffects() {}

    /** A bot plugin changes the effects of its player object itself, which Paper gives no cause. */
    private static boolean itself;

    /** The cause of an effect a plugin changes now. */
    static EntityPotionEffectEvent.Cause cause() {
        return itself ? EntityPotionEffectEvent.Cause.UNKNOWN : EntityPotionEffectEvent.Cause.PLUGIN;
    }

    /** Runs {@code change} of a player object's own effects. */
    static boolean byItself(BooleanSupplier change) {
        boolean outer = itself;
        itself = true;
        try {
            return change.getAsBoolean();
        } finally {
            itself = outer;
        }
    }

    /** Whether both are the same but for what is hidden behind them: Vanilla does not count a new hidden one as added. */
    static boolean sameShown(PotionEffect a, PotionEffect b) {
        return b != null
                && a.getDuration() == b.getDuration()
                && a.getAmplifier() == b.getAmplifier()
                && a.isAmbient() == b.isAmbient()
                && a.hasParticles() == b.hasParticles()
                && a.hasIcon() == b.hasIcon();
    }

    /**
     * The effects the server has for the entity, only that of {@code key} unless it is 0; null when it does not answer.
     */
    static List<PotionEffect> read(UUID entity, int key) {
        var s = Native.scratch();
        List<int[]> found = new ArrayList<>();
        int status = Native.forEach(sink -> SoulEntities.effects(Ctx.current(), s.uuid(entity), sink), e -> {
            int effect = e.get(JAVA_INT, SoulEntities.ActiveEffect.effect);
            if (key == 0 || key == effect) {
                found.add(new int[] {
                    effect,
                    e.get(JAVA_INT, SoulEntities.ActiveEffect.duration_ticks),
                    e.get(JAVA_INT, SoulEntities.ActiveEffect.amplifier),
                    e.get(JAVA_INT, SoulEntities.ActiveEffect.flags),
                    e.get(JAVA_INT, SoulEntities.ActiveEffect.hidden)
                });
            }
        });
        if (status != SoulCore.STATUS_OK) return null; // left while the read waited, or a spawn the server queued
        List<PotionEffect> out = new ArrayList<>(found.size());
        PotionEffect hidden = null;
        for (int i = found.size() - 1; i >= 0; i--) {
            int[] e = found.get(i);
            PotionEffectType type = effectType(e[0]);
            if (type == null) continue;
            var effect = new PotionEffect(
                    type,
                    e[1],
                    e[2],
                    (e[3] & SoulEntities.EFFECT_FLAG_AMBIENT) != 0,
                    (e[3] & SoulEntities.EFFECT_FLAG_HIDE_PARTICLES) == 0,
                    (e[3] & SoulEntities.EFFECT_FLAG_HIDE_ICON) == 0,
                    hidden);
            hidden = e[4] == 0 ? null : effect;
            if (e[4] == 0) out.add(effect);
        }
        Collections.reverse(out);
        return out;
    }

    /** {@code shown} of the entity with the effects the server has hidden behind it now. */
    static PotionEffect withHidden(UUID entity, int key, PotionEffect shown) {
        if (shown == null || SoulEntities.hostMinor() < 34) return shown;
        List<PotionEffect> active = read(entity, key);
        if (active == null || active.isEmpty() || active.getFirst().getHiddenPotionEffect() == null) return shown;
        return new PotionEffect(
                shown.getType(),
                shown.getDuration(),
                shown.getAmplifier(),
                shown.isAmbient(),
                shown.hasParticles(),
                shown.hasIcon(),
                active.getFirst().getHiddenPotionEffect());
    }

    private static final Map<Integer, PotionEffectType> EFFECT_TYPES = new ConcurrentHashMap<>();

    /** The effect type of a key of the server; null for one the API does not know. */
    private static PotionEffectType effectType(int key) {
        return EFFECT_TYPES.computeIfAbsent(key, k -> {
            String name = Api.keyName(k);
            NamespacedKey id = name == null ? null : NamespacedKey.fromString(name);
            return id == null ? null : Registry.EFFECT.get(id);
        });
    }

    /** The {@code MobEffectInstance} list {@code effects} (NBT) as Bukkit effects. */
    static List<PotionEffect> saved(Object effects) {
        List<PotionEffect> out = new ArrayList<>();
        if (effects instanceof List<?> list) {
            for (Object o : list) {
                if (o instanceof Map<?, ?> m) {
                    NamespacedKey key = NamespacedKey.fromString(String.valueOf(m.get("id")));
                    PotionEffectType type = key == null ? null : Registry.EFFECT.get(key);
                    if (type != null) out.add(effect(type, m));
                }
            }
        }
        return out;
    }

    /** One saved effect with those hidden behind it, which are saved without their type. */
    private static PotionEffect effect(PotionEffectType type, Map<?, ?> m) {
        return new PotionEffect(
                type,
                (int) VEntityCommon.number(m.get("duration")),
                (int) VEntityCommon.number(m.get("amplifier")) & 0xff,
                flag(m.get("ambient"), false),
                flag(m.get("show_particles"), true),
                flag(m.get("show_icon"), true),
                m.get("hidden_effect") instanceof Map<?, ?> hidden ? effect(type, hidden) : null);
    }

    private static boolean flag(Object o, boolean fallback) {
        if (o instanceof Boolean b) {
            return b;
        }
        return o instanceof Number n ? n.intValue() != 0 : fallback;
    }
}

// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import io.papermc.paper.world.damagesource.CombatEntry;
import io.papermc.paper.world.damagesource.CombatTracker;
import io.papermc.paper.world.damagesource.FallLocationType;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.gson.GsonComponentSerializer;
import net.kyori.adventure.util.TriState;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.Registry;
import org.bukkit.damage.DamageSource;
import org.bukkit.damage.DamageType;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Mob;
import org.openbukkit.abi.SoulEntities;

/**
 * Entity state of {@code soulshale.entities} 1.11 (#692): a living entity's combat tracker
 * (Vanilla's {@code CombatTracker}, which the server keeps for players and mobs), Paper's friction
 * state, a mob's experience reward and whether it stands in daylight.
 */
final class VEntityCombat {
    private VEntityCombat() {}

    static void register() {
        VEntityKinds.register(LivingEntity.class, KCombat.class);
        VEntityKinds.register(io.papermc.paper.entity.Frictional.class, KFrictional.class);
        VEntityKinds.register(Mob.class, KMobReward.class);
    }

    /** Vanilla's fall locations in the order of their ids. */
    private static final FallLocationType[] FALLS = {
        FallLocationType.GENERIC,
        FallLocationType.LADDER,
        FallLocationType.VINES,
        FallLocationType.WEEPING_VINES,
        FallLocationType.TWISTING_VINES,
        FallLocationType.SCAFFOLDING,
        FallLocationType.OTHER_CLIMBABLE,
        FallLocationType.WATER
    };

    static FallLocationType fall(String id) {
        for (FallLocationType f : FALLS) {
            if (f.id().equals(id)) {
                return f;
            }
        }
        return null;
    }

    public interface KCombat extends LivingEntity {
        @Override
        default CombatTracker getCombatTracker() {
            NativeProps.entities("LivingEntity.getCombatTracker");
            return new Tracker(this);
        }
    }

    public interface KFrictional extends io.papermc.paper.entity.Frictional, Entity {
        @Override
        default TriState getFrictionState() {
            return switch ((int)
                    NativeProps.prop(this, SoulEntities.PROP_FRICTION_STATE, "Frictional.getFrictionState")) {
                case 0 -> TriState.FALSE;
                case 1 -> TriState.TRUE;
                default -> TriState.NOT_SET;
            };
        }

        @Override
        default void setFrictionState(TriState state) {
            VEntityKinds.notNull(state, "state");
            long v = switch (state) {
                case FALSE -> 0;
                case TRUE -> 1;
                case NOT_SET -> -1;
            };
            NativeProps.setProp(this, SoulEntities.PROP_FRICTION_STATE, v, "Frictional.setFrictionState");
        }
    }

    public interface KMobReward extends Mob {
        /** Vanilla's {@code getExperienceReward} as it would drop now (with the mob's equipment). */
        @Override
        default int getPossibleExperienceReward() {
            if (VWorldGaps.Unspawned.isUnspawned(this)) return DraftProps.experience(this);
            return (int) NativeProps.actInt(
                    this, SoulEntities.ENTITY_ACTION_XP_REWARD, 0, "Mob.getPossibleExperienceReward");
        }

        /** Vanilla's {@code isSunBurnTick} without the burning: daylight on the mob's eyes, not in water or snow. */
        @Override
        default boolean isInDaylight() {
            if (VWorldGaps.Unspawned.isUnspawned(this)) return false;
            return NativeProps.actInt(this, SoulEntities.ENTITY_ACTION_IN_DAYLIGHT, 0, "Mob.isInDaylight") != 0;
        }
    }

    /** A combat entry (Paper's {@code CombatEntry}). */
    record Entry(DamageSource source, float damage, FallLocationType fallLocation, float fallDistance)
            implements CombatEntry {
        @Override
        public DamageSource getDamageSource() {
            return source;
        }

        @Override
        public float getDamage() {
            return damage;
        }

        @Override
        public FallLocationType getFallLocationType() {
            return fallLocation;
        }

        @Override
        public float getFallDistance() {
            return fallDistance;
        }
    }

    /** An entry of the server's SNBT ({@code entities.act_text COMBAT_ENTRIES}). */
    private static Entry entry(LivingEntity owner, Map<?, ?> m) {
        DamageType type =
                m.get("type") instanceof String k ? Registry.DAMAGE_TYPE.get(NamespacedKey.fromString(k)) : null;
        Entity causing = entity(m.get("causing"));
        Entity direct = entity(m.get("direct"));
        Location at = m.get("pos") instanceof List<?> l && l.size() == 3
                ? new Location(owner.getWorld(), num(l.get(0)), num(l.get(1)), num(l.get(2)))
                : null;
        DamageSource source = new VBridge.VDamageSource(
                type != null ? type : DamageType.GENERIC,
                causing,
                direct != null ? direct : causing,
                at,
                net.kyori.adventure.pointer.Pointers.empty());
        return new Entry(
                source,
                (float) num(m.get("damage")),
                m.get("fall_location") instanceof String f ? fall(f) : null,
                (float) num(m.get("fall_distance")));
    }

    private static double num(Object v) {
        return v instanceof Number n ? n.doubleValue() : 0;
    }

    private static Entity entity(Object v) {
        UUID id = v == null ? null : VEntityKinds.uuid(v);
        return id == null ? null : VEntityKinds.entity(id);
    }

    /** An entry as the SNBT compound the server reads. */
    private static Map<String, Object> tag(CombatEntry e) {
        Map<String, Object> m = new LinkedHashMap<>();
        DamageSource s = e.getDamageSource();
        m.put("type", s.getDamageType().getKey().toString());
        if (s.getCausingEntity() != null) {
            m.put("causing", VEntityKinds.uuidNbt(s.getCausingEntity().getUniqueId()));
        }
        if (s.getDirectEntity() != null) {
            m.put("direct", VEntityKinds.uuidNbt(s.getDirectEntity().getUniqueId()));
        }
        if (s.getDamageLocation() != null) {
            Location l = s.getDamageLocation();
            m.put("pos", List.of(l.getX(), l.getY(), l.getZ()));
        }
        m.put("damage", e.getDamage());
        if (e.getFallLocationType() != null) {
            m.put("fall_location", e.getFallLocationType().id());
        }
        m.put("fall_distance", e.getFallDistance());
        return m;
    }

    /** Paper's {@code CombatEntry.combatEntry(entity, source, damage)}: the entity's fall location and distance now. */
    static CombatEntry create(LivingEntity entity, DamageSource source, float damage) {
        VEntityKinds.notNull(entity, "entity");
        VEntityKinds.notNull(source, "damageSource");
        return new Entry(
                source, damage, entity.getCombatTracker().calculateFallLocationType(), entity.getFallDistance());
    }

    static CombatEntry create(DamageSource source, float damage, FallLocationType fall, float fallDistance) {
        VEntityKinds.notNull(source, "damageSource");
        return new Entry(source, damage, fall, fallDistance);
    }

    /** The combat tracker of a living entity: each call reads or changes the server's. */
    record Tracker(LivingEntity entity) implements CombatTracker {
        @Override
        public LivingEntity getEntity() {
            return entity;
        }

        @Override
        public List<CombatEntry> getCombatEntries() {
            String snbt = NativeProps.actText(
                    entity, SoulEntities.ENTITY_ACTION_COMBAT_ENTRIES, "CombatTracker.getCombatEntries");
            List<CombatEntry> out = new ArrayList<>();
            if (Snbt.parse(snbt.isEmpty() ? "[]" : snbt) instanceof List<?> l) {
                for (Object o : l) {
                    if (o instanceof Map<?, ?> m) {
                        out.add(entry(entity, m));
                    }
                }
            }
            return out;
        }

        private void set(List<CombatEntry> entries, boolean append, String what) {
            List<Object> list = new ArrayList<>();
            for (CombatEntry e : entries) {
                VEntityKinds.notNull(e, "combat entry");
                list.add(tag(e));
            }
            NativeProps.act(
                    entity,
                    SoulEntities.ENTITY_ACTION_COMBAT_SET_ENTRIES,
                    append ? 1 : 0,
                    null,
                    Snbt.write(list),
                    what);
        }

        @Override
        public void setCombatEntries(List<CombatEntry> entries) {
            VEntityKinds.notNull(entries, "combatEntries");
            set(entries, false, "CombatTracker.setCombatEntries");
        }

        @Override
        public void addCombatEntry(CombatEntry entry) {
            VEntityKinds.notNull(entry, "combatEntry");
            set(List.of(entry), true, "CombatTracker.addCombatEntry");
        }

        @Override
        public CombatEntry computeMostSignificantFall() {
            long index = NativeProps.actInt(
                    entity,
                    SoulEntities.ENTITY_ACTION_COMBAT_SIGNIFICANT_FALL,
                    0,
                    "CombatTracker.computeMostSignificantFall");
            List<CombatEntry> entries = index < 0 ? List.of() : getCombatEntries();
            return index >= 0 && index < entries.size() ? entries.get((int) index) : null;
        }

        @Override
        public boolean isInCombat() {
            return NativeProps.prop(entity, SoulEntities.PROP_COMBAT_IN, "CombatTracker.isInCombat") != 0;
        }

        @Override
        public boolean isTakingDamage() {
            return NativeProps.prop(entity, SoulEntities.PROP_COMBAT_TAKING_DAMAGE, "CombatTracker.isTakingDamage")
                    != 0;
        }

        @Override
        public int getCombatDuration() {
            return (int) NativeProps.prop(entity, SoulEntities.PROP_COMBAT_DURATION, "CombatTracker.getCombatDuration");
        }

        @Override
        public int getLastDamageTime() {
            return (int) NativeProps.prop(
                    entity, SoulEntities.PROP_COMBAT_LAST_DAMAGE_TIME, "CombatTracker.getLastDamageTime");
        }

        @Override
        public Component getDeathMessage() {
            String json = NativeProps.actText(
                    entity, SoulEntities.ENTITY_ACTION_COMBAT_DEATH_MESSAGE, "CombatTracker.getDeathMessage");
            return json.isEmpty()
                    ? Component.empty()
                    : GsonComponentSerializer.gson().deserialize(json);
        }

        @Override
        public void resetCombatState() {
            NativeProps.act(
                    entity, SoulEntities.ENTITY_ACTION_COMBAT_RESET, 0, null, null, "CombatTracker.resetCombatState");
        }

        @Override
        public FallLocationType calculateFallLocationType() {
            return fall(NativeProps.actText(
                    entity,
                    SoulEntities.ENTITY_ACTION_COMBAT_FALL_LOCATION,
                    "CombatTracker.calculateFallLocationType"));
        }
    }
}

// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.JAVA_DOUBLE;
import static java.lang.foreign.ValueLayout.JAVA_INT;

import io.papermc.paper.datacomponent.DataComponentType;
import io.papermc.paper.datacomponent.DataComponentTypes;
import java.lang.foreign.MemorySegment;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Entity;
import org.openbukkit.abi.*;
import org.openbukkit.jvm.Native;

/** An entity of a world as a Bukkit {@link Entity}: a wrapper around its UUID. */
public abstract class VEntity extends VEntityCommon implements Entity, VEntityMore {
    protected VEntity(VWorld world, UUID uuid) {
        super(world, uuid);
    }

    volatile VWorldGaps.Unspawned.State draft;
    boolean inSpawnEvent;
    /** A plugin removed the entity in its spawn event: Paper leaves it out of the world. */
    boolean removedInSpawnEvent;

    /** CraftBukkit's type ({@code CraftPersistentDataContainer}): plugins built against it link to that descriptor. */
    @Override
    public org.bukkit.craftbukkit.persistence.CraftPersistentDataContainer getPersistentDataContainer() {
        var state = VWorldGaps.Unspawned.state(this);
        return state == null ? VEntityData.of(this) : state.data;
    }

    @Override
    public <T> T getDataOrDefault(DataComponentType.Valued<? extends T> type, T fallback) {
        T value = getData(type);
        return value == null ? fallback : value;
    }

    @Override
    public boolean hasData(DataComponentType type) {
        return type instanceof DataComponentType.Valued<?> valued && getData(valued) != null;
    }

    @Override
    @SuppressWarnings("unchecked")
    public <T> T getData(DataComponentType.Valued<T> type) {
        if (type == DataComponentTypes.CUSTOM_NAME) return (T) customName();
        if (type == DataComponentTypes.WOLF_VARIANT && this instanceof org.bukkit.entity.Wolf e)
            return (T) e.getVariant();
        if (type == DataComponentTypes.CHICKEN_VARIANT && this instanceof org.bukkit.entity.Chicken e)
            return (T) e.getVariant();
        if (type == DataComponentTypes.COW_VARIANT && this instanceof org.bukkit.entity.Cow e)
            return (T) e.getVariant();
        if (type == DataComponentTypes.PIG_VARIANT && this instanceof org.bukkit.entity.Pig e)
            return (T) e.getVariant();
        if (type == DataComponentTypes.FROG_VARIANT && this instanceof org.bukkit.entity.Frog e)
            return (T) e.getVariant();
        if (type == DataComponentTypes.AXOLOTL_VARIANT && this instanceof org.bukkit.entity.Axolotl e)
            return (T) e.getVariant();
        if (type == DataComponentTypes.PARROT_VARIANT && this instanceof org.bukkit.entity.Parrot e)
            return (T) e.getVariant();
        if (type == DataComponentTypes.ZOMBIE_NAUTILUS_VARIANT && this instanceof org.bukkit.entity.ZombieNautilus e)
            return (T) e.getVariant();
        if (type == DataComponentTypes.MOOSHROOM_VARIANT && this instanceof org.bukkit.entity.MushroomCow e)
            return (T) e.getVariant();
        if (type == DataComponentTypes.SALMON_SIZE && this instanceof org.bukkit.entity.Salmon e)
            return (T) e.getVariant();
        if (type == DataComponentTypes.HORSE_VARIANT && this instanceof org.bukkit.entity.Horse e)
            return (T) e.getColor();
        if (type == DataComponentTypes.LLAMA_VARIANT && this instanceof org.bukkit.entity.Llama e)
            return (T) e.getColor();
        if (type == DataComponentTypes.PAINTING_VARIANT && this instanceof org.bukkit.entity.Painting e)
            return (T) e.getArt();
        if (type == DataComponentTypes.RABBIT_VARIANT && this instanceof org.bukkit.entity.Rabbit e)
            return (T) e.getRabbitType();
        if (type == DataComponentTypes.FOX_VARIANT && this instanceof org.bukkit.entity.Fox e)
            return (T) e.getFoxType();
        if (type == DataComponentTypes.VILLAGER_VARIANT && this instanceof org.bukkit.entity.Villager e)
            return (T) e.getVillagerType();
        if (type == DataComponentTypes.VILLAGER_VARIANT && this instanceof org.bukkit.entity.ZombieVillager e)
            return (T) e.getVillagerType();
        if (type == DataComponentTypes.CAT_VARIANT && this instanceof org.bukkit.entity.Cat e)
            return (T) e.getCatType();
        if (type == DataComponentTypes.SHEEP_COLOR && this instanceof org.bukkit.entity.Sheep e)
            return (T) e.getColor();
        if (type == DataComponentTypes.SHULKER_COLOR && this instanceof org.bukkit.entity.Shulker e)
            return (T) e.getColor();
        if (type == DataComponentTypes.WOLF_COLLAR && this instanceof org.bukkit.entity.Wolf e)
            return (T) e.getCollarColor();
        if (type == DataComponentTypes.CAT_COLLAR && this instanceof org.bukkit.entity.Cat e)
            return (T) e.getCollarColor();
        if (type == DataComponentTypes.TROPICAL_FISH_PATTERN && this instanceof org.bukkit.entity.TropicalFish e)
            return (T) e.getPattern();
        if (type == DataComponentTypes.TROPICAL_FISH_PATTERN_COLOR && this instanceof org.bukkit.entity.TropicalFish e)
            return (T) e.getPatternColor();
        if (type == DataComponentTypes.TROPICAL_FISH_BASE_COLOR && this instanceof org.bukkit.entity.TropicalFish e)
            return (T) e.getBodyColor();
        if (type == DataComponentTypes.WOLF_SOUND_VARIANT && this instanceof org.bukkit.entity.Wolf e)
            return (T) e.getSoundVariant();
        if (type == DataComponentTypes.CAT_SOUND_VARIANT && this instanceof org.bukkit.entity.Cat e)
            return (T) e.getSoundVariant();
        if (type == DataComponentTypes.CHICKEN_SOUND_VARIANT && this instanceof org.bukkit.entity.Chicken e)
            return (T) e.getSoundVariant();
        if (type == DataComponentTypes.COW_SOUND_VARIANT && this instanceof org.bukkit.entity.Cow e)
            return (T) e.getSoundVariant();
        if (type == DataComponentTypes.PIG_SOUND_VARIANT && this instanceof org.bukkit.entity.Pig e)
            return (T) e.getSoundVariant();
        return null;
    }

    // ----- What LivingEntity asks often (plain public methods, see VEntityBase)

    public double getMaxHealth() {
        return prop(SoulEntities.prop.MAX_HEALTH, 20);
    }

    /** As Paper: between 0 and the maximum health. */
    public void setHealth(double health) {
        if (health < 0 || health > getMaxHealth() || Double.isNaN(health)) {
            throw new IllegalArgumentException("Health value (" + health + ") must be between 0 and " + getMaxHealth());
        }
        setProp(SoulEntities.prop.HEALTH, health, "Damageable.setHealth");
    }

    /** The base of the {@code max_health} attribute; the health is capped to it. */
    @SuppressWarnings("removal")
    public void setMaxHealth(double health) {
        if (health <= 0) {
            throw new IllegalArgumentException("Max health amount (" + health + ") must be greater than 0");
        }
        setAttributeBase(org.bukkit.attribute.Attribute.MAX_HEALTH, health);
        if (getHealth() > health) {
            setProp(SoulEntities.prop.HEALTH, health, "Damageable.setMaxHealth");
        }
    }

    /** As Paper: the maximum health back to the {@code max_health} attribute's own default. */
    public void resetMaxHealth() {
        setMaxHealth(VEntityCore.attributeDefault(org.bukkit.attribute.Attribute.MAX_HEALTH));
    }

    public double getAbsorptionAmount() {
        return prop(SoulEntities.prop.ABSORPTION, 0);
    }

    public void setAbsorptionAmount(double amount) {
        if (amount < 0 || !Double.isFinite(amount)) {
            throw new IllegalArgumentException("amount < 0 or non-finite");
        }
        setProp(SoulEntities.prop.ABSORPTION, amount, "LivingEntity.setAbsorptionAmount");
    }

    public int getRemainingAir() {
        return (int) prop(SoulEntities.prop.AIR, 300);
    }

    public void setRemainingAir(int ticks) {
        setProp(SoulEntities.prop.AIR, ticks, "LivingEntity.setRemainingAir");
    }

    /** Only mobs have an AI (not players or armor stands), as on Paper. */
    public boolean hasAI() {
        return this instanceof org.bukkit.entity.Mob && prop(SoulEntities.prop.NO_AI, 0) == 0;
    }

    public void setAI(boolean ai) {
        if (!(this instanceof org.bukkit.entity.Mob)) {
            return;
        }
        setProp(SoulEntities.prop.NO_AI, ai ? 0 : 1, "LivingEntity.setAI");
    }

    /** Leashed: Vanilla saves the holder ({@code leash}: an UUID or a knot's position). */
    public boolean isLeashed() {
        return nbt().get("leash") != null;
    }

    /** As Paper: the old lead comes off without an item, then {@code setLeashedTo(holder, true)}; null only takes it off. */
    public boolean setLeashHolder(org.bukkit.entity.Entity holder) {
        return leash(this, holder);
    }

    /** {@code soulshale.entities} 1.6 {@code LEASH}: false for an entity that takes no lead or a dead holder. */
    static boolean leash(org.bukkit.entity.Entity e, org.bukkit.entity.Entity holder) {
        if (e instanceof VEntity v && v.removedData != null) {
            // Paper's removed mob takes a lead like a live one (no wither)
            if (!(e instanceof org.bukkit.entity.Mob) || e instanceof org.bukkit.entity.Wither) {
                return false;
            }
            return editRemoved(e, d -> {
                if (holder == null) {
                    d.remove("leash");
                } else {
                    d.put(
                            "leash",
                            new java.util.LinkedHashMap<>(
                                    java.util.Map.of("UUID", VEntityKinds.uuidNbt(holder.getUniqueId()))));
                }
            });
        }
        if (holder != null && (holder.isDead() || !holder.getWorld().equals(e.getWorld()))) {
            return false;
        }
        MemorySegment out = org.openbukkit.jvm.Native.scratch().alloc(SoulCore.Value.SIZE);
        int status = VEntityActions.act(
                e, SoulEntities.entity_action.LEASH, 0, holder == null ? null : holder.getUniqueId(), null, out);
        if (status == SoulCore.status.INVALID_ARGUMENT) {
            return false;
        }
        Ctx.check(status, "setLeashHolder");
        return out.get(java.lang.foreign.ValueLayout.JAVA_LONG, SoulCore.Value.i) != 0;
    }

    /** The holder of the leash: the entity of the saved UUID or the knot at the saved position (null until it is loaded). */
    public org.bukkit.entity.Entity getLeashHolder() {
        Object leash = nbt().get("leash");
        if (leash == null) {
            throw answer("Entity not leashed");
        }
        if (leash instanceof java.util.Map<?, ?> m) {
            UUID holder = uuidOf(m.get("UUID"));
            return holder == null ? null : org.bukkit.Bukkit.getEntity(holder);
        }
        if (leash instanceof int[] a && a.length == 3) {
            var box = new org.bukkit.util.BoundingBox(a[0], a[1], a[2], a[0] + 1, a[1] + 1, a[2] + 1);
            return world.getNearbyEntities(box, e -> e.getType() == org.bukkit.entity.EntityType.LEASH_KNOT).stream()
                    .findFirst()
                    .orElse(null);
        }
        return null;
    }

    /** The {@code MobCategory} of the entity's type. */
    public org.bukkit.entity.SpawnCategory getSpawnCategory() {
        return VEntityCore.spawnCategory(getType());
    }

    public boolean addPotionEffect(org.bukkit.potion.PotionEffect effect) {
        int key = Api.key(effect.getType().getKey().toString());
        if (key == 0) {
            return false;
        }
        if (Ctx.asyncTask()) return onOwner(() -> addPotionEffect(effect));
        org.bukkit.potion.PotionEffect before = getPotionEffect(effect.getType());
        if (!ApiEvents.potionAdded(this, before, effect)) {
            return false;
        }
        before = getPotionEffect(effect.getType());
        int flags = (effect.isAmbient() ? SoulEntities.effect_flag.AMBIENT : 0)
                | (effect.hasParticles() ? 0 : SoulEntities.effect_flag.HIDE_PARTICLES)
                | (effect.hasIcon() ? 0 : SoulEntities.effect_flag.HIDE_ICON);
        int duration = effect.isInfinite() ? -1 : effect.getDuration();
        int amplifier = effect.getAmplifier();
        java.util.function.IntSupplier add = () -> {
            var s = Native.scratch();
            MemorySegment spec = s.alloc(SoulEntities.EffectSpec.SIZE);
            spec.fill((byte) 0);
            spec.set(JAVA_INT, SoulEntities.EffectSpec.size, (int) SoulEntities.EffectSpec.SIZE);
            spec.set(JAVA_INT, SoulEntities.EffectSpec.effect, key);
            spec.set(JAVA_INT, SoulEntities.EffectSpec.duration_ticks, duration);
            spec.set(JAVA_INT, SoulEntities.EffectSpec.amplifier, amplifier);
            spec.set(JAVA_INT, SoulEntities.EffectSpec.flags, flags);
            return SoulEntities.add_effect(Ctx.current(), s.uuid(uuid), spec);
        };
        int status = add.getAsInt();
        if (status == SoulCore.status.WRONG_OWNER && Events.depth > 0 && getWorld() instanceof VWorld w) {
            Layer.server.scheduler.onWorld(w.id, () -> {
                if (isValid()) {
                    addPotionEffect(effect);
                }
            });
            return true;
        }
        if (status != SoulCore.status.OK) {
            return false;
        }
        org.bukkit.potion.PotionEffect after = getPotionEffect(effect.getType());
        return after != null && !after.equals(before);
    }

    public boolean addPotionEffects(java.util.Collection<org.bukkit.potion.PotionEffect> effects) {
        boolean all = true;
        for (org.bukkit.potion.PotionEffect e : effects) {
            all &= addPotionEffect(e);
        }
        return all;
    }

    public void removePotionEffect(org.bukkit.potion.PotionEffectType type) {
        if (Ctx.asyncTask()) {
            onOwner(() -> {
                removePotionEffect(type);
                return null;
            });
            return;
        }
        int key = Api.key(type.getKey().toString());
        if (key == 0 || !ApiEvents.potionRemoved(this, getPotionEffect(type))) {
            return;
        }
        java.util.function.IntSupplier remove =
                () -> SoulEntities.remove_effect(Ctx.current(), Native.scratch().uuid(uuid), key);
        int status = remove.getAsInt();
        if (status == SoulCore.status.WRONG_OWNER && Events.depth > 0 && getWorld() instanceof VWorld w) {
            Layer.server.scheduler.onWorld(w.id, () -> {
                if (isValid()) {
                    remove.getAsInt();
                }
            });
            return;
        }
        Ctx.check(status, "LivingEntity.removePotionEffect");
    }

    public boolean clearActivePotionEffects() {
        if (Ctx.asyncTask()) return onOwner(this::clearActivePotionEffects);
        java.util.Collection<org.bukkit.potion.PotionEffect> active = getActivePotionEffects();
        if (active.isEmpty()) {
            return false;
        }
        List<org.bukkit.potion.PotionEffect> cleared = ApiEvents.potionsCleared(this, active);
        boolean changed = false;
        for (org.bukkit.potion.PotionEffect e : cleared) {
            int key = Api.key(e.getType().getKey().toString());
            if (key == 0 || !e.equals(getPotionEffect(e.getType()))) continue;
            int status =
                    SoulEntities.remove_effect(Ctx.current(), Native.scratch().uuid(uuid), key);
            changed |= status == SoulCore.status.OK && getPotionEffect(e.getType()) == null;
        }
        return changed;
    }

    public java.util.Collection<org.bukkit.potion.PotionEffect> getActivePotionEffects() {
        return effects(nbt().get("active_effects"));
    }

    /** The {@code MobEffectInstance} list {@code effects} (NBT) as Bukkit effects. */
    private static List<org.bukkit.potion.PotionEffect> effects(Object effects) {
        List<org.bukkit.potion.PotionEffect> out = new ArrayList<>();
        if (effects instanceof List<?> list) {
            for (Object o : list) {
                if (o instanceof java.util.Map<?, ?> m) {
                    NamespacedKey key = NamespacedKey.fromString(String.valueOf(m.get("id")));
                    org.bukkit.potion.PotionEffectType type = key == null ? null : org.bukkit.Registry.EFFECT.get(key);
                    if (type == null) {
                        continue;
                    }
                    int duration = (int) number(m.get("duration"));
                    out.add(new org.bukkit.potion.PotionEffect(
                            type,
                            duration,
                            (int) number(m.get("amplifier")),
                            flag(m.get("ambient"), false),
                            flag(m.get("show_particles"), true),
                            flag(m.get("show_icon"), true)));
                }
            }
        }
        return out;
    }

    private static boolean flag(Object o, boolean fallback) {
        if (o instanceof Boolean b) {
            return b;
        }
        return o instanceof Number n ? n.intValue() != 0 : fallback;
    }

    public org.bukkit.potion.PotionEffect getPotionEffect(org.bukkit.potion.PotionEffectType type) {
        for (org.bukkit.potion.PotionEffect e : getActivePotionEffects()) {
            if (e.getType().equals(type)) {
                return e;
            }
        }
        return null;
    }

    public boolean hasPotionEffect(org.bukkit.potion.PotionEffectType type) {
        if (type == null) {
            throw new IllegalArgumentException("PotionEffectType cannot be null");
        }
        return getPotionEffect(type) != null;
    }

    // ----- Potion contents of tipped arrows (Arrow: those of the item it was shot as) and area
    // effect clouds (AreaEffectCloud)

    /** The entity's potion contents (a potion id or a compound), {@code null} when it has none. */
    private Object potionContents() {
        java.util.Map<String, Object> nbt = VEntityKinds.nbt(this);
        if (nbt.get("item") instanceof java.util.Map<?, ?> item
                && item.get("components") instanceof java.util.Map<?, ?> components) {
            return components.get("minecraft:potion_contents");
        }
        return nbt.get("potion_contents");
    }

    public org.bukkit.potion.PotionType getBasePotionType() {
        Object contents = potionContents();
        Object id = contents instanceof java.util.Map<?, ?> m ? m.get("potion") : contents;
        NamespacedKey key = id instanceof String text ? NamespacedKey.fromString(text) : null;
        if (key != null) {
            for (org.bukkit.potion.PotionType type : org.bukkit.potion.PotionType.values()) {
                if (key.equals(type.getKey())) {
                    return type;
                }
            }
        }
        return null;
    }

    public List<org.bukkit.potion.PotionEffect> getCustomEffects() {
        return potionContents() instanceof java.util.Map<?, ?> m ? effects(m.get("custom_effects")) : List.of();
    }

    /**
     * {@code PotionContents.getColor}: the custom color, else the effects' colors (of the base
     * potion, then the custom effects) mixed by level, of the visible ones; the water bottle's
     * color without any.
     */
    public org.bukkit.Color potionColor() {
        if (potionContents() instanceof java.util.Map<?, ?> m && m.get("custom_color") instanceof Number c) {
            return org.bukkit.Color.fromARGB(c.intValue());
        }
        List<org.bukkit.potion.PotionEffect> all = new java.util.ArrayList<>();
        org.bukkit.potion.PotionType base = getBasePotionType();
        if (base != null) {
            all.addAll(base.getPotionEffects());
        }
        all.addAll(getCustomEffects());
        long r = 0;
        long g = 0;
        long b = 0;
        long total = 0;
        for (org.bukkit.potion.PotionEffect e : all) {
            if (e.hasParticles()) {
                org.bukkit.Color c = e.getType().getColor();
                int w = e.getAmplifier() + 1;
                r += (long) w * c.getRed();
                g += (long) w * c.getGreen();
                b += (long) w * c.getBlue();
                total += w;
            }
        }
        return total == 0
                ? org.bukkit.Color.fromRGB(0x385DC6)
                : org.bukkit.Color.fromRGB((int) (r / total), (int) (g / total), (int) (b / total));
    }

    public boolean hasCustomEffects() {
        return !getCustomEffects().isEmpty();
    }

    public boolean hasCustomEffect(org.bukkit.potion.PotionEffectType type) {
        for (org.bukkit.potion.PotionEffect e : getCustomEffects()) {
            if (e.getType().equals(type)) {
                return true;
            }
        }
        return false;
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof VEntity e && e.uuid.equals(uuid);
    }

    @Override
    public int hashCode() {
        return uuid.hashCode();
    }

    @Override
    public String toString() {
        return getClass().getSuperclass().getSimpleName() + "{uuid=" + uuid + "}";
    }

    // ----- Attributes of living entities (Attributable)

    /** An attribute of the entity, null when the entity has none. */
    public org.bukkit.attribute.AttributeInstance getAttribute(org.bukkit.attribute.Attribute attribute) {
        if (attribute == null) {
            throw new IllegalArgumentException("attribute cannot be null");
        }
        return attribute(attribute, true);
    }

    /** {@link #getAttribute} for the layer's own reads (Paper's {@code getAttributeValue}): no instance is made. */
    static org.bukkit.attribute.AttributeInstance attributeQuiet(
            org.bukkit.entity.Entity entity, org.bukkit.attribute.Attribute attribute) {
        return entity instanceof VEntity v
                ? v.attribute(attribute, false)
                : entity instanceof org.bukkit.attribute.Attributable a ? a.getAttribute(attribute) : null;
    }

    private org.bukkit.attribute.AttributeInstance attribute(org.bukkit.attribute.Attribute attribute, boolean touch) {
        if (attribute == null) {
            throw new IllegalArgumentException("attribute cannot be null");
        }
        if (Ctx.asyncTask()) {
            // asked from an async task (BetterHud's HUD updates): the entity's owner answers
            return onOwner(() -> attribute(attribute, touch));
        }
        int key = Api.key(attribute.getKey().toString());
        var s = Native.scratch();
        MemorySegment out = s.alloc(SoulEntities.AttributeValue.SIZE);
        if (key == 0) return null;
        checkSession();
        var state = draft;
        if (state != null && state.handle() == 0) {
            return this instanceof org.bukkit.entity.LivingEntity ? VAttribute.create(this, attribute) : null;
        }
        int status = readAttribute(key, out);
        if (status == SoulCore.status.INVALID_ARGUMENT) return null;
        Ctx.check(status, "Attributable.getAttribute");
        if (touch && draft == null && !inSpawnEvent) {
            touchAttribute(key);
        }
        return VAttribute.create(this, attribute);
    }

    private int readAttribute(int key, MemorySegment out) {
        var state = draft;
        return state != null && state.handle() != 0
                ? SoulEntities.prepared_attribute(Native.plugin, state.prepared, key, out)
                : SoulEntities.attribute(Ctx.current(), Native.scratchKept().uuid(uuid), key, out);
    }

    /** The attributes whose instance {@link #touchAttribute} made, null before the first. */
    private java.util.Set<Integer> touchedAttributes;

    /**
     * Paper's {@code getAttribute} creates the entity's attribute instance ({@code AttributeMap.getInstance}), which
     * its save lists from then on: once per attribute, again later when the server cannot write now.
     */
    private void touchAttribute(int key) {
        java.util.Set<Integer> touched = touchedAttributes;
        if (touched != null && touched.contains(key)) {
            return;
        }
        int status;
        try {
            status =
                    SoulEntities.touch_attribute(Ctx.current(), Native.scratch().uuid(uuid), key);
        } catch (UnsupportedOperationException e) {
            status = SoulCore.status.OK; // an older server keeps no instances: nothing to make
        }
        if (status == SoulCore.status.WRONG_OWNER) {
            // A read-only event supplied the live attribute. Retry instance creation on the next access.
            return;
        }
        Ctx.check(status, "Attributable.getAttribute");
        if (touched == null) {
            touched = java.util.concurrent.ConcurrentHashMap.newKeySet();
            touchedAttributes = touched;
        }
        touched.add(key);
    }

    /** The base and value of an attribute ({@link VAttribute}). */
    double[] attribute(org.bukkit.attribute.Attribute attribute) {
        if (Ctx.asyncTask()) {
            return onOwner(() -> attribute(attribute));
        }
        var state = draft;
        if (state != null && state.handle() == 0) {
            Double deferred = state.deferredAttributes.get(attribute);
            double base = deferred != null ? deferred : VEntityCore.attributeDefault(attribute);
            return new double[] {base, base};
        }
        int key = EntityApi.key(attribute.getKey().toString(), "AttributeInstance.getValue");
        var s = Native.scratch();
        MemorySegment out = s.alloc(SoulEntities.AttributeValue.SIZE);
        Ctx.check(readAttribute(key, out), "AttributeInstance.getValue");
        return new double[] {
            out.get(JAVA_DOUBLE, SoulEntities.AttributeValue.base),
            out.get(JAVA_DOUBLE, SoulEntities.AttributeValue.value)
        };
    }

    void setAttributeBase(org.bukkit.attribute.Attribute attribute, double value) {
        int key = EntityApi.key(attribute.getKey().toString(), "AttributeInstance.setBaseValue");
        var state = draft;
        if (state != null) {
            if (state.handle() != 0) {
                Ctx.check(
                        SoulEntities.set_prepared_base(Native.plugin, state.prepared, key, value),
                        "AttributeInstance.setBaseValue");
            } else {
                state.deferredAttributes.put(attribute, value);
            }
            return;
        }
        write(
                () -> SoulEntities.set_attribute_base(
                        Ctx.current(), Native.scratch().uuid(uuid), key, value),
                "AttributeInstance.setBaseValue");
    }

    /** An attribute modifier as the server reports it: id, amount and {@code attribute_op}. */
    record Modifier(String id, double amount, int operation) {}

    /** The modifiers of an attribute: its own, then for a player those of its equipment. */
    List<Modifier> attributeModifiers(org.bukkit.attribute.Attribute attribute) {
        if (Ctx.asyncTask()) {
            return onOwner(() -> attributeModifiers(attribute));
        }
        int key = EntityApi.key(attribute.getKey().toString(), "AttributeInstance.getModifiers");
        var s = Native.scratch();
        List<Modifier> out = new ArrayList<>();
        Ctx.check(
                Native.forEach(
                        sink -> SoulEntities.modifiers(Ctx.current(), s.uuid(uuid), key, sink),
                        m -> out.add(new Modifier(
                                Native.string(m.asSlice(SoulEntities.AttributeModifier.id, SoulCore.Str.SIZE)),
                                m.get(JAVA_DOUBLE, SoulEntities.AttributeModifier.amount),
                                m.get(JAVA_INT, SoulEntities.AttributeModifier.operation)))),
                "AttributeInstance.getModifiers");
        return out;
    }

    void attributeModifier(
            org.bukkit.attribute.Attribute attribute,
            org.bukkit.NamespacedKey id,
            double amount,
            int operation,
            boolean add) {
        String what = add ? "AttributeInstance.addModifier" : "AttributeInstance.removeModifier";
        int key = EntityApi.key(attribute.getKey().toString(), what);
        String name = id.toString();
        write(
                () -> {
                    var s = Native.scratch();
                    if (!add) {
                        int status = SoulEntities.remove_modifier(Ctx.current(), s.uuid(uuid), key, s.str(name));
                        if (status == SoulCore.status.NOT_FOUND) {
                            requirePresent();
                            return SoulCore.status.OK;
                        }
                        return status;
                    }
                    MemorySegment modifier = s.alloc(SoulEntities.AttributeModifier.SIZE);
                    modifier.fill((byte) 0);
                    modifier.asSlice(SoulEntities.AttributeModifier.id, SoulCore.Str.SIZE)
                            .copyFrom(s.str(name));
                    modifier.set(JAVA_DOUBLE, SoulEntities.AttributeModifier.amount, amount);
                    modifier.set(JAVA_INT, SoulEntities.AttributeModifier.operation, operation);
                    return SoulEntities.add_modifier(Ctx.current(), s.uuid(uuid), key, modifier);
                },
                what);
    }

    // ----- Target of mobs (Mob.getTarget/setTarget: ai.target/ai.set_target)

    public org.bukkit.entity.LivingEntity getTarget() {
        if (Ctx.asyncTask()) return onOwner(this::getTarget);
        var s = Native.scratch();
        MemorySegment out = s.alloc(SoulCore.Uuid.SIZE);
        int status = SoulAi.target(Ctx.current(), s.uuid(uuid), out);
        if (status == SoulCore.status.NOT_FOUND) {
            requirePresent();
            return null;
        }
        Ctx.check(status, "Mob.getTarget");
        if (WorldEvents.entity(world, Native.uuid(out), null) instanceof org.bukkit.entity.LivingEntity l) return l;
        throw new IllegalStateException("Mob target unavailable");
    }

    public void setTarget(org.bukkit.entity.LivingEntity target) {
        UUID to = target == null ? new UUID(0, 0) : target.getUniqueId();
        write(
                () -> {
                    var s = Native.scratch();
                    return SoulAi.set_target(Ctx.current(), s.uuid(uuid), s.uuid(to));
                },
                "Mob.setTarget");
    }

    // ----- Size of slimes and magma cubes (AbstractCubeMob: NBT Size is the size minus one) and
    // phantoms (NBT size)

    public int getSize() {
        java.util.Map<String, Object> nbt = nbt();
        if (nbt.get("Size") instanceof Number n) {
            return n.intValue() + 1;
        }
        return nbt.get("size") instanceof Number n ? n.intValue() : 1;
    }

    public void setSize(int size) {
        String snbt = nbt().containsKey("size")
                ? "{size:" + Math.max(0, Math.min(64, size)) + "}"
                : "{Size:" + Math.max(0, Math.min(126, size - 1)) + "}";
        mergeNbt(snbt);
    }

    // ----- Options of living entities

    /** The equipment of a living entity (players override it with their inventory). */
    public org.bukkit.inventory.EntityEquipment getEquipment() {
        return VEquipment.of(this);
    }

    // ----- The item use of living entities (startUsingItem, stopUsingItem, completeUsingItem)

    /** The hand ({@code SoulCore.hand}) whose item this entity uses, -1 while it uses none. */
    private int itemUseHand() {
        return (int) prop(SoulEntities.prop.ITEM_USE_HAND, -1);
    }

    public boolean hasActiveItem() {
        return itemUseHand() >= 0;
    }

    public boolean isHandRaised() {
        return hasActiveItem();
    }

    public org.bukkit.inventory.EquipmentSlot getActiveItemHand() {
        // Vanilla's getUsedItemHand: the main hand unless the off hand is in use.
        return itemUseHand() == SoulCore.hand.OFF
                ? org.bukkit.inventory.EquipmentSlot.OFF_HAND
                : org.bukkit.inventory.EquipmentSlot.HAND;
    }

    public org.bukkit.inventory.EquipmentSlot getHandRaised() {
        return getActiveItemHand();
    }

    public org.bukkit.inventory.ItemStack getActiveItem() {
        int hand = itemUseHand();
        if (hand < 0) {
            return org.bukkit.inventory.ItemStack.empty();
        }
        var equipment = getEquipment();
        return hand == SoulCore.hand.OFF ? equipment.getItemInOffHand() : equipment.getItemInMainHand();
    }

    public org.bukkit.inventory.ItemStack getItemInUse() {
        var item = getActiveItem();
        return item.isEmpty() ? null : item;
    }

    public int getActiveItemRemainingTime() {
        if (!hasActiveItem()) {
            // Paper's field keeps what a plugin set while nothing is in use
            return (int) kept(KEPT_ITEM_USE_TICKS, 0);
        }
        return (int) prop(SoulEntities.prop.ITEM_USE_REMAINING, 0);
    }

    /** A kept value that is no server property: the item use ticks a plugin set while nothing was in use. */
    static final int KEPT_ITEM_USE_TICKS = -4;

    public void setActiveItemRemainingTime(int ticks) {
        if (ticks < 0) {
            throw new IllegalArgumentException("ticks must be >= 0");
        }
        if (ticks > 0 && !hasActiveItem()) {
            // as Paper: no more ticks than the active item's use duration, which is 0 without one
            throw new IllegalArgumentException("ticks must be <= the use duration of the active item");
        }
        setItemInUseTicks(ticks);
    }

    public int getItemInUseTicks() {
        return getActiveItemRemainingTime();
    }

    public void setItemInUseTicks(int ticks) {
        if (!hasActiveItem()) {
            keep(KEPT_ITEM_USE_TICKS, ticks);
            return;
        }
        setProp(SoulEntities.prop.ITEM_USE_REMAINING, ticks, "LivingEntity.setActiveItemRemainingTime");
    }

    public void startUsingItem(org.bukkit.inventory.EquipmentSlot hand) {
        int code = switch (hand) {
            case HAND -> SoulCore.hand.MAIN;
            case OFF_HAND -> SoulCore.hand.OFF;
            default -> throw new IllegalArgumentException(hand + " is not a hand");
        };
        // Vanilla sets the remaining ticks anew (and stopUsingItem to 0): a kept value is gone
        keep(KEPT_ITEM_USE_TICKS, 0);
        setProp(SoulEntities.prop.ITEM_USE_START, code, "LivingEntity.startUsingItem");
    }

    /** Vanilla's {@code stopUsingItem}: the use stops without the item's effect. */
    public void clearActiveItem() {
        keep(KEPT_ITEM_USE_TICKS, 0);
        setProp(SoulEntities.prop.ITEM_USE_END, SoulEntities.item_use_end.STOP, "LivingEntity.clearActiveItem");
    }

    /** Vanilla's {@code completeUsingItem}: the use finishes now (food is eaten). */
    public void completeUsingActiveItem() {
        setProp(
                SoulEntities.prop.ITEM_USE_END,
                SoulEntities.item_use_end.COMPLETE,
                "LivingEntity.completeUsingActiveItem");
    }

    /** Vanilla's {@code persistenceRequired}: the mob never despawns. */
    public boolean isPersistenceRequired() {
        return prop(SoulEntities.prop.PERSISTENT, 0) != 0;
    }

    public void setPersistenceRequired(boolean required) {
        setProp(SoulEntities.prop.PERSISTENT, required ? 1 : 0, "Mob.setPersistenceRequired");
    }

    /** A mob picks up items (NBT CanPickUpLoot). */
    public boolean getCanPickupItems() {
        if (!(this instanceof org.bukkit.entity.Mob)) {
            return kept(KEPT_PICKUP, this instanceof org.bukkit.entity.HumanEntity ? 1 : 0) != 0;
        }
        Object v = nbt().get("CanPickUpLoot");
        return Boolean.TRUE.equals(v) || number(v) != 0;
    }

    public void setCanPickupItems(boolean pickup) {
        if (!(this instanceof org.bukkit.entity.Mob)) {
            keep(KEPT_PICKUP, pickup ? 1 : 0);
            return;
        }
        mergeNbt("{CanPickUpLoot:" + pickup + "}");
    }

    /** The ticks of invulnerability a full hit gives (Vanilla's 20, ABI 1.1). */
    public int getMaximumNoDamageTicks() {
        return (int) prop(SoulEntities.prop.MAX_NO_DAMAGE_TICKS, 20);
    }

    public void setMaximumNoDamageTicks(int ticks) {
        setProp(SoulEntities.prop.MAX_NO_DAMAGE_TICKS, ticks, "LivingEntity.setMaximumNoDamageTicks");
    }

    /** Whether players see the entity unless a plugin shows or hides it for one (ABI 1.1). */
    @Override
    public boolean isVisibleByDefault() {
        if (this instanceof VPlayer player) {
            Boolean visible = Commands.visibleByDefault(player);
            if (visible != null) return visible;
            if (removedData == null && SoulPlayers.hostMinor() >= 19) return playerVisibleByDefault(player);
        }
        return prop(SoulEntities.prop.VISIBLE_BY_DEFAULT, 1) != 0;
    }

    /**
     * A player's default visibility, readable from any thread as on Paper: its world's entity flag
     * where this callback owns that world, else the online list's copy, which the server sets
     * together with the flag (a plugin message handled in another world's tick, async tasks,
     * packet listeners).
     */
    private boolean playerVisibleByDefault(VPlayer player) {
        checkSession();
        if (Ctx.mine()) {
            int[] status = new int[1];
            double value = Api.prop(uuid, SoulEntities.prop.VISIBLE_BY_DEFAULT, status);
            if (status[0] != SoulCore.status.WRONG_OWNER) {
                Ctx.check(status[0], "Entity property " + SoulEntities.prop.VISIBLE_BY_DEFAULT);
                return value != 0;
            }
        }
        List<UUID> hidden = Native.uuids(out -> SoulPlayers.hidden_by_default(Native.plugin, out));
        if (hidden == null) {
            throw new IllegalStateException("Player visibility is unavailable");
        }
        // The list holds online players only: one that left meanwhile has no current value.
        checkSession();
        return !hidden.contains(uuid);
    }

    @Override
    public void setVisibleByDefault(boolean visible) {
        if (!visible && isVisibleByDefault()) {
            ApiEvents.hiddenByDefault(this);
        }
        setProp(SoulEntities.prop.VISIBLE_BY_DEFAULT, visible ? 1 : 0, "Entity.setVisibleByDefault");
    }

    // ----- Creepers (NBT powered, Fuse, ExplosionRadius, ignited)

    public boolean isPowered() {
        return Boolean.TRUE.equals(nbt().get("powered")) || number(nbt().get("powered")) != 0;
    }

    public void setPowered(boolean powered) {
        mergeNbt("{powered:" + powered + "}");
    }

    public int getMaxFuseTicks() {
        return (int) number(nbt().get("Fuse"));
    }

    public void setMaxFuseTicks(int ticks) {
        if (ticks < 0) {
            throw new IllegalArgumentException("ticks < 0");
        }
        mergeNbt("{Fuse:" + ticks + "s}");
    }

    public int getExplosionRadius() {
        return (int) number(nbt().get("ExplosionRadius"));
    }

    public void setExplosionRadius(int radius) {
        if (radius < 0) {
            throw new IllegalArgumentException("radius < 0");
        }
        mergeNbt("{ExplosionRadius:" + radius + "b}");
    }

    private Entity detachedIgniter;

    public boolean isIgnited() {
        Object value = VEntityKinds.nbt(this).get("ignited");
        return Boolean.TRUE.equals(value) || number(value) != 0;
    }

    public void setIgnited(boolean ignited) {
        ignition(ignited, null);
    }

    private void ignition(boolean ignited, Entity source) {
        if (removedData != null || VEntityKinds.detached(this) != null) {
            VEntityKinds.merge(this, java.util.Map.of("ignited", ignited));
            detachedIgniter = source;
        } else if (VEntityKinds.fieldOperations()) {
            UUID id = source == null ? null : source.getUniqueId();
            write(() -> setIgnition(ignited, id), "Creeper ignition");
        } else if (source == null) {
            mergeNbt("{ignited:" + ignited + "}");
        } else {
            throw new UnsupportedOperationException("Creeper ignition source requires entities 1.18");
        }
    }

    private int setIgnition(boolean ignited, UUID source) {
        var s = Native.scratch();
        return SoulEntities.set(
                Ctx.current(),
                s.uuid(getUniqueId()),
                SoulEntities.prop.CREEPER_IGNITER,
                ignited ? NativeProps.uuid(source) : NativeProps.flag(false));
    }

    public void ignite() {
        setIgnited(true);
    }

    public void ignite(Entity igniter) {
        ignition(true, igniter);
    }

    public Entity getIgniter() {
        if (removedData != null || VEntityKinds.detached(this) != null) return detachedIgniter;
        if (!VEntityKinds.fieldOperations()) return null;
        var id = NativeProps.uuidOf(VEntityGameActs.value(this, SoulEntities.prop.CREEPER_IGNITER, "Creeper igniter"));
        return id == null ? null : org.bukkit.Bukkit.getEntity(id);
    }

    // ----- Firework rockets (NBT Life, LifeTime, FireworksItem, ShotAtAngle)

    @SuppressWarnings("unchecked")
    public org.bukkit.inventory.meta.FireworkMeta getFireworkMeta() {
        Object item = nbt().get("FireworksItem");
        VItemStack stack =
                item instanceof java.util.Map<?, ?> m ? VItemStack.fromSnbt(Snbt.write(m)) : VItemStack.empty();
        if (stack.getType() != org.bukkit.Material.FIREWORK_ROCKET) {
            stack = VItemStack.of(org.bukkit.Material.FIREWORK_ROCKET, 1);
        }
        return (org.bukkit.inventory.meta.FireworkMeta) stack.getItemMeta();
    }

    /** As Paper: the rocket's item, and its flight time from the meta's power (Vanilla's formula). */
    public void setFireworkMeta(org.bukkit.inventory.meta.FireworkMeta meta) {
        VItemStack stack = VItemStack.of(org.bukkit.Material.FIREWORK_ROCKET, 1);
        stack.setItemMeta(meta);
        java.util.concurrent.ThreadLocalRandom r = java.util.concurrent.ThreadLocalRandom.current();
        int lifetime = 10 * (1 + (meta == null ? 0 : meta.getPower())) + r.nextInt(6) + r.nextInt(7);
        mergeNbt("{FireworksItem:" + stack.toSnbt() + ",LifeTime:" + lifetime + "}");
    }

    public void detonate() {
        mergeNbt("{Life:" + (int) number(nbt().get("LifeTime")) + "}");
    }

    public boolean isDetonated() {
        java.util.Map<String, Object> nbt = nbt();
        return number(nbt.get("Life")) > number(nbt.get("LifeTime"));
    }

    public int getTicksFlown() {
        return (int) number(nbt().get("Life"));
    }

    public void setTicksFlown(int ticks) {
        mergeNbt("{Life:" + ticks + "}");
    }

    public int getTicksToDetonate() {
        return (int) number(nbt().get("LifeTime"));
    }

    public void setTicksToDetonate(int ticks) {
        mergeNbt("{LifeTime:" + ticks + "}");
    }

    public boolean setLife(int ticks) {
        if (Ctx.asyncTask()) return onOwner(() -> setLife(ticks));
        if (ticks < 0 || !isValid() || isDetonated()) return false;
        setTicksFlown(ticks);
        return getTicksFlown() == ticks;
    }

    public boolean setMaxLife(int ticks) {
        if (Ctx.asyncTask()) return onOwner(() -> setMaxLife(ticks));
        if (ticks < 0 || !isValid() || isDetonated()) return false;
        setTicksToDetonate(ticks);
        return getTicksToDetonate() == ticks;
    }

    public boolean isShotAtAngle() {
        return Boolean.TRUE.equals(nbt().get("ShotAtAngle")) || number(nbt().get("ShotAtAngle")) != 0;
    }

    public void setShotAtAngle(boolean angle) {
        mergeNbt("{ShotAtAngle:" + angle + "}");
    }

    private io.papermc.paper.threadedregions.scheduler.EntityScheduler scheduler;

    @Override
    public io.papermc.paper.threadedregions.scheduler.EntityScheduler getScheduler() {
        if (scheduler == null) {
            scheduler = VFolia.entity(this);
        }
        return scheduler;
    }

    private static final Entity.Spigot SPIGOT = new Entity.Spigot();

    @Override
    public Entity.Spigot spigot() {
        return SPIGOT;
    }
}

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
    /**
     * NMS mode: the Mojang entity this object is the Bukkit view of while that entity is only in
     * a shadow level, never added to the world (a plugin's packet-only display, {@code
     * getBukkitEntity()}): its data is read and written there ({@link NmsEntities#view}).
     */
    volatile Object shadow;
    /** The persistent data a plugin gave it while {@link #shadow} answers for it, null for none. */
    volatile VPersistentData shadowValues;

    /** Its Vanilla goals as plugins got them, by the server's number or key ({@link VMobGoals}); null for none. */
    java.util.Map<Integer, List<com.destroystokyo.paper.entity.ai.Goal<?>>> vanillaGoals;
    /** The item of its durability event that runs now, null for none. */
    volatile WornItem worn;
    /** What a handler made of the item that breaks now ({@link WornItem#settle}); null when it breaks as it was. */
    volatile VItemStack breaking;

    boolean inSpawnEvent;
    /** A plugin removed the entity in its spawn event: Paper leaves it out of the world. */
    boolean removedInSpawnEvent;

    /** CraftBukkit's type ({@code CraftPersistentDataContainer}): plugins built against it link to that descriptor. */
    @Override
    public org.bukkit.craftbukkit.persistence.CraftPersistentDataContainer getPersistentDataContainer() {
        var state = VWorldGaps.Unspawned.state(this);
        if (state != null) return state.data;
        return shadow != null ? PacketEntities.values(this) : VEntityData.of(this);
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
        return prop(SoulEntities.PROP_MAX_HEALTH, 20);
    }

    /** As Paper: between 0 and the maximum health. */
    public void setHealth(double health) {
        if (health < 0 || health > getMaxHealth() || Double.isNaN(health)) {
            throw new IllegalArgumentException("Health value (" + health + ") must be between 0 and " + getMaxHealth());
        }
        setCheckedHealth(health);
    }

    /** {@link #setHealth} of a value already known to be between 0 and the maximum. */
    final void setCheckedHealth(double health) {
        if (health == 0 && Ctx.offMain() && isValid()) PaperRefusals.syncEvent("EntityDeathEvent");
        setProp(SoulEntities.PROP_HEALTH, health, "Damageable.setHealth");
        if (health > 0) revived();
    }

    /** The base of the {@code max_health} attribute; the health is capped to it. */
    @SuppressWarnings("removal")
    public void setMaxHealth(double health) {
        if (health <= 0) {
            throw new IllegalArgumentException("Max health amount (" + health + ") must be greater than 0");
        }
        if (removedData != null) {
            // Paper's removed entity keeps its attributes and health as fields
            if (undrafted() != null) {
                setAttributeBase(org.bukkit.attribute.Attribute.MAX_HEALTH, health);
            } else {
                keep(SoulEntities.PROP_MAX_HEALTH, health);
            }
            if (getHealth() > health) keep(SoulEntities.PROP_HEALTH, health);
            return;
        }
        setAttributeBase(org.bukkit.attribute.Attribute.MAX_HEALTH, health);
        if (getHealth() > health) {
            setProp(SoulEntities.PROP_HEALTH, health, "Damageable.setMaxHealth");
        }
    }

    /** As Paper: the maximum health back to the {@code max_health} attribute's own default. */
    public void resetMaxHealth() {
        setMaxHealth(VEntityCore.attributeDefault(org.bukkit.attribute.Attribute.MAX_HEALTH));
    }

    public double getAbsorptionAmount() {
        return prop(SoulEntities.PROP_ABSORPTION, 0);
    }

    public void setAbsorptionAmount(double amount) {
        if (amount < 0 || !Double.isFinite(amount)) {
            throw new IllegalArgumentException("amount < 0 or non-finite");
        }
        if (removedData != null) {
            // as on a live entity: no more than its max_absorption attribute (0 unless set)
            keep(SoulEntities.PROP_ABSORPTION, Math.min(amount, removedBase("minecraft:max_absorption")));
            return;
        }
        if (undrafted() != null) {
            amount = Math.min(amount, attribute(org.bukkit.attribute.Attribute.MAX_ABSORPTION)[1]);
        }
        setProp(SoulEntities.PROP_ABSORPTION, amount, "LivingEntity.setAbsorptionAmount");
    }

    /** The base of an attribute in a removed entity's data, 0 when it has none saved. */
    private double removedBase(String attribute) {
        if (removedData != null && removedData.get("attributes") instanceof List<?> list) {
            for (Object o : list) {
                if (o instanceof java.util.Map<?, ?> m
                        && attribute.equals(m.get("id"))
                        && m.get("base") instanceof Number n) {
                    return n.doubleValue();
                }
            }
        }
        return 0;
    }

    /**
     * The value of an attribute in a removed entity's data (Vanilla's order: the base plus the
     * {@code add_value} modifiers, times one plus the {@code add_multiplied_base} ones, times each
     * {@code add_multiplied_total} one); {@code fallback} when it has none saved.
     */
    double removedValue(String attribute, double fallback) {
        if (removedData == null || !(removedData.get("attributes") instanceof List<?> list)) {
            return fallback;
        }
        for (Object o : list) {
            if (!(o instanceof java.util.Map<?, ?> m) || !attribute.equals(m.get("id"))) {
                continue;
            }
            double value = m.get("base") instanceof Number n ? n.doubleValue() : fallback;
            List<?> mods = m.get("modifiers") instanceof List<?> l ? l : List.of();
            for (Object mod : mods) {
                if (mod instanceof java.util.Map<?, ?> mm
                        && "add_value".equals(mm.get("operation"))
                        && mm.get("amount") instanceof Number a) {
                    value += a.doubleValue();
                }
            }
            double result = value;
            for (Object mod : mods) {
                if (mod instanceof java.util.Map<?, ?> mm && mm.get("amount") instanceof Number a) {
                    if ("add_multiplied_base".equals(mm.get("operation"))) {
                        result += value * a.doubleValue();
                    }
                }
            }
            for (Object mod : mods) {
                if (mod instanceof java.util.Map<?, ?> mm
                        && "add_multiplied_total".equals(mm.get("operation"))
                        && mm.get("amount") instanceof Number a) {
                    result *= 1 + a.doubleValue();
                }
            }
            return result;
        }
        return fallback;
    }

    public int getRemainingAir() {
        return (int) prop(SoulEntities.PROP_AIR, 300);
    }

    public void setRemainingAir(int ticks) {
        // Paper makes its event only for a listener, and for a change of an entity in a world
        if (Ctx.offMain()
                && Events.listens(org.bukkit.event.entity.EntityAirChangeEvent.class)
                && ticks != getRemainingAir()
                && inWorld()) {
            PaperRefusals.syncEvent("EntityAirChangeEvent");
        }
        setProp(SoulEntities.PROP_AIR, ticks, "LivingEntity.setRemainingAir");
    }

    /** Only mobs have an AI (not players or armor stands), as on Paper. */
    public boolean hasAI() {
        return this instanceof org.bukkit.entity.Mob && prop(SoulEntities.PROP_NO_AI, 0) == 0;
    }

    public void setAI(boolean ai) {
        if (!(this instanceof org.bukkit.entity.Mob)) {
            return;
        }
        setProp(SoulEntities.PROP_NO_AI, ai ? 0 : 1, "LivingEntity.setAI");
    }

    public boolean isLeashed() {
        return EntityReads.leashed(this);
    }

    /** As Paper: the old lead comes off without an item, then {@code setLeashedTo(holder, true)}; null only takes it off. */
    public boolean setLeashHolder(org.bukkit.entity.Entity holder) {
        return leash(this, holder);
    }

    /** {@code soulshale.entities} 1.6 {@code LEASH}: false for an entity that takes no lead or a dead holder. */
    static boolean leash(org.bukkit.entity.Entity e, org.bukkit.entity.Entity holder) {
        if (e instanceof VEntity v && (v.removedData != null || v.draft != null)) {
            // Paper's removed mob takes a lead like a live one (no wither), and so does one not added yet
            if (!(e instanceof org.bukkit.entity.Mob) || e instanceof org.bukkit.entity.Wither) {
                return false;
            }
            return VEntityKinds.changedHere(e, d -> {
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
        if (holder != null && e instanceof io.papermc.paper.entity.Leashable) PaperRefusals.ENTITIES.check();
        MemorySegment out = org.openbukkit.jvm.Native.scratch().alloc(SoulCore.Value.SIZE);
        int status = VEntityActions.act(
                e, SoulEntities.ENTITY_ACTION_LEASH, 0, holder == null ? null : holder.getUniqueId(), null, out);
        if (status == SoulCore.STATUS_INVALID_ARGUMENT) {
            return false;
        }
        Ctx.check(status, "setLeashHolder");
        return out.get(java.lang.foreign.ValueLayout.JAVA_LONG, SoulCore.Value.i) != 0;
    }

    public org.bukkit.entity.Entity getLeashHolder() {
        return EntityReads.leashHolder(this);
    }

    /** The {@code MobCategory} of the entity's type. */
    public org.bukkit.entity.SpawnCategory getSpawnCategory() {
        return VEntityCore.spawnCategory(getType());
    }

    public boolean addPotionEffect(org.bukkit.potion.PotionEffect effect) {
        PaperRefusals.EFFECT_ADD.check();
        if (shadow != null) return PacketEntities.addEffect(this, effect);
        int key = Api.key(effect.getType().getKey().toString());
        if (key == 0) {
            return false;
        }
        // the server fires EntityPotionEffectEvent (cause PLUGIN) for every living entity
        org.bukkit.potion.PotionEffect before = getPotionEffect(effect.getType());
        if (LoginPlayer.of(this) instanceof LoginPlayer login) {
            login.effects.put(effect.getType(), effect);
            ((VPlayerProps) this).loginChanged();
            return !effect.equals(before);
        }
        int flags = (effect.isAmbient() ? SoulEntities.EFFECT_FLAG_AMBIENT : 0)
                | (effect.hasParticles() ? 0 : SoulEntities.EFFECT_FLAG_HIDE_PARTICLES)
                | (effect.hasIcon() ? 0 : SoulEntities.EFFECT_FLAG_HIDE_ICON);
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
        if (status != SoulCore.STATUS_OK) {
            return false;
        }
        org.bukkit.potion.PotionEffect after = getPotionEffect(effect.getType());
        return after != null && !PotionEffects.sameShown(after, before);
    }

    public boolean addPotionEffects(java.util.Collection<org.bukkit.potion.PotionEffect> effects) {
        boolean all = true;
        for (org.bukkit.potion.PotionEffect e : effects) {
            all &= addPotionEffect(e);
        }
        return all;
    }

    public void removePotionEffect(org.bukkit.potion.PotionEffectType type) {
        if (type == null) throw new IllegalArgumentException("type cannot be null");
        int key = Api.key(type.getKey().toString());
        if (LoginPlayer.of(this) instanceof LoginPlayer login) {
            if (login.effects.remove(type) != null) ((VPlayerProps) this).loginChanged();
            return;
        }
        if (Ctx.offMain() && getPotionEffect(type) != null) {
            PaperRefusals.syncEvent("EntityPotionEffectEvent");
        }
        if (shadow != null) {
            PacketEntities.removeEffect(this, type);
            return;
        }
        if (key == 0 || ApiEvents.asksPotionRemoval(this) && !ApiEvents.potionRemoved(this, getPotionEffect(type))) {
            return;
        }
        java.util.function.IntSupplier remove =
                () -> SoulEntities.remove_effect(Ctx.current(), Native.scratch().uuid(uuid), key);
        Ctx.check(remove.getAsInt(), "LivingEntity.removePotionEffect");
    }

    public boolean clearActivePotionEffects() {
        java.util.Collection<org.bukkit.potion.PotionEffect> active = getActivePotionEffects();
        if (active.isEmpty()) {
            return false;
        }
        PaperRefusals.syncEvent("EntityPotionEffectEvent");
        if (shadow != null) {
            boolean any = false;
            for (org.bukkit.potion.PotionEffect e : active) any |= PacketEntities.removeEffect(this, e.getType());
            return any;
        }
        List<org.bukkit.potion.PotionEffect> cleared = ApiEvents.potionsCleared(this, active);
        boolean changed = false;
        for (org.bukkit.potion.PotionEffect e : cleared) {
            int key = Api.key(e.getType().getKey().toString());
            if (key == 0 || !e.equals(getPotionEffect(e.getType()))) continue;
            int status =
                    SoulEntities.remove_effect(Ctx.current(), Native.scratch().uuid(uuid), key);
            changed |= status == SoulCore.STATUS_OK && getPotionEffect(e.getType()) == null;
        }
        return changed;
    }

    public java.util.Collection<org.bukkit.potion.PotionEffect> getActivePotionEffects() {
        List<org.bukkit.potion.PotionEffect> live = liveEffects(0);
        return live != null ? live : PotionEffects.saved(nbt().get("active_effects"));
    }

    /**
     * The effects the server has for the entity, only that of {@code key} unless it is 0; null when
     * the entity's data answers (one in no world, a player whose state is kept, an older server).
     */
    private List<org.bukkit.potion.PotionEffect> liveEffects(int key) {
        if (SoulEntities.hostMinor() < 34
                || shadow != null
                || removedData != null
                || answersKept()
                || VEntityKinds.detached(this) != null) {
            return null;
        }
        checkReadable();
        return PotionEffects.read(uuid, key);
    }

    public org.bukkit.potion.PotionEffect getPotionEffect(org.bukkit.potion.PotionEffectType type) {
        int key = type == null ? 0 : Api.key(type.getKey().toString());
        List<org.bukkit.potion.PotionEffect> live = key == 0 ? null : liveEffects(key);
        if (live != null) return live.isEmpty() ? null : live.getFirst();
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
        return potionContents() instanceof java.util.Map<?, ?> m
                ? PotionEffects.saved(m.get("custom_effects"))
                : List.of();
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
        var unspawned = undrafted();
        if (unspawned != null) {
            return unspawnedBase(unspawned, attribute) == null ? null : VAttribute.create(this, attribute);
        }
        int key = Api.key(attribute.getKey().toString());
        var s = Native.scratch();
        MemorySegment out = s.alloc(SoulEntities.AttributeValue.SIZE);
        if (key == 0) return null;
        if (answersKept()) return kept(attribute) == null ? null : VAttribute.create(this, attribute);
        checkReadable();
        int status = readAttribute(key, out);
        if (status == SoulCore.STATUS_NOT_FOUND && answersKept()) {
            // the read waited for the world while the player quit
            return kept(attribute) == null ? null : VAttribute.create(this, attribute);
        }
        if (status == SoulCore.STATUS_INVALID_ARGUMENT) return null;
        if (status == SoulCore.STATUS_NOT_FOUND && removedNow() && undrafted() != null) {
            return attribute(attribute, touch);
        }
        Ctx.check(status, "Attributable.getAttribute");
        if (touch && draft == null && !inSpawnEvent) {
            touchAttribute(key);
        }
        return VAttribute.create(this, attribute);
    }

    /** Whether this is a player whose reads answer from a kept state ({@link VPlayerProps#answersKept}). */
    private boolean answersKept() {
        return this instanceof VPlayerProps p && p.answersKept();
    }

    private VPlayerProps.KeptAttribute kept(org.bukkit.attribute.Attribute attribute) {
        return this instanceof VPlayerProps p
                ? p.finalAttribute(attribute.getKey().toString())
                : null;
    }

    /** Every attribute the entity has, for its kept state. */
    java.util.Map<String, VPlayerProps.KeptAttribute> attributesNow() {
        java.util.Map<String, VPlayerProps.KeptAttribute> all = new java.util.HashMap<>();
        for (org.bukkit.attribute.Attribute attribute : org.bukkit.Registry.ATTRIBUTE) {
            String name = attribute.getKey().toString();
            int key = Api.key(name);
            var s = Native.scratch();
            MemorySegment out = s.alloc(SoulEntities.AttributeValue.SIZE);
            if (key != 0 && readAttribute(key, out) == SoulCore.STATUS_OK) {
                double[] values = values(out);
                all.put(name, new VPlayerProps.KeptAttribute(values, List.copyOf(attributeModifiers(attribute))));
            }
        }
        return all;
    }

    private static double[] values(MemorySegment out) {
        return new double[] {
            out.get(JAVA_DOUBLE, SoulEntities.AttributeValue.base),
            out.get(JAVA_DOUBLE, SoulEntities.AttributeValue.value)
        };
    }

    private int readAttribute(int key, MemorySegment out) {
        var state = draft;
        return state != null && state.handle() != 0
                ? SoulEntities.prepared_attribute(Native.plugin, state.prepared, key, out)
                : SoulEntities.attribute(Ctx.current(), Native.scratchKept().uuid(uuid), key, out);
    }

    /** The attributes whose instance {@link #touchAttribute} made, null before the first. */
    private java.util.Set<Integer> touchedAttributes;

    /** An attribute instance another thread's {@code getAttribute} makes at the next tick's start. */
    private record LateTouch(UUID entity, int key) {}

    private static final java.util.Queue<LateTouch> LATE_TOUCHES = new java.util.concurrent.ConcurrentLinkedQueue<>();

    /** Whether a task that makes {@link #LATE_TOUCHES} is on its way. */
    private static final java.util.concurrent.atomic.AtomicBoolean LATE_TOUCHES_DUE =
            new java.util.concurrent.atomic.AtomicBoolean();

    private static void touchLate() {
        LATE_TOUCHES_DUE.set(false);
        for (LateTouch t = LATE_TOUCHES.poll(); t != null; t = LATE_TOUCHES.poll()) {
            // An entity that is gone by now keeps no instances, and an older server none at all.
            try {
                SoulEntities.touch_attribute(Ctx.current(), Native.scratch().uuid(t.entity()), t.key());
            } catch (UnsupportedOperationException e) {
                LATE_TOUCHES.clear();
            }
        }
    }

    /**
     * Paper's {@code getAttribute} creates the entity's attribute instance ({@code AttributeMap.getInstance}), which
     * its save lists from then on: once per attribute, again later when the server cannot write now.
     * Off the callback's thread it is made at the next tick's start.
     */
    private void touchAttribute(int key) {
        java.util.Set<Integer> touched = touchedAttributes;
        if (touched != null && touched.contains(key)) {
            return;
        }
        if (!Ctx.mine()) {
            // Another thread's read never waits for the world: the callback that owns it may wait
            // for this thread (for a monitor it holds).
            if (touched == null) {
                touched = java.util.concurrent.ConcurrentHashMap.newKeySet();
                touchedAttributes = touched;
            }
            touched.add(key);
            LATE_TOUCHES.add(new LateTouch(uuid, key));
            if (LATE_TOUCHES_DUE.compareAndSet(false, true)) {
                Layer.server.scheduler.onMain(VEntity::touchLate);
            }
            return;
        }
        int status;
        try {
            status =
                    SoulEntities.touch_attribute(Ctx.current(), Native.scratch().uuid(uuid), key);
        } catch (UnsupportedOperationException e) {
            status = SoulCore.STATUS_OK; // an older server keeps no instances: nothing to make
        }
        if (status == SoulCore.STATUS_WRONG_OWNER) {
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

    /**
     * The data of an entity the server does not have while its type's default attributes are known:
     * a removed one, or one made outside the world that the server keeps no draft of (an armor
     * stand of {@code createEntity}); else null.
     */
    private java.util.Map<String, Object> undrafted() {
        var removed = removedData;
        if (removed != null) {
            return this instanceof org.bukkit.entity.LivingEntity && EntityDefaults.known(getType()) ? removed : null;
        }
        var state = draft;
        return state != null && state.handle() == 0 && EntityDefaults.known(getType()) ? state.nbt : null;
    }

    /** As on Paper's new entity: the base it was given, else its type's default; null without the attribute. */
    private Double unspawnedBase(java.util.Map<String, Object> data, org.bukkit.attribute.Attribute attribute) {
        Double base = EntityDefaults.base(getType(), attribute.getKey().toString());
        if (base == null) return null;
        Object saved = savedAttribute(data, attribute.getKey().toString());
        return saved instanceof java.util.Map<?, ?> m && m.get("base") instanceof Number n ? n.doubleValue() : base;
    }

    /** The entry of an attribute in saved entity data ({@code attributes}), null without one. */
    static Object savedAttribute(java.util.Map<String, Object> data, String attribute) {
        if (data.get("attributes") instanceof List<?> list) {
            for (Object o : list) {
                if (o instanceof java.util.Map<?, ?> m && attribute.equals(m.get("id"))) return m;
            }
        }
        return null;
    }

    /** The base and value of an attribute ({@link VAttribute}). */
    double[] attribute(org.bukkit.attribute.Attribute attribute) {
        var unspawned = undrafted();
        if (unspawned != null) {
            Double base = unspawnedBase(unspawned, attribute);
            if (base == null) throw new IllegalStateException("AttributeInstance.getValue: no such attribute");
            return new double[] {
                base, VEntityCore.attributeValue(attribute.getKey().toString(), base, attributeModifiers(attribute))
            };
        }
        if (kept(attribute) instanceof VPlayerProps.KeptAttribute last)
            return last.values().clone();
        int key = EntityApi.key(attribute.getKey().toString(), "AttributeInstance.getValue");
        var s = Native.scratch();
        MemorySegment out = s.alloc(SoulEntities.AttributeValue.SIZE);
        int status = readAttribute(key, out);
        if (status == SoulCore.STATUS_NOT_FOUND && kept(attribute) instanceof VPlayerProps.KeptAttribute last) {
            return last.values().clone(); // the read waited for the world while the player quit
        }
        if (status == SoulCore.STATUS_NOT_FOUND && leftDuringRead() && undrafted() != null) return attribute(attribute);
        Ctx.check(status, "AttributeInstance.getValue");
        return values(out);
    }

    void setAttributeBase(org.bukkit.attribute.Attribute attribute, double value) {
        NmsMode.syncAttributeMaxima();
        UnloadedEntities.change(this, live -> live.setAttributeBase(attribute, value));
        var unspawned = undrafted();
        if (unspawned != null) {
            // kept in its data: the server reads the base when it adds the entity
            editAttribute(unspawned, attribute, entry -> entry.put("base", value));
            return;
        }
        if (this instanceof VPlayerProps p && p.keepLoginBase(attribute.getKey().toString(), value)) return;
        int key = EntityApi.key(attribute.getKey().toString(), "AttributeInstance.setBaseValue");
        var state = draft;
        if (state != null && state.handle() != 0) {
            Ctx.check(
                    SoulEntities.set_prepared_base(Native.plugin, state.prepared, key, value),
                    "AttributeInstance.setBaseValue");
            return;
        }
        write(
                () -> SoulEntities.set_attribute_base(
                        Ctx.current(), Native.scratch().uuid(uuid), key, value),
                "AttributeInstance.setBaseValue");
    }

    /** Changes the entry of an attribute in the data of an entity the server does not have ({@link #undrafted}). */
    private void editAttribute(
            java.util.Map<String, Object> data,
            org.bukkit.attribute.Attribute attribute,
            java.util.function.Consumer<java.util.Map<String, Object>> edit) {
        String id = attribute.getKey().toString();
        synchronized (data) {
            java.util.Map<String, Object> entry = new java.util.LinkedHashMap<>();
            entry.put("id", id);
            entry.put("base", unspawnedBase(data, attribute));
            if (savedAttribute(data, id) instanceof java.util.Map<?, ?> m) {
                m.forEach((k, v) -> entry.put((String) k, v));
            }
            edit.accept(entry);
            List<Object> list = data.get("attributes") instanceof List<?> l ? new ArrayList<>(l) : new ArrayList<>();
            list.removeIf(o -> o instanceof java.util.Map<?, ?> m && id.equals(m.get("id")));
            list.add(entry);
            data.put("attributes", list);
        }
        if (removedData != null && attribute == org.bukkit.attribute.Attribute.MAX_HEALTH) {
            keep(SoulEntities.PROP_MAX_HEALTH, attribute(attribute)[1]);
        }
    }

    /** The names of {@link SoulEntities} {@code attribute_op} in saved data. */
    private static final List<String> OPERATIONS = List.of("add_value", "add_multiplied_base", "add_multiplied_total");

    /** The saved modifiers of an attribute of an entity the server does not have. */
    private static List<Modifier> savedModifiers(java.util.Map<?, ?> entry) {
        List<Modifier> out = new ArrayList<>();
        for (Object o : entry.get("modifiers") instanceof List<?> l ? l : List.of()) {
            if (o instanceof java.util.Map<?, ?> m && m.get("amount") instanceof Number amount) {
                out.add(new Modifier(
                        String.valueOf(m.get("id")),
                        amount.doubleValue(),
                        OPERATIONS.indexOf(String.valueOf(m.get("operation")))));
            }
        }
        return out;
    }

    /**
     * An attribute modifier: id, amount and {@code attribute_op}, and for one a plugin adds whether it is
     * a transient one (the server does not tell which of its modifiers are).
     */
    record Modifier(String id, double amount, int operation, boolean unsaved) {
        Modifier(String id, double amount, int operation) {
            this(id, amount, operation, false);
        }
    }

    /** The modifiers of an attribute: its own, then for a player those of its equipment. */
    List<Modifier> attributeModifiers(org.bukkit.attribute.Attribute attribute) {
        var unspawned = undrafted();
        if (unspawned != null) {
            List<Modifier> all =
                    savedAttribute(unspawned, attribute.getKey().toString()) instanceof java.util.Map<?, ?> m
                            ? savedModifiers(m)
                            : new ArrayList<>();
            if (unsavedModifiers != null) all.addAll(unsaved(attribute));
            return all;
        }
        if (kept(attribute) instanceof VPlayerProps.KeptAttribute last) return last.modifiers();
        int key = EntityApi.key(attribute.getKey().toString(), "AttributeInstance.getModifiers");
        var s = Native.scratch();
        List<Modifier> out = new ArrayList<>();
        var state = draft;
        boolean prepared = state != null && state.handle() != 0 && SoulEntities.hostMinor() >= 32;
        int status = Native.forEach(
                sink -> prepared
                        ? SoulEntities.prepared_modifiers(Native.plugin, state.prepared, key, sink)
                        : SoulEntities.modifiers(Ctx.current(), s.uuid(uuid), key, sink),
                m -> out.add(new Modifier(
                        Native.string(m.asSlice(SoulEntities.AttributeModifier.id, SoulCore.Str.SIZE)),
                        m.get(JAVA_DOUBLE, SoulEntities.AttributeModifier.amount),
                        m.get(JAVA_INT, SoulEntities.AttributeModifier.operation))));
        if (status == SoulCore.STATUS_NOT_FOUND && kept(attribute) instanceof VPlayerProps.KeptAttribute last) {
            return last.modifiers(); // the read waited for the world while the player quit
        }
        if (status == SoulCore.STATUS_NOT_FOUND && leftDuringRead() && undrafted() != null) {
            return attributeModifiers(attribute);
        }
        Ctx.check(status, "AttributeInstance.getModifiers");
        return out;
    }

    void addAttributeModifier(org.bukkit.attribute.Attribute attribute, Modifier m) {
        NmsMode.syncAttributeMaxima();
        String what = "AttributeInstance.addModifier";
        UnloadedEntities.change(this, live -> live.addAttributeModifier(attribute, m));
        int key = EntityApi.key(attribute.getKey().toString(), what);
        if (this instanceof VPlayerProps p
                && p.keepLoginModifier(attribute.getKey().toString(), m.id(), m)) {
            return;
        }
        var unspawned = undrafted();
        if (unspawned != null) {
            if (attributeModifiers(attribute).stream().anyMatch(o -> o.id().equals(m.id()))) throw applied();
            if (m.unsaved()) {
                unsaved(attribute).add(m);
                return;
            }
            editAttribute(unspawned, attribute, entry -> {
                List<Object> all = entry.get("modifiers") instanceof List<?> l ? new ArrayList<>(l) : new ArrayList<>();
                all.add(java.util.Map.of(
                        "id", m.id(), "amount", m.amount(), "operation", OPERATIONS.get(m.operation())));
                entry.put("modifiers", all);
            });
            return;
        }
        var state = draft;
        if (state != null && state.handle() != 0 && SoulEntities.hostMinor() >= 32) {
            Native.scratch();
            checkAdded(
                    SoulEntities.add_prepared_modifier(
                            Native.plugin, state.prepared, key, modifier(m), m.unsaved() ? 0 : 1),
                    what);
            return;
        }
        // an older server has only saved ones
        boolean unsaved = m.unsaved() && SoulEntities.hostMinor() >= 32;
        write(
                () -> {
                    MemorySegment entity = Native.scratch().uuid(uuid);
                    int status = unsaved
                            ? SoulEntities.add_transient_modifier(Ctx.current(), entity, key, modifier(m))
                            : SoulEntities.add_modifier(Ctx.current(), entity, key, modifier(m));
                    checkAdded(status, what);
                    return status;
                },
                what);
        if (unsaved) unsaved(attribute).add(m);
    }

    /** As Paper refuses a modifier whose id the attribute has. */
    private static IllegalArgumentException applied() {
        return new IllegalArgumentException("Modifier is already applied on this attribute!");
    }

    private static void checkAdded(int status, String what) {
        if (status == SoulCore.STATUS_INVALID_ARGUMENT) throw applied();
        Ctx.check(status, what);
    }

    /** The server's record of a modifier, beside what the scratch memory holds already. */
    private static MemorySegment modifier(Modifier m) {
        var s = Native.scratchKept();
        MemorySegment modifier = s.alloc(SoulEntities.AttributeModifier.SIZE);
        modifier.fill((byte) 0);
        modifier.asSlice(SoulEntities.AttributeModifier.id, SoulCore.Str.SIZE).copyFrom(s.str(m.id()));
        modifier.set(JAVA_DOUBLE, SoulEntities.AttributeModifier.amount, m.amount());
        modifier.set(JAVA_INT, SoulEntities.AttributeModifier.operation, m.operation());
        return modifier;
    }

    void removeAttributeModifier(org.bukkit.attribute.Attribute attribute, String id) {
        NmsMode.syncAttributeMaxima();
        String what = "AttributeInstance.removeModifier";
        UnloadedEntities.change(this, live -> live.removeAttributeModifier(attribute, id));
        int key = EntityApi.key(attribute.getKey().toString(), what);
        if (this instanceof VPlayerProps p
                && p.keepLoginModifier(attribute.getKey().toString(), id, null)) {
            return;
        }
        if (unsavedModifiers != null) unsaved(attribute).removeIf(m -> m.id().equals(id));
        var unspawned = undrafted();
        if (unspawned != null) {
            editAttribute(unspawned, attribute, entry -> {
                List<Object> all = entry.get("modifiers") instanceof List<?> l ? new ArrayList<>(l) : new ArrayList<>();
                all.removeIf(o -> o instanceof java.util.Map<?, ?> m && id.equals(m.get("id")));
                entry.put("modifiers", all);
            });
            return;
        }
        var state = draft;
        if (state != null && state.handle() != 0 && SoulEntities.hostMinor() >= 32) {
            int status = SoulEntities.remove_prepared_modifier(
                    Native.plugin, state.prepared, key, Native.scratch().str(id));
            if (status != SoulCore.STATUS_NOT_FOUND) Ctx.check(status, what);
            return;
        }
        write(
                () -> {
                    var s = Native.scratch();
                    int status = SoulEntities.remove_modifier(Ctx.current(), s.uuid(uuid), key, s.str(id));
                    if (status == SoulCore.STATUS_NOT_FOUND) {
                        requirePresent();
                        return SoulCore.STATUS_OK;
                    }
                    return status;
                },
                what);
    }

    /**
     * The transient modifiers plugins gave this entity, by attribute: its saved data has none of
     * them, which answers for it while the server does not have it ({@link #undrafted}). Null
     * without one.
     */
    private volatile java.util.Map<org.bukkit.attribute.Attribute, List<Modifier>> unsavedModifiers;

    private List<Modifier> unsaved(org.bukkit.attribute.Attribute attribute) {
        var all = unsavedModifiers;
        if (all == null) {
            synchronized (this) {
                all = unsavedModifiers;
                if (all == null) unsavedModifiers = all = new java.util.concurrent.ConcurrentHashMap<>();
            }
        }
        return all.computeIfAbsent(attribute, k -> new java.util.concurrent.CopyOnWriteArrayList<>());
    }

    /** The server has the entity now: it takes the transient modifiers its spawn data could not name. */
    final void addUnsavedModifiers() {
        var all = unsavedModifiers;
        if (all == null) return;
        unsavedModifiers = null;
        all.forEach((attribute, list) -> list.forEach(m -> addAttributeModifier(attribute, m)));
    }

    // ----- Target of mobs (Mob.getTarget/setTarget: ai.target/ai.set_target)

    public org.bukkit.entity.LivingEntity getTarget() {
        var outside = draft;
        if (outside != null) return DraftProps.target(outside);
        var s = Native.scratch();
        MemorySegment out = s.alloc(SoulCore.Uuid.SIZE);
        int status = SoulAi.target(Ctx.current(), s.uuid(uuid), out);
        if (status == SoulCore.STATUS_NOT_FOUND) {
            requirePresent();
            return null;
        }
        Ctx.check(status, "Mob.getTarget");
        if (WorldEvents.entity(world, Native.uuid(out), null) instanceof org.bukkit.entity.LivingEntity l) return l;
        throw new IllegalStateException("Mob target unavailable");
    }

    public void setTarget(org.bukkit.entity.LivingEntity target) {
        if (removedData != null) {
            // as Paper's removed mob: it targets nothing (getTarget stays null)
            return;
        }
        var outside = draft;
        if (outside != null) {
            outside.target = target;
            return;
        }
        UUID to = target == null ? new UUID(0, 0) : target.getUniqueId();
        write(
                () -> {
                    var s = Native.scratch();
                    int status = SoulAi.set_target(Ctx.current(), s.uuid(uuid), s.uuid(to));
                    // as Paper: a target the mob may not attack (a creative player, a dead mob) leaves it without one
                    return status == SoulCore.STATUS_INVALID_ARGUMENT
                            ? SoulAi.set_target(Ctx.current(), s.uuid(uuid), s.uuid(new UUID(0, 0)))
                            : status;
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
        boolean phantom = nbt().containsKey("size");
        // (Vanilla moves none that is higher or wider than 4 blocks)
        if (Ctx.offMain() && size > getSize() && size < (phantom ? 23 : 8))
            growing((size + 1.0) / Math.max(1, getSize()));
        String snbt = phantom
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
        // Concurrent packet listeners have no world context and cannot wait for the owner.
        if (this instanceof VPlayer player && !Ctx.mine() && SoulPlayers.hostMinor() >= 20) {
            player.requireSession();
            var s = Native.scratch();
            MemorySegment out = s.alloc(JAVA_INT.byteSize());
            Ctx.check(SoulPlayers.item_use_hand(Native.plugin, s.uuid(uuid), out), "Player item use hand");
            player.requireSession();
            return out.get(JAVA_INT, 0);
        }
        return (int) prop(SoulEntities.PROP_ITEM_USE_HAND, -1);
    }

    public boolean hasActiveItem() {
        return itemUseHand() >= 0;
    }

    public boolean isHandRaised() {
        return hasActiveItem();
    }

    public org.bukkit.inventory.EquipmentSlot getActiveItemHand() {
        // Vanilla's getUsedItemHand: the main hand unless the off hand is in use.
        return itemUseHand() == SoulCore.HAND_OFF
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
        // on Paper the stack the entity uses, no copy
        return VEquipment.live(
                (org.bukkit.entity.LivingEntity) this,
                hand == SoulCore.HAND_OFF
                        ? org.bukkit.inventory.EquipmentSlot.OFF_HAND
                        : org.bukkit.inventory.EquipmentSlot.HAND);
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
        return (int) prop(SoulEntities.PROP_ITEM_USE_REMAINING, 0);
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
        setProp(SoulEntities.PROP_ITEM_USE_REMAINING, ticks, "LivingEntity.setActiveItemRemainingTime");
    }

    public void startUsingItem(org.bukkit.inventory.EquipmentSlot hand) {
        if (hand == null) throw new IllegalArgumentException("hand must not be null");
        int code = switch (hand) {
            case HAND -> SoulCore.HAND_MAIN;
            case OFF_HAND -> SoulCore.HAND_OFF;
            default -> throw new IllegalArgumentException("EquipmentSlot." + hand + " is not a hand");
        };
        // Vanilla sets the remaining ticks anew (and stopUsingItem to 0): a kept value is gone
        keep(KEPT_ITEM_USE_TICKS, 0);
        setProp(SoulEntities.PROP_ITEM_USE_START, code, "LivingEntity.startUsingItem");
    }

    /** Vanilla's {@code stopUsingItem}: the use stops without the item's effect. */
    public void clearActiveItem() {
        // An idle player's hand needs no world write when reset by a packet listener.
        if (!(this instanceof VPlayer) || Ctx.mine() || hasActiveItem()) {
            setProp(SoulEntities.PROP_ITEM_USE_END, SoulEntities.ITEM_USE_END_STOP, "LivingEntity.clearActiveItem");
        }
        keep(KEPT_ITEM_USE_TICKS, 0);
    }

    /** Vanilla's {@code completeUsingItem}: the use finishes now (food is eaten). */
    public void completeUsingActiveItem() {
        setProp(
                SoulEntities.PROP_ITEM_USE_END,
                SoulEntities.ITEM_USE_END_COMPLETE,
                "LivingEntity.completeUsingActiveItem");
    }

    /** Vanilla's {@code persistenceRequired}: the mob never despawns. */
    public boolean isPersistenceRequired() {
        return prop(SoulEntities.PROP_PERSISTENT, 0) != 0;
    }

    public void setPersistenceRequired(boolean required) {
        setProp(SoulEntities.PROP_PERSISTENT, required ? 1 : 0, "Mob.setPersistenceRequired");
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
            if (!pickup && this instanceof VPlayer) {
                EntityEvents.blockPickups();
            }
            return;
        }
        mergeNbt("{CanPickUpLoot:" + pickup + "}");
    }

    /** The ticks of invulnerability a full hit gives (Vanilla's 20, ABI 1.1). */
    public int getMaximumNoDamageTicks() {
        return (int) prop(SoulEntities.PROP_MAX_NO_DAMAGE_TICKS, 20);
    }

    public void setMaximumNoDamageTicks(int ticks) {
        setProp(SoulEntities.PROP_MAX_NO_DAMAGE_TICKS, ticks, "LivingEntity.setMaximumNoDamageTicks");
    }

    /** Whether players see the entity unless a plugin shows or hides it for one (ABI 1.1). */
    @Override
    public boolean isVisibleByDefault() {
        if (this instanceof VPlayer player) {
            Boolean visible = Commands.visibleByDefault(player);
            if (visible != null) return visible;
            if (removedData == null && !player.answersKept() && SoulPlayers.hostMinor() >= 19)
                return playerVisibleByDefault(player);
        }
        return prop(SoulEntities.PROP_VISIBLE_BY_DEFAULT, 1) != 0;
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
            double value = Api.prop(uuid, SoulEntities.PROP_VISIBLE_BY_DEFAULT, status);
            if (status[0] != SoulCore.STATUS_WRONG_OWNER) {
                Ctx.check(status[0], "Entity property " + SoulEntities.PROP_VISIBLE_BY_DEFAULT);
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
        boolean changed = draft == null && isVisibleByDefault() != visible;
        if (changed && !visible) {
            if (!org.bukkit.Bukkit.getOnlinePlayers().isEmpty()) PaperRefusals.TRACKER_CLEAR.check();
            ApiEvents.hiddenByDefault(this);
        }
        setProp(SoulEntities.PROP_VISIBLE_BY_DEFAULT, visible ? 1 : 0, "Entity.setVisibleByDefault");
        if (changed) {
            // Paper's resetAndHideEntity and resetAndShowEntity
            VPlayerViews.removed(uuid);
        }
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

    /** Of a creeper, or of a TNT minecart whose fuse burns. */
    public boolean isIgnited() {
        if (this instanceof org.bukkit.entity.minecart.ExplosiveMinecart cart) {
            return cart.getFuseTicks() > -1;
        }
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
                SoulEntities.PROP_CREEPER_IGNITER,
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
        var id = NativeProps.uuidOf(VEntityGameActs.value(this, SoulEntities.PROP_CREEPER_IGNITER, "Creeper igniter"));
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
        if (ticks < 0 || isDead() || isDetonated()) return false;
        setTicksFlown(ticks);
        return getTicksFlown() == ticks;
    }

    public boolean setMaxLife(int ticks) {
        if (ticks < 0 || isDead() || isDetonated()) return false;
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

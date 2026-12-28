// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import io.papermc.paper.InternalAPIBridge;
import io.papermc.paper.plugin.lifecycle.event.LifecycleEventManager;
import io.papermc.paper.plugin.lifecycle.event.handler.configuration.LifecycleEventHandlerConfiguration;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import net.kyori.adventure.pointer.Pointers;
import net.kyori.adventure.text.flattener.ComponentFlattener;
import org.bukkit.Location;
import org.bukkit.damage.DamageSource;
import org.bukkit.damage.DamageType;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.java.JavaPlugin;

/** The API's service for server internals (found through {@link java.util.ServiceLoader}). */
public abstract class VBridge implements InternalAPIBridge {
    public VBridge() {}

    /** Paper's occupancy constants of point of interest searches, by name. */
    record Occupancy(String name) implements io.papermc.paper.entity.poi.PoiType.Occupancy {}

    @Override
    public io.papermc.paper.entity.poi.PoiType.Occupancy createOccupancy(String name) {
        return new Occupancy(name);
    }

    @Override
    public com.destroystokyo.paper.SkinParts.Mutable allSkinParts() {
        return VSkinParts.mutable(VSkinParts.ALL);
    }

    @Override
    public LifecycleEventManager<Plugin> createPluginLifecycleEventManager(JavaPlugin plugin, BooleanSupplier valid) {
        return new LifecycleEventManager<>() {
            @Override
            public void registerEventHandler(LifecycleEventHandlerConfiguration<? super Plugin> config) {
                // COMMANDS runs once the plugins of the start are enabled; others are never fired.
                PaperCommands.add(plugin, config);
            }
        };
    }

    @Override
    public <M, L> org.bukkit.GameRule<L> legacyGameRuleBridge(
            org.bukkit.GameRule<M> rule,
            java.util.function.Function<L, M> fromLegacy,
            java.util.function.Function<M, L> toLegacy,
            Class<L> legacyClass) {
        return LegacyGameRule.create(rule, fromLegacy, toLegacy, legacyClass);
    }

    /** Vanilla's damage effects ({@code DamageEffects}) and the sound each plays. */
    private static final java.util.Map<String, String> DAMAGE_SOUNDS = java.util.Map.of(
            "hurt",
            "entity.player.hurt",
            "thorns",
            "enchant.thorns.hit",
            "drowning",
            "entity.player.hurt_drown",
            "burning",
            "entity.player.hurt_on_fire",
            "poking",
            "entity.player.hurt_sweet_berry_bush",
            "freezing",
            "entity.player.hurt_freeze");

    private static final java.util.Map<String, VDamageEffect> DAMAGE_EFFECTS =
            new java.util.concurrent.ConcurrentHashMap<>();

    /** A damage effect by its data pack name ({@code hurt}, {@code thorns}, ...). */
    public record VDamageEffect(String key) implements org.bukkit.damage.DamageEffect {
        @Override
        public org.bukkit.Sound getSound() {
            return org.bukkit.Registry.SOUNDS.get(org.bukkit.NamespacedKey.minecraft(DAMAGE_SOUNDS.get(key)));
        }
    }

    public static VDamageEffect damageEffect(String key) {
        if (!DAMAGE_SOUNDS.containsKey(key)) {
            throw new IllegalArgumentException("Unknown damage effect " + key);
        }
        return DAMAGE_EFFECTS.computeIfAbsent(key, VDamageEffect::new);
    }

    @Override
    public org.bukkit.damage.DamageEffect getDamageEffect(String key) {
        return damageEffect(key);
    }

    @Override
    public DamageSource.Builder createDamageSourceBuilder(DamageType type) {
        return new DamageSource.Builder() {
            private Entity causing;
            private Entity direct;
            private Location location;
            private Pointers context = Pointers.empty();

            @Override
            public DamageSource.Builder withCausingEntity(Entity entity) {
                causing = entity;
                return this;
            }

            @Override
            public DamageSource.Builder withDirectEntity(Entity entity) {
                direct = entity;
                return this;
            }

            @Override
            public DamageSource.Builder withDamageLocation(Location at) {
                location = at == null ? null : at.clone();
                return this;
            }

            @Override
            public DamageSource.Builder withDamageContext(Consumer<Pointers.Builder> builder) {
                Pointers.Builder b = Pointers.builder();
                builder.accept(b);
                context = b.build();
                return this;
            }

            @Override
            public DamageSource build() {
                return new VDamageSource(type, causing, direct != null ? direct : causing, location, context);
            }
        };
    }

    @Override
    public io.papermc.paper.world.damagesource.CombatEntry createCombatEntry(
            org.bukkit.entity.LivingEntity entity, DamageSource source, float damage) {
        return VEntityCombat.create(entity, source, damage);
    }

    @Override
    public io.papermc.paper.world.damagesource.CombatEntry createCombatEntry(
            DamageSource source,
            float damage,
            io.papermc.paper.world.damagesource.FallLocationType fallLocationType,
            float fallDistance) {
        return VEntityCombat.create(source, damage, fallLocationType, fallDistance);
    }

    @Override
    public org.bukkit.inventory.ItemStack deserializeItem(byte[] data) {
        return VItemStack.fromBytes(data);
    }

    @Override
    public org.bukkit.block.Biome constructLegacyCustomBiome() {
        return org.openbukkit.registry.KeyedStandIn.create(
                org.bukkit.block.Biome.class, org.bukkit.NamespacedKey.minecraft("custom"), "biome");
    }

    @Override
    public org.bukkit.inventory.ItemStack createEmptyStack() {
        return VItemStack.empty();
    }

    @Override
    public ComponentFlattener componentFlattener() {
        return ComponentFlattener.basic();
    }

    /** The type of a key; as in Mojang's registry the pig for an unknown one. */
    private static EntityType entityType(org.bukkit.NamespacedKey key) {
        EntityType type = org.bukkit.Registry.ENTITY_TYPE.get(key);
        if (!EntityDefaults.known(EntityType.PLAYER)) {
            throw new UnsupportedOperationException(
                    "Open Bukkit Layer: the server does not give the default attributes of entity types");
        }
        return type == null ? EntityType.PIG : type;
    }

    @Override
    public boolean hasDefaultEntityAttributes(org.bukkit.NamespacedKey key) {
        return EntityDefaults.known(entityType(key));
    }

    @Override
    public org.bukkit.attribute.Attributable getDefaultEntityAttributes(org.bukkit.NamespacedKey key) {
        return new VDefaultAttributes(entityType(key));
    }

    @Override
    @SuppressWarnings("deprecation")
    public String getTranslationKey(EntityType type) {
        return type.getKey() == null
                ? null
                : "entity.minecraft." + type.getKey().getKey();
    }

    /** A damage source built by a plugin. */
    static final class VDamageSource extends org.bukkit.craftbukkit.damage.CraftDamageSource {
        VDamageSource(DamageType type, Entity causing, Entity direct, Location location, Pointers context) {
            super(type, causing, direct, location, context);
        }
    }
}

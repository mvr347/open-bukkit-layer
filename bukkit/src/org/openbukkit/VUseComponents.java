// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import io.papermc.paper.block.BlockPredicate;
import io.papermc.paper.datacomponent.item.AttackRange;
import io.papermc.paper.datacomponent.item.BlockItemDataProperties;
import io.papermc.paper.datacomponent.item.BlocksAttacks;
import io.papermc.paper.datacomponent.item.Consumable;
import io.papermc.paper.datacomponent.item.DamageResistant;
import io.papermc.paper.datacomponent.item.DeathProtection;
import io.papermc.paper.datacomponent.item.Enchantable;
import io.papermc.paper.datacomponent.item.ItemAdventurePredicate;
import io.papermc.paper.datacomponent.item.ItemAttributeModifiers;
import io.papermc.paper.datacomponent.item.JukeboxPlayable;
import io.papermc.paper.datacomponent.item.KineticWeapon;
import io.papermc.paper.datacomponent.item.MapDecorations;
import io.papermc.paper.datacomponent.item.MapId;
import io.papermc.paper.datacomponent.item.MobVisibility;
import io.papermc.paper.datacomponent.item.OminousBottleAmplifier;
import io.papermc.paper.datacomponent.item.PiercingWeapon;
import io.papermc.paper.datacomponent.item.Repairable;
import io.papermc.paper.datacomponent.item.SignText;
import io.papermc.paper.datacomponent.item.SulfurCubeContent;
import io.papermc.paper.datacomponent.item.SuspiciousStewEffects;
import io.papermc.paper.datacomponent.item.SwingAnimation;
import io.papermc.paper.datacomponent.item.Tool;
import io.papermc.paper.datacomponent.item.UseEffects;
import io.papermc.paper.datacomponent.item.UseRemainder;
import io.papermc.paper.datacomponent.item.VillagerFood;
import io.papermc.paper.datacomponent.item.attribute.AttributeModifierDisplay;
import io.papermc.paper.datacomponent.item.blocksattacks.DamageReduction;
import io.papermc.paper.datacomponent.item.blocksattacks.ItemDamageFunction;
import io.papermc.paper.datacomponent.item.consumable.ConsumeEffect;
import io.papermc.paper.datacomponent.item.consumable.ItemUseAnimation;
import io.papermc.paper.potion.SuspiciousEffectEntry;
import io.papermc.paper.registry.RegistryKey;
import io.papermc.paper.registry.TypedKey;
import io.papermc.paper.registry.set.RegistryKeySet;
import io.papermc.paper.registry.set.RegistrySet;
import io.papermc.paper.registry.tag.Tag;
import io.papermc.paper.registry.tag.TagKey;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.ComponentLike;
import net.kyori.adventure.util.TriState;
import org.bukkit.Bukkit;
import org.bukkit.DyeColor;
import org.bukkit.JukeboxSong;
import org.bukkit.Keyed;
import org.bukkit.NamespacedKey;
import org.bukkit.Registry;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeModifier;
import org.bukkit.block.BlockType;
import org.bukkit.block.data.BlockData;
import org.bukkit.damage.DamageType;
import org.bukkit.entity.EntityType;
import org.bukkit.inventory.EquipmentSlotGroup;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.ItemType;
import org.bukkit.map.MapCursor;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.openbukkit.registry.SoundHolders;

/**
 * Paper's data component values for using items (consumables, tools, weapons, blocking, reach,
 * attribute modifiers, adventure predicates, maps, signs and the small number components) and
 * their conversion from and to Vanilla's components (parsed SNBT), for {@link VComponents}.
 */
public final class VUseComponents {
    private VUseComponents() {}

    private static final String EAT_SOUND = "minecraft:entity.generic.eat";

    // ----- Reading helpers

    static List<?> list(Object v) {
        return v instanceof List<?> l
                ? l
                : v instanceof int[] a ? java.util.Arrays.stream(a).boxed().toList() : List.of();
    }

    /** A value that is either one entry or a list of them. */
    static List<?> oneOrList(Object v) {
        return v == null ? List.of() : v instanceof List<?> l ? l : List.of(v);
    }

    static Map<?, ?> map(Object v) {
        return v instanceof Map<?, ?> m ? m : Map.of();
    }

    static boolean flag(Object v, boolean fallback) {
        return v instanceof Boolean b ? b : v instanceof Number n ? n.intValue() != 0 : fallback;
    }

    static float number(Object v, float fallback) {
        return v instanceof Number n ? n.floatValue() : fallback;
    }

    static int integer(Object v, int fallback) {
        return v instanceof Number n ? n.intValue() : fallback;
    }

    /** A sound event ({@code "id"} or {@code {sound_id, range}}). */
    private static org.bukkit.Sound sound(Object v) {
        return SoundHolders.read(v);
    }

    private static void put(Map<String, Object> m, String key, org.bukkit.Sound value) {
        if (value != null) {
            m.put(key, SoundHolders.write(value));
        }
    }

    static <T extends Keyed> T registered(Registry<T> registry, Object id) {
        NamespacedKey k = id == null ? null : NamespacedKey.fromString(String.valueOf(id));
        return k == null ? null : registry.get(k);
    }

    // ----- Holder sets

    /** A tag of a registry as Paper's {@link Tag}; its entries come from the server's tag. */
    public record TagSet<T extends Keyed>(TagKey<T> tagKey) implements Tag<T> {
        @Override
        public RegistryKey<T> registryKey() {
            return tagKey.registryKey();
        }

        @Override
        public Collection<TypedKey<T>> values() {
            List<TypedKey<T>> out = new ArrayList<>();
            for (String id : org.openbukkit.registry.VTag.members(
                    registryKey().key().asString(), tagKey.key().asString())) {
                out.add(TypedKey.create(registryKey(), Key.key(id)));
            }
            return out;
        }

        @Override
        public Collection<T> resolve() {
            return resolve(
                    io.papermc.paper.registry.RegistryAccess.registryAccess().getRegistry(registryKey()));
        }

        @Override
        public Collection<T> resolve(Registry<T> registry) {
            List<T> out = new ArrayList<>();
            for (TypedKey<T> k : values()) {
                T v = registry.get(k.key());
                if (v != null) {
                    out.add(v);
                }
            }
            return out;
        }

        @Override
        public boolean contains(TypedKey<T> key) {
            return values().contains(key);
        }
    }

    /** A holder set ({@code "#tag"}, {@code "id"} or {@code ["id", ...]}) of a registry. */
    static <T extends Keyed> RegistryKeySet<T> keySet(Object v, RegistryKey<T> registry) {
        if (v instanceof String s && s.startsWith("#")) {
            return new TagSet<>(TagKey.create(registry, Key.key(s.substring(1))));
        }
        List<TypedKey<T>> keys = new ArrayList<>();
        oneOrList(v).forEach(x -> keys.add(TypedKey.create(registry, Key.key(String.valueOf(x)))));
        return RegistrySet.keySet(registry, keys);
    }

    static Object keySetNbt(RegistryKeySet<?> set) {
        if (set instanceof Tag<?> t) {
            return "#" + t.tagKey().key().asString();
        }
        List<Object> ids = new ArrayList<>();
        set.values().forEach(k -> ids.add(k.key().asString()));
        return ids;
    }

    /** A holder set Vanilla only takes as a tag ({@code bypassed_by}, {@code damage_resistant}). */
    private static String tagNbt(RegistryKeySet<?> set, String what) {
        if (!(set instanceof Tag<?> t)) {
            throw new IllegalArgumentException(what + " must be a tag");
        }
        return "#" + t.tagKey().key().asString();
    }

    // ----- Consume effects

    static ConsumeEffect consumeEffect(Map<?, ?> m) {
        return switch (String.valueOf(m.get("type")).replace("minecraft:", "")) {
            case "apply_effects" -> {
                List<PotionEffect> effects = new ArrayList<>();
                oneOrList(m.get("effects")).forEach(x -> {
                    PotionEffect e = VComponents.effect(map(x));
                    if (e != null) {
                        effects.add(e);
                    }
                });
                yield new ApplyEffects(List.copyOf(effects), number(m.get("probability"), 1));
            }
            case "remove_effects" -> new RemoveEffects(keySet(m.get("effects"), RegistryKey.MOB_EFFECT));
            case "clear_all_effects" -> ClearEffects.INSTANCE;
            case "teleport_randomly" ->
                new Teleport(number(m.get("diameter"), 16), flag(m.get("directional_particles"), true));
            case "play_sound" -> new PlaySound(sound(m.get("sound")));
            default -> null;
        };
    }

    static Map<String, Object> consumeEffectNbt(ConsumeEffect effect) {
        Map<String, Object> m = new LinkedHashMap<>();
        switch (effect) {
            case ConsumeEffect.ApplyStatusEffects a -> {
                m.put("type", "minecraft:apply_effects");
                List<Object> l = new ArrayList<>();
                a.effects().forEach(e -> l.add(VComponents.effectNbt(e)));
                m.put("effects", l);
                m.put("probability", a.probability());
            }
            case ConsumeEffect.RemoveStatusEffects r -> {
                m.put("type", "minecraft:remove_effects");
                m.put("effects", keySetNbt(r.removeEffects()));
            }
            case ConsumeEffect.ClearAllStatusEffects c -> m.put("type", "minecraft:clear_all_effects");
            case ConsumeEffect.TeleportRandomly t -> {
                m.put("type", "minecraft:teleport_randomly");
                m.put("diameter", t.diameter());
                m.put("directional_particles", t.directionalParticles());
            }
            case ConsumeEffect.PlaySound p -> {
                m.put("type", "minecraft:play_sound");
                m.put("sound", SoundHolders.write(p.sound()));
            }
            default -> throw new IllegalArgumentException("Unknown consume effect " + effect);
        }
        return m;
    }

    private static List<ConsumeEffect> consumeEffects(Object v) {
        List<ConsumeEffect> out = new ArrayList<>();
        list(v).forEach(x -> {
            ConsumeEffect e = consumeEffect(map(x));
            if (e != null) {
                out.add(e);
            }
        });
        return List.copyOf(out);
    }

    private static List<Object> consumeEffectsNbt(List<ConsumeEffect> effects) {
        List<Object> l = new ArrayList<>();
        effects.forEach(e -> l.add(consumeEffectNbt(e)));
        return l;
    }

    public record ApplyEffects(List<PotionEffect> effects, float probability)
            implements ConsumeEffect.ApplyStatusEffects {}

    public record RemoveEffects(RegistryKeySet<PotionEffectType> removeEffects)
            implements ConsumeEffect.RemoveStatusEffects {}

    public enum ClearEffects implements ConsumeEffect.ClearAllStatusEffects {
        INSTANCE
    }

    public record Teleport(float diameter, boolean directionalParticles) implements ConsumeEffect.TeleportRandomly {}

    public record PlaySound(org.bukkit.Sound sound) implements ConsumeEffect.PlaySound {}

    // ----- Reading

    /** The API value of a component of one of these types (parsed SNBT); null for another type. */
    static Object read(Class<?> c, Object v) {
        Map<?, ?> m = map(v);
        if (c == Consumable.class) {
            ItemUseAnimation animation = ItemUseAnimation.EAT;
            if (m.get("animation") != null) {
                animation = ItemUseAnimation.valueOf(
                        String.valueOf(m.get("animation")).toUpperCase(Locale.ROOT));
            }
            org.bukkit.Sound s = sound(m.get("sound"));
            return new Cons(
                    number(m.get("consume_seconds"), 1.6f),
                    animation,
                    s,
                    flag(m.get("has_consume_particles"), true),
                    consumeEffects(m.get("on_consume_effects")));
        }
        if (c == DeathProtection.class) {
            return new Death(consumeEffects(m.get("death_effects")));
        }
        if (c == Tool.class) {
            List<Tool.Rule> rules = new ArrayList<>();
            list(m.get("rules")).forEach(x -> {
                Map<?, ?> r = map(x);
                TriState drops = r.containsKey("correct_for_drops")
                        ? TriState.byBoolean(flag(r.get("correct_for_drops"), false))
                        : TriState.NOT_SET;
                rules.add(new Rule(
                        keySet(r.get("blocks"), RegistryKey.BLOCK),
                        r.get("speed") instanceof Number n ? n.floatValue() : null,
                        drops));
            });
            return new ToolValue(
                    number(m.get("default_mining_speed"), 1),
                    integer(m.get("damage_per_block"), 1),
                    List.copyOf(rules),
                    flag(m.get("can_destroy_blocks_in_creative"), true));
        }
        if (c == BlocksAttacks.class) {
            return blocksAttacks(m);
        }
        if (c == KineticWeapon.class) {
            return new Kinetic(
                    integer(m.get("contact_cooldown_ticks"), 10),
                    integer(m.get("delay_ticks"), 0),
                    condition(m.get("dismount_conditions")),
                    condition(m.get("knockback_conditions")),
                    condition(m.get("damage_conditions")),
                    number(m.get("forward_movement"), 0),
                    number(m.get("damage_multiplier"), 1),
                    sound(m.get("sound")),
                    sound(m.get("hit_sound")));
        }
        if (c == PiercingWeapon.class) {
            return new Piercing(
                    flag(m.get("deals_knockback"), true),
                    flag(m.get("dismounts"), false),
                    sound(m.get("sound")),
                    sound(m.get("hit_sound")));
        }
        if (c == AttackRange.class) {
            return new Range(
                    number(m.get("min_reach"), 0),
                    number(m.get("max_reach"), 3),
                    number(m.get("min_creative_reach"), 0),
                    number(m.get("max_creative_reach"), 5),
                    number(m.get("hitbox_margin"), 0.3f),
                    number(m.get("mob_factor"), 1));
        }
        if (c == SwingAnimation.class) {
            SwingAnimation.Animation type = m.get("type") == null
                    ? SwingAnimation.Animation.WHACK
                    : SwingAnimation.Animation.valueOf(
                            String.valueOf(m.get("type")).toUpperCase(Locale.ROOT));
            return new Swing(type, integer(m.get("duration"), 6));
        }
        if (c == UseEffects.class) {
            return new Use(
                    flag(m.get("can_sprint"), false),
                    flag(m.get("interact_vibrations"), true),
                    number(m.get("speed_multiplier"), 0.2f));
        }
        if (c == DamageResistant.class) {
            return new Resistant(keySet(m.get("types"), RegistryKey.DAMAGE_TYPE));
        }
        if (c == Enchantable.class) {
            return new EnchantableValue(integer(m.get("value"), 1));
        }
        if (c == Repairable.class) {
            return new RepairableValue(keySet(m.get("items"), RegistryKey.ITEM));
        }
        if (c == MobVisibility.class) {
            return new Visibility(
                    keySet(m.get("targeting_entity_types"), RegistryKey.ENTITY_TYPE), number(m.get("visibility"), 0));
        }
        if (c == VillagerFood.class) {
            return new Food(integer(m.get("nutrition"), 0));
        }
        return VSimpleComponents.readSimple(c, v);
    }

    private static KineticWeapon.Condition condition(Object v) {
        if (!(v instanceof Map<?, ?> m)) {
            return null;
        }
        return new Condition(
                integer(m.get("max_duration_ticks"), 0),
                number(m.get("min_speed"), 0),
                number(m.get("min_relative_speed"), 0));
    }

    private static Blocking blocksAttacks(Map<?, ?> m) {
        List<DamageReduction> reductions = new ArrayList<>();
        if (m.containsKey("damage_reductions")) {
            list(m.get("damage_reductions")).forEach(x -> {
                Map<?, ?> r = map(x);
                reductions.add(new Reduction(
                        r.containsKey("type") ? keySet(r.get("type"), RegistryKey.DAMAGE_TYPE) : null,
                        number(r.get("horizontal_blocking_angle"), 90),
                        number(r.get("base"), 0),
                        number(r.get("factor"), 0)));
            });
        } else {
            reductions.add(new Reduction(null, 90, 0, 1));
        }
        DamageFunction damage = new DamageFunction(1, 0, 1);
        if (m.get("item_damage") instanceof Map<?, ?> d) {
            damage = new DamageFunction(
                    number(d.get("threshold"), 0), number(d.get("base"), 0), number(d.get("factor"), 0));
        }
        return new Blocking(
                number(m.get("block_delay_seconds"), 0),
                number(m.get("disable_cooldown_scale"), 1),
                List.copyOf(reductions),
                damage,
                m.containsKey("bypassed_by") ? keySet(m.get("bypassed_by"), RegistryKey.DAMAGE_TYPE) : null,
                sound(m.get("block_sound")),
                sound(m.get("disabled_sound")));
    }

    // ----- Writing

    /** The component (parsed SNBT) of one of these values; null for another value. */
    static Object write(Object value) {
        Map<String, Object> m = new LinkedHashMap<>();
        switch (value) {
            case Consumable c -> {
                m.put("consume_seconds", c.consumeSeconds());
                m.put("animation", c.animation().name().toLowerCase(Locale.ROOT));
                put(m, "sound", c.sound());
                m.put("has_consume_particles", c.hasConsumeParticles());
                m.put("on_consume_effects", consumeEffectsNbt(c.consumeEffects()));
            }
            case DeathProtection d -> m.put("death_effects", consumeEffectsNbt(d.deathEffects()));
            case Tool t -> {
                List<Object> rules = new ArrayList<>();
                for (Tool.Rule r : t.rules()) {
                    Map<String, Object> x = new LinkedHashMap<>();
                    x.put("blocks", keySetNbt(r.blocks()));
                    if (r.speed() != null) {
                        x.put("speed", r.speed());
                    }
                    if (r.correctForDrops() != TriState.NOT_SET) {
                        x.put("correct_for_drops", r.correctForDrops() == TriState.TRUE);
                    }
                    rules.add(x);
                }
                m.put("rules", rules);
                m.put("default_mining_speed", t.defaultMiningSpeed());
                m.put("damage_per_block", t.damagePerBlock());
                m.put("can_destroy_blocks_in_creative", t.canDestroyBlocksInCreative());
            }
            case BlocksAttacks b -> blocksAttacks(b, m);
            case KineticWeapon k -> {
                m.put("contact_cooldown_ticks", k.contactCooldownTicks());
                m.put("delay_ticks", k.delayTicks());
                putCondition(m, "dismount_conditions", k.dismountConditions());
                putCondition(m, "knockback_conditions", k.knockbackConditions());
                putCondition(m, "damage_conditions", k.damageConditions());
                m.put("forward_movement", k.forwardMovement());
                m.put("damage_multiplier", k.damageMultiplier());
                put(m, "sound", k.sound());
                put(m, "hit_sound", k.hitSound());
            }
            case PiercingWeapon p -> {
                m.put("deals_knockback", p.dealsKnockback());
                m.put("dismounts", p.dismounts());
                put(m, "sound", p.sound());
                put(m, "hit_sound", p.hitSound());
            }
            case AttackRange r -> {
                m.put("min_reach", r.minReach());
                m.put("max_reach", r.maxReach());
                m.put("min_creative_reach", r.minCreativeReach());
                m.put("max_creative_reach", r.maxCreativeReach());
                m.put("hitbox_margin", r.hitboxMargin());
                m.put("mob_factor", r.mobFactor());
            }
            case SwingAnimation s -> {
                m.put("type", s.type().name().toLowerCase(Locale.ROOT));
                m.put("duration", s.duration());
            }
            case UseEffects u -> {
                m.put("can_sprint", u.canSprint());
                m.put("interact_vibrations", u.interactVibrations());
                m.put("speed_multiplier", u.speedMultiplier());
            }
            case DamageResistant d -> m.put("types", tagNbt(d.types(), "DamageResistant types"));
            case Enchantable e -> m.put("value", e.value());
            case Repairable r -> m.put("items", keySetNbt(r.types()));
            case MobVisibility v -> {
                m.put("targeting_entity_types", keySetNbt(v.targetingEntityTypes()));
                m.put("visibility", v.visibility());
            }
            case VillagerFood f -> m.put("nutrition", f.nutrition());
            default -> {
                return VSimpleComponents.writeSimple(value);
            }
        }
        return m;
    }

    private static void putCondition(Map<String, Object> m, String key, KineticWeapon.Condition c) {
        if (c != null) {
            Map<String, Object> x = new LinkedHashMap<>();
            x.put("max_duration_ticks", c.maxDurationTicks());
            x.put("min_speed", c.minSpeed());
            x.put("min_relative_speed", c.minRelativeSpeed());
            m.put(key, x);
        }
    }

    private static void blocksAttacks(BlocksAttacks b, Map<String, Object> m) {
        m.put("block_delay_seconds", b.blockDelaySeconds());
        m.put("disable_cooldown_scale", b.disableCooldownScale());
        List<Object> reductions = new ArrayList<>();
        for (DamageReduction r : b.damageReductions()) {
            Map<String, Object> x = new LinkedHashMap<>();
            x.put("horizontal_blocking_angle", r.horizontalBlockingAngle());
            if (r.type() != null) {
                x.put("type", keySetNbt(r.type()));
            }
            x.put("base", r.base());
            x.put("factor", r.factor());
            reductions.add(x);
        }
        m.put("damage_reductions", reductions);
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("threshold", b.itemDamage().threshold());
        d.put("base", b.itemDamage().base());
        d.put("factor", b.itemDamage().factor());
        m.put("item_damage", d);
        if (b.bypassedBy() != null) {
            m.put("bypassed_by", tagNbt(b.bypassedBy(), "BlocksAttacks bypassedBy"));
        }
        put(m, "block_sound", b.blockSound());
        put(m, "disabled_sound", b.disableSound());
    }

    // ----- Values

    public record Cons(
            float consumeSeconds,
            ItemUseAnimation animation,
            org.bukkit.Sound sound,
            boolean hasConsumeParticles,
            List<ConsumeEffect> consumeEffects)
            implements Consumable {
        @Override
        public Consumable.Builder toBuilder() {
            return new ConsBuilder(this);
        }
    }

    /** The builder of {@link Cons}. */
    public static final class ConsBuilder implements Consumable.Builder {
        private float seconds;
        private ItemUseAnimation animation;
        private org.bukkit.Sound sound;
        private boolean particles;
        private final List<ConsumeEffect> effects;

        public ConsBuilder(Cons c) {
            seconds = c.consumeSeconds();
            animation = c.animation();
            sound = c.sound();
            particles = c.hasConsumeParticles();
            effects = new ArrayList<>(c.consumeEffects());
        }

        /** A builder with Vanilla's defaults (eating for 1.6 seconds). */
        public ConsBuilder() {
            this(new Cons(1.6f, ItemUseAnimation.EAT, SoundHolders.named(EAT_SOUND), true, List.of()));
        }

        @Override
        public Consumable.Builder consumeSeconds(float s) {
            if (s < 0) {
                throw new IllegalArgumentException("consumeSeconds must be non-negative, was " + s);
            }
            seconds = s;
            return this;
        }

        @Override
        public Consumable.Builder animation(ItemUseAnimation a) {
            animation = java.util.Objects.requireNonNull(a, "animation");
            return this;
        }

        @Override
        public Consumable.Builder sound(org.bukkit.Sound k) {
            sound = k;
            return this;
        }

        @Override
        public Consumable.Builder hasConsumeParticles(boolean b) {
            particles = b;
            return this;
        }

        @Override
        public Consumable.Builder effects(List<ConsumeEffect> l) {
            effects.clear();
            effects.addAll(l);
            return this;
        }

        @Override
        public Consumable.Builder addEffect(ConsumeEffect e) {
            effects.add(e);
            return this;
        }

        @Override
        public Consumable.Builder addEffects(List<ConsumeEffect> l) {
            effects.addAll(l);
            return this;
        }

        @Override
        public Consumable build() {
            return new Cons(seconds, animation, sound, particles, List.copyOf(effects));
        }
    }

    public record Death(List<ConsumeEffect> deathEffects) implements DeathProtection {}

    /** The builder of {@link Death}. */
    public static final class DeathBuilder implements DeathProtection.Builder {
        private final List<ConsumeEffect> effects = new ArrayList<>();

        @Override
        public DeathProtection.Builder addEffect(ConsumeEffect e) {
            effects.add(e);
            return this;
        }

        @Override
        public DeathProtection.Builder addEffects(List<ConsumeEffect> l) {
            effects.addAll(l);
            return this;
        }

        @Override
        public DeathProtection build() {
            return new Death(List.copyOf(effects));
        }
    }

    public record Rule(RegistryKeySet<BlockType> blocks, Float speed, TriState correctForDrops) implements Tool.Rule {}

    public record ToolValue(
            float defaultMiningSpeed, int damagePerBlock, List<Tool.Rule> rules, boolean canDestroyBlocksInCreative)
            implements Tool {}

    /** The builder of {@link ToolValue}. */
    public static final class ToolBuilder implements Tool.Builder {
        private int damage = 1;
        private float speed = 1;
        private boolean creative = true;
        private final List<Tool.Rule> rules = new ArrayList<>();

        @Override
        public Tool.Builder damagePerBlock(int d) {
            if (d < 0) {
                throw new IllegalArgumentException("damagePerBlock must be non-negative, was " + d);
            }
            damage = d;
            return this;
        }

        @Override
        public Tool.Builder defaultMiningSpeed(float s) {
            speed = s;
            return this;
        }

        @Override
        public Tool.Builder addRule(Tool.Rule r) {
            rules.add(r);
            return this;
        }

        @Override
        public Tool.Builder canDestroyBlocksInCreative(boolean b) {
            creative = b;
            return this;
        }

        @Override
        public Tool.Builder addRules(Collection<Tool.Rule> l) {
            rules.addAll(l);
            return this;
        }

        @Override
        public Tool build() {
            return new ToolValue(speed, damage, List.copyOf(rules), creative);
        }
    }

    public record Reduction(RegistryKeySet<DamageType> type, float horizontalBlockingAngle, float base, float factor)
            implements DamageReduction {}

    /** The builder of {@link Reduction}. */
    public static final class ReductionBuilder implements DamageReduction.Builder {
        private RegistryKeySet<DamageType> type;
        private float angle = 90;
        private float base;
        private float factor;

        @Override
        public DamageReduction.Builder type(RegistryKeySet<DamageType> t) {
            type = t;
            return this;
        }

        @Override
        public DamageReduction.Builder horizontalBlockingAngle(float a) {
            if (a <= 0) {
                throw new IllegalArgumentException("horizontalBlockingAngle must be positive, was " + a);
            }
            angle = a;
            return this;
        }

        @Override
        public DamageReduction.Builder base(float b) {
            base = b;
            return this;
        }

        @Override
        public DamageReduction.Builder factor(float f) {
            factor = f;
            return this;
        }

        @Override
        public DamageReduction build() {
            return new Reduction(type, angle, base, factor);
        }
    }

    public record DamageFunction(float threshold, float base, float factor) implements ItemDamageFunction {
        /** Vanilla's rule: nothing below the threshold, else {@code floor(base + factor * damage)}. */
        @Override
        public int damageToApply(float damage) {
            return damage < threshold ? 0 : (int) Math.floor(base + factor * damage);
        }
    }

    /** The builder of {@link DamageFunction}. */
    public static final class DamageFunctionBuilder implements ItemDamageFunction.Builder {
        private float threshold = 1;
        private float base;
        private float factor = 1;

        @Override
        public ItemDamageFunction.Builder threshold(float t) {
            if (t < 0) {
                throw new IllegalArgumentException("threshold must be non-negative, was " + t);
            }
            threshold = t;
            return this;
        }

        @Override
        public ItemDamageFunction.Builder base(float b) {
            base = b;
            return this;
        }

        @Override
        public ItemDamageFunction.Builder factor(float f) {
            factor = f;
            return this;
        }

        @Override
        public ItemDamageFunction build() {
            return new DamageFunction(threshold, base, factor);
        }
    }

    public record Blocking(
            float blockDelaySeconds,
            float disableCooldownScale,
            List<DamageReduction> damageReductions,
            ItemDamageFunction itemDamage,
            RegistryKeySet<DamageType> bypassedBy,
            org.bukkit.Sound blockSound,
            org.bukkit.Sound disableSound)
            implements BlocksAttacks {}

    /** The builder of {@link Blocking}. */
    public static final class BlockingBuilder implements BlocksAttacks.Builder {
        private float delay;
        private float scale = 1;
        private final List<DamageReduction> reductions = new ArrayList<>();
        private ItemDamageFunction damage = new DamageFunction(1, 0, 1);
        private RegistryKeySet<DamageType> bypassed;
        private org.bukkit.Sound blockSound;
        private org.bukkit.Sound disableSound;

        @Override
        public BlocksAttacks.Builder blockDelaySeconds(float s) {
            if (s < 0) {
                throw new IllegalArgumentException("blockDelaySeconds must be non-negative, was " + s);
            }
            delay = s;
            return this;
        }

        @Override
        public BlocksAttacks.Builder disableCooldownScale(float s) {
            if (s < 0) {
                throw new IllegalArgumentException("disableCooldownScale must be non-negative, was " + s);
            }
            scale = s;
            return this;
        }

        @Override
        public BlocksAttacks.Builder addDamageReduction(DamageReduction r) {
            reductions.add(r);
            return this;
        }

        @Override
        public BlocksAttacks.Builder damageReductions(List<DamageReduction> l) {
            reductions.clear();
            reductions.addAll(l);
            return this;
        }

        @Override
        public BlocksAttacks.Builder itemDamage(ItemDamageFunction f) {
            damage = java.util.Objects.requireNonNull(f, "itemDamage");
            return this;
        }

        @Override
        public BlocksAttacks.Builder bypassedBy(RegistryKeySet<DamageType> set) {
            if (set != null && !(set instanceof Tag<?>)) {
                throw new IllegalArgumentException("bypassedBy must be a tag");
            }
            bypassed = set;
            return this;
        }

        @Override
        public BlocksAttacks.Builder blockSound(org.bukkit.Sound k) {
            blockSound = k;
            return this;
        }

        @Override
        public BlocksAttacks.Builder disableSound(org.bukkit.Sound k) {
            disableSound = k;
            return this;
        }

        @Override
        public BlocksAttacks build() {
            return new Blocking(delay, scale, List.copyOf(reductions), damage, bypassed, blockSound, disableSound);
        }
    }

    public record Condition(int maxDurationTicks, float minSpeed, float minRelativeSpeed)
            implements KineticWeapon.Condition {}

    public record Kinetic(
            int contactCooldownTicks,
            int delayTicks,
            KineticWeapon.Condition dismountConditions,
            KineticWeapon.Condition knockbackConditions,
            KineticWeapon.Condition damageConditions,
            float forwardMovement,
            float damageMultiplier,
            org.bukkit.Sound sound,
            org.bukkit.Sound hitSound)
            implements KineticWeapon {}

    /** The builder of {@link Kinetic}. */
    public static final class KineticBuilder implements KineticWeapon.Builder {
        private int cooldown = 10;
        private int delay;
        private KineticWeapon.Condition dismount;
        private KineticWeapon.Condition knockback;
        private KineticWeapon.Condition damage;
        private float forward;
        private float multiplier = 1;
        private org.bukkit.Sound sound;
        private org.bukkit.Sound hitSound;

        @Override
        public KineticWeapon.Builder contactCooldownTicks(int t) {
            if (t < 0) {
                throw new IllegalArgumentException("contactCooldownTicks must be non-negative, was " + t);
            }
            cooldown = t;
            return this;
        }

        @Override
        public KineticWeapon.Builder delayTicks(int t) {
            if (t < 0) {
                throw new IllegalArgumentException("delayTicks must be non-negative, was " + t);
            }
            delay = t;
            return this;
        }

        @Override
        public KineticWeapon.Builder dismountConditions(KineticWeapon.Condition c) {
            dismount = c;
            return this;
        }

        @Override
        public KineticWeapon.Builder knockbackConditions(KineticWeapon.Condition c) {
            knockback = c;
            return this;
        }

        @Override
        public KineticWeapon.Builder damageConditions(KineticWeapon.Condition c) {
            damage = c;
            return this;
        }

        @Override
        public KineticWeapon.Builder forwardMovement(float f) {
            forward = f;
            return this;
        }

        @Override
        public KineticWeapon.Builder damageMultiplier(float f) {
            multiplier = f;
            return this;
        }

        @Override
        public KineticWeapon.Builder sound(org.bukkit.Sound k) {
            sound = k;
            return this;
        }

        @Override
        public KineticWeapon.Builder hitSound(org.bukkit.Sound k) {
            hitSound = k;
            return this;
        }

        @Override
        public KineticWeapon build() {
            return new Kinetic(cooldown, delay, dismount, knockback, damage, forward, multiplier, sound, hitSound);
        }
    }

    public record Piercing(boolean dealsKnockback, boolean dismounts, org.bukkit.Sound sound, org.bukkit.Sound hitSound)
            implements PiercingWeapon {}

    /** The builder of {@link Piercing}. */
    public static final class PiercingBuilder implements PiercingWeapon.Builder {
        private boolean knockback = true;
        private boolean dismounts;
        private org.bukkit.Sound sound;
        private org.bukkit.Sound hitSound;

        @Override
        public PiercingWeapon.Builder dealsKnockback(boolean b) {
            knockback = b;
            return this;
        }

        @Override
        public PiercingWeapon.Builder dismounts(boolean b) {
            dismounts = b;
            return this;
        }

        @Override
        public PiercingWeapon.Builder sound(org.bukkit.Sound k) {
            sound = k;
            return this;
        }

        @Override
        public PiercingWeapon.Builder hitSound(org.bukkit.Sound k) {
            hitSound = k;
            return this;
        }

        @Override
        public PiercingWeapon build() {
            return new Piercing(knockback, dismounts, sound, hitSound);
        }
    }

    public record Range(
            float minReach,
            float maxReach,
            float minCreativeReach,
            float maxCreativeReach,
            float hitboxMargin,
            float mobFactor)
            implements AttackRange {}

    /** The builder of {@link Range}. */
    public static final class RangeBuilder implements AttackRange.Builder {
        private float min;
        private float max = 3;
        private float minCreative;
        private float maxCreative = 5;
        private float margin = 0.3f;
        private float mob = 1;

        private static float check(float v, float max, String what) {
            if (v < 0 || v > max) {
                throw new IllegalArgumentException(what + " must be between 0 and " + max + ", was " + v);
            }
            return v;
        }

        @Override
        public AttackRange.Builder minReach(float v) {
            min = check(v, 64, "minReach");
            return this;
        }

        @Override
        public AttackRange.Builder maxReach(float v) {
            max = check(v, 64, "maxReach");
            return this;
        }

        @Override
        public AttackRange.Builder minCreativeReach(float v) {
            minCreative = check(v, 64, "minCreativeReach");
            return this;
        }

        @Override
        public AttackRange.Builder maxCreativeReach(float v) {
            maxCreative = check(v, 64, "maxCreativeReach");
            return this;
        }

        @Override
        public AttackRange.Builder hitboxMargin(float v) {
            margin = check(v, 1, "hitboxMargin");
            return this;
        }

        @Override
        public AttackRange.Builder mobFactor(float v) {
            mob = check(v, 2, "mobFactor");
            return this;
        }

        @Override
        public AttackRange build() {
            return new Range(min, max, minCreative, maxCreative, margin, mob);
        }
    }

    public record Swing(SwingAnimation.Animation type, int duration) implements SwingAnimation {}

    /** The builder of {@link Swing}. */
    public static final class SwingBuilder implements SwingAnimation.Builder {
        private SwingAnimation.Animation type = SwingAnimation.Animation.WHACK;
        private int duration = 6;

        @Override
        public SwingAnimation.Builder type(SwingAnimation.Animation a) {
            type = java.util.Objects.requireNonNull(a, "type");
            return this;
        }

        @Override
        public SwingAnimation.Builder duration(int d) {
            if (d <= 0) {
                throw new IllegalArgumentException("duration must be positive, was " + d);
            }
            duration = d;
            return this;
        }

        @Override
        public SwingAnimation build() {
            return new Swing(type, duration);
        }
    }

    public record Use(boolean canSprint, boolean interactVibrations, float speedMultiplier) implements UseEffects {}

    /** The builder of {@link Use}. */
    public static final class UseBuilder implements UseEffects.Builder {
        private boolean sprint;
        private boolean vibrations = true;
        private float speed = 0.2f;

        @Override
        public UseEffects.Builder canSprint(boolean b) {
            sprint = b;
            return this;
        }

        @Override
        public UseEffects.Builder interactVibrations(boolean b) {
            vibrations = b;
            return this;
        }

        @Override
        public UseEffects.Builder speedMultiplier(float f) {
            if (f < 0 || f > 1) {
                throw new IllegalArgumentException("speedMultiplier must be between 0 and 1, was " + f);
            }
            speed = f;
            return this;
        }

        @Override
        public UseEffects build() {
            return new Use(sprint, vibrations, speed);
        }
    }

    public record Resistant(RegistryKeySet<DamageType> types) implements DamageResistant {}

    public record EnchantableValue(int value) implements Enchantable {}

    public record RepairableValue(RegistryKeySet<ItemType> types) implements Repairable {}

    public record Visibility(RegistryKeySet<EntityType> targetingEntityTypes, float visibility)
            implements MobVisibility {}

    public record Food(int nutrition) implements VillagerFood {}

    public record MapIdValue(int id) implements MapId {}

    public record Amplifier(int amplifier) implements OminousBottleAmplifier {}

    public record Remainder(ItemStack transformInto) implements UseRemainder {}

    public record SulfurCube(ItemStack absorbedItem) implements SulfurCubeContent {}

    public record Jukebox(JukeboxSong jukeboxSong) implements JukeboxPlayable {}

    public record Sign(List<Component> lines, DyeColor color, boolean hasGlowingText) implements SignText {
        @Override
        public SignText.Builder toBuilder() {
            return new SignBuilder(this);
        }
    }

    /** The builder of {@link Sign}. */
    public static final class SignBuilder implements SignText.Builder {
        private final Component[] lines = {Component.empty(), Component.empty(), Component.empty(), Component.empty()};
        private DyeColor color = DyeColor.BLACK;
        private boolean glowing;

        public SignBuilder() {}

        public SignBuilder(Sign s) {
            for (int i = 0; i < 4 && i < s.lines().size(); i++) {
                lines[i] = s.lines().get(i);
            }
            color = s.color();
            glowing = s.hasGlowingText();
        }

        @Override
        public SignText.Builder lines(List<? extends ComponentLike> l) {
            if (l.size() > 4) {
                throw new IllegalArgumentException("A sign has 4 lines, got " + l.size());
            }
            for (int i = 0; i < 4; i++) {
                lines[i] = i < l.size() ? l.get(i).asComponent() : Component.empty();
            }
            return this;
        }

        @Override
        public SignText.Builder line(int index, ComponentLike line) {
            if (index < 0 || index > 3) {
                throw new IndexOutOfBoundsException("Sign line " + index + " is not between 0 and 3");
            }
            lines[index] = line.asComponent();
            return this;
        }

        @Override
        public SignText.Builder color(DyeColor c) {
            color = java.util.Objects.requireNonNull(c, "color");
            return this;
        }

        @Override
        public SignText.Builder hasGlowingText(boolean b) {
            glowing = b;
            return this;
        }

        @Override
        public SignText build() {
            return new Sign(List.of(lines), color, glowing);
        }
    }

    public record Adventure(List<BlockPredicate> predicates) implements ItemAdventurePredicate {}

    /** The builder of {@link Adventure}. */
    public static final class AdventureBuilder implements ItemAdventurePredicate.Builder {
        private final List<BlockPredicate> predicates = new ArrayList<>();

        @Override
        public ItemAdventurePredicate.Builder addPredicate(BlockPredicate p) {
            predicates.add(p);
            return this;
        }

        @Override
        public ItemAdventurePredicate.Builder addPredicates(List<BlockPredicate> l) {
            predicates.addAll(l);
            return this;
        }

        @Override
        public ItemAdventurePredicate build() {
            return new Adventure(List.copyOf(predicates));
        }
    }

    public record Stew(List<SuspiciousEffectEntry> effects) implements SuspiciousStewEffects {}

    /** The builder of {@link Stew}. */
    public static final class StewBuilder implements SuspiciousStewEffects.Builder {
        private final List<SuspiciousEffectEntry> effects = new ArrayList<>();

        @Override
        public SuspiciousStewEffects.Builder add(SuspiciousEffectEntry e) {
            effects.add(e);
            return this;
        }

        @Override
        public SuspiciousStewEffects.Builder addAll(Collection<SuspiciousEffectEntry> l) {
            effects.addAll(l);
            return this;
        }

        @Override
        public SuspiciousStewEffects build() {
            return new Stew(List.copyOf(effects));
        }
    }

    public record Decoration(MapCursor.Type type, double x, double z, float rotation)
            implements MapDecorations.DecorationEntry {}

    public record Decorations(Map<String, MapDecorations.DecorationEntry> decorations) implements MapDecorations {
        @Override
        public MapDecorations.DecorationEntry decoration(String id) {
            return decorations.get(id);
        }
    }

    /** The builder of {@link Decorations}. */
    public static final class DecorationsBuilder implements MapDecorations.Builder {
        private final Map<String, MapDecorations.DecorationEntry> entries = new LinkedHashMap<>();

        @Override
        public MapDecorations.Builder put(String id, MapDecorations.DecorationEntry e) {
            entries.put(id, e);
            return this;
        }

        @Override
        public MapDecorations.Builder putAll(Map<String, MapDecorations.DecorationEntry> all) {
            entries.putAll(all);
            return this;
        }

        @Override
        public MapDecorations build() {
            return new Decorations(java.util.Collections.unmodifiableMap(new LinkedHashMap<>(entries)));
        }
    }

    /** The default and the hidden display of an attribute modifier. */
    public enum Display implements AttributeModifierDisplay.Default, AttributeModifierDisplay.Hidden {
        DEFAULT,
        HIDDEN
    }

    public record OverrideDisplay(Component text) implements AttributeModifierDisplay.OverrideText {}

    public record ModifierEntry(Attribute attribute, AttributeModifier modifier, AttributeModifierDisplay display)
            implements ItemAttributeModifiers.Entry {}

    public record Modifiers(List<ItemAttributeModifiers.Entry> modifiers) implements ItemAttributeModifiers {}

    /** The builder of {@link Modifiers}. */
    public static final class ModifiersBuilder implements ItemAttributeModifiers.Builder {
        private final List<ItemAttributeModifiers.Entry> entries = new ArrayList<>();

        @Override
        public ItemAttributeModifiers.Builder addModifier(
                Attribute attribute,
                AttributeModifier modifier,
                EquipmentSlotGroup slot,
                AttributeModifierDisplay display) {
            AttributeModifier m = modifier.getSlotGroup() == slot
                    ? modifier
                    : new AttributeModifier(modifier.getKey(), modifier.getAmount(), modifier.getOperation(), slot);
            entries.add(new ModifierEntry(attribute, m, display));
            return this;
        }

        @Override
        public ItemAttributeModifiers build() {
            return new Modifiers(List.copyOf(entries));
        }
    }

    /** The {@code block_state} properties of a block item. */
    public record BlockStateValue(Map<String, String> properties) implements BlockItemDataProperties {
        @Override
        public BlockData createBlockData(BlockType type) {
            return apply(type.getKey().toString(), new LinkedHashMap<>());
        }

        @Override
        public BlockData applyTo(BlockData data) {
            String s = data.getAsString();
            int open = s.indexOf('[');
            Map<String, String> props = new LinkedHashMap<>();
            if (open >= 0) {
                for (String p : s.substring(open + 1, s.length() - 1).split(",")) {
                    int eq = p.indexOf('=');
                    if (eq > 0) {
                        props.put(p.substring(0, eq), p.substring(eq + 1));
                    }
                }
            }
            return apply(open < 0 ? s : s.substring(0, open), props);
        }

        private static String text(String block, Map<String, String> props) {
            StringBuilder b = new StringBuilder(block);
            if (!props.isEmpty()) {
                b.append('[');
                props.forEach((k, v) -> b.append(k).append('=').append(v).append(','));
                b.setCharAt(b.length() - 1, ']');
            }
            return b.toString();
        }

        /** The block with each property set that it has (Vanilla skips the others). */
        private BlockData apply(String block, Map<String, String> props) {
            BlockData data = Bukkit.createBlockData(text(block, props));
            for (Map.Entry<String, String> e : properties.entrySet()) {
                Map<String, String> next = new LinkedHashMap<>(props);
                next.put(e.getKey(), e.getValue());
                try {
                    data = Bukkit.createBlockData(text(block, next));
                    props = next;
                } catch (IllegalArgumentException skipped) {
                    // not a property of this block: Vanilla leaves it out as well
                }
            }
            return data;
        }
    }
}

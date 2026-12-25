// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import com.destroystokyo.paper.profile.PlayerProfile;
import com.destroystokyo.paper.profile.ProfileProperty;
import io.papermc.paper.datacomponent.DataComponentType;
import io.papermc.paper.datacomponent.DataComponentTypes;
import io.papermc.paper.datacomponent.item.BannerPatternLayers;
import io.papermc.paper.datacomponent.item.CustomModelData;
import io.papermc.paper.datacomponent.item.DyedItemColor;
import io.papermc.paper.datacomponent.item.Fireworks;
import io.papermc.paper.datacomponent.item.ItemArmorTrim;
import io.papermc.paper.datacomponent.item.ItemEnchantments;
import io.papermc.paper.datacomponent.item.ItemLore;
import io.papermc.paper.datacomponent.item.PotionContents;
import io.papermc.paper.datacomponent.item.ResolvableProfile;
import io.papermc.paper.datacomponent.item.TooltipDisplay;
import java.lang.reflect.Field;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.text.Component;
import org.bukkit.Color;
import org.bukkit.DyeColor;
import org.bukkit.FireworkEffect;
import org.bukkit.Keyed;
import org.bukkit.NamespacedKey;
import org.bukkit.Registry;
import org.bukkit.block.banner.Pattern;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.inventory.meta.trim.ArmorTrim;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.potion.PotionType;

/**
 * Paper's data component API on the layer's item stacks: the component values and the conversion
 * between a value and its component as parsed SNBT, Vanilla's form, which is what {@link
 * VItemStack} keeps. Which Java type a component's value has is read from {@link
 * DataComponentTypes}' declarations. The builders are {@code OpenBukkitItemComponents}.
 */
public final class VComponents {
    private VComponents() {}

    // ----- Components of a stack

    /** The component id of a type ({@code minecraft:lore}). */
    static String id(DataComponentType type) {
        return type.getKey().toString();
    }

    /** The registry entry of a component id. */
    static DataComponentType type(String id) {
        NamespacedKey key = NamespacedKey.fromString(id);
        return key == null ? null : Registry.DATA_COMPONENT_TYPE.get(key);
    }

    private static volatile Map<String, Type> valueTypes;

    /** The value type of a component as Paper declares it ({@code Valued<ItemLore>}: ItemLore). */
    private static Type valueType(String id) {
        Map<String, Type> types = valueTypes;
        if (types == null) {
            types = new HashMap<>();
            for (Field f : DataComponentTypes.class.getDeclaredFields()) {
                if (f.getGenericType() instanceof ParameterizedType p) {
                    types.put("minecraft:" + f.getName().toLowerCase(Locale.ROOT), p.getActualTypeArguments()[0]);
                }
            }
            valueTypes = types;
        }
        return types.get(id);
    }

    private static UnsupportedOperationException unsupported(String id) {
        return new UnsupportedOperationException(
                "Open Bukkit Layer: the data component " + id + " is not implemented yet");
    }

    /** The API value of a component (parsed SNBT). */
    static Object read(String id, Object v) {
        Type t = valueType(id);
        Class<?> c = t instanceof Class<?> k ? k : t instanceof ParameterizedType p ? (Class<?>) p.getRawType() : null;
        if (c == null) {
            throw unsupported(id);
        }
        if (c == Integer.class) {
            return ((Number) v).intValue();
        }
        if (c == Float.class) {
            return ((Number) v).floatValue();
        }
        if (c == Boolean.class) {
            return v instanceof Boolean b ? b : ((Number) v).intValue() != 0;
        }
        if (c == Component.class) {
            return VItemMeta.text(v);
        }
        if (c == Key.class) {
            return Key.key(v.toString());
        }
        if (c.isEnum()) {
            for (Object e : c.getEnumConstants()) {
                if (((Enum<?>) e).name().equalsIgnoreCase(v.toString().replace("minecraft:", ""))) {
                    return e;
                }
            }
            return null;
        }
        if (c == FireworkEffect.class) {
            return explosion((Map<?, ?>) v);
        }
        if (c == ItemLore.class) {
            List<Component> lines = new ArrayList<>();
            ((List<?>) v).forEach(x -> lines.add(VItemMeta.text(x)));
            return new Lore(List.copyOf(lines));
        }
        if (c == TooltipDisplay.class) {
            Map<?, ?> m = (Map<?, ?>) v;
            Set<DataComponentType> hidden = new LinkedHashSet<>();
            if (m.get("hidden_components") instanceof List<?> l) {
                l.forEach(x -> {
                    DataComponentType h = type(x.toString());
                    if (h != null) {
                        hidden.add(h);
                    }
                });
            }
            boolean split = m.get("split_lines") == null || flag(m.get("split_lines"));
            return new Tooltip(split, flag(m.get("hide_tooltip")), Set.copyOf(hidden));
        }
        if (c == CustomModelData.class) {
            Map<?, ?> m = (Map<?, ?>) v;
            List<Float> floats = new ArrayList<>();
            List<Boolean> flags = new ArrayList<>();
            List<String> strings = new ArrayList<>();
            List<Color> colors = new ArrayList<>();
            list(m.get("floats")).forEach(x -> floats.add(((Number) x).floatValue()));
            list(m.get("flags")).forEach(x -> flags.add(flag(x)));
            list(m.get("strings")).forEach(x -> strings.add(x.toString()));
            list(m.get("colors")).forEach(x -> colors.add(Color.fromRGB(((Number) x).intValue() & 0xFFFFFF)));
            return new ModelData(List.copyOf(floats), List.copyOf(flags), List.copyOf(strings), List.copyOf(colors));
        }
        if (c == ItemEnchantments.class) {
            Map<Enchantment, Integer> levels = new LinkedHashMap<>();
            Object l = v instanceof Map<?, ?> m && m.get("levels") instanceof Map<?, ?> inner ? inner : v;
            ((Map<?, ?>) l).forEach((k, n) -> {
                Enchantment e = registered(Registry.ENCHANTMENT, k);
                if (e != null) {
                    levels.put(e, ((Number) n).intValue());
                }
            });
            return new Enchants(Map.copyOf(levels));
        }
        if (c == ResolvableProfile.class) {
            return profile(v);
        }
        if (c == DyedItemColor.class) {
            return new Dyed(color(v));
        }
        if (c == Color.class) {
            return color(v);
        }
        if (c == PotionContents.class) {
            return potion(v);
        }
        if (c == Fireworks.class) {
            Map<?, ?> m = (Map<?, ?>) v;
            List<FireworkEffect> effects = new ArrayList<>();
            list(m.get("explosions")).forEach(x -> effects.add(explosion((Map<?, ?>) x)));
            return new Rocket(List.copyOf(effects), m.get("flight_duration") instanceof Number n ? n.intValue() : 0);
        }
        if (c == BannerPatternLayers.class) {
            List<Pattern> patterns = new ArrayList<>();
            for (Object x : list(v)) {
                Map<?, ?> m = (Map<?, ?>) x;
                var pattern = registered(Registry.BANNER_PATTERN, m.get("pattern"));
                if (pattern != null) {
                    patterns.add(new Pattern(dye(m.get("color")), pattern));
                }
            }
            return new Banner(List.copyOf(patterns));
        }
        if (c == ItemArmorTrim.class) {
            Map<?, ?> m = (Map<?, ?>) v;
            return new Trim(new ArmorTrim(
                    registered(Registry.TRIM_MATERIAL, m.get("material")),
                    registered(Registry.TRIM_PATTERN, m.get("pattern"))));
        }
        Object more = VMoreComponents.read(c, v);
        if (more == null) {
            more = VUseComponents.read(c, v);
        }
        if (more != null) {
            return more;
        }
        throw unsupported(id);
    }

    /** The component (parsed SNBT) of an API value. */
    static Object write(String id, Object value) {
        return switch (value) {
            case Integer n -> n;
            case Float n -> n;
            case Boolean b -> b;
            case Component text -> VItemMeta.snbtText(text);
            case Key key -> key.asString();
            case DyeColor dye -> dye.name().toLowerCase(Locale.ROOT);
            case Enum<?> e -> e.name().toLowerCase(Locale.ROOT);
            case FireworkEffect e -> explosion(e);
            case ItemLore lore -> {
                List<Object> l = new ArrayList<>();
                lore.lines().forEach(x -> l.add(VItemMeta.snbtText(x)));
                yield l;
            }
            case TooltipDisplay t -> {
                Map<String, Object> m = new LinkedHashMap<>();
                if (!t.splitLines()) {
                    m.put("split_lines", false);
                }
                if (t.hideTooltip()) {
                    m.put("hide_tooltip", true);
                }
                if (!t.hiddenComponents().isEmpty()) {
                    List<Object> l = new ArrayList<>();
                    t.hiddenComponents().forEach(h -> l.add(id(h)));
                    m.put("hidden_components", l);
                }
                yield m;
            }
            case CustomModelData d -> {
                Map<String, Object> m = new LinkedHashMap<>();
                putList(m, "floats", new ArrayList<>(d.floats()));
                putList(m, "flags", new ArrayList<>(d.flags()));
                putList(m, "strings", new ArrayList<>(d.strings()));
                List<Object> colors = new ArrayList<>();
                d.colors().forEach(x -> colors.add(x.asRGB()));
                putList(m, "colors", colors);
                yield m;
            }
            case ItemEnchantments e -> {
                Map<String, Object> m = new LinkedHashMap<>();
                e.enchantments().forEach((k, n) -> m.put(k.getKey().toString(), n));
                yield m;
            }
            case ResolvableProfile p -> profile(p);
            case DyedItemColor d -> d.color().asRGB();
            case Color col -> col.asRGB();
            case PotionContents p -> potion(p);
            case Fireworks f -> {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("flight_duration", (byte) f.flightDuration());
                List<Object> l = new ArrayList<>();
                f.effects().forEach(e -> l.add(explosion(e)));
                putList(m, "explosions", l);
                yield m;
            }
            case BannerPatternLayers b -> {
                List<Object> l = new ArrayList<>();
                for (Pattern p : b.patterns()) {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("pattern", p.getPattern().getKey().toString());
                    m.put("color", p.getColor().name().toLowerCase(Locale.ROOT));
                    l.add(m);
                }
                yield l;
            }
            case ItemArmorTrim t -> {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("material", t.armorTrim().getMaterial().getKey().toString());
                m.put("pattern", t.armorTrim().getPattern().getKey().toString());
                yield m;
            }
            default -> {
                Object more = VMoreComponents.write(value);
                if (more == null) {
                    more = VUseComponents.write(value);
                }
                if (more == null) {
                    throw unsupported(id);
                }
                yield more;
            }
        };
    }

    private static void putList(Map<String, Object> m, String key, List<Object> l) {
        if (!l.isEmpty()) {
            m.put(key, l);
        }
    }

    private static List<?> list(Object v) {
        return v instanceof List<?> l
                ? l
                : v instanceof int[] a ? java.util.Arrays.stream(a).boxed().toList() : List.of();
    }

    private static boolean flag(Object v) {
        return Boolean.TRUE.equals(v) || (v instanceof Number n && n.intValue() != 0);
    }

    private static Color color(Object v) {
        int rgb = v instanceof Map<?, ?> m ? ((Number) m.get("rgb")).intValue() : ((Number) v).intValue();
        return Color.fromRGB(rgb & 0xFFFFFF);
    }

    private static DyeColor dye(Object v) {
        try {
            return DyeColor.valueOf(String.valueOf(v).toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            return DyeColor.WHITE;
        }
    }

    private static <T extends Keyed> T registered(Registry<T> registry, Object id) {
        NamespacedKey key = id == null ? null : NamespacedKey.fromString(id.toString());
        return key == null ? null : registry.get(key);
    }

    // ----- Fireworks

    private static FireworkEffect explosion(Map<?, ?> m) {
        FireworkEffect.Type shape = FireworkEffect.Type.NAMES.value(String.valueOf(m.get("shape")));
        FireworkEffect.Builder b = FireworkEffect.builder()
                .with(shape == null ? FireworkEffect.Type.BALL : shape)
                .flicker(flag(m.get("has_twinkle")))
                .trail(flag(m.get("has_trail")));
        list(m.get("colors")).forEach(x -> b.withColor(Color.fromRGB(((Number) x).intValue() & 0xFFFFFF)));
        list(m.get("fade_colors")).forEach(x -> b.withFade(Color.fromRGB(((Number) x).intValue() & 0xFFFFFF)));
        return b.build();
    }

    private static Map<String, Object> explosion(FireworkEffect e) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("shape", FireworkEffect.Type.NAMES.key(e.getType()));
        m.put("colors", e.getColors().stream().mapToInt(Color::asRGB).toArray());
        m.put("fade_colors", e.getFadeColors().stream().mapToInt(Color::asRGB).toArray());
        m.put("has_trail", e.hasTrail());
        m.put("has_twinkle", e.hasFlicker());
        return m;
    }

    // ----- Potions (also PotionMeta's form)

    static Potion potion(Object v) {
        if (v instanceof String id) {
            return new Potion(registered(Registry.POTION, id), null, List.of(), null);
        }
        Map<?, ?> m = (Map<?, ?>) v;
        List<PotionEffect> effects = new ArrayList<>();
        for (Object x : list(m.get("custom_effects"))) {
            PotionEffect e = effect((Map<?, ?>) x);
            if (e != null) {
                effects.add(e);
            }
        }
        return new Potion(
                registered(Registry.POTION, m.get("potion")),
                m.get("custom_color") instanceof Number n ? Color.fromRGB(n.intValue() & 0xFFFFFF) : null,
                List.copyOf(effects),
                m.get("custom_name") instanceof String s ? s : null);
    }

    /** A mob effect instance ({@code {id, amplifier, duration, ...}}); null for an unknown effect. */
    static PotionEffect effect(Map<?, ?> e) {
        PotionEffectType type = registered(Registry.MOB_EFFECT, e.get("id"));
        if (type == null) {
            return null;
        }
        boolean particles = !e.containsKey("show_particles") || flag(e.get("show_particles"));
        return new PotionEffect(
                type,
                e.get("duration") instanceof Number n ? n.intValue() : 0,
                e.get("amplifier") instanceof Number n ? n.intValue() : 0,
                flag(e.get("ambient")),
                particles,
                e.containsKey("show_icon") ? flag(e.get("show_icon")) : particles);
    }

    static Map<String, Object> effectNbt(PotionEffect e) {
        Map<String, Object> x = new LinkedHashMap<>();
        x.put("id", e.getType().getKey().toString());
        x.put("amplifier", (byte) e.getAmplifier());
        x.put("duration", e.getDuration());
        x.put("ambient", e.isAmbient());
        x.put("show_particles", e.hasParticles());
        x.put("show_icon", e.hasIcon());
        return x;
    }

    static Map<String, Object> potion(PotionContents p) {
        Map<String, Object> m = new LinkedHashMap<>();
        if (p.potion() != null) {
            m.put("potion", p.potion().getKey().toString());
        }
        if (p.customColor() != null) {
            m.put("custom_color", p.customColor().asRGB());
        }
        List<Object> effects = new ArrayList<>();
        for (PotionEffect e : p.customEffects()) {
            effects.add(effectNbt(e));
        }
        putList(m, "custom_effects", effects);
        if (p.customName() != null) {
            m.put("custom_name", p.customName());
        }
        return m;
    }

    // ----- Profiles

    private static Profile profile(Object v) {
        if (v instanceof String name) {
            return new Profile(null, name, List.of(), Skin.EMPTY);
        }
        Map<?, ?> m = (Map<?, ?>) v;
        List<ProfileProperty> props = new ArrayList<>();
        for (Object x : list(m.get("properties"))) {
            Map<?, ?> p = (Map<?, ?>) x;
            props.add(new ProfileProperty(
                    String.valueOf(p.get("name")),
                    String.valueOf(p.get("value")),
                    p.get("signature") instanceof String s ? s : null));
        }
        UUID id = m.get("id") instanceof int[] a && a.length == 4
                ? new UUID((long) a[0] << 32 | (a[1] & 0xffffffffL), (long) a[2] << 32 | (a[3] & 0xffffffffL))
                : null;
        return new Profile(id, m.get("name") instanceof String s ? s : null, List.copyOf(props), skin(m));
    }

    /** The skin patch of a profile component ({@code texture, cape, elytra, model}). */
    private static Skin skin(Map<?, ?> m) {
        org.bukkit.profile.PlayerTextures.SkinModel model = switch (String.valueOf(m.get("model"))) {
            case "slim" -> org.bukkit.profile.PlayerTextures.SkinModel.SLIM;
            case "wide" -> org.bukkit.profile.PlayerTextures.SkinModel.CLASSIC;
            default -> null;
        };
        return new Skin(
                m.get("texture") instanceof String t ? Key.key(t) : null,
                m.get("cape") instanceof String c ? Key.key(c) : null,
                m.get("elytra") instanceof String e ? Key.key(e) : null,
                model);
    }

    private static Map<String, Object> profile(ResolvableProfile p) {
        Map<String, Object> m = new LinkedHashMap<>();
        if (p.name() != null) {
            m.put("name", p.name());
        }
        UUID id = p.uuid();
        if (id != null) {
            m.put("id", new int[] {
                (int) (id.getMostSignificantBits() >> 32),
                (int) id.getMostSignificantBits(),
                (int) (id.getLeastSignificantBits() >> 32),
                (int) id.getLeastSignificantBits()
            });
        }
        List<Object> props = new ArrayList<>();
        for (ProfileProperty prop : p.properties()) {
            Map<String, Object> x = new LinkedHashMap<>();
            x.put("name", prop.getName());
            x.put("value", prop.getValue());
            if (prop.getSignature() != null) {
                x.put("signature", prop.getSignature());
            }
            props.add(x);
        }
        putList(m, "properties", props);
        ResolvableProfile.SkinPatch skin = p.skinPatch();
        if (skin.body() != null) {
            m.put("texture", skin.body().asString());
        }
        if (skin.cape() != null) {
            m.put("cape", skin.cape().asString());
        }
        if (skin.elytra() != null) {
            m.put("elytra", skin.elytra().asString());
        }
        if (skin.model() != null) {
            m.put("model", skin.model() == org.bukkit.profile.PlayerTextures.SkinModel.SLIM ? "slim" : "wide");
        }
        return m;
    }

    // ----- Values

    public record Lore(List<Component> lines) implements ItemLore {
        @Override
        public List<Component> styledLines() {
            return lines;
        }
    }

    public record Tooltip(boolean splitLines, boolean hideTooltip, Set<DataComponentType> hiddenComponents)
            implements TooltipDisplay {}

    public record ModelData(List<Float> floats, List<Boolean> flags, List<String> strings, List<Color> colors)
            implements CustomModelData {}

    public record Enchants(Map<Enchantment, Integer> enchantments) implements ItemEnchantments {}

    public record Dyed(Color color) implements DyedItemColor {}

    public record Rocket(List<FireworkEffect> effects, int flightDuration) implements Fireworks {}

    public record Banner(List<Pattern> patterns) implements BannerPatternLayers {}

    public record Trim(ArmorTrim armorTrim) implements ItemArmorTrim {}

    public record Potion(PotionType potion, Color customColor, List<PotionEffect> customEffects, String customName)
            implements PotionContents {
        @Override
        public List<PotionEffect> allEffects() {
            List<PotionEffect> all = new ArrayList<>(potion == null ? List.of() : potion.getPotionEffects());
            all.addAll(customEffects);
            return all;
        }

        @Override
        public Color computeEffectiveColor() {
            if (customColor != null) {
                return customColor;
            }
            // Vanilla's potion colour: the colours of the effects with particles, weighted by
            // their level; the base potion colour without any
            int r = 0;
            int g = 0;
            int b = 0;
            int total = 0;
            for (PotionEffect e : allEffects()) {
                if (!e.hasParticles()) {
                    continue;
                }
                Color c = e.getType().getColor();
                int weight = e.getAmplifier() + 1;
                r += weight * c.getRed();
                g += weight * c.getGreen();
                b += weight * c.getBlue();
                total += weight;
            }
            return total == 0 ? Color.fromRGB(0x385DC6) : Color.fromRGB(r / total, g / total, b / total);
        }
    }

    public record Skin(Key body, Key cape, Key elytra, org.bukkit.profile.PlayerTextures.SkinModel model)
            implements ResolvableProfile.SkinPatch {
        public static final Skin EMPTY = new Skin(null, null, null, null);
    }

    /** The builder of {@link Skin}. */
    public static final class SkinBuilder implements ResolvableProfile.SkinPatchBuilder {
        private Key body;
        private Key cape;
        private Key elytra;
        private org.bukkit.profile.PlayerTextures.SkinModel model;

        @Override
        public ResolvableProfile.SkinPatchBuilder body(Key k) {
            body = k;
            return this;
        }

        @Override
        public ResolvableProfile.SkinPatchBuilder cape(Key k) {
            cape = k;
            return this;
        }

        @Override
        public ResolvableProfile.SkinPatchBuilder elytra(Key k) {
            elytra = k;
            return this;
        }

        @Override
        public ResolvableProfile.SkinPatchBuilder model(org.bukkit.profile.PlayerTextures.SkinModel m) {
            model = m;
            return this;
        }

        @Override
        public Skin build() {
            return new Skin(body, cape, elytra, model);
        }
    }

    public record Profile(UUID uuid, String name, Collection<ProfileProperty> properties, SkinPatch skinPatch)
            implements ResolvableProfile {
        @Override
        public boolean dynamic() {
            return uuid == null && properties.isEmpty();
        }

        @Override
        public CompletableFuture<PlayerProfile> resolve() {
            PlayerProfile p = VProfile.create(uuid, name);
            p.setProperties(properties);
            return CompletableFuture.completedFuture(p);
        }

        @Override
        public void applySkinToPlayerHeadContents(
                net.kyori.adventure.text.object.PlayerHeadObjectContents.Builder builder) {
            throw new UnsupportedOperationException(
                    "Open Bukkit Layer: ResolvableProfile.applySkinToPlayerHeadContents is not implemented yet");
        }
    }
}

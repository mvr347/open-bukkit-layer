// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import io.papermc.paper.datacomponent.item.BundleContents;
import io.papermc.paper.datacomponent.item.ChargedProjectiles;
import io.papermc.paper.datacomponent.item.Equippable;
import io.papermc.paper.datacomponent.item.FoodProperties;
import io.papermc.paper.datacomponent.item.ItemContainerContents;
import io.papermc.paper.datacomponent.item.LodestoneTracker;
import io.papermc.paper.datacomponent.item.PotDecorations;
import io.papermc.paper.datacomponent.item.SeededContainerLoot;
import io.papermc.paper.datacomponent.item.UseCooldown;
import io.papermc.paper.datacomponent.item.Weapon;
import io.papermc.paper.datacomponent.item.WritableBookContent;
import io.papermc.paper.datacomponent.item.WrittenBookContent;
import io.papermc.paper.registry.RegistryKey;
import io.papermc.paper.registry.TypedKey;
import io.papermc.paper.registry.set.RegistryKeySet;
import io.papermc.paper.registry.set.RegistrySet;
import io.papermc.paper.text.Filtered;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.kyori.adventure.inventory.Book;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.Registry;
import org.bukkit.World;
import org.bukkit.entity.EntityType;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.ItemType;
import org.openbukkit.registry.SoundHolders;

/**
 * More of Paper's data component values (food, cooldowns, weapons, contents, books, lodestones,
 * pot decorations, container loot, equippables) and their conversion from and to Vanilla's
 * components (parsed SNBT), for {@link VComponents}.
 */
public final class VMoreComponents {
    private VMoreComponents() {}

    private static List<?> list(Object v) {
        return v instanceof List<?> l ? l : List.of();
    }

    private static boolean flag(Object v, boolean fallback) {
        return v instanceof Boolean b ? b : v instanceof Number n ? n.intValue() != 0 : fallback;
    }

    private static float number(Object v, float fallback) {
        return v instanceof Number n ? n.floatValue() : fallback;
    }

    private static Key key(Object v) {
        Object id = v instanceof Map<?, ?> m ? m.get("sound_id") : v;
        return id instanceof String s ? Key.key(s) : null;
    }

    /** A filterable value ({@code {raw, filtered}} or the value alone). */
    private static <T> Filtered<T> filtered(Object v, java.util.function.Function<Object, T> read) {
        if (v instanceof Map<?, ?> m && m.containsKey("raw")) {
            T raw = read.apply(m.get("raw"));
            return Filtered.of(raw, m.containsKey("filtered") ? read.apply(m.get("filtered")) : null);
        }
        return Filtered.of(read.apply(v), null);
    }

    private static Object filteredNbt(Filtered<?> f, java.util.function.Function<Object, Object> write) {
        if (f.filtered() == null) {
            return write.apply(f.raw());
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("raw", write.apply(f.raw()));
        m.put("filtered", write.apply(f.filtered()));
        return m;
    }

    /** Vanilla's name of an equipment slot. */
    static String slot(EquipmentSlot s) {
        return switch (s) {
            case HAND -> "mainhand";
            case OFF_HAND -> "offhand";
            default -> s.name().toLowerCase(java.util.Locale.ROOT);
        };
    }

    private static EquipmentSlot slot(Object v) {
        return switch (String.valueOf(v)) {
            case "mainhand" -> EquipmentSlot.HAND;
            case "offhand" -> EquipmentSlot.OFF_HAND;
            default -> EquipmentSlot.valueOf(String.valueOf(v).toUpperCase(java.util.Locale.ROOT));
        };
    }

    /** The API value of a component of one of these types (parsed SNBT); null for another type. */
    static Object read(Class<?> c, Object v) {
        if (c == FoodProperties.class) {
            Map<?, ?> m = (Map<?, ?>) v;
            return new Food(
                    m.get("nutrition") instanceof Number n ? n.intValue() : 0,
                    number(m.get("saturation"), 0),
                    flag(m.get("can_always_eat"), false));
        }
        if (c == UseCooldown.class) {
            Map<?, ?> m = (Map<?, ?>) v;
            return new Cooldown(number(m.get("seconds"), 0), key(m.get("cooldown_group")));
        }
        if (c == Weapon.class) {
            Map<?, ?> m = (Map<?, ?>) v;
            return new WeaponValue(
                    m.get("item_damage_per_attack") instanceof Number n ? n.intValue() : 1,
                    number(m.get("disable_blocking_for_seconds"), 0));
        }
        if (c == ItemContainerContents.class) {
            List<ItemStack> items = new ArrayList<>();
            for (Object o : list(v)) {
                if (o instanceof Map<?, ?> m
                        && m.get("slot") instanceof Number slot
                        && m.get("item") instanceof Map<?, ?> item) {
                    while (items.size() <= slot.intValue()) {
                        items.add(ItemStack.empty());
                    }
                    items.set(slot.intValue(), VItemStack.fromSnbt(Snbt.write(item)));
                }
            }
            return new Container(List.copyOf(items));
        }
        if (c == BundleContents.class) {
            return new Bundle(List.copyOf(VMetaKinds.items(v)));
        }
        if (c == ChargedProjectiles.class) {
            return new Charged(List.copyOf(VMetaKinds.items(v)));
        }
        if (c == LodestoneTracker.class) {
            Map<?, ?> m = (Map<?, ?>) v;
            Location at = null;
            if (m.get("target") instanceof Map<?, ?> t && t.get("pos") instanceof int[] p && p.length == 3) {
                NamespacedKey dim = t.get("dimension") instanceof String d ? NamespacedKey.fromString(d) : null;
                World world = null;
                for (World w : Bukkit.getWorlds()) {
                    if (w.getKey().equals(dim)) {
                        world = w;
                    }
                }
                at = new Location(world, p[0], p[1], p[2]);
            }
            return new Lodestone(at, flag(m.get("tracked"), true));
        }
        if (c == WritableBookContent.class) {
            List<Filtered<String>> pages = new ArrayList<>();
            Object p = v instanceof Map<?, ?> m ? m.get("pages") : null;
            list(p).forEach(x -> pages.add(filtered(x, String::valueOf)));
            return new Writable(List.copyOf(pages));
        }
        if (c == WrittenBookContent.class) {
            Map<?, ?> m = (Map<?, ?>) v;
            List<Filtered<Component>> pages = new ArrayList<>();
            list(m.get("pages")).forEach(x -> pages.add(filtered(x, VItemMeta::text)));
            return new Written(
                    filtered(m.get("title"), String::valueOf),
                    String.valueOf(m.get("author")),
                    m.get("generation") instanceof Number n ? n.intValue() : 0,
                    List.copyOf(pages),
                    flag(m.get("resolved"), false));
        }
        if (c == PotDecorations.class) {
            ItemType[] sides = new ItemType[4];
            List<?> l = list(v);
            for (int i = 0; i < 4 && i < l.size(); i++) {
                NamespacedKey k = NamespacedKey.fromString(String.valueOf(l.get(i)));
                sides[i] = k == null || k.equals(NamespacedKey.minecraft("brick")) ? null : Registry.ITEM.get(k);
            }
            return new Pot(sides[0], sides[1], sides[2], sides[3]);
        }
        if (c == SeededContainerLoot.class) {
            Map<?, ?> m = (Map<?, ?>) v;
            return new Loot(key(m.get("loot_table")), m.get("seed") instanceof Number n ? n.longValue() : 0);
        }
        if (c == Equippable.class) {
            return equippable((Map<?, ?>) v);
        }
        return null;
    }

    private static Equip equippable(Map<?, ?> m) {
        RegistryKeySet<EntityType> allowed = null;
        if (m.containsKey("allowed_entities")) {
            Object set = m.get("allowed_entities");
            if (set instanceof String s && s.startsWith("#")) {
                throw new UnsupportedOperationException(
                        "Open Bukkit Layer: Equippable.allowedEntities of a tag is not implemented yet");
            }
            List<TypedKey<EntityType>> keys = new ArrayList<>();
            (set instanceof String s ? List.of(s) : list(set))
                    .forEach(x -> keys.add(TypedKey.create(RegistryKey.ENTITY_TYPE, String.valueOf(x))));
            allowed = RegistrySet.keySet(RegistryKey.ENTITY_TYPE, keys);
        }
        return new Equip(
                slot(m.get("slot")),
                SoundHolders.read(m.get("equip_sound")),
                key(m.get("asset_id")),
                key(m.get("camera_overlay")),
                allowed,
                flag(m.get("dispensable"), true),
                flag(m.get("swappable"), true),
                flag(m.get("damage_on_hurt"), true),
                flag(m.get("equip_on_interact"), false),
                flag(m.get("can_be_sheared"), false),
                SoundHolders.read(m.get("shearing_sound")));
    }

    /** The component (parsed SNBT) of one of these values; null for another value. */
    static Object write(Object value) {
        return switch (value) {
            case FoodProperties f -> {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("nutrition", f.nutrition());
                m.put("saturation", f.saturation());
                if (f.canAlwaysEat()) {
                    m.put("can_always_eat", true);
                }
                yield m;
            }
            case UseCooldown u -> {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("seconds", u.seconds());
                if (u.cooldownGroup() != null) {
                    m.put("cooldown_group", u.cooldownGroup().asString());
                }
                yield m;
            }
            case Weapon w -> {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("item_damage_per_attack", w.itemDamagePerAttack());
                m.put("disable_blocking_for_seconds", w.disableBlockingForSeconds());
                yield m;
            }
            case ItemContainerContents c -> {
                List<Object> l = new ArrayList<>();
                for (int i = 0; i < c.contents().size(); i++) {
                    ItemStack s = c.contents().get(i);
                    if (s != null && !s.isEmpty()) {
                        Map<String, Object> e = new LinkedHashMap<>();
                        e.put("slot", i);
                        e.put("item", VTileState.itemNbt(s));
                        l.add(e);
                    }
                }
                yield l;
            }
            case BundleContents b -> VMetaKinds.itemsNbt(b.contents());
            case ChargedProjectiles p -> VMetaKinds.itemsNbt(p.projectiles());
            case LodestoneTracker t -> {
                Map<String, Object> m = new LinkedHashMap<>();
                Location l = t.location();
                if (l != null && l.getWorld() != null) {
                    Map<String, Object> target = new LinkedHashMap<>();
                    target.put("dimension", l.getWorld().getKey().toString());
                    target.put("pos", new int[] {l.getBlockX(), l.getBlockY(), l.getBlockZ()});
                    m.put("target", target);
                }
                m.put("tracked", t.tracked());
                yield m;
            }
            case WritableBookContent w -> {
                List<Object> pages = new ArrayList<>();
                w.pages().forEach(p -> pages.add(filteredNbt(p, x -> x)));
                Map<String, Object> m = new LinkedHashMap<>();
                if (!pages.isEmpty()) {
                    m.put("pages", pages);
                }
                yield m;
            }
            case WrittenBookContent w -> {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("title", filteredNbt(w.title(), x -> x));
                m.put("author", w.author());
                if (w.generation() != 0) {
                    m.put("generation", w.generation());
                }
                List<Object> pages = new ArrayList<>();
                w.pages().forEach(p -> pages.add(filteredNbt(p, x -> VItemMeta.snbtText((Component) x))));
                if (!pages.isEmpty()) {
                    m.put("pages", pages);
                }
                if (w.resolved()) {
                    m.put("resolved", true);
                }
                yield m;
            }
            case PotDecorations p -> {
                List<Object> l = new ArrayList<>();
                for (ItemType t : new ItemType[] {p.back(), p.left(), p.right(), p.front()}) {
                    l.add(t == null ? "minecraft:brick" : t.getKey().toString());
                }
                yield l;
            }
            case SeededContainerLoot s -> {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("loot_table", s.lootTable().asString());
                if (s.seed() != 0) {
                    m.put("seed", s.seed());
                }
                yield m;
            }
            case Equippable e -> equippable(e);
            default -> null;
        };
    }

    private static Map<String, Object> equippable(Equippable e) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("slot", slot(e.slot()));
        if (e.equipSound() != null) {
            m.put("equip_sound", SoundHolders.write(e.equipSound()));
        }
        if (e.assetId() != null) {
            m.put("asset_id", e.assetId().asString());
        }
        if (e.cameraOverlay() != null) {
            m.put("camera_overlay", e.cameraOverlay().asString());
        }
        if (e.allowedEntities() != null) {
            if (e.allowedEntities() instanceof io.papermc.paper.registry.tag.Tag<?> t) {
                m.put("allowed_entities", "#" + t.tagKey().key().asString());
            } else {
                List<Object> ids = new ArrayList<>();
                e.allowedEntities().values().forEach(k -> ids.add(k.key().asString()));
                m.put("allowed_entities", ids);
            }
        }
        m.put("dispensable", e.dispensable());
        m.put("swappable", e.swappable());
        m.put("damage_on_hurt", e.damageOnHurt());
        m.put("equip_on_interact", e.equipOnInteract());
        m.put("can_be_sheared", e.canBeSheared());
        if (e.shearSound() != null) {
            m.put("shearing_sound", SoundHolders.write(e.shearSound()));
        }
        return m;
    }

    // ----- Values

    public record Food(int nutrition, float saturation, boolean canAlwaysEat) implements FoodProperties {
        @Override
        public FoodProperties.Builder toBuilder() {
            return new FoodBuilder(nutrition, saturation, canAlwaysEat);
        }
    }

    /** The builder of {@link Food}. */
    public static final class FoodBuilder implements FoodProperties.Builder {
        private int nutrition;
        private float saturation;
        private boolean always;

        public FoodBuilder(int nutrition, float saturation, boolean always) {
            this.nutrition = nutrition;
            this.saturation = saturation;
            this.always = always;
        }

        @Override
        public FoodProperties.Builder canAlwaysEat(boolean b) {
            always = b;
            return this;
        }

        @Override
        public FoodProperties.Builder saturation(float s) {
            saturation = s;
            return this;
        }

        @Override
        public FoodProperties.Builder nutrition(int n) {
            if (n < 0) {
                throw new IllegalArgumentException("nutrition must be non-negative, was " + n);
            }
            nutrition = n;
            return this;
        }

        @Override
        public FoodProperties build() {
            return new Food(nutrition, saturation, always);
        }
    }

    public record Cooldown(float seconds, Key cooldownGroup) implements UseCooldown {}

    public record WeaponValue(int itemDamagePerAttack, float disableBlockingForSeconds) implements Weapon {}

    public record Container(List<ItemStack> contents) implements ItemContainerContents {}

    public record Bundle(List<ItemStack> contents) implements BundleContents {}

    public record Charged(List<ItemStack> projectiles) implements ChargedProjectiles {}

    public record Lodestone(Location location, boolean tracked) implements LodestoneTracker {}

    public record Writable(List<Filtered<String>> pages) implements WritableBookContent {
        @Override
        public Book asBook() {
            List<Component> p = new ArrayList<>();
            pages.forEach(x -> p.add(Component.text(x.raw())));
            return Book.book(Component.empty(), Component.empty(), p);
        }
    }

    public record Written(
            Filtered<String> title, String author, int generation, List<Filtered<Component>> pages, boolean resolved)
            implements WrittenBookContent {
        @Override
        public Book asBook() {
            List<Component> p = new ArrayList<>();
            pages.forEach(x -> p.add(x.raw()));
            return Book.book(Component.text(title.raw()), Component.text(author), p);
        }
    }

    public record Pot(ItemType back, ItemType left, ItemType right, ItemType front) implements PotDecorations {}

    public record Loot(Key lootTable, long seed) implements SeededContainerLoot {}

    public record Equip(
            EquipmentSlot slot,
            org.bukkit.Sound equipSound,
            Key assetId,
            Key cameraOverlay,
            RegistryKeySet<EntityType> allowedEntities,
            boolean dispensable,
            boolean swappable,
            boolean damageOnHurt,
            boolean equipOnInteract,
            boolean canBeSheared,
            org.bukkit.Sound shearSound)
            implements Equippable {
        @Override
        public Equippable.Builder toBuilder() {
            return new EquipBuilder(this);
        }
    }

    /** The builder of {@link Equip}. */
    public static final class EquipBuilder implements Equippable.Builder {
        private final EquipmentSlot slot;
        private org.bukkit.Sound equipSound;
        private Key assetId;
        private Key cameraOverlay;
        private RegistryKeySet<EntityType> allowed;
        private boolean dispensable;
        private boolean swappable;
        private boolean damageOnHurt;
        private boolean equipOnInteract;
        private boolean canBeSheared;
        private org.bukkit.Sound shearSound;

        public EquipBuilder(Equip e) {
            slot = e.slot();
            equipSound = e.equipSound();
            assetId = e.assetId();
            cameraOverlay = e.cameraOverlay();
            allowed = e.allowedEntities();
            dispensable = e.dispensable();
            swappable = e.swappable();
            damageOnHurt = e.damageOnHurt();
            equipOnInteract = e.equipOnInteract();
            canBeSheared = e.canBeSheared();
            shearSound = e.shearSound();
        }

        /** A new equippable of a slot with Vanilla's defaults. */
        public EquipBuilder(EquipmentSlot slot) {
            this(new Equip(
                    slot,
                    SoundHolders.named("minecraft:item.armor.equip_generic"),
                    null,
                    null,
                    null,
                    true,
                    true,
                    true,
                    false,
                    false,
                    SoundHolders.named("minecraft:item.shears.snip")));
        }

        @Override
        public Equippable.Builder equipSound(org.bukkit.Sound k) {
            equipSound = k;
            return this;
        }

        @Override
        public Equippable.Builder assetId(Key k) {
            assetId = k;
            return this;
        }

        @Override
        public Equippable.Builder cameraOverlay(Key k) {
            cameraOverlay = k;
            return this;
        }

        @Override
        public Equippable.Builder allowedEntities(RegistryKeySet<EntityType> set) {
            allowed = set;
            return this;
        }

        @Override
        public Equippable.Builder dispensable(boolean b) {
            dispensable = b;
            return this;
        }

        @Override
        public Equippable.Builder swappable(boolean b) {
            swappable = b;
            return this;
        }

        @Override
        public Equippable.Builder damageOnHurt(boolean b) {
            damageOnHurt = b;
            return this;
        }

        @Override
        public Equippable.Builder equipOnInteract(boolean b) {
            equipOnInteract = b;
            return this;
        }

        @Override
        public Equippable.Builder canBeSheared(boolean b) {
            canBeSheared = b;
            return this;
        }

        @Override
        public Equippable.Builder shearSound(org.bukkit.Sound k) {
            shearSound = k;
            return this;
        }

        @Override
        public Equippable build() {
            return new Equip(
                    slot,
                    equipSound,
                    assetId,
                    cameraOverlay,
                    allowed,
                    dispensable,
                    swappable,
                    damageOnHurt,
                    equipOnInteract,
                    canBeSheared,
                    shearSound);
        }
    }
}

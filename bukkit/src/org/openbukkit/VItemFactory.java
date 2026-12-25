// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import java.util.Locale;
import java.util.function.UnaryOperator;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.HoverEvent;
import org.bukkit.Color;
import org.bukkit.Material;
import org.bukkit.entity.EntityType;
import org.bukkit.inventory.ItemFactory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

/** Item metas and stacks of the server ({@link VItemMeta}, {@link VItemStack}). */
public abstract class VItemFactory implements ItemFactory {
    protected VItemFactory() {}

    @Override
    public ItemMeta getItemMeta(Material material) {
        return material == null || material.isAir() ? null : VItemMeta.create(material);
    }

    @Override
    public boolean isApplicable(ItemMeta meta, ItemStack stack) {
        return stack != null && isApplicable(meta, stack.getType());
    }

    @Override
    public boolean isApplicable(ItemMeta meta, Material material) {
        return meta instanceof VItemMeta && material != null && material.isItem() && !material.isAir();
    }

    @Override
    public boolean equals(ItemMeta meta1, ItemMeta meta2) {
        boolean e1 = meta1 == null || ((VItemMeta) meta1).isEmpty();
        boolean e2 = meta2 == null || ((VItemMeta) meta2).isEmpty();
        return e1 && e2 || (!e1 && !e2 && meta1.equals(meta2));
    }

    @Override
    public ItemMeta asMetaFor(ItemMeta meta, ItemStack stack) {
        return asMetaFor(meta, stack.getType());
    }

    @Override
    public ItemMeta asMetaFor(ItemMeta meta, Material material) {
        if (meta == null) {
            throw new IllegalArgumentException("Meta cannot be null");
        }
        if (material == null || !material.isItem() || material.isAir()) {
            // as Paper: no meta for air or what is no item
            return null;
        }
        VItemMeta m = VItemMeta.create(material);
        m.copyFrom((VItemMeta) meta);
        return m;
    }

    @Override
    public Color getDefaultLeatherColor() {
        return Color.fromRGB(0xA06540);
    }

    /** Reads {@code minecraft:stone}, {@code stone[components]} or SNBT {@code {id:...}}. */
    @Override
    public ItemStack createItemStack(String input) {
        String s = input.strip();
        if (s.startsWith("{")) {
            VItemStack v = VItemStack.fromSnbt(s);
            if (v.isEmpty()) {
                throw new IllegalArgumentException("Could not parse item: " + input);
            }
            return v;
        }
        int bracket = s.indexOf('[');
        String id = (bracket < 0 ? s : s.substring(0, bracket)).toLowerCase(Locale.ROOT);
        if (!id.contains(":")) {
            id = "minecraft:" + id;
        }
        String components = "";
        if (bracket >= 0 && s.endsWith("]")) {
            components = ",components:{" + components(s.substring(bracket + 1, s.length() - 1)) + "}";
        }
        VItemStack v = VItemStack.fromSnbt("{id:" + Snbt.quote(id) + ",count:1" + components + "}");
        if (v.isEmpty()) {
            throw new IllegalArgumentException("Could not parse item: " + input);
        }
        return v;
    }

    /**
     * The components of an item argument ({@code a=1,!b}) as the body of an SNBT compound
     * ({@code "a":1,"!b":{}}): split at the top level, outside brackets and quotes; {@code !b}
     * removes the type's component {@code b}.
     */
    static String components(String list) {
        StringBuilder out = new StringBuilder();
        int depth = 0;
        int start = 0;
        char quote = 0;
        for (int i = 0; i <= list.length(); i++) {
            char c = i < list.length() ? list.charAt(i) : ',';
            if (quote != 0) {
                if (c == '\\') {
                    i++;
                } else if (c == quote) {
                    quote = 0;
                }
            } else if (c == '"' || c == '\'') {
                quote = c;
            } else if (c == '{' || c == '[' || c == '(') {
                depth++;
            } else if (c == '}' || c == ']' || c == ')') {
                depth--;
            } else if (c == ',' && depth == 0) {
                String entry = list.substring(start, i).strip();
                start = i + 1;
                if (entry.isEmpty()) {
                    continue;
                }
                if (!out.isEmpty()) {
                    out.append(',');
                }
                int eq = entry.indexOf('=');
                if (entry.startsWith("!")) {
                    out.append(Snbt.quote(entry)).append(":{}");
                } else if (eq > 0) {
                    out.append(Snbt.quote(entry.substring(0, eq).strip()))
                            .append(':')
                            .append(entry.substring(eq + 1).strip());
                } else {
                    out.append(entry);
                }
            }
        }
        return out.toString();
    }

    @Override
    public Material getSpawnEgg(EntityType type) {
        if (type == null) {
            throw new IllegalArgumentException("EntityType cannot be null");
        }
        Material egg = Material.getMaterial(type.name() + "_SPAWN_EGG");
        if (egg != null) {
            return egg;
        }
        // Boats and minecarts: the item that places them, as on Paper.
        Class<?> kind = type.getEntityClass();
        boolean vehicle = kind != null
                && (org.bukkit.entity.Boat.class.isAssignableFrom(kind)
                        || org.bukkit.entity.Minecart.class.isAssignableFrom(kind));
        Material item = vehicle ? Material.getMaterial(type.name()) : null;
        return item != null && item.isItem() ? item : null;
    }

    /** As Vanilla's {@code ItemStack.getDisplayName()}: the name in square brackets, italic when renamed, with the item as hover. */
    @Override
    public Component displayName(ItemStack itemStack) {
        VItemStack v = VItemStack.of(itemStack);
        Component name = Component.empty().append(v.hoverName());
        if (v.hasItemMeta() && v.getItemMeta().hasDisplayName()) {
            name = name.decorate(net.kyori.adventure.text.format.TextDecoration.ITALIC);
        }
        Component bracketed = Component.translatable("chat.square_brackets", name);
        return v.isEmpty()
                ? bracketed
                : bracketed.color(v.rarityColor()).hoverEvent(asHoverEvent(v, UnaryOperator.identity()));
    }

    /** The item's id, count and data components (the stack's changes to its type's), as Paper's. */
    @Override
    public HoverEvent<HoverEvent.ShowItem> asHoverEvent(ItemStack item, UnaryOperator<HoverEvent.ShowItem> op) {
        java.util.Map<net.kyori.adventure.key.Key, net.kyori.adventure.text.event.DataComponentValue> components =
                new java.util.LinkedHashMap<>();
        VItemMeta meta = item.hasItemMeta() && item.getItemMeta() instanceof VItemMeta m ? m : null;
        if (meta != null) {
            for (var e : meta.toComponents().entrySet()) {
                boolean removed = e.getKey().startsWith("!");
                net.kyori.adventure.key.Key key =
                        net.kyori.adventure.key.Key.key(removed ? e.getKey().substring(1) : e.getKey());
                components.put(
                        key,
                        removed
                                ? net.kyori.adventure.text.event.DataComponentValue.removed()
                                : net.kyori.adventure.text.serializer.gson.GsonDataComponentValue
                                        .gsonDataComponentValue(Snbt.json(e.getValue())));
            }
        }
        return HoverEvent.showItem(
                op.apply(HoverEvent.ShowItem.showItem(item.getType(), item.getAmount(), components)));
    }

    @Override
    public ItemStack ensureServerConversions(ItemStack item) {
        return VItemStack.of(item).clone();
    }

    /** {@code EnchantmentHelper.enchantItem}: as an enchanting table at that level (all enchantments with treasure). */
    @Override
    public ItemStack enchantWithLevels(
            ItemStack itemStack, int levels, boolean allowTreasure, java.util.Random random) {
        if (itemStack == null) {
            throw new IllegalArgumentException("Argument 'itemStack' must not be null");
        }
        if (itemStack.isEmpty()) {
            throw new IllegalArgumentException("Argument 'itemStack' cannot be empty");
        }
        if (levels <= 0 || levels > 30) {
            throw new IllegalArgumentException("Argument 'levels' must be in range [1, 30] (attempted " + levels + ")");
        }
        if (random == null) {
            throw new IllegalArgumentException("Argument 'random' must not be null");
        }
        return enchant(itemStack, levels, allowTreasure, random.nextLong(), "ItemFactory.enchantWithLevels");
    }

    /**
     * Vanilla's {@code EnchantmentHelper.enchantItem} drawing from {@code keySet}, with the
     * plugin's random as on Paper: a book becomes an enchanted book, earlier enchantments go.
     */
    @Override
    public ItemStack enchantWithLevels(
            ItemStack itemStack,
            int levels,
            io.papermc.paper.registry.set.RegistryKeySet<org.bukkit.enchantments.Enchantment> keySet,
            java.util.Random random) {
        if (itemStack == null || itemStack.isEmpty()) {
            throw new IllegalArgumentException("Argument 'itemStack' must not be null or empty");
        }
        if (levels <= 0 || levels > 30) {
            throw new IllegalArgumentException("Argument 'levels' must be in range [1, 30] (attempted " + levels + ")");
        }
        if (keySet == null || random == null) {
            throw new IllegalArgumentException("Arguments 'keySet' and 'random' must not be null");
        }
        var registry = io.papermc.paper.registry.RegistryAccess.registryAccess()
                .getRegistry(io.papermc.paper.registry.RegistryKey.ENCHANTMENT);
        java.util.List<java.util.Map.Entry<org.bukkit.enchantments.Enchantment, Integer>> chosen =
                EnchantPicker.select(itemStack, levels, java.util.List.copyOf(keySet.resolve(registry)), random);
        boolean book = itemStack.getType() == org.bukkit.Material.BOOK;
        ItemStack out = book ? itemStack.withType(org.bukkit.Material.ENCHANTED_BOOK) : itemStack.clone();
        out.removeEnchantments();
        if (out.getItemMeta() instanceof org.bukkit.inventory.meta.EnchantmentStorageMeta stored) {
            stored.getStoredEnchants().keySet().forEach(stored::removeStoredEnchant);
            chosen.forEach(e -> stored.addStoredEnchant(e.getKey(), e.getValue(), true));
            out.setItemMeta(stored);
        } else {
            chosen.forEach(e -> out.addUnsafeEnchantment(e.getKey(), e.getValue()));
        }
        return out;
    }

    private static ItemStack enchant(ItemStack itemStack, int levels, boolean allowTreasure, long seed, String what) {
        long stack = Api.stack(VItemStack.snbt(itemStack));
        try {
            var s = org.openbukkit.jvm.Native.scratch();
            java.lang.foreign.MemorySegment out = s.alloc(8);
            Ctx.check(
                    org.openbukkit.abi.SoulItems.enchant_with_levels(
                            org.openbukkit.jvm.Native.plugin, stack, levels, allowTreasure ? 1 : 0, seed, out),
                    what);
            return VItemStack.fromSnbt(Api.take(out.get(java.lang.foreign.ValueLayout.JAVA_LONG, 0)));
        } finally {
            Api.release(stack);
        }
    }

    /** {@code EnchantmentHelper.enchantItem} at an enchanting table's level; the entity's, world's or a new randomness. */
    @Override
    public ItemStack enchantItem(org.bukkit.entity.Entity entity, ItemStack item, int level, boolean allowTreasures) {
        if (entity == null) {
            throw new IllegalArgumentException("Entity must not be null");
        }
        return enchantItem(item, level, allowTreasures);
    }

    @Override
    public ItemStack enchantItem(org.bukkit.World world, ItemStack item, int level, boolean allowTreasures) {
        if (world == null) {
            throw new IllegalArgumentException("World must not be null");
        }
        return enchantItem(item, level, allowTreasures);
    }

    @Override
    public ItemStack enchantItem(ItemStack item, int level, boolean allowTreasures) {
        if (item == null || item.isEmpty()) {
            throw new IllegalArgumentException("Item must not be air");
        }
        return enchant(
                item,
                level,
                allowTreasures,
                java.util.concurrent.ThreadLocalRandom.current().nextLong(),
                "ItemFactory.enchantItem");
    }

    /** The item's own name ({@code Item.getName}: its {@code item_name}, else its type's; no custom name) in English. */
    @Override
    @SuppressWarnings("removal")
    public String getI18NDisplayName(ItemStack item) {
        if (item == null) {
            // as Paper: no item reads as air
            item = ItemStack.empty();
        }
        VItemStack v = VItemStack.of(item);
        Component name = v.hasItemMeta() && v.getItemMeta().hasItemName()
                ? v.getItemMeta().itemName()
                : Component.translatable(
                        item.getType().isAir()
                                ? "block.minecraft.air"
                                : item.getType().translationKey());
        return net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.builder()
                .flattener(Translations.FLATTENER)
                .build()
                .serialize(name);
    }

    /** Not for items with data components, as on Paper (Adventure's hover events replace it). */
    @Override
    public net.md_5.bungee.api.chat.hover.content.Content hoverContentOf(ItemStack itemStack) {
        throw new UnsupportedOperationException("BungeeCord's item hover content cannot hold data components");
    }

    @Override
    public net.md_5.bungee.api.chat.hover.content.Content hoverContentOf(org.bukkit.entity.Entity entity) {
        net.kyori.adventure.text.Component name = entity.customName();
        return hoverContentOf(
                entity,
                name == null
                        ? null
                        : new net.md_5.bungee.api.chat.TextComponent(net.md_5.bungee.api.chat.TextComponent.fromLegacy(
                                net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer.legacySection()
                                        .serialize(name))));
    }

    @Override
    public net.md_5.bungee.api.chat.hover.content.Content hoverContentOf(
            org.bukkit.entity.Entity entity, String customName) {
        return hoverContentOf(
                entity,
                customName == null
                        ? null
                        : new net.md_5.bungee.api.chat.TextComponent(
                                net.md_5.bungee.api.chat.TextComponent.fromLegacy(customName)));
    }

    @Override
    public net.md_5.bungee.api.chat.hover.content.Content hoverContentOf(
            org.bukkit.entity.Entity entity, net.md_5.bungee.api.chat.BaseComponent customName) {
        return new net.md_5.bungee.api.chat.hover.content.Entity(
                entity.getType().getKey().toString(), entity.getUniqueId().toString(), customName);
    }

    @Override
    public net.md_5.bungee.api.chat.hover.content.Content hoverContentOf(
            org.bukkit.entity.Entity entity, net.md_5.bungee.api.chat.BaseComponent[] customName) {
        return hoverContentOf(
                entity, customName == null ? null : new net.md_5.bungee.api.chat.TextComponent(customName));
    }
}

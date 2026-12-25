// SPDX-License-Identifier: Apache-2.0
package org.openbukkit.nms;

import com.mojang.serialization.DataResult;
import it.unimi.dsi.fastutil.objects.ReferenceLinkedOpenHashSet;
import it.unimi.dsi.fastutil.objects.ReferenceSortedSets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.SequencedSet;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.core.Holder;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.component.DataComponentPatch;
import net.minecraft.core.component.DataComponentType;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.Style;
import net.minecraft.network.chat.TextColor;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.RegistryOps;
import net.minecraft.resources.ResourceKey;
import net.minecraft.util.Unit;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.item.component.CustomModelData;
import net.minecraft.world.item.component.ItemLore;
import net.minecraft.world.item.component.TooltipDisplay;
import net.minecraft.world.item.enchantment.Enchantment;
import net.minecraft.world.item.enchantment.ItemEnchantments;

/**
 * An item's component changes from the layer's parsed SNBT, as Mojang's codec reads them. The
 * components plugins set most (texts, enchantments, a plugin's data, flags) are made directly in
 * their usual forms; every other component or form goes through its type's codec.
 */
final class ItemPatches {
    private final RegistryAccess.Frozen registries;
    private final RegistryOps<Tag> ops;
    /** The holders of the enchantments seen, by id as the layer writes it (only existing ones). */
    private final Map<String, Holder<Enchantment>> enchantments = new ConcurrentHashMap<>();

    /** The component types seen, by id as the layer writes it (only existing ones). */
    private static final Map<String, DataComponentType<?>> TYPES = new ConcurrentHashMap<>();

    ItemPatches(RegistryAccess.Frozen registries, RegistryOps<Tag> ops) {
        this.registries = registries;
        this.ops = ops;
    }

    /** The patch of a {@code components} compound; null for one the whole codec must judge. */
    DataComponentPatch patch(Map<?, ?> components) {
        DataComponentPatch.Builder out = DataComponentPatch.builder();
        for (var e : components.entrySet()) {
            String id = e.getKey().toString();
            boolean removed = id.startsWith("!");
            DataComponentType<?> type = type(removed ? id.substring(1) : id);
            if (type == null || type.isTransient()) {
                return null;
            }
            if (removed) {
                out.remove(type);
            } else if (!set(out, type, e.getValue())) {
                return null;
            }
        }
        return out.build();
    }

    private static DataComponentType<?> type(String id) {
        DataComponentType<?> type = TYPES.get(id);
        if (type == null) {
            Identifier key = Identifier.tryParse(id);
            type = key == null ? null : BuiltInRegistries.DATA_COMPONENT_TYPE.getValue(key);
            if (type != null) {
                TYPES.put(id, type);
            }
        }
        return type;
    }

    private <T> boolean set(DataComponentPatch.Builder out, DataComponentType<T> type, Object value) {
        T v = direct(type, value);
        if (v == null) {
            DataResult<T> read = type.codecOrThrow().parse(ops, Values.tagOf(value));
            v = read.isSuccess() ? read.getOrThrow() : null;
        }
        if (v == null) {
            return false;
        }
        out.set(type, v);
        return true;
    }

    /** The value of a common component in its usual form; null for any other. */
    @SuppressWarnings("unchecked")
    private <T> T direct(DataComponentType<T> type, Object value) {
        Object v = null;
        if (type == DataComponents.CUSTOM_NAME || type == DataComponents.ITEM_NAME) {
            v = text(value);
        } else if (type == DataComponents.LORE) {
            v = lore(value);
        } else if (type == DataComponents.ENCHANTMENTS || type == DataComponents.STORED_ENCHANTMENTS) {
            v = enchantments(value);
        } else if (type == DataComponents.CUSTOM_DATA) {
            v = value instanceof Map<?, ?> ? CustomData.of((CompoundTag) Values.tagOf(value)) : null;
        } else if (type == DataComponents.CUSTOM_MODEL_DATA) {
            v = modelData(value);
        } else if (type == DataComponents.TOOLTIP_DISPLAY) {
            v = tooltip(value);
        } else if (type == DataComponents.UNBREAKABLE) {
            v = value instanceof Map<?, ?> m && m.isEmpty() ? Unit.INSTANCE : null;
        }
        return (T) v;
    }

    /** A literal text with a colour, decorations and such texts after it; null for any other. */
    private static MutableComponent text(Object value) {
        if (value instanceof String s) {
            return Component.literal(s);
        }
        if (!(value instanceof Map<?, ?> m) || !(m.get("text") instanceof String literal)) {
            return null;
        }
        Style style = Style.EMPTY;
        List<?> extra = List.of();
        for (var e : m.entrySet()) {
            Object v = e.getValue();
            switch (e.getKey().toString()) {
                case "text" -> {}
                case "color" -> {
                    TextColor color = v instanceof String s
                            ? TextColor.parseColor(s).result().orElse(null)
                            : null;
                    if (color == null) {
                        return null;
                    }
                    style = style.withColor(color);
                }
                case "extra" -> {
                    if (!(v instanceof List<?> l) || l.isEmpty()) {
                        return null;
                    }
                    extra = l;
                }
                case String key -> {
                    Boolean on = flag(v);
                    if (on == null) {
                        return null;
                    }
                    switch (key) {
                        case "bold" -> style = style.withBold(on);
                        case "italic" -> style = style.withItalic(on);
                        case "underlined" -> style = style.withUnderlined(on);
                        case "strikethrough" -> style = style.withStrikethrough(on);
                        case "obfuscated" -> style = style.withObfuscated(on);
                        default -> {
                            return null;
                        }
                    }
                }
            }
        }
        MutableComponent out = Component.literal(literal);
        if (style != Style.EMPTY) {
            out.setStyle(style);
        }
        for (Object part : extra) {
            MutableComponent c = text(part);
            if (c == null) {
                return null;
            }
            out.append(c);
        }
        return out;
    }

    private static Boolean flag(Object v) {
        return v instanceof Boolean b ? b : v instanceof Byte n ? (Boolean) (n != 0) : null;
    }

    private static ItemLore lore(Object value) {
        if (!(value instanceof List<?> l) || l.size() > ItemLore.MAX_LINES) {
            return null;
        }
        List<Component> lines = new ArrayList<>(l.size());
        for (Object line : l) {
            MutableComponent c = text(line);
            if (c == null) {
                return null;
            }
            lines.add(c);
        }
        return new ItemLore(List.copyOf(lines));
    }

    private ItemEnchantments enchantments(Object value) {
        if (!(value instanceof Map<?, ?> m)) {
            return null;
        }
        ItemEnchantments.Mutable out = new ItemEnchantments.Mutable(ItemEnchantments.EMPTY);
        for (var e : m.entrySet()) {
            Holder<Enchantment> enchantment = enchantment(e.getKey().toString());
            if (enchantment == null || !(e.getValue() instanceof Integer level) || level < 1 || level > 255) {
                return null;
            }
            out.set(enchantment, level);
        }
        return out.toImmutable();
    }

    private Holder<Enchantment> enchantment(String id) {
        Holder<Enchantment> holder = enchantments.get(id);
        if (holder == null) {
            Identifier key = Identifier.tryParse(id);
            holder = key == null
                    ? null
                    : registries
                            .lookupOrThrow(Registries.ENCHANTMENT)
                            .get(ResourceKey.create(Registries.ENCHANTMENT, key))
                            .orElse(null);
            if (holder != null) {
                enchantments.put(id, holder);
            }
        }
        return holder;
    }

    /** Custom model data of floats alone. */
    private static CustomModelData modelData(Object value) {
        if (!(value instanceof Map<?, ?> m) || m.size() != 1 || !(m.get("floats") instanceof List<?> l)) {
            return null;
        }
        List<Float> floats = new ArrayList<>(l.size());
        for (Object v : l) {
            if (!(v instanceof Float f)) {
                return null;
            }
            floats.add(f);
        }
        return new CustomModelData(List.copyOf(floats), List.of(), List.of(), List.of());
    }

    private static TooltipDisplay tooltip(Object value) {
        if (!(value instanceof Map<?, ?> m)) {
            return null;
        }
        boolean hide = false;
        SequencedSet<DataComponentType<?>> hidden = ReferenceSortedSets.emptySet();
        for (var e : m.entrySet()) {
            switch (e.getKey().toString()) {
                case "hide_tooltip" -> {
                    Boolean on = flag(e.getValue());
                    if (on == null) {
                        return null;
                    }
                    hide = on;
                }
                case "hidden_components" -> {
                    if (!(e.getValue() instanceof List<?> l)) {
                        return null;
                    }
                    ReferenceLinkedOpenHashSet<DataComponentType<?>> types = new ReferenceLinkedOpenHashSet<>(l.size());
                    for (Object id : l) {
                        DataComponentType<?> type = id instanceof String s ? type(s) : null;
                        if (type == null || type.isTransient()) {
                            return null;
                        }
                        types.add(type);
                    }
                    hidden = types;
                }
                default -> {
                    return null;
                }
            }
        }
        return new TooltipDisplay(TooltipDisplay.DEFAULT.splitLines(), hide, hidden);
    }
}

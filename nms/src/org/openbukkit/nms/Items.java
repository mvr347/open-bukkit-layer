// SPDX-License-Identifier: Apache-2.0
package org.openbukkit.nms;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.core.Holder;
import net.minecraft.core.component.DataComponentPatch;
import net.minecraft.core.component.PatchedDataComponentMap;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemInstance;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.ItemStackTemplate;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;

/**
 * Live item stacks: the layer's item stacks keep a Mojang {@code ItemStack} ({@code
 * CraftItemStack.handle}) that plugins read and change directly. A snapshot tells cheaply
 * whether a plugin changed it since the layer last looked (the component patch is shared
 * copy-on-write, so an unchanged stack compares by identity), and {@link #assign} changes a
 * stack in place so that every holder of it sees the change.
 */
public final class Items {
    private Items() {}

    /** Mojang's items by {@code Material} ordinal, looked up once each (the registry is frozen). */
    private static final Item[] BY_MATERIAL = new Item[Material.values().length];

    /** A stack of {@code type} without components of its own. */
    public static ItemStack plain(Material type, int count) {
        Item item = BY_MATERIAL[type.ordinal()];
        if (item == null) {
            NamespacedKey key = type.getKey();
            item = BuiltInRegistries.ITEM.getValue(Nms.id(key.getNamespace(), key.getKey()));
            BY_MATERIAL[type.ordinal()] = item;
        }
        return new ItemStack(item, count);
    }

    /** The items seen, by id as the layer writes it (only existing ones). */
    private static final Map<String, Holder<Item>> BY_ID = new ConcurrentHashMap<>();

    /** The item of an id; null for an unknown one and for air. */
    static Holder<Item> holder(String id) {
        Holder<Item> item = BY_ID.get(id);
        if (item == null) {
            Identifier key = Identifier.tryParse(id);
            item = key == null ? null : BuiltInRegistries.ITEM.get(key).orElse(null);
            if (item == null || item.value() == net.minecraft.world.item.Items.AIR) {
                return null;
            }
            BY_ID.put(id, item);
        }
        return item;
    }

    /** What a stack was when the layer last read or wrote it. */
    private record Seen(Holder<Item> item, int count, DataComponentPatch patch) {}

    /** A snapshot of a stack. */
    public static Object snapshot(ItemStack stack) {
        return stack.isEmpty() ? null : new Seen(stack.typeHolder(), stack.getCount(), stack.getComponentsPatch());
    }

    /** Whether a stack differs from a snapshot of it. */
    public static boolean changed(ItemStack stack, Object snapshot) {
        if (!(snapshot instanceof Seen seen)) {
            return !stack.isEmpty() || snapshot != null;
        }
        return stack.isEmpty()
                || stack.typeHolder() != seen.item
                || stack.getCount() != seen.count
                || !stack.getComponentsPatch().equals(seen.patch);
    }

    /** What was added to a stack since a snapshot of it: another item whole, more of the same item's surplus. */
    static ItemStack added(ItemStack stack, Object snapshot) {
        if (stack.isEmpty() || !(snapshot instanceof Seen seen)) {
            return stack.copy();
        }
        boolean same =
                stack.typeHolder() == seen.item && stack.getComponentsPatch().equals(seen.patch);
        return stack.copyWithCount(same ? Math.max(0, stack.getCount() - seen.count) : stack.getCount());
    }

    /**
     * Makes {@code target} equal to {@code source} in place (item, count, components); false when
     * it cannot ({@code ItemStack.EMPTY} is shared and never changes), then a new stack is needed.
     */
    public static boolean assign(ItemStack target, ItemStack source) {
        if (target == ItemStack.EMPTY) {
            return false;
        }
        if (source.isEmpty()) {
            target.setCount(0);
            return true;
        }
        if (target.isEmpty() || target.typeHolder() != source.typeHolder()) {
            Fields.set(target, ItemStack.class, "item", source.typeHolder());
            Fields.set(
                    target,
                    ItemStack.class,
                    "components",
                    PatchedDataComponentMap.fromPatch(
                            source.typeHolder().value().components(), source.getComponentsPatch()));
        } else {
            ((PatchedDataComponentMap) target.getComponents()).restorePatch(source.getComponentsPatch());
        }
        target.setCount(source.getCount());
        return true;
    }

    /** A stack of an item instance (a stack itself or a template). */
    public static ItemStack of(ItemInstance instance) {
        if (instance instanceof ItemStack stack) {
            return stack;
        }
        return instance instanceof ItemStackTemplate template ? template.create() : ItemStack.EMPTY;
    }
}

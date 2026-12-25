// SPDX-License-Identifier: Apache-2.0
package org.openbukkit.nms;

import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;
import java.util.List;
import java.util.Map;
import net.minecraft.core.Holder;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.component.DataComponentPatch;
import net.minecraft.nbt.ByteArrayTag;
import net.minecraft.nbt.ByteTag;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.DoubleTag;
import net.minecraft.nbt.FloatTag;
import net.minecraft.nbt.IntArrayTag;
import net.minecraft.nbt.IntTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.LongArrayTag;
import net.minecraft.nbt.LongTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.ShortTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;
import net.minecraft.nbt.TagParser;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.ComponentSerialization;
import net.minecraft.resources.RegistryOps;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;

/**
 * Mojang's value classes from and to the text forms the layer and Soulshale use: item stacks as
 * SNBT in Vanilla's item format, texts as JSON. Mojang's own codecs with the server's registries,
 * so the data is exactly what a Vanilla server would write.
 */
public final class Values {
    private Values() {}

    /** An item stack from its SNBT ({@code {id:"minecraft:stone",count:1,components:{...}}}); empty for "". */
    public static ItemStack item(String snbt) {
        if (snbt == null || snbt.isEmpty()) {
            return ItemStack.EMPTY;
        }
        try {
            return item(TagParser.parseCompoundFully(snbt));
        } catch (com.mojang.brigadier.exceptions.CommandSyntaxException e) {
            throw new IllegalArgumentException("item SNBT: " + e.getMessage(), e);
        }
    }

    /** {@link #item(String)} from the layer's parsed form of the SNBT, without the text. */
    public static ItemStack item(Map<String, Object> nbt) {
        ItemStack stack = direct(nbt);
        return stack != null ? stack : item((CompoundTag) tagOf(nbt));
    }

    /** {@link #item(Map)} component by component; null where Mojang's codec has to judge the whole. */
    private static ItemStack direct(Map<String, Object> nbt) {
        if (!(nbt.get("id") instanceof String id)
                || !(nbt.get("count") instanceof Integer count)
                || count < 1
                || count > 99
                || !(nbt.get("components") instanceof Map<?, ?> components)) {
            return null;
        }
        Holder<Item> item = Items.holder(id);
        DataComponentPatch patch = item == null ? null : ops().patches.patch(components);
        return patch == null ? null : new ItemStack(item, count, patch);
    }

    private static ItemStack item(CompoundTag tag) {
        return ItemStack.CODEC.parse(ops().ops, tag).getOrThrow();
    }

    /** The codecs' view of the registries, made once for each set of registries. */
    private record Ops(RegistryAccess.Frozen registries, RegistryOps<Tag> ops, ItemPatches patches) {}

    private static volatile Ops ops;

    private static Ops ops() {
        RegistryAccess.Frozen registries = Nms.registries();
        Ops o = ops;
        if (o == null || o.registries != registries) {
            RegistryOps<Tag> tags = registries.createSerializationContext(NbtOps.INSTANCE);
            ops = o = new Ops(registries, tags, new ItemPatches(registries, tags));
        }
        return o;
    }

    /** The tag Mojang's parser reads from a value the layer writes as SNBT ({@code Snbt.write}). */
    static Tag tagOf(Object v) {
        return switch (v) {
            case Map<?, ?> m -> {
                CompoundTag tag = new CompoundTag();
                m.forEach((k, x) -> tag.put(k.toString(), tagOf(x)));
                yield tag;
            }
            case List<?> l -> {
                ListTag tag = new ListTag();
                l.forEach(x -> tag.add(tagOf(x)));
                yield tag;
            }
            case byte[] a -> new ByteArrayTag(a.clone());
            case int[] a -> new IntArrayTag(a.clone());
            case long[] a -> new LongArrayTag(a.clone());
            case Byte n -> ByteTag.valueOf(n);
            case Short n -> ShortTag.valueOf(n);
            case Integer n -> IntTag.valueOf(n);
            case Long n -> LongTag.valueOf(n);
            case Float n -> FloatTag.valueOf(n);
            case Double n -> DoubleTag.valueOf(n);
            case Boolean b -> ByteTag.valueOf(b);
            case null -> new CompoundTag();
            default -> StringTag.valueOf(v.toString());
        };
    }

    /** The SNBT of an item stack; "" for an empty one. */
    public static String snbt(ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            return "";
        }
        Tag tag = ItemStack.CODEC.encodeStart(ops().ops, stack).getOrThrow();
        return tag.toString();
    }

    /**
     * A compound tag from its SNBT, a copy of its own: Mojang's parser gives every empty compound
     * and list as one shared tag, which a plugin that changes the result (NBT-API) would change
     * for every later parse.
     */
    public static CompoundTag tag(String snbt) {
        try {
            return TagParser.parseCompoundFully(snbt).copy();
        } catch (com.mojang.brigadier.exceptions.CommandSyntaxException e) {
            throw new IllegalArgumentException("SNBT: " + e.getMessage(), e);
        }
    }

    /** A text from its JSON form. */
    public static Component text(String json) {
        return ComponentSerialization.CODEC
                .parse(Nms.registries().createSerializationContext(JsonOps.INSTANCE), JsonParser.parseString(json))
                .getOrThrow();
    }

    /** The JSON form of a text. */
    public static String toJson(Component text) {
        return ComponentSerialization.CODEC
                .encodeStart(Nms.registries().createSerializationContext(JsonOps.INSTANCE), text)
                .getOrThrow()
                .toString();
    }
}

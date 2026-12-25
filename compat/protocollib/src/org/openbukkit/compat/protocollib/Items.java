// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit.compat.protocollib;

import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_BYTE;
import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;

import com.comphenix.protocol.reflect.FieldAccessException;
import java.lang.foreign.MemorySegment;
import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;
import org.openbukkit.Api;
import org.openbukkit.VItemStack;
import org.openbukkit.abi.SoulCore;
import org.openbukkit.abi.SoulItems;
import org.openbukkit.jvm.Native;

/**
 * Item stacks in packets, in the network form the server sends ({@code ItemStack.OPTIONAL_STREAM_CODEC}:
 * count, item id, the component patch). A stack without components is read and written here; one
 * with components goes through the server ({@code soulshale.items} 1.3), whose component values
 * carry no length of their own.
 */
final class Items {
    private Items() {}

    private static final int WIRE_MINOR = 3;

    /** Whether the server reads and writes stacks with components. */
    static boolean wire() {
        return SoulItems.available() && SoulItems.hostMinor() >= WIRE_MINOR;
    }

    /** The stack at the reader's position (the empty stack for count 0). */
    static ItemStack read(Wire.In in) {
        int start = in.position();
        int count = in.varInt();
        if (count <= 0) {
            return ItemStack.empty();
        }
        int id = in.varInt();
        int added = in.varInt();
        int removed = in.varInt();
        if (added == 0 && removed == 0) {
            return new ItemStack(material(id), count);
        }
        if (!wire()) {
            throw new FieldAccessException(
                    "Open Bukkit Layer: this server cannot decode item stacks with components (soulshale.items 1.3)");
        }
        in.seek(start);
        byte[] rest = in.peekRest();
        var s = Native.scratch();
        MemorySegment out = s.alloc(4);
        check(SoulItems.wire_len(Native.plugin, bytes(s, rest, rest.length), out), "measure");
        int len = out.get(JAVA_INT, 0);
        MemorySegment handle = s.alloc(8);
        check(SoulItems.from_wire(Native.plugin, bytes(s, rest, len), handle), "decode");
        in.seek(start + len);
        long stack = handle.get(JAVA_LONG, 0);
        try {
            return VItemStack.fromSnbt(Api.snbt(stack));
        } finally {
            Api.release(stack);
        }
    }

    /** Writes a stack (null and air as the empty stack). */
    static void write(Wire.Out out, Object value) {
        ItemStack item = (ItemStack) value;
        if (item == null || item.getType().isAir() || item.getAmount() <= 0) {
            out.varInt(0);
            return;
        }
        if (!item.hasItemMeta()) {
            out.varInt(item.getAmount())
                    .varInt(itemId(item.getType()))
                    .varInt(0)
                    .varInt(0);
            return;
        }
        if (!wire()) {
            throw new FieldAccessException(
                    "Open Bukkit Layer: this server cannot encode item stacks with components (soulshale.items 1.3)");
        }
        long stack = Api.stack(VItemStack.snbt(item));
        try {
            var s = Native.scratch();
            check(SoulItems.to_wire(Native.plugin, stack, Native.sink(s)), "encode");
            out.raw(Native.sunkBytes());
        } finally {
            Api.release(stack);
        }
    }

    /**
     * A stack in the form clients send in {@code set_creative_mode_slot}: each component value
     * with its length. Read by turning it into the server's form.
     */
    static ItemStack readUntrusted(Wire.In in) {
        int count = in.varInt();
        if (count <= 0) {
            return ItemStack.empty();
        }
        int id = in.varInt();
        int added = in.varInt();
        int removed = in.varInt();
        if (added == 0 && removed == 0) {
            return new ItemStack(material(id), count);
        }
        Wire.Out trusted = new Wire.Out().varInt(count).varInt(id).varInt(added).varInt(removed);
        for (int i = 0; i < added; i++) {
            trusted.varInt(in.varInt());
            trusted.raw(in.bytes(in.varInt()));
        }
        for (int i = 0; i < removed; i++) {
            trusted.varInt(in.varInt());
        }
        return read(new Wire.In(trusted.bytes(), 0));
    }

    /** Writes a stack in the clients' form; only stacks without components. */
    static void writeUntrusted(Wire.Out out, Object value) {
        ItemStack item = (ItemStack) value;
        if (item != null && !item.getType().isAir() && item.getAmount() > 0 && item.hasItemMeta()) {
            throw new FieldAccessException(
                    "Open Bukkit Layer: a client's item stack with components cannot be written");
        }
        write(out, value);
    }

    private static Material material(int id) {
        String name = Registries.items().name(id);
        Material m = name == null ? null : Material.matchMaterial(name);
        if (m == null) {
            throw new FieldAccessException("Open Bukkit Layer: unknown item id " + id);
        }
        return m;
    }

    private static int itemId(Material type) {
        int id = Registries.items().id(type.getKey().toString());
        if (id < 0) {
            throw new FieldAccessException("Open Bukkit Layer: " + type + " is no item of this server");
        }
        return id;
    }

    private static MemorySegment bytes(Native.Scratch s, byte[] data, int len) {
        MemorySegment buf = s.alloc(Math.max(len, 1));
        MemorySegment.copy(data, 0, buf, JAVA_BYTE, 0, len);
        MemorySegment bytes = s.alloc(SoulCore.Bytes.SIZE);
        bytes.set(ADDRESS, SoulCore.Bytes.ptr, buf);
        bytes.set(JAVA_LONG, SoulCore.Bytes.len, len);
        return bytes;
    }

    private static void check(int status, String what) {
        if (status != SoulCore.STATUS_OK) {
            throw new FieldAccessException(
                    "Open Bukkit Layer: the server could not " + what + " an item stack (status " + status + ")");
        }
    }
}

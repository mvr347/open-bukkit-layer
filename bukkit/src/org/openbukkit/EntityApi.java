// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_BYTE;
import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;

import java.lang.foreign.MemorySegment;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.bukkit.Location;
import org.openbukkit.abi.*;
import org.openbukkit.jvm.Native;

/** Helpers for the entity, player and inventory calls of the plugin ABI. */
final class EntityApi {
    private EntityApi() {}

    /** A {@code Location} record of a Bukkit location (a location without world: {@code fallback}'s). */
    static MemorySegment location(Native.Scratch s, Location l, int fallback) {
        int world = l.getWorld() instanceof VWorld w ? w.id : fallback;
        return s.location(Api.handle(world), l.getX(), l.getY(), l.getZ(), l.getYaw(), l.getPitch());
    }

    /** The world index of the world handle at {@code offset} of a record. */
    static int worldIndex(MemorySegment rec, long offset) {
        return rec.get(JAVA_INT, offset + SoulCore.WorldHandle.index);
    }

    /**
     * The UUIDs of a list result; {@code status[0]} gets the call's status. The list is empty
     * unless the call succeeded.
     */
    static List<UUID> uuids(java.util.function.Function<MemorySegment, Integer> call, int[] status) {
        List<UUID> out = new ArrayList<>();
        int st = Native.forEach(call, item -> out.add(Native.uuid(item)));
        status[0] = st;
        return st == SoulCore.STATUS_OK ? out : List.of();
    }

    /** A {@code Text} record of JSON text. */
    static MemorySegment json(Native.Scratch s, String json) {
        return s.text(json, SoulCore.TEXT_FORMAT_JSON);
    }

    /**
     * Reads the stack in a slot of an entity ({@code inventories.slot}) as SNBT into
     * {@code snbt[0]} ({@code {}} for an empty slot); the call's status.
     */
    static int slot(UUID holder, String slot, String[] snbt) {
        var s = Native.scratch();
        MemorySegment out = s.alloc(8);
        int status = SoulInventories.slot(Ctx.current(), s.uuid(holder), s.str(slot), out);
        if (status == SoulCore.STATUS_OK) {
            String text = Api.takeInventory(out.get(JAVA_LONG, 0));
            snbt[0] = text.isEmpty() ? "{}" : text;
        }
        return status;
    }

    /** Puts a stack (SNBT; empty or {@code {}} for none) into a slot of an entity; the call's status. */
    static int setSlot(UUID holder, String slot, String snbt) {
        return setSlot(holder, slot, snbt, false);
    }

    /** {@link #setSlot(UUID, String, String)}; {@code kept}: it is the stack that lies there, only changed. */
    static int setSlot(UUID holder, String slot, String snbt, boolean kept) {
        long stack = Api.inventoryStack(snbt);
        try {
            if (kept && SoulInventories.hostMinor() >= 15) {
                var s = Native.scratch();
                return SoulInventories.change_slot(Ctx.current(), s.uuid(holder), s.str(slot), stack);
            }
            return setSlot(holder, slot, stack);
        } finally {
            Api.release(stack);
        }
    }

    /** {@link #setSlot(UUID, String, String)} with a stack handle, which stays the caller's. */
    static int setSlot(UUID holder, String slot, long stack) {
        var s = Native.scratch();
        return SoulInventories.set_slot(Ctx.current(), s.uuid(holder), s.str(slot), stack);
    }

    /** The key of a namespaced name for a call, failing for a name the server does not know. */
    static int key(String name, String what) {
        int key = Api.key(name);
        if (key == 0) {
            throw new IllegalArgumentException(what + ": unknown " + name);
        }
        return key;
    }

    /** Changes an entity's whole data as one write; false when no world has the entity. */
    static boolean edit(UUID entity, java.util.function.Consumer<java.util.Map<String, Object>> change) {
        var s = Native.scratch();
        MemorySegment sink = Native.sink(s);
        int status = SoulEntities.nbt_bytes(Ctx.current(), s.uuid(entity), sink);
        if (status == SoulCore.STATUS_NOT_FOUND) return false;
        Ctx.check(status, "Entity data");
        var data = BinaryNbt.read(Native.sunkBytes());
        change.accept(data);
        s = Native.scratch();
        Ctx.check(
                SoulEntities.load_nbt_bytes(Ctx.current(), s.uuid(entity), bytes(s, BinaryNbt.write(data))),
                "Entity data");
        return true;
    }

    static MemorySegment bytes(Native.Scratch s, byte[] nbt) {
        MemorySegment raw = s.alloc(Math.max(1, nbt.length));
        MemorySegment.copy(nbt, 0, raw, JAVA_BYTE, 0, nbt.length);
        MemorySegment rec = s.alloc(SoulCore.Bytes.SIZE);
        rec.set(ADDRESS, SoulCore.Bytes.ptr, raw);
        rec.set(JAVA_LONG, SoulCore.Bytes.len, nbt.length);
        return rec;
    }
}

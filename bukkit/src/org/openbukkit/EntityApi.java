// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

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
        return st == SoulCore.status.OK ? out : List.of();
    }

    /** A {@code Text} record of JSON text. */
    static MemorySegment json(Native.Scratch s, String json) {
        return s.text(json, SoulCore.text_format.JSON);
    }

    /**
     * Reads the stack in a slot of an entity ({@code inventories.slot}) as SNBT into
     * {@code snbt[0]} ({@code {}} for an empty slot); the call's status.
     */
    static int slot(UUID holder, String slot, String[] snbt) {
        PerfMonitor.countSlot();
        var s = Native.scratch();
        MemorySegment out = s.alloc(8);
        int status = SoulInventories.slot(Ctx.current(), s.uuid(holder), s.str(slot), out);
        if (status == SoulCore.status.OK) {
            String text = Api.takeInventory(out.get(JAVA_LONG, 0));
            snbt[0] = text.isEmpty() ? "{}" : text;
        }
        return status;
    }

    /** Puts a stack (SNBT; empty or {@code {}} for none) into a slot of an entity; the call's status. */
    static int setSlot(UUID holder, String slot, String snbt) {
        long stack = Api.inventoryStack(snbt);
        try {
            var s = Native.scratch();
            return SoulInventories.set_slot(Ctx.current(), s.uuid(holder), s.str(slot), stack);
        } finally {
            Api.release(stack);
        }
    }

    /** The key of a namespaced name for a call, failing for a name the server does not know. */
    static int key(String name, String what) {
        int key = Api.key(name);
        if (key == 0) {
            throw new IllegalArgumentException(what + ": unknown " + name);
        }
        return key;
    }
}

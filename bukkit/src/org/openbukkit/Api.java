// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_DOUBLE;
import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;

import java.lang.foreign.MemorySegment;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.openbukkit.abi.*;
import org.openbukkit.jvm.Native;

/**
 * Helpers around the plugin ABI calls the layer makes in many places: keys, world handles,
 * item stack handles, property values and string results.
 */
public final class Api {
    private Api() {}

    private static final ConcurrentHashMap<String, Integer> KEYS = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<Integer, String> NAMES = new ConcurrentHashMap<>();

    /** The key of a namespaced name ({@code stone} is {@code minecraft:stone}); 0 when it is no resource location. */
    public static int key(String name) {
        Integer cached = KEYS.get(name);
        if (cached != null) {
            return cached;
        }
        var s = Native.scratchKept();
        MemorySegment out = s.alloc(4);
        int key = SoulData.key(Native.plugin, s.str(name), out) == SoulCore.STATUS_OK ? out.get(JAVA_INT, 0) : 0;
        if (key != 0) {
            KEYS.put(name, key);
            remember(key, name.contains(":") ? name : "minecraft:" + name);
        }
        return key;
    }

    /** The name of a key, e.g. {@code minecraft:zombie}; null for none. */
    public static String keyName(int key) {
        if (key == 0) {
            return null;
        }
        String[] known = names;
        String cached = key > 0 && key < known.length ? known[key] : NAMES.get(key);
        if (cached != null) {
            return cached;
        }
        String name = Native.readString(buf -> SoulData.key_name(Native.plugin, key, buf));
        if (name != null) {
            remember(key, name);
        }
        return name;
    }

    /**
     * Names of keys up to {@link #DENSE_KEYS} by key: the server counts keys up from 1, so the
     * names the events read come from an array, without boxing or hashing; larger keys go to
     * {@link #NAMES}. Grown by copy; a reader that sees the old array asks again.
     */
    private static volatile String[] names = new String[256];

    private static final int DENSE_KEYS = 1 << 16;

    private static synchronized void remember(int key, String name) {
        if (key <= 0 || key >= DENSE_KEYS) {
            NAMES.put(key, name);
            return;
        }
        String[] known = names;
        if (key >= known.length) {
            known = java.util.Arrays.copyOf(known, Math.min(DENSE_KEYS, Math.max(key + 1, known.length * 2)));
            known[key] = name;
            names = known;
        } else {
            known[key] = name;
        }
    }

    // ----- World handles

    private static volatile long[] handles = new long[0];

    /** The current handle of the world with this index (packed: generation in the high half). */
    public static long handle(int index) {
        long[] known = handles;
        if (index >= 0 && index < known.length && known[index] != -1) {
            return known[index];
        }
        refreshWorlds();
        known = handles;
        if (index < 0 || index >= known.length || known[index] == -1) {
            throw new IllegalStateException("Missing world handle " + index);
        }
        return known[index];
    }

    /** Reads the loaded worlds' handles again (a world was loaded or unloaded). */
    public static synchronized void refreshWorlds() {
        if (Native.host.byteSize() == 0) {
            return;
        }
        handles = readWorlds();
    }

    static long[] readWorlds() {
        long[] next = new long[Math.max(handles.length, 8)];
        java.util.Arrays.fill(next, -1);
        long[][] box = {next};
        int status = Native.forEach(sink -> SoulWorlds.list(Native.plugin, sink), item -> {
            long h = Native.handle(item, 0);
            int i = Native.index(h);
            if (i >= box[0].length) {
                long[] grown = java.util.Arrays.copyOf(box[0], i + 8);
                java.util.Arrays.fill(grown, box[0].length, grown.length, -1);
                box[0] = grown;
            }
            box[0][i] = h;
        });
        Ctx.check(status, "Server world handles");
        return box[0];
    }

    static synchronized void publishWorlds(long[] current) {
        handles = current;
    }

    static synchronized void forgetWorld(long handle) {
        int id = Native.index(handle);
        if (id < handles.length && handles[id] == handle) {
            long[] next = handles.clone();
            next[id] = -1;
            handles = next;
        }
    }

    /** A {@code WorldHandle} record of the world with this index, in the thread's scratch. */
    public static MemorySegment world(int index) {
        return Native.scratchKept().world(handle(index));
    }

    // ----- Item stacks: handles the host owns; the layer's item model reads and writes SNBT.

    /**
     * A new stack handle from SNBT; 0 (the empty stack) for empty text. Fails for a stack the
     * server refuses: written as the empty stack, it would be lost.
     */
    public static long stack(String snbt) {
        if (snbt == null || snbt.isEmpty() || snbt.equals("{}")) {
            return SoulCore.ITEM_STACK_EMPTY;
        }
        var s = Native.scratchKept();
        MemorySegment out = s.alloc(8);
        Ctx.check(SoulItems.from_snbt(Native.plugin, s.str(StackNbt.saved(snbt)), out), "Item stack");
        return out.get(JAVA_LONG, 0);
    }

    /**
     * Adds a handle for every stack that is not empty ({@code slots}: an empty one keeps its place);
     * the failure of one the server refuses. The
     * others still count: a list left as it was would give items a plugin took a second time.
     */
    static RuntimeException stacks(List<org.bukkit.inventory.ItemStack> stacks, List<Long> handles, boolean slots) {
        RuntimeException refused = null;
        for (org.bukkit.inventory.ItemStack stack : stacks) {
            if (stack == null || stack.getType().isAir() || stack.getAmount() <= 0) {
                if (slots) handles.add(SoulCore.ITEM_STACK_EMPTY);
                continue;
            }
            try {
                handles.add(stack(VItemStack.snbt(stack)));
            } catch (RuntimeException e) {
                refused = e;
            }
        }
        return refused;
    }

    /** {@link #stack} for a question about an item type; 0 for a type the server does not know. */
    static long stackOrEmpty(String snbt) {
        var s = Native.scratchKept();
        MemorySegment out = s.alloc(8);
        return SoulItems.from_snbt(Native.plugin, s.str(StackNbt.saved(snbt)), out) == SoulCore.STATUS_OK
                ? out.get(JAVA_LONG, 0)
                : SoulCore.ITEM_STACK_EMPTY;
    }

    static long inventoryStack(String snbt) {
        if (snbt == null || snbt.isEmpty() || snbt.equals("{}")) return SoulCore.ITEM_STACK_EMPTY;
        var s = Native.scratchKept();
        MemorySegment out = s.alloc(8);
        MenuStates.checkInventory(
                SoulItems.from_snbt(Native.plugin, s.str(StackNbt.saved(snbt)), out), "Inventory item");
        long stack = out.get(JAVA_LONG, 0);
        if (stack == SoulCore.ITEM_STACK_EMPTY)
            MenuStates.checkInventory(SoulCore.STATUS_INVALID_ARGUMENT, "Inventory item");
        return stack;
    }

    /** {@link #stack(String)} of a stack that is not empty. */
    static long stack(StackNbt nbt) {
        MemorySegment out = Native.scratchKept().alloc(8);
        Ctx.check(nbt.send(out), "Item stack");
        return out.get(JAVA_LONG, 0);
    }

    /** {@link #inventoryStack(String)} of a stack that is not empty. */
    static long inventoryStack(StackNbt nbt) {
        MemorySegment out = Native.scratchKept().alloc(8);
        MenuStates.checkInventory(nbt.send(out), "Inventory item");
        long stack = out.get(JAVA_LONG, 0);
        if (stack == SoulCore.ITEM_STACK_EMPTY)
            MenuStates.checkInventory(SoulCore.STATUS_INVALID_ARGUMENT, "Inventory item");
        return stack;
    }

    static String takeInventory(long stack) {
        try {
            return take(stack);
        } catch (IllegalStateException e) {
            MenuStates.checkInventory(SoulCore.STATUS_ERROR, "Inventory item");
            throw e;
        }
    }

    /** The SNBT of a stack handle; empty for the empty stack. */
    public static String snbt(long stack) {
        if (stack == SoulCore.ITEM_STACK_EMPTY) {
            return "";
        }
        String text = Native.readString(buf -> SoulItems.to_snbt(Native.plugin, stack, buf));
        return text == null ? "" : text;
    }

    /** Releases a stack handle the layer got from the host. */
    public static void release(long stack) {
        if (stack != SoulCore.ITEM_STACK_EMPTY) {
            SoulItems.release(Native.plugin, stack);
        }
    }

    /** The SNBT of a stack handle, then releases it; fails when it cannot be read. */
    public static String take(long stack) {
        try {
            String text = snbt(stack);
            if (stack != SoulCore.ITEM_STACK_EMPTY && text.isEmpty()) {
                throw new IllegalStateException("Unreadable item stack");
            }
            return text;
        } finally {
            release(stack);
        }
    }

    // ----- Events

    /**
     * Subscribes {@code run} (an {@code EventFn} upcall) to native events of {@code kind};
     * throws when the host refuses. Returns the handler id.
     */
    public static long subscribe(int kind, int priority, int flags, MemorySegment run, MemorySegment user) {
        var s = Native.scratchKept();
        MemorySegment spec = s.alloc(SoulEvents.SubscribeSpec.SIZE);
        spec.fill((byte) 0);
        spec.set(JAVA_INT, SoulEvents.SubscribeSpec.size, (int) SoulEvents.SubscribeSpec.SIZE);
        spec.set(JAVA_INT, SoulEvents.SubscribeSpec.kind, kind);
        spec.set(JAVA_INT, SoulEvents.SubscribeSpec.priority, priority);
        spec.set(JAVA_INT, SoulEvents.SubscribeSpec.flags, flags);
        spec.set(ADDRESS, SoulEvents.SubscribeSpec.run, run);
        spec.set(ADDRESS, SoulEvents.SubscribeSpec.user, user);
        MemorySegment out = s.alloc(8);
        Ctx.check(SoulEvents.subscribe(Native.plugin, spec, out), "subscribe");
        return out.get(JAVA_LONG, 0);
    }

    // ----- Access lists

    /**
     * Adds or removes an entry of an access list ({@code SoulServer.access_list}) and nothing else, as Bukkit does:
     * servers before 1.13 also kick who is banned or not whitelisted any more, as the commands do. The call's status.
     */
    public static int accessSet(int list, UUID player, String name, boolean add, String reason) {
        return accessSet(list, player, name, add, reason, "", 0, 0);
    }

    /**
     * {@link #accessSet} for a ban with its source (empty: the server), its end (0: none) and the time it was made
     * (0: now), both in milliseconds since the epoch. Servers before 1.17 know bans for good by the server only, those
     * before 1.18 make every ban now.
     */
    static int accessSet(
            int list, UUID player, String name, boolean add, String reason, String source, long expires, long created) {
        var s = Native.scratchKept();
        MemorySegment entry = s.alloc(SoulServer.AccessEntry.SIZE);
        entry.fill((byte) 0);
        entry.set(JAVA_INT, SoulServer.AccessEntry.size, (int) SoulServer.AccessEntry.SIZE);
        entry.set(JAVA_INT, SoulServer.AccessEntry.list, list);
        entry.asSlice(SoulServer.AccessEntry.player, SoulCore.Uuid.SIZE).copyFrom(s.uuid(player));
        entry.asSlice(SoulServer.AccessEntry.name, SoulCore.Str.SIZE).copyFrom(s.str(name == null ? "" : name));
        entry.asSlice(SoulServer.AccessEntry.reason, SoulCore.Str.SIZE).copyFrom(s.str(reason == null ? "" : reason));
        entry.set(JAVA_LONG, SoulServer.AccessEntry.expires, expires);
        entry.asSlice(SoulServer.AccessEntry.source, SoulCore.Str.SIZE).copyFrom(s.str(source));
        entry.set(JAVA_LONG, SoulServer.AccessEntry.created, created);
        return SoulServer.hostMinor() < 13
                ? SoulServer.access_set(Native.plugin, entry, add ? 1 : 0)
                : SoulServer.access_write(Native.plugin, entry, add ? 1 : 0);
    }

    /**
     * Changes a server setting ({@code SoulServer.server_setting}) and nothing else, as Bukkit's setters do; false from
     * a server before 1.13, which only has the ways of its commands.
     */
    static boolean setting(int setting, int value, String what) {
        if (SoulServer.hostMinor() < 13) {
            return false;
        }
        Ctx.check(SoulServer.set_setting(Native.plugin, setting, value), what);
        return true;
    }

    // ----- Values

    /** A {@code Value} record as a number (floats, integers and booleans). */
    public static double number(MemorySegment value) {
        return switch (value.get(JAVA_INT, SoulCore.Value.tag)) {
            case SoulCore.VALUE_TAG_FLOAT -> value.get(JAVA_DOUBLE, SoulCore.Value.f);
            case SoulCore.VALUE_TAG_INT, SoulCore.VALUE_TAG_BOOL -> value.get(JAVA_LONG, SoulCore.Value.i);
            default -> 0;
        };
    }

    /** A {@code Value} record holding a float. */
    public static MemorySegment floatValue(double v) {
        MemorySegment rec = Native.scratchKept().alloc(SoulCore.Value.SIZE);
        rec.fill((byte) 0);
        rec.set(JAVA_INT, SoulCore.Value.tag, SoulCore.VALUE_TAG_FLOAT);
        rec.set(JAVA_DOUBLE, SoulCore.Value.f, v);
        rec.set(JAVA_LONG, SoulCore.Value.i, (long) v);
        return rec;
    }

    /** An entity property as a number; {@code status[0]} gets the call's status. */
    public static double prop(UUID entity, int prop, int[] status) {
        var s = Native.scratchKept();
        MemorySegment out = s.alloc(SoulCore.Value.SIZE);
        int st = SoulEntities.get(Ctx.current(), s.uuid(entity), prop, out);
        if (status != null) {
            status[0] = st;
        }
        return st == SoulCore.STATUS_OK ? number(out) : 0;
    }

    /** Sets an entity property to a number; the call's status. */
    public static int setProp(UUID entity, int prop, double value) {
        var s = Native.scratchKept();
        return SoulEntities.set(Ctx.current(), s.uuid(entity), prop, floatValue(value));
    }

    /** A plain or JSON text record. */
    public static MemorySegment text(String text, boolean json) {
        return Native.scratchKept().text(text, json ? SoulCore.TEXT_FORMAT_JSON : SoulCore.TEXT_FORMAT_PLAIN);
    }

    /** An empty {@code Str}-sized address for unused record fields. */
    static void clearStr(MemorySegment rec, long offset) {
        rec.set(ADDRESS, offset + SoulCore.Str.ptr, MemorySegment.NULL);
        rec.set(JAVA_LONG, offset + SoulCore.Str.len, 0);
    }
}

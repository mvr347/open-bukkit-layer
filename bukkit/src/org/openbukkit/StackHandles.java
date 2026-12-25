// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.function.ToLongFunction;
import org.bukkit.Material;
import org.openbukkit.abi.SoulCore;
import org.openbukkit.jvm.Native;

/**
 * The server's handles of stacks with components that one inventory write lends to the host. The
 * handles of the last stacks written stay for the next write (a menu filled again and again), so
 * that only a stack not written lately goes through NBT. The host copies the stack of a handle
 * into the slot and nothing changes a kept handle's stack, so slots never share one.
 *
 * <p>A stack is known by its state: type, amount and the {@link VItemMeta} object, which never
 * changes while a stack holds it ({@link VItemStack}), so a changed stack is another one. A stack
 * built anew with the same NBT as a kept one (a menu that builds its items each time it opens, a
 * filler item in many slots) takes that one's handle. A handle is not released while a write
 * uses it, on any thread.
 */
final class StackHandles implements AutoCloseable {
    /** How many handles stay: a few full menus. */
    private static final int KEPT = 256;
    /** The longest NBT whose handle stays: full containers and plugins' stored items do not. */
    private static final int KEPT_LENGTH = 4096;
    /** The longest NBT that is kept itself, to know equal stacks by. */
    private static final int CONTENT_LENGTH = 1024;

    /** A stack's state; compares its meta by identity. */
    private record Key(Material type, int amount, VItemMeta meta) {
        @Override
        public boolean equals(Object o) {
            return o instanceof Key k && k.meta == meta && k.amount == amount && k.type == type;
        }

        @Override
        public int hashCode() {
            return (System.identityHashCode(meta) * 31 + amount) * 31 + type.ordinal();
        }
    }

    /** The binary NBT of a kept stack; compares its bytes. */
    private record Content(byte[] nbt, int hash) {
        @Override
        public boolean equals(Object o) {
            return o instanceof Content c && c.hash == hash && Arrays.equals(c.nbt, nbt);
        }

        @Override
        public int hashCode() {
            return hash;
        }
    }

    private static final class Entry {
        final long handle;
        /** Its key in {@link #SAME}, null for a stack without one. */
        final Content content;
        /** How many writes use it now, and how many keys of {@link #LAST} name it. */
        int users = 1;

        int keys;

        Entry(long handle, Content content) {
            this.handle = handle;
            this.content = content;
        }
    }

    /** By last use; also the lock of its entries. */
    private static final LinkedHashMap<Key, Entry> LAST = new LinkedHashMap<>(16, 0.75f, true);
    /** The entries of {@link #LAST} by their NBT. */
    private static final HashMap<Content, Entry> SAME = new HashMap<>();

    private final List<Entry> used;
    private final ToLongFunction<StackNbt> make;

    /** For a write of up to {@code stacks} stacks; {@code make} gives a new handle for a stack's NBT or fails. */
    StackHandles(int stacks, ToLongFunction<StackNbt> make) {
        used = new ArrayList<>(stacks);
        this.make = make;
    }

    /**
     * The handle of a stack, valid until {@link #close}; 0 (the empty stack) for none. Fails for
     * a stack the server refuses. Uses the thread's scratch memory.
     */
    long of(VItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            return SoulCore.ITEM_STACK_EMPTY;
        }
        Key key = new Key(stack.getType(), stack.getAmount(), stack.sharedMeta());
        synchronized (LAST) {
            Entry e = LAST.get(key);
            if (e != null) {
                e.users++;
                used.add(e);
                return e.handle;
            }
        }
        // from the key, not the stack: a handle never outlives the state it is known by
        StackNbt nbt = StackNbt.of(VItemStack.nbtOf(key.type, key.amount, key.meta));
        Content content = nbt.binary() != null && nbt.length() <= CONTENT_LENGTH
                ? new Content(nbt.binary(), Arrays.hashCode(nbt.binary()))
                : null;
        if (content != null) {
            synchronized (LAST) {
                Entry e = SAME.get(content);
                if (e != null) {
                    e.users++;
                    used.add(e);
                    keep(key, e);
                    return e.handle;
                }
            }
        }
        Native.scratch();
        Entry e = new Entry(make.applyAsLong(nbt), content);
        used.add(e);
        if (nbt.length() <= KEPT_LENGTH) {
            synchronized (LAST) {
                keep(key, e);
            }
        }
        return e.handle;
    }

    /** Names {@code e} by {@code key}, for the last {@link #KEPT} keys. */
    private static void keep(Key key, Entry e) {
        // The key's own use of it, until it leaves the map.
        e.users++;
        e.keys++;
        if (e.content != null) SAME.putIfAbsent(e.content, e);
        Entry other = LAST.put(key, e);
        if (other != null) {
            forget(other);
        }
        Iterator<Entry> oldest = LAST.values().iterator();
        while (LAST.size() > KEPT) {
            Entry old = oldest.next();
            oldest.remove();
            forget(old);
        }
    }

    /** One key less. */
    private static void forget(Entry e) {
        if (--e.keys == 0 && e.content != null) SAME.remove(e.content, e);
        leave(e);
    }

    /** One use less; the last one releases the handle. */
    private static void leave(Entry e) {
        if (--e.users == 0) {
            Api.release(e.handle);
        }
    }

    @Override
    public void close() {
        if (used.isEmpty()) {
            return;
        }
        synchronized (LAST) {
            used.forEach(StackHandles::leave);
        }
        used.clear();
    }
}

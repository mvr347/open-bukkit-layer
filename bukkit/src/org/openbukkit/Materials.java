// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.JAVA_INT;

import java.lang.foreign.MemorySegment;
import java.util.Arrays;
import java.util.Locale;
import org.bukkit.Material;
import org.openbukkit.abi.*;
import org.openbukkit.jvm.Native;

/** Block state ids ↔ {@link Material}, cached in arrays indexed by state id and by ordinal. */
public final class Materials {
    private Materials() {}

    /**
     * The materials of the state ids below its length, filled as they are asked for. Final and of
     * a fixed length, so that the hot path reads neither the field nor the length again; a
     * Minecraft version has fewer states than this.
     */
    private static final Material[] BY_STATE = new Material[1 << 15];

    /** The materials of state ids from {@code BY_STATE.length} on (more states than expected). */
    private static Material[] beyond = new Material[0];

    private static final int[] STATE = new int[Material.values().length];

    static {
        Arrays.fill(STATE, -1);
    }

    /** The materials before the first legacy one (Bukkit declares the legacy ones last). */
    private static final Material[] MODERN = modern();

    private static Material[] modern() {
        Material[] all = Material.values();
        int n = 0;
        while (n < all.length && !all[n].isLegacy()) {
            n++;
        }
        return Arrays.copyOf(all, n);
    }

    /**
     * {@code Material.values()} for plugins, as on Paper: without the legacy materials. On a server
     * of an older Minecraft version it still lists the newer ones (plugins' switch tables index it
     * by ordinal); those are neither blocks nor items there ({@code isBlock()}, {@code isItem()}).
     */
    public static Material[] modernValues() {
        return MODERN.clone();
    }

    /** Materials whose missing block was logged (once each). */
    private static final java.util.Set<Material> NO_BLOCK = java.util.concurrent.ConcurrentHashMap.newKeySet();

    /** The material of a block state id. */
    public static Material of(int state) {
        if (state >= 0 && state < BY_STATE.length) {
            Material m = BY_STATE[state];
            if (m != null) {
                return m;
            }
        }
        return slow(state);
    }

    private static synchronized Material slow(int state) {
        int over = state - BY_STATE.length;
        if (over >= 0 && over < beyond.length && beyond[over] != null) {
            return beyond[over];
        }
        Native.scratch();
        String name = Native.readString(buf -> SoulBlocks.state_text(Native.plugin, state, buf));
        if (name == null) {
            return Material.AIR;
        }
        int props = name.indexOf('[');
        String key = (props < 0 ? name : name.substring(0, props)).replace("minecraft:", "");
        Material m = Material.getMaterial(key.toUpperCase(Locale.ROOT));
        if (m == null) {
            m = Material.AIR;
        }
        if (state >= 0 && state < BY_STATE.length) {
            BY_STATE[state] = m;
        } else if (over >= 0) {
            if (over >= beyond.length) {
                beyond = Arrays.copyOf(beyond, Math.max(over + 1, beyond.length * 2));
            }
            beyond[over] = m;
        }
        return m;
    }

    /** The default block state id of a block material. */
    public static int state(Material m) {
        int id = STATE[m.ordinal()];
        if (id >= 0) {
            return id;
        }
        // A legacy material (a plugin without api-version): today's block.
        Material block = m.isLegacy() ? LegacyMaterials.modern(m, 0, false) : m;
        var s = Native.scratch();
        MemorySegment out = s.alloc(4);
        int status = SoulBlocks.parse_state(Native.plugin, s.str(block.getKey().toString()), out);
        if (status != SoulCore.STATUS_OK && !block.isBlock()) {
            // Paper's answer for a material that is no block; on an older server also new blocks.
            String message = block + " is not a block on this server (Minecraft " + VServer.MINECRAFT + ")";
            if (NO_BLOCK.add(block)) {
                Native.log(SoulCore.LOG_LEVEL_WARN, message);
            }
            throw new IllegalArgumentException(message);
        }
        Ctx.check(status, "block state of " + m);
        id = out.get(JAVA_INT, 0);
        STATE[m.ordinal()] = id;
        return id;
    }

    /** The Bukkit instrument of a note block {@code instrument} value ({@code harp}, {@code basedrum}...). */
    public static org.bukkit.Instrument instrument(String value) {
        return BlockSystemEvents.instrument(value);
    }
}

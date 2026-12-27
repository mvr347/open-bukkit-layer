// SPDX-License-Identifier: Apache-2.0
package org.openbukkit.apis;

import java.util.Objects;
import java.util.UUID;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.block.data.BlockData;
import org.bukkit.entity.EntityType;
import org.bukkit.plugin.Plugin;
import org.openbukkit.apis.PluginCallException.Code;

/**
 * The protection plugins of this server, whatever they are built on: one question reaches native,
 * WebAssembly and Paper ones ({@link PluginApis#protection}). Ask before your plugin changes blocks by
 * itself, as a tree cutter, an area mining tool or a spell does.
 *
 * <pre>{@code
 * Protection protection = PluginApis.of(this).protection();
 *
 * if (protection.available()) {
 *     boolean allowed = protection.may(
 *             player.getUniqueId(), Protection.Action.BREAK, block.getLocation(), block.getBlockData());
 * }
 * }</pre>
 *
 * <h2>What an answer means</h2>
 *
 * The plugins are asked by their priority until one allows or refuses. It is allowed when none of them
 * decides, also when there is none. A plugin that fails while it is asked refuses. The answer is a
 * question's: nothing is reserved, and nothing stops a plugin that does not ask.
 *
 * <h2>No answer</h2>
 *
 * A question that cannot be answered throws a {@link PluginCallException}, it never says "allowed". Treat
 * it as a no, or ask again. {@link Code#NOT_AVAILABLE}: the server cannot do it, as on Paper ({@link
 * #available} is false); ask the plugins you know there, as before.
 *
 * <h2>Threads</h2>
 *
 * Ask from {@code onEnable} on ({@link Code#WRONG_PHASE} before), on every thread. Off the main thread a
 * question never waits for another thread, as the main thread may be waiting for yours: when a protection
 * plugin would have to, it ends with {@link Code#BUSY}. Ask again later then, or on the main thread.
 */
public final class Protection {
    /** The most blocks of a box for {@link #mayArea}: a chunk 512 blocks high. */
    public static final int MAX_AREA = 131_072;

    /** What a player wants to do. */
    public enum Action {
        /** Placing a block. */
        PLACE(1),
        /** Breaking the block. */
        BREAK(2),
        /** Using the block (a door, a button, a chest) or an entity (one to ride, an item frame). */
        INTERACT(3),
        /** Hurting an entity. */
        DAMAGE(4),
        /** Entering the place. */
        ENTER(5);

        final int number;

        Action(int number) {
            this.number = number;
        }
    }

    /** What a player wants to do with the blocks of a box. */
    public enum AreaAction {
        /** Placing blocks. */
        PLACE(1),
        /** Breaking blocks. */
        BREAK(2),
        /** Replacing blocks: allowed where both breaking and placing are. */
        EDIT(6);

        final int number;

        AreaAction(int number) {
            this.number = number;
        }
    }

    private final Plugin plugin;

    Protection(Plugin plugin) {
        this.plugin = plugin;
    }

    /**
     * Whether this server can ask its protection plugins. False on Paper and on a Soulshale server that is
     * too old: then every question throws {@link Code#NOT_AVAILABLE}. True does not mean that there is a
     * protection plugin.
     */
    public boolean available() {
        return Bridge.PROTECTION;
    }

    /**
     * Whether a player may do something at a block. The protection plugins do not learn which block it is
     * about: say it if you know it ({@link #may(UUID, Action, Location, BlockData)}), as some have other
     * rules for chests or doors.
     *
     * @param player the player, null for none (a machine, an explosion)
     * @param at the block, or where the entity stands
     * @throws PluginCallException when there is no answer
     */
    public boolean may(UUID player, Action action, Location at) {
        return ask(player, action, at, null, null, null);
    }

    /**
     * Whether a player may do something at a block, which you name: the one that is used or broken, or the
     * one to be placed.
     *
     * @param player the player, null for none (a machine, an explosion)
     * @param block the block, null when you do not know it; the server does not look it up
     * @throws PluginCallException when there is no answer
     */
    public boolean may(UUID player, Action action, Location at, BlockData block) {
        return ask(player, action, at, block, null, null);
    }

    /**
     * Whether a player may hurt ({@link Action#DAMAGE}) or use ({@link Action#INTERACT}) an entity:
     * {@code may(id, Action.DAMAGE, cow.getLocation(), cow.getType(), cow.getUniqueId())}.
     *
     * @param player the player, null for none (a machine, an explosion)
     * @param at where the entity stands
     * @param type its kind, null when you do not know it
     * @param entity its UUID, null for one that is not there yet
     * @throws PluginCallException when there is no answer; {@link Code#INVALID_ARGUMENT} for another action
     */
    public boolean may(UUID player, Action action, Location at, EntityType type, UUID entity) {
        if (action != Action.DAMAGE && action != Action.INTERACT) {
            throw new PluginCallException(Code.INVALID_ARGUMENT, "entities are hurt or used, not " + action);
        }
        return ask(player, action, at, null, type, entity);
    }

    private boolean ask(UUID player, Action action, Location at, BlockData block, EntityType type, UUID entity) {
        Objects.requireNonNull(action, "action");
        return Bridge.may(
                plugin,
                player,
                action.number,
                world(at),
                at.getBlockX(),
                at.getBlockY(),
                at.getBlockZ(),
                block,
                type,
                entity);
    }

    /**
     * Which blocks of a box a player may change, asked at once. For tools that change many blocks: a
     * protection plugin may be stricter here than for a single block, or more lenient for a player with a
     * permission for such tools. So do not also ask {@link #may} for the same blocks.
     *
     * <p>Some protection plugins are asked for each block. Ask for large boxes on another thread, never on
     * the main thread.
     *
     * @param player the player, null for none
     * @param corner a corner of the box, which belongs to it
     * @param opposite the opposite corner, which belongs to it too, in the same world
     * @throws PluginCallException when there is no answer; {@link Code#LIMIT} for more than {@link
     *     #MAX_AREA} blocks: ask for parts of the box then
     */
    public Area mayArea(UUID player, AreaAction action, Location corner, Location opposite) {
        Objects.requireNonNull(action, "action");
        World world = world(corner);
        if (!world.equals(world(opposite))) {
            throw new PluginCallException(Code.INVALID_ARGUMENT, "the corners are in different worlds");
        }
        int[] a = {corner.getBlockX(), corner.getBlockY(), corner.getBlockZ()};
        int[] b = {opposite.getBlockX(), opposite.getBlockY(), opposite.getBlockZ()};
        int[] min = new int[3];
        int[] max = new int[3];
        for (int i = 0; i < 3; i++) {
            min[i] = Math.min(a[i], b[i]);
            max[i] = Math.max(a[i], b[i]);
        }
        Object[] answer = Bridge.mayArea(plugin, player, action.number, world, min, max);
        return new Area(min, max, (int) answer[0], (long[]) answer[1]);
    }

    private static World world(Location at) {
        World world = at.getWorld();
        if (world == null) {
            throw new PluginCallException(Code.INVALID_ARGUMENT, "the location has no world");
        }
        return world;
    }

    /** The answer for a box ({@link #mayArea}). */
    public static final class Area {
        private static final int ALLOW = 1;
        private static final int MIXED = 3;

        private final int[] min;
        private final int[] max;
        /** One bit per block, the lowest of the first word first, x before z before y. */
        private final long[] refused;

        private final int refusedCount;

        Area(int[] min, int[] max, int answer, long[] refused) {
            this.min = min;
            this.max = max;
            this.refused = refused;
            if (answer != ALLOW && answer != MIXED) {
                // Refused as a whole.
                java.util.Arrays.fill(refused, -1);
                this.refusedCount = size();
                return;
            }
            int count = 0;
            for (long word : refused) {
                count += Long.bitCount(word);
            }
            this.refusedCount = count;
        }

        /** How many blocks the box has. */
        public int size() {
            return (max[0] - min[0] + 1) * (max[1] - min[1] + 1) * (max[2] - min[2] + 1);
        }

        /** How many blocks of the box are refused. */
        public int refusedCount() {
            return refusedCount;
        }

        /** Whether every block of the box is allowed. */
        public boolean allowed() {
            return refusedCount == 0;
        }

        /** Whether the block is allowed; false for one outside the box, which was not asked for. */
        public boolean allows(int x, int y, int z) {
            if (x < min[0] || x > max[0] || y < min[1] || y > max[1] || z < min[2] || z > max[2]) {
                return false;
            }
            int sizeX = max[0] - min[0] + 1;
            int sizeZ = max[2] - min[2] + 1;
            int at = ((y - min[1]) * sizeZ + (z - min[2])) * sizeX + (x - min[0]);
            return (refused[at >> 6] >>> at & 1) == 0;
        }
    }
}

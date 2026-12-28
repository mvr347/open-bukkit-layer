// SPDX-License-Identifier: Apache-2.0
package org.openbukkit.apis;

import org.openbukkit.apis.PluginCallException.Code;

/**
 * A box of blocks in a world, outside of which nothing may change. All corners belong to it.
 *
 * @param world the id of the world, as {@code World.getKey()} tells it: {@code minecraft:overworld}
 */
public record Area(String world, int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {
    /** Whether a block of the world with this id lies in it. */
    public boolean contains(String world, int x, int y, int z) {
        return this.world.equals(world) && x >= minX && x <= maxX && y >= minY && y <= maxY && z >= minZ && z <= maxZ;
    }

    static Area read(Data area) {
        Data a = area.data("from");
        Data b = area.data("to");
        int[] ends = new int[6];
        String[] names = {"x", "y", "z"};
        for (int i = 0; i < names.length; i++) {
            int one = whole(a, names[i]);
            int other = whole(b, names[i]);
            ends[i] = Math.min(one, other);
            ends[i + 3] = Math.max(one, other);
        }
        return new Area(area.text("world"), ends[0], ends[1], ends[2], ends[3], ends[4], ends[5]);
    }

    private static int whole(Data corner, String name) {
        long value = corner.integer(name);
        if (value != (int) value) {
            throw new PluginCallException(Code.INVALID_ARGUMENT, "the field " + name + ": " + value + " is too far");
        }
        return (int) value;
    }
}

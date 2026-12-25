// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Random;
import java.util.concurrent.ThreadLocalRandom;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Tag;
import org.bukkit.block.BlockFace;

/**
 * {@code generateTree} of a chorus plant. Unlike the server's feature Paper checks neither the
 * ground nor the block at the start: the first stem replaces it and the call always answers true.
 */
final class ChorusTree {
    /** {@code UPDATE_CLIENTS}: the shapes around change too, so an unsupported plant breaks a tick later. */
    static final int UPDATE_FLAGS = 2;

    private static final int SPREAD = 8;
    private static final int BRANCHINGS = 4;
    private static final BlockFace[] SIDES = {BlockFace.NORTH, BlockFace.EAST, BlockFace.SOUTH, BlockFace.WEST};
    private static final BlockFace[] FACES = {
        BlockFace.DOWN, BlockFace.UP, BlockFace.NORTH, BlockFace.SOUTH, BlockFace.WEST, BlockFace.EAST
    };

    /** The block states the plant grows between. */
    interface Reader {
        int state(int x, int y, int z);
    }

    /** Takes each block of the plant, some more than once as they connect. */
    interface Writer {
        void set(int x, int y, int z, int state);
    }

    private record Pos(int x, int y, int z) {
        Pos to(BlockFace face, int by) {
            return new Pos(x + face.getModX() * by, y + face.getModY() * by, z + face.getModZ() * by);
        }
    }

    private final Reader reader;
    private final Writer writer;
    private final Random random;
    private final Pos start;

    private ChorusTree(Location at, Random random, Reader reader, Writer writer) {
        this.reader = reader;
        this.writer = writer;
        this.random = random == null ? ThreadLocalRandom.current() : random;
        this.start = new Pos(at.getBlockX(), at.getBlockY(), at.getBlockZ());
    }

    /** Grows a plant at {@code at}; {@code reader} must see what {@code writer} has set. */
    static void grow(Location at, Random random, Reader reader, Writer writer) {
        var tree = new ChorusTree(at, random, reader, writer);
        tree.stem(tree.start);
        tree.branch(tree.start, 0);
    }

    /** The blocks of a plant that would grow, each once with its last state, in the order last set. */
    static List<Trees.Placed> plan(Location at, Random random, Reader world) {
        var blocks = new LinkedHashMap<Pos, Trees.Placed>();
        grow(
                at,
                random,
                (x, y, z) -> {
                    var placed = blocks.get(new Pos(x, y, z));
                    return placed == null ? world.state(x, y, z) : placed.state();
                },
                (x, y, z, state) -> blocks.putLast(new Pos(x, y, z), new Trees.Placed(x, y, z, state)));
        return new ArrayList<>(blocks.values());
    }

    private void branch(Pos from, int depth) {
        int height = random.nextInt(4) + (depth == 0 ? 2 : 1);
        for (int i = 1; i <= height; i++) {
            Pos next = from.to(BlockFace.UP, i);
            if (!free(next, null)) return;
            stem(next);
            stem(next.to(BlockFace.DOWN, 1));
        }
        Pos top = from.to(BlockFace.UP, height);
        boolean branched = false;
        if (depth < BRANCHINGS) {
            int tries = random.nextInt(4) + (depth == 0 ? 1 : 0);
            for (int i = 0; i < tries; i++) {
                BlockFace side = SIDES[random.nextInt(SIDES.length)];
                Pos next = top.to(side, 1);
                if (Math.abs(next.x - start.x) < SPREAD
                        && Math.abs(next.z - start.z) < SPREAD
                        && empty(next)
                        && empty(next.to(BlockFace.DOWN, 1))
                        && free(next, side.getOppositeFace())) {
                    branched = true;
                    stem(next);
                    stem(top);
                    branch(next, depth + 1);
                }
            }
        }
        if (!branched) {
            writer.set(top.x, top.y, top.z, NativeAccess.stateId("minecraft:chorus_flower[age=5]"));
        }
    }

    /** Whether nothing is beside {@code pos}, whatever is at {@code except}. */
    private boolean free(Pos pos, BlockFace except) {
        for (BlockFace side : SIDES) {
            if (side != except && !empty(pos.to(side, 1))) return false;
        }
        return true;
    }

    private boolean empty(Pos pos) {
        return material(pos).isAir();
    }

    private Material material(Pos pos) {
        int state = reader.state(pos.x, pos.y, pos.z);
        return state < 0 ? Material.AIR : Materials.of(state);
    }

    /** Sets a stem connected to the plant around it and to ground that supports it. */
    private void stem(Pos pos) {
        var text = new StringBuilder("minecraft:chorus_plant[");
        for (BlockFace face : FACES) {
            Material beside = material(pos.to(face, 1));
            boolean connected = beside == Material.CHORUS_PLANT
                    || beside == Material.CHORUS_FLOWER
                    || face == BlockFace.DOWN && supports(beside);
            if (face != FACES[0]) text.append(',');
            text.append(face.name().toLowerCase(java.util.Locale.ROOT))
                    .append('=')
                    .append(connected);
        }
        writer.set(pos.x, pos.y, pos.z, NativeAccess.stateId(text.append(']').toString()));
    }

    private static boolean supports(Material ground) {
        Tag<Material> tag = org.bukkit.Bukkit.getTag(
                Tag.REGISTRY_BLOCKS, NamespacedKey.minecraft("supports_chorus_plant"), Material.class);
        return tag != null && tag.isTagged(ground);
    }
}

// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;

import java.lang.foreign.MemorySegment;
import java.util.ArrayList;
import java.util.List;
import org.bukkit.Location;
import org.bukkit.TreeType;
import org.bukkit.block.BlockState;
import org.openbukkit.abi.*;
import org.openbukkit.jvm.Native;

/**
 * {@code generateTree}: Vanilla's configured tree features of the data packs, placed by the
 * server as a growing sapling places them ({@code SoulWorlds.place_feature}).
 */
final class Trees {
    private Trees() {}

    /** The configured feature a tree type grows; in a generating region the wild huge fungi. */
    private static String feature(TreeType type, boolean live) {
        return switch (type) {
            case TREE -> "minecraft:oak";
            case BIG_TREE -> "minecraft:fancy_oak";
            case REDWOOD -> "minecraft:spruce";
            case TALL_REDWOOD -> "minecraft:pine";
            case BIRCH -> "minecraft:birch";
            case JUNGLE -> "minecraft:mega_jungle_tree";
            case SMALL_JUNGLE -> "minecraft:jungle_tree_no_vine";
            case COCOA_TREE -> "minecraft:jungle_tree";
            case JUNGLE_BUSH -> "minecraft:jungle_bush";
            case RED_MUSHROOM -> "minecraft:huge_red_mushroom";
            case BROWN_MUSHROOM -> "minecraft:huge_brown_mushroom";
            case SWAMP -> "minecraft:swamp_oak";
            case ACACIA -> "minecraft:acacia";
            case DARK_OAK -> "minecraft:dark_oak";
            case MEGA_REDWOOD -> "minecraft:mega_spruce";
            case MEGA_PINE -> "minecraft:mega_pine";
            case TALL_BIRCH -> "minecraft:super_birch_bees_0002";
            case CHORUS_PLANT -> throw new IllegalArgumentException("a chorus plant is no feature here: ChorusTree");
            case CRIMSON_FUNGUS -> live ? "minecraft:crimson_fungus_planted" : "minecraft:crimson_fungus";
            case WARPED_FUNGUS -> live ? "minecraft:warped_fungus_planted" : "minecraft:warped_fungus";
            case AZALEA -> "minecraft:azalea_tree";
            case MANGROVE -> "minecraft:mangrove";
            case TALL_MANGROVE -> "minecraft:tall_mangrove";
            case CHERRY -> "minecraft:cherry";
            case PALE_OAK -> "minecraft:pale_oak";
            case PALE_OAK_CREAKING -> "minecraft:pale_oak_creaking";
            case RED_POPLAR -> "minecraft:red_poplar";
            case ORANGE_POPLAR -> "minecraft:orange_poplar";
            case YELLOW_POPLAR -> "minecraft:yellow_poplar";
        };
    }

    /** The tree type of the feature a sapling, mushroom or fungus grows; null for one without a type. */
    static TreeType type(String feature) {
        return switch (feature) {
            case "minecraft:oak", "minecraft:oak_bees_005" -> TreeType.TREE;
            case "minecraft:fancy_oak", "minecraft:fancy_oak_bees_005" -> TreeType.BIG_TREE;
            case "minecraft:spruce" -> TreeType.REDWOOD;
            case "minecraft:pine" -> TreeType.TALL_REDWOOD;
            case "minecraft:mega_spruce" -> TreeType.MEGA_REDWOOD;
            case "minecraft:mega_pine" -> TreeType.MEGA_PINE;
            case "minecraft:birch", "minecraft:birch_bees_005" -> TreeType.BIRCH;
            case "minecraft:mega_jungle_tree" -> TreeType.JUNGLE;
            case "minecraft:jungle_tree_no_vine" -> TreeType.SMALL_JUNGLE;
            case "minecraft:acacia" -> TreeType.ACACIA;
            case "minecraft:dark_oak" -> TreeType.DARK_OAK;
            case "minecraft:cherry", "minecraft:cherry_bees_005" -> TreeType.CHERRY;
            case "minecraft:pale_oak", "minecraft:pale_oak_bonemeal" -> TreeType.PALE_OAK;
            case "minecraft:mangrove" -> TreeType.MANGROVE;
            case "minecraft:tall_mangrove" -> TreeType.TALL_MANGROVE;
            case "minecraft:azalea_tree" -> TreeType.AZALEA;
            case "minecraft:red_poplar" -> TreeType.RED_POPLAR;
            case "minecraft:orange_poplar" -> TreeType.ORANGE_POPLAR;
            case "minecraft:yellow_poplar" -> TreeType.YELLOW_POPLAR;
            case "minecraft:huge_red_mushroom" -> TreeType.RED_MUSHROOM;
            case "minecraft:huge_brown_mushroom" -> TreeType.BROWN_MUSHROOM;
            case "minecraft:crimson_fungus_planted" -> TreeType.CRIMSON_FUNGUS;
            case "minecraft:warped_fungus_planted" -> TreeType.WARPED_FUNGUS;
            default -> null;
        };
    }

    /** A block the feature set: its position and numeric state. */
    record Placed(int x, int y, int z, int state) {}

    /** {@code World.generateTree}: whether the tree of {@code type} grew at {@code at}. */
    static boolean grow(VWorld world, Location at, java.util.Random random, TreeType type) {
        if (type == TreeType.CHORUS_PLANT) {
            ChorusTree.grow(at, random, (x, y, z) -> NativeAccess.state(world, x, y, z), (x, y, z, state) -> {
                if (y >= world.getMinHeight() && y < world.getMaxHeight()) {
                    NativeAccess.setBlock(world, x, y, z, state, ChorusTree.UPDATE_FLAGS);
                }
            });
            return true;
        }
        return !place(world, at, random, type, false).isEmpty();
    }

    /**
     * Places (or with {@code capture} only plans) the tree of {@code type} at {@code at}: the
     * blocks it set, each once with its state after; empty when it did not grow there. The
     * random is the world's without {@code random}, else seeded from it.
     */
    private static List<Placed> place(
            VWorld world, Location at, java.util.Random random, TreeType type, boolean capture) {
        // The server grows nothing beside a chunk that is not loaded; on Paper the tree loads it.
        int cx = at.getBlockX() >> 4, cz = at.getBlockZ() >> 4;
        for (int x = cx - 1; x <= cx + 1; x++) {
            for (int z = cz - 1; z <= cz + 1; z++) {
                if (!world.isChunkLoaded(x, z)) {
                    NativeAccess.loadChunk(world.id, x, z);
                }
            }
        }
        return plan(world, at, random, type, capture, null, 0, 0, 0);
    }

    static List<Placed> plan(
            VWorld world,
            Location at,
            java.util.Random random,
            TreeType type,
            boolean capture,
            MemorySegment blocks,
            int x,
            int y,
            int z) {
        var s = Native.scratch();
        MemorySegment spec = s.alloc(SoulWorlds.FeatureSpec.SIZE);
        spec.fill((byte) 0);
        spec.set(JAVA_INT, SoulWorlds.FeatureSpec.size, (int) SoulWorlds.FeatureSpec.SIZE);
        MemorySegment.copy(
                s.str(feature(type, blocks == null)), 0, spec, SoulWorlds.FeatureSpec.feature, SoulCore.Str.SIZE);
        spec.set(JAVA_INT, SoulWorlds.FeatureSpec.origin + SoulCore.BlockPos.x, at.getBlockX());
        spec.set(JAVA_INT, SoulWorlds.FeatureSpec.origin + SoulCore.BlockPos.y, at.getBlockY());
        spec.set(JAVA_INT, SoulWorlds.FeatureSpec.origin + SoulCore.BlockPos.z, at.getBlockZ());
        int flags = capture ? SoulWorlds.FEATURE_FLAG_CAPTURE : 0;
        if (random != null) {
            flags |= SoulWorlds.FEATURE_FLAG_SEEDED;
            spec.set(JAVA_LONG, SoulWorlds.FeatureSpec.seed, random.nextLong());
        }
        spec.set(JAVA_INT, SoulWorlds.FeatureSpec.flags, flags);
        List<Placed> out = new ArrayList<>();
        int status = Native.forEach(
                sink -> blocks == null
                        ? SoulWorlds.place_feature(Ctx.current(), Api.world(world.id), spec, sink)
                        : SoulWorlds.plan_feature(
                                Native.plugin, spec, s.pos(x, y, z), s.items(blocks, blocks.byteSize() / 4), sink),
                item -> out.add(new Placed(
                        item.get(JAVA_INT, SoulWorlds.FeatureBlock.pos + SoulCore.BlockPos.x),
                        item.get(JAVA_INT, SoulWorlds.FeatureBlock.pos + SoulCore.BlockPos.y),
                        item.get(JAVA_INT, SoulWorlds.FeatureBlock.pos + SoulCore.BlockPos.z),
                        item.get(JAVA_INT, SoulWorlds.FeatureBlock.state))));
        if (status == SoulCore.STATUS_NOT_FOUND) {
            return List.of();
        }
        Ctx.check(status, "World.generateTree");
        return out;
    }

    private static List<Placed> planned(VWorld world, Location at, java.util.Random random, TreeType type) {
        return type == TreeType.CHORUS_PLANT
                ? ChorusTree.plan(at, random, (x, y, z) -> NativeAccess.state(world, x, y, z))
                : place(world, at, random, type, true);
    }

    /** {@code World.generateTree} with a {@code BlockChangeDelegate}: the delegate sets the blocks. */
    static boolean place(VWorld world, Location at, TreeType type, org.bukkit.BlockChangeDelegate delegate) {
        List<Placed> blocks = planned(world, at, null, type);
        for (Placed p : blocks) {
            // Paper ignores the delegate's answer.
            delegate.setBlockData(p.x(), p.y(), p.z(), VBlockData.of(p.state()));
        }
        return !blocks.isEmpty();
    }

    /**
     * {@code RegionAccessor.generateTree} with a consumer or a predicate: each planned block as a
     * state the consumer may change, set unless the predicate refuses it.
     */
    static boolean place(
            VWorld world,
            Location at,
            java.util.Random random,
            TreeType type,
            java.util.function.Consumer<? super BlockState> consumer,
            java.util.function.Predicate<? super BlockState> predicate) {
        List<Placed> blocks = planned(world, at, random, type);
        for (Placed p : blocks) {
            BlockState state =
                    VBlock.withState(world, p.x(), p.y(), p.z(), p.state()).getState();
            if (consumer != null) {
                consumer.accept(state);
            }
            if (predicate == null || predicate.test(state)) {
                state.update(true, true);
            }
        }
        return !blocks.isEmpty();
    }
}

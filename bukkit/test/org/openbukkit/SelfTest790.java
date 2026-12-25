// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_BYTE;
import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.util.ArrayList;
import java.util.List;
import org.bukkit.Material;
import org.bukkit.block.BlockState;
import org.bukkit.entity.EntityType;
import org.bukkit.util.BlockTransformer;
import org.bukkit.util.EntityTransformer;
import org.openbukkit.abi.SoulCore;
import org.openbukkit.abi.SoulSlots.GenBlockEntity;

/**
 * #790: the transformers of {@code AsyncStructureGenerateEvent} as the server runs them on a
 * structure part: block transformers in turn (each gets what the earlier made, the original and the
 * world's block), entity transformers on the structure's entity before it is added (keep or drop),
 * and a region that refuses every read and write.
 */
final class SelfTest790 {
    private SelfTest790() {}

    private static void check(boolean ok, String what) {
        if (!ok) {
            throw new AssertionError(what);
        }
    }

    /**
     * The block states of the test: without a server there is no block registry, so the states'
     * materials are given to the layer's state table as the server would report them.
     */
    private static int[] states(Material... materials) throws ReflectiveOperationException {
        var table = Materials.class.getDeclaredField("BY_STATE");
        table.setAccessible(true);
        Material[] byState = (Material[]) table.get(null);
        int[] ids = new int[materials.length];
        for (int i = 0; i < materials.length; i++) {
            ids[i] = byState.length - materials.length + i;
            byState[ids[i]] = materials[i];
        }
        return ids;
    }

    /** An unplaced block state, made as the layer makes one of a block without block entity. */
    private static BlockState block(int x, int y, int z, int state) throws Throwable {
        var make = VBlockState.class.getDeclaredField("NEW");
        make.setAccessible(true);
        return (BlockState) ((java.lang.invoke.MethodHandle) make.get(null)).invoke((VWorld) null, x, y, z, state);
    }

    static void run(VWorld world) throws Throwable {
        blocks(world);
        population(world);
        entities(world);
    }

    private static void population(VWorld world) throws Throwable {
        int[] ids = states(Material.STONE, Material.CHEST);
        existingTiles(world, ids[1]);
        treeArea(world);
        var region = VLimitedRegion.of(
                MemorySegment.ofArray(new int[48 * 48 * 16]), MemorySegment.NULL, 64, 16, 0, 0, null, world);
        var chest = VTileKinds.of(
                null,
                0,
                64,
                0,
                ids[1],
                Snbt.compound("{id:'minecraft:chest',Items:[{id:'minecraft:stone',count:3,Slot:0b}]}"));
        region.setBlockState(-16, 64, 31, chest);
        chest.put("Items", List.of());
        var saved = (VTileState) region.getBlockState(-16, 64, 31);
        check(
                saved.getInt("x", 0) == -16
                        && saved.getInt("z", 0) == 31
                        && VTileState.list(saved.get("Items")).size() == 1,
                "generation owns one independent copy at the target position");
        region.setBlockState(-16, 64, 31, saved);
        check(region.getTileEntities().size() == 1, "repeated placement replaces the staged block entity");
        try {
            region.setBlockState(-17, 64, 31, chest);
            check(false, "outside population area");
        } catch (IllegalArgumentException expected) {
            check(region.getTileEntities().size() == 1, "outside write leaves the area intact");
        }
        region.setBlockState(-16, 64, 31, block(0, 64, 0, ids[0]));
        check(region.getTileEntities().isEmpty(), "replaced chest is not emitted");
        var template = new VStructures.VStructure();
        template.palettes.add(List.of());
        template.entities.add(
                new VStructures.EntityEntry(0.5, 0, 0.5, 0, 0, 0, java.util.Map.of("id", "minecraft:witch")));
        template.place(
                region,
                new org.bukkit.util.BlockVector(0, 64, 0),
                true,
                org.bukkit.block.structure.StructureRotation.NONE,
                org.bukkit.block.structure.Mirror.NONE,
                0,
                1,
                new java.util.Random(0));
        check(
                region.getEntities().size() == 1
                        && region.getEntities().getFirst().getType() == EntityType.WITCH,
                "one structure entity in the generating region");
        VWorldGaps.Unspawned.release(region.getEntities().getFirst());
    }

    /** The area a tree in a neighbour chunk is planned on: the same blocks at the same places. */
    private static void treeArea(VWorld world) {
        int[] blocks = new int[48 * 48 * 16];
        for (int i = 0; i < blocks.length; i++) blocks[i] = i + 1;
        var region = VLimitedRegion.of(MemorySegment.ofArray(blocks), MemorySegment.NULL, 64, 16, 0, 0, null, world);
        try (var arena = Arena.ofConfined()) {
            for (int cx = -1; cx <= 1; cx++) {
                for (int cz = -1; cz <= 1; cz++) {
                    int[] moved = region.around(cx, cz, arena).toArray(JAVA_INT);
                    for (int i = 0; i < moved.length; i++) {
                        int x = i % 48 + cx * 16;
                        int z = i / 48 % 48 + cz * 16;
                        boolean inside = x >= 0 && x < 48 && z >= 0 && z < 48;
                        int expected = inside ? (i / (48 * 48) * 48 + z) * 48 + x + 1 : 0;
                        check(moved[i] == expected, "tree area around " + cx + " " + cz + " at " + i);
                    }
                }
            }
        }
        var outside = new org.bukkit.Location(world, 40, 70, 0);
        try {
            region.generateTree(outside, new java.util.Random(0), org.bukkit.TreeType.TREE);
            check(false, "a tree outside the area");
        } catch (IllegalArgumentException e) {
            check(
                    e.getMessage().equals("Coordinates 40, 70, 0 are not in the region"),
                    "Paper's refusal of a tree outside the area: " + e.getMessage());
        }
    }

    private static void existingTiles(VWorld world, int chest) {
        try (var scope = Arena.ofConfined()) {
            int[] blocks = new int[48 * 48 * 16];
            blocks[47 * 48] = chest;
            var region =
                    VLimitedRegion.of(MemorySegment.ofArray(blocks), MemorySegment.NULL, 64, 16, 0, 0, null, world);
            var expected = Snbt.compound(
                    "{id:'minecraft:chest',Items:[{id:'minecraft:stone',count:3,Slot:4b}],CustomName:'Box',extra:[I;1,2]}");
            byte[] named = BinaryNbt.write(expected);
            byte[] network = java.util.Arrays.copyOfRange(named, 2, named.length);
            network[0] = named[0];
            var kind = scope.allocateFrom("minecraft:chest");
            var data = scope.allocateFrom(JAVA_BYTE, network);
            var extended = java.lang.foreign.MemoryLayout.structLayout(GenBlockEntity.LAYOUT, JAVA_LONG);
            long stride = extended.byteSize();
            var recs = scope.allocate(extended, 2);
            var rec = recs.asSlice(stride, stride);
            recs.set(JAVA_INT, GenBlockEntity.size, (int) stride);
            rec.set(JAVA_INT, GenBlockEntity.size, (int) stride);
            rec.set(JAVA_INT, GenBlockEntity.area, 1);
            rec.set(JAVA_INT, GenBlockEntity.pos + SoulCore.BlockPos.x, -16);
            rec.set(JAVA_INT, GenBlockEntity.pos + SoulCore.BlockPos.y, 64);
            rec.set(JAVA_INT, GenBlockEntity.pos + SoulCore.BlockPos.z, 31);
            rec.set(ADDRESS, GenBlockEntity.kind + SoulCore.Str.ptr, kind);
            rec.set(JAVA_LONG, GenBlockEntity.kind + SoulCore.Str.len, kind.byteSize() - 1);
            rec.set(ADDRESS, GenBlockEntity.nbt + SoulCore.Bytes.ptr, data);
            rec.set(JAVA_LONG, GenBlockEntity.nbt + SoulCore.Bytes.len, data.byteSize());
            var items = scope.allocate(SoulCore.Items.LAYOUT);
            items.set(JAVA_LONG, SoulCore.Items.len, 2);
            items.set(ADDRESS, SoulCore.Items.ptr, recs);
            region.loadTiles(items, 1, scope);
            var list = region.getTileEntities();
            check(
                    list.size() == 1 && list.getFirst() instanceof org.bukkit.block.Chest,
                    "only this area's chest is visible");
            var first = (VTileState) list.getFirst();
            check(
                    first.getX() == -16
                            && first.getZ() == 31
                            && "Box".equals(((org.bukkit.block.Chest) first).getCustomName())
                            && VTileState.list(first.get("Items")).size() == 1,
                    "existing contents and coordinates come from the generating chunk");
            first.put("Items", List.of());
            ((int[]) first.get("extra"))[0] = 9;
            var another = (VTileState) region.getBlockState(-16, 64, 31);
            check(
                    ((int[]) another.get("extra"))[0] == 1
                            && VTileState.list(another.get("Items")).size() == 1,
                    "reading creates independent snapshots");
            region.setBlockState(-16, 64, 31, another);
            region.finish(MemorySegment.NULL);
            rec.set(JAVA_INT, GenBlockEntity.pos + SoulCore.BlockPos.x, -17);
            try {
                region.loadTiles(items, 1, scope);
                check(false, "out-of-area block entity");
            } catch (IllegalArgumentException expectedFailure) {
                check(region.getTileEntities().isEmpty(), "an outside record remains inaccessible");
            }
            rec.set(JAVA_INT, GenBlockEntity.pos + SoulCore.BlockPos.x, -16);
            region.loadTiles(items, 1, scope);
            var stale = (VTileState) region.getBlockState(-16, 64, 31);
            stale.put("Items", List.of());
            var fresh = (VTileState) region.getBlockState(-16, 64, 31);
            fresh.put("CustomName", "New");
            region.setBlockState(-16, 64, 31, fresh);
            try {
                region.setBlockState(-16, 64, 31, stale);
                check(false, "old slots must not replace the changed state");
            } catch (IllegalStateException expectedFailure) {
                var current = (VTileState) region.getBlockState(-16, 64, 31);
                check(
                        "New".equals(current.get("CustomName"))
                                && VTileState.list(current.get("Items")).size() == 1,
                        "stale snapshot leaves the current contents intact");
            }
        }
    }

    private static void blocks(VWorld world) throws Throwable {
        int[] ids = states(Material.STONE, Material.DIRT, Material.WATER);
        int stone = ids[0];
        int dirt = ids[1];
        int water = ids[2];
        List<String> seen = new ArrayList<>();
        BlockTransformer first = (region, x, y, z, current, state) -> {
            seen.add("first " + x + " " + y + " " + z + " " + current.getType());
            return current.getType() == Material.STONE ? dirtAt(x, y, z, dirt) : current;
        };
        BlockTransformer second = (region, x, y, z, current, state) -> {
            seen.add("second " + current.getType() + " " + state.getOriginal().getType() + " "
                    + state.getWorld().getType());
            return current;
        };
        var t = new StructureEvents.Transformers(world, 3, -2, List.of(first, second), List.of());
        BlockState placed = t.chain(48, 64, -32, block(48, 64, -32, stone), block(48, 64, -32, water));
        check(((VBlockState) placed).stateId() == dirt, "the first transformer's block is placed");
        check(
                seen.equals(List.of("first 48 64 -32 STONE", "second DIRT STONE WATER")),
                "transformers in turn: " + seen);
        check(t.region.getCenterChunkX() == 3 && t.region.getCenterChunkZ() == -2, "the region's centre");
        try {
            t.region.getType(48, 64, -32);
            check(false, "the region refuses reads");
        } catch (UnsupportedOperationException expected) {
            // the generating chunk cannot be reached from the transformer
        }
    }

    private static BlockState dirtAt(int x, int y, int z, int dirt) {
        try {
            return block(x, y, z, dirt);
        } catch (Throwable e) {
            throw new AssertionError(e);
        }
    }

    private static void entities(VWorld world) {
        String witch = "{id:\"minecraft:witch\",Pos:[1.5d,64.0d,-2.5d]}";
        List<String> seen = new ArrayList<>();
        EntityTransformer look = (region, x, y, z, entity, allowed) -> {
            seen.add(entity.getType() + " " + x + " " + y + " " + z + " " + allowed);
            return allowed;
        };
        var keep = new StructureEvents.Transformers(world, 0, -1, List.of(), List.of(look));
        check(witch.equals(keep.entity(witch)), "an entity no transformer changed keeps its data");
        check(
                seen.equals(List.of(EntityType.WITCH + " 1 64 -3 true")),
                "the entity as the transformer sees it: " + seen);
        EntityTransformer refuse = (region, x, y, z, entity, allowed) -> false;
        var drop = new StructureEvents.Transformers(world, 0, -1, List.of(), List.of(refuse, look));
        check(drop.entity(witch) == null, "a refused entity is not added");
        check(seen.get(seen.size() - 1).endsWith("false"), "later transformers see the refusal");
    }
}

// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.JAVA_DOUBLE;
import static java.lang.foreign.ValueLayout.JAVA_FLOAT;
import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;

import java.lang.foreign.MemorySegment;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.bukkit.World;
import org.bukkit.entity.Entity;
import org.openbukkit.abi.*;
import org.openbukkit.jvm.Native;

/**
 * Direct world access by block state id for the layer's plugin adapters ({@code compat/}): what
 * the Bukkit API has no form for (state ids, block entity and entity data as SNBT). Every call
 * goes straight to the host; nothing is copied into the Java heap.
 */
public final class NativeAccess {
    private NativeAccess() {}

    private static String[] names = new String[0];

    private static MemorySegment world(Native.Scratch s, World world) {
        return s.world(Api.handle(((VWorld) world).id));
    }

    private static boolean notLoaded(int status) {
        return status == SoulCore.status.NOT_LOADED || status == SoulCore.status.NOT_FOUND;
    }

    /** Writes of events fired while a world ticks, per world, in the order they were made. */
    private static final java.util.concurrent.ConcurrentHashMap<Integer, java.util.concurrent.ConcurrentLinkedQueue<Runnable>> DEFERRED =
            new java.util.concurrent.ConcurrentHashMap<>();

    /**
     * Whether a write that the running callback may not make (an event fired while its world
     * ticks, which only reads the world: WorldEdit's brush in PlayerInteractEvent) was queued for
     * the world's next tick. All writes queued in one tick run there in one task, in order.
     */
    private static boolean deferred(World world, int status, Runnable write) {
        if (status != SoulCore.status.WRONG_OWNER || Ctx.current().address() == 0) {
            return false;
        }
        PerfMonitor.recordWrongOwnerDefer("NativeAccess.deferred");
        int id = ((VWorld) world).id;
        boolean[] schedule = new boolean[1];
        var queue = DEFERRED.computeIfAbsent(id, k -> {
            schedule[0] = true;
            return new java.util.concurrent.ConcurrentLinkedQueue<>();
        });
        queue.add(write);
        if (schedule[0]) {
            Layer.server.scheduler.onWorld(id, () -> {
                var drained = DEFERRED.remove(id);
                if (drained == null) {
                    return;
                }
                Runnable r;
                while ((r = drained.poll()) != null) {
                    try {
                        r.run();
                    } catch (RuntimeException e) {
                        Native.log(SoulCore.log_level.WARN, "Deferred world write failed: " + Native.trace(e));
                    }
                }
            });
        }
        return true;
    }

    /** {@link #deferred} for the layer's other world writes. */
    static boolean defer(World world, int status, Runnable write) {
        return deferred(world, status, write);
    }

    /** {@link #deferred} of a write to a block's container or block entity; the event running now learns of it. */
    static boolean deferBlock(World world, int x, int y, int z, int status, Runnable write) {
        boolean queued = deferred(world, status, write);
        if (queued && Events.depth > 0) {
            EVENT_WRITES.get().add(new org.bukkit.Location(world, x, y, z));
        }
        return queued;
    }

    /** The blocks whose container or block entity a plugin wrote in the event running on this thread, the writes queued after it. */
    private static final ThreadLocal<List<org.bukkit.Location>> EVENT_WRITES = ThreadLocal.withInitial(ArrayList::new);

    /** An event that moves items starts: the writes queued by an earlier one concern it no more. */
    static void eventStarts() {
        EVENT_WRITES.get().clear();
    }

    /**
     * Whether a plugin wrote the container at {@code at} (a double chest's other half counts) in
     * the running event, queued after it: an event that moves its items (a click, a hopper's
     * move) must not happen then, else it moves the stacks as they were and the write undoes or
     * doubles them.
     */
    static boolean eventWrote(org.bukkit.Location at) {
        if (at == null) {
            return false;
        }
        for (org.bukkit.Location w : EVENT_WRITES.get()) {
            if (w.getWorld() == at.getWorld()
                    && w.getBlockY() == at.getBlockY()
                    && Math.abs(w.getBlockX() - at.getBlockX()) + Math.abs(w.getBlockZ() - at.getBlockZ()) <= 1) {
                return true;
            }
        }
        return false;
    }

    /**
     * Status of loading a chunk now; returns {@link SoulCore.status#WRONG_OWNER} inside read-only
     * event callbacks where the host cannot mutate chunk holders.
     */
    static int loadChunkStatus(int world, int x, int z) {
        if (Ctx.current().equals(MemorySegment.NULL)) {
            return SoulCore.status.WRONG_PHASE;
        }
        var s = Native.scratchKept();
        return SoulChunks.load(Ctx.current(), s.world(Api.handle(world)), x, z);
    }

    /**
     * Loads a chunk now, as Bukkit's block and chunk access does (the owner waits); false when it
     * cannot (outside a callback, another owner's world).
     */
    static boolean loadChunk(int world, int x, int z) {
        return loadChunkStatus(world, x, z) == SoulCore.status.OK;
    }

    static void requireChunk(World world, int x, int z) {
        if (!world.isChunkLoaded(x, z) && (!loadChunk(((VWorld) world).id, x, z) || !world.isChunkLoaded(x, z))) {
            throw new IllegalStateException("Chunk unavailable at " + x + ", " + z);
        }
    }

    /** Physics listeners can inspect the six neighbours of each updated neighbour. The
     * read-only callback cannot load chunks, so do it on the writer at chunk edges. A neighbour
     * chunk that cannot load (outside the world) does not stop the change: Paper sets the block
     * and updates its neighbours there too. */
    static void preparePhysics(VWorld world, int x, int z) {
        int dx = edge(x);
        int dz = edge(z);
        if ((dx == 0 && dz == 0) || !Events.listens(org.bukkit.event.block.BlockPhysicsEvent.class)) {
            return;
        }
        int cx = x >> 4;
        int cz = z >> 4;
        if (dx != 0) ready(world, cx + dx, cz);
        if (dz != 0) ready(world, cx, cz + dz);
        if (dx != 0 && dz != 0 && corner(x) && corner(z)) ready(world, cx + dx, cz + dz);
    }

    private static int edge(int coordinate) {
        int local = coordinate & 15;
        return local < 2 ? -1 : local > 13 ? 1 : 0;
    }

    private static boolean corner(int coordinate) {
        return (coordinate & 15) == 0 || (coordinate & 15) == 15;
    }

    private static void ready(VWorld world, int x, int z) {
        if (!world.isChunkLoaded(x, z)) {
            SoulChunks.load(Ctx.current(), world.nativeWorld(), x, z);
        }
    }

    static volatile boolean blockStateEpochCache;
    private static final int BLOCK_EPOCH_MASK = 0xFF;
    private static final long[] BLOCK_EPOCH = new long[BLOCK_EPOCH_MASK + 1];
    private static final int[] BLOCK_EPOCH_WORLD = new int[BLOCK_EPOCH_MASK + 1];
    private static final int[] BLOCK_EPOCH_X = new int[BLOCK_EPOCH_MASK + 1];
    private static final int[] BLOCK_EPOCH_Y = new int[BLOCK_EPOCH_MASK + 1];
    private static final int[] BLOCK_EPOCH_Z = new int[BLOCK_EPOCH_MASK + 1];
    private static final int[] BLOCK_EPOCH_STATE = new int[BLOCK_EPOCH_MASK + 1];

    static void setBlockStateEpochCache(boolean enabled) {
        blockStateEpochCache = enabled;
        if (!enabled) {
            java.util.Arrays.fill(BLOCK_EPOCH, -1L);
        }
    }

    private static int blockEpochSlot(int worldId, int x, int y, int z) {
        return (worldId * 31 + x * 73856093 ^ y * 19349663 ^ z * 83492791) & BLOCK_EPOCH_MASK;
    }

    /** The block state id, or -1 outside the world. */
    public static int state(World world, int x, int y, int z) {
        if (x < -30000000 || x >= 30000000 || z < -30000000 || z >= 30000000) return -1;
        int cached = BlockCache.state((VWorld) world, x, y, z);
        if (cached >= 0) {
            return cached;
        }
        if (Ctx.asyncTask()) {
            return Layer.server.scheduler.onWorldAndWait(((VWorld) world).id, () -> state(world, x, y, z));
        }
        if (y < world.getMinHeight() || y >= world.getMaxHeight()) return -1;
        int worldId = ((VWorld) world).id;
        boolean useEpochCache = blockStateEpochCache && Ctx.mine();
        int epochSlot = 0;
        long curEpoch = 0L;
        if (useEpochCache) {
            curEpoch = Native.epoch;
            epochSlot = blockEpochSlot(worldId, x, y, z);
            if (BLOCK_EPOCH[epochSlot] == curEpoch
                    && BLOCK_EPOCH_WORLD[epochSlot] == worldId
                    && BLOCK_EPOCH_X[epochSlot] == x
                    && BLOCK_EPOCH_Y[epochSlot] == y
                    && BLOCK_EPOCH_Z[epochSlot] == z) {
                return BLOCK_EPOCH_STATE[epochSlot];
            }
        }
        var s = Native.scratch();
        MemorySegment out = s.alloc(4);
        PerfMonitor.countBlockState();
        int status = SoulBlocks.get(Ctx.current(), world(s, world), s.pos(x, y, z), out);
        if (notLoaded(status)) {
            int loadStatus = loadChunkStatus(((VWorld) world).id, x >> 4, z >> 4);
            if (loadStatus == SoulCore.status.OK) {
                status = SoulBlocks.get(Ctx.current(), world(s, world), s.pos(x, y, z), out);
            } else if (status == SoulCore.status.NOT_LOADED
                    && loadStatus == SoulCore.status.WRONG_OWNER
                    && Events.depth > 0
                    && !Events.inChunkEvent()) {
                PerfMonitor.recordWrongOwnerDefer("NativeAccess.state");
                // Read-only event hooks (LevelView) forbid synchronous chunk loads mid-tick;
                // match Level::block() for inaccessible edge chunks so chunk-border checks don't crash.
                return Materials.state(org.bukkit.Material.AIR);
            }
        }
        if (status == SoulCore.status.WRONG_OWNER && Events.depth > 0 && !Events.inChunkEvent()) {
            PerfMonitor.recordWrongOwnerDefer("NativeAccess.state");
            return Materials.state(org.bukkit.Material.AIR);
        }
        if (notLoaded(status)) {
            throw new IllegalStateException("Chunk unavailable for block read at " + x + ", " + y + ", " + z);
        }
        Ctx.check(status, "block read");
        int result = out.get(JAVA_INT, 0);
        if (useEpochCache && curEpoch == Native.epoch) {
            BLOCK_EPOCH[epochSlot] = curEpoch;
            BLOCK_EPOCH_WORLD[epochSlot] = worldId;
            BLOCK_EPOCH_X[epochSlot] = x;
            BLOCK_EPOCH_Y[epochSlot] = y;
            BLOCK_EPOCH_Z[epochSlot] = z;
            BLOCK_EPOCH_STATE[epochSlot] = result;
        }
        return result;
    }

    /** Sets a block state by id, with Vanilla's updates or without physics; false outside loaded chunks. */
    public static boolean setState(World world, int x, int y, int z, int state, boolean physics) {
        return setState(world, x, y, z, state, physics, 0);
    }

    /**
     * {@link #setState} as Bukkit's {@code BlockState.update}: a replaced block entity is removed
     * without dropping its contents.
     */
    static boolean setBukkitState(World world, int x, int y, int z, int state, boolean physics) {
        return setState(world, x, y, z, state, physics, NativeProps.skipBlockEntityDrops());
    }

    private static boolean setState(World world, int x, int y, int z, int state, boolean physics, int bits) {
        if (physics) preparePhysics((VWorld) world, x, z);
        var s = Native.scratch();
        MemorySegment changed = s.alloc(4);
        int status = SoulBlocks.set(
                Ctx.current(),
                world(s, world),
                s.pos(x, y, z),
                state,
                (physics ? SoulBlocks.set_mode.UPDATE : SoulBlocks.set_mode.NO_PHYSICS) | bits,
                changed);
        if (notLoaded(status) || status == SoulCore.status.WRONG_OWNER) return false;
        Ctx.check(status, "block write");
        return changed.get(JAVA_INT, 0) != 0 || state(world, x, y, z) == state;
    }

    /** Replaces a block now without dropping container contents. Only an actual change succeeds. */
    public static boolean replaceState(World world, int x, int y, int z, int state, boolean physics) {
        if (physics) preparePhysics((VWorld) world, x, z);
        var s = Native.scratch();
        MemorySegment changed = s.alloc(4);
        int mode = (physics ? SoulBlocks.set_mode.UPDATE : SoulBlocks.set_mode.NO_PHYSICS)
                | NativeProps.skipBlockEntityDrops();
        int status = SoulBlocks.set(Ctx.current(), world(s, world), s.pos(x, y, z), state, mode, changed);
        if (notLoaded(status) || status == SoulCore.status.WRONG_OWNER) {
            return false;
        }
        Ctx.check(status, "block replacement");
        return changed.get(JAVA_INT, 0) != 0;
    }

    /** The text of a block state id, e.g. {@code minecraft:oak_log[axis=y]}; null for an unknown id. */
    public static String stateName(int state) {
        String[] table = names;
        if (state >= 0 && state < table.length && table[state] != null) {
            return table[state];
        }
        return slowName(state);
    }

    private static synchronized String slowName(int state) {
        if (state < 0) {
            return null;
        }
        Native.scratch();
        String name = Native.readString(buf -> SoulBlocks.state_text(Native.plugin, state, buf));
        if (name == null) {
            return null;
        }
        if (state >= names.length) {
            names = Arrays.copyOf(names, Math.max(state + 1, Math.max(1024, names.length * 2)));
        }
        names[state] = name;
        return name;
    }

    /** The id of a block state text, -1 when the server does not know it. */
    public static int stateId(String name) {
        var s = Native.scratch();
        MemorySegment out = s.alloc(4);
        if (SoulBlocks.parse_state(Native.plugin, s.str(name), out) != SoulCore.status.OK) {
            return -1;
        }
        return out.get(JAVA_INT, 0);
    }

    /**
     * A block type's states: {@code {default state, first state, state count, flags}} (flags from
     * {@code SoulData.block_type_flag}); null for an unknown block. A type's states have consecutive ids.
     */
    public static int[] blockType(String key) {
        MemorySegment info = blockTypeInfo(key);
        if (info == null) {
            return null;
        }
        int def = info.get(JAVA_INT, SoulData.BlockTypeInfo.default_state);
        int count = info.get(JAVA_INT, SoulData.BlockTypeInfo.state_count);
        int flags = info.get(JAVA_INT, SoulData.BlockTypeInfo.flags);
        if (Integer.toUnsignedLong(info.get(JAVA_INT, SoulData.BlockTypeInfo.size))
                >= SoulData.BlockTypeInfo.first_state + 4) {
            // data 1.8: the server says where the states start.
            return new int[] {def, info.get(JAVA_INT, SoulData.BlockTypeInfo.first_state), count, flags};
        }
        int first = def;
        String prefix = key + "[";
        while (first > 0 && first > def - count) {
            String name = stateName(first - 1);
            if (name == null || !(name.equals(key) || name.startsWith(prefix))) {
                break;
            }
            first--;
        }
        return new int[] {def, first, count, flags};
    }

    /** Spawn categories of the entity types, read once (Vanilla's mob categories). */
    private static volatile java.util.Map<org.bukkit.entity.EntityType, org.bukkit.entity.SpawnCategory> categories;

    /**
     * The spawn category of an entity type ({@code CraftSpawnCategory.toBukkit} of its mob
     * category); null for {@code UNKNOWN} and types the server does not know.
     */
    public static org.bukkit.entity.SpawnCategory spawnCategory(org.bukkit.entity.EntityType type) {
        var map = categories;
        if (map == null) {
            map = new java.util.EnumMap<>(org.bukkit.entity.EntityType.class);
            for (org.bukkit.entity.EntityType t : org.bukkit.entity.EntityType.values()) {
                org.bukkit.entity.SpawnCategory c = t == org.bukkit.entity.EntityType.UNKNOWN ? null : readCategory(t);
                if (c != null) {
                    map.put(t, c);
                }
            }
            categories = map;
        }
        return map.get(type);
    }

    private static org.bukkit.entity.SpawnCategory readCategory(org.bukkit.entity.EntityType type) {
        int key = Api.key(type.getKey().toString());
        if (key == 0) {
            return null;
        }
        var s = Native.scratch();
        MemorySegment info = s.alloc(SoulData.EntityTypeInfo.SIZE);
        info.set(JAVA_INT, SoulData.EntityTypeInfo.size, (int) SoulData.EntityTypeInfo.SIZE);
        if (SoulData.entity_type(Native.plugin, key, info) != SoulCore.status.OK) {
            return null;
        }
        return switch (info.get(JAVA_INT, SoulData.EntityTypeInfo.category)) {
            case SoulData.mob_category.MONSTER -> org.bukkit.entity.SpawnCategory.MONSTER;
            case SoulData.mob_category.CREATURE -> org.bukkit.entity.SpawnCategory.ANIMAL;
            case SoulData.mob_category.AMBIENT -> org.bukkit.entity.SpawnCategory.AMBIENT;
            case SoulData.mob_category.AXOLOTLS -> org.bukkit.entity.SpawnCategory.AXOLOTL;
            case SoulData.mob_category.UNDERGROUND_WATER_CREATURE ->
                org.bukkit.entity.SpawnCategory.WATER_UNDERGROUND_CREATURE;
            case SoulData.mob_category.WATER_CREATURE -> org.bukkit.entity.SpawnCategory.WATER_ANIMAL;
            case SoulData.mob_category.WATER_AMBIENT -> org.bukkit.entity.SpawnCategory.WATER_AMBIENT;
            default -> org.bukkit.entity.SpawnCategory.MISC;
        };
    }

    /** The {@code BlockTypeInfo} of a block type in the thread's scratch; null for an unknown block. */
    private static MemorySegment blockTypeInfo(String key) {
        int block = Api.key(key);
        if (block == 0) {
            return null;
        }
        var s = Native.scratch();
        MemorySegment info = s.alloc(SoulData.BlockTypeInfo.SIZE);
        info.set(JAVA_INT, SoulData.BlockTypeInfo.size, (int) SoulData.BlockTypeInfo.SIZE);
        return SoulData.block_type(Native.plugin, block, info) == SoulCore.status.OK ? info : null;
    }

    /** A block type's numbers: {@code {hardness, blast resistance, friction}}; null for an unknown block. */
    public static float[] blockFacts(String key) {
        MemorySegment info = blockTypeInfo(key);
        if (info == null) {
            return null;
        }
        return new float[] {
            info.get(JAVA_FLOAT, SoulData.BlockTypeInfo.hardness),
            info.get(JAVA_FLOAT, SoulData.BlockTypeInfo.blast_resistance),
            info.get(JAVA_FLOAT, SoulData.BlockTypeInfo.friction)
        };
    }

    /** Captures a chunk for exactly one call to {@link #chunkCaptureNbt}. */
    public static long chunkCapture(World world, int x, int z) {
        var s = Native.scratch();
        MemorySegment out = s.alloc(8);
        Ctx.check(SoulChunks.capture(Ctx.current(), world(s, world), x, z, out), "Chunk capture");
        long handle = out.get(JAVA_LONG, 0);
        if (handle == 0) throw new IllegalStateException("Missing chunk capture");
        return handle;
    }

    /** Completes a capture off the owner. Only a missing record has no bytes. */
    public static byte[] chunkCaptureNbt(long handle) {
        if (handle == 0) throw new IllegalArgumentException("Invalid chunk capture");
        var s = Native.scratch();
        MemorySegment sink = Native.sink(s);
        int status = SoulChunks.capture_nbt(Native.plugin, handle, sink);
        if (status == SoulCore.status.NOT_FOUND) return null;
        Ctx.check(status, "Chunk capture NBT");
        byte[] bytes = Native.sunkBytes();
        if (bytes.length == 0) throw new IllegalStateException("Empty chunk capture");
        return bytes;
    }

    /** The block entity at a position as SNBT ({@code /data get block}), null without one. */
    public static String blockEntity(World world, int x, int y, int z) {
        if (Ctx.asyncTask()) {
            return Layer.server.scheduler.onWorldAndWait(((VWorld) world).id, () -> blockEntity(world, x, y, z));
        }
        var s = Native.scratch();
        int[] status = new int[1];
        String nbt = Native.readString(
                buf -> status[0] = SoulBlocks.entity_nbt(Ctx.current(), world(s, world), s.pos(x, y, z), buf));
        if (status[0] != SoulCore.status.NOT_FOUND) {
            Ctx.check(status[0], "block entity read");
        }
        return nbt;
    }

    /** Merges SNBT into the block entity at a position ({@code /data merge block}); false without one. */
    public static boolean mergeBlockEntity(World world, int x, int y, int z, String snbt) {
        return mergeBlockEntityNow(world, x, y, z, snbt) == SoulCore.status.OK;
    }

    /** The block entity at a position as binary NBT (a named root compound), null without one. */
    public static byte[] blockEntityNbt(World world, int x, int y, int z) {
        Map<String, Object> data = blockEntityData(world, x, y, z);
        return data.isEmpty() ? null : BinaryNbt.write(data);
    }

    /**
     * SNBT as binary NBT (a named root compound), for adapters whose own SNBT reader refuses
     * some of the server's text (WorldEdit's: empty compounds and lists); null when unreadable.
     */
    public static byte[] snbtToNbt(String snbt) {
        Map<String, Object> data = Snbt.compound(snbt);
        try {
            return data.isEmpty() ? null : BinaryNbt.write(data);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    /** The block entity at a position as a compound (binary NBT where the server has it), empty without one. */
    static Map<String, Object> blockEntityData(World world, int x, int y, int z) {
        if (Ctx.asyncTask())
            return Layer.server.scheduler.onWorldAndWait(((VWorld) world).id, () -> blockEntityData(world, x, y, z));
        int state = state(world, x, y, z);
        if (state < 0
                || !(Materials.of(state).asBlockType() instanceof org.openbukkit.registry.VBlockType t
                        && t.hasBlockEntity())) return new java.util.LinkedHashMap<>();
        return readTile(world, x, y, z);
    }

    static Map<String, Object> readTile(World world, int x, int y, int z) {
        var data = NativeBatch.blockEntity(world, x, y, z);
        if (data == null) data = Snbt.compound(blockEntity(world, x, y, z));
        if (!(data.get("id") instanceof String id) || id.isBlank())
            throw new IllegalStateException("Missing block entity data");
        return data;
    }

    /** {@link #mergeBlockEntity} of a compound, as binary NBT where the server has it. */
    static boolean mergeBlockEntityData(World world, int x, int y, int z, Map<String, Object> data) {
        int status = NativeBatch.mergeBlockEntity(world, x, y, z, data);
        if (status == NativeBatch.MISSING) {
            return mergeBlockEntity(world, x, y, z, Snbt.write(data));
        }
        return status == SoulCore.status.OK;
    }

    private static int mergeBlockEntityNow(World world, int x, int y, int z, String snbt) {
        var s = Native.scratch();
        return SoulBlocks.merge_entity_nbt(Ctx.current(), world(s, world), s.pos(x, y, z), s.str(snbt));
    }

    /** The biome at a position, e.g. {@code minecraft:plains}. */
    public static String biome(World world, int x, int y, int z) {
        if (Ctx.asyncTask() && world instanceof VWorld w) {
            // a plugin's async task: read on the world, as Paper answers there
            return Layer.server.scheduler.onWorldAndWait(w.id, () -> biome(world, x, y, z));
        }
        VWorld owner = (VWorld) world;
        if (!owner.isChunkLoaded(x >> 4, z >> 4) && !loadChunk(owner.id, x >> 4, z >> 4)) {
            throw new IllegalStateException("Block.getBiome: chunk is unavailable");
        }
        var s = Native.scratch();
        MemorySegment out = s.alloc(4);
        int status = SoulBlocks.biome(Ctx.current(), world(s, world), s.pos(x, y, z), out);
        Ctx.check(status, "Block.getBiome");
        String name = Api.keyName(out.get(JAVA_INT, 0));
        if (name == null) throw new IllegalStateException("Block.getBiome: unknown biome key");
        return name;
    }

    /** Sets the biome of a box ({@code /fillbiome}); false when it failed. */
    public static boolean setBiome(World world, int x0, int y0, int z0, int x1, int y1, int z1, String biome) {
        int key = Api.key(biome);
        if (key == 0) {
            return false;
        }
        if (Ctx.asyncTask() && world instanceof VWorld w) {
            return Layer.server.scheduler.onWorldAndWait(w.id, () -> setBiome(world, x0, y0, z0, x1, y1, z1, biome));
        }
        VWorld owner = (VWorld) world;
        if (x0 == x1 && z0 == z1 && !owner.isChunkLoaded(x0 >> 4, z0 >> 4) && !loadChunk(owner.id, x0 >> 4, z0 >> 4)) {
            return false;
        }
        return setBiomeNow(world, x0, y0, z0, x1, y1, z1, key) == SoulCore.status.OK;
    }

    private static int setBiomeNow(World world, int x0, int y0, int z0, int x1, int y1, int z1, int key) {
        var s = Native.scratch();
        MemorySegment box = s.alloc(SoulCore.BlockBox.SIZE);
        box.set(JAVA_INT, SoulCore.BlockBox.min + SoulCore.BlockPos.x, Math.min(x0, x1));
        box.set(JAVA_INT, SoulCore.BlockBox.min + SoulCore.BlockPos.y, Math.min(y0, y1));
        box.set(JAVA_INT, SoulCore.BlockBox.min + SoulCore.BlockPos.z, Math.min(z0, z1));
        box.set(JAVA_INT, SoulCore.BlockBox.max + SoulCore.BlockPos.x, Math.max(x0, x1));
        box.set(JAVA_INT, SoulCore.BlockBox.max + SoulCore.BlockPos.y, Math.max(y0, y1));
        box.set(JAVA_INT, SoulCore.BlockBox.max + SoulCore.BlockPos.z, Math.max(z0, z1));
        return SoulBlocks.set_biome(Ctx.current(), world(s, world), box, key);
    }

    /** An entity's data as SNBT ({@code /data get entity}). */
    public static String entityData(Entity entity) {
        java.util.Map<String, Object> removed = entity instanceof VEntity v ? v.removedData : null;
        if (removed != null) {
            synchronized (removed) {
                return Snbt.write(removed);
            }
        }
        var state = VWorldGaps.Unspawned.state(entity);
        if (state != null) return Snbt.write(state.snapshot());
        if (entity instanceof VEntity v) v.checkSession();
        int world = VEntityTraits.asyncWorld(entity);
        if (world >= 0) {
            // a plugin's async task: read on the entity's world, as Paper answers there
            return Layer.server.scheduler.onWorldAndWait(world, () -> entityData(entity));
        }
        var s = Native.scratch();
        int[] status = new int[1];
        String data = Native.readString(
                buf -> status[0] = SoulEntities.nbt(Ctx.current(), s.uuid(entity.getUniqueId()), buf));
        Ctx.check(status[0], "Entity data");
        return data;
    }

    /** Spawns an entity as {@code /summon} does (type, position, SNBT data or empty); null when it failed. */
    public static Entity spawn(World world, String type, double x, double y, double z, String snbt) {
        int kind = Api.key(type);
        if (kind == 0) {
            return null;
        }
        // a plugin's spawn: its events as for World.spawn (a vehicle's VehicleCreateEvent)
        Boolean outer = WorldEvents.PLUGIN_SPAWN.get();
        if (outer == null) {
            WorldEvents.PLUGIN_SPAWN.set(Boolean.TRUE);
        }
        Spawned spawned;
        try {
            spawned = spawnNow(world, kind, x, y, z, snbt);
        } finally {
            if (outer == null) {
                WorldEvents.PLUGIN_SPAWN.remove();
            }
        }
        if (spawned.status() == SoulCore.status.OK) {
            return VEntity.create((VWorld) world, spawned.uuid());
        }
        return null;
    }

    /** A spawn's status and, when it succeeded, the entity's UUID. */
    private record Spawned(int status, UUID uuid) {}

    static void spawnStructureEntity(World world, String type, double x, double y, double z, String snbt) {
        int kind = Api.key(type);
        if (kind == 0) throw new IllegalArgumentException("Unknown entity " + type);
        Boolean outer = WorldEvents.PLUGIN_SPAWN.get();
        WorldEvents.PLUGIN_SPAWN.set(Boolean.TRUE);
        try {
            Ctx.check(spawnNow(world, kind, x, y, z, snbt).status(), "Structure entity " + type);
        } finally {
            if (outer == null) WorldEvents.PLUGIN_SPAWN.remove();
            else WorldEvents.PLUGIN_SPAWN.set(outer);
        }
    }

    private static Spawned spawnNow(World world, int kind, double x, double y, double z, String snbt) {
        var s = Native.scratch();
        MemorySegment spec = s.alloc(SoulEntities.SpawnSpec.SIZE);
        spec.fill((byte) 0);
        spec.set(JAVA_INT, SoulEntities.SpawnSpec.size, (int) SoulEntities.SpawnSpec.SIZE);
        spec.set(JAVA_INT, SoulEntities.SpawnSpec.kind, kind);
        spec.set(JAVA_DOUBLE, SoulEntities.SpawnSpec.pos + SoulCore.Vec3.x, x);
        spec.set(JAVA_DOUBLE, SoulEntities.SpawnSpec.pos + SoulCore.Vec3.y, y);
        spec.set(JAVA_DOUBLE, SoulEntities.SpawnSpec.pos + SoulCore.Vec3.z, z);
        MemorySegment.copy(s.str(snbt == null ? "" : snbt), 0, spec, SoulEntities.SpawnSpec.nbt, SoulCore.Str.SIZE);
        MemorySegment out = s.alloc(SoulCore.Uuid.SIZE);
        int status = SoulEntities.spawn(Ctx.current(), world(s, world), spec, out);
        return new Spawned(status, status == SoulCore.status.OK ? Native.uuid(out) : null);
    }

    /**
     * A player by UUID: an online one, else one who is logging in (its first play packets, such
     * as {@code login}, go out before it joins); null for none.
     */
    public static org.bukkit.entity.Player joiningPlayer(UUID id) {
        return Layer.server == null ? null : Layer.server.joining(id);
    }
}

// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_BYTE;
import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.invoke.MethodHandle;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import org.bukkit.HeightMap;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.block.Biome;
import org.bukkit.block.BlockState;
import org.bukkit.block.data.BlockData;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.LivingEntity;
import org.bukkit.event.entity.CreatureSpawnEvent.SpawnReason;
import org.bukkit.generator.LimitedRegion;
import org.openbukkit.abi.SoulCore;
import org.openbukkit.abi.SoulSlots;
import org.openbukkit.abi.SoulSlots.GenBlockEntity;
import org.openbukkit.jvm.Native;

/**
 * The {@link LimitedRegion} a {@code BlockPopulator} gets: the server's arrays of the 3×3 chunks
 * around the populated one after the features step (blocks {@code ((y - minY) * 48 + z) * 48 + x},
 * biome cells {@code ((qy * 12) + qz) * 12 + qx}, from the area's lowest corner), no copy; the
 * server keeps what changed. Coordinates are world coordinates. Spawns stay detached
 * until all populators have edited them and the generator takes their final data.
 */
public abstract class VLimitedRegion implements LimitedRegion {
    private static final MethodHandle NEW = Impl.constructor(
            VLimitedRegion.class,
            MemorySegment.class,
            MemorySegment.class,
            int.class,
            int.class,
            int.class,
            int.class,
            GenBiomes.class,
            World.class);
    private static final int W = 48;

    private final MemorySegment blocks;
    private final MemorySegment biomes;
    private final int minY;
    private final int height;
    private final int chunkX;
    private final int chunkZ;
    private final GenBiomes ids;
    private final World world;

    /** Borrowed input is decoded only on read. Only an explicit placement has output. */
    record Tile(int x, int y, int z, String kind, MemorySegment input, String output) {
        Map<String, Object> snapshot() {
            if (output != null) return Snbt.compound(output);
            var data = BinaryNbt.read(input.toArray(JAVA_BYTE), false);
            data.put("id", kind);
            data.put("x", x);
            data.put("y", y);
            data.put("z", z);
            return data;
        }
    }

    private final Map<Long, Tile> tiles = new java.util.LinkedHashMap<>();

    protected VLimitedRegion(
            MemorySegment blocks,
            MemorySegment biomes,
            int minY,
            int height,
            int chunkX,
            int chunkZ,
            GenBiomes ids,
            World world) {
        this.blocks = blocks;
        this.biomes = biomes;
        this.minY = minY;
        this.height = height;
        this.chunkX = chunkX;
        this.chunkZ = chunkZ;
        this.ids = ids;
        this.world = world;
    }

    static VLimitedRegion of(
            MemorySegment blocks,
            MemorySegment biomes,
            int minY,
            int height,
            int chunkX,
            int chunkZ,
            GenBiomes ids,
            World world) {
        try {
            return (VLimitedRegion) NEW.invokeExact(blocks, biomes, minY, height, chunkX, chunkZ, ids, world);
        } catch (Throwable t) {
            throw Native.rethrow(t);
        }
    }

    void loadTiles(MemorySegment records, long area, Arena scope) {
        if (records.byteSize() == 0) return;
        long count = records.get(JAVA_LONG, SoulCore.Items.len);
        if (count == 0) return;
        MemorySegment base = records.get(ADDRESS, SoulCore.Items.ptr);
        long stride =
                Integer.toUnsignedLong(base.reinterpret(JAVA_INT.byteSize()).get(JAVA_INT, GenBlockEntity.size));
        if (stride < GenBlockEntity.SIZE) throw new IllegalArgumentException("Short block entity record");
        var all = base.reinterpret(Math.multiplyExact(count, stride));
        for (long tileIndex = 0; tileIndex < count; tileIndex++) {
            var rec = all.asSlice(tileIndex * stride, stride);
            if (Integer.toUnsignedLong(rec.get(JAVA_INT, GenBlockEntity.area)) != area) continue;
            int x = rec.get(JAVA_INT, GenBlockEntity.pos + SoulCore.BlockPos.x);
            int y = rec.get(JAVA_INT, GenBlockEntity.pos + SoulCore.BlockPos.y);
            int z = rec.get(JAVA_INT, GenBlockEntity.pos + SoulCore.BlockPos.z);
            long key = index(x, y, z);
            if (key < 0) throw new IllegalArgumentException("Block entity outside population area");
            String kind = Native.string(rec.asSlice(GenBlockEntity.kind, SoulCore.Str.SIZE));
            var bytes = rec.get(ADDRESS, GenBlockEntity.nbt + SoulCore.Bytes.ptr)
                    .reinterpret(rec.get(JAVA_LONG, GenBlockEntity.nbt + SoulCore.Bytes.len), scope, null);
            if (tiles.putIfAbsent(key, new Tile(x, y, z, kind, bytes.asReadOnly(), null)) != null)
                throw new IllegalArgumentException("Duplicate population block entity");
        }
    }

    private int originX() {
        return (chunkX - 1) * 16;
    }

    private int originZ() {
        return (chunkZ - 1) * 16;
    }

    private long index(int x, int y, int z) {
        int lx = x - originX();
        int lz = z - originZ();
        if (lx < 0 || lx >= W || lz < 0 || lz >= W || y < minY || y >= minY + height) {
            return -1;
        }
        return ((long) (y - minY) * W + lz) * W + lx;
    }

    private long biomeIndex(int x, int y, int z) {
        int lx = x - originX();
        int lz = z - originZ();
        if (lx < 0 || lx >= W || lz < 0 || lz >= W) {
            return -1;
        }
        int qy = (Math.clamp(y, minY, minY + height - 1) - minY) >> 2;
        long i = ((long) qy * 12 + (lz >> 2)) * 12 + (lx >> 2);
        return i < biomes.byteSize() / 4 ? i : -1;
    }

    private int stateAt(int x, int y, int z) {
        long i = index(x, y, z);
        return i < 0 ? Materials.state(Material.AIR) : blocks.getAtIndex(JAVA_INT, i);
    }

    private void set(int x, int y, int z, int state) {
        long i = index(x, y, z);
        if (i < 0) {
            throw new IllegalArgumentException(
                    "Position " + x + " " + y + " " + z + " is outside the region of chunk " + chunkX + " " + chunkZ);
        }
        if (tiles.containsKey(i) && Materials.of(state) != Materials.of(blocks.getAtIndex(JAVA_INT, i))) {
            tiles.remove(i);
        }
        blocks.setAtIndex(JAVA_INT, i, state);
    }

    @Override
    public int getBuffer() {
        return 16;
    }

    @Override
    public boolean isInRegion(Location location) {
        return isInRegion(location.getBlockX(), location.getBlockY(), location.getBlockZ());
    }

    @Override
    public boolean isInRegion(int x, int y, int z) {
        return index(x, y, z) >= 0;
    }

    @Override
    public int getCenterChunkX() {
        return chunkX;
    }

    @Override
    public int getCenterChunkZ() {
        return chunkZ;
    }

    @Override
    public World getWorld() {
        return world;
    }

    @Override
    public NamespacedKey getKey() {
        return world.getKey();
    }

    @Override
    public Material getType(int x, int y, int z) {
        return Materials.of(stateAt(x, y, z));
    }

    @Override
    public BlockData getBlockData(int x, int y, int z) {
        return VBlockData.of(stateAt(x, y, z));
    }

    @Override
    public boolean hasCollisionsIn(org.bukkit.util.BoundingBox box) {
        int x0 = Math.max(originX(), org.bukkit.util.NumberConversions.floor(box.getMinX()) - 1);
        int y0 = Math.max(minY, org.bukkit.util.NumberConversions.floor(box.getMinY()) - 1);
        int z0 = Math.max(originZ(), org.bukkit.util.NumberConversions.floor(box.getMinZ()) - 1);
        int x1 = Math.min(originX() + W, org.bukkit.util.NumberConversions.ceil(box.getMaxX()) + 1);
        int y1 = Math.min(minY + height, org.bukkit.util.NumberConversions.ceil(box.getMaxY()) + 1);
        int z1 = Math.min(originZ() + W, org.bukkit.util.NumberConversions.ceil(box.getMaxZ()) + 1);
        for (int y = y0; y < y1; y++) {
            for (int z = z0; z < z1; z++) {
                for (int x = x0; x < x1; x++) {
                    if (getType(x, y, z).isAir()) continue;
                    if (getBlockData(x, y, z)
                            .getCollisionShape(new Location(world, x, y, z))
                            .overlaps(box.clone().shift(-x, -y, -z))) return true;
                }
            }
        }
        return false;
    }

    @Override
    public void setBlockData(int x, int y, int z, BlockData data) {
        set(x, y, z, stateId(data));
    }

    private static int stateId(BlockData data) {
        return data instanceof VBlockData v
                ? v.stateId()
                : ((VBlockData) VBlockData.parse(data.getAsString())).stateId();
    }

    /** A detached snapshot. Only setBlockState writes it into the generating area. */
    @Override
    public BlockState getBlockState(int x, int y, int z) {
        Tile tile = tiles.get(index(x, y, z));
        if (tile != null) {
            var state = VTileKinds.of(null, x, y, z, stateAt(x, y, z), tile.snapshot());
            state.populationSource = tile;
            return state;
        }
        return blockState(x, y, z, stateAt(x, y, z));
    }

    private static BlockState blockState(int x, int y, int z, int state) {
        Material type = Materials.of(state);
        if (type.asBlockType() instanceof org.openbukkit.registry.VBlockType t && t.hasBlockEntity()) {
            java.util.Map<String, Object> nbt = new java.util.LinkedHashMap<>();
            nbt.put("id", VTileKinds.blockEntityId(type, java.util.Map.of()));
            return VTileKinds.of(null, x, y, z, state, nbt);
        }
        return VBlockState.create(null, x, y, z, state);
    }

    @Override
    public BlockState getBlockState(Location location) {
        return getBlockState(location.getBlockX(), location.getBlockY(), location.getBlockZ());
    }

    @Override
    public void setBlockState(int x, int y, int z, BlockState state) {
        VEntityKinds.notNull(state, "State");
        if (state instanceof VTileState tile) {
            Tile source = tile.populationSource;
            boolean same = source != null && source.x() == x && source.y() == y && source.z() == z;
            if (same && source != tiles.get(index(x, y, z))) {
                throw new IllegalStateException("Stale population block entity");
            }
            if (same && !tile.hasFieldChanges()) {
                set(x, y, z, tile.stateId());
                return;
            }
            var nbt = new java.util.LinkedHashMap<>(tile.nbt());
            if (tile.persistentDataChanged()) nbt.put(VTileState.KEY, tile.persistentData());
            placeTile(x, y, z, tile.stateId(), nbt);
            if (same) tile.populationSource = tiles.get(index(x, y, z));
        } else if (state instanceof org.bukkit.block.TileState) {
            throw new IllegalArgumentException("Unknown block entity state");
        } else if (state instanceof VBlockState v) {
            set(x, y, z, v.stateId());
        } else {
            setBlockData(x, y, z, state.getBlockData());
        }
    }

    void placeTile(int x, int y, int z, BlockData block, Map<String, Object> data) {
        placeTile(x, y, z, stateId(block), data);
    }

    private void placeTile(int x, int y, int z, int block, Map<String, Object> data) {
        if (!isInRegion(x, y, z)) throw new IllegalArgumentException("Block outside population area");
        // The host checks the id against the final block, including writes by later populators.
        String id = data.get("id") instanceof String given
                ? given
                : VTileKinds.blockEntityId(Materials.of(block), Map.of());
        var nbt = new java.util.LinkedHashMap<>(data);
        nbt.put("id", id);
        nbt.put("x", x);
        nbt.put("y", y);
        nbt.put("z", z);
        Tile tile = new Tile(x, y, z, id, MemorySegment.NULL, Snbt.write(nbt));
        set(x, y, z, block);
        tiles.put(index(x, y, z), tile);
    }

    @Override
    public void setType(int x, int y, int z, Material material) {
        if (!material.isBlock()) {
            throw new IllegalArgumentException("Material " + material + " is not a block");
        }
        set(x, y, z, Materials.state(material));
    }

    @Override
    public Biome getBiome(int x, int y, int z) {
        long i = biomeIndex(x, y, z);
        return i < 0 || ids == null ? Biome.PLAINS : ids.biome(biomes.getAtIndex(JAVA_INT, i));
    }

    @Override
    public Biome getComputedBiome(int x, int y, int z) {
        return getBiome(x, y, z);
    }

    @Override
    public void setBiome(int x, int y, int z, Biome biome) {
        long i = biomeIndex(x, y, z);
        int id = i < 0 || ids == null ? -1 : ids.id(biome);
        if (id >= 0) {
            biomes.setAtIndex(JAVA_INT, i, id);
        }
    }

    @Override
    public int getHighestBlockYAt(int x, int z) {
        return getHighestBlockYAt(x, z, HeightMap.MOTION_BLOCKING);
    }

    @Override
    public int getHighestBlockYAt(Location location) {
        return getHighestBlockYAt(location.getBlockX(), location.getBlockZ());
    }

    @Override
    public int getHighestBlockYAt(Location location, HeightMap heightMap) {
        return getHighestBlockYAt(location.getBlockX(), location.getBlockZ(), heightMap);
    }

    /** The highest block that is not air, {@code minY - 1} for none or outside. */
    @Override
    public int getHighestBlockYAt(int x, int z, HeightMap heightMap) {
        for (int y = minY + height - 1; y >= minY; y--) {
            long i = index(x, y, z);
            if (i < 0) {
                return minY - 1;
            }
            if (!Materials.of(blocks.getAtIndex(JAVA_INT, i)).isAir()) {
                return y;
            }
        }
        return minY - 1;
    }

    @Override
    public List<BlockState> getTileEntities() {
        List<BlockState> result = new ArrayList<>();
        for (Tile tile : tiles.values()) result.add(getBlockState(tile.x(), tile.y(), tile.z()));
        return result;
    }

    @Override
    public void scheduleBlockUpdate(int x, int y, int z) {
        // The chunk is not live yet: its blocks update when they change after it loads.
    }

    @Override
    public void scheduleFluidUpdate(int x, int y, int z) {
        // As above.
    }

    @Override
    public boolean generateTree(Location at, java.util.Random random, org.bukkit.TreeType type) {
        return generateTree(at, random, type, (java.util.function.Predicate<BlockState>) null);
    }

    @Override
    @SuppressWarnings("overloads")
    public boolean generateTree(
            Location at, java.util.Random random, org.bukkit.TreeType type, Consumer<? super BlockState> consumer) {
        return generateTree(
                at,
                random,
                type,
                consumer == null
                        ? null
                        : state -> {
                            consumer.accept(state);
                            return true;
                        });
    }

    @Override
    @SuppressWarnings("overloads")
    public boolean generateTree(
            Location at,
            java.util.Random random,
            org.bukkit.TreeType type,
            java.util.function.Predicate<? super BlockState> predicate) {
        int cx = at.getBlockX() >> 4;
        int cz = at.getBlockZ() >> 4;
        if (!isInRegion(at)) {
            throw new IllegalArgumentException("Coordinates " + at.getBlockX() + ", " + at.getBlockY() + ", "
                    + at.getBlockZ() + " are not in the region");
        }
        List<Trees.Placed> changes;
        if (type == org.bukkit.TreeType.CHORUS_PLANT) {
            changes = ChorusTree.plan(at, random, this::stateAt);
        } else if (cx == chunkX && cz == chunkZ) {
            changes = Trees.plan(null, at, random, type, true, blocks, originX(), minY, originZ());
        } else {
            try (Arena arena = Arena.ofConfined()) {
                changes = Trees.plan(
                        null, at, random, type, true, around(cx, cz, arena), (cx - 1) * 16, minY, (cz - 1) * 16);
            }
        }
        for (var p : changes) {
            BlockState state = blockState(p.x(), p.y(), p.z(), p.state());
            boolean place = predicate == null || predicate.test(state);
            // Paper's region drops what a tree sets outside it.
            if (place && isInRegion(p.x(), p.y(), p.z())) setBlockState(p.x(), p.y(), p.z(), state);
        }
        return !changes.isEmpty();
    }

    /**
     * The 3×3 chunks around a chunk of the area, air where they leave it: the server plans a tree
     * only from the middle chunk.
     */
    MemorySegment around(int cx, int cz, Arena arena) {
        MemorySegment out = arena.allocate(blocks.byteSize(), JAVA_INT.byteAlignment());
        int dx = (cx - chunkX) * 16;
        int dz = (cz - chunkZ) * 16;
        int width = W - Math.abs(dx);
        for (int y = 0; y < height; y++) {
            for (int z = Math.max(0, -dz); z < Math.min(W, W - dz); z++) {
                long from = ((long) y * W + z + dz) * W + Math.max(0, dx);
                long to = ((long) y * W + z) * W + Math.max(0, -dx);
                MemorySegment.copy(blocks, from * 4, out, to * 4, width * 4L);
            }
        }
        return out;
    }

    private static final MethodHandle WRITE =
            java.lang.foreign.Linker.nativeLinker().downcallHandle(SoulCore.BYTE_SINK_WRITE);
    private final Map<java.util.UUID, Entity> spawned = new java.util.LinkedHashMap<>();

    @Override
    public <T extends Entity> T createEntity(Location at, Class<T> type) {
        return type.cast(create(at, VWorld.typeOf(type)));
    }

    private Entity create(Location at, EntityType type) {
        return create(at, type, Map.of());
    }

    Entity create(Location at, EntityType type, Map<String, Object> data) {
        at.checkFinite();
        if (type == null || !type.isSpawnable() || type == EntityType.PLAYER || !isInRegion(at)) {
            throw new IllegalArgumentException("Cannot generate " + type + " at " + at);
        }
        Location here = at.clone();
        here.setWorld(world);
        return VWorldGaps.Unspawned.create(world instanceof VWorld w ? w : null, type, here, data);
    }

    @Override
    public <T extends Entity> T addEntity(T entity) {
        var state = VWorldGaps.Unspawned.state(entity);
        if (state == null
                || state.removed
                || !isInRegion(entity.getLocation())
                || spawned.putIfAbsent(entity.getUniqueId(), entity) != null) {
            throw new IllegalArgumentException("Entity already added, removed or outside region");
        }
        return entity;
    }

    @Override
    public Entity spawnEntity(Location at, EntityType type, boolean randomizeData) {
        return addEntity(create(at, type));
    }

    @Override
    public <T extends Entity> T spawn(Location at, Class<T> type, Consumer<? super T> before, SpawnReason reason) {
        return spawn(at, type, true, before);
    }

    @Override
    public <T extends Entity> T spawn(Location at, Class<T> type, boolean randomizeData, Consumer<? super T> before) {
        T entity = createEntity(at, type);
        if (before != null) before.accept(entity);
        var state = VWorldGaps.Unspawned.state(entity);
        if (state != null && state.removed) return entity;
        return addEntity(entity);
    }

    void finish(MemorySegment sink) {
        tiles.values().removeIf(t -> t.output() == null);
        if (spawned.isEmpty() && tiles.isEmpty()) return;
        if (!tiles.isEmpty() && SoulSlots.hostMinor() < 4) {
            for (Tile tile : tiles.values()) {
                var fields = Snbt.compound(tile.output());
                fields.keySet().removeAll(List.of("id", "x", "y", "z"));
                if (!fields.isEmpty())
                    throw new UnsupportedOperationException("Generating block entities requires slots 1.4");
            }
            tiles.clear();
            if (spawned.isEmpty()) return;
        }
        if (sink.address() == 0) {
            throw new UnsupportedOperationException("Generating entities requires slots 1.3");
        }
        MemorySegment rec = sink.reinterpret(SoulCore.ByteSink.SIZE);
        MemorySegment write = rec.get(ADDRESS, SoulCore.ByteSink.write);
        MemorySegment state = rec.get(ADDRESS, SoulCore.ByteSink.state);
        for (Tile tile : tiles.values()) {
            emit(write, state, "{cx:" + chunkX + ",cz:" + chunkZ + ",block_entity:" + tile.output() + "}");
        }
        tiles.clear();
        for (Entity entity : spawned.values()) {
            Map<String, Object> nbt = VWorldGaps.Unspawned.release(entity);
            if (nbt == null) continue;
            if (!(nbt.get("Pos") instanceof List<?> pos)
                    || pos.size() != 3
                    || !isInRegion(new Location(
                            world,
                            ((Number) pos.get(0)).doubleValue(),
                            ((Number) pos.get(1)).doubleValue(),
                            ((Number) pos.get(2)).doubleValue()))) {
                throw new IllegalArgumentException("Entity moved outside population area");
            }
            nbt.put("id", entity.getType().getKey().toString());
            nbt.put("UUID", VEntityKinds.uuidNbt(entity.getUniqueId()));
            emit(write, state, Snbt.write(nbt));
        }
        spawned.clear();
    }

    private static void emit(MemorySegment write, MemorySegment state, String record) {
        try {
            WRITE.invokeExact(write, state, Native.scratch().str(record));
        } catch (Throwable t) {
            throw Native.rethrow(t);
        }
    }

    @Override
    public List<Entity> getEntities() {
        List<Entity> result = new ArrayList<>();
        for (Entity entity : spawned.values()) {
            var state = VWorldGaps.Unspawned.state(entity);
            if (state != null && !state.removed) result.add(entity);
        }
        return result;
    }

    @Override
    public List<LivingEntity> getLivingEntities() {
        return new ArrayList<>(getEntitiesByClass(LivingEntity.class));
    }

    @Override
    public <T extends Entity> Collection<T> getEntitiesByClass(Class<T> type) {
        List<T> result = new ArrayList<>();
        for (Entity entity : getEntities()) {
            if (type.isInstance(entity)) result.add(type.cast(entity));
        }
        return result;
    }

    @Override
    public Collection<Entity> getEntitiesByClasses(Class<?>... types) {
        List<Entity> result = getEntities();
        result.removeIf(e -> java.util.Arrays.stream(types).noneMatch(t -> t.isInstance(e)));
        return result;
    }
}

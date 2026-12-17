// SPDX-License-Identifier: GPL-3.0-only
package dev.soulshale.bukkit;

import dev.soulshale.jvm.Native;
import dev.soulshale.jvm.abi.*;
import java.lang.foreign.MemorySegment;
import java.lang.invoke.MethodHandle;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;

import static java.lang.foreign.ValueLayout.JAVA_DOUBLE;
import static java.lang.foreign.ValueLayout.JAVA_FLOAT;
import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;

/** A Soulshale world (dimension) as a Bukkit {@link World}: a thin wrapper around its id. */
public abstract class VWorld extends org.bukkit.craftbukkit.CraftWorld implements VWorldMore {
    static final MethodHandle NEW = Impl.constructor(VWorld.class, int.class, String.class);

    final int id;
    private final String key;
    private final String name;
    private volatile UUID uid;
    private volatile boolean uidResolved;

    /** The type it was created with in this run (createWorld); NORMAL otherwise. */
    org.bukkit.WorldType worldType = org.bukkit.WorldType.NORMAL;
    /** Whether it was created with structures in this run (createWorld); true otherwise. */
    boolean structures = true;
    /**
     * The chunk whose load event runs now ({@link #packChunk}), {@link #NO_CHUNK} otherwise: it
     * counts as loaded while its listeners run, as on Paper, also when its tickets were dropped in
     * the same tick (a pregenerator's chunk). World thread only.
     */
    long loadEventChunk = NO_CHUNK;
    static final long NO_CHUNK = Long.MIN_VALUE;

    static long packChunk(int x, int z) {
        return ((long) x << 32) | (z & 0xffffffffL);
    }

    protected VWorld(int id, String key) {
        this.id = id;
        this.key = key;
        // The default world's dimensions are named after level-name, as on Paper.
        String level = Layer.server == null ? "world" : Layer.server.levelName();
        this.name = switch (key) {
            case "minecraft:overworld" -> level;
            case "minecraft:the_nether" -> level + "_nether";
            case "minecraft:the_end" -> level + "_the_end";
            default -> key.startsWith("minecraft:") ? key.substring(key.indexOf(':') + 1).replace('/', '_') : paperName(key);
        };
        this.uid = UUID.nameUUIDFromBytes(key.getBytes(StandardCharsets.UTF_8));
    }

    /**
     * Paper's name of a dimension of another namespace than {@code minecraft} (a data pack's, or
     * a plugin's {@code WorldCreator} key): {@code <level-name>_<namespace>_<path>}.
     */
    static String paperName(String key) {
        String level = Layer.server == null ? "world" : Layer.server.levelName();
        int colon = key.indexOf(':');
        return level + "_" + key.substring(0, colon) + "_" + key.substring(colon + 1).replace('/', '_');
    }

    public int id() {
        return id;
    }

    /** The dimension key, e.g. {@code minecraft:overworld}. */
    public String dimensionKey() {
        return key;
    }

    @Override
    public org.bukkit.WorldType getWorldType() {
        return worldType;
    }

    @Override
    public boolean canGenerateStructures() {
        return structures;
    }

    @Override
    public Location getSpawnLocation() {
        if (!Ctx.current().equals(MemorySegment.NULL)) {
            var s = Native.scratch();
            MemorySegment out = s.alloc(SsCore.Location.SIZE);
            try {
                if (SsWorlds.spawn(Ctx.current(), Api.world(id), out) == SsCore.status.OK) {
                    Location at = Events.location(out, 0);
                    at.setWorld(this);
                    return at;
                }
            } catch (UnsupportedOperationException e) {
                // An older server.
            }
        }
        return new Location(this, 0.5, 64, 0.5);
    }

    @Override
    public boolean setSpawnLocation(Location location) {
        if (location == null || (location.getWorld() != null && location.getWorld() != this)) {
            return false;
        }
        Native.scratch();
        MemorySegment at = WorldApi.location(id, location);
        try {
            if (SsWorlds.set_spawn(Ctx.current(), Api.world(id), at) != SsCore.status.OK) {
                return false;
            }
        } catch (UnsupportedOperationException e) {
            return false;
        }
        // the server fires SpawnChangeEvent (SPAWN_CHANGE) when the spawn changes
        return true;
    }

    @Override
    public boolean setSpawnLocation(int x, int y, int z, float angle) {
        return setSpawnLocation(new Location(this, x, y, z, angle, 0));
    }

    @Override
    public boolean setSpawnLocation(int x, int y, int z) {
        return setSpawnLocation(x, y, z, 0);
    }

    @Override
    public String getName() {
        return name;
    }

    @Override
    public org.bukkit.generator.ChunkGenerator getGenerator() {
        return Generators.generator(name);
    }

    @Override
    public org.bukkit.generator.BiomeProvider getBiomeProvider() {
        return Generators.biomeProvider(name);
    }

    @Override
    public java.util.List<org.bukkit.generator.BlockPopulator> getPopulators() {
        return Generators.populators(name);
    }

    @Override
    public UUID getUID() {
        if (!uidResolved) {
            WorldApi.Info info = WorldApi.info(id);
            if (info != null && info.folder() != null && !info.folder().isEmpty()) {
                uidResolved = true;
                java.io.File f = new java.io.File(info.folder(), "uid.dat");
                if (!f.isFile() || f.length() < 16) {
                    int colon = key.indexOf(':');
                    if (colon > 0 && !"minecraft:overworld".equals(key)) {
                        String rel = "dimensions/" + key.substring(0, colon) + "/" + key.substring(colon + 1) + "/uid.dat";
                        java.io.File dim = new java.io.File(info.folder(), rel);
                        if (dim.isFile() && dim.length() >= 16) {
                            f = dim;
                        } else {
                            String level = Layer.server != null ? Layer.server.levelName() : "world";
                            java.io.File lvlDim = new java.io.File(level, rel);
                            if (lvlDim.isFile() && lvlDim.length() >= 16) {
                                f = lvlDim;
                            }
                        }
                    }
                }
                if (f.isFile() && f.length() >= 16) {
                    try (java.io.DataInputStream in = new java.io.DataInputStream(new java.io.FileInputStream(f))) {
                        uid = new UUID(in.readLong(), in.readLong());
                    } catch (java.io.IOException ignored) {
                    }
                }
            }
        }
        return uid;
    }

    @Override
    public Environment getEnvironment() {
        Environment e = environment;
        if (e == null) {
            e = switch (key) {
                case "minecraft:overworld" -> Environment.NORMAL;
                case "minecraft:the_nether" -> Environment.NETHER;
                case "minecraft:the_end" -> Environment.THE_END;
                default -> hostEnvironment();
            };
            environment = e;
        }
        return e;
    }

    private Environment environment;

    /** The environment a plugin created the world with (a data pack's dimension type reports it, as on Paper). */
    void environment(Environment environment) {
        this.environment = environment;
    }

    /** {@code {minY, height, logical}} of the world's dimension type, from the server once. */
    private volatile int[] bounds;

    private int[] bounds() {
        int[] b = bounds;
        if (b == null) {
            WorldApi.Info info = WorldApi.info(id);
            b = info == null ? null : new int[] {info.minY(), info.height()};
            if (b == null) {
                return getEnvironment() == Environment.NORMAL ? new int[] {-64, 384} : new int[] {0, 256};
            }
            bounds = b;
        }
        return b;
    }

    /** The dimension type key, e.g. {@code minecraft:overworld} or a data pack's. */
    String dimensionType() {
        WorldApi.Info info = WorldApi.info(id);
        return info == null ? "minecraft:overworld" : info.dimensionType();
    }

    /** The environment of an extra world as the server reports it. */
    private Environment hostEnvironment() {
        WorldApi.Info info = WorldApi.info(id);
        if (info == null) {
            return Environment.NORMAL;
        }
        return switch (info.environment()) {
            case SsWorlds.environment.NETHER -> Environment.NETHER;
            case SsWorlds.environment.THE_END -> Environment.THE_END;
            case SsWorlds.environment.CUSTOM -> Environment.CUSTOM;
            default -> Environment.NORMAL;
        };
    }

    @Override
    public org.bukkit.Chunk[] getLoadedChunks() {
        long[] keys = loadedChunkKeys();
        org.bukkit.Chunk[] out = new org.bukkit.Chunk[keys.length];
        for (int i = 0; i < keys.length; i++) {
            // ChunkPos.toLong: x in the low 32 bits, z in the high ones.
            out[i] = VChunk.create(this, (int) keys[i], (int) (keys[i] >> 32));
        }
        return out;
    }

    @Override
    public org.bukkit.Chunk getChunkAt(int x, int z) {
        return VChunk.create(this, x, z);
    }

    @Override
    public org.bukkit.Chunk getChunkAt(int x, int z, boolean generate) {
        return VChunk.create(this, x, z);
    }

    @Override
    public org.bukkit.Chunk getChunkAt(Block block) {
        com.google.common.base.Preconditions.checkArgument(block != null, "null block");
        return VChunk.create(this, block.getX() >> 4, block.getZ() >> 4);
    }

    @Override
    public boolean isChunkLoaded(int x, int z) {
        if (Layer.server != null && Layer.server.stopping) {
            return false;
        }
        return VChunk.state(this, x, z) != SsChunks.chunk_state.UNLOADED;
    }

    @Override
    public void loadChunk(org.bukkit.Chunk chunk) {
        getChunkAt(chunk.getX(), chunk.getZ()).load();
    }

    /** Force-loads a chunk or ends it, as {@code /forceload} (saved with the world). */
    @Override
    public void setChunkForceLoaded(int x, int z, boolean forced) {
        getChunkAt(x, z).setForceLoaded(forced);
    }

    /** Whether a chunk is force-loaded ({@code /forceload}). */
    @Override
    public boolean isChunkForceLoaded(int x, int z) {
        if (Ctx.asyncTask()) {
            return Layer.server.scheduler.onWorldAndWait(id, () -> isChunkForceLoaded(x, z));
        }
        var s = Native.scratch();
        MemorySegment out = s.alloc(4);
        Ctx.check(SsChunks.is_force_loaded(Ctx.current(), Api.world(id), x, z, out), "World.isChunkForceLoaded");
        return out.get(JAVA_INT, 0) != 0;
    }

    /** The force-loaded chunks ({@code /forceload}). */
    @Override
    public Collection<org.bukkit.Chunk> getForceLoadedChunks() {
        Native.scratch();
        List<org.bukkit.Chunk> out = new ArrayList<>();
        List<Long> packed = new ArrayList<>();
        Ctx.check(Native.forEach(sink -> SsChunks.force_loaded(Ctx.current(), Api.world(id), sink),
                item -> packed.add(item.get(JAVA_LONG, 0))), "World.getForceLoadedChunks");
        for (long p : packed) {
            out.add(getChunkAt((int) p, (int) (p >> 32)));
        }
        return out;
    }

    /**
     * Unloads a chunk within the next two ticks (its entities and block entities written back
     * first); without {@code save} its block changes since the last save are not saved. False
     * while players see it, it is force-loaded or a plugin holds a ticket on it.
     */
    @Override
    public boolean unloadChunk(int x, int z, boolean save) {
        var s = Native.scratch();
        MemorySegment out = s.alloc(4);
        Ctx.check(SsChunks.unload(Ctx.current(), Api.world(id), x, z, save ? 1 : 0, out), "World.unloadChunk");
        return out.get(JAVA_INT, 0) != 0;
    }

    /** Queues a chunk for unloading, as {@link #unloadChunk(int, int, boolean)} with saving. */
    @Override
    public boolean unloadChunkRequest(int x, int z) {
        // a request: always accepted, as on Paper, even when the chunk stays loaded
        unloadChunk(x, z, true);
        return true;
    }

    /** Sends a loaded chunk again to the players that see it, with their next chunk batch. */
    @Override
    public boolean refreshChunk(int x, int z) {
        var s = Native.scratch();
        MemorySegment out = s.alloc(4);
        Ctx.check(SsChunks.refresh(Ctx.current(), Api.world(id), x, z, out), "World.refreshChunk");
        return out.get(JAVA_INT, 0) != 0;
    }

    /** Grows Vanilla's tree of {@code type} at {@code location} as a sapling would (it needs soil and room). */
    @Override
    public boolean generateTree(Location location, org.bukkit.TreeType type) {
        return !Trees.place(this, location, null, type, false).isEmpty();
    }

    @Override
    public boolean generateTree(Location location, org.bukkit.TreeType type, org.bukkit.BlockChangeDelegate delegate) {
        return Trees.place(this, location, type, delegate);
    }

    /** The tree with a random seeded from {@code random} (Paper draws from it directly: the trees differ). */
    @Override
    public boolean generateTree(Location location, java.util.Random random, org.bukkit.TreeType type) {
        return !Trees.place(this, location, random, type, false).isEmpty();
    }

    @Override
    @SuppressWarnings("overloads") // Paper's own pair of overloads
    public boolean generateTree(Location location, java.util.Random random, org.bukkit.TreeType type,
            java.util.function.Consumer<? super org.bukkit.block.BlockState> stateConsumer) {
        return Trees.place(this, location, random, type, stateConsumer, null);
    }

    @Override
    @SuppressWarnings("overloads") // Paper's own pair of overloads
    public boolean generateTree(Location location, java.util.Random random, org.bukkit.TreeType type,
            java.util.function.Predicate<? super org.bukkit.block.BlockState> statePredicate) {
        return Trees.place(this, location, random, type, null, statePredicate);
    }

    @Override
    public boolean isChunkLoaded(org.bukkit.Chunk chunk) {
        return chunk.getWorld() == this && isChunkLoaded(chunk.getX(), chunk.getZ());
    }

    @Override
    public boolean isChunkGenerated(int x, int z) {
        return ChunkLoads.generationStateNow(this, x, z) == io.papermc.paper.world.chunk.ChunkGenerationState.GENERATED;
    }

    @Override
    public io.papermc.paper.world.chunk.ChunkGenerationState getChunkGenerationState(int x, int z) {
        return ChunkLoads.generationStateNow(this, x, z);
    }

    @Override
    public java.util.concurrent.CompletableFuture<io.papermc.paper.world.chunk.ChunkGenerationState> getChunkGenerationStateAsync(int x, int z) {
        if (!Ctx.current().equals(MemorySegment.NULL) && isChunkLoaded(x, z)) {
            return java.util.concurrent.CompletableFuture.completedFuture(getChunkGenerationState(x, z));
        }
        return ChunkLoads.generationState(this, x, z);
    }

    @Override
    public void getChunkAtAsync(int x, int z, boolean generate, boolean urgent,
            java.util.function.Consumer<? super org.bukkit.Chunk> callback) {
        // With generate, the server loads or generates the chunk in its parallel chunk pipeline
        // and the callback runs on the global owner once it is loaded, as on Paper: chunk
        // pregenerators such as Chunky rely on it. Callable from any thread.
        if (!Ctx.current().equals(MemorySegment.NULL) && isChunkLoaded(x, z)) {
            // a loaded chunk at once, as Paper completes the future of a loaded chunk
            callback.accept(getChunkAt(x, z));
        } else if (generate) {
            ChunkLoads.request(this, x, z, () -> callback.accept(getChunkAt(x, z)));
        } else if (!Ctx.current().equals(MemorySegment.NULL)) {
            callback.accept(getChunkAt(x, z));
        } else {
            ((VServer) org.bukkit.Bukkit.getServer()).scheduler.onWorld(id, () -> callback.accept(getChunkAt(x, z)));
        }
    }

    @Override
    public org.bukkit.WorldBorder getWorldBorder() {
        return VWorldBorder.create(this);
    }

    @Override
    public int getMinHeight() {
        return bounds()[0];
    }

    @Override
    public int getMaxHeight() {
        int[] b = bounds();
        return b[0] + b[1];
    }

    @Override
    public int getLogicalHeight() {
        return getEnvironment() == Environment.NETHER ? 128 : getMaxHeight() - getMinHeight();
    }

    @Override
    public Block getBlockAt(int x, int y, int z) {
        return VBlock.create(this, x, y, z);
    }

    @Override
    public Block getBlockAt(Location location) {
        return getBlockAt(location.getBlockX(), location.getBlockY(), location.getBlockZ());
    }

    @Override
    public List<Player> getPlayers() {
        List<Player> out = new ArrayList<>();
        for (VPlayer p : Layer.server.joinOrder) {
            if (p.worldId() == id) {
                out.add(p);
            }
        }
        return out;
    }

    @Override
    public Collection<Entity> getNearbyEntities(Location location, double x, double y, double z) {
        if (location == null || !equals(location.getWorld())) {
            throw new IllegalArgumentException("Location is from different world");
        }
        List<Entity> result = new ArrayList<>();
        inBox(location.getX() - x, location.getY() - y, location.getZ() - z,
                location.getX() + x, location.getY() + y, location.getZ() + z, result::add);
        return result;
    }

    @Override
    public Collection<Entity> getNearbyEntities(Location location, double x, double y, double z,
            java.util.function.Predicate<? super Entity> filter) {
        List<Entity> result = new ArrayList<>();
        for (Entity e : getNearbyEntities(location, x, y, z)) {
            if (filter == null || filter.test(e)) {
                result.add(e);
            }
        }
        return result;
    }

    @Override
    public Collection<Entity> getNearbyEntities(org.bukkit.util.BoundingBox box) {
        return getNearbyEntities(box, null);
    }

    @Override
    public Collection<Entity> getNearbyEntities(org.bukkit.util.BoundingBox box,
            java.util.function.Predicate<? super Entity> filter) {
        List<Entity> result = new ArrayList<>();
        inBox(box.getMinX(), box.getMinY(), box.getMinZ(), box.getMaxX(), box.getMaxY(), box.getMaxZ(), e -> {
            if (filter == null || filter.test(e)) {
                result.add(e);
            }
        });
        return result;
    }

    @Override
    public long getFullTime() {
        var s = Native.scratch();
        MemorySegment out = s.alloc(8);
        Ctx.check(SsWorlds.time(Native.plugin, Api.world(id), out), "World.getFullTime");
        return out.get(JAVA_LONG, 0);
    }

    @Override
    public long getTime() {
        return Math.floorMod(getFullTime(), 24000L);
    }

    /** Vanilla's {@code getGameTime}: the ticks the world has run, which setting the time leaves alone. */
    @Override
    public long getGameTime() {
        var s = Native.scratch();
        MemorySegment out = s.alloc(8);
        Ctx.check(SsWorlds.game_time(Ctx.current(), Api.world(id), out), "World.getGameTime");
        return out.get(JAVA_LONG, 0);
    }

    /** Vanilla's {@code skyDarken}: how much the time of day and the weather darken sky light (0 to 11). */
    int skyDarken() {
        if (Ctx.asyncTask()) {
            return Layer.server.scheduler.onWorldAndWait(id, this::skyDarken);
        }
        var s = Native.scratch();
        MemorySegment out = s.alloc(4);
        Ctx.check(SsWorlds.sky_darken(Ctx.current(), Api.world(id), out), "World sky darkness");
        return out.get(JAVA_INT, 0);
    }

    /** The moon phase of the day ({@code dayTime / 24000}), as Paper reports it. */
    @Override
    public io.papermc.paper.world.MoonPhase getMoonPhase() {
        return io.papermc.paper.world.MoonPhase.getPhase(getFullTime() / 24000L);
    }

    /** Vanilla's {@code isBrightOutside}: no fixed time and the sky darkened by less than 4. */
    @Override
    public boolean isDayTime() {
        return !isFixedTime() && skyDarken() < 4;
    }

    @Override
    public void setFullTime(long time) {
        if (Events.listens(org.bukkit.event.world.TimeSkipEvent.class)) {
            // Paper: a plugin's time change is a time skip (CUSTOM) listeners may change or cancel.
            long now = getFullTime();
            var skip = new org.bukkit.event.world.TimeSkipEvent(this, WorldStateEvents.clock(this),
                    org.bukkit.event.world.ClockTimeSkipEvent.SkipReason.CUSTOM, time - now);
            if (!skip.callEvent()) {
                return;
            }
            time = now + skip.getSkipAmount();
        }
        Native.scratch();
        int status = SsWorlds.set_time(Native.plugin, Api.world(id), time);
        // A dimension without a clock (the Nether, the End) has no time to set: Paper ignores it.
        if (status != SsCore.status.NOT_FOUND) {
            Ctx.check(status, "World.setFullTime");
        }
    }

    @Override
    public void setTime(long time) {
        long full = getFullTime();
        setFullTime(full - Math.floorMod(full, 24000L) + time);
    }

    /** The side of the areas {@link #getEntities} asks for, as a shift: 2048 blocks, the most the host answers at once. */
    private static final int AREA_SHIFT = 11;

    /**
     * All entities of the world: entities exist only in loaded chunks, wherever they are (around
     * players, the spawn, force-loaded chunks and plugin tickets far away). One box query per
     * 2048-block area that holds a loaded chunk, without duplicates.
     */
    @Override
    public List<Entity> getEntities() {
        java.util.Map<UUID, Entity> found = new java.util.LinkedHashMap<>();
        try {
            java.util.Set<Long> areas = new java.util.LinkedHashSet<>();
            int chunkShift = AREA_SHIFT - 4;
            for (long key : loadedChunkKeys()) {
                // ChunkPos.toLong: x in the low 32 bits, z in the high ones.
                int ax = (int) key >> chunkShift;
                int az = (int) (key >> 32) >> chunkShift;
                areas.add(((long) ax << 32) | (az & 0xFFFFFFFFL));
            }
            double side = 1 << AREA_SHIFT;
            for (long area : areas) {
                double x0 = (double) ((int) (area >> 32)) * side;
                double z0 = (double) ((int) area) * side;
                inBox(x0, getMinHeight(), z0, x0 + side, getMaxHeight(), z0 + side,
                        e -> found.putIfAbsent(e.getUniqueId(), e));
            }
        } catch (IllegalStateException e) {
            // Another world's task owns it (e.g. /gc listing every world): its entities
            // cannot be read from here, as Folia; the listing leaves them out.
            return List.of();
        }
        return new ArrayList<>(found.values());
    }

    @Override
    public List<org.bukkit.entity.LivingEntity> getLivingEntities() {
        List<org.bukkit.entity.LivingEntity> out = new ArrayList<>();
        for (Entity e : getEntities()) {
            if (e instanceof org.bukkit.entity.LivingEntity l) {
                out.add(l);
            }
        }
        return out;
    }

    @Override
    @SuppressWarnings({"unchecked", "deprecation"})
    public <T extends Entity> Collection<T> getEntitiesByClass(Class<T>... classes) {
        return (Collection<T>) getEntitiesByClasses(classes);
    }

    @Override
    public <T extends Entity> Collection<T> getEntitiesByClass(Class<T> type) {
        List<T> out = new ArrayList<>();
        for (Entity e : getEntities()) {
            if (type.isInstance(e)) {
                out.add(type.cast(e));
            }
        }
        return out;
    }

    @Override
    public Collection<Entity> getEntitiesByClasses(Class<?>... classes) {
        List<Entity> out = new ArrayList<>();
        for (Entity e : getEntities()) {
            for (Class<?> c : classes) {
                if (c.isInstance(e)) {
                    out.add(e);
                    break;
                }
            }
        }
        return out;
    }

    /** The entities whose bounding box meets a box; none for an inverted box (a negative radius), as on Paper. */
    private void inBox(double x0, double y0, double z0, double x1, double y1, double z1,
            java.util.function.Consumer<Entity> sink) {
        if (!(x0 <= x1 && y0 <= y1 && z0 <= z1)) {
            return;
        }
        double side = SsEntities.entity_limits.MAX_BOX_SIDE;
        if (x1 - x0 > side || y1 - y0 > side || z1 - z0 > side) {
            // larger than the server answers for at once: every entity of the world whose position is in it
            for (Entity e : getEntities()) {
                Location at = e.getLocation();
                if (at.getX() >= x0 && at.getX() <= x1 && at.getY() >= y0 && at.getY() <= y1 && at.getZ() >= z0 && at.getZ() <= z1) {
                    sink.accept(e);
                }
            }
            return;
        }
        Native.scratch();
        MemorySegment area = WorldApi.aabb(x0, y0, z0, x1, y1, z1);
        MemorySegment world = Api.world(id);
        List<UUID> found = new ArrayList<>();
        List<Integer> kinds = new ArrayList<>();
        Ctx.check(Native.forEach(each -> SsEntities.in_box(Ctx.current(), world, area, SsCore.key.NONE, each),
                item -> {
                    found.add(Native.uuid(item.asSlice(SsEntities.EntityInfo.uuid, SsCore.Uuid.SIZE)));
                    kinds.add(item.get(JAVA_INT, SsEntities.EntityInfo.kind));
                }),
                "getNearbyEntities");
        for (int i = 0; i < found.size(); i++) {
            UUID uuid = found.get(i);
            VPlayer player = Layer.server.players.get(uuid);
            // Typed (an item is an Item), so plugins' instanceof checks work.
            sink.accept(player != null ? player : VEntity.create(this, uuid, VEntity.typeOfKind(kinds.get(i))));
        }
    }

    @Override
    public org.bukkit.NamespacedKey getKey() {
        return org.bukkit.NamespacedKey.fromString(key);
    }

    @Override
    public net.kyori.adventure.key.Key key() {
        return getKey();
    }

    /** The world's folder as the server reports it (relative to the server directory). */
    @Override
    public java.io.File getWorldFolder() {
        WorldApi.Info info = WorldApi.info(id);
        if (info == null) {
            throw new IllegalStateException("World.getWorldFolder: not loaded or not found");
        }
        return new java.io.File(info.folder());
    }

    @Override
    public java.nio.file.Path getWorldPath() {
        return getWorldFolder().toPath();
    }

    /** {@code world_prop.DIFFICULTY} of worlds 1.11. */
    private static final int DIFFICULTY = 7;

    /** Without worlds 1.11: {@code difficulty} of server.properties, or what a plugin set since. */
    private static volatile org.bukkit.Difficulty difficulty;

    @Override
    @SuppressWarnings("deprecation")
    public org.bukkit.Difficulty getDifficulty() {
        if (NativeProps.hasDifficulty()) {
            return org.bukkit.Difficulty.getByValue((int) NativeProps.worldNumber(this, DIFFICULTY, "World.getDifficulty"));
        }
        org.bukkit.Difficulty d = difficulty;
        if (d != null) {
            return d;
        }
        String value = "easy";
        try (var in = java.nio.file.Files.newBufferedReader(java.nio.file.Path.of("server.properties"))) {
            java.util.Properties p = new java.util.Properties();
            p.load(in);
            value = p.getProperty("difficulty", "easy").strip().toLowerCase(java.util.Locale.ROOT);
        } catch (java.io.IOException e) {
            // default
        }
        return switch (value) {
            case "peaceful", "0" -> org.bukkit.Difficulty.PEACEFUL;
            case "normal", "2" -> org.bukkit.Difficulty.NORMAL;
            case "hard", "3" -> org.bukkit.Difficulty.HARD;
            default -> org.bukkit.Difficulty.EASY;
        };
    }

    @Override
    public void setDifficulty(org.bukkit.Difficulty value) {
        if (NativeProps.hasDifficulty()) {
            // the server tells the players and fires WorldDifficultyChangeEvent without a source, as Paper does
            NativeProps.setWorld(this, DIFFICULTY, () -> NativeProps.integer(value.ordinal()), "World.setDifficulty");
            return;
        }
        if (value == getDifficulty()) {
            // as on Paper: nothing changes, nothing is said
            return;
        }
        var s = Native.scratch();
        Ctx.check(SsCommands.run_console(Native.plugin, s.str("difficulty " + value.name().toLowerCase(java.util.Locale.ROOT))),
                "World.setDifficulty");
        difficulty = value;
    }

    @Override
    @SuppressWarnings("deprecation")
    public String[] getGameRules() {
        List<String> names = new java.util.ArrayList<>();
        for (org.bukkit.GameRule<?> rule : org.bukkit.Registry.GAME_RULE) {
            String feature = RULE_FEATURES.get(rule.getName());
            if (feature == null || hasFeature(feature)) {
                names.add(rule.getName());
            }
        }
        return names.toArray(String[]::new);
    }

    /** Vanilla's game rules that exist only with an experimental feature (as their registration says). */
    private static final java.util.Map<String, String> RULE_FEATURES = java.util.Map.of("max_minecart_speed", "minecraft:minecart_improvements");

    private boolean hasFeature(String key) {
        for (org.bukkit.FeatureFlag flag : getFeatureFlags()) {
            if (flag.getKey().toString().equals(key)) {
                return true;
            }
        }
        return false;
    }

    /** Vanilla's coordinate scale of the world's dimension type (8 for the Nether). */
    @Override
    public double getCoordinateScale() {
        return getEnvironment() == Environment.NETHER ? 8.0 : 1.0;
    }

    /** PvP is the server's game rule {@code pvp}. */
    @Override
    public boolean getPVP() {
        String value = ruleText("pvp");
        return value == null || !value.strip().equals("false");
    }

    @Override
    public void setPVP(boolean pvp) {
        String value = Boolean.toString(pvp);
        // As Paper: the change of the pvp rule fires its event (without a sender).
        org.bukkit.GameRule<?> rule = Events.listens(io.papermc.paper.event.world.WorldGameRuleChangeEvent.class)
                ? org.bukkit.Registry.GAME_RULE.get(org.bukkit.NamespacedKey.minecraft("pvp")) : null;
        if (rule != null) {
            var event = new io.papermc.paper.event.world.WorldGameRuleChangeEvent(this, null, rule, value);
            if (!ApiEvents.call(event)) {
                return;
            }
            value = event.getValue();
        }
        var s = Native.scratch();
        Ctx.check(SsWorlds.set_game_rule(Native.plugin, Api.world(id), s.str("pvp"), s.str(value)),
                "World.setPVP");
    }

    @Override
    public long getSeed() {
        WorldApi.Info info = WorldApi.info(id);
        if (info == null) {
            throw new IllegalStateException("World.getSeed: not loaded or not found");
        }
        return info.seed();
    }

    @Override
    public int getSeaLevel() {
        return switch (getEnvironment()) {
            case NETHER -> 32;
            case THE_END -> 0;
            default -> 63;
        };
    }

    @Override
    public Entity getEntity(UUID uuid) {
        VPlayer player = Layer.server.players.get(uuid);
        if (player != null) {
            return player.getWorld() == this ? player : null;
        }
        var s = Native.scratch();
        MemorySegment entity = s.uuid(uuid);
        MemorySegment at = s.alloc(SsCore.Location.SIZE);
        MemorySegment kind = s.alloc(4);
        if (SsEntities.location(Ctx.current(), entity, at) != SsCore.status.OK
                || at.get(JAVA_INT, SsCore.Location.world + SsCore.WorldHandle.index) != id
                || SsEntities.kind(Ctx.current(), entity, kind) != SsCore.status.OK) {
            return null;
        }
        return VEntity.create(this, uuid, VEntity.typeOf(Api.keyName(kind.get(JAVA_INT, 0))));
    }

    @Override
    public int getEntityCount() {
        return getEntities().size();
    }

    /** Saves the server's worlds (the host saves all worlds at once; chunks are not flushed). */
    @Override
    public void save() {
        var s = Native.scratch();
        SsCommands.run_console(Native.plugin, s.str("save-all"));
    }

    @Override
    public void save(boolean flush) {
        var s = Native.scratch();
        SsCommands.run_console(Native.plugin, s.str(flush ? "save-all flush" : "save-all"));
    }

    @Override
    public int getPlayerCount() {
        return getPlayers().size();
    }

    @Override
    public boolean getAllowAnimals() {
        return (spawnFlags() & SsWorlds.spawn_flag.ANIMALS) != 0;
    }

    @Override
    public boolean getAllowMonsters() {
        // the spawn_monsters game rule (server.properties' spawn-monsters before) turns them off too
        return (spawnFlags() & SsWorlds.spawn_flag.MONSTERS) != 0 && !"false".equals(ruleText("spawn_monsters"));
    }

    @Override
    public boolean isAutoSave() {
        return autoSave;
    }

    /** The server saves every world on its own schedule; the flag is kept for the plugin to read. */
    private volatile boolean autoSave = true;

    @Override
    public void setAutoSave(boolean value) {
        autoSave = value;
    }

    /** The world's view distance, the server's configured one before worlds 1.3. */
    @Override
    public int getViewDistance() {
        var s = Native.scratch();
        MemorySegment out = s.alloc(4);
        try {
            if (SsWorlds.view_distance(Native.plugin, Api.world(id), out) == SsCore.status.OK) {
                return out.get(JAVA_INT, 0);
            }
        } catch (UnsupportedOperationException e) {
            // An older server: the configured distance.
        }
        return Layer.server.getViewDistance();
    }

    @Override
    public void setViewDistance(int viewDistance) {
        checkDistance(viewDistance, "View");
        Ctx.check(SsWorlds.set_view_distance(Native.plugin, Api.world(id), viewDistance), "World.setViewDistance");
    }

    /**
     * The distance a plugin set for sending chunks, -1 for the view distance. The server sends
     * the view distance; the value is kept for the plugin to read.
     */
    private volatile int sendViewDistance = -1;

    @Override
    public int getSendViewDistance() {
        int send = sendViewDistance;
        return send < 0 ? getViewDistance() : send;
    }

    @Override
    public void setSendViewDistance(int viewDistance) {
        if (viewDistance != -1) {
            checkDistance(viewDistance, "Send view");
        }
        sendViewDistance = viewDistance;
    }

    /** The world's simulation distance, the server's configured one before worlds 1.3. */
    @Override
    public int getSimulationDistance() {
        var s = Native.scratch();
        MemorySegment out = s.alloc(4);
        try {
            if (SsWorlds.simulation_distance(Native.plugin, Api.world(id), out) == SsCore.status.OK) {
                return out.get(JAVA_INT, 0);
            }
        } catch (UnsupportedOperationException e) {
            // An older server: the configured distance.
        }
        return Layer.server.getSimulationDistance();
    }

    @Override
    public void setSimulationDistance(int simulationDistance) {
        checkDistance(simulationDistance, "Simulation");
        Ctx.check(SsWorlds.set_simulation_distance(Native.plugin, Api.world(id), simulationDistance),
                "World.setSimulationDistance");
    }

    /** Paper's range of the distances. */
    private static void checkDistance(int distance, String what) {
        if (distance < SsWorlds.distance_limits.MIN || distance > SsWorlds.distance_limits.MAX) {
            throw new IllegalArgumentException(what + " distance " + distance + " is out of range of "
                    + SsWorlds.distance_limits.MIN + " to " + SsWorlds.distance_limits.MAX);
        }
    }

    // ----- Blocks by position

    @Override
    public org.bukkit.Material getType(int x, int y, int z) {
        return getBlockAt(x, y, z).getType();
    }

    @Override
    public org.bukkit.block.data.BlockData getBlockData(int x, int y, int z) {
        return getBlockAt(x, y, z).getBlockData();
    }

    @Override
    public org.bukkit.block.BlockState getBlockState(int x, int y, int z) {
        return getBlockAt(x, y, z).getState();
    }

    /**
     * The Y of the highest block that blocks motion or holds a fluid (the {@code MOTION_BLOCKING}
     * height map), the world's lowest Y minus one in an empty or unloaded column.
     */
    @Override
    public int getHighestBlockYAt(int x, int z) {
        for (int y = getMaxHeight() - 1; y >= getMinHeight(); y--) {
            int state = NativeAccess.state(this, x, y, z);
            if (state < 0) {
                break;
            }
            org.bukkit.Material type = Materials.of(state);
            if (type.isSolid() || type == org.bukkit.Material.WATER || type == org.bukkit.Material.LAVA
                    || type == org.bukkit.Material.BUBBLE_COLUMN) {
                return y;
            }
            String name = NativeAccess.stateName(state);
            if (name != null && name.contains("waterlogged=true")) {
                return y;
            }
        }
        return getMinHeight() - 1;
    }

    @Override
    public int getHighestBlockYAt(Location location) {
        return getHighestBlockYAt(location.getBlockX(), location.getBlockZ());
    }

    // ----- Weather and game rules

    /** The server's weather record (the same for every world, as in Vanilla). */
    private MemorySegment weather() {
        var s = Native.scratch();
        long size = NativeProps.hasWeatherFlags() ? SsWorlds.WeatherInfo.SIZE : SsWorlds.WeatherInfo.raining;
        MemorySegment out = s.alloc(size);
        out.set(JAVA_INT, SsWorlds.WeatherInfo.size, (int) size);
        Ctx.check(SsWorlds.weather(Native.plugin, Api.world(id), out), "World weather");
        return out;
    }

    @Override
    public boolean hasStorm() {
        if (NativeProps.hasWeatherFlags()) {
            return weather().get(JAVA_INT, SsWorlds.WeatherInfo.raining) != 0;
        }
        return weather().get(JAVA_INT, SsWorlds.WeatherInfo.weather) != SsWorlds.weather.CLEAR;
    }

    /** The thunder flag, as on Paper also while it does not rain (worlds 1.12). */
    @Override
    public boolean isThundering() {
        if (NativeProps.hasWeatherFlags()) {
            return weather().get(JAVA_INT, SsWorlds.WeatherInfo.thundering) != 0;
        }
        return weather().get(JAVA_INT, SsWorlds.WeatherInfo.weather) == SsWorlds.weather.THUNDER;
    }

    /** {@code world_prop.RAINING} and {@code THUNDERING} of worlds 1.12. */
    private static final int RAINING = 8;
    private static final int THUNDERING = 9;

    @Override
    public boolean isClearWeather() {
        return !hasStorm() && !isThundering();
    }

    @Override
    public int getWeatherDuration() {
        return weather().get(JAVA_INT, SsWorlds.WeatherInfo.rain_time);
    }

    @Override
    public int getThunderDuration() {
        return weather().get(JAVA_INT, SsWorlds.WeatherInfo.thunder_time);
    }

    @Override
    public int getClearWeatherDuration() {
        return weather().get(JAVA_INT, SsWorlds.WeatherInfo.clear_time);
    }

    @Override
    public void setClearWeatherDuration(int duration) {
        Ctx.check(setWeather(SsWorlds.weather.CLEAR, Math.max(duration, 0)),
                "World.setClearWeatherDuration");
    }

    @Override
    public void setStorm(boolean storm) {
        boolean thunder = isThundering();
        if (storm != hasStorm() && Events.listens(org.bukkit.event.weather.WeatherChangeEvent.class)
                && !new org.bukkit.event.weather.WeatherChangeEvent(this, storm,
                        org.bukkit.event.weather.WeatherChangeEvent.Cause.PLUGIN).callEvent()) {
            return;
        }
        if (NativeProps.hasWeatherFlags()) {
            // As Paper: the thunder flag stays, the rain and clear durations start at 0.
            NativeProps.setWorld(this, RAINING, () -> NativeProps.flag(storm), "World.setStorm");
            return;
        }
        // The host knows clear, rain and thunder (thunder rains): rain keeps a thunderstorm. As
        // Paper, the durations start at 0 (Vanilla's weather cycle picks new ones).
        Ctx.check(setWeather(!storm ? SsWorlds.weather.CLEAR : thunder ? SsWorlds.weather.THUNDER : SsWorlds.weather.RAIN, 0),
                "World.setStorm");
    }

    /** Thunder off leaves the rain, as on Paper; thunder on rains (the host's thunder is a thunderstorm). */
    @Override
    public void setThundering(boolean thundering) {
        if (thundering != isThundering() && Events.listens(org.bukkit.event.weather.ThunderChangeEvent.class)
                && !new org.bukkit.event.weather.ThunderChangeEvent(this, thundering,
                        org.bukkit.event.weather.ThunderChangeEvent.Cause.PLUGIN).callEvent()) {
            return;
        }
        if (NativeProps.hasWeatherFlags()) {
            // As Paper: the rain flag stays, the thunder and clear durations start at 0.
            NativeProps.setWorld(this, THUNDERING, () -> NativeProps.flag(thundering), "World.setThundering");
            return;
        }
        Ctx.check(setWeather(thundering ? SsWorlds.weather.THUNDER : hasStorm() ? SsWorlds.weather.RAIN
                : SsWorlds.weather.CLEAR, 0), "World.setThundering");
    }

    private int setWeather(int weather, int duration) {
        Native.scratch();
        return SsWorlds.set_weather(Native.plugin, Api.world(id), weather, duration);
    }

    private static String ruleName(org.bukkit.GameRule<?> rule) {
        return rule.getKey().getKey();
    }

    /** The rule's value as text, null when the world has no such rule. */
    String ruleText(String name) {
        var s = Native.scratch();
        MemorySegment world = Api.world(id);
        MemorySegment rule = s.str(name);
        return Native.readString(buf -> SsWorlds.game_rule(Native.plugin, world, rule, buf));
    }

    @Override
    @SuppressWarnings("unchecked")
    public <T> T getGameRuleValue(org.bukkit.GameRule<T> rule) {
        if (rule instanceof LegacyGameRule<?, T> legacy) {
            return (T) legacy.toLegacy(getGameRuleValue(legacy.modern));
        }
        String text = ruleText(ruleName(rule));
        if (text == null) {
            return null;
        }
        text = text.strip();
        return (T) (text.equals("true") || text.equals("false") ? (Object) Boolean.valueOf(text) : (Object) Integer.valueOf(text));
    }

    @Override
    @SuppressWarnings("deprecation")
    public String getGameRuleValue(String rule) {
        if (rule == null) {
            return null;
        }
        String text = ruleText(rule);
        if (text == null) {
            // as Paper: a name that is no game rule is an error, not a missing value
            throw new IllegalArgumentException("Unknown game rule: " + rule);
        }
        return text;
    }

    @Override
    public <T> boolean setGameRule(org.bukkit.GameRule<T> rule, T value) {
        if (rule instanceof LegacyGameRule<?, T> legacy) {
            return setGameRuleValue(ruleName(legacy.modern), String.valueOf(legacy.toModern(value)));
        }
        return setRule(rule, ruleName(rule), String.valueOf(value));
    }

    /** As Paper: {@code WorldGameRuleChangeEvent} (no sender) before the rule changes, with its value. */
    private boolean setRule(org.bukkit.GameRule<?> rule, String name, String value) {
        String text = ApiEvents.gameRule(this, rule, value);
        if (text == null) {
            return false;
        }
        var s = Native.scratch();
        return SsWorlds.set_game_rule(Native.plugin, Api.world(id), s.str(name), s.str(text)) == SsCore.status.OK;
    }

    @Override
    @SuppressWarnings("deprecation")
    public boolean setGameRuleValue(String rule, String value) {
        if (rule == null || value == null) {
            return false;
        }
        org.bukkit.NamespacedKey key = org.bukkit.NamespacedKey.fromString(rule);
        return setRule(key == null ? null : org.bukkit.Registry.GAME_RULE.get(key), rule, value);
    }

    @Override
    @SuppressWarnings("deprecation")
    public boolean isGameRule(String rule) {
        return rule != null && ruleText(rule) != null;
    }

    // ----- Effects in the world

    @Override
    public org.bukkit.entity.LightningStrike strikeLightning(Location loc) {
        return strike(loc, 0, "World.strikeLightning");
    }

    /** A bolt that only flashes and sounds: no fire, no damage ({@code LightningBolt.setVisualOnly}). */
    @Override
    public org.bukkit.entity.LightningStrike strikeLightningEffect(Location loc) {
        return strike(loc, SsWorlds.lightning_flag.VISUAL_ONLY, "World.strikeLightningEffect");
    }

    /** A bolt a plugin strikes (the strike event's cause is {@code CUSTOM}, as in Paper). */
    private org.bukkit.entity.LightningStrike strike(Location loc, int flags, String what) {
        var s = Native.scratch();
        MemorySegment out = s.alloc(SsCore.Uuid.SIZE);
        Ctx.check(SsWorlds.strike_lightning(Ctx.current(), Api.world(id), s.vec3(loc.getX(), loc.getY(), loc.getZ()),
                flags, out), what);
        return (org.bukkit.entity.LightningStrike) VEntity.create(this, Native.uuid(out),
                org.bukkit.entity.EntityType.LIGHTNING_BOLT);
    }

    // ----- Spawning. The host adds an entity at once: a plugin's function runs on the entity
    // just after it entered the world, not before as on Paper.

    /** Spawns an entity of a type as {@code /summon} does, turned as the location. */
    private Entity spawnType(Location loc, org.bukkit.entity.EntityType type) {
        return spawnType(loc, type, "");
    }

    /** Spawns an entity as {@code /summon} does, with its data as SNBT (empty for none). */
    Entity spawnType(Location loc, org.bukkit.entity.EntityType type, String nbt) {
        return spawnType(loc, type, nbt, true);
    }

    /**
     * {@link #spawnType(Location, org.bukkit.entity.EntityType, String)}; {@code launch} false
     * when the caller fires a projectile's {@code ProjectileLaunchEvent} itself.
     */
    Entity spawnType(Location loc, org.bukkit.entity.EntityType type, String nbt, boolean launch) {
        if (type == null || !type.isSpawnable() || type == org.bukkit.entity.EntityType.PLAYER) {
            throw new IllegalArgumentException("Cannot spawn an entity of type " + type);
        }
        int kind = Api.key(type.getKey().toString());
        WorldEvents.spawnStarts();
        Boolean outer = WorldEvents.PLUGIN_SPAWN.get();
        WorldEvents.PLUGIN_SPAWN.set(launch);
        Spawned spawned;
        try {
            spawned = spawnNative(loc, kind, nbt);
        } finally {
            if (outer == null) {
                WorldEvents.PLUGIN_SPAWN.remove();
            } else {
                WorldEvents.PLUGIN_SPAWN.set(outer);
            }
        }
        if (spawned.status != SsCore.status.OK && WorldEvents.spawnCancelled()) {
            // Paper: a spawn a listener cancelled still returns the entity, never added (isValid false).
            return VWorldGaps.Unspawned.create(this, type, loc, nbt.isEmpty() ? java.util.Map.of() : Snbt.compound(nbt));
        }
        if (spawned.status == SsCore.status.WRONG_OWNER && Ctx.current().address() != 0) {
            // An event fired while the world ticks, which only reads it: the entity comes in the
            // world's next tick, with its UUID chosen now so that the plugin gets it at once.
            UUID uuid = UUID.randomUUID();
            String withId = withUuid(nbt, uuid);
            Layer.server.scheduler.onWorld(id, () -> Ctx.check(spawnNative(loc, kind, withId).status, "World.spawn " + type.getKey()));
            return VEntity.pending(this, uuid, type, loc);
        }
        Ctx.check(spawned.status, "World.spawn " + type.getKey());
        return VEntity.create(this, spawned.uuid, type);
    }

    /** A spawn's status and, when it succeeded, the entity's UUID. */
    private record Spawned(int status, UUID uuid) {}

    /** Spawns an entity of a kind with its data as SNBT. */
    private Spawned spawnNative(Location loc, int kind, String nbt) {
        var s = Native.scratch();
        MemorySegment spec = s.alloc(SsEntities.SpawnSpec.SIZE);
        spec.set(JAVA_INT, SsEntities.SpawnSpec.size, (int) SsEntities.SpawnSpec.SIZE);
        spec.set(JAVA_INT, SsEntities.SpawnSpec.kind, kind);
        spec.set(JAVA_DOUBLE, SsEntities.SpawnSpec.pos + SsCore.Vec3.x, loc.getX());
        spec.set(JAVA_DOUBLE, SsEntities.SpawnSpec.pos + SsCore.Vec3.y, loc.getY());
        spec.set(JAVA_DOUBLE, SsEntities.SpawnSpec.pos + SsCore.Vec3.z, loc.getZ());
        spec.set(JAVA_FLOAT, SsEntities.SpawnSpec.yaw, loc.getYaw());
        spec.set(JAVA_FLOAT, SsEntities.SpawnSpec.pitch, loc.getPitch());
        MemorySegment.copy(s.str(nbt), 0, spec, SsEntities.SpawnSpec.nbt, SsCore.Str.SIZE);
        MemorySegment out = s.alloc(SsCore.Uuid.SIZE);
        int status = SsEntities.spawn(Ctx.current(), Api.world(id), spec, out);
        return new Spawned(status, status == SsCore.status.OK ? Native.uuid(out) : null);
    }

    /** Entity data as SNBT with its {@code UUID} set (as {@code /summon} takes it). */
    static String withUuid(String nbt, UUID uuid) {
        long m = uuid.getMostSignificantBits();
        long l = uuid.getLeastSignificantBits();
        String id = "UUID:[I;" + (int) (m >> 32) + "," + (int) m + "," + (int) (l >> 32) + "," + (int) l + "]";
        String body = nbt == null ? "" : nbt.strip();
        if (body.isEmpty() || body.equals("{}")) {
            return "{" + id + "}";
        }
        return "{" + id + "," + body.substring(1);
    }

    static org.bukkit.entity.EntityType typeOf(Class<?> clazz) {
        org.bukkit.entity.EntityType fallback = null;
        for (org.bukkit.entity.EntityType t : org.bukkit.entity.EntityType.values()) {
            Class<?> c = t.getEntityClass();
            if (c == clazz) {
                return t;
            }
            if (fallback == null && c != null && t.isSpawnable() && clazz.isAssignableFrom(c)
                    && clazz != Entity.class && clazz != org.bukkit.entity.LivingEntity.class) {
                fallback = t;
            }
        }
        return fallback;
    }

    private <T extends Entity> T spawnClass(Location loc, Class<T> clazz, java.util.function.Consumer<? super T> function) {
        if (loc == null || clazz == null) {
            throw new IllegalArgumentException("Location and entity class cannot be null");
        }
        org.bukkit.entity.EntityType type = typeOf(clazz);
        if (type == null) {
            throw new IllegalArgumentException("Cannot spawn an entity for " + clazz.getName());
        }
        T entity = clazz.cast(spawnType(loc, type));
        if (function != null) {
            function.accept(entity);
        }
        return entity;
    }

    @Override
    public Entity spawnEntity(Location loc, org.bukkit.entity.EntityType type, boolean randomizeData) {
        return spawnType(loc, type);
    }

    @Override
    public <T extends Entity> T spawn(Location location, Class<T> clazz, java.util.function.Consumer<? super T> function,
            org.bukkit.event.entity.CreatureSpawnEvent.SpawnReason reason) {
        return spawnClass(location, clazz, function);
    }

    @Override
    public <T extends Entity> T spawn(Location location, Class<T> clazz, boolean randomizeData,
            java.util.function.Consumer<? super T> function) {
        return spawnClass(location, clazz, function);
    }

    @Override
    public <T extends org.bukkit.entity.LivingEntity> T spawn(Location location, Class<T> clazz,
            org.bukkit.event.entity.CreatureSpawnEvent.SpawnReason reason, boolean randomizeData,
            java.util.function.Consumer<? super T> function) {
        return spawnClass(location, clazz, function);
    }

    private boolean explode(double x, double y, double z, float power, boolean fire, boolean breakBlocks, Entity source) {
        var s = Native.scratch();
        MemorySegment spec = s.alloc(SsWorlds.ExplosionSpec.SIZE);
        spec.set(JAVA_INT, SsWorlds.ExplosionSpec.size, (int) SsWorlds.ExplosionSpec.SIZE);
        spec.set(JAVA_DOUBLE, SsWorlds.ExplosionSpec.center + SsCore.Vec3.x, x);
        spec.set(JAVA_DOUBLE, SsWorlds.ExplosionSpec.center + SsCore.Vec3.y, y);
        spec.set(JAVA_DOUBLE, SsWorlds.ExplosionSpec.center + SsCore.Vec3.z, z);
        spec.set(JAVA_FLOAT, SsWorlds.ExplosionSpec.radius, power);
        spec.set(JAVA_INT, SsWorlds.ExplosionSpec.flags,
                (breakBlocks ? SsWorlds.explode_flag.BREAK_BLOCKS : 0) | (fire ? SsWorlds.explode_flag.FIRE : 0));
        MemorySegment.copy(s.uuid(source == null ? new UUID(0, 0) : source.getUniqueId()), 0, spec,
                SsWorlds.ExplosionSpec.source, SsCore.Uuid.SIZE);
        return SsWorlds.explode(Ctx.current(), Api.world(id), spec) == SsCore.status.OK;
    }

    @Override
    public boolean createExplosion(double x, double y, double z, float power, boolean setFire, boolean breakBlocks,
            Entity source) {
        return explode(x, y, z, power, setFire, breakBlocks, source);
    }

    @Override
    public boolean createExplosion(Location loc, float power, boolean setFire, boolean breakBlocks, Entity source) {
        return explode(loc.getX(), loc.getY(), loc.getZ(), power, setFire, breakBlocks, source);
    }

    @Override
    public boolean createExplosion(Entity source, Location loc, float power, boolean setFire, boolean breakBlocks,
            boolean excludeSourceFromDamage) {
        return explode(loc.getX(), loc.getY(), loc.getZ(), power, setFire, breakBlocks, source);
    }

    /**
     * A ray through the blocks: their collision shapes, with {@code ignorePassableBlocks} off
     * their outline shapes (also blocks without collision, such as grass); with {@code ALWAYS}
     * also fluids, with {@code SOURCE_ONLY} fluid sources. Blocks {@code canCollide} refuses
     * are passed through.
     */
    @Override
    public org.bukkit.util.RayTraceResult rayTraceBlocks(io.papermc.paper.math.Position start, org.bukkit.util.Vector direction,
            double maxDistance, org.bukkit.FluidCollisionMode fluidCollisionMode, boolean ignorePassableBlocks,
            java.util.function.Predicate<? super Block> canCollide) {
        if (direction.lengthSquared() <= 0) {
            throw new IllegalArgumentException("Direction's magnitude (" + direction.length() + ") need to be greater than 0");
        }
        if (maxDistance <= 0) {
            return null;
        }
        org.bukkit.util.Vector dir = direction.clone().normalize();
        int flags = SsWorlds.raytrace_flag.BLOCKS | (ignorePassableBlocks ? 0 : SsWorlds.raytrace_flag.OUTLINE);
        if (fluidCollisionMode == org.bukkit.FluidCollisionMode.ALWAYS) {
            flags |= SsWorlds.raytrace_flag.FLUIDS;
        } else if (fluidCollisionMode == org.bukkit.FluidCollisionMode.SOURCE_ONLY) {
            flags |= SsWorlds.raytrace_flag.FLUIDS | SsWorlds.raytrace_flag.SOURCE_FLUIDS;
        }
        double x = start.x();
        double y = start.y();
        double z = start.z();
        double left = maxDistance;
        // Each refused block is left at its far side and the ray goes on from there.
        for (int i = 0; i < 4096 && left > 0; i++) {
            // The server traces at most RAY_SEGMENT blocks at once; a longer ray goes on in pieces
            // while it stays in loaded chunks (as Paper's, which misses where they end).
            double length = Math.min(left, RAY_SEGMENT);
            org.bukkit.util.RayTraceResult hit = rayTraceOnce(x, y, z, dir, length, flags);
            if (hit == null && left > length) {
                x += dir.getX() * length;
                y += dir.getY() * length;
                z += dir.getZ() * length;
                left -= length;
                if (!isChunkLoaded((int) Math.floor(x) >> 4, (int) Math.floor(z) >> 4)) {
                    return null;
                }
                continue;
            }
            if (hit == null || canCollide == null || canCollide.test(hit.getHitBlock())) {
                return hit;
            }
            Block b = hit.getHitBlock();
            double exit = cellExit(x, y, z, dir, b.getX(), b.getY(), b.getZ());
            double step = (exit == Double.MAX_VALUE ? 1.0e-3 : exit) + 1.0e-7;
            x += dir.getX() * step;
            y += dir.getY() * step;
            z += dir.getZ() * step;
            left -= step;
        }
        return null;
    }

    /** The longest ray the server traces in one call. */
    private static final double RAY_SEGMENT = 1024.0;

    /** How far along {@code dir} (normalized) from the point the ray leaves the block cell at {@code bx, by, bz}. */
    static double cellExit(double x, double y, double z, org.bukkit.util.Vector dir, int bx, int by, int bz) {
        double t = Double.MAX_VALUE;
        t = Math.min(t, axisExit(x, dir.getX(), bx));
        t = Math.min(t, axisExit(y, dir.getY(), by));
        t = Math.min(t, axisExit(z, dir.getZ(), bz));
        return t;
    }

    private static double axisExit(double p, double d, int b) {
        double t = d > 0 ? (b + 1 - p) / d : d < 0 ? (b - p) / d : Double.MAX_VALUE;
        // A hit outside its cell (a fence's top) may be past the plane already.
        return t > 0 ? t : Double.MAX_VALUE;
    }

    /** One ray of the host from a point along a normalized direction. */
    private org.bukkit.util.RayTraceResult rayTraceOnce(double x, double y, double z, org.bukkit.util.Vector dir, double length,
            int flags) {
        if (Ctx.asyncTask()) {
            return Layer.server.scheduler.onWorldAndWait(id, () -> rayTraceOnce(x, y, z, dir, length, flags));
        }
        var s = Native.scratch();
        MemorySegment ray = s.alloc(SsWorlds.RaySpec.SIZE);
        ray.fill((byte) 0);
        ray.set(JAVA_INT, SsWorlds.RaySpec.size, (int) SsWorlds.RaySpec.SIZE);
        ray.set(JAVA_DOUBLE, SsWorlds.RaySpec.from + SsCore.Vec3.x, x);
        ray.set(JAVA_DOUBLE, SsWorlds.RaySpec.from + SsCore.Vec3.y, y);
        ray.set(JAVA_DOUBLE, SsWorlds.RaySpec.from + SsCore.Vec3.z, z);
        ray.set(JAVA_DOUBLE, SsWorlds.RaySpec.to + SsCore.Vec3.x, x + dir.getX() * length);
        ray.set(JAVA_DOUBLE, SsWorlds.RaySpec.to + SsCore.Vec3.y, y + dir.getY() * length);
        ray.set(JAVA_DOUBLE, SsWorlds.RaySpec.to + SsCore.Vec3.z, z + dir.getZ() * length);
        ray.set(JAVA_INT, SsWorlds.RaySpec.flags, flags);
        MemorySegment hit = s.alloc(SsWorlds.RayHit.SIZE);
        hit.set(JAVA_INT, SsWorlds.RayHit.size, (int) SsWorlds.RayHit.SIZE);
        Ctx.check(SsWorlds.raytrace(Ctx.current(), Api.world(id), ray, hit), "World.rayTraceBlocks");
        if (hit.get(JAVA_INT, SsWorlds.RayHit.kind) != SsWorlds.ray_hit.BLOCK) {
            return null;
        }
        org.bukkit.util.Vector point = new org.bukkit.util.Vector(hit.get(JAVA_DOUBLE, SsWorlds.RayHit.pos + SsCore.Vec3.x),
                hit.get(JAVA_DOUBLE, SsWorlds.RayHit.pos + SsCore.Vec3.y), hit.get(JAVA_DOUBLE, SsWorlds.RayHit.pos + SsCore.Vec3.z));
        Block block = getBlockAt(hit.get(JAVA_INT, SsWorlds.RayHit.block + SsCore.BlockPos.x),
                hit.get(JAVA_INT, SsWorlds.RayHit.block + SsCore.BlockPos.y), hit.get(JAVA_INT, SsWorlds.RayHit.block + SsCore.BlockPos.z));
        org.bukkit.block.BlockFace face = switch (hit.get(JAVA_INT, SsWorlds.RayHit.face)) {
            case 0 -> org.bukkit.block.BlockFace.DOWN;
            case 1 -> org.bukkit.block.BlockFace.UP;
            case 2 -> org.bukkit.block.BlockFace.NORTH;
            case 3 -> org.bukkit.block.BlockFace.SOUTH;
            case 4 -> org.bukkit.block.BlockFace.WEST;
            default -> org.bukkit.block.BlockFace.EAST;
        };
        return new org.bukkit.util.RayTraceResult(point, block, face);
    }

    /** A sound at a place for the players of this world in its range (Vanilla's: 16 blocks, more when louder). */
    private void sound(String key, int source, double x, double y, double z, float volume, float pitch, long seed) {
        double range = volume > 1 ? 16.0 * volume : 16.0;
        for (VPlayer p : Layer.server.joinOrder) {
            if (p.worldId() != id) {
                continue;
            }
            Location at = p.getLocation();
            double dx = at.getX() - x;
            double dy = at.getY() - y;
            double dz = at.getZ() - z;
            if (dx * dx + dy * dy + dz * dz < range * range) {
                p.sound(key, source, x, y, z, volume, pitch, seed);
            }
        }
    }

    @Override
    public void playSound(Location location, org.bukkit.Sound sound, org.bukkit.SoundCategory category, float volume,
            float pitch, long seed) {
        if (location != null && sound != null) {
            sound(VPlayer.soundKey(sound), VPlayer.source(category), location.getX(), location.getY(), location.getZ(),
                    volume, pitch, seed);
        }
    }

    @Override
    public void playSound(Location location, org.bukkit.Sound sound, org.bukkit.SoundCategory category, float volume,
            float pitch) {
        playSound(location, sound, category, volume, pitch, java.util.concurrent.ThreadLocalRandom.current().nextLong());
    }

    @Override
    public void playSound(Location location, String sound, org.bukkit.SoundCategory category, float volume, float pitch,
            long seed) {
        if (location != null && sound != null) {
            sound(IdentifierException.check(sound), VPlayer.source(category), location.getX(), location.getY(),
                    location.getZ(), volume, pitch, seed);
        }
    }

    @Override
    public void playSound(Location location, String sound, org.bukkit.SoundCategory category, float volume, float pitch) {
        playSound(location, sound, category, volume, pitch, java.util.concurrent.ThreadLocalRandom.current().nextLong());
    }

    @Override
    public void playSound(Entity entity, org.bukkit.Sound sound, org.bukkit.SoundCategory category, float volume, float pitch,
            long seed) {
        playSound(entity.getLocation(), sound, category, volume, pitch, seed);
    }

    @Override
    public void playSound(Entity entity, org.bukkit.Sound sound, org.bukkit.SoundCategory category, float volume, float pitch) {
        playSound(entity.getLocation(), sound, category, volume, pitch);
    }

    @Override
    public void playSound(Entity entity, String sound, org.bukkit.SoundCategory category, float volume, float pitch,
            long seed) {
        playSound(entity.getLocation(), sound, category, volume, pitch, seed);
    }

    @Override
    public void playSound(Entity entity, String sound, org.bukkit.SoundCategory category, float volume, float pitch) {
        playSound(entity.getLocation(), sound, category, volume, pitch);
    }

    // ----- Metadata (Metadatable), kept for the server's lifetime

    private final java.util.Map<String, List<org.bukkit.metadata.MetadataValue>> metadata =
            new java.util.concurrent.ConcurrentHashMap<>();

    @Override
    public void setMetadata(String key, org.bukkit.metadata.MetadataValue value) {
        if (value == null) {
            throw new IllegalArgumentException("Value cannot be null");
        }
        key = String.valueOf(key);
        var owner = value.getOwningPlugin();
        if (owner == null) {
            throw new IllegalArgumentException("Plugin cannot be null");
        }
        var values = metadata.computeIfAbsent(key, k -> new java.util.concurrent.CopyOnWriteArrayList<>());
        values.removeIf(v -> v.getOwningPlugin() == owner);
        values.add(value);
    }

    @Override
    public List<org.bukkit.metadata.MetadataValue> getMetadata(String key) {
        var values = metadata.get(String.valueOf(key));
        return values == null ? List.of() : List.copyOf(values);
    }

    @Override
    public boolean hasMetadata(String key) {
        var values = metadata.get(String.valueOf(key));
        return values != null && !values.isEmpty();
    }

    @Override
    public void removeMetadata(String key, org.bukkit.plugin.Plugin owner) {
        if (owner == null) {
            throw new IllegalArgumentException("Plugin cannot be null");
        }
        var values = metadata.get(String.valueOf(key));
        if (values != null) {
            values.removeIf(v -> v.getOwningPlugin() == owner);
        }
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof VWorld w && w.id == id;
    }

    @Override
    public int hashCode() {
        return id;
    }

    @Override
    public String toString() {
        return "SoulshaleWorld{name=" + name + "}";
    }

    static int idOf(World w) {
        return ((VWorld) w).id;
    }

    // ----- Particles and level events

    @Override
    public <T> void spawnParticle(org.bukkit.Particle particle, List<Player> receivers, Player source, double x, double y, double z,
            int count, double offsetX, double offsetY, double offsetZ, double extra, double extraY, double extraZ, T data,
            boolean force, org.bukkit.Particle.RandomizationType randomization) {
        VParticles.checkRandomization(randomization);
        VParticles.spawn(this, particle, receivers, source, x, y, z, count, offsetX, offsetY, offsetZ, extra, data, force);
    }

    @Override
    public void playEffect(Location location, org.bukkit.Effect effect, int data, int radius) {
        VParticles.effectRaw(this, location, effect, data, radius);
    }

    @Override
    public <T> void playEffect(Location location, org.bukkit.Effect effect, T data, int radius) {
        VParticles.effect(this, location, effect, data, radius);
    }

    // ----- Items, falling blocks and arrows

    /** An item entity as Vanilla drops one: a little upward motion and the drop's pickup delay. */
    private org.bukkit.entity.Item drop(Location at, org.bukkit.inventory.ItemStack item,
            java.util.function.Consumer<? super org.bukkit.entity.Item> function) {
        if (item == null || item.isEmpty()) {
            throw new IllegalArgumentException("Cannot drop an empty item");
        }
        java.util.Random random = java.util.concurrent.ThreadLocalRandom.current();
        Map<String, Object> nbt = new java.util.LinkedHashMap<>();
        nbt.put("Item", VTileState.itemNbt(item));
        nbt.put("PickupDelay", (short) 10);
        nbt.put("Motion", List.of(random.nextDouble() * 0.2 - 0.1, 0.2, random.nextDouble() * 0.2 - 0.1));
        // Vanilla's item entity starts with a random yaw, whatever the location's
        Location turned = at.clone();
        turned.setYaw(random.nextFloat() * 360);
        org.bukkit.entity.Item entity = (org.bukkit.entity.Item) spawnType(turned, org.bukkit.entity.EntityType.ITEM, Snbt.write(nbt));
        if (function != null) {
            function.accept(entity);
        }
        return entity;
    }

    @Override
    public org.bukkit.entity.Item dropItem(Location location, org.bukkit.inventory.ItemStack item,
            java.util.function.Consumer<? super org.bukkit.entity.Item> function) {
        return drop(location, item, function);
    }

    /** Drops an item at a random place within the block of {@code location}. */
    @Override
    public org.bukkit.entity.Item dropItemNaturally(Location location, org.bukkit.inventory.ItemStack item,
            java.util.function.Consumer<? super org.bukkit.entity.Item> function) {
        java.util.Random random = java.util.concurrent.ThreadLocalRandom.current();
        Location at = location.clone().add(random.nextDouble() * 0.5 - 0.25, random.nextDouble() * 0.5 - 0.25,
                random.nextDouble() * 0.5 - 0.25);
        return drop(at, item, function);
    }

    @Override
    public org.bukkit.entity.FallingBlock spawnFallingBlock(Location location, org.bukkit.block.data.BlockData data) {
        if (location == null || data == null) {
            throw new IllegalArgumentException("Location and block data cannot be null");
        }
        Map<String, Object> nbt = new java.util.LinkedHashMap<>();
        nbt.put("BlockState", VEntityKinds.blockDataNbt(data));
        nbt.put("Time", 1);
        return (org.bukkit.entity.FallingBlock) spawnType(location, org.bukkit.entity.EntityType.FALLING_BLOCK, Snbt.write(nbt));
    }

    @Override
    @SuppressWarnings("deprecation")
    public org.bukkit.entity.FallingBlock spawnFallingBlock(Location location, org.bukkit.material.MaterialData data) {
        return spawnFallingBlock(location, data.getItemType(), data.getData());
    }

    @Override
    @SuppressWarnings("deprecation")
    public org.bukkit.entity.FallingBlock spawnFallingBlock(Location location, org.bukkit.Material material, byte data) {
        org.bukkit.block.data.BlockData block = material == null ? null : LegacyMaterials.blockData(material, data);
        if (block == null) {
            throw new IllegalArgumentException("Material must be a block, was " + material);
        }
        return spawnFallingBlock(location, block);
    }

    /** An arrow shot as Vanilla shoots projectiles: the direction with a random spread, times the speed. */
    @Override
    public <T extends org.bukkit.entity.AbstractArrow> T spawnArrow(Location location, org.bukkit.util.Vector direction, float speed,
            float spread, Class<T> clazz) {
        if (location == null || direction == null || clazz == null) {
            throw new IllegalArgumentException("Location, direction and arrow class cannot be null");
        }
        // as Paper: a spectral arrow or a trident when asked for one, otherwise a plain arrow
        Class<? extends org.bukkit.entity.AbstractArrow> kind = org.bukkit.entity.SpectralArrow.class.isAssignableFrom(clazz)
                ? org.bukkit.entity.SpectralArrow.class
                : org.bukkit.entity.Trident.class.isAssignableFrom(clazz) ? org.bukkit.entity.Trident.class : org.bukkit.entity.Arrow.class;
        @SuppressWarnings("unchecked")
        T arrow = (T) spawn(location, kind);
        java.util.Random random = java.util.concurrent.ThreadLocalRandom.current();
        double deviation = 0.0172275 * spread;
        org.bukkit.util.Vector motion = direction.clone().normalize().add(new org.bukkit.util.Vector(
                deviation * (random.nextDouble() - random.nextDouble()), deviation * (random.nextDouble() - random.nextDouble()),
                deviation * (random.nextDouble() - random.nextDouble()))).multiply(speed);
        arrow.setVelocity(motion);
        double horizontal = Math.sqrt(motion.getX() * motion.getX() + motion.getZ() * motion.getZ());
        arrow.setRotation((float) Math.toDegrees(Math.atan2(motion.getX(), motion.getZ())),
                (float) Math.toDegrees(Math.atan2(motion.getY(), horizontal)));
        return arrow;
    }

    // ----- Ray traces

    /**
     * The nearest entity whose box (grown by {@code raySize}) the ray hits; entities the filter
     * leaves out and spectators are skipped.
     */
    @Override
    public org.bukkit.util.RayTraceResult rayTraceEntities(io.papermc.paper.math.Position start, org.bukkit.util.Vector direction,
            double maxDistance, double raySize, java.util.function.Predicate<? super Entity> filter) {
        if (maxDistance < 0 || direction.lengthSquared() == 0) {
            return null;
        }
        org.bukkit.util.Vector from = new org.bukkit.util.Vector(start.x(), start.y(), start.z());
        org.bukkit.util.Vector dir = direction.clone().normalize();
        org.bukkit.util.BoundingBox area = org.bukkit.util.BoundingBox.of(from, from.clone().add(dir.clone().multiply(maxDistance)))
                .expand(raySize);
        org.bukkit.util.RayTraceResult best = null;
        double bestDistance = Double.MAX_VALUE;
        for (Entity e : getNearbyEntities(area)) {
            if ((filter != null && !filter.test(e)) || (e instanceof Player p && p.getGameMode() == org.bukkit.GameMode.SPECTATOR)) {
                continue;
            }
            org.bukkit.util.RayTraceResult hit = e.getBoundingBox().expand(raySize).rayTrace(from, dir, maxDistance);
            if (hit != null) {
                double d = hit.getHitPosition().distanceSquared(from);
                if (d < bestDistance) {
                    bestDistance = d;
                    best = new org.bukkit.util.RayTraceResult(hit.getHitPosition(), e, hit.getHitBlockFace());
                }
            }
        }
        return best;
    }

    /** Blocks first, then the entities in front of the block that was hit. */
    @Override
    public org.bukkit.util.RayTraceResult rayTrace(io.papermc.paper.math.Position start, org.bukkit.util.Vector direction,
            double maxDistance, org.bukkit.FluidCollisionMode fluidCollisionMode, boolean ignorePassableBlocks, double raySize,
            java.util.function.Predicate<? super Entity> filter, java.util.function.Predicate<? super Block> canCollide) {
        org.bukkit.util.RayTraceResult blocks = rayTraceBlocks(start, direction, maxDistance, fluidCollisionMode,
                ignorePassableBlocks, canCollide);
        double entityDistance = maxDistance;
        org.bukkit.util.Vector from = new org.bukkit.util.Vector(start.x(), start.y(), start.z());
        if (blocks != null) {
            entityDistance = blocks.getHitPosition().distance(from);
        }
        org.bukkit.util.RayTraceResult entities = rayTraceEntities(start, direction, entityDistance, raySize, filter);
        return entities != null ? entities : blocks;
    }

    @Override
    public org.bukkit.util.RayTraceResult rayTrace(
            java.util.function.Consumer<io.papermc.paper.raytracing.PositionedRayTraceConfigurationBuilder> configure) {
        RayTraceConfig c = new RayTraceConfig();
        configure.accept(c);
        if (c.start == null || c.direction == null || c.maxDistance < 0) {
            throw new IllegalArgumentException("A ray trace needs a start, a direction and a maximum distance");
        }
        io.papermc.paper.math.Position start = io.papermc.paper.math.Position.fine(c.start);
        boolean blocks = c.targets.contains(io.papermc.paper.raytracing.RayTraceTarget.BLOCK);
        boolean entities = c.targets.contains(io.papermc.paper.raytracing.RayTraceTarget.ENTITY);
        if (blocks && entities) {
            return rayTrace(start, c.direction, c.maxDistance, c.fluid, c.ignorePassable, c.raySize, c.entityFilter, c.blockFilter);
        }
        if (blocks) {
            return rayTraceBlocks(start, c.direction, c.maxDistance, c.fluid, c.ignorePassable, c.blockFilter);
        }
        return entities ? rayTraceEntities(start, c.direction, c.maxDistance, c.raySize, c.entityFilter) : null;
    }

    /** Paper's ray trace settings. */
    private static final class RayTraceConfig implements io.papermc.paper.raytracing.PositionedRayTraceConfigurationBuilder {
        Location start;
        org.bukkit.util.Vector direction;
        double maxDistance = -1;
        org.bukkit.FluidCollisionMode fluid = org.bukkit.FluidCollisionMode.NEVER;
        boolean ignorePassable;
        double raySize;
        java.util.function.Predicate<? super Entity> entityFilter;
        java.util.function.Predicate<? super Block> blockFilter;
        java.util.Set<io.papermc.paper.raytracing.RayTraceTarget> targets = java.util.EnumSet.allOf(io.papermc.paper.raytracing.RayTraceTarget.class);

        @Override
        public RayTraceConfig start(Location l) {
            start = l.clone();
            return this;
        }

        @Override
        public RayTraceConfig direction(org.bukkit.util.Vector v) {
            direction = v.clone();
            return this;
        }

        @Override
        public RayTraceConfig maxDistance(double d) {
            maxDistance = d;
            return this;
        }

        @Override
        public RayTraceConfig fluidCollisionMode(org.bukkit.FluidCollisionMode m) {
            fluid = m;
            return this;
        }

        /** Vanilla's ray traces collide with collision shapes; another mode is not available. */
        @Override
        public RayTraceConfig blockCollisionMode(io.papermc.paper.raytracing.BlockCollisionMode m) {
            if (m != io.papermc.paper.raytracing.BlockCollisionMode.COLLIDER) {
                throw new UnsupportedOperationException("Soulshale: block collision mode " + m + " is not implemented yet");
            }
            return this;
        }

        @Override
        public RayTraceConfig ignorePassableBlocks(boolean b) {
            ignorePassable = b;
            return this;
        }

        @Override
        public RayTraceConfig raySize(double d) {
            raySize = d;
            return this;
        }

        @Override
        public RayTraceConfig entityFilter(java.util.function.Predicate<? super Entity> p) {
            entityFilter = p;
            return this;
        }

        @Override
        public RayTraceConfig blockFilter(java.util.function.Predicate<? super Block> p) {
            blockFilter = p;
            return this;
        }

        @Override
        public RayTraceConfig targets(io.papermc.paper.raytracing.RayTraceTarget first, io.papermc.paper.raytracing.RayTraceTarget... more) {
            targets = java.util.EnumSet.of(first, more);
            return this;
        }
    }

    // ----- The dimension type (its data pack entry)

    private volatile com.google.gson.JsonObject dimension;

    /** The border warning time a plugin set last in ticks (Paper keeps ticks, the server whole seconds); -1 for none. */
    volatile int borderWarningTicks = -1;
    /** The border as last read on the world's owner ({@code BorderInfo} bytes) and when (nanoTime), for other threads. */
    volatile byte[] borderLast;
    volatile long borderLastNanos;

    /** An entry of a data-driven registry as its JSON; empty when the server does not have it. */
    static com.google.gson.JsonObject registryEntry(String registry, String key) {
        var s = Native.scratch();
        String json = Native.readString(buf -> SsData.registry_entry(Native.plugin, s.str(registry), s.str(key), buf));
        if (json != null && com.google.gson.JsonParser.parseString(json) instanceof com.google.gson.JsonObject o) {
            return o;
        }
        return new com.google.gson.JsonObject();
    }

    /**
     * The world's dimension type: the one named like the world, else the one of its environment
     * (Vanilla's {@code overworld}, {@code the_nether}, {@code the_end}).
     */
    private com.google.gson.JsonObject dimension() {
        com.google.gson.JsonObject d = dimension;
        if (d == null) {
            d = registryEntry("minecraft:dimension_type", key);
            if (d.isEmpty()) {
                d = registryEntry("minecraft:dimension_type", switch (getEnvironment()) {
                    case NETHER -> "minecraft:the_nether";
                    case THE_END -> "minecraft:the_end";
                    default -> "minecraft:overworld";
                });
            }
            if (!d.isEmpty()) {
                // not before the server has its data packs (an early call answers the defaults)
                dimension = d;
            }
        }
        return d;
    }

    /** The clock of the dimension type ({@code default_clock}), null for none (the nether's). */
    @Override
    public io.papermc.paper.world.WorldClock getDefaultClock() {
        com.google.gson.JsonElement e = dimension().get("default_clock");
        org.bukkit.NamespacedKey k = e != null && e.isJsonPrimitive() ? org.bukkit.NamespacedKey.fromString(e.getAsString()) : null;
        if (k == null) {
            return null;
        }
        io.papermc.paper.world.WorldClock clock = io.papermc.paper.registry.RegistryAccess.registryAccess()
                .getRegistry(io.papermc.paper.registry.RegistryKey.WORLD_CLOCK).get(k);
        return clock != null ? clock : new io.papermc.paper.world.WorldClock() {
            @Override
            public org.bukkit.NamespacedKey getKey() {
                return k;
            }
        };
    }

    private boolean dimensionFlag(String field, boolean fallback) {
        com.google.gson.JsonElement e = dimension().get(field);
        return e != null && e.isJsonPrimitive() ? e.getAsBoolean() : fallback;
    }

    /** An environment attribute of the dimension type ({@code minecraft:gameplay/...}). */
    private com.google.gson.JsonElement attribute(String name) {
        return dimension().get("attributes") instanceof com.google.gson.JsonObject a ? a.get(name) : null;
    }

    private boolean attributeFlag(String name, boolean fallback) {
        com.google.gson.JsonElement e = attribute(name);
        return e != null && e.isJsonPrimitive() ? e.getAsBoolean() : fallback;
    }

    /** Piglins and hoglins turn into zombies here (the {@code piglins_zombify} attribute). */
    boolean piglinsZombify() {
        return attributeFlag("minecraft:gameplay/piglins_zombify", true);
    }

    @Override
    public boolean hasSkyLight() {
        return dimensionFlag("has_skylight", true);
    }

    @Override
    public boolean hasCeiling() {
        return dimensionFlag("has_ceiling", false);
    }

    @Override
    public boolean isFixedTime() {
        return dimensionFlag("has_fixed_time", false);
    }

    /** Water evaporates (the {@code water_evaporates} attribute). */
    @Override
    public boolean isUltraWarm() {
        return attributeFlag("minecraft:gameplay/water_evaporates", false);
    }

    /** Nether portals spawn zombified piglins (the {@code nether_portal_spawns_piglin} attribute). */
    @Override
    public boolean isNatural() {
        return attributeFlag("minecraft:gameplay/nether_portal_spawns_piglin", false);
    }

    /** Players can sleep in beds at some time (the {@code bed_rule} attribute). */
    @Override
    public boolean isBedWorks() {
        return !(attribute("minecraft:gameplay/bed_rule") instanceof com.google.gson.JsonObject rule
                && rule.get("can_sleep") != null && "never".equals(rule.get("can_sleep").getAsString()));
    }

    /** Piglins do not turn into zombified piglins (the {@code piglins_zombify} attribute). */
    @Override
    public boolean isPiglinSafe() {
        return !attributeFlag("minecraft:gameplay/piglins_zombify", true);
    }

    @Override
    public boolean isRespawnAnchorWorks() {
        return attributeFlag("minecraft:gameplay/respawn_anchor_works", false);
    }

    @Override
    public boolean hasRaids() {
        return attributeFlag("minecraft:gameplay/can_start_raid", true);
    }

    @Override
    public java.util.List<org.bukkit.Raid> getRaids() {
        return VRaid.list(this);
    }

    @Override
    public org.bukkit.Raid getRaid(int id) {
        return VRaid.byId(this, id);
    }

    @Override
    public org.bukkit.Raid locateNearestRaid(Location location, int radius) {
        return VRaid.nearest(this, location, radius);
    }

    /** The blocks fire burns on forever (the block tag the dimension type names). */
    @Override
    public java.util.Set<org.bukkit.Material> getInfiniburn() {
        com.google.gson.JsonElement e = dimension().get("infiniburn");
        java.util.Set<org.bukkit.Material> out = java.util.EnumSet.noneOf(org.bukkit.Material.class);
        if (e != null && e.isJsonPrimitive()) {
            for (String id : dev.soulshale.bukkit.registry.VTag.members("minecraft:block", e.getAsString().replace("#", ""))) {
                org.bukkit.Material m = org.bukkit.Material.matchMaterial(id);
                if (m != null) {
                    out.add(m);
                }
            }
        }
        return out;
    }

    /** The base temperature of the biome at a position (its data pack entry), without height effects. */
    @Override
    public double getTemperature(int x, int y, int z) {
        com.google.gson.JsonElement e = registryEntry("minecraft:worldgen/biome", getBiome(x, y, z).getKey().toString()).get("temperature");
        return e != null && e.isJsonPrimitive() ? e.getAsDouble() : 0;
    }

    /** The downfall of the biome at a position (its data pack entry). */
    @Override
    public double getHumidity(int x, int y, int z) {
        com.google.gson.JsonElement e = registryEntry("minecraft:worldgen/biome", getBiome(x, y, z).getKey().toString()).get("downfall");
        return e != null && e.isJsonPrimitive() ? e.getAsDouble() : 0;
    }
}

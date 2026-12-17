// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.JAVA_DOUBLE;
import static java.lang.foreign.ValueLayout.JAVA_FLOAT;
import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;

import java.lang.foreign.MemorySegment;
import java.lang.invoke.MethodHandle;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.openbukkit.abi.*;
import org.openbukkit.jvm.Native;

/** A Soulshale world (dimension) as a Bukkit {@link World}: a wrapper bound to one loaded generation. */
public abstract class VWorld extends VWorldActions implements VWorldMore {
    static final MethodHandle NEW = Impl.constructor(VWorld.class, long.class, String.class, String.class);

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

    /** The world {@code handle} of the dimension {@code key}, named {@code name} ({@link #defaultName}, or its creator's). */
    protected VWorld(long handle, String key, String name) {
        super(handle, key);
        this.name = name;
        this.uid = UUID.nameUUIDFromBytes(key.getBytes(StandardCharsets.UTF_8));
    }

    /**
     * Paper's name of a world no {@code WorldCreator} of this run named: the default world's
     * dimensions are named after level-name ({@code <level>}, {@code <level>_nether},
     * {@code <level>_the_end}, {@code <level>_<namespace>_<path>} for a data pack's); an extra
     * world ({@code extra}) has the name {@code WorldCreator} gives its key: its folder name in
     * {@code minecraft}, else {@code <namespace>_<path>} ({@code nameFromKey}).
     */
    static String defaultName(String key, boolean extra) {
        int colon = key.indexOf(':');
        String namespace = key.substring(0, colon);
        String path = key.substring(colon + 1);
        if (extra) {
            return namespace.equals("minecraft") ? path : namespace + "_" + path;
        }
        String level = Layer.server == null ? "world" : Layer.server.levelName();
        return switch (key) {
            case "minecraft:overworld" -> level;
            case "minecraft:the_nether" -> level + "_nether";
            case "minecraft:the_end" -> level + "_the_end";
            default -> level + "_" + namespace + "_" + path;
        };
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
        if (Ctx.asyncTask()) return Layer.server.scheduler.onWorldAndWait(id, this::getSpawnLocation);
        MemorySegment out = Native.scratch().alloc(SoulCore.Location.SIZE);
        Ctx.check(SoulWorlds.spawn(Ctx.current(), nativeWorld(), out), "World.getSpawnLocation");
        Location at = Events.location(out, 0);
        at.checkFinite();
        at.setWorld(this);
        return at;
    }

    @Override
    public boolean setSpawnLocation(Location location) {
        if (location == null || (location.getWorld() != null && location.getWorld() != this)) {
            return false;
        }
        Native.scratch();
        MemorySegment at = WorldApi.location(id, location);
        try {
            if (SoulWorlds.set_spawn(Ctx.current(), nativeWorld(), at) != SoulCore.status.OK) {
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
            b = new int[] {info.minY(), info.height()};
            bounds = b;
        }
        return b;
    }

    /** The dimension type key, e.g. {@code minecraft:overworld} or a data pack's. */
    String dimensionType() {
        WorldApi.Info info = WorldApi.info(id);
        return info.dimensionType();
    }

    /** The environment of an extra world as the server reports it. */
    private Environment hostEnvironment() {
        WorldApi.Info info = WorldApi.info(id);
        return switch (info.environment()) {
            case SoulWorlds.environment.NETHER -> Environment.NETHER;
            case SoulWorlds.environment.THE_END -> Environment.THE_END;
            case SoulWorlds.environment.CUSTOM -> Environment.CUSTOM;
            case SoulWorlds.environment.NORMAL -> Environment.NORMAL;
            default -> throw new IllegalStateException("Unknown world environment");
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
        org.bukkit.Chunk chunk = VChunk.create(this, x, z);
        if (!chunk.isLoaded() && !chunk.load()) throw new IllegalStateException("Cannot load chunk " + x + ", " + z);
        return chunk;
    }

    @Override
    public org.bukkit.Chunk getChunkAt(int x, int z, boolean generate) {
        return generate ? getChunkAt(x, z) : VChunk.create(this, x, z);
    }

    @Override
    public org.bukkit.Chunk getChunkAt(Block block) {
        com.google.common.base.Preconditions.checkArgument(block != null, "null block");
        return getChunkAt(block.getX() >> 4, block.getZ() >> 4);
    }

    @Override
    public boolean isChunkLoaded(int x, int z) {
        if (Layer.server != null && Layer.server.stopping) {
            return false;
        }
        return VChunk.state(this, x, z) != SoulChunks.chunk_state.UNLOADED;
    }

    @Override
    public void loadChunk(org.bukkit.Chunk chunk) {
        loadChunk(chunk.getX(), chunk.getZ());
    }

    @Override
    public void loadChunk(int x, int z) {
        if (!loadChunk(x, z, true)) throw new IllegalStateException("Cannot load chunk " + x + ", " + z);
    }

    /** Force-loads a chunk or ends it, as {@code /forceload} (saved with the world). */
    @Override
    public void setChunkForceLoaded(int x, int z, boolean forced) {
        VChunk.create(this, x, z).setForceLoaded(forced);
    }

    /** Whether a chunk is force-loaded ({@code /forceload}). */
    @Override
    public boolean isChunkForceLoaded(int x, int z) {
        if (Ctx.asyncTask()) {
            return Layer.server.scheduler.onWorldAndWait(id, () -> isChunkForceLoaded(x, z));
        }
        var s = Native.scratch();
        MemorySegment out = s.alloc(4);
        Ctx.check(SoulChunks.is_force_loaded(Ctx.current(), nativeWorld(), x, z, out), "World.isChunkForceLoaded");
        return out.get(JAVA_INT, 0) != 0;
    }

    /** The force-loaded chunks ({@code /forceload}). */
    @Override
    public Collection<org.bukkit.Chunk> getForceLoadedChunks() {
        Native.scratch();
        List<org.bukkit.Chunk> out = new ArrayList<>();
        List<Long> packed = new ArrayList<>();
        Ctx.check(
                Native.forEach(
                        sink -> SoulChunks.force_loaded(Ctx.current(), nativeWorld(), sink),
                        item -> packed.add(item.get(JAVA_LONG, 0))),
                "World.getForceLoadedChunks");
        for (long p : packed) {
            out.add(VChunk.create(this, (int) p, (int) (p >> 32)));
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
        Ctx.check(SoulChunks.unload(Ctx.current(), nativeWorld(), x, z, save ? 1 : 0, out), "World.unloadChunk");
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
        Ctx.check(SoulChunks.refresh(Ctx.current(), nativeWorld(), x, z, out), "World.refreshChunk");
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
    public boolean generateTree(
            Location location,
            java.util.Random random,
            org.bukkit.TreeType type,
            java.util.function.Consumer<? super org.bukkit.block.BlockState> stateConsumer) {
        return Trees.place(this, location, random, type, stateConsumer, null);
    }

    @Override
    @SuppressWarnings("overloads") // Paper's own pair of overloads
    public boolean generateTree(
            Location location,
            java.util.Random random,
            org.bukkit.TreeType type,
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
    public java.util.concurrent.CompletableFuture<io.papermc.paper.world.chunk.ChunkGenerationState>
            getChunkGenerationStateAsync(int x, int z) {
        try {
            if (Ctx.mine() && isChunkLoaded(x, z)) {
                return java.util.concurrent.CompletableFuture.completedFuture(
                        io.papermc.paper.world.chunk.ChunkGenerationState.GENERATED);
            }
            return ChunkLoads.generationState(this, x, z);
        } catch (RuntimeException e) {
            return java.util.concurrent.CompletableFuture.failedFuture(e);
        }
    }

    @Override
    public java.util.concurrent.CompletableFuture<org.bukkit.Chunk> getChunkAtAsync(
            int x, int z, boolean generate, boolean urgent) {
        try {
            if (Ctx.mine() && isChunkLoaded(x, z)) {
                return java.util.concurrent.CompletableFuture.completedFuture(VChunk.create(this, x, z));
            }
            return ChunkLoads.request(this, x, z, generate);
        } catch (RuntimeException e) {
            return java.util.concurrent.CompletableFuture.failedFuture(e);
        }
    }

    @Override
    public void getChunkAtAsync(
            int x,
            int z,
            boolean generate,
            boolean urgent,
            java.util.function.Consumer<? super org.bukkit.Chunk> callback) {
        java.util.Objects.requireNonNull(callback);
        if (Ctx.mine() && isChunkLoaded(x, z)) {
            callback.accept(VChunk.create(this, x, z));
            return;
        }
        ChunkLoads.callback(this, x, z, generate, callback);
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
            if (!p.leaving && p.isOnline() && p.worldId() == id) {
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
        inBox(
                location.getX() - x,
                location.getY() - y,
                location.getZ() - z,
                location.getX() + x,
                location.getY() + y,
                location.getZ() + z,
                result::add);
        return result;
    }

    @Override
    public Collection<Entity> getNearbyEntities(
            Location location, double x, double y, double z, java.util.function.Predicate<? super Entity> filter) {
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
    public Collection<Entity> getNearbyEntities(
            org.bukkit.util.BoundingBox box, java.util.function.Predicate<? super Entity> filter) {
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
        Ctx.check(SoulWorlds.time(Native.plugin, nativeWorld(), out), "World.getFullTime");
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
        Ctx.check(SoulWorlds.game_time(Ctx.current(), nativeWorld(), out), "World.getGameTime");
        return out.get(JAVA_LONG, 0);
    }

    /** Vanilla's {@code skyDarken}: how much the time of day and the weather darken sky light (0 to 11). */
    int skyDarken() {
        if (Ctx.asyncTask()) {
            return Layer.server.scheduler.onWorldAndWait(id, this::skyDarken);
        }
        var s = Native.scratch();
        MemorySegment out = s.alloc(4);
        Ctx.check(SoulWorlds.sky_darken(Ctx.current(), nativeWorld(), out), "World sky darkness");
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
            var skip = new org.bukkit.event.world.TimeSkipEvent(
                    this,
                    WorldStateEvents.clock(this),
                    org.bukkit.event.world.ClockTimeSkipEvent.SkipReason.CUSTOM,
                    time - now);
            if (!skip.callEvent()) {
                return;
            }
            time = now + skip.getSkipAmount();
        }
        Native.scratch();
        int status = SoulWorlds.set_time(Native.plugin, nativeWorld(), time);
        // A dimension without a clock (the Nether, the End) has no time to set: Paper ignores it.
        if (status != SoulCore.status.NOT_FOUND) {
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
        if (Ctx.asyncTask()) return Layer.server.scheduler.onWorldAndWait(id, this::getEntities);
        java.util.Map<UUID, Entity> found = new java.util.LinkedHashMap<>();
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
            inBox(
                    x0,
                    getMinHeight(),
                    z0,
                    x0 + side,
                    getMaxHeight(),
                    z0 + side,
                    e -> found.putIfAbsent(e.getUniqueId(), e));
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
    private void inBox(
            double x0,
            double y0,
            double z0,
            double x1,
            double y1,
            double z1,
            java.util.function.Consumer<Entity> sink) {
        if (Ctx.asyncTask()) {
            List<Entity> matches = Layer.server.scheduler.onWorldAndWait(id, () -> {
                List<Entity> out = new ArrayList<>();
                inBox(x0, y0, z0, x1, y1, z1, out::add);
                return out;
            });
            matches.forEach(sink);
            return;
        }
        if (!(x0 <= x1 && y0 <= y1 && z0 <= z1)) {
            return;
        }
        double side = SoulEntities.entity_limits.MAX_BOX_SIDE;
        if (x1 - x0 > side || y1 - y0 > side || z1 - z0 > side) {
            if (getMaxHeight() - getMinHeight() > side) {
                throw new IllegalStateException("World exceeds the entity query height");
            }
            for (Entity e : getEntities()) {
                Location at = e.getLocation();
                if (at.getX() >= x0
                        && at.getX() <= x1
                        && at.getY() >= y0
                        && at.getY() <= y1
                        && at.getZ() >= z0
                        && at.getZ() <= z1) {
                    sink.accept(e);
                }
            }
            return;
        }
        Native.scratch();
        MemorySegment area = WorldApi.aabb(x0, y0, z0, x1, y1, z1);
        MemorySegment world = nativeWorld();
        List<UUID> found = new ArrayList<>();
        List<Integer> kinds = new ArrayList<>();
        // x, y, z, yaw and pitch of each found entity
        List<double[]> at = new ArrayList<>();
        Ctx.check(
                Native.forEach(
                        each -> SoulEntities.in_box(Ctx.current(), world, area, SoulCore.key.NONE, each), item -> {
                            found.add(Native.uuid(item.asSlice(SoulEntities.EntityInfo.uuid, SoulCore.Uuid.SIZE)));
                            kinds.add(item.get(JAVA_INT, SoulEntities.EntityInfo.kind));
                            long pos = SoulEntities.EntityInfo.pos;
                            at.add(new double[] {
                                item.get(JAVA_DOUBLE, pos + SoulCore.Vec3.x),
                                item.get(JAVA_DOUBLE, pos + SoulCore.Vec3.y),
                                item.get(JAVA_DOUBLE, pos + SoulCore.Vec3.z),
                                item.get(JAVA_FLOAT, SoulEntities.EntityInfo.yaw),
                                item.get(JAVA_FLOAT, SoulEntities.EntityInfo.pitch)
                            });
                        }),
                "getNearbyEntities");
        // The positions hold for the read epoch after the call (it read them as the call ended):
        // the entities' getLocation and isValid answer from them until the epoch moves on.
        boolean mine = Ctx.mine();
        for (int i = 0; i < found.size(); i++) {
            UUID uuid = found.get(i);
            VPlayer player = Layer.server.players.get(uuid);
            // Typed (an item is an Item), so plugins' instanceof checks work.
            if (kinds.get(i) == SoulCore.key.NONE) throw new IllegalStateException("Missing entity type");
            Entity e = player != null ? player : VEntity.create(this, uuid, VEntity.typeOfKind(kinds.get(i)));
            if (mine && e instanceof VEntityBase v) {
                double[] a = at.get(i);
                v.remember(this, a[0], a[1], a[2], (float) a[3], (float) a[4]);
            }
            sink.accept(e);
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

    /**
     * As on Paper 26: the folder of the world's chunks (region/, entities/, poi/, data/), e.g.
     * {@code world/dimensions/minecraft/overworld}, relative to the server directory; from older
     * servers the world folder they report.
     */
    @Override
    public java.nio.file.Path getWorldPath() {
        WorldApi.Info info = WorldApi.info(id);
        return java.nio.file.Path.of(info.dimensionDir().isEmpty() ? info.folder() : info.dimensionDir());
    }

    @Override
    public java.io.File getWorldFolder() {
        return getWorldPath().toFile();
    }

    /** {@code world_prop.DIFFICULTY} of worlds 1.11. */
    private static final int DIFFICULTY = 7;

    private static void requireDifficulty() {
        if (!NativeProps.hasDifficulty())
            throw new UnsupportedOperationException("World difficulty requires worlds 1.11");
    }

    @Override
    @SuppressWarnings("deprecation")
    public org.bukkit.Difficulty getDifficulty() {
        requireDifficulty();
        org.bukkit.Difficulty value = org.bukkit.Difficulty.getByValue(
                (int) NativeProps.worldNumber(this, DIFFICULTY, "World.getDifficulty"));
        if (value == null) throw new IllegalStateException("Invalid world difficulty");
        return value;
    }

    @Override
    public void setDifficulty(org.bukkit.Difficulty value) {
        requireDifficulty();
        NativeProps.setWorld(this, DIFFICULTY, () -> NativeProps.integer(value.ordinal()), "World.setDifficulty");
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
    private static final java.util.Map<String, String> RULE_FEATURES =
            java.util.Map.of("max_minecart_speed", "minecraft:minecart_improvements");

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
        return booleanRule("pvp");
    }

    @Override
    public void setPVP(boolean pvp) {
        String value = Boolean.toString(pvp);
        // As Paper: the change of the pvp rule fires its event (without a sender).
        org.bukkit.GameRule<?> rule = Events.listens(io.papermc.paper.event.world.WorldGameRuleChangeEvent.class)
                ? org.bukkit.Registry.GAME_RULE.get(org.bukkit.NamespacedKey.minecraft("pvp"))
                : null;
        if (rule != null) {
            var event = new io.papermc.paper.event.world.WorldGameRuleChangeEvent(this, null, rule, value);
            if (!ApiEvents.call(event)) {
                return;
            }
            value = event.getValue();
        }
        var s = Native.scratch();
        Ctx.check(SoulWorlds.set_game_rule(Native.plugin, nativeWorld(), s.str("pvp"), s.str(value)), "World.setPVP");
    }

    @Override
    public long getSeed() {
        WorldApi.Info info = WorldApi.info(id);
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
        if (Ctx.asyncTask()) return Layer.server.scheduler.onWorldAndWait(VScheduler.GLOBAL, () -> getEntity(uuid));
        VPlayer player = Layer.server.players.get(uuid);
        if (player != null && !player.leaving) {
            return player.getWorld() == this ? player : null;
        }
        var s = Native.scratch();
        MemorySegment entity = s.uuid(uuid);
        MemorySegment at = s.alloc(SoulCore.Location.SIZE);
        MemorySegment kind = s.alloc(4);
        int status = SoulEntities.location(Ctx.current(), entity, at);
        if (status == SoulCore.status.NOT_FOUND) return null;
        Ctx.check(status, "World.getEntity location");
        if (Native.handle(at, SoulCore.Location.world) != handle) return null;
        Ctx.check(SoulEntities.kind(Ctx.current(), entity, kind), "World.getEntity type");
        String name = Api.keyName(kind.get(JAVA_INT, 0));
        if (name == null) throw new IllegalStateException("World.getEntity: unknown entity type");
        return VEntity.create(this, uuid, VEntity.typeOf(name));
    }

    @Override
    public int getEntityCount() {
        return getEntities().size();
    }

    @Override
    public void save() {
        save(false);
    }

    @Override
    public void save(boolean flush) {
        if (!Ctx.mine() || Layer.server.world(id) != this) {
            throw new IllegalStateException("World.save requires a loaded world and an exclusive callback");
        }
        if (SoulWorlds.hostMinor() < 19) throw new UnsupportedOperationException("World.save requires worlds 1.19");
        Ctx.check(SoulWorlds.save_now(Ctx.current(), Native.scratch().world(handle), flush ? 1 : 0), "World.save");
    }

    @Override
    public int getPlayerCount() {
        return getPlayers().size();
    }

    @Override
    public boolean getAllowAnimals() {
        return (spawnFlags() & SoulWorlds.spawn_flag.ANIMALS) != 0;
    }

    @Override
    public boolean getAllowMonsters() {
        // the spawn_monsters game rule (server.properties' spawn-monsters before) turns them off too
        return (spawnFlags() & SoulWorlds.spawn_flag.MONSTERS) != 0 && booleanRule("spawn_monsters");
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

    @Override
    public int getViewDistance() {
        var s = Native.scratch();
        MemorySegment out = s.alloc(4);
        Ctx.check(SoulWorlds.view_distance(Native.plugin, nativeWorld(), out), "World.getViewDistance");
        return out.get(JAVA_INT, 0);
    }

    @Override
    public void setViewDistance(int viewDistance) {
        checkDistance(viewDistance, "View");
        Ctx.check(SoulWorlds.set_view_distance(Native.plugin, nativeWorld(), viewDistance), "World.setViewDistance");
    }

    @Override
    public int getSendViewDistance() {
        return getViewDistance();
    }

    @Override
    public void setSendViewDistance(int viewDistance) {
        if (viewDistance != -1) {
            checkDistance(viewDistance, "Send view");
            throw new UnsupportedOperationException("Separate send distances are unavailable");
        }
    }

    @Override
    public int getSimulationDistance() {
        var s = Native.scratch();
        MemorySegment out = s.alloc(4);
        Ctx.check(SoulWorlds.simulation_distance(Native.plugin, nativeWorld(), out), "World.getSimulationDistance");
        return out.get(JAVA_INT, 0);
    }

    @Override
    public void setSimulationDistance(int simulationDistance) {
        checkDistance(simulationDistance, "Simulation");
        Ctx.check(
                SoulWorlds.set_simulation_distance(Native.plugin, nativeWorld(), simulationDistance),
                "World.setSimulationDistance");
    }

    /** Paper's range of the distances. */
    private static void checkDistance(int distance, String what) {
        if (distance < SoulWorlds.distance_limits.MIN || distance > SoulWorlds.distance_limits.MAX) {
            throw new IllegalArgumentException(what + " distance " + distance + " is out of range of "
                    + SoulWorlds.distance_limits.MIN + " to " + SoulWorlds.distance_limits.MAX);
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
        if (Ctx.asyncTask()) {
            // a plugin's async task: one read on the world instead of one per block
            return Layer.server.scheduler.onWorldAndWait(id, () -> getHighestBlockYAt(x, z));
        }
        int height = NativeBatch.height(this, x, z, NativeBatch.MOTION_BLOCKING);
        if (height != Integer.MIN_VALUE) {
            return height - 1;
        }
        for (int y = getMaxHeight() - 1; y >= getMinHeight(); y--) {
            int state = NativeAccess.state(this, x, y, z);
            if (state < 0) throw new IllegalArgumentException("Column outside world bounds");
            org.bukkit.Material type = Materials.of(state);
            if (type.isSolid()
                    || type == org.bukkit.Material.WATER
                    || type == org.bukkit.Material.LAVA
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

    /** A sound at a place for the players of this world in its range (Vanilla's: 16 blocks, more when louder). */
    private void sound(String key, int source, double x, double y, double z, float volume, float pitch, long seed) {
        if (NativeBatch.sound(this, VPlayer.soundSpec(Native.scratch(), key, source, x, y, z, volume, pitch, seed))) {
            // one call: the server picks the players in range
            return;
        }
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
    public void playSound(
            Location location,
            org.bukkit.Sound sound,
            org.bukkit.SoundCategory category,
            float volume,
            float pitch,
            long seed) {
        if (location != null && sound != null) {
            sound(
                    VPlayer.soundKey(sound),
                    VPlayer.source(category),
                    location.getX(),
                    location.getY(),
                    location.getZ(),
                    volume,
                    pitch,
                    seed);
        }
    }

    @Override
    public void playSound(
            Location location, org.bukkit.Sound sound, org.bukkit.SoundCategory category, float volume, float pitch) {
        playSound(
                location,
                sound,
                category,
                volume,
                pitch,
                java.util.concurrent.ThreadLocalRandom.current().nextLong());
    }

    @Override
    public void playSound(
            Location location, String sound, org.bukkit.SoundCategory category, float volume, float pitch, long seed) {
        if (location != null && sound != null) {
            sound(
                    IdentifierException.check(sound),
                    VPlayer.source(category),
                    location.getX(),
                    location.getY(),
                    location.getZ(),
                    volume,
                    pitch,
                    seed);
        }
    }

    @Override
    public void playSound(
            Location location, String sound, org.bukkit.SoundCategory category, float volume, float pitch) {
        playSound(
                location,
                sound,
                category,
                volume,
                pitch,
                java.util.concurrent.ThreadLocalRandom.current().nextLong());
    }

    @Override
    public void playSound(
            Entity entity,
            org.bukkit.Sound sound,
            org.bukkit.SoundCategory category,
            float volume,
            float pitch,
            long seed) {
        playSound(entity.getLocation(), sound, category, volume, pitch, seed);
    }

    @Override
    public void playSound(
            Entity entity, org.bukkit.Sound sound, org.bukkit.SoundCategory category, float volume, float pitch) {
        playSound(entity.getLocation(), sound, category, volume, pitch);
    }

    @Override
    public void playSound(
            Entity entity, String sound, org.bukkit.SoundCategory category, float volume, float pitch, long seed) {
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
        return "OpenBukkitWorld{name=" + name + "}";
    }

    static int idOf(World w) {
        return ((VWorld) w).id;
    }

    // ----- Particles and level events

    @Override
    public <T> void spawnParticle(
            org.bukkit.Particle particle,
            List<Player> receivers,
            Player source,
            double x,
            double y,
            double z,
            int count,
            double offsetX,
            double offsetY,
            double offsetZ,
            double extra,
            double extraY,
            double extraZ,
            T data,
            boolean force,
            org.bukkit.Particle.RandomizationType randomization) {
        VParticles.checkRandomization(randomization);
        VParticles.spawn(
                this, particle, receivers, source, x, y, z, count, offsetX, offsetY, offsetZ, extra, data, force);
    }

    @Override
    public void playEffect(Location location, org.bukkit.Effect effect, int data, int radius) {
        VParticles.effectRaw(this, location, effect, data, radius);
    }

    @Override
    public <T> void playEffect(Location location, org.bukkit.Effect effect, T data, int radius) {
        VParticles.effect(this, location, effect, data, radius);
    }
}

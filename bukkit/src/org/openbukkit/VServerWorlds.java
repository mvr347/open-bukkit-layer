// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import java.lang.foreign.MemorySegment;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.bukkit.World;
import org.openbukkit.abi.*;
import org.openbukkit.jvm.Native;

/** Server methods around the worlds: the loaded worlds, creating, finding and unloading them, and the plugin manager they fire their events through. */
public abstract class VServerWorlds extends VServerAccess {
    protected VServerWorlds() {}

    volatile List<VWorld> worlds = List.of();

    /** Worlds whose {@code WORLD_UNLOAD} ran: still listed, until the server has unloaded them. */
    private volatile List<VWorld> leaving = List.of();

    /** Whether {@link #discoverWorlds} ran: worlds loaded before are found there. */
    private boolean discovered;

    VPluginManager pluginManager;

    /** Read once, as the host reads the files at the start. */
    private volatile ClosedDimensions closed;

    private ClosedDimensions closed() {
        ClosedDimensions read = closed;
        if (read == null) {
            closed = read = ClosedDimensions.of(
                    ConfigFiles.load(VServer.BUKKIT_YML),
                    ConfigFiles.load(new java.io.File("config/paper-global.yml")),
                    setting("allow-nether", "true"));
        }
        return read;
    }

    @Override
    public boolean getAllowEnd() {
        return !closed().end();
    }

    @Override
    public boolean getAllowNether() {
        return !closed().nether();
    }

    /** Reads the worlds from the host (once the worlds exist). */
    void discoverWorlds() {
        List<VWorld> next = new ArrayList<>();
        long[] handles = Api.readWorlds();
        // The default world's dimensions first: their names are fixed, no extra world takes one.
        for (boolean extra : new boolean[] {false, true}) {
            for (long handle : handles) {
                if (handle == -1) continue;
                WorldApi.Info info = WorldApi.infoOf(handle);
                if ((info.flags() & SoulWorlds.WORLD_FLAG_LOADED) == 0
                        || extra != ((info.flags() & SoulWorlds.WORLD_FLAG_EXTRA) != 0)) {
                    continue;
                }
                int id = Native.index(handle);
                while (next.size() <= id) next.add(null);
                next.set(id, found(handle, info, next));
            }
        }
        Api.publishWorlds(handles);
        worlds = next;
        discovered = true;
    }

    /** The world of {@code handle} no {@code WorldCreator} of this run named, next to {@code listed}. */
    private static VWorld found(long handle, WorldApi.Info info, List<VWorld> listed) {
        String key = info.dimension();
        boolean extra = (info.flags() & SoulWorlds.WORLD_FLAG_EXTRA) != 0;
        VWorld world;
        try {
            world = (VWorld) VWorld.NEW.invokeExact(handle, key, WorldNames.unique(key, extra, listed));
        } catch (Throwable t) {
            throw Native.rethrow(t);
        }
        WorldNames.keep(world, info);
        return world;
    }

    /**
     * The server loaded a world ({@code WORLD_LOAD}). One another plugin of the server created
     * (native or WebAssembly) is listed now, with the events Paper fires for a loaded world; one of
     * {@link #createWorld} is listed already. Not at its {@code WORLD_INIT}: until it is loaded, the
     * server answers no calls for it on other threads, and it may still fail.
     */
    void loaded(long handle, String key) {
        int id = Native.index(handle);
        VWorld listed = world(id);
        if (!discovered || (listed != null && listed.handle == handle)) {
            return;
        }
        VWorld world = found(handle, WorldApi.infoOf(handle), current());
        Api.refreshWorlds();
        list(id, world);
        Generators.created(world);
        pluginManager.callEvent(new org.bukkit.event.world.WorldInitEvent(world));
        if (world(id) == world) {
            pluginManager.callEvent(new org.bukkit.event.world.WorldLoadEvent(world));
        }
    }

    /** The server saves the world {@code handle}: plugins' data follows once its listeners are through. */
    void saving(long handle) {
        VWorld world = world(Native.index(handle));
        // At the end the layer saves them itself, once its plugins are disabled.
        if (world != null && world.handle == handle && !Layer.server.isStopping()) {
            ((VServer) this).scheduler.onMain(() -> NmsMode.saveData(world));
        }
    }

    /**
     * The server is about to unload a world ({@code WORLD_UNLOAD}), whoever asked for it. A
     * listener may still cancel it and saving may fail, and no event tells how it ended: the
     * world leaves the list with the first question after it is gone, at the latest in the next tick.
     */
    void unloading(long handle) {
        VWorld world = world(Native.index(handle));
        if (world == null || world.handle != handle) {
            return;
        }
        NmsMode.closeData(world);
        UnloadedEntities.leaving(world);
        synchronized (this) {
            List<VWorld> next = new ArrayList<>(leaving);
            next.add(world);
            leaving = next;
        }
        ((VServer) this).scheduler.onMain(() -> {
            current();
            world.leaving = null; // it stayed
            synchronized (this) {
                List<VWorld> next = new ArrayList<>(leaving);
                next.remove(world);
                leaving = next;
            }
        });
    }

    /** {@link #worlds} without those the server unloaded meanwhile. */
    private List<VWorld> current() {
        for (VWorld w : leaving) {
            if (!WorldApi.loaded(w.handle)) {
                forget(w);
            }
        }
        return worlds;
    }

    /** Takes an unloaded world off the list, unless its place has a newer one. */
    private void forget(VWorld world) {
        Api.forgetWorld(world.handle);
        ChunkLoads.forget(world);
        UnloadedEntities.left(world);
        synchronized (this) {
            if (world(world.id) == world) {
                list(world.id, null);
            }
        }
    }

    /** Sets the world listed at index {@code id} (null: none). */
    private synchronized void list(int id, VWorld world) {
        List<VWorld> next = new ArrayList<>(worlds);
        while (next.size() <= id) next.add(null);
        next.set(id, world);
        worlds = next;
    }

    VWorld world(int id) {
        List<VWorld> current = worlds;
        return id >= 0 && id < current.size() ? current.get(id) : null;
    }

    // ----- Worlds

    @Override
    public List<World> getWorlds() {
        List<VWorld> current = current();
        List<World> out = new ArrayList<>(current.size());
        for (VWorld w : current) {
            if (w != null) {
                out.add(w);
            }
        }
        return out;
    }

    /** {@code world_create_flag::BONUS_CHEST} (since worlds 1.25); an older server ignores it. */
    private static final int BONUS_CHEST = 128;

    /** Opens the world before publishing it to plugins. */
    @Override
    public World createWorld(org.bukkit.WorldCreator creator) {
        // As Paper: a creator key of another namespace (WorldCreator.ofKey, Iris's iris:<name>) is
        // the dimension's key, a dimension of the default world; else minecraft:<name>
        boolean keyed = !creator.key().getNamespace().equals(org.bukkit.NamespacedKey.MINECRAFT);
        String key =
                keyed ? creator.key().asString() : "minecraft:" + creator.name().toLowerCase(Locale.ROOT);
        World loaded = loadedFor(creator, key, keyed);
        if (loaded != null) {
            return loaded;
        }
        String name = WorldNames.created(key, creator.name(), current());
        PaperRefusals.syncEvent("WorldInitEvent");
        if (creator.environment() == World.Environment.CUSTOM) {
            throw new IllegalArgumentException("Illegal dimension (" + creator.environment() + ")");
        }
        org.bukkit.generator.ChunkGenerator chunkGenerator = creator.generator();
        org.bukkit.generator.BiomeProvider biomeProvider = creator.biomeProvider();
        if (chunkGenerator == null) {
            // As CraftBukkit: the generator bukkit.yml names for the world; plugins that create
            // their worlds again at a start rely on it (Iris)
            Map.Entry<org.bukkit.plugin.Plugin, String> named = namedGenerator(name);
            if (named != null) {
                chunkGenerator = named.getKey().getDefaultWorldGenerator(name, named.getValue());
                if (biomeProvider == null) {
                    biomeProvider = named.getKey().getDefaultBiomeProvider(name, named.getValue());
                }
            }
        }
        String generator = chunkGenerator == null ? null : Generators.forCreator(name, chunkGenerator, biomeProvider);
        if (generator == null && (chunkGenerator != null || biomeProvider != null)) {
            getLogger()
                    .warning("World " + name + ": "
                            + (chunkGenerator == null
                                    ? "a biome provider without a chunk generator is not supported yet"
                                    : "the server has no named world generators")
                            + "; the server's generator is used");
        }
        // As Paper: the world type is one of the Overworld, the Nether and the End have only their
        // normal terrain. A world created before keeps the generator its folder holds.
        org.bukkit.WorldType type =
                creator.environment() == World.Environment.NORMAL ? creator.type() : org.bukkit.WorldType.NORMAL;
        if (generator == null) {
            generator = switch (type) {
                case FLAT -> "flat";
                case AMPLIFIED -> "amplified";
                case LARGE_BIOMES -> "large_biomes";
                default -> "normal";
            };
        }
        int environment = switch (creator.environment()) {
            case NETHER -> SoulWorlds.ENVIRONMENT_NETHER;
            case THE_END -> SoulWorlds.ENVIRONMENT_THE_END;
            default -> SoulWorlds.ENVIRONMENT_NORMAL;
        };
        // before the record: asking the plugin may use this thread's scratch
        String dimensionType = WorldStems.dimensionType(name, chunkGenerator);
        long handle;
        VWorld initialized;
        // Its own memory, not the thread's scratch: the WorldInitEvent runs plugins while the
        // server creates the world (initCreated).
        try (java.lang.foreign.Arena arena = java.lang.foreign.Arena.ofConfined()) {
            MemorySegment spec = arena.allocate(SoulWorlds.WorldCreate.SIZE, 8);
            spec.set(java.lang.foreign.ValueLayout.JAVA_INT, SoulWorlds.WorldCreate.size, (int)
                    SoulWorlds.WorldCreate.SIZE);
            str(arena, spec, SoulWorlds.WorldCreate.name, keyed ? key : creator.name());
            spec.set(java.lang.foreign.ValueLayout.JAVA_INT, SoulWorlds.WorldCreate.environment, environment);
            str(arena, spec, SoulWorlds.WorldCreate.generator, generator);
            spec.set(java.lang.foreign.ValueLayout.JAVA_LONG, SoulWorlds.WorldCreate.seed, creator.seed());
            // As Paper: a plugin generator's Vanilla parts are those of the creator's world type
            int base = chunkGenerator == null
                    ? 0
                    : switch (type) {
                        case FLAT -> SoulWorlds.WORLD_CREATE_FLAG_FLAT_BASE;
                        case AMPLIFIED -> SoulWorlds.WORLD_CREATE_FLAG_AMPLIFIED_BASE;
                        case LARGE_BIOMES -> SoulWorlds.WORLD_CREATE_FLAG_LARGE_BIOMES_BASE;
                        default -> 0;
                    };
            spec.set(
                    java.lang.foreign.ValueLayout.JAVA_INT,
                    SoulWorlds.WorldCreate.flags,
                    SoulWorlds.WORLD_CREATE_FLAG_SEED
                            | base
                            | (creator.generateStructures() ? 0 : SoulWorlds.WORLD_CREATE_FLAG_NO_STRUCTURES)
                            | (creator.bonusChest() ? BONUS_CHEST : 0));
            if (dimensionType != null) {
                str(arena, spec, SoulWorlds.WorldCreate.dimension_type, dimensionType);
            }
            // As Paper: a new world takes the generator's fixed spawn instead of searching one
            // (which generates chunks while the server waits)
            double[] spawn = chunkGenerator == null
                    ? null
                    : Generators.fixedSpawn(chunkGenerator, name, creator.environment(), creator.seed());
            if (spawn != null) {
                spec.set(
                        java.lang.foreign.ValueLayout.JAVA_DOUBLE,
                        SoulWorlds.WorldCreate.spawn + SoulCore.Vec3.x,
                        spawn[0]);
                spec.set(
                        java.lang.foreign.ValueLayout.JAVA_DOUBLE,
                        SoulWorlds.WorldCreate.spawn + SoulCore.Vec3.y,
                        spawn[1]);
                spec.set(
                        java.lang.foreign.ValueLayout.JAVA_DOUBLE,
                        SoulWorlds.WorldCreate.spawn + SoulCore.Vec3.z,
                        spawn[2]);
                spec.set(java.lang.foreign.ValueLayout.JAVA_FLOAT, SoulWorlds.WorldCreate.spawn_yaw, (float) spawn[3]);
                spec.set(
                        java.lang.foreign.ValueLayout.JAVA_FLOAT, SoulWorlds.WorldCreate.spawn_pitch, (float) spawn[4]);
                spec.set(
                        java.lang.foreign.ValueLayout.JAVA_INT,
                        SoulWorlds.WorldCreate.flags,
                        spec.get(java.lang.foreign.ValueLayout.JAVA_INT, SoulWorlds.WorldCreate.flags)
                                | SoulWorlds.WORLD_CREATE_FLAG_SPAWN);
            }
            MemorySegment out = arena.allocate(SoulCore.WorldHandle.SIZE, 8);
            Creating creating = new Creating(creator, key, name, dimensionType, new VWorld[1]);
            CREATING.set(creating);
            try {
                Ctx.check(SoulWorlds.open(Ctx.current(), spec, out), "Server.createWorld");
                initialized = creating.initialized[0];
            } catch (RuntimeException failed) {
                VWorld listed = creating.initialized[0];
                if (listed != null && world(listed.id) == listed) {
                    list(listed.id, null); // it did not open
                }
                throw failed;
            } finally {
                CREATING.remove();
            }
            handle = Native.handle(out, 0);
        }
        int id = Native.index(handle);
        Api.refreshWorlds();
        // From a world's callback the server opens the world in its next global phase.
        WorldApi.Info info = WorldApi.infoOf(handle);
        if (!key.equals(info.dimension())) {
            throw new IllegalStateException("Server.createWorld: unexpected dimension");
        }
        VWorld world = initialized == null ? createdWorld(handle, key, name, creator, dimensionType) : initialized;
        if (world.handle != handle)
            throw new IllegalStateException("Server.createWorld: world changed during initialization");
        list(id, world);
        WorldNames.keep(world, info);
        if (initialized == null) {
            pluginManager.callEvent(new org.bukkit.event.world.WorldInitEvent(world));
        }
        if (world(id) != world) return null;
        Generators.created(world);
        if (initialized != null) {
            // As Paper: a created world spawns monsters whatever its WorldInitEvent set.
            world.setSpawnFlags(true, world.getAllowAnimals());
        }
        if (world(id) != world) return null;
        pluginManager.callEvent(new org.bukkit.event.world.WorldLoadEvent(world));
        return world(id) == world ? world : null;
    }

    /** The loaded world {@code creator} means, whose dimension is {@code key}; null when it is a new one. */
    private World loadedFor(org.bukkit.WorldCreator creator, String key, boolean keyed) {
        if (keyed) {
            return getWorld(creator.key());
        }
        World existing = getWorld(creator.name());
        if (existing == null) {
            return null;
        }
        // Two extra worlds of this name: the creator's own, which has another one here
        KeptWorldNames kept = WorldNames.kept();
        if (kept.of(key) == null || kept.of(((VWorld) existing).dimensionKey()) == null) {
            return existing;
        }
        return getWorld(net.kyori.adventure.key.Key.key(key));
    }

    /**
     * The plugin and generator id bukkit.yml names for a world ({@code worlds.<name>.generator},
     * {@code Plugin[:id]}); null when it names none or no enabled plugin.
     */
    private Map.Entry<org.bukkit.plugin.Plugin, String> namedGenerator(String world) {
        String named = ConfigFiles.load(VServer.BUKKIT_YML).getString("worlds." + world + ".generator");
        if (named == null || named.isBlank()) {
            return null;
        }
        int colon = named.indexOf(':');
        org.bukkit.plugin.Plugin plugin = pluginManager.getPlugin(colon < 0 ? named : named.substring(0, colon));
        if (plugin == null || !plugin.isEnabled()) {
            getLogger()
                    .warning("World " + world + ": the generator " + named + " of bukkit.yml is not an enabled plugin");
            return null;
        }
        return new java.util.AbstractMap.SimpleImmutableEntry<>(plugin, colon < 0 ? null : named.substring(colon + 1));
    }

    /** CraftBukkit's {@code getGenerator(world)}: the chunk generator bukkit.yml names for a world; null when none. */
    protected final org.bukkit.generator.ChunkGenerator namedChunkGenerator(String world) {
        Map.Entry<org.bukkit.plugin.Plugin, String> named = namedGenerator(world);
        return named == null ? null : named.getKey().getDefaultWorldGenerator(world, named.getValue());
    }

    /** CraftBukkit's {@code getBiomeProvider(world)}: the biome provider of the generator bukkit.yml names; null when none. */
    protected final org.bukkit.generator.BiomeProvider namedBiomeProvider(String world) {
        Map.Entry<org.bukkit.plugin.Plugin, String> named = namedGenerator(world);
        return named == null ? null : named.getKey().getDefaultBiomeProvider(world, named.getValue());
    }

    /** The world {@link #createWorld} is creating on this thread. */
    private record Creating(
            org.bukkit.WorldCreator creator, String key, String name, String dimensionType, VWorld[] initialized) {}

    private static final ThreadLocal<Creating> CREATING = new ThreadLocal<>();

    /** The name of the world {@link #createWorld} is creating on this thread, if its key is {@code dimension}; null otherwise. */
    String creatingName(String dimension) {
        Creating c = CREATING.get();
        return c != null && c.key.equals(dimension) ? c.name : null;
    }

    /** The environment of the world {@link #createWorld} is creating on this thread, if its key is {@code dimension}; null otherwise. */
    World.Environment creatingEnvironment(String dimension) {
        Creating c = CREATING.get();
        return c != null && c.key.equals(dimension) ? c.creator.environment() : null;
    }

    /**
     * The server built a world: when it is the one {@link #createWorld} is creating, its {@code
     * WorldInitEvent} fires now, before its first chunk, as on Paper (Iris installs its generator
     * then). Plugins run while the server is inside the call that creates the world.
     *
     * @param lent whether this is the server's event of the built world ({@link WorldInit}), whose
     *     context has it. Otherwise a host before events 1.47 has only built the plugin's
     *     generator: plugins run without the callback's context, whose call is still running, and
     *     the world answers nothing but its spawn.
     */
    void initCreated(String dimension, boolean lent) {
        Creating c = CREATING.get();
        if (c == null || !c.key.equals(dimension)) {
            return;
        }
        CREATING.remove();
        long handle;
        try (java.lang.foreign.Arena arena = java.lang.foreign.Arena.ofConfined()) {
            MemorySegment name = arena.allocate(SoulCore.Str.SIZE, 8);
            str(arena, name, 0, dimension);
            MemorySegment out = arena.allocate(SoulCore.WorldHandle.SIZE, 8);
            Ctx.check(SoulWorlds.find(Native.plugin, name, out), "World initialization");
            handle = Native.handle(out, 0);
        }
        VWorld world = createdWorld(handle, c.key, c.name, c.creator, c.dimensionType);
        c.initialized[0] = world;
        // As on Paper: Bukkit.getWorld finds it from its WorldInitEvent and generator on, from any
        // thread (PlotSquared looks its world up by name while generating its chunks)
        Api.refreshWorlds();
        list(world.id, world);
        if (lent) {
            // What the generator set while there was no world comes before the event's settings.
            Generators.created(world);
            pluginManager.callEvent(new org.bukkit.event.world.WorldInitEvent(world));
            return;
        }
        MemorySegment ctx = Ctx.callback();
        Ctx.set(MemorySegment.NULL);
        Ctx.initializing(true);
        try {
            pluginManager.callEvent(new org.bukkit.event.world.WorldInitEvent(world));
        } finally {
            Ctx.initializing(false);
            Ctx.set(ctx);
        }
    }

    /** A {@code Str} record of {@code value} in {@code arena} at {@code offset} of {@code record}. */
    private static void str(java.lang.foreign.Arena arena, MemorySegment record, long offset, String value) {
        byte[] bytes = value.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        MemorySegment data = arena.allocate(Math.max(1, bytes.length));
        MemorySegment.copy(bytes, 0, data, java.lang.foreign.ValueLayout.JAVA_BYTE, 0, bytes.length);
        record.set(java.lang.foreign.ValueLayout.ADDRESS, offset + SoulCore.Str.ptr, data);
        record.set(java.lang.foreign.ValueLayout.JAVA_LONG, offset + SoulCore.Str.len, bytes.length);
    }

    private VWorld createdWorld(
            long handle, String key, String name, org.bukkit.WorldCreator creator, String dimensionType) {
        try {
            VWorld world = (VWorld) VWorld.NEW.invokeExact(handle, key, name);
            world.createdFlat = creator.type() == org.bukkit.WorldType.FLAT;
            world.structures = creator.generateStructures();
            if (dimensionType != null) {
                world.environment(creator.environment());
            }
            return world;
        } catch (Throwable t) {
            throw Native.rethrow(t);
        }
    }

    @Override
    public org.bukkit.generator.ChunkGenerator.ChunkData createChunkData(World world) {
        return Generators.chunkData(world);
    }

    @Override
    public boolean unloadWorld(World world, boolean save) {
        if (!(world instanceof VWorld loaded) || world(loaded.id) != loaded || SoulWorlds.hostMinor() < 19) {
            return false;
        }
        // Paper fires its unload event after the checks that answer false (main world, players in it)
        if (loaded.id != 0 && loaded.getPlayers().isEmpty()) PaperRefusals.syncEvent("WorldUnloadEvent");
        loaded.saveWaiting();
        int status = SoulWorlds.unload_now(Ctx.current(), Native.scratch().world(loaded.handle), save ? 1 : 0);
        if (status != SoulCore.STATUS_OK) return false;
        forget(loaded);
        return true;
    }

    @Override
    public boolean unloadWorld(String name, boolean save) {
        World world = getWorld(name);
        return world != null && unloadWorld(world, save);
    }

    @Override
    public World getWorld(String name) {
        List<VWorld> current = current();
        for (VWorld w : current) {
            if (w != null
                    && (w.getName().equalsIgnoreCase(name) || w.dimensionKey().equals(name))) {
                return w;
            }
        }
        WorldNames.missed(name, current);
        return null;
    }

    @Override
    public World getWorld(UUID uid) {
        for (VWorld w : current()) {
            if (w != null && w.getUID().equals(uid)) {
                return w;
            }
        }
        return null;
    }

    @Override
    public World getWorld(net.kyori.adventure.key.Key key) {
        for (VWorld w : current()) {
            if (w != null && w.dimensionKey().equals(key.asString())) {
                return w;
            }
        }
        return null;
    }
}

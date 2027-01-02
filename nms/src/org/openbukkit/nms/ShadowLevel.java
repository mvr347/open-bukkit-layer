// SPDX-License-Identifier: Apache-2.0
package org.openbukkit.nms;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.ServerScoreboard;
import net.minecraft.server.level.FullChunkStatus;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.RandomSource;
import net.minecraft.world.damagesource.DamageSources;
import net.minecraft.world.flag.FeatureFlagSet;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.PalettedContainerFactory;
import net.minecraft.world.level.dimension.DimensionType;

/**
 * The {@code ServerLevel} of one Soulshale world, created without its constructor: dimension,
 * registries and the mirrors of its players are filled in; block reads and writes, entity
 * lookups and new entity ids go to Soulshale. Entities plugins create in it (holograms, NPCs)
 * never enter Soulshale's world: plugins only turn them into packets.
 */
public final class ShadowLevel extends ServerLevel {
    private ShadowLevel() {
        super(null, null, null, null, null, null, null, false);
        throw new AssertionError("allocated, never constructed");
    }

    private String dimensionName;
    private ShadowGameRules gameRules;
    private ChunkEdits edits;

    static ShadowLevel create(MinecraftServer server, String dimension, String type) {
        ShadowLevel level = Fields.allocate(ShadowLevel.class);
        level.dimensionName = dimension;
        level.gameRules = new ShadowGameRules(dimension);
        level.edits = ChunkEdits.create(level);
        var registries = Nms.registries();
        Holder<DimensionType> typeHolder = registries
                .lookupOrThrow(Registries.DIMENSION_TYPE)
                .getOrThrow(ResourceKey.create(Registries.DIMENSION_TYPE, Identifier.parse(type)));
        ResourceKey<Level> key = ResourceKey.create(Registries.DIMENSION, Identifier.parse(dimension));
        Fields.set(level, Level.class, "dimension", key);
        // Paper's Level.world (NMS mode adds the field): ProtocolLib converts levels to worlds with it.
        try {
            Fields.set(level, Level.class, "world", Nms.host().bukkitWorld(dimension));
        } catch (IllegalArgumentException e) {
            // no Bukkit world yet: getWorld() finds it later
        }
        // Paper's capture map and world UUID (NMS mode adds the fields; the constructor that sets them does not run
        // here).
        Fields.set(level, Level.class, "capturedBlockStates", new java.util.LinkedHashMap<>());
        if (Fields.get(level, Level.class, "world") instanceof org.bukkit.World world) {
            Fields.set(level, ServerLevel.class, "uuid", world.getUID());
        }
        Object spigotConfig = Nms.host().spigotConfig(dimension);
        if (spigotConfig != null) {
            Fields.set(level, Level.class, "spigotConfig", spigotConfig);
        }
        // Paper's anti-xray of the level: none here (view distance extenders ask it).
        Fields.set(
                level,
                Level.class,
                "chunkPacketBlockController",
                io.papermc.paper.antixray.ChunkPacketBlockController.NO_OPERATION_INSTANCE);
        ShadowLevelData data = new ShadowLevelData(dimension, key);
        Fields.set(level, Level.class, "levelData", data);
        setPaperLevelData(level, new io.papermc.paper.world.saveddata.PaperLevelOverrides(data));
        Fields.set(level, Level.class, "dimensionTypeRegistration", typeHolder);
        Fields.set(level, Level.class, "registryAccess", registries);
        Fields.set(level, Level.class, "damageSources", new DamageSources(registries));
        Fields.set(level, Level.class, "palettedContainerFactory", PalettedContainerFactory.create(registries));
        Fields.set(level, Level.class, "random", RandomSource.create());
        Fields.set(level, Level.class, "soundSeedGenerator", RandomSource.createThreadSafe());
        Fields.set(level, Level.class, "thread", Thread.currentThread());
        Fields.set(level, Level.class, "blockEntityTickers", new CopyOnWriteArrayList<>());
        Fields.set(level, Level.class, "pendingBlockEntityTickers", new CopyOnWriteArrayList<>());
        Fields.set(level, ServerLevel.class, "server", server);
        Fields.set(level, ServerLevel.class, "players", new CopyOnWriteArrayList<ServerPlayer>());
        Fields.set(level, ServerLevel.class, "dragonParts", new it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap<>());
        // Entities plugins add (a sit plugin's seat) register as waypoints.
        Fields.set(
                level,
                ServerLevel.class,
                "waypointManager",
                new net.minecraft.server.waypoints.ServerWaypointManager());
        // Mojang's custom spawners (phantoms, patrols, cats); Soulshale spawns those itself, plugins may set them
        // (Iris)
        Fields.set(level, ServerLevel.class, "customSpawners", new java.util.ArrayList<>());
        // Paper's worldGenSettings (NMS mode adds the field): the world's seed with the default
        // world preset's dimensions, as the shadow server's getWorldGenSettings()
        Fields.set(
                level,
                ServerLevel.class,
                "worldGenSettings",
                new net.minecraft.world.level.levelgen.WorldGenSettings(
                        new net.minecraft.world.level.levelgen.WorldOptions(
                                Nms.host().seed(dimension), true, false),
                        registries
                                .lookupOrThrow(Registries.WORLD_PRESET)
                                .getOrThrow(net.minecraft.world.level.levelgen.presets.WorldPresets.NORMAL)
                                .value()
                                .createWorldDimensions()));
        Fields.set(level, ServerLevel.class, "blockTicks", new ShadowTicks<Block>(level, false));
        Fields.set(
                level,
                ServerLevel.class,
                "fluidTicks",
                new ShadowTicks<net.minecraft.world.level.material.Fluid>(level, true));
        Fields.set(level, Level.class, "neighborUpdater", new ShadowNeighborUpdater(level));
        ShadowTracking.install(level);
        ShadowGeneration.install(level, type);
        ShadowEntities.install(level);
        // Mobs read it while they are created (a villager's brain schedule); only the dimension's static
        // layers: the shadow level has no clocks or weather of its own.
        Fields.set(
                level,
                ServerLevel.class,
                "environmentAttributes",
                net.minecraft.world.attribute.EnvironmentAttributeSystem.builder()
                        .addStaticLayers(level)
                        .build());
        return level;
    }

    /** Paper's {@code serverLevelData} (type {@code PaperLevelOverrides}), the field NMS mode adds beside Mojang's of that name. */
    private static void setPaperLevelData(
            ServerLevel level, io.papermc.paper.world.saveddata.PaperLevelOverrides data) {
        try {
            java.lang.invoke.MethodHandles.publicLookup()
                    .findVarHandle(
                            ServerLevel.class,
                            "serverLevelData",
                            io.papermc.paper.world.saveddata.PaperLevelOverrides.class)
                    .set(level, data);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    String dimensionName() {
        return dimensionName;
    }

    /** What plugins write into the level's chunks; null on a server without whole sections. */
    ChunkEdits edits() {
        return edits;
    }

    /** Makes this copy of a level a rehearsal's own: its chunk is the one {@code host} holds. */
    void rehearse(ChunkHost host) {
        edits = new ChunkEdits(this, host);
    }

    /** Block entities tick in Soulshale's world. */
    @Override
    public void addBlockEntityTicker(net.minecraft.world.level.block.entity.TickingBlockEntity ticker) {}

    /** The blocks of Soulshale's world send their own events (a placed piston moves by its placement). */
    @Override
    public void blockEvent(BlockPos pos, Block block, int b0, int b1) {}

    /**
     * Paper's {@code ServerLevel[<level name>]}, the name {@code CraftWorld.getName} gives: Mojang's
     * reads the level data the shadow level does not have (plugins log entities, whose text shows
     * their level).
     */
    @Override
    public String toString() {
        return "ServerLevel[" + ((org.bukkit.World) Nms.host().bukkitWorld(dimensionName)).getName() + "]";
    }

    @SuppressWarnings("unchecked")
    List<ServerPlayer> playerList() {
        return (List<ServerPlayer>) Fields.get(this, ServerLevel.class, "players");
    }

    /** The world's own rules in Soulshale, as Paper's per-world rules ({@link ShadowGameRules}). */
    @Override
    public net.minecraft.world.level.gamerules.GameRules getGameRules() {
        return gameRules;
    }

    /**
     * A placed player's touches ({@code Player.aiStep} in a bot plugin's {@code doTick}) find no
     * entity that reacts to a touch (items, orbs, arrows, slimes, pufferfish): Soulshale handles the
     * player's touches as every player's, and its mirror acts as its client, whose touches change
     * nothing. Otherwise both would take the same item.
     */
    @Override
    public List<net.minecraft.world.entity.Entity> getEntities(
            net.minecraft.world.entity.Entity except,
            net.minecraft.world.phys.AABB box,
            java.util.function.Predicate<? super net.minecraft.world.entity.Entity> predicate) {
        List<net.minecraft.world.entity.Entity> found = super.getEntities(except, box, predicate);
        if (predicate == net.minecraft.world.entity.EntitySelector.NO_SPECTATORS && FakePlayers.placed(except)) {
            found = new java.util.ArrayList<>(found);
            found.removeIf(e -> reactsToTouch(e.getClass()));
        }
        return found;
    }

    /** Whether an entity class reacts to a player's touch (overrides {@code playerTouch}). */
    static boolean reactsToTouch(Class<?> type) {
        return TOUCHED.get(type);
    }

    private static final ClassValue<Boolean> TOUCHED = new ClassValue<>() {
        @Override
        protected Boolean computeValue(Class<?> type) {
            try {
                return type.getMethod("playerTouch", net.minecraft.world.entity.player.Player.class)
                                .getDeclaringClass()
                        != net.minecraft.world.entity.Entity.class;
            } catch (NoSuchMethodException e) {
                return false;
            }
        }
    };

    @Override
    public int getSeaLevel() {
        return Nms.host().seaLevel(dimensionName);
    }

    @Override
    public int getNextEntityId() {
        return EntityIds.next();
    }

    /**
     * No vibrations: the shadow level's entities are not in Soulshale's world (a sit plugin's seat
     * that a player mounts posts {@code entity_mount} here).
     */
    @Override
    public void gameEvent(
            Holder<net.minecraft.world.level.gameevent.GameEvent> event,
            net.minecraft.world.phys.Vec3 pos,
            net.minecraft.world.level.gameevent.GameEvent.Context context) {}

    /**
     * Paper's {@code getChunkIfLoaded}: Soulshale's chunk when it is loaded ({@link ShadowChunk}),
     * else null. On a Netty event loop it is null: reading the chunk there would wait for the
     * world, and a network thread never waits (Geyser reads blocks for every move there).
     */
    public net.minecraft.world.level.chunk.LevelChunk getChunkIfLoaded(int x, int z) {
        if (networkThread()) {
            return null;
        }
        return ShadowChunk.of(this, x, z);
    }

    /** Whether the calling thread is a Netty event loop (not the server's): it never waits for a world. */
    static boolean networkThread() {
        return io.netty.util.internal.ThreadExecutorMap.currentExecutor() != null
                && !Nms.host().isServerThread();
    }

    /** How far Soulshale has loaded a chunk and what ticks in it. */
    FullChunkStatus chunkStatus(int x, int z) {
        return Nms.host().chunkStatus(dimensionName, x, z);
    }

    /** Whether entities at a position tick (EliteMobs, MythicMobs), as Soulshale ticks its chunk. */
    @Override
    public boolean isPositionEntityTicking(BlockPos pos) {
        return chunkStatus(pos.getX() >> 4, pos.getZ() >> 4) == FullChunkStatus.ENTITY_TICKING;
    }

    @Override
    public boolean shouldTickBlocksAt(long chunkKey) {
        return chunkStatus(ChunkPos.getX(chunkKey), ChunkPos.getZ(chunkKey)).isOrAfter(FullChunkStatus.BLOCK_TICKING);
    }

    /** As on Paper: whether the chunk's blocks tick. */
    @Override
    public boolean isPositionTickingWithEntitiesLoaded(long chunkKey) {
        return shouldTickBlocksAt(chunkKey);
    }

    /** Sends the block to the players near it; the paths of Soulshale's mobs follow its own blocks. */
    @Override
    public void sendBlockUpdated(BlockPos pos, BlockState old, BlockState current, int updateFlags) {
        getChunkSource().blockChanged(pos);
    }

    /** Saves Soulshale's world, as {@code World.save}. */
    @Override
    public void save(net.minecraft.util.ProgressListener progress, boolean flush, boolean noSave) {
        if (!noSave) {
            ((org.bukkit.World) Nms.host().bukkitWorld(dimensionName)).save(flush);
        }
    }

    /** Force-loads a chunk of Soulshale's world or ends it; whether that changed anything. */
    @Override
    public boolean setChunkForced(int chunkX, int chunkZ, boolean forced) {
        org.bukkit.World world = (org.bukkit.World) Nms.host().bukkitWorld(dimensionName);
        if (world.isChunkForceLoaded(chunkX, chunkZ) == forced) {
            return false;
        }
        world.setChunkForceLoaded(chunkX, chunkZ, forced);
        return true;
    }

    @Override
    public FeatureFlagSet enabledFeatures() {
        return Nms.features();
    }

    @Override
    public BlockState getBlockState(BlockPos pos) {
        if (!isInWorldBounds(pos)) {
            return Blocks.VOID_AIR.defaultBlockState();
        }
        int id = Nms.host().blockState(dimensionName, pos.getX(), pos.getY(), pos.getZ());
        return Block.BLOCK_STATE_REGISTRY.byIdOrThrow(id);
    }

    @Override
    public net.minecraft.world.level.material.FluidState getFluidState(BlockPos pos) {
        return getBlockState(pos).getFluidState();
    }

    /**
     * Collision checks (a sit plugin's seat, entity moves) read the server's blocks: the shadow
     * level has no chunks.
     */
    @Override
    public net.minecraft.world.level.BlockGetter getChunkForCollisions(int chunkX, int chunkZ) {
        ShadowLevel level = this;
        return new net.minecraft.world.level.BlockGetter() {
            @Override
            public net.minecraft.world.level.block.entity.BlockEntity getBlockEntity(BlockPos pos) {
                return level.getBlockEntity(pos);
            }

            @Override
            public BlockState getBlockState(BlockPos pos) {
                return level.getBlockState(pos);
            }

            @Override
            public net.minecraft.world.level.material.FluidState getFluidState(BlockPos pos) {
                return level.getFluidState(pos);
            }

            @Override
            public int getHeight() {
                return level.getHeight();
            }

            @Override
            public int getMinY() {
                return level.getMinY();
            }
        };
    }

    /** Paper refuses a removed entity without the log line Mojang's code writes (plugins load items without an item). */
    @Override
    public boolean addFreshEntity(net.minecraft.world.entity.Entity entity) {
        return !entity.isRemoved() && super.addFreshEntity(entity);
    }

    @Override
    public boolean addWithUUID(net.minecraft.world.entity.Entity entity) {
        return !entity.isRemoved() && super.addWithUUID(entity);
    }

    @Override
    public boolean setBlock(BlockPos pos, BlockState state, int updateFlags, int updateLimit) {
        if (!isInValidBounds(pos)) {
            return false;
        }
        int id = Block.BLOCK_STATE_REGISTRY.getIdOrThrow(state);
        return edits != null
                ? edits.host().setBlock(dimensionName, pos.getX(), pos.getY(), pos.getZ(), id, updateFlags)
                : Nms.host().setBlockState(dimensionName, pos.getX(), pos.getY(), pos.getZ(), id);
    }

    /**
     * A copy of the block entity at a position, made from Soulshale's data (NBT-API, map plugins);
     * {@code loadWithComponents} on it writes its data back ({@link PaperBridge#blockEntityLoaded}).
     */
    @Override
    public net.minecraft.world.level.block.entity.BlockEntity getBlockEntity(BlockPos pos) {
        if (!isInWorldBounds(pos)) {
            return null;
        }
        return Nms.host().readWorld(dimensionName, () -> readBlockEntity(pos));
    }

    private net.minecraft.world.level.block.entity.BlockEntity readBlockEntity(BlockPos pos) {
        BlockState state = getBlockState(pos);
        if (!state.hasBlockEntity()) {
            return null;
        }
        String snbt = Nms.host().blockEntity(dimensionName, pos.getX(), pos.getY(), pos.getZ());
        if (snbt == null) {
            throw new IllegalStateException("Missing block entity at " + pos);
        }
        try {
            return readBlockEntity(pos, state, net.minecraft.nbt.TagParser.parseCompoundFully(snbt));
        } catch (com.mojang.brigadier.exceptions.CommandSyntaxException e) {
            throw new IllegalStateException("Invalid block entity at " + pos, e);
        }
    }

    /** A block entity made from Soulshale's data of the one of the block {@code state} at a position. */
    net.minecraft.world.level.block.entity.BlockEntity readBlockEntity(
            BlockPos pos, BlockState state, net.minecraft.nbt.CompoundTag tag) {
        var entity = net.minecraft.world.level.block.entity.BlockEntity.loadStatic(
                pos.immutable(), state, tag, registryAccess());
        if (entity == null) {
            throw new IllegalStateException("Cannot load block entity at " + pos);
        }
        entity.setLevel(this);
        return entity;
    }

    /**
     * Writes a block entity's data to Soulshale's block entity at its position, all of it ({@link
     * ChunkEdits}). A server that only merges gets an empty {@code PublicBukkitValues} for a block
     * entity without persistent data, which removes Soulshale's.
     */
    void saveBlockEntity(net.minecraft.world.level.block.entity.BlockEntity entity) {
        if (edits != null) {
            edits.changed(entity);
            return;
        }
        BlockPos pos = entity.getBlockPos();
        var tag = entity.saveWithoutMetadata(registryAccess());
        if (!tag.contains(PaperBridge.BukkitValues.KEY)) {
            tag.put(PaperBridge.BukkitValues.KEY, new net.minecraft.nbt.CompoundTag());
        }
        if (!Nms.host().mergeBlockEntity(dimensionName, pos.getX(), pos.getY(), pos.getZ(), tag.toString())) {
            throw new IllegalStateException("Could not save block entity at " + pos);
        }
    }

    private volatile net.minecraft.world.level.border.WorldBorder border;

    /**
     * Soulshale's border of this world, as it is now (the shadow level has no saved data): one
     * object per level as on Paper, brought up to date on each call (map renderers ask for every
     * block, Pl3xMap).
     */
    @Override
    public net.minecraft.world.level.border.WorldBorder getWorldBorder() {
        var border = this.border;
        if (border == null) {
            border = new net.minecraft.world.level.border.WorldBorder();
            this.border = border;
        }
        double[] b = Nms.host().border(dimensionName);
        if (b != null && (border.getCenterX() != b[0] || border.getCenterZ() != b[1] || border.getSize() != b[2])) {
            border.setCenter(b[0], b[1]);
            border.setSize(b[2]);
        }
        return border;
    }

    @Override
    public long getGameTime() {
        return Nms.host().time(dimensionName)[0];
    }

    @Override
    public ServerScoreboard getScoreboard() {
        return getServer().getScoreboard();
    }
}

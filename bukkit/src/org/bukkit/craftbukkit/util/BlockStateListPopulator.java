// SPDX-License-Identifier: GPL-3.0-only
package org.bukkit.craftbukkit.util;

import org.openbukkit.NmsMode;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.particles.ParticleOptions;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.RandomSource;
import net.minecraft.world.DifficultyInstance;
import net.minecraft.world.attribute.EnvironmentAttributeReader;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.flag.FeatureFlagSet;
import net.minecraft.world.level.LevelAccessor;
import net.minecraft.world.level.ServerLevelAccessor;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeManager;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ChunkSource;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.level.entity.EntityTypeTest;
import net.minecraft.world.level.gameevent.GameEvent;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.storage.LevelData;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.ticks.LevelTickAccess;
import net.minecraft.world.ticks.ScheduledTick;
import net.minecraft.world.ticks.TickPriority;

/**
 * Compatibility implementation of CraftBukkit's {@code BlockStateListPopulator}: captures block
 * state writes made during world/tree generation so plugins can inspect or apply them as Bukkit
 * {@link org.bukkit.block.BlockState} snapshots.
 */
public class BlockStateListPopulator implements WorldGenLevel {
    private final LevelAccessor level;
    private final Map<BlockPos, BlockState> blocks = new LinkedHashMap<>();
    private final Map<BlockPos, org.bukkit.block.BlockState> snapshots = new LinkedHashMap<>();

    public BlockStateListPopulator(LevelAccessor world) {
        this.level = world;
    }

    public List<org.bukkit.block.BlockState> getList() {
        return new ArrayList<>(snapshots.values());
    }

    public List<org.bukkit.block.BlockState> getSnapshotBlocks() {
        return getList();
    }

    public Set<BlockPos> getBlocks() {
        return blocks.keySet();
    }

    public void updateList() {
        for (Map.Entry<BlockPos, BlockState> entry : blocks.entrySet()) {
            level.setBlock(entry.getKey(), entry.getValue(), 19);
        }
    }

    public void refreshTiles() {}

    @Override
    public BlockState getBlockState(BlockPos pos) {
        BlockState state = blocks.get(pos);
        return state != null ? state : level.getBlockState(pos);
    }

    @Override
    public FluidState getFluidState(BlockPos pos) {
        BlockState state = blocks.get(pos);
        return state != null ? state.getFluidState() : level.getFluidState(pos);
    }

    @Override
    public BlockEntity getBlockEntity(BlockPos pos) {
        return level.getBlockEntity(pos);
    }

    @Override
    public boolean setBlock(BlockPos pos, BlockState state, int flags, int recursionLeft) {
        BlockPos immutable = pos.immutable();
        blocks.put(immutable, state);
        org.bukkit.World bukkitWorld = org.bukkit.Bukkit.getWorld(
                org.bukkit.NamespacedKey.fromString(getLevel().dimension().identifier().toString()));
        if (bukkitWorld != null) {
            org.bukkit.block.BlockState bs = bukkitWorld.getBlockAt(immutable.getX(), immutable.getY(), immutable.getZ()).getState();
            bs.setBlockData(org.openbukkit.VBlockData.of(Block.getId(state)));
            snapshots.put(immutable, bs);
        }
        return true;
    }

    @Override
    public boolean removeBlock(BlockPos pos, boolean isMoving) {
        return setBlock(pos, Blocks.AIR.defaultBlockState(), 3, 512);
    }

    @Override
    public boolean destroyBlock(BlockPos pos, boolean dropBlock, Entity entity, int recursionLeft) {
        return setBlock(pos, Blocks.AIR.defaultBlockState(), 3, recursionLeft);
    }

    @Override
    public long getSeed() {
        if (level instanceof WorldGenLevel wgl) {
            return wgl.getSeed();
        }
        ServerLevel sl = getLevel();
        return sl != null ? sl.getSeed() : 0L;
    }

    @Override
    public ServerLevel getLevel() {
        if (level instanceof ServerLevelAccessor sla) {
            return sla.getLevel();
        }
        return null;
    }

    @Override
    public DifficultyInstance getCurrentDifficultyAt(BlockPos pos) {
        if (level instanceof ServerLevelAccessor sla) {
            return sla.getCurrentDifficultyAt(pos);
        }
        ServerLevel sl = getLevel();
        return sl != null ? sl.getCurrentDifficultyAt(pos) : null;
    }

    @Override
    public net.minecraft.world.level.lighting.LevelLightEngine getLightEngine() {
        return level.getLightEngine();
    }

    @Override
    public net.minecraft.world.level.border.WorldBorder getWorldBorder() {
        return level.getWorldBorder();
    }

    @Override
    public boolean isStateAtPosition(BlockPos pos, Predicate<BlockState> state) {
        return state.test(getBlockState(pos));
    }

    @Override
    public boolean isFluidAtPosition(BlockPos pos, Predicate<FluidState> state) {
        return state.test(getFluidState(pos));
    }

    @Override
    public <T extends BlockEntity> java.util.Optional<T> getBlockEntity(
            BlockPos pos, net.minecraft.world.level.block.entity.BlockEntityType<T> type) {
        return level.getBlockEntity(pos, type);
    }

    @Override
    public BlockPos getHeightmapPos(Heightmap.Types heightmap, BlockPos pos) {
        return level.getHeightmapPos(heightmap, pos);
    }

    @Override
    public long nextSubTickCount() {
        return level.nextSubTickCount();
    }

    @Override
    public LevelData getLevelData() {
        return level.getLevelData();
    }

    @Override
    public MinecraftServer getServer() {
        return level.getServer();
    }

    @Override
    public ChunkSource getChunkSource() {
        return level.getChunkSource();
    }

    @Override
    public RandomSource getRandom() {
        return level.getRandom();
    }

    @Override
    public void playSound(Entity entity, BlockPos pos, SoundEvent sound, SoundSource source, float volume, float pitch) {
        level.playSound(entity, pos, sound, source, volume, pitch);
    }

    @Override
    public void addParticle(ParticleOptions particle, double x, double y, double z, double xd, double yd, double zd) {
        level.addParticle(particle, x, y, z, xd, yd, zd);
    }

    @Override
    public void levelEvent(Entity entity, int type, BlockPos pos, int data) {
        level.levelEvent(entity, type, pos, data);
    }

    @Override
    public void gameEvent(Holder<GameEvent> event, Vec3 pos, GameEvent.Context context) {
        level.gameEvent(event, pos, context);
    }

    @Override
    public ChunkAccess getChunk(int x, int z, ChunkStatus status, boolean create) {
        return level.getChunk(x, z, status, create);
    }

    @Override
    public boolean hasChunk(int x, int z) {
        return level.hasChunk(x, z);
    }

    @Override
    public int getHeight(Heightmap.Types type, int x, int z) {
        return level.getHeight(type, x, z);
    }

    @Override
    public int getSkyDarken() {
        return level.getSkyDarken();
    }

    @Override
    public BiomeManager getBiomeManager() {
        return level.getBiomeManager();
    }

    @Override
    public Holder<Biome> getUncachedNoiseBiome(int x, int y, int z) {
        return level.getUncachedNoiseBiome(x, y, z);
    }

    @Override
    public boolean isClientSide() {
        return level.isClientSide();
    }

    @Override
    public int getSeaLevel() {
        return level.getSeaLevel();
    }

    @Override
    public DimensionType dimensionType() {
        return level.dimensionType();
    }

    @Override
    public RegistryAccess registryAccess() {
        return level.registryAccess();
    }

    @Override
    public FeatureFlagSet enabledFeatures() {
        return level.enabledFeatures();
    }

    @Override
    public EnvironmentAttributeReader environmentAttributes() {
        return level.environmentAttributes();
    }

    @Override
    public <T> ScheduledTick<T> createTick(BlockPos pos, T type, int delay, TickPriority priority) {
        return level.createTick(pos, type, delay, priority);
    }

    @Override
    public <T> ScheduledTick<T> createTick(BlockPos pos, T type, int delay) {
        return level.createTick(pos, type, delay);
    }

    @Override
    public LevelTickAccess<Block> getBlockTicks() {
        return level.getBlockTicks();
    }

    @Override
    public LevelTickAccess<Fluid> getFluidTicks() {
        return level.getFluidTicks();
    }

    @Override
    public List<Entity> getEntities(Entity except, AABB box, Predicate<? super Entity> predicate) {
        return level.getEntities(except, box, predicate);
    }

    @Override
    public <T extends Entity> List<T> getEntities(EntityTypeTest<Entity, T> typeTest, AABB box, Predicate<? super T> predicate) {
        return level.getEntities(typeTest, box, predicate);
    }

    @Override
    public List<? extends Player> players() {
        return level.players();
    }
}

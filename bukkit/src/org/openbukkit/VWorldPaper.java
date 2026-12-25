// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.JAVA_DOUBLE;
import static java.lang.foreign.ValueLayout.JAVA_INT;

import java.lang.foreign.MemorySegment;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.bukkit.HeightMap;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.block.Biome;
import org.bukkit.block.Block;
import org.bukkit.entity.LightningStrike;
import org.bukkit.entity.Player;
import org.bukkit.generator.BiomeProvider;
import org.bukkit.generator.WorldInfo;
import org.bukkit.plugin.Plugin;
import org.openbukkit.abi.SoulCore;
import org.openbukkit.abi.SoulWorlds;
import org.openbukkit.jvm.Native;

/**
 * World methods of #692 on top of {@link VWorld}: Paper's void damage, the block entity counts,
 * lightning targets and the world's persistent data from the server (worlds 1.8); the chunks in
 * use, height maps, empty snapshots, plugin messages to the world's players, the monster flag,
 * Spigot's lightning and Vanilla's biome provider from what the layer has.
 */
interface VWorldPaper extends World {
    private VWorld self() {
        return (VWorld) this;
    }

    // ----- Void damage (Paper's world settings)

    @Override
    default boolean isVoidDamageEnabled() {
        return NativeProps.worldNumber(this, SoulWorlds.WORLD_PROP_VOID_DAMAGE, "World.isVoidDamageEnabled") != 0;
    }

    @Override
    default void setVoidDamageEnabled(boolean enabled) {
        NativeProps.setWorld(
                this, SoulWorlds.WORLD_PROP_VOID_DAMAGE, () -> NativeProps.flag(enabled), "World.setVoidDamageEnabled");
    }

    @Override
    default float getVoidDamageAmount() {
        return (float)
                NativeProps.worldNumber(this, SoulWorlds.WORLD_PROP_VOID_DAMAGE_AMOUNT, "World.getVoidDamageAmount");
    }

    @Override
    default void setVoidDamageAmount(float amount) {
        NativeProps.setWorld(
                this,
                SoulWorlds.WORLD_PROP_VOID_DAMAGE_AMOUNT,
                () -> Api.floatValue(amount),
                "World.setVoidDamageAmount");
    }

    @Override
    default double getVoidDamageMinBuildHeightOffset() {
        return NativeProps.worldNumber(
                this, SoulWorlds.WORLD_PROP_VOID_DAMAGE_OFFSET, "World.getVoidDamageMinBuildHeightOffset");
    }

    @Override
    default void setVoidDamageMinBuildHeightOffset(double offset) {
        NativeProps.setWorld(
                this,
                SoulWorlds.WORLD_PROP_VOID_DAMAGE_OFFSET,
                () -> Api.floatValue(offset),
                "World.setVoidDamageMinBuildHeightOffset");
    }

    // ----- Block entities

    @Override
    default int getTileEntityCount() {
        return (int) NativeProps.worldNumber(this, SoulWorlds.WORLD_PROP_BLOCK_ENTITIES, "World.getTileEntityCount");
    }

    @Override
    default int getTickableTileEntityCount() {
        return (int) NativeProps.worldNumber(
                this, SoulWorlds.WORLD_PROP_TICKING_BLOCK_ENTITIES, "World.getTickableTileEntityCount");
    }

    // ----- Lightning

    /** {@code findLightningRod} ({@code rodOnly}) or {@code findLightningTargetAround}; null without a target. */
    private Location lightning(Location at, boolean rodOnly, String what) {
        VEntityKinds.notNull(at, "location");
        NativeProps.worlds(what);
        var s = Native.scratch();
        MemorySegment out = s.alloc(SoulCore.Value.SIZE);
        Ctx.check(
                SoulWorlds.lightning_target(
                        Ctx.current(),
                        s.world(Api.handle(self().id)),
                        s.pos(at.getBlockX(), at.getBlockY(), at.getBlockZ()),
                        rodOnly ? 1 : 0,
                        out),
                what);
        if (out.get(JAVA_INT, SoulCore.Value.tag) != SoulCore.VALUE_TAG_VEC3) {
            return null;
        }
        return new Location(
                this,
                out.get(JAVA_DOUBLE, SoulCore.Value.v + SoulCore.Vec3.x),
                out.get(JAVA_DOUBLE, SoulCore.Value.v + SoulCore.Vec3.y),
                out.get(JAVA_DOUBLE, SoulCore.Value.v + SoulCore.Vec3.z));
    }

    @Override
    default Location findLightningRod(Location location) {
        return lightning(location, true, "World.findLightningRod");
    }

    @Override
    default Location findLightningTarget(Location location) {
        PaperRefusals.POI.check();
        return lightning(location, false, "World.findLightningTarget");
    }

    /** Spigot's lightning: a silent bolt makes no thunder ({@code Entity.setSilent}, which the bolt's sounds check). */
    @Override
    default World.Spigot spigot() {
        World world = this;
        return new World.Spigot() {
            @Override
            public LightningStrike strikeLightning(Location loc, boolean isSilent) {
                LightningStrike bolt = world.strikeLightning(loc);
                bolt.setSilent(isSilent);
                return bolt;
            }

            @Override
            public LightningStrike strikeLightningEffect(Location loc, boolean isSilent) {
                LightningStrike bolt = world.strikeLightningEffect(loc);
                bolt.setSilent(isSilent);
                return bolt;
            }
        };
    }

    // ----- Persistent data

    @Override
    default org.bukkit.persistence.PersistentDataContainer getPersistentDataContainer() {
        return VStoredData.world(this);
    }

    // ----- Chunks

    /** As Paper's: whether the chunk is loaded. */
    @Override
    default boolean isChunkInUse(int x, int z) {
        return isChunkLoaded(x, z);
    }

    /** A snapshot of an empty chunk (air, full sky light) with the world's biomes there when asked for. */
    @Override
    default org.bukkit.ChunkSnapshot getEmptyChunkSnapshot(
            int x, int z, boolean includeBiome, boolean includeBiomeTempRain) {
        return VChunkSnapshot.empty(self(), x, z, includeBiome || includeBiomeTempRain);
    }

    // ----- Height maps

    /** Whether a block counts for a height map ({@code Heightmap.Types}' predicates). */
    private static boolean inHeightMap(HeightMap heightMap, int state) {
        org.bukkit.Material type = Materials.of(state);
        // `BlockState.blocksMotion`: solid, but not cobwebs and bamboo saplings.
        boolean motion =
                type.isSolid() && type != org.bukkit.Material.COBWEB && type != org.bukkit.Material.BAMBOO_SAPLING;
        return switch (heightMap) {
            case WORLD_SURFACE, WORLD_SURFACE_WG -> !type.isAir();
            case OCEAN_FLOOR, OCEAN_FLOOR_WG -> motion;
            case MOTION_BLOCKING -> motion || fluid(type, state);
            case MOTION_BLOCKING_NO_LEAVES -> (motion || fluid(type, state)) && !org.bukkit.Tag.LEAVES.isTagged(type);
        };
    }

    /** Whether a block holds a fluid (a fluid block, a bubble column or a waterlogged block). */
    private static boolean fluid(org.bukkit.Material type, int state) {
        if (type == org.bukkit.Material.WATER
                || type == org.bukkit.Material.LAVA
                || type == org.bukkit.Material.BUBBLE_COLUMN) {
            return true;
        }
        String name = NativeAccess.stateName(state);
        return name != null && name.contains("waterlogged=true");
    }

    @Override
    default int getHighestBlockYAt(int x, int z, HeightMap heightMap) {
        java.util.Objects.requireNonNull(heightMap, "heightMap");
        int map = switch (heightMap) {
            case WORLD_SURFACE -> org.openbukkit.abi.SoulBlocks.HEIGHTMAP_WORLD_SURFACE;
            case OCEAN_FLOOR -> org.openbukkit.abi.SoulBlocks.HEIGHTMAP_OCEAN_FLOOR;
            case MOTION_BLOCKING -> org.openbukkit.abi.SoulBlocks.HEIGHTMAP_MOTION_BLOCKING;
            case MOTION_BLOCKING_NO_LEAVES -> org.openbukkit.abi.SoulBlocks.HEIGHTMAP_MOTION_BLOCKING_NO_LEAVES;
            // the worldgen maps are no live ones: found by their rule below
            default -> -1;
        };
        int height = map < 0 ? Integer.MIN_VALUE : NativeBatch.height(this, x, z, map);
        if (height != Integer.MIN_VALUE) {
            return height - 1;
        }
        for (int y = getMaxHeight() - 1; y >= getMinHeight(); y--) {
            int state = NativeAccess.state(this, x, y, z);
            if (state < 0) throw new IllegalArgumentException("Column outside world bounds");
            if (inHeightMap(heightMap, state)) {
                return y;
            }
        }
        return getMinHeight() - 1;
    }

    @Override
    default int getHighestBlockYAt(Location location, HeightMap heightMap) {
        return getHighestBlockYAt(location.getBlockX(), location.getBlockZ(), heightMap);
    }

    @Override
    default Block getHighestBlockAt(int x, int z, HeightMap heightMap) {
        return getBlockAt(x, getHighestBlockYAt(x, z, heightMap), z);
    }

    @Override
    default Block getHighestBlockAt(Location location, HeightMap heightMap) {
        return getHighestBlockAt(location.getBlockX(), location.getBlockZ(), heightMap);
    }

    // ----- Plugin messages (to the world's players, as Paper's World does)

    @Override
    default void sendPluginMessage(Plugin source, String channel, byte[] message) {
        VPlayer.validateOutgoing(source, channel, message);
        String id = org.bukkit.plugin.messaging.StandardMessenger.validateAndCorrectChannel(channel);
        for (Player p : getPlayers()) {
            if (p instanceof VPlayer v) {
                v.sendPayload(id, message);
            }
        }
    }

    @Override
    default Set<String> getListeningPluginChannels() {
        Set<String> out = new java.util.HashSet<>();
        for (Player p : getPlayers()) {
            out.addAll(p.getListeningPluginChannels());
        }
        return out;
    }

    // ----- Spawning and biomes

    @Override
    default void setAllowMonsterSpawning(boolean allow) {
        setSpawnFlags(allow, getAllowAnimals());
    }

    /**
     * Vanilla's biome source of this world: the noise biome at a position ({@code /locate biome}
     * at the position itself) and the biomes of the dimension's tag ({@code is_overworld},
     * {@code is_nether}, {@code is_end}).
     */
    @Override
    default BiomeProvider vanillaBiomeProvider() {
        VWorld world = self();
        return new BiomeProvider() {
            @Override
            public Biome getBiome(WorldInfo info, int x, int y, int z) {
                Biome[] all = org.bukkit.Registry.BIOME.stream().toArray(Biome[]::new);
                var hit = world.locateNearestBiome(new Location(world, x, y, z), 0, 1, 1, all);
                if (hit == null) {
                    throw new IllegalStateException("The biome source has no biome at " + x + ", " + y + ", " + z);
                }
                return hit.getBiome();
            }

            @Override
            public List<Biome> getBiomes(WorldInfo info) {
                String tag = switch (world.typeEnvironment()) {
                    case NETHER -> "is_nether";
                    case THE_END -> "is_end";
                    default -> "is_overworld";
                };
                List<Biome> out = new ArrayList<>();
                MemorySegment registry = Native.scratch().str("minecraft:worldgen/biome");
                MemorySegment name = Native.scratchKept().str("minecraft:" + tag);
                List<String> keys = Native.strings(
                        sink -> org.openbukkit.abi.SoulData.tag_entries(Native.plugin, registry, name, sink));
                if (keys != null) {
                    for (String k : keys) {
                        Biome b = org.bukkit.Registry.BIOME.get(org.bukkit.NamespacedKey.fromString(k));
                        if (b != null) {
                            out.add(b);
                        }
                    }
                }
                return out;
            }
        };
    }
}

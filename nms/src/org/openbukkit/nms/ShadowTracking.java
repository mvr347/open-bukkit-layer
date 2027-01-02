// SPDX-License-Identifier: Apache-2.0
package org.openbukkit.nms;

import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import java.lang.reflect.Constructor;
import java.util.Set;
import java.util.UUID;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerPlayerConnection;
import net.minecraft.util.debug.LevelDebugSynchronizers;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.UpdateInterval;

/**
 * Entity trackers of the shadow levels as plugins read them
 * ({@code level.getChunkSource().chunkMap.entityMap.get(id)}, e.g. LibsDisguises and Citizens
 * refreshing who sees an entity): each lookup builds a fresh {@code ChunkMap.TrackedEntity} for
 * the mirror of a Soulshale entity, its {@code seenBy} the connections of the players Soulshale
 * shows the entity to ({@link NmsHost#viewers}). Pairing packets a plugin triggers
 * ({@code removePlayer}, {@code updatePlayer}) go out through those players' connections. Nothing
 * is kept between lookups; without NMS mode none of this exists. The chunk source itself is a
 * {@link ShadowChunkCache}.
 */
public final class ShadowTracking {
    private ShadowTracking() {}

    /** The view distance the shadow trackers assume: Soulshale has already chosen the viewers. */
    private static final int VIEW_DISTANCE = 32;

    private static final Class<?> TRACKED;
    private static final Constructor<?> NEW_TRACKED;

    static {
        try {
            TRACKED = Class.forName("net.minecraft.server.level.ChunkMap$TrackedEntity");
            NEW_TRACKED = TRACKED.getDeclaredConstructor(
                    ChunkMap.class, Entity.class, int.class, UpdateInterval.class, boolean.class);
            NEW_TRACKED.setAccessible(true);
        } catch (ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    /** Gives a new shadow level its chunk source shell with the trackers and silent debug synchronizers. */
    static void install(ShadowLevel level) {
        ShadowChunkMap map = Fields.allocate(ShadowChunkMap.class);
        Fields.set(map, ChunkMap.class, "level", level);
        Fields.setInt(map, ChunkMap.class, "serverViewDistance", VIEW_DISTANCE);
        Fields.set(map, ChunkMap.class, "entityMap", new Trackers(map, level));
        ServerChunkCache cache = Fields.allocate(ShadowChunkCache.class);
        Fields.set(cache, ServerChunkCache.class, "chunkMap", map);
        Fields.set(cache, ServerChunkCache.class, "level", level);
        ShadowLightEngine light = ShadowLightEngine.create(level);
        Fields.set(cache, ServerChunkCache.class, "lightEngine", light);
        Fields.set(map, ChunkMap.class, "lightEngine", light);
        Fields.set(map, ChunkMap.class, "poiManager", ShadowPoiManager.create(level));
        Fields.set(level, ServerLevel.class, "chunkSource", cache);
        LevelDebugSynchronizers debug = Fields.allocate(LevelDebugSynchronizers.class);
        Fields.set(debug, LevelDebugSynchronizers.class, "level", level);
        Fields.set(debug, LevelDebugSynchronizers.class, "sleeping", Boolean.TRUE);
        Fields.set(level, ServerLevel.class, "debugSynchronizers", debug);
    }

    /** {@code ChunkMap.entityMap} of a shadow level: a tracker per lookup, none stored. */
    public static final class Trackers extends Int2ObjectOpenHashMap<Object> {
        private final transient ChunkMap map;
        private final transient ShadowLevel level;

        Trackers(ChunkMap map, ShadowLevel level) {
            this.map = map;
            this.level = level;
        }

        @Override
        public Object get(int id) {
            Entity entity = level.getEntity(id);
            if (entity == null || entity.level() != level) {
                return null;
            }
            EntityType<?> type = entity.getType();
            UpdateInterval interval =
                    type.hasUpdateInterval() ? UpdateInterval.periodic(type.updateInterval()) : UpdateInterval.NEVER;
            Object tracked;
            try {
                tracked = NEW_TRACKED.newInstance(
                        map, entity, type.clientTrackingRange() * 16, interval, type.trackDeltas());
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException("cannot track " + type, e);
            }
            @SuppressWarnings("unchecked")
            Set<ServerPlayerConnection> seenBy = (Set<ServerPlayerConnection>) Fields.get(tracked, TRACKED, "seenBy");
            for (UUID viewer : Nms.host().viewers(level.dimensionName(), entity.getUUID())) {
                ServerPlayer player = Mirrors.player(viewer);
                if (player != null && player != entity) {
                    Fields.setInt(player, ServerPlayer.class, "requestedViewDistance", VIEW_DISTANCE);
                    seenBy.add(player.connection);
                }
            }
            return tracked;
        }

        @Override
        public boolean containsKey(int id) {
            return get(id) != null;
        }
    }
}

// SPDX-License-Identifier: Apache-2.0
package org.openbukkit.nms;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.FullChunkStatus;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.decoration.HangingEntity;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.entity.EntityInLevelCallback;
import net.minecraft.world.level.entity.PersistentEntitySectionManager;
import net.minecraft.world.level.storage.TagValueOutput;
import net.minecraft.world.phys.AABB;

/**
 * {@code ServerLevel.entityManager} of a shadow level, created without its constructor (its
 * entity getter is {@link ShadowEntities}): an entity
 * a plugin adds ({@code addFreshEntity}, or {@code entityManager.addNewEntity} directly like a sit
 * plugin's seat) is spawned in Soulshale's world with its data, vehicle and riders, and the plugin's object
 * becomes the mirror of the new entity (and its Bukkit object, {@link NmsHost#adopted}, the new
 * entity's); removing it removes Soulshale's. Players are not added.
 */
public final class ShadowEntityManager extends PersistentEntitySectionManager<Entity> {
    private ShadowEntityManager() {
        super(null, null, null);
        throw new AssertionError("allocated, never constructed");
    }

    private ShadowLevel level;

    static ShadowEntityManager create(ShadowLevel level) {
        ShadowEntityManager manager = Fields.allocate(ShadowEntityManager.class);
        manager.level = level;
        return manager;
    }

    @Override
    public boolean addNewEntity(Entity entity) {
        if (entity instanceof ServerPlayer
                || entity.isRemoved()
                || entity.level() != level
                || isLoaded(entity.getUUID())) {
            return false;
        }
        TagValueOutput out = TagValueOutput.createWithContext(ProblemReporter.DISCARDING, level.registryAccess());
        entity.saveWithoutId(out);
        CompoundTag tag = out.buildResult();
        tag.remove("Pos");
        tag.remove("Passengers");
        String type = EntityType.getKey(entity.getType()).toString();
        float yaw = entity.getYRot();
        float pitch = entity.getXRot();
        NmsHost.Entity info = Nms.host()
                .spawnEntity(level.dimensionName(), type, entity.getX(), entity.getY(), entity.getZ(), tag.toString());
        if (info == null) {
            return false;
        }
        EntityHost host = entity instanceof HangingEntity ? Nms.host().entityData() : null;
        if (host != null && host.owned()) {
            // The server's load turned it to its direction; Mojang's code adds it as the plugin turned it.
            host.move(info.uuid(), false, info.x(), info.y(), info.z(), yaw, pitch);
        }
        // Seated on an entity of the world first (a sit plugin's seat on a player's head).
        Entity vehicle = entity.getVehicle();
        if (vehicle != null && Mirrors.isMirror(vehicle) && !Nms.host().mount(info.uuid(), Mirrors.info(vehicle))) {
            Nms.host().removeEntity(info.uuid());
            return false;
        }
        for (Entity rider : entity.getPassengers()) {
            // One that is not in the world yet mounts when it is added itself.
            if (Mirrors.isMirror(rider) && !Nms.host().mount(rider.getUUID(), info)) {
                Nms.host().removeEntity(info.uuid());
                return false;
            }
        }
        Mirrors.adopt(entity, info);
        watch(entity);
        Nms.host().adopted(entity);
        return true;
    }

    @Override
    public boolean isLoaded(UUID uuid) {
        return level.getEntity(uuid) != null;
    }

    /** The mirrors of the entities in a chunk. */
    List<Entity> inChunk(ChunkPos pos) {
        AABB chunk = new AABB(
                pos.getMinBlockX(),
                level.getMinY(),
                pos.getMinBlockZ(),
                pos.getMaxBlockX() + 1,
                level.getMaxY() + 1,
                pos.getMaxBlockZ() + 1);
        List<Entity> found = new ArrayList<>();
        getEntityGetter().get(chunk, e -> {
            if (e.chunkPosition().equals(pos)) {
                found.add(e);
            }
        });
        return found;
    }

    /** Whether entities at a position tick: as Soulshale ticks its chunk. */
    @Override
    public boolean canPositionTick(BlockPos pos) {
        return canPositionTick(ChunkPos.containing(pos));
    }

    @Override
    public boolean canPositionTick(ChunkPos pos) {
        return level.chunkStatus(pos.x(), pos.z()) == FullChunkStatus.ENTITY_TICKING;
    }

    @Override
    public boolean isTicking(ChunkPos pos) {
        return canPositionTick(pos);
    }

    @Override
    public boolean areEntitiesLoaded(long chunkKey) {
        return Nms.host().entitiesLoaded(level.dimensionName(), ChunkPos.getX(chunkKey), ChunkPos.getZ(chunkKey));
    }

    /** Removing a mirror removes Soulshale's entity. */
    static void watch(Entity mirror) {
        mirror.setLevelCallback(new Callback(mirror, mirror.getUUID()));
    }

    /** The plugin removed the entity: Soulshale's goes too. */
    private record Callback(Entity entity, UUID uuid) implements EntityInLevelCallback {
        @Override
        public void onMove() {}

        @Override
        public void onRemove(Entity.RemovalReason reason) {
            if (Mirrors.byUuid(uuid) != entity) {
                return;
            }
            try {
                Nms.host().removeEntity(uuid);
            } catch (RuntimeException failure) {
                // Entity.setRemoved marks the mirror before notifying its level.
                Fields.set(entity, Entity.class, "removalReason", null);
                throw failure;
            }
        }
    }
}

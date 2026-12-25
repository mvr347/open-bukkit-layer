// SPDX-License-Identifier: Apache-2.0
package org.openbukkit.nms;

import java.util.UUID;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.level.entity.EntityInLevelCallback;
import net.minecraft.world.level.entity.PersistentEntitySectionManager;
import net.minecraft.world.level.storage.TagValueOutput;

/**
 * {@code ServerLevel.entityManager} of a shadow level, created without its constructor (its
 * entity getter is {@link ShadowEntities}): an entity
 * a plugin adds ({@code addFreshEntity}, or {@code entityManager.addNewEntity} directly like a sit
 * plugin's seat) is spawned in Soulshale's world with its data, vehicle and riders, and the plugin's object
 * becomes the mirror of the new entity (and its Bukkit object, {@link NmsHost#adopted}, the new
 * entity's); removing it removes Soulshale's. Players are not added.
 */
final class ShadowEntityManager extends PersistentEntitySectionManager<Entity> {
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
        NmsHost.Entity info = Nms.host()
                .spawnEntity(level.dimensionName(), type, entity.getX(), entity.getY(), entity.getZ(), tag.toString());
        if (info == null) {
            return false;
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

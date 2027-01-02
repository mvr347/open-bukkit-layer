// SPDX-License-Identifier: Apache-2.0
package org.openbukkit.nms;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.AbortableIterationConsumer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.entity.EntityTypeTest;
import net.minecraft.world.level.entity.LevelEntityGetter;
import net.minecraft.world.level.entity.PersistentEntitySectionManager;
import net.minecraft.world.phys.AABB;

/**
 * The entities of a shadow level as plugins and Mojang's code list them
 * ({@code level.entityManager.getEntityGetter()}, {@code ServerLevel.getEntities()}): the mirrors
 * of Soulshale's entities in that world.
 */
public final class ShadowEntities implements LevelEntityGetter<Entity> {
    private final ShadowLevel level;

    private ShadowEntities(ShadowLevel level) {
        this.level = level;
    }

    /** Gives a new shadow level its entity manager shell whose getter is this. */
    static void install(ShadowLevel level) {
        PersistentEntitySectionManager<?> manager = ShadowEntityManager.create(level);
        Fields.set(manager, PersistentEntitySectionManager.class, "entityGetter", new ShadowEntities(level));
        Fields.set(level, ServerLevel.class, "entityManager", manager);
    }

    /**
     * The entity the layer knows in this world, for a packet listener on a network thread: Paper's
     * lookup answers there without waiting for the world, and waiting could stall the world on it.
     */
    private Entity here(Entity e) {
        return e != null && e.level() == level ? e : null;
    }

    @Override
    public Entity get(int id) {
        Entity known = Mirrors.byNetworkId(id);
        if (!Nms.host().mayWaitForWorld()) {
            return here(known);
        }
        if (known != null) {
            Entity current = get(known.getUUID());
            return current != null && current.getId() == id ? current : null;
        }
        String dimension = level.dimensionName();
        return Nms.host().readWorld(dimension, () -> asked((Entity) Nms.host().entity(dimension, id)));
    }

    @Override
    public Entity get(UUID id) {
        if (!Nms.host().mayWaitForWorld()) {
            return here(Mirrors.byUuid(id));
        }
        String dimension = level.dimensionName();
        return Nms.host().readWorld(dimension, () -> asked((Entity) Nms.host().entity(dimension, id)));
    }

    private static Entity asked(Entity e) {
        if (e != null) {
            EntityEdits.asked(e);
        }
        return e;
    }

    @Override
    public Iterable<Entity> getAll() {
        return list(null);
    }

    /** The world's entities, or those near a box (Soulshale finds them: no mirror is made for the others). */
    private List<Entity> list(AABB bb) {
        String dimension = level.dimensionName();
        List<Object> all = Nms.host()
                .readWorld(
                        dimension,
                        () -> Nms.host()
                                .entities(
                                        dimension,
                                        bb == null
                                                ? null
                                                : new double[] {bb.minX, bb.minY, bb.minZ, bb.maxX, bb.maxY, bb.maxZ}));
        List<Entity> out = new ArrayList<>(all.size());
        for (Object e : all) {
            out.add((Entity) e);
        }
        return out;
    }

    @Override
    public <U extends Entity> void get(EntityTypeTest<Entity, U> type, AbortableIterationConsumer<U> consumer) {
        for (Entity e : getAll()) {
            U u = type.tryCast(e);
            if (u != null && consumer.accept(u).shouldAbort()) {
                return;
            }
        }
    }

    @Override
    public void get(AABB bb, Consumer<Entity> output) {
        for (Entity e : list(bb)) {
            if (e.getBoundingBox().intersects(bb)) {
                output.accept(e);
            }
        }
    }

    @Override
    public <U extends Entity> void get(
            EntityTypeTest<Entity, U> type, AABB bb, AbortableIterationConsumer<U> consumer) {
        for (Entity e : list(bb)) {
            U u = type.tryCast(e);
            if (u != null
                    && e.getBoundingBox().intersects(bb)
                    && consumer.accept(u).shouldAbort()) {
                return;
            }
        }
    }
}

// SPDX-License-Identifier: Apache-2.0
package org.openbukkit.nms;

import java.util.List;
import java.util.UUID;

/**
 * Soulshale's entities as their mirrors read and change them ({@link EntityEdits}): whole data,
 * place and riding. Implemented by the API layer on the plugin ABI; only on the thread that runs
 * the callback.
 */
public interface EntityHost extends EditHost {
    /** What the entity rides; null for nothing or an entity that is gone. */
    UUID vehicle(UUID entity);

    /** What rides the entity, in its order. */
    List<UUID> passengers(UUID entity);

    /** Takes the entity off its vehicle. */
    void dismount(UUID entity);

    /**
     * Shows entities that only clients know, by their network ids, as passengers of the entity to
     * everyone who sees it, now and later; none ends it. False when the server cannot.
     */
    boolean showPassengers(UUID entity, int[] networkIds);

    /** How many of {@link #showPassengers} the entity has: 0 once they ended with it, -1 when unknown. */
    int shownPassengers(UUID entity);

    /** The entity's whole data ({@code Entity.saveWithoutId}) as binary NBT; null when it is gone. */
    byte[] data(UUID entity);

    /** Loads binary NBT as the entity's whole data ({@code Entity.load}). */
    void load(UUID entity, byte[] nbt);

    /** Merges binary NBT into the entity's data. */
    void merge(UUID entity, byte[] nbt);

    /**
     * Puts the entity to a rotation and, with {@code position}, a place in its world, without an
     * event and keeping its motion; one that rides stays on its vehicle.
     */
    void move(UUID entity, boolean position, double x, double y, double z, float yaw, float pitch);

    /** Turns the head of a living entity. */
    void turnHead(UUID entity, float yaw);

    /** Turns the body of a living entity. */
    void turnBody(UUID entity, float yaw);
}

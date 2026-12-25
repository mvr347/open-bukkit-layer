// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit.compat.citizens;

import java.util.ArrayList;
import java.util.List;
import net.citizensnpcs.api.ai.NavigatorParameters;
import net.citizensnpcs.api.ai.event.CancelReason;
import net.citizensnpcs.npc.ai.MCNavigationStrategy;
import net.citizensnpcs.npc.ai.MCTargetStrategy;
import org.bukkit.Location;
import org.bukkit.entity.Entity;
import org.bukkit.util.Vector;
import org.openbukkit.Npcs;
import org.openbukkit.abi.*;

/**
 * Citizens' "Minecraft" navigation on Soulshale's pathfinding ({@code mob_navigate}): the NPC
 * walks with its own navigation, move control and physics, as a mob does.
 */
final class Navigators {
    private Navigators() {}

    /** Ticks between two new paths to a moving target. */
    private static final int REPATH_TICKS = 10;

    /** Ticks a walk tries to find its first path before it gives up. */
    private static final int RETRY_TICKS = 20;

    /** Walking to a point (or along points: to the last one). */
    static final class ToPoint implements MCNavigationStrategy.MCNavigator {
        private final Entity entity;
        private final Location dest;
        private final NavigatorParameters params;
        private boolean started;
        private int tries;
        private CancelReason cancel;

        ToPoint(Entity entity, Location dest, NavigatorParameters params) {
            this.entity = entity;
            this.dest = dest;
            this.params = params;
        }

        @Override
        public CancelReason getCancelReason() {
            return cancel;
        }

        @Override
        public Iterable<Vector> getPath() {
            return List.of(dest.toVector());
        }

        @Override
        public void stop() {
            Npcs.navigate(entity, dest.getX(), dest.getY(), dest.getZ(), 0);
        }

        @Override
        public boolean update() {
            if (!started) {
                started = true;
                boolean ok = Npcs.navigate(entity, dest.getX(), dest.getY(), dest.getZ(), speed(entity, params));
                if (!ok) {
                    // No path while the NPC is in the air (just spawned or respawned): try again.
                    started = false;
                    if (++tries >= RETRY_TICKS) {
                        cancel = CancelReason.STUCK;
                        return true;
                    }
                }
                return false;
            }
            double nav = Npcs.get(entity, SoulEntities.PROP_NAVIGATING);
            return nav == 0;
        }
    }

    /** The points of a path: the NPC walks to the last one. */
    static Location last(Entity entity, Iterable<Vector> path) {
        List<Vector> points = new ArrayList<>();
        path.forEach(points::add);
        Vector v = points.isEmpty() ? entity.getLocation().toVector() : points.get(points.size() - 1);
        return v.toLocation(entity.getWorld());
    }

    /**
     * The speed modifier of Citizens' parameters for Soulshale's navigation: Citizens' speed is
     * the movement speed itself (its base speed is the entity's {@code movement_speed}).
     */
    static double speed(Entity entity, NavigatorParameters params) {
        float s = params.speed();
        return s <= 0 ? 1.0 : Bridge.modifier(entity, s);
    }

    /** Following an entity: a new path to it every {@value #REPATH_TICKS} ticks. */
    static final class ToEntity implements MCTargetStrategy.TargetNavigator {
        private final Entity entity;
        private final Entity target;
        private final NavigatorParameters params;
        private int ticks;

        ToEntity(Entity entity, Entity target, NavigatorParameters params) {
            this.entity = entity;
            this.target = target;
            this.params = params;
        }

        @Override
        public Location getCurrentDestination() {
            return target.getLocation();
        }

        @Override
        public Iterable<Vector> getPath() {
            return List.of(target.getLocation().toVector());
        }

        @Override
        public void setPath() {
            Location to = target.getLocation();
            boolean ok = Npcs.navigate(entity, to.getX(), to.getY(), to.getZ(), speed(entity, params));
            ticks = 0;
        }

        @Override
        public void stop() {
            Location at = entity.getLocation();
            Npcs.navigate(entity, at.getX(), at.getY(), at.getZ(), 0);
        }

        @Override
        public void update() {
            if (++ticks >= REPATH_TICKS || Npcs.get(entity, SoulEntities.PROP_NAVIGATING) == 0) {
                setPath();
            }
        }
    }
}

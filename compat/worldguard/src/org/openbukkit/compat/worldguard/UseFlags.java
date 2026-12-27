// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit.compat.worldguard;

import com.sk89q.worldguard.bukkit.util.Materials;
import com.sk89q.worldguard.protection.flags.Flags;
import com.sk89q.worldguard.protection.flags.StateFlag;
import org.bukkit.Material;
import org.bukkit.entity.Allay;
import org.bukkit.entity.Ambient;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.Boat;
import org.bukkit.entity.Creature;
import org.bukkit.entity.EnderCrystal;
import org.bukkit.entity.Enemy;
import org.bukkit.entity.Hanging;
import org.bukkit.entity.ItemFrame;
import org.bukkit.entity.Minecart;
import org.bukkit.entity.NPC;
import org.bukkit.entity.Player;
import org.bukkit.entity.Steerable;
import org.bukkit.entity.Vehicle;
import org.bukkit.inventory.InventoryHolder;

/**
 * Which flags decide whether a player may use a block or an entity, or hurt an entity: those
 * WorldGuard asks for when the player does it. Where that also depends on something the question
 * does not tell (an item frame's content, a pig's saddle), every possible case must be allowed.
 */
final class UseFlags {
    private UseFlags() {}

    /** Whether a player may build at the place, as the flags say where they are set. */
    interface Build {
        boolean allows(StateFlag... flags);
    }

    /** Whether a player may use a block; null for one that is not named. */
    static boolean usesBlock(Build build, Material block) {
        if (block == null) {
            return build.allows(Flags.INTERACT);
        }
        if (Materials.isConsideredBuildingIfUsed(block)) {
            return build.allows();
        }
        if (Materials.isInventoryBlock(block)) {
            return build.allows(Flags.CHEST_ACCESS);
        }
        if (Materials.isAnvil(block)) {
            return build.allows(Flags.USE_ANVIL);
        }
        if (Materials.isBed(block)) {
            return build.allows(Flags.INTERACT, Flags.SLEEP);
        }
        if (block == Material.RESPAWN_ANCHOR) {
            return build.allows(Flags.INTERACT, Flags.RESPAWN_ANCHORS);
        }
        if (block == Material.TNT) {
            return build.allows(Flags.INTERACT, Flags.TNT);
        }
        return Materials.isUseFlagApplicable(block)
                ? build.allows(Flags.INTERACT, Flags.USE)
                : build.allows(Flags.INTERACT);
    }

    /** Whether a player may use an entity of a class; {@code npc}: a plugin's character. */
    static boolean usesEntity(Build build, Class<?> kind, boolean npc) {
        if (npc || is(kind, NPC.class) || unprotected(kind)) {
            return true;
        }
        if (isBuilding(kind)) {
            // Turning the item of a frame has its own flag, opening a minecart that of containers.
            return build.allows()
                    && (!is(kind, ItemFrame.class) || build.allows(Flags.ITEM_FRAME_ROTATE))
                    && (!is(kind, Minecart.class) || build.allows(Flags.CHEST_ACCESS));
        }
        if (is(kind, Steerable.class)) {
            // Ridden only with a saddle.
            return build.allows(Flags.INTERACT) && build.allows(Flags.RIDE, Flags.INTERACT);
        }
        return is(kind, Vehicle.class) ? build.allows(Flags.RIDE, Flags.INTERACT) : build.allows(Flags.INTERACT);
    }

    /** Whether hurting an entity of a class (null: unknown) is PvP. */
    static boolean isPlayer(Class<?> kind) {
        return kind != null && is(kind, Player.class);
    }

    /**
     * Whether a player may hurt an entity of a class that is no player's: always a hostile or
     * ambient one, others by the flag of their kind. An unknown one (null) counts as an animal.
     */
    static boolean hurts(Build build, Class<?> kind) {
        if (kind == null) {
            return build.allows(Flags.DAMAGE_ANIMALS);
        }
        if (unprotected(kind)) {
            return true;
        }
        if (is(kind, Boat.class) || is(kind, Minecart.class)) {
            return build.allows(Flags.DESTROY_VEHICLE);
        }
        if (isBuilding(kind)) {
            return build.allows();
        }
        return build.allows(is(kind, Creature.class) ? Flags.DAMAGE_ANIMALS : Flags.INTERACT);
    }

    /** Monsters and bats: no region protects them from players. */
    private static boolean unprotected(Class<?> kind) {
        return is(kind, Enemy.class) || is(kind, Ambient.class);
    }

    /** Entities that count as a part of what is built. */
    private static boolean isBuilding(Class<?> kind) {
        return is(kind, Hanging.class)
                || is(kind, ArmorStand.class)
                || is(kind, EnderCrystal.class)
                || is(kind, Allay.class)
                || is(kind, Minecart.class) && is(kind, InventoryHolder.class);
    }

    private static boolean is(Class<?> kind, Class<?> of) {
        return of.isAssignableFrom(kind);
    }
}

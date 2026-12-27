// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit.compat.worldguard;

import com.sk89q.worldguard.protection.flags.Flags;
import com.sk89q.worldguard.protection.flags.StateFlag;
import java.lang.reflect.Proxy;
import java.util.List;
import java.util.Set;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Server;
import org.bukkit.Tag;
import org.bukkit.entity.EntityType;

/** The flags WorldGuard's answer to native plugins depends on, without a server (scripts/check.sh). */
public final class UseFlagsTest {
    private UseFlagsTest() {}

    /** The flags of a region of others: those that are allowed; the other ones and building are not. */
    private static UseFlags.Build allowed(StateFlag... set) {
        return flags -> List.of(set).stream().anyMatch(List.of(flags)::contains);
    }

    private static void block(Material block, StateFlag opens) {
        check(UseFlags.usesBlock(allowed(opens), block), block + " is used where " + opens.getName() + " is allowed");
        check(!UseFlags.usesBlock(allowed(), block), block + " is not used where nothing is allowed");
    }

    private static boolean uses(EntityType type, StateFlag... set) {
        return UseFlags.usesEntity(allowed(set), type.getEntityClass(), false);
    }

    private static boolean hurts(EntityType type, StateFlag... set) {
        return UseFlags.hurts(allowed(set), type == null ? null : type.getEntityClass());
    }

    public static void main(String[] args) throws ReflectiveOperationException {
        Object server = Proxy.newProxyInstance(
                UseFlagsTest.class.getClassLoader(),
                new Class<?>[] {Server.class},
                (self, method, with) ->
                        method.getName().equals("getTag") ? new TestTag((NamespacedKey) with[1]) : null);
        // Not Bukkit.setServer: it logs the version, which only the layer knows.
        var field = Bukkit.class.getDeclaredField("server");
        field.setAccessible(true);
        field.set(null, server);

        block(Material.CHEST, Flags.CHEST_ACCESS);
        check(!UseFlags.usesBlock(allowed(Flags.INTERACT, Flags.USE), Material.CHEST), "a chest needs chest-access");
        block(Material.OAK_DOOR, Flags.USE);
        block(Material.LEVER, Flags.USE);
        check(!UseFlags.usesBlock(allowed(Flags.CHEST_ACCESS), Material.OAK_DOOR), "chest-access opens no door");
        block(null, Flags.INTERACT);
        check(
                !UseFlags.usesBlock(allowed(Flags.CHEST_ACCESS, Flags.USE, Flags.RIDE), null),
                "a block that is not named is used only where interact is allowed");

        check(uses(EntityType.HORSE, Flags.RIDE) && !uses(EntityType.HORSE), "a mount is used by ride");
        check(!uses(EntityType.PIG, Flags.RIDE), "a pig may have no saddle: ride is not enough");
        check(
                uses(EntityType.COW, Flags.INTERACT) && !uses(EntityType.COW, Flags.RIDE),
                "an animal is used by interact");
        check(uses(EntityType.ZOMBIE), "a monster is used everywhere");
        check(uses(EntityType.PLAYER, Flags.INTERACT) && !uses(EntityType.PLAYER), "a player is used by interact");
        check(
                !uses(EntityType.CHEST_MINECART, Flags.CHEST_ACCESS, Flags.RIDE, Flags.INTERACT),
                "a chest minecart is a part of the building");

        check(hurts(EntityType.HORSE, Flags.DAMAGE_ANIMALS) && !hurts(EntityType.HORSE), "a mount is an animal");
        check(
                hurts(EntityType.COW, Flags.DAMAGE_ANIMALS) && !hurts(EntityType.COW, Flags.INTERACT),
                "an animal is hurt");
        check(hurts(EntityType.ZOMBIE), "a monster is hurt everywhere");
        check(
                hurts(null, Flags.DAMAGE_ANIMALS) && !hurts(null, Flags.INTERACT, Flags.PVP),
                "an entity that is not named is hurt like an animal");
        check(
                UseFlags.isPlayer(EntityType.PLAYER.getEntityClass())
                        && !UseFlags.isPlayer(EntityType.VILLAGER.getEntityClass())
                        && !UseFlags.isPlayer(null),
                "only hurting a player is PvP");
        System.out.println("UseFlagsTest passed");
    }

    private static void check(boolean ok, String what) {
        if (!ok) {
            throw new AssertionError(what);
        }
        System.out.println("ok: " + what);
    }

    /** The tag of the doors with an oak door, every other one empty. */
    private record TestTag(NamespacedKey key) implements Tag<Material> {
        @Override
        public boolean isTagged(Material item) {
            return getValues().contains(item);
        }

        @Override
        public Set<Material> getValues() {
            return key.getKey().equals("doors") ? Set.of(Material.OAK_DOOR) : Set.of();
        }

        @Override
        public NamespacedKey getKey() {
            return key;
        }
    }
}

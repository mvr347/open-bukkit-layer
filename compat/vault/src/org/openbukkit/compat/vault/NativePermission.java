// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit.compat.vault;

import java.util.List;
import java.util.UUID;
import net.milkbowl.vault.permission.Permission;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;
import org.openbukkit.NativeServices;
import org.openbukkit.abi.SoulServices;

/**
 * The groups native plugins provide, as Vault's {@link Permission} for Paper plugins. Permission
 * checks are the server's (Bukkit's permissions of online players, as Vault's own SuperPerms
 * fallback answers them); groups and permissions are read-only, so every change answers false.
 */
final class NativePermission extends Permission {
    private static String world(String world) {
        return world == null ? "" : world;
    }

    static String[] groups(UUID player, String world) {
        List<String> groups = NativeServices.groupsOf(player, world(world));
        return groups == null ? new String[0] : groups.toArray(String[]::new);
    }

    static String primary(UUID player, String world) {
        return NativeServices.groupValue(player, "", world(world), SoulServices.GROUP_VALUE_PRIMARY_GROUP, "");
    }

    @Override
    public String getName() {
        return "Soulshale";
    }

    @Override
    public boolean isEnabled() {
        return NativeServices.foreignPriority(SoulServices.CONTRACT_GROUPS, null) >= 0;
    }

    @Override
    public boolean hasSuperPermsCompat() {
        return true;
    }

    @Override
    public boolean hasGroupSupport() {
        return true;
    }

    @Override
    @SuppressWarnings("deprecation")
    public boolean playerHas(String world, String name, String permission) {
        Player p = org.bukkit.Bukkit.getPlayerExact(name);
        return p != null && p.hasPermission(permission);
    }

    @Override
    @SuppressWarnings("deprecation")
    public boolean playerAdd(String world, String name, String permission) {
        return false;
    }

    @Override
    @SuppressWarnings("deprecation")
    public boolean playerRemove(String world, String name, String permission) {
        return false;
    }

    @Override
    public boolean groupHas(String world, String group, String permission) {
        return false;
    }

    @Override
    public boolean groupAdd(String world, String group, String permission) {
        return false;
    }

    @Override
    public boolean groupRemove(String world, String group, String permission) {
        return false;
    }

    @Override
    @SuppressWarnings("deprecation")
    public boolean playerInGroup(String world, String name, String group) {
        return playerInGroup(world, NativeEconomy.player(name), group);
    }

    @Override
    public boolean playerInGroup(String world, OfflinePlayer player, String group) {
        if (player == null) {
            return false;
        }
        for (String g : groups(player.getUniqueId(), world)) {
            if (g.equalsIgnoreCase(group)) {
                return true;
            }
        }
        return false;
    }

    @Override
    @SuppressWarnings("deprecation")
    public boolean playerAddGroup(String world, String name, String group) {
        return false;
    }

    @Override
    @SuppressWarnings("deprecation")
    public boolean playerRemoveGroup(String world, String name, String group) {
        return false;
    }

    @Override
    @SuppressWarnings("deprecation")
    public String[] getPlayerGroups(String world, String name) {
        return getPlayerGroups(world, NativeEconomy.player(name));
    }

    @Override
    public String[] getPlayerGroups(String world, OfflinePlayer player) {
        return player == null ? new String[0] : groups(player.getUniqueId(), world);
    }

    @Override
    @SuppressWarnings("deprecation")
    public String getPrimaryGroup(String world, String name) {
        return getPrimaryGroup(world, NativeEconomy.player(name));
    }

    @Override
    public String getPrimaryGroup(String world, OfflinePlayer player) {
        return player == null ? null : primary(player.getUniqueId(), world);
    }

    @Override
    public String[] getGroups() {
        return groups(null, "");
    }
}

// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit.compat.vault;

import net.milkbowl.vault.chat.Chat;
import net.milkbowl.vault.permission.Permission;
import org.bukkit.OfflinePlayer;
import org.openbukkit.NativeServices;
import org.openbukkit.abi.SoulServices;

/**
 * Prefixes, suffixes and meta values native plugins provide, as Vault's {@link Chat} for Paper
 * plugins. Read-only: setters change nothing. A value the provider does not have is empty
 * (strings) or the given default (numbers, booleans), as Vault's chat providers answer.
 */
final class NativeChat extends Chat {
    NativeChat(Permission perms) {
        super(perms);
    }

    private static String value(OfflinePlayer player, String group, String world, int kind, String key) {
        return NativeServices.groupValue(
                player == null ? null : player.getUniqueId(), group, world == null ? "" : world, kind, key);
    }

    private static String player(String world, OfflinePlayer p, int kind, String key) {
        return p == null ? null : value(p, "", world, kind, key);
    }

    private static String group(String world, String group, int kind, String key) {
        return value(null, group, world, kind, key);
    }

    private static String orEmpty(String s) {
        return s == null ? "" : s;
    }

    private static int toInt(String s, int def) {
        try {
            return s == null ? def : Integer.parseInt(s.strip());
        } catch (NumberFormatException e) {
            return def;
        }
    }

    private static double toDouble(String s, double def) {
        try {
            return s == null ? def : Double.parseDouble(s.strip());
        } catch (NumberFormatException e) {
            return def;
        }
    }

    private static boolean toBool(String s, boolean def) {
        return s == null ? def : Boolean.parseBoolean(s.strip());
    }

    private static final int PREFIX = SoulServices.GROUP_VALUE_PREFIX;
    private static final int SUFFIX = SoulServices.GROUP_VALUE_SUFFIX;
    private static final int META = SoulServices.GROUP_VALUE_META;

    @Override
    public String getName() {
        return "Soulshale";
    }

    @Override
    public boolean isEnabled() {
        return NativeServices.foreignPriority(SoulServices.CONTRACT_GROUPS, null) >= 0;
    }

    @Override
    @SuppressWarnings("deprecation")
    public String getPlayerPrefix(String world, String name) {
        return getPlayerPrefix(world, NativeEconomy.player(name));
    }

    @Override
    public String getPlayerPrefix(String world, OfflinePlayer p) {
        return orEmpty(player(world, p, PREFIX, ""));
    }

    @Override
    @SuppressWarnings("deprecation")
    public String getPlayerSuffix(String world, String name) {
        return getPlayerSuffix(world, NativeEconomy.player(name));
    }

    @Override
    public String getPlayerSuffix(String world, OfflinePlayer p) {
        return orEmpty(player(world, p, SUFFIX, ""));
    }

    @Override
    public String getGroupPrefix(String world, String g) {
        return orEmpty(group(world, g, PREFIX, ""));
    }

    @Override
    public String getGroupSuffix(String world, String g) {
        return orEmpty(group(world, g, SUFFIX, ""));
    }

    @Override
    @SuppressWarnings("deprecation")
    public String getPlayerInfoString(String world, String name, String key, String def) {
        return getPlayerInfoString(world, NativeEconomy.player(name), key, def);
    }

    @Override
    public String getPlayerInfoString(String world, OfflinePlayer p, String key, String def) {
        String v = player(world, p, META, key);
        return v == null ? def : v;
    }

    @Override
    public String getGroupInfoString(String world, String g, String key, String def) {
        String v = group(world, g, META, key);
        return v == null ? def : v;
    }

    @Override
    @SuppressWarnings("deprecation")
    public int getPlayerInfoInteger(String world, String name, String key, int def) {
        return getPlayerInfoInteger(world, NativeEconomy.player(name), key, def);
    }

    @Override
    public int getPlayerInfoInteger(String world, OfflinePlayer p, String key, int def) {
        return toInt(player(world, p, META, key), def);
    }

    @Override
    public int getGroupInfoInteger(String world, String g, String key, int def) {
        return toInt(group(world, g, META, key), def);
    }

    @Override
    @SuppressWarnings("deprecation")
    public double getPlayerInfoDouble(String world, String name, String key, double def) {
        return getPlayerInfoDouble(world, NativeEconomy.player(name), key, def);
    }

    @Override
    public double getPlayerInfoDouble(String world, OfflinePlayer p, String key, double def) {
        return toDouble(player(world, p, META, key), def);
    }

    @Override
    public double getGroupInfoDouble(String world, String g, String key, double def) {
        return toDouble(group(world, g, META, key), def);
    }

    @Override
    @SuppressWarnings("deprecation")
    public boolean getPlayerInfoBoolean(String world, String name, String key, boolean def) {
        return getPlayerInfoBoolean(world, NativeEconomy.player(name), key, def);
    }

    @Override
    public boolean getPlayerInfoBoolean(String world, OfflinePlayer p, String key, boolean def) {
        return toBool(player(world, p, META, key), def);
    }

    @Override
    public boolean getGroupInfoBoolean(String world, String g, String key, boolean def) {
        return toBool(group(world, g, META, key), def);
    }

    @Override
    @SuppressWarnings("deprecation")
    public void setPlayerPrefix(String world, String name, String prefix) {}

    @Override
    @SuppressWarnings("deprecation")
    public void setPlayerSuffix(String world, String name, String suffix) {}

    @Override
    public void setGroupPrefix(String world, String g, String prefix) {}

    @Override
    public void setGroupSuffix(String world, String g, String suffix) {}

    @Override
    @SuppressWarnings("deprecation")
    public void setPlayerInfoString(String world, String name, String key, String value) {}

    @Override
    public void setGroupInfoString(String world, String g, String key, String value) {}

    @Override
    @SuppressWarnings("deprecation")
    public void setPlayerInfoInteger(String world, String name, String key, int value) {}

    @Override
    public void setGroupInfoInteger(String world, String g, String key, int value) {}

    @Override
    @SuppressWarnings("deprecation")
    public void setPlayerInfoDouble(String world, String name, String key, double value) {}

    @Override
    public void setGroupInfoDouble(String world, String g, String key, double value) {}

    @Override
    @SuppressWarnings("deprecation")
    public void setPlayerInfoBoolean(String world, String name, String key, boolean value) {}

    @Override
    public void setGroupInfoBoolean(String world, String g, String key, boolean value) {}
}

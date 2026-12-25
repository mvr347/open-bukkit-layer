// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit.compat.placeholderapi;

import me.clip.placeholderapi.expansion.PlaceholderExpansion;
import org.bukkit.OfflinePlayer;
import org.openbukkit.NativeServices;

/** A placeholder namespace native plugins provide, as a PlaceholderAPI expansion for Paper plugins. */
final class NativeExpansion extends PlaceholderExpansion {
    private final String namespace;

    NativeExpansion(String namespace) {
        this.namespace = namespace;
    }

    @Override
    public String getIdentifier() {
        return namespace;
    }

    @Override
    public String getAuthor() {
        return "Soulshale";
    }

    @Override
    public String getVersion() {
        return "1.0";
    }

    @Override
    public boolean persist() {
        return true;
    }

    @Override
    public String onRequest(OfflinePlayer player, String params) {
        return NativeServices.placeholder(namespace, params, player == null ? null : player.getUniqueId());
    }
}

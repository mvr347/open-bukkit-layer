// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import java.util.Date;
import java.util.UUID;
import org.openbukkit.abi.*;

/**
 * A ban on the server's ban lists ({@code banned-players.json}, {@code banned-ips.json}) as
 * {@code /ban} and {@code /ban-ip} write it: a player or an address with a reason. The server
 * adds permanent bans only; a ban with an expiry is refused (one the list file holds is shown).
 */
final class VBanEntry<T> implements org.bukkit.BanEntry<T> {
    private final T target;
    private final int list;
    private final UUID uuid;
    private final String name;
    private Date created = new Date();
    private String source;
    private String reason;
    private Date expires;

    private VBanEntry(T target, int list, UUID uuid, String name, String reason, String source) {
        this.target = target;
        this.list = list;
        this.uuid = uuid;
        this.name = name;
        this.reason = reason;
        this.source = source == null ? "Server" : source;
    }

    private static void permanent(Date expires) {
        if (expires != null) {
            throw new UnsupportedOperationException(
                    "Open Bukkit Layer: temporary bans (the server keeps permanent bans only)");
        }
    }

    /** Bans a player (by UUID and name). */
    static VBanEntry<com.destroystokyo.paper.profile.PlayerProfile> player(
            UUID uuid, String name, String reason, Date expires, String source) {
        permanent(expires);
        var entry = new VBanEntry<>(
                VProfile.create(uuid, name),
                SoulServer.ACCESS_LIST_BAN,
                uuid,
                name == null ? "" : name,
                reason,
                source);
        entry.save();
        return entry;
    }

    /** An entry as the server's list file holds it (nothing is saved). */
    static <T> VBanEntry<T> listed(
            T target, int list, UUID uuid, String name, String reason, String source, Date created, Date expires) {
        var entry = new VBanEntry<>(target, list, uuid, name, reason, source);
        if (created != null) {
            entry.created = created;
        }
        entry.expires = expires;
        return entry;
    }

    /** Bans an address. */
    static VBanEntry<java.net.InetAddress> ip(
            java.net.InetAddress address, String reason, Date expires, String source) {
        permanent(expires);
        var entry = new VBanEntry<>(
                address, SoulServer.ACCESS_LIST_IP_BAN, new UUID(0, 0), address.getHostAddress(), reason, source);
        entry.save();
        return entry;
    }

    @Override
    public String getTarget() {
        return name;
    }

    @Override
    public T getBanTarget() {
        return target;
    }

    @Override
    public Date getCreated() {
        return (Date) created.clone();
    }

    @Override
    public void setCreated(Date created) {
        this.created = created == null ? new Date() : (Date) created.clone();
    }

    @Override
    public String getSource() {
        return source;
    }

    @Override
    public void setSource(String source) {
        this.source = source;
    }

    @Override
    public Date getExpiration() {
        return expires == null ? null : (Date) expires.clone();
    }

    @Override
    public void setExpiration(Date expiration) {
        permanent(expiration);
    }

    @Override
    public String getReason() {
        return reason;
    }

    @Override
    public void setReason(String reason) {
        this.reason = reason;
    }

    @Override
    public void save() {
        VOfflinePlayer.setOnList(list, uuid, name, true, reason == null ? "" : reason);
    }

    @Override
    public void remove() {
        VOfflinePlayer.setOnList(list, uuid, name, false, "");
    }
}

// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import com.google.common.net.InetAddresses;
import java.time.Instant;
import java.util.Date;
import java.util.UUID;
import org.openbukkit.abi.*;

/**
 * A ban on the server's ban lists ({@code banned-players.json}, {@code banned-ips.json}) as
 * {@code /ban} and {@code /ban-ip} write it: a player or an address with a reason, a source and an
 * end. A copy of the list's entry: changes count once they are saved.
 */
final class VBanEntry<T> implements org.bukkit.BanEntry<T> {
    /** Paper's end of the bans of old plugins that meant none. */
    private static final Date NO_END = Date.from(Instant.parse("1899-12-31T04:00:00Z"));

    /** The last second the server takes for the end of a ban (the year 9999). */
    private static final long LAST = 253_402_300_799_000L;

    private static final UUID NOBODY = new UUID(0, 0);

    private final T target;
    private final int list;
    private final UUID uuid;
    private final String name;
    private Date created = new Date();
    private String source;
    private String reason;
    private Date expires;

    private VBanEntry(T target, int list, UUID uuid, String name, String reason, String source, Date expires) {
        this.target = target;
        this.list = list;
        this.uuid = uuid;
        this.name = name;
        this.reason = reason;
        this.source = source == null ? "(Unknown)" : source;
        this.expires = copy(expires);
    }

    private static Date copy(Date date) {
        return date == null ? null : new Date(date.getTime());
    }

    private static String filled(String text) {
        return text == null || text.isBlank() ? null : text;
    }

    /** Bans a player (by UUID and name). */
    static VBanEntry<com.destroystokyo.paper.profile.PlayerProfile> player(
            UUID uuid, String name, String reason, Date expires, String source) {
        var entry = new VBanEntry<>(
                VProfile.create(uuid, name),
                SoulServer.ACCESS_LIST_BAN,
                uuid,
                name == null ? "" : name,
                filled(reason),
                filled(source),
                expires);
        entry.save();
        return entry;
    }

    /** An entry as the server's list file holds it (nothing is saved). */
    static <T> VBanEntry<T> listed(
            T target, int list, UUID uuid, String name, String reason, String source, Date created, Date expires) {
        var entry = new VBanEntry<>(target, list, uuid, name, reason, source, expires);
        if (created != null) {
            entry.created = created;
        }
        return entry;
    }

    /** This entry under the name it was asked for, which counts on Paper. */
    VBanEntry<T> named(T target, String name) {
        return listed(target, list, uuid, name == null ? "" : name, reason, source, created, expires);
    }

    /** Bans an address. */
    static VBanEntry<java.net.InetAddress> ip(
            java.net.InetAddress address, String reason, Date expires, String source) {
        var entry = new VBanEntry<>(
                address,
                SoulServer.ACCESS_LIST_IP_BAN,
                NOBODY,
                InetAddresses.toAddrString(address),
                filled(reason),
                filled(source),
                expires);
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
        return copy(created);
    }

    @Override
    public void setCreated(Date created) {
        this.created = copy(created);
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
        return copy(expires);
    }

    @Override
    public void setExpiration(Date expiration) {
        expires = NO_END.equals(expiration) ? null : copy(expiration);
    }

    @Override
    public String getReason() {
        return reason;
    }

    @Override
    public void setReason(String reason) {
        this.reason = reason;
    }

    /** Whether the ban is over. */
    boolean over() {
        return expires != null && expires.getTime() < System.currentTimeMillis();
    }

    @Override
    public void save() {
        if (expires != null && SoulServer.hostMinor() < 17) {
            throw new UnsupportedOperationException(
                    "Open Bukkit Layer: temporary bans (this server keeps permanent bans only)");
        }
        // As Paper: with a change the bans that are over leave the list, this one too. The lookup drops the others.
        VOfflinePlayer.onList(list, NOBODY, "");
        if (over()) {
            remove();
            return;
        }
        long end = expires == null ? 0 : Math.min(expires.getTime(), LAST);
        // The list keeps whole seconds; the server rounds up.
        long made = created == null ? 0 : Math.clamp(created.getTime() / 1000, 1, LAST / 1000) * 1000;
        Ctx.check(
                Api.accessSet(list, uuid, name, true, reason, source == null ? "(Unknown)" : source, end, made),
                "access list");
    }

    @Override
    public void remove() {
        VOfflinePlayer.setOnList(list, uuid, name, false, "");
    }
}

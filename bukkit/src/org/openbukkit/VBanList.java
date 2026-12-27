// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import com.destroystokyo.paper.profile.PlayerProfile;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.net.InetAddress;
import java.text.ParseException;
import java.text.SimpleDateFormat;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import org.bukkit.BanEntry;
import org.bukkit.BanList;
import org.openbukkit.abi.*;

/**
 * The server's live ban lists as Bukkit's {@link BanList}s, with
 * bans and pardons through the server as {@code /ban} and {@code /pardon} do. A ban that is over
 * stays among the entries until the list is asked for somebody or changes, as on Paper.
 */
abstract class VBanList<T> implements BanList<T> {
    /** Vanilla's date format of the list files. */
    private static final String DATE_FORMAT = "yyyy-MM-dd HH:mm:ss Z";

    static final Profiles PROFILES = new Profiles();
    static final Ips IPS = new Ips();

    private final int list;

    private VBanList(int list) {
        this.list = list;
    }

    /** The target of a list file entry, null when the entry names none. */
    abstract VBanEntry<T> entry(JsonObject o, String reason, String source, Date created, Date expires);

    /** The UUID and name (or address) a target is listed under; null for a target this list cannot hold. */
    abstract String[] key(T target);

    /** A target from its text (a name or UUID, an address); null when the text names none. */
    abstract T parse(String text);

    abstract VBanEntry<T> ban(T target, String reason, Date expires, String source);

    /** A complete snapshot, decoded after the host has finished calling the sink. */
    final List<VBanEntry<T>> read() {
        List<String> entries = Ctx.strings(
                sink -> SoulServer.ban_entries(org.openbukkit.jvm.Native.plugin, list, sink), "ban entries");
        List<VBanEntry<T>> out = new ArrayList<>();
        for (String line : entries) {
            JsonObject o = JsonParser.parseString(line).getAsJsonObject();
            VBanEntry<T> entry =
                    entry(o, text(o, "reason"), text(o, "source"), date(text(o, "created")), date(text(o, "expires")));
            if (entry == null) throw new IllegalStateException("Invalid ban target");
            out.add(entry);
        }
        return out;
    }

    private static String text(JsonObject o, String key) {
        JsonElement v = o.get(key);
        return v == null || !v.isJsonPrimitive() ? null : v.getAsString();
    }

    /** A date of the list file; null for none or {@code forever}. */
    private static Date date(String text) {
        if (text == null || text.equals("forever")) {
            return null;
        }
        try {
            return new SimpleDateFormat(DATE_FORMAT, Locale.ROOT).parse(text);
        } catch (ParseException e) {
            throw new IllegalStateException("Invalid ban date", e);
        }
    }

    private static <V> V given(V target) {
        return given(target, "Target cannot be null");
    }

    static <V> V given(V target, String otherwise) {
        if (target == null) {
            throw new IllegalArgumentException(otherwise);
        }
        return target;
    }

    private VBanEntry<T> find(T target) {
        String[] key = key(given(target));
        if (key == null) {
            return null;
        }
        for (VBanEntry<T> e : read()) {
            String[] other = key(e.getBanTarget());
            boolean same = key[0] != null && other != null && other[0] != null
                    ? key[0].equals(other[0])
                    : other != null && key[1] != null && key[1].equalsIgnoreCase(other[1]);
            if (same) {
                return e.over() ? null : e;
            }
        }
        return null;
    }

    @Override
    public BanEntry<T> getBanEntry(T target) {
        VBanEntry<T> found = find(target);
        return found == null ? null : found.named(target, key(target)[1]);
    }

    @Override
    @SuppressWarnings("unchecked")
    public <E extends BanEntry<? super T>> E getBanEntry(String target) {
        T t = parse(given(target));
        return t == null ? null : (E) find(t);
    }

    @Override
    public BanEntry<T> addBan(T target, String reason, Date expires, String source) {
        return ban(target, reason, expires, source);
    }

    @Override
    public BanEntry<T> addBan(T target, String reason, Instant expires, String source) {
        return ban(target, reason, expires == null ? null : Date.from(expires), source);
    }

    @Override
    public BanEntry<T> addBan(T target, String reason, Duration duration, String source) {
        return ban(
                target,
                reason,
                duration == null ? null : Date.from(Instant.now().plus(duration)),
                source);
    }

    @Override
    @SuppressWarnings("unchecked")
    public <E extends BanEntry<? super T>> E addBan(String target, String reason, Date expires, String source) {
        T t = parse(given(target, "Ban target cannot be null"));
        return t == null ? null : (E) ban(t, reason, expires, source);
    }

    /** The entries plugins get: Paper looks each address up, which leaves out the bans that are over. */
    private List<VBanEntry<T>> entries() {
        List<VBanEntry<T>> all = read();
        if (list == SoulServer.ACCESS_LIST_IP_BAN) {
            all.removeIf(VBanEntry::over);
        }
        return all;
    }

    @Override
    @SuppressWarnings({"rawtypes", "unchecked"})
    public Set<BanEntry> getBanEntries() {
        return new LinkedHashSet<>(entries());
    }

    @Override
    @SuppressWarnings("unchecked")
    public <E extends BanEntry<? super T>> Set<E> getEntries() {
        Set<E> out = new LinkedHashSet<>();
        for (VBanEntry<T> e : entries()) {
            out.add((E) e);
        }
        return out;
    }

    @Override
    public boolean isBanned(T target) {
        String[] key = key(given(target));
        return key != null
                && VOfflinePlayer.onList(list, key[0] == null ? new UUID(0, 0) : UUID.fromString(key[0]), key[1]);
    }

    @Override
    public boolean isBanned(String target) {
        T t = parse(given(target));
        return t != null && isBanned(t);
    }

    @Override
    public void pardon(T target) {
        String[] key = key(given(target));
        if (key != null) {
            VOfflinePlayer.setOnList(
                    list, key[0] == null ? new UUID(0, 0) : UUID.fromString(key[0]), key[1], false, "");
        }
    }

    @Override
    public void pardon(String target) {
        T t = parse(given(target));
        if (t != null) {
            pardon(t);
        }
    }

    /** Banned players by profile ({@code banned-players.json}, keyed by UUID). */
    static final class Profiles extends VBanList<PlayerProfile> implements org.bukkit.ban.ProfileBanList {
        private Profiles() {
            super(SoulServer.ACCESS_LIST_BAN);
        }

        @Override
        VBanEntry<PlayerProfile> entry(JsonObject o, String reason, String source, Date created, Date expires) {
            String id = text(o, "uuid");
            UUID uuid;
            try {
                uuid = id == null ? null : UUID.fromString(id);
            } catch (IllegalArgumentException e) {
                return null;
            }
            String name = text(o, "name");
            return uuid == null
                    ? null
                    : VBanEntry.listed(
                            VProfile.create(uuid, name),
                            SoulServer.ACCESS_LIST_BAN,
                            uuid,
                            name == null ? "" : name,
                            reason,
                            source,
                            created,
                            expires);
        }

        @Override
        String[] key(PlayerProfile target) {
            UUID id = target.getId();
            return id == null ? null : new String[] {id.toString(), target.getName()};
        }

        /** A profile by UUID text or, failing that, by name (the known player of that name). */
        @Override
        PlayerProfile parse(String text) {
            if (text == null || text.isEmpty()) {
                return null;
            }
            try {
                UUID id = UUID.fromString(text);
                return VProfile.create(id, Layer.server.getOfflinePlayer(id).getName());
            } catch (IllegalArgumentException e) {
                org.bukkit.OfflinePlayer player = Layer.server.getOfflinePlayer(text);
                return VProfile.create(player.getUniqueId(), player.getName() == null ? text : player.getName());
            }
        }

        @Override
        VBanEntry<PlayerProfile> ban(PlayerProfile target, String reason, Date expires, String source) {
            UUID id = given(
                    given(target, "PlayerProfile cannot be null").getId(), "The PlayerProfile UUID cannot be null");
            return VBanEntry.player(id, target.getName(), reason, expires, source);
        }

        private PlayerProfile paper(org.bukkit.profile.PlayerProfile target) {
            return target == null || target instanceof PlayerProfile
                    ? (PlayerProfile) target
                    : VProfile.create(target.getUniqueId(), target.getName());
        }

        @Override
        @SuppressWarnings("unchecked")
        public <E extends BanEntry<? super PlayerProfile>> E addBan(
                org.bukkit.profile.PlayerProfile target, String reason, Date expires, String source) {
            return (E) ban(paper(target), reason, expires, source);
        }

        @Override
        @SuppressWarnings("unchecked")
        public <E extends BanEntry<? super PlayerProfile>> E addBan(
                org.bukkit.profile.PlayerProfile target, String reason, Instant expires, String source) {
            return (E) ban(paper(target), reason, expires == null ? null : Date.from(expires), source);
        }

        @Override
        @SuppressWarnings("unchecked")
        public <E extends BanEntry<? super PlayerProfile>> E addBan(
                org.bukkit.profile.PlayerProfile target, String reason, Duration duration, String source) {
            return (E) ban(
                    paper(target),
                    reason,
                    duration == null ? null : Date.from(Instant.now().plus(duration)),
                    source);
        }

        @Override
        @SuppressWarnings("unchecked")
        public <E extends BanEntry<? super PlayerProfile>> E getBanEntry(org.bukkit.profile.PlayerProfile target) {
            return (E) getBanEntry(paper(target));
        }

        @Override
        public boolean isBanned(org.bukkit.profile.PlayerProfile target) {
            return isBanned(paper(target));
        }

        @Override
        public void pardon(org.bukkit.profile.PlayerProfile target) {
            pardon(paper(target));
        }
    }

    /** Banned addresses ({@code banned-ips.json}). */
    static final class Ips extends VBanList<InetAddress> implements org.bukkit.ban.IpBanList {
        private Ips() {
            super(SoulServer.ACCESS_LIST_IP_BAN);
        }

        @Override
        VBanEntry<InetAddress> entry(JsonObject o, String reason, String source, Date created, Date expires) {
            InetAddress address = parse(text(o, "ip"));
            return address == null
                    ? null
                    : VBanEntry.listed(
                            address,
                            SoulServer.ACCESS_LIST_IP_BAN,
                            new UUID(0, 0),
                            com.google.common.net.InetAddresses.toAddrString(address),
                            reason,
                            source,
                            created,
                            expires);
        }

        @Override
        String[] key(InetAddress target) {
            return new String[] {null, com.google.common.net.InetAddresses.toAddrString(target)};
        }

        /** An address literal; null for anything else (no name is looked up). */
        @Override
        InetAddress parse(String text) {
            if (text == null || !com.google.common.net.InetAddresses.isInetAddress(text)) {
                return null;
            }
            return com.google.common.net.InetAddresses.forString(text);
        }

        @Override
        VBanEntry<InetAddress> ban(InetAddress target, String reason, Date expires, String source) {
            return VBanEntry.ip(given(target, "Ban target cannot be null"), reason, expires, source);
        }
    }
}

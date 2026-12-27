// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit.examples.behave;

import com.destroystokyo.paper.profile.PlayerProfile;
import java.net.InetAddress;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import org.bukkit.BanEntry;
import org.bukkit.BanList;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.ban.IpBanList;
import org.bukkit.ban.ProfileBanList;
import org.bukkit.entity.Player;

/**
 * Bans with an end, a source and a reason, of players and addresses that are not on the server: {@code made}
 * adds them in every way, {@code changed} changes, saves and removes entries, {@code ends} makes bans that are over
 * after two seconds and {@code over} says what is left of them.
 */
final class Bans {
    private static final UUID WHO = UUID.fromString("00000000-0000-4000-8000-00000000ba11");
    private static final UUID GOOD = UUID.fromString("00000000-0000-4000-8000-00000000ba12");
    private static final String IP = "10.9.8.7";
    private static final Date FAR = new Date(Long.MAX_VALUE);

    private final ProfileBanList players = Bukkit.getBanList(BanList.Type.PROFILE);
    private final IpBanList ips = Bukkit.getBanList(BanList.Type.IP);
    private final PlayerProfile who = Bukkit.createProfileExact(WHO, "Timed");
    private final PlayerProfile good = Bukkit.createProfileExact(GOOD, "ForGood");
    private final InetAddress ip = InetAddress.ofLiteral(IP);
    private final InetAddress six = InetAddress.ofLiteral("2001:DB8::1");
    private final List<String> said = new ArrayList<>();

    /** The answer, which the player gets as chat too: that is compared. */
    static Object run(String[] a, Player player) {
        Bans bans = new Bans();
        switch (a[0]) {
            case "made" -> bans.made();
            case "changed" -> bans.changed();
            case "ends" -> bans.ends();
            default -> bans.over();
        }
        bans.said.forEach(player::sendMessage);
        return bans.said;
    }

    // Null on purpose: the errors have to be those of Paper.
    @SuppressWarnings("NullArgumentForNonNullParameter")
    private void made() {
        Date hour = new Date(System.currentTimeMillis() + 3_600_000);
        Duration day = Duration.ofDays(1);
        both("date", players.addBan(who, "a", hour, "Alex"));
        both("instant", players.addBan(who, "b", hour.toInstant(), "Alex"));
        both("duration", players.addBan(who, "c", day, "Alex"));
        both("good", players.addBan(who, "d", (Date) null, "Alex"));
        both("instant good", players.addBan(who, "e", (Instant) null, null));
        both("duration good", players.addBan(who, null, (Duration) null, " "));
        both("blank", players.addBan(who, " ", hour, ""));
        both("offline", Bukkit.getOfflinePlayer(WHO).ban("f", day, "Alex"));
        both("far", players.addBan(who, "g", FAR, "Alex"));
        // An end that is over takes the ban that was there with it.
        both("over", players.addBan(who, "h", new Date(5000), "Alex"));
        both("ip date", ips.addBan(ip, "a", hour, "Alex"));
        both("ip instant", ips.addBan(ip, "b", hour.toInstant(), "Alex"));
        both("ip duration", ips.addBan(ip, null, day, null));
        both("ip text", ips.addBan(IP, "c", hour, "Alex"));
        both("ip good", ips.addBan(ip, "d", (Date) null, "Alex"));
        both("ip over", ips.addBan(ip, "e", new Date(5000), "Alex"));
        both("ip six", ips.addBan(six, "f", hour, "Alex"));
        ips.pardon(six);
        Player b = Bukkit.getPlayerExact("pt00001");
        say("online " + show(b.ban("x", day, "Alex", false)) + " " + b.isBanned());
        b.<BanEntry<? super PlayerProfile>>ban("x", new Date(5000), null, false);
        say("online " + b.isBanned());
        String own = b.getAddress().getAddress().getHostAddress();
        BanEntry<InetAddress> address = b.banIp("x", day, "Alex", false);
        say("address " + show(address) + " " + ips.isBanned(own));
        address.remove();
        say("address " + ips.isBanned(own));
        refused("null profile", () -> players.addBan((PlayerProfile) null, "x", hour, "x"));
        refused("no uuid", () -> players.addBan(Bukkit.createProfile("Nobody"), "x", hour, "x"));
        refused("null name", () -> players.addBan((String) null, "x", hour, "x"));
        refused("null address", () -> ips.addBan((InetAddress) null, "x", hour, "x"));
        refused("null text", () -> ips.addBan((String) null, "x", hour, "x"));
        refused("is null", () -> players.isBanned((PlayerProfile) null));
        refused("get null", () -> ips.getBanEntry((String) null));
        refused("pardon null", () -> {
            players.pardon((String) null);
            return null;
        });
        refused("banIP blank", () -> {
            Bukkit.banIP(" ");
            return null;
        });
        refused("banIP null", () -> {
            Bukkit.banIP((InetAddress) null);
            return null;
        });
    }

    private void changed() {
        change("player", players, who);
        change("ip", ips, ip);
    }

    private <T> void change(String name, BanList<T> list, T target) {
        list.addBan(target, "first", Duration.ofHours(1), "Alex");
        BanEntry<T> entry = list.getBanEntry(target);
        entry.setReason("second");
        say(name + " unsaved " + show(list.getBanEntry(target)));
        entry.save();
        say(name + " reason " + show(list.getBanEntry(target)));
        entry.setSource("Bea");
        entry.setExpiration(new Date(System.currentTimeMillis() + 7_200_000));
        entry.save();
        say(name + " end " + show(list.getBanEntry(target)));
        entry.setCreated(new Date(1_500_000_000_000L));
        entry.save();
        say(name + " only created " + show(list.getBanEntry(target)));
        entry.setReason("third");
        entry.save();
        say(name + " created " + show(list.getBanEntry(target)));
        entry = list.getBanEntry(target);
        entry.setReason("fourth");
        entry.save();
        say(name + " keeps created " + show(list.getBanEntry(target)));
        entry.setCreated(null);
        entry.setSource(null);
        entry.setReason(null);
        say(name + " nulls " + show(entry));
        entry.save();
        say(name + " nulls saved " + show(list.getBanEntry(target)));
        entry.setExpiration(null);
        entry.save();
        say(name + " for good " + show(list.getBanEntry(target)));
        // A ban for good stays one, whatever else changes.
        entry = list.getBanEntry(target);
        entry.setReason("fifth");
        entry.save();
        say(name + " still for good " + show(list.getBanEntry(target)) + " " + list.isBanned(target));
        entry.setExpiration(Date.from(Instant.parse("1899-12-31T04:00:00Z")));
        say(name + " old none " + entry.getExpiration());
        entry.setExpiration(new Date(System.currentTimeMillis() - 1000));
        say(name + " not saved " + list.isBanned(target));
        entry.save();
        say(name + " over " + show(list.getBanEntry(target)) + " " + list.isBanned(target));
        entry.setExpiration(null);
        entry.save();
        say(name + " again " + show(list.getBanEntry(target)));
        entry.remove();
        say(name + " removed " + show(list.getBanEntry(target)) + " " + list.isBanned(target));
    }

    private void ends() {
        players.addBan(good, "stays", (Date) null, "Alex");
        ips.addBan(six, "stays", (Date) null, "Alex");
        players.addBan(who, "ends", Duration.ofSeconds(2), "Alex");
        ips.addBan(ip, "ends", Duration.ofSeconds(2), "Alex");
        listed("runs");
    }

    private void over() {
        listed("before");
        say("is " + players.isBanned(who) + " " + ips.isBanned(ip) + " " + show(players.getBanEntry(who)) + " "
                + show(ips.getBanEntry(ip)) + " " + Bukkit.getOfflinePlayer(WHO).isBanned());
        listed("after");
        say("good " + show(players.getBanEntry(good)) + " " + show(ips.getBanEntry(six)));
        players.pardon(good);
        ips.pardon(six);
        listed("pardoned");
    }

    private void listed(String when) {
        say(when + " players "
                + Bukkit.getBannedPlayers().stream()
                        .map(OfflinePlayer::getUniqueId)
                        .sorted()
                        .toList()
                + " entries "
                + players.getEntries().stream()
                        .map(BanEntry::getTarget)
                        .sorted()
                        .toList()
                + " ips " + Bukkit.getIPBans().stream().sorted().toList()
                + " entries "
                + ips.getEntries().stream().map(BanEntry::getTarget).sorted().toList());
    }

    /** The entry a call gave and the one the list has. */
    private void both(String name, BanEntry<?> made) {
        BanEntry<?> kept = made.getBanTarget() instanceof InetAddress a ? ips.getBanEntry(a) : players.getBanEntry(who);
        boolean banned = made.getBanTarget() instanceof InetAddress a ? ips.isBanned(a) : players.isBanned(who);
        say(name + " " + show(made) + " kept " + show(kept) + " " + banned);
    }

    private static String show(BanEntry<?> entry) {
        if (entry == null) return "none";
        return entry.getTarget() + " reason " + entry.getReason() + " by " + entry.getSource() + " until "
                + time(entry.getExpiration()) + " made " + time(entry.getCreated());
    }

    /** A date in tens of seconds from now: the list keeps whole seconds. */
    private static String time(Date date) {
        if (date == null) return "null";
        if (date.getTime() > 200_000_000_000_000L) return "far";
        if (date.getTime() < 1_600_000_000_000L) return "at " + date.getTime();
        return "in " + Math.round((date.getTime() - System.currentTimeMillis()) / 10_000.0) * 10;
    }

    private void refused(String name, Callable<?> call) {
        try {
            say(name + " gave " + call.call());
        } catch (Exception e) {
            say(name + " " + e.getClass().getSimpleName() + ": " + e.getMessage());
        }
    }

    private void say(String line) {
        said.add(line);
    }
}

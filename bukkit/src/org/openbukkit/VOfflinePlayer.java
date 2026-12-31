// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;

import io.papermc.paper.event.server.WhitelistStateUpdateEvent;
import java.lang.foreign.MemorySegment;
import java.lang.invoke.MethodHandle;
import java.util.Map;
import java.util.UUID;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;
import org.openbukkit.abi.*;
import org.openbukkit.jvm.Native;

/** A player who is not online (known by UUID, maybe by name). */
public abstract class VOfflinePlayer extends org.bukkit.craftbukkit.CraftOfflinePlayer implements OfflinePlayer {
    private static final MethodHandle NEW = Impl.constructor(VOfflinePlayer.class, UUID.class, String.class);

    private final UUID uuid;
    private final String name;

    protected VOfflinePlayer(UUID uuid, String name) {
        this.uuid = uuid;
        this.name = name;
    }

    static VOfflinePlayer create(UUID uuid, String name) {
        try {
            return (VOfflinePlayer) NEW.invokeExact(uuid, name);
        } catch (Throwable t) {
            throw Native.rethrow(t);
        }
    }

    @Override
    public UUID getUniqueId() {
        return uuid;
    }

    @Override
    public com.destroystokyo.paper.profile.PlayerProfile getPlayerProfile() {
        return VProfile.create(getUniqueId(), getName());
    }

    @Override
    public String getName() {
        Player p = getPlayer();
        return p != null ? p.getName() : name;
    }

    @Override
    public boolean isOnline() {
        return Layer.server.players.containsKey(uuid);
    }

    @Override
    public boolean isConnected() {
        return isOnline();
    }

    @Override
    public Player getPlayer() {
        return Layer.server.players.get(uuid);
    }

    @Override
    public boolean hasPlayedBefore() {
        long[] t = playTimes(uuid);
        return t != null && t[0] != 0;
    }

    @Override
    public boolean isBanned() {
        return onList(SoulServer.ACCESS_LIST_BAN, uuid, name);
    }

    @Override
    public boolean isWhitelisted() {
        return whitelisted(uuid);
    }

    /** Whether the player is on the whitelist itself (Paper's), not whether it may join (an operator, the whitelist off). */
    static boolean whitelisted(UUID uuid) {
        boolean[] found = {false};
        Native.scratch();
        Ctx.check(
                Native.forEach(
                        sink -> SoulServer.access_list(Native.plugin, SoulServer.ACCESS_LIST_WHITELIST, sink),
                        item -> found[0] |= uuid.equals(Native.uuid(item))),
                "whitelist lookup");
        return found[0];
    }

    @Override
    public void setWhitelisted(boolean value) {
        setWhitelisted(uuid, getName(), value);
    }

    static void setWhitelisted(UUID uuid, String name, boolean value) {
        PaperRefusals.syncEvent("WhitelistStateUpdateEvent");
        // As Paper: the event also when nothing changes.
        if (Events.listens(WhitelistStateUpdateEvent.class)
                && !whitelistEvent(uuid, name, value).callEvent()) {
            return;
        }
        setOnList(SoulServer.ACCESS_LIST_WHITELIST, uuid, name, value, "");
    }

    static WhitelistStateUpdateEvent whitelistEvent(UUID uuid, String name, boolean add) {
        return new WhitelistStateUpdateEvent(
                Layer.server.createProfileExact(uuid, name),
                add
                        ? WhitelistStateUpdateEvent.WhitelistStatus.ADDED
                        : WhitelistStateUpdateEvent.WhitelistStatus.REMOVED);
    }

    /** Whether a player is on one of the server's access lists ({@link SoulServer.access_list}). */
    static boolean onList(int list, UUID uuid, String name) {
        var s = Native.scratch();
        MemorySegment out = s.alloc(4);
        Ctx.check(
                SoulServer.access_get(Native.plugin, list, s.uuid(uuid), s.str(name == null ? "" : name), out),
                "access list lookup");
        return out.get(JAVA_INT, 0) != 0;
    }

    /** Adds a player (or an address, by name) to an access list or removes it, as the server's commands do. */
    static void setOnList(int list, UUID uuid, String name, boolean on, String reason) {
        Ctx.check(Api.accessSet(list, uuid, name, on, reason), "access list");
    }

    @SuppressWarnings("unchecked")
    static <E extends org.bukkit.BanEntry<? super com.destroystokyo.paper.profile.PlayerProfile>> E ban(
            OfflinePlayer player, String reason, java.util.Date expires, String source) {
        return (E) VBanEntry.player(player.getUniqueId(), player.getName(), reason, expires, source);
    }

    @Override
    public <E extends org.bukkit.BanEntry<? super com.destroystokyo.paper.profile.PlayerProfile>> E ban(
            String reason, java.util.Date expires, String source) {
        return ban(this, reason, expires, source);
    }

    @Override
    public <E extends org.bukkit.BanEntry<? super com.destroystokyo.paper.profile.PlayerProfile>> E ban(
            String reason, java.time.Instant expires, String source) {
        return ban(reason, expires == null ? null : java.util.Date.from(expires), source);
    }

    @Override
    public <E extends org.bukkit.BanEntry<? super com.destroystokyo.paper.profile.PlayerProfile>> E ban(
            String reason, java.time.Duration duration, String source) {
        return ban(
                reason,
                duration == null
                        ? null
                        : java.util.Date.from(java.time.Instant.now().plus(duration)),
                source);
    }

    /** Where the player died last, from the saved data of the player. */
    @Override
    public org.bukkit.Location getLastDeathLocation() {
        Player online = getPlayer();
        if (online != null) {
            return online.getLastDeathLocation();
        }
        Map<String, Object> data = saved();
        return data != null && data.get("LastDeathLocation") instanceof Map<?, ?> m ? VEntityLiving.globalPos(m) : null;
    }

    @Override
    public boolean isOp() {
        return onList(SoulServer.ACCESS_LIST_OPERATOR, uuid, name);
    }

    /** As Paper: the operator list by the player's profile, also one without a known name. */
    @Override
    public void setOp(boolean value) {
        Player p = getPlayer();
        if (p != null) {
            p.setOp(value);
            return;
        }
        String n = getName();
        setOnList(SoulServer.ACCESS_LIST_OPERATOR, uuid, n == null ? "" : n, value, "");
    }

    /**
     * Paper's {@code getRespawnLocation(loadLocationAndValidate)} of a saved {@code respawn}
     * compound: its block position with yaw and pitch, or where the player would respawn there
     * ({@code findRespawnAndUseSpawnBlock} without using an anchor charge); null without a
     * respawn point, when its world is not loaded or the bed or anchor is gone.
     */
    static org.bukkit.Location respawn(Object saved, boolean validate) {
        if (!(saved instanceof Map<?, ?> m)) {
            return null;
        }
        org.bukkit.Location at = VEntityLiving.globalPos(m);
        if (at == null) {
            return null;
        }
        at.setYaw(m.get("yaw") instanceof Number n ? n.floatValue() : 0);
        at.setPitch(m.get("pitch") instanceof Number n ? n.floatValue() : 0);
        boolean forced = m.get("forced") instanceof Number n && n.intValue() != 0;
        return validate ? respawnPosition((VWorld) at.getWorld(), at, forced) : at;
    }

    private static org.bukkit.Location respawnPosition(VWorld world, org.bukkit.Location at, boolean forced) {
        NativeProps.worlds("OfflinePlayer.getRespawnLocation");
        var s = Native.scratch();
        MemorySegment out = s.alloc(SoulCore.Location.SIZE);
        MemorySegment from = WorldApi.location(world.id, at);
        int status =
                SoulWorlds.respawn_position(Ctx.current(), s.world(Api.handle(world.id)), from, forced ? 1 : 0, out);
        if (status == SoulCore.STATUS_NOT_FOUND) {
            return null;
        }
        Ctx.check(status, "OfflinePlayer.getRespawnLocation");
        org.bukkit.Location l = Events.location(out, 0);
        l.setWorld(world);
        return l;
    }

    @Override
    public org.bukkit.Location getRespawnLocation(boolean loadLocationAndValidate) {
        Player online = getPlayer();
        if (online != null) {
            return online.getRespawnLocation(loadLocationAndValidate);
        }
        Map<String, Object> data = saved();
        return data == null ? null : respawn(data.get("respawn"), loadLocationAndValidate);
    }

    /** The player's saved data, null for a player without any. */
    private Map<String, Object> saved() {
        return SavedPlayer.data(uuid);
    }

    /** Where the player is or was last ({@code Pos}, {@code Rotation}, {@code Dimension} of its data). */
    @Override
    public org.bukkit.Location getLocation() {
        Player online = getPlayer();
        if (online != null) {
            return online.getLocation();
        }
        Map<String, Object> data = saved();
        if (data == null || !(data.get("Pos") instanceof java.util.List<?> pos) || pos.size() != 3) {
            return null;
        }
        String dimension = data.get("Dimension") instanceof String d ? d : "minecraft:overworld";
        org.bukkit.World world = null;
        for (org.bukkit.World w : Layer.server.getWorlds()) {
            if (((VWorld) w).dimensionKey().equals(dimension)) {
                world = w;
            }
        }
        float yaw = 0;
        float pitch = 0;
        if (data.get("Rotation") instanceof java.util.List<?> rot && rot.size() == 2) {
            yaw = rot.get(0) instanceof Number n ? n.floatValue() : 0;
            pitch = rot.get(1) instanceof Number n ? n.floatValue() : 0;
        }
        return new org.bukkit.Location(world, number(pos.get(0)), number(pos.get(1)), number(pos.get(2)), yaw, pitch);
    }

    private static double number(Object v) {
        return v instanceof Number n ? n.doubleValue() : 0;
    }

    /** The player's persistent data: the online player's, else a copy of what its data holds ({@code BukkitValues}). */
    @Override
    @SuppressWarnings("unchecked")
    public io.papermc.paper.persistence.PersistentDataContainerView getPersistentDataContainer() {
        Player online = getPlayer();
        if (online != null) {
            return new VPersistentDataView(online.getPersistentDataContainer());
        }
        Map<String, Object> data = saved();
        return new VPersistentDataView(VPersistentData.fromNbt(
                data != null && data.get("BukkitValues") instanceof Map<?, ?> m ? (Map<String, Object>) m : Map.of()));
    }

    // ----- Statistics: an online player's, else the saved ones ({@link OfflineStats}); Paper's argument checks first

    private static void positive(int amount) {
        if (amount <= 0) {
            throw new IllegalArgumentException("Amount must be greater than 0");
        }
    }

    private static void notNegative(int value) {
        if (value < 0) {
            throw new IllegalArgumentException("Value must be greater than or equal to 0");
        }
    }

    private int offlineStat(String criteria) {
        return OfflineStats.get(uuid, criteria);
    }

    private void setOfflineStat(String criteria, int value) {
        OfflineStats.change(uuid, criteria, old -> value);
    }

    /** Adds to an offline player's statistic (Paper refuses a result below zero). */
    private void addOfflineStat(String criteria, int amount) {
        OfflineStats.change(uuid, criteria, old -> {
            notNegative(old + amount);
            return old + amount;
        });
    }

    @Override
    public int getStatistic(org.bukkit.Statistic statistic) {
        String criteria = VStatistics.criteria(statistic);
        Player p = getPlayer();
        return p != null ? p.getStatistic(statistic) : offlineStat(criteria);
    }

    @Override
    public void incrementStatistic(org.bukkit.Statistic statistic) {
        incrementStatistic(statistic, 1);
    }

    @Override
    public void incrementStatistic(org.bukkit.Statistic statistic, int amount) {
        String criteria = VStatistics.criteria(statistic);
        positive(amount);
        Player p = getPlayer();
        if (p != null) {
            p.incrementStatistic(statistic, amount);
        } else {
            addOfflineStat(criteria, amount);
        }
    }

    @Override
    public void decrementStatistic(org.bukkit.Statistic statistic) {
        decrementStatistic(statistic, 1);
    }

    @Override
    public void decrementStatistic(org.bukkit.Statistic statistic, int amount) {
        String criteria = VStatistics.criteria(statistic);
        positive(amount);
        Player p = getPlayer();
        if (p != null) {
            p.decrementStatistic(statistic, amount);
        } else {
            addOfflineStat(criteria, -amount);
        }
    }

    @Override
    public void setStatistic(org.bukkit.Statistic statistic, int newValue) {
        String criteria = VStatistics.criteria(statistic);
        notNegative(newValue);
        Player p = getPlayer();
        if (p != null) {
            p.setStatistic(statistic, newValue);
        } else {
            setOfflineStat(criteria, newValue);
        }
    }

    @Override
    public int getStatistic(org.bukkit.Statistic statistic, org.bukkit.Material material) {
        String criteria = VStatistics.criteria(statistic, material);
        Player p = getPlayer();
        return p != null ? p.getStatistic(statistic, material) : offlineStat(criteria);
    }

    @Override
    public void incrementStatistic(org.bukkit.Statistic statistic, org.bukkit.Material material) {
        incrementStatistic(statistic, material, 1);
    }

    @Override
    public void incrementStatistic(org.bukkit.Statistic statistic, org.bukkit.Material material, int amount) {
        String criteria = VStatistics.criteria(statistic, material);
        positive(amount);
        Player p = getPlayer();
        if (p != null) {
            p.incrementStatistic(statistic, material, amount);
        } else {
            addOfflineStat(criteria, amount);
        }
    }

    @Override
    public void decrementStatistic(org.bukkit.Statistic statistic, org.bukkit.Material material) {
        decrementStatistic(statistic, material, 1);
    }

    @Override
    public void decrementStatistic(org.bukkit.Statistic statistic, org.bukkit.Material material, int amount) {
        String criteria = VStatistics.criteria(statistic, material);
        positive(amount);
        Player p = getPlayer();
        if (p != null) {
            p.decrementStatistic(statistic, material, amount);
        } else {
            addOfflineStat(criteria, -amount);
        }
    }

    @Override
    public void setStatistic(org.bukkit.Statistic statistic, org.bukkit.Material material, int newValue) {
        String criteria = VStatistics.criteria(statistic, material);
        notNegative(newValue);
        Player p = getPlayer();
        if (p != null) {
            p.setStatistic(statistic, material, newValue);
        } else {
            setOfflineStat(criteria, newValue);
        }
    }

    @Override
    public int getStatistic(org.bukkit.Statistic statistic, org.bukkit.entity.EntityType entityType) {
        String criteria = VStatistics.criteria(statistic, entityType);
        Player p = getPlayer();
        return p != null ? p.getStatistic(statistic, entityType) : offlineStat(criteria);
    }

    @Override
    public void incrementStatistic(org.bukkit.Statistic statistic, org.bukkit.entity.EntityType entityType) {
        incrementStatistic(statistic, entityType, 1);
    }

    @Override
    public void incrementStatistic(
            org.bukkit.Statistic statistic, org.bukkit.entity.EntityType entityType, int amount) {
        String criteria = VStatistics.criteria(statistic, entityType);
        positive(amount);
        Player p = getPlayer();
        if (p != null) {
            p.incrementStatistic(statistic, entityType, amount);
        } else {
            addOfflineStat(criteria, amount);
        }
    }

    @Override
    public void decrementStatistic(org.bukkit.Statistic statistic, org.bukkit.entity.EntityType entityType) {
        decrementStatistic(statistic, entityType, 1);
    }

    @Override
    public void decrementStatistic(
            org.bukkit.Statistic statistic, org.bukkit.entity.EntityType entityType, int amount) {
        String criteria = VStatistics.criteria(statistic, entityType);
        positive(amount);
        Player p = getPlayer();
        if (p != null) {
            p.decrementStatistic(statistic, entityType, amount);
        } else {
            addOfflineStat(criteria, -amount);
        }
    }

    @Override
    public void setStatistic(org.bukkit.Statistic statistic, org.bukkit.entity.EntityType entityType, int newValue) {
        String criteria = VStatistics.criteria(statistic, entityType);
        notNegative(newValue);
        Player p = getPlayer();
        if (p != null) {
            p.setStatistic(statistic, entityType, newValue);
        } else {
            setOfflineStat(criteria, newValue);
        }
    }

    @Override
    public long getFirstPlayed() {
        return playTime(uuid, 1);
    }

    @Override
    public long getLastPlayed() {
        return playTime(uuid, 2);
    }

    @Override
    public long getLastLogin() {
        return playTime(uuid, 3);
    }

    @Override
    public long getLastSeen() {
        return playTime(uuid, 4);
    }

    /**
     * When a player played ({@code players.play_times}): played before (0 or 1), first played, last played, last login,
     * last seen in milliseconds; null for a player that never played.
     */
    static long[] playTimes(UUID uuid) {
        var s = Native.scratch();
        MemorySegment out = s.alloc(SoulPlayers.PlayTimes.SIZE);
        out.set(JAVA_INT, SoulPlayers.PlayTimes.size, (int) SoulPlayers.PlayTimes.SIZE);
        if (!Ctx.found(SoulPlayers.play_times(Native.plugin, s.uuid(uuid), out), "player times")) {
            return null;
        }
        return new long[] {
            out.get(JAVA_INT, SoulPlayers.PlayTimes.played_before),
            out.get(JAVA_LONG, SoulPlayers.PlayTimes.first_played),
            out.get(JAVA_LONG, SoulPlayers.PlayTimes.last_played),
            out.get(JAVA_LONG, SoulPlayers.PlayTimes.last_login),
            out.get(JAVA_LONG, SoulPlayers.PlayTimes.last_seen),
        };
    }

    /** One of {@link #playTimes}, 0 for a player that never played. */
    static long playTime(UUID uuid, int index) {
        long[] t = playTimes(uuid);
        return t == null ? 0 : t[index];
    }

    @Override
    public Map<String, Object> serialize() {
        return Map.of("UUID", uuid.toString());
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof OfflinePlayer p && p.getUniqueId().equals(uuid);
    }

    @Override
    public int hashCode() {
        return uuid.hashCode();
    }

    @Override
    public String toString() {
        return "CraftOfflinePlayer[UUID=" + uuid + "]";
    }
}

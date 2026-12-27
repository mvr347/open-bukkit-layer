// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.JAVA_INT;

import io.papermc.paper.datacomponent.DataComponentTypes;
import io.papermc.paper.datacomponent.item.BlocksAttacks;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;
import org.openbukkit.abi.SoulPlayers;
import org.openbukkit.jvm.Native;

/**
 * What a player sees of others: entities and players hidden from it by plugins (Paper keeps a set
 * of plugins per hidden entity; the entity is hidden while any of them hides it), players taken
 * off its player list, and the blocking state of its shield. For the server the Bukkit plugins
 * are one plugin with one say ({@link Sight}); the server counts the native plugins next to it.
 */
public interface VPlayerViews extends Player {
    /** Per viewer: the entities plugins hid from it or showed it, with those plugins. */
    Map<UUID, Map<UUID, Sight>> TOLD = new ConcurrentHashMap<>();
    /** Per viewer: the players taken off its player list. */
    Map<UUID, Set<UUID>> UNLISTED = new ConcurrentHashMap<>();
    /** The plugin key of the deprecated methods without a plugin. */
    Object NO_PLUGIN = new Object();
    /**
     * The keys of the plugins, as Paper's weak references to them: what a plugin hid stays when it is
     * disabled, and the key does not keep its classes. A new instance has the key of the old one
     * (plugins are equal by name) while that one is still in memory.
     */
    Map<Plugin, Object> KEYS = java.util.Collections.synchronizedMap(new java.util.WeakHashMap<>());

    /**
     * Whether the server ends a hide with the hidden player's session, or when another entity
     * leaves its world (players 1.25).
     */
    private static boolean endsWithEntity() {
        return SoulPlayers.hostMinor() >= 25;
    }

    /**
     * Forgets a player that left: what it saw, as Paper's player object goes with it, and that
     * others had it hidden ({@code CraftPlayer.onEntityRemove}).
     */
    static void forget(UUID player) {
        TOLD.remove(player);
        UNLISTED.remove(player);
        if (endsWithEntity()) {
            forgetTold(player);
        }
    }

    /**
     * An entity leaves its world, or its default visibility changed: nobody has it hidden (or
     * shown) any more.
     */
    static void removed(UUID entity) {
        if (endsWithEntity()) {
            forgetTold(entity);
        }
    }

    /** No plugin hides the entity from anybody or shows it any more. */
    private static void forgetTold(UUID entity) {
        for (Map<UUID, Sight> mine : TOLD.values()) {
            mine.remove(entity);
        }
    }

    /** Whether a plugin hid the entity from a player or showed it one. */
    static boolean told(UUID entity) {
        for (Map<UUID, Sight> mine : TOLD.values()) {
            if (mine.containsKey(entity)) {
                return true;
            }
        }
        return false;
    }

    /** What the Bukkit plugins say about the entity to this player; null for nothing. */
    private Sight sight(UUID target, boolean byDefault) {
        Map<UUID, Sight> mine = TOLD.getOrDefault(getUniqueId(), Map.of());
        Sight said = Sight.current(mine.get(target), byDefault);
        if (said == null || !said.shows() || SoulPlayers.hostMinor() < 30) {
            return said;
        }
        Sight checked = Sight.checked(said, toldByOthers(target), seesNow(target));
        if (checked != null && checked.arrived() != said.arrived()) {
            mine.replace(target, said, checked);
        }
        return checked;
    }

    /** Whether the server lets this player see an entity that is hidden by default. */
    private boolean seesNow(UUID entity) {
        var s = Native.scratch();
        var out = s.alloc(4);
        int status = SoulPlayers.can_see(Native.plugin, s.uuid(getUniqueId()), s.uuid(entity), out);
        return Ctx.found(status, "Player visibility") && out.get(JAVA_INT, 0) != 0;
    }

    private void tell(Object plugin, Entity entity, boolean hide) {
        if (entity == null) {
            throw new IllegalArgumentException("entity cannot be null");
        }
        if (plugin instanceof Plugin p && !p.isEnabled()) {
            throw new IllegalArgumentException("Plugin (" + p.getName() + ") cannot change visibility while disabled");
        }
        if (entity.getUniqueId().equals(getUniqueId())) {
            return;
        }
        Object key = plugin instanceof Plugin p ? KEYS.computeIfAbsent(p, k -> new Object()) : plugin;
        ((VPlayer) this).change(() -> {
            if (entity instanceof VPlayer target) {
                target.requireSession();
            }
            UUID id = entity.getUniqueId();
            boolean byDefault = entity.isVisibleByDefault();
            Sight before = sight(id, byDefault);
            Sight after = Sight.with(before, key, hide, byDefault, SoulPlayers.hostMinor() >= 33);
            boolean same = Sight.same(before, after);
            if (same && (after == null || !after.shows())) {
                return;
            }
            int others = toldByOthers(id);
            boolean known = SoulPlayers.hostMinor() < 30 || Sight.known(before, others);
            if (same && known) {
                return;
            }
            boolean saw = Sight.sees(before, byDefault, others);
            boolean sees = Sight.sees(after, byDefault, others);
            boolean shown = Sight.sees(after, byDefault, -1);
            if (shown != Sight.sees(before, byDefault, -1)) {
                PaperRefusals.visibility(this, entity, !shown);
                if (shown && entity instanceof VPlayer player && NmsMode.running()) {
                    NmsMode.syncProfile(player);
                }
            }
            if (Sight.say(before) != Sight.say(after) || !known) {
                Ctx.check(send(getUniqueId(), id, Sight.say(after), byDefault), "Player visibility");
            }
            if (after == null) {
                TOLD.getOrDefault(getUniqueId(), Map.of()).remove(id);
            } else {
                TOLD.computeIfAbsent(getUniqueId(), k -> new ConcurrentHashMap<>())
                        .put(id, after);
                sight(id, byDefault); // notes whether the server has it already
                if (endsWithEntity()) {
                    Facades.watchHidden(entity);
                }
            }
            if (saw != sees) { // else a native plugin hides or shows it too: the same for the player
                var unlisted = UNLISTED.get(getUniqueId());
                if (saw && unlisted != null) {
                    unlisted.remove(id);
                }
                ClientEvents.visibility(this, entity, saw);
            }
        });
    }

    /** Tells the server the say of the Bukkit plugins as {@link #toldByOthers} has it for the others. */
    private static int send(UUID viewer, UUID entity, int say, boolean byDefault) {
        var s = Native.scratch();
        // Nothing said: showing what is visible by default takes a hide back, and before players 1.33
        // hiding what is hidden by default takes a show back.
        boolean hidden = say < 0 ? !byDefault : say == 0;
        return SoulPlayers.set_entity_hidden(Ctx.current(), s.uuid(viewer), s.uuid(entity), hidden ? 1 : 0);
    }

    /**
     * What native plugins told this player about the entity: 0 not to see it, 1 to see it, -1
     * nothing (also on a server that does not tell, before players 1.30).
     */
    private int toldByOthers(UUID entity) {
        if (SoulPlayers.hostMinor() < 30) {
            return -1;
        }
        var s = Native.scratch();
        var out = s.alloc(4);
        int status = SoulPlayers.told_by_others(Native.plugin, s.uuid(getUniqueId()), s.uuid(entity), out);
        return Ctx.found(status, "Player visibility") ? out.get(JAVA_INT, 0) : -1;
    }

    @Override
    default void hideEntity(Plugin plugin, Entity entity) {
        tell(Objects.requireNonNull(plugin, "plugin"), entity, true);
    }

    @Override
    default void showEntity(Plugin plugin, Entity entity) {
        tell(Objects.requireNonNull(plugin, "plugin"), entity, false);
    }

    @Override
    @Deprecated
    default void hidePlayer(Player player) {
        tell(NO_PLUGIN, player, true);
    }

    @Override
    @Deprecated
    default void showPlayer(Player player) {
        tell(NO_PLUGIN, player, false);
    }

    @Override
    default boolean canSee(Entity entity) {
        UUID id = entity.getUniqueId();
        if (id.equals(getUniqueId())) {
            return true; // a player always sees itself (SPIGOT-7312)
        }
        boolean byDefault = entity.isVisibleByDefault();
        Sight said = sight(id, byDefault);
        return Sight.say(said) != 0 && Sight.sees(said, byDefault, toldByOthers(id));
    }

    @Override
    default boolean canSee(Player player) {
        return canSee((Entity) player);
    }

    // ----- The player list

    @Override
    default boolean isListed(Player other) {
        return canSee(other) && !UNLISTED.getOrDefault(getUniqueId(), Set.of()).contains(other.getUniqueId());
    }

    @Override
    default boolean unlistPlayer(Player other) {
        Objects.requireNonNull(other, "other");
        return listed(other, false);
    }

    @Override
    default boolean listPlayer(Player other) {
        return listed(Objects.requireNonNull(other, "other"), true);
    }

    private boolean listed(Player other, boolean listed) {
        if (!VEntityBase.there(this) || !VEntityBase.there(other)) {
            return false;
        }
        return ((VPlayer) this).live(() -> {
            if (!VEntityBase.there(other)) {
                return false;
            }
            if (!canSee(other)) {
                if (listed) {
                    throw new IllegalStateException("Player cannot see the player being listed");
                }
                return false;
            }
            Set<UUID> unlisted = UNLISTED.computeIfAbsent(getUniqueId(), k -> ConcurrentHashMap.newKeySet());
            UUID id = other.getUniqueId();
            if (unlisted.contains(id) != listed || !sendListed(id, listed)) {
                return false;
            }
            return listed ? unlisted.remove(id) : unlisted.add(id);
        });
    }

    /** {@code player_info_update} with only {@code UPDATE_LISTED} (action 3 of 8: one bit set byte). */
    private boolean sendListed(UUID other, boolean listed) {
        if (ClientApi.on()) {
            return ClientApi.tabListed(getUniqueId(), other, listed);
        }
        return ClientPackets.send(
                getUniqueId(),
                ClientPackets.of(
                        "minecraft:player_info_update",
                        new ClientPackets.Buf().u8(1 << 3).varInt(1).uuid(other).bool(listed)));
    }

    // ----- Blocking

    /** Vanilla's {@code isBlocking}: using an item that blocks attacks for at least its block delay. */
    @Override
    default boolean isBlocking() {
        if (!hasActiveItem()) {
            return false;
        }
        ItemStack item = getActiveItem();
        BlocksAttacks blocks = item.getData(DataComponentTypes.BLOCKS_ATTACKS);
        return blocks != null && getActiveItemUsedTime() >= Math.round(blocks.blockDelaySeconds() * 20.0F);
    }
}

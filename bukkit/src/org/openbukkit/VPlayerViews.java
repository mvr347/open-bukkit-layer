// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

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
 * off its player list, and the blocking state of its shield.
 */
public interface VPlayerViews extends Player {
    /** Per viewer: the entities whose visibility plugins inverted, with those plugins (a null key for none). */
    Map<UUID, Map<UUID, Set<Object>>> INVERTED = new ConcurrentHashMap<>();
    /** Per viewer: the players taken off its player list. */
    Map<UUID, Set<UUID>> UNLISTED = new ConcurrentHashMap<>();
    /** The plugin key of the deprecated methods without a plugin. */
    Object NO_PLUGIN = new Object();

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
        INVERTED.remove(player);
        UNLISTED.remove(player);
        if (endsWithEntity()) {
            forgetInverted(player);
        }
    }

    /**
     * An entity leaves its world, or its default visibility changed: nobody has it hidden (or
     * shown) any more.
     */
    static void removed(UUID entity) {
        if (endsWithEntity()) {
            forgetInverted(entity);
        }
    }

    /** No plugin inverts the entity's visibility for anybody any more. */
    private static void forgetInverted(UUID entity) {
        for (Map<UUID, Set<Object>> mine : INVERTED.values()) {
            mine.remove(entity);
        }
    }

    /** Whether a plugin inverted the entity's visibility for a player. */
    static boolean inverted(UUID entity) {
        for (Map<UUID, Set<Object>> mine : INVERTED.values()) {
            if (mine.containsKey(entity)) {
                return true;
            }
        }
        return false;
    }

    private Set<Object> inverters(UUID target, boolean create) {
        Map<UUID, Set<Object>> mine = create
                ? INVERTED.computeIfAbsent(getUniqueId(), k -> new ConcurrentHashMap<>())
                : INVERTED.getOrDefault(getUniqueId(), Map.of());
        return create
                ? mine.computeIfAbsent(target, k -> ConcurrentHashMap.newKeySet())
                : mine.getOrDefault(target, Set.of());
    }

    private void invert(Object plugin, Entity entity, boolean hide) {
        if (entity == null) {
            throw new IllegalArgumentException("entity cannot be null");
        }
        if (plugin instanceof Plugin p && !p.isEnabled()) {
            throw new IllegalArgumentException("Plugin (" + p.getName() + ") cannot change visibility while disabled");
        }
        if (entity.getUniqueId().equals(getUniqueId())) {
            return;
        }
        ((VPlayer) this).change(() -> {
            if (entity instanceof VPlayer target) {
                target.requireSession();
            }
            boolean add = hide == entity.isVisibleByDefault();
            Set<Object> by = inverters(entity.getUniqueId(), add);
            if (add == by.contains(plugin)) {
                return;
            }
            boolean changed = add ? by.isEmpty() : by.size() == 1;
            if (changed) {
                PaperRefusals.visibility(this, entity, hide);
                if (!hide && entity instanceof VPlayer shown && NmsMode.running()) {
                    NmsMode.syncProfile(shown);
                }
                Ctx.check(send(getUniqueId(), entity.getUniqueId(), hide), "Player visibility");
            }
            if (add) {
                by.add(plugin);
                if (endsWithEntity()) {
                    Facades.watchHidden(entity);
                }
            } else {
                by.remove(plugin);
            }
            if (changed) {
                if (by.isEmpty()) {
                    INVERTED.get(getUniqueId()).remove(entity.getUniqueId());
                }
                var unlisted = UNLISTED.get(getUniqueId());
                if (hide && unlisted != null) {
                    unlisted.remove(entity.getUniqueId());
                }
                ClientEvents.visibility(this, entity, hide);
            }
        });
    }

    private static int send(UUID viewer, UUID entity, boolean hidden) {
        var s = Native.scratch();
        return SoulPlayers.set_entity_hidden(Ctx.current(), s.uuid(viewer), s.uuid(entity), hidden ? 1 : 0);
    }

    @Override
    default void hideEntity(Plugin plugin, Entity entity) {
        invert(Objects.requireNonNull(plugin, "plugin"), entity, true);
    }

    @Override
    default void showEntity(Plugin plugin, Entity entity) {
        invert(Objects.requireNonNull(plugin, "plugin"), entity, false);
    }

    @Override
    @Deprecated
    default void hidePlayer(Player player) {
        invert(NO_PLUGIN, player, true);
    }

    @Override
    @Deprecated
    default void showPlayer(Player player) {
        invert(NO_PLUGIN, player, false);
    }

    @Override
    default boolean canSee(Entity entity) {
        // a player always sees itself (SPIGOT-7312)
        return entity.getUniqueId().equals(getUniqueId())
                || entity.isVisibleByDefault()
                        == inverters(entity.getUniqueId(), false).isEmpty();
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
        if (!isValid() || !other.isValid()) {
            return false;
        }
        return ((VPlayer) this).live(() -> {
            if (!other.isValid()) {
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

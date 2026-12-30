// SPDX-License-Identifier: GPL-3.0-only
package net.thenextlvl.perworlds.versions.v26_4;

import java.time.Instant;
import java.util.Collection;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Map;
import java.util.Set;
import net.kyori.adventure.key.Key;
import net.thenextlvl.perworlds.data.AdvancementData;
import net.thenextlvl.perworlds.versions.PluginAccess;
import net.thenextlvl.perworlds.versions.VersionHandler;
import org.bukkit.Bukkit;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.advancement.Advancement;
import org.bukkit.advancement.AdvancementProgress;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.entity.Player;
import org.openbukkit.NativeAccess;

/**
 * What PerWorlds needs of a player beyond the Bukkit API on Paper, through the Bukkit API. Same
 * members as the class it replaces.
 */
public final class SimpleVersionHandler extends VersionHandler {
    public SimpleVersionHandler(PluginAccess plugin) {
        super(plugin);
    }

    @Override
    public boolean hasDefaultClock(World world) {
        return world.getDefaultClock() != null;
    }

    @Override
    public boolean isInvulnerable(Player player) {
        return player.isMarkedInvulnerable();
    }

    @Override
    public void setHealth(Player player, float health) {
        player.setHealth(health);
    }

    /** Before a dead player who joined is teleported; its data is set after that. */
    @Override
    public void revive(Player player) {
        AttributeInstance max = player.getAttribute(Attribute.MAX_HEALTH);
        player.setHealth(max == null ? 20.0 : max.getValue());
    }

    @Override
    public Set<AdvancementData> collectAdvancements(Player player) {
        Set<AdvancementData> data = new HashSet<>();
        for (Iterator<Advancement> all = Bukkit.advancementIterator(); all.hasNext(); ) {
            Advancement advancement = all.next();
            AdvancementProgress progress = player.getAdvancementProgress(advancement);
            Map<String, Instant> awarded = new HashMap<>();
            for (String criterion : progress.getAwardedCriteria()) {
                Date when = progress.getDateAwarded(criterion);
                if (when != null) {
                    awarded.put(criterion, when.toInstant());
                }
            }
            if (!awarded.isEmpty()) {
                data.add(AdvancementData.of(advancement, awarded, Set.copyOf(progress.getRemainingCriteria())));
            }
        }
        return data;
    }

    /** The tab a player has open: the server does not tell. */
    @Override
    public Key getLastAdvancementTab(Player player) {
        return null;
    }

    /** Soulshale has no such setting. */
    @Override
    public Collection<String> disabledAdvancements() {
        return Set.of();
    }

    /** Soulshale has no such setting. */
    @Override
    public boolean advancementsDisabled() {
        return false;
    }

    /**
     * The group's advancements in place of the player's, without rewards, messages, toasts and
     * events; none without {@code data}. With a server that cannot do that they stay the same in every
     * group: awarding one through Bukkit gives its rewards again (items, experience).
     */
    @Override
    public void applyAdvancements(Player player, Set<AdvancementData> data, Key selectedTab) {
        Map<String, Map<String, Instant>> progress = new HashMap<>();
        for (AdvancementData advancement : data == null ? Set.<AdvancementData>of() : data) {
            Map<String, Instant> awarded = new HashMap<>();
            advancement.forEachAwardedCriteria(awarded::put);
            progress.put(advancement.getAdvancement().getKey().toString(), awarded);
        }
        try {
            NativeAccess.replaceAdvancements(player, progress);
        } catch (RuntimeException e) {
            plugin.handleError(e, "Failed to update advancements for player {}", player.getName());
        }
    }

    @Override
    public void discoverRecipes(Player player, Set<NamespacedKey> recipes) {
        player.discoverRecipes(recipes);
    }
}

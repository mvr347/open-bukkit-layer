// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_INT;
import static org.openbukkit.Events.str;
import static org.openbukkit.Events.uuid;
import static org.openbukkit.Events.world;

import java.lang.foreign.MemorySegment;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.gson.GsonComponentSerializer;
import org.bukkit.GameMode;
import org.bukkit.entity.Entity;
import org.bukkit.event.EventPriority;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.inventory.ItemStack;
import org.openbukkit.abi.*;

/**
 * {@code PlayerDeathEvent} of servers before events 1.50 ({@link DyingEvents} since), at the native
 * player death, which has begun and cannot be cancelled: the death message and
 * keepInventory go back at once; the drops and the experience it decided replace the
 * player's drops in the drops event that follows (only when the inventory is not kept).
 * With items to keep the server keeps the whole inventory, and the rest is taken out of it here.
 */
final class PlayerDeath extends Events.State {
    /** The drops and experience a player's death event decided, for its drops event. */
    record PendingDrops(List<ItemStack> drops, List<ItemStack> original, int exp, int originalExp) {}

    static final Map<UUID, PendingDrops> PENDING_DROPS = new HashMap<>();

    private final PlayerDeathEvent event;
    private final Component message;
    private final boolean keep;
    private final List<ItemStack> original;
    private final int exp;
    private boolean keepsSome;

    private PlayerDeath(
            MemorySegment e,
            PlayerDeathEvent event,
            Component message,
            boolean keep,
            List<ItemStack> original,
            int exp) {
        super(e);
        this.event = event;
        this.message = message;
        this.keep = keep;
        this.original = original;
        this.exp = exp;
        follow(e, JAVA_INT, SoulEvents.PlayerDeathEvent.keep_inventory, v -> kept(v != 0));
    }

    /** Another plugin of the server decided whether the player keeps its inventory (and level). */
    private void kept(boolean now) {
        event.setKeepInventory(now);
        event.getItemsToKeep().clear();
        event.setKeepLevel(now);
        if (now) {
            event.getDrops().clear();
        } else if (event.getDrops().isEmpty()) {
            event.getDrops().addAll(WorldEvents.copies(original));
        }
    }

    static PlayerDeath of(MemorySegment e) {
        VPlayer player = Layer.server.players.get(uuid(e, SoulEvents.PlayerDeathEvent.player));
        if (player == null) {
            return null;
        }
        PENDING_DROPS.remove(player.getUniqueId());
        if (!Events.listens(EntityDeathEvent.class)) {
            return null;
        }
        VWorld w = world(e, SoulEvents.PlayerDeathEvent.world);
        Entity killer = WorldEvents.entity(w, uuid(e, SoulEvents.PlayerDeathEvent.killer), null);
        String json = str(e, SoulEvents.PlayerDeathEvent.message);
        Component message =
                json.isEmpty() ? null : GsonComponentSerializer.gson().deserialize(json);
        boolean keep = e.get(JAVA_INT, SoulEvents.PlayerDeathEvent.keep_inventory) != 0;
        // What `dropAllDeathLoot` drops: the inventory without Curse of Vanishing, and
        // `getBaseExperienceReward`.
        List<ItemStack> drops = new ArrayList<>();
        int exp = 0;
        if (!keep && player.getGameMode() != GameMode.SPECTATOR) {
            drops = DyingEvents.inventory(player);
            exp = DyingEvents.reward(player);
        }
        String damageType = WorldEvents.key(e, SoulEvents.PlayerDeathEvent.damage_type);
        WorldEvents.lastDamage(player, damageType, killer, null);
        var event = new PlayerDeathEvent(
                player, WorldEvents.source(damageType, killer), drops, exp, 0, 0, 0, message, message != null, keep);
        event.setKeepInventory(keep);
        event.setKeepLevel(keep);
        deathDefaults(event, player);
        return new PlayerDeath(e, event, message, keep, WorldEvents.copies(drops), exp);
    }

    /** Paper's values of a player's death: its death sound, revive health and experience drop. */
    private static void deathDefaults(PlayerDeathEvent event, org.bukkit.entity.Player player) {
        event.setDeathSound(org.bukkit.Sound.ENTITY_PLAYER_DEATH);
        event.setDeathSoundCategory(org.bukkit.SoundCategory.PLAYERS);
        event.setDeathSoundVolume(1.0f);
        event.setDeathSoundPitch(1.0f);
        event.setShouldDropExperience(true);
        try {
            event.setShouldPlayDeathSound(!player.isSilent() && !Boolean.TRUE.equals(VPlayer.SET_HEALTH_DEATH.get()));
            var max = VEntity.attributeQuiet(player, org.bukkit.attribute.Attribute.MAX_HEALTH);
            event.setReviveHealth(max == null ? 20.0 : max.getValue());
        } catch (RuntimeException ex) {
            event.setShouldPlayDeathSound(true);
        }
    }

    /**
     * {@code getItemsToKeep}: those the player has stay in their slots, the others are added to its
     * inventory; everything else leaves it, and the level goes as without a kept inventory.
     */
    private void keepItems() {
        org.bukkit.entity.Player player = event.getEntity();
        var inventory = player.getInventory();
        List<ItemStack> kept = new ArrayList<>(event.getItemsToKeep());
        kept.removeIf(stack -> stack == null || stack.isEmpty());
        for (int i = 0; i < inventory.getSize(); i++) {
            ItemStack stack = inventory.getItem(i);
            if (stack != null && !stack.isEmpty() && !kept.remove(stack)) {
                inventory.setItem(i, null);
            }
        }
        kept.forEach(inventory::addItem);
        if (!event.getKeepLevel()) {
            player.setLevel(event.getNewLevel());
            player.setTotalExperience(event.getNewTotalExp());
            player.setExp(0);
            if (event.getNewExp() > 0) {
                player.giveExp(event.getNewExp());
            }
        }
    }

    @Override
    void stage(EventPriority p) {
        Layer.server.pluginManager.call(event, p);
        if (p == EventPriority.MONITOR) {
            return;
        }
        Component now = event.getShowDeathMessages() ? event.deathMessage() : null;
        if (!java.util.Objects.equals(now, message)) {
            Events.setText(
                    header.get(ADDRESS, SoulEvents.PlayerDeathEvent.message_out),
                    now == null ? "" : Texts.json(now),
                    SoulCore.TEXT_FORMAT_JSON);
        }
        // One native switch keeps inventory and level together.
        keepsSome = !event.getKeepInventory() && !event.getItemsToKeep().isEmpty();
        header.set(JAVA_INT, SoulEvents.PlayerDeathEvent.keep_inventory, event.getKeepInventory() || keepsSome ? 1 : 0);
    }

    @Override
    void done() {
        int dropped = event.shouldDropExperience() ? event.getDroppedExp() : 0;
        if (keepsSome) {
            keepItems();
            if (keep) {
                // the game rule keeps the inventory: the server has no drops event
                org.bukkit.entity.Player player = event.getEntity();
                event.getDrops().stream()
                        .filter(stack -> stack != null && !stack.isEmpty())
                        .forEach(stack -> player.getWorld().dropItemNaturally(player.getLocation(), stack));
            } else {
                PENDING_DROPS.put(
                        event.getEntity().getUniqueId(), new PendingDrops(event.getDrops(), List.of(), dropped, 0));
            }
        } else if (!event.getKeepInventory()) {
            PENDING_DROPS.put(
                    event.getEntity().getUniqueId(),
                    new PendingDrops(event.getDrops(), keep ? List.of() : original, dropped, keep ? 0 : exp));
        } else if (!keep) {
            // A listener kept the inventory: as on Paper its drops still drop (the server's drops
            // event of the kept inventory drops nothing by itself); the level stays with the inventory.
            PENDING_DROPS.put(event.getEntity().getUniqueId(), new PendingDrops(event.getDrops(), List.of(), 0, 0));
        }
    }
}

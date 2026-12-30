// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_DOUBLE;
import static java.lang.foreign.ValueLayout.JAVA_FLOAT;
import static java.lang.foreign.ValueLayout.JAVA_INT;
import static org.openbukkit.Events.str;
import static org.openbukkit.Events.uuid;
import static org.openbukkit.Events.world;

import java.lang.foreign.MemorySegment;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import net.kyori.adventure.text.Component;
import org.bukkit.Sound;
import org.bukkit.SoundCategory;
import org.bukkit.damage.DamageSource;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Pose;
import org.bukkit.event.EventPriority;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.inventory.ItemStack;
import org.openbukkit.abi.*;

/**
 * {@code EntityDeathEvent} and {@code PlayerDeathEvent} on servers that ask before anything of a
 * death happens (events 1.50): a cancelled one leaves the victim as it was, everything else a
 * listener sets goes back in one answer. Older servers: {@link PlayerDeath} and the drops event.
 */
final class DyingEvents {
    private DyingEvents() {}

    /** Where a record has its sound and the rest both events share. */
    private record Fields(
            long drops,
            long dropsOut,
            long experience,
            long sound,
            long category,
            long volume,
            long pitch,
            long plays,
            long revive) {}

    private static final Fields MOB = new Fields(
            SoulEvents.EntityDyingEvent.drops,
            SoulEvents.EntityDyingEvent.drops_out,
            SoulEvents.EntityDyingEvent.experience,
            SoulEvents.EntityDyingEvent.sound,
            SoulEvents.EntityDyingEvent.sound_source,
            SoulEvents.EntityDyingEvent.sound_volume,
            SoulEvents.EntityDyingEvent.sound_pitch,
            SoulEvents.EntityDyingEvent.play_sound,
            SoulEvents.EntityDyingEvent.revive_health);

    private static final Fields PLAYER = new Fields(
            SoulEvents.PlayerDeathEvent.drops,
            SoulEvents.PlayerDeathEvent.drops_out,
            SoulEvents.PlayerDeathEvent.experience,
            SoulEvents.PlayerDeathEvent.sound,
            SoulEvents.PlayerDeathEvent.sound_source,
            SoulEvents.PlayerDeathEvent.sound_volume,
            SoulEvents.PlayerDeathEvent.sound_pitch,
            SoulEvents.PlayerDeathEvent.play_sound,
            SoulEvents.PlayerDeathEvent.revive_health);

    /** The native kind of {@code EntityDeathEvent}. */
    static int kind() {
        return NativeProps.hasEvents50() ? SoulEvents.EVENT_ENTITY_DYING : SoulEvents.EVENT_ENTITY_DROPS;
    }

    /** A dying mob or armor stand. */
    static Events.State mob(MemorySegment e) {
        if (!Events.listens(EntityDeathEvent.class)) {
            return null;
        }
        VWorld w = world(e, SoulEvents.EntityDyingEvent.world);
        String type = WorldEvents.key(e, SoulEvents.EntityDyingEvent.kind);
        if (!(WorldEvents.entity(w, uuid(e, SoulEvents.EntityDyingEvent.entity), type)
                instanceof LivingEntity victim)) {
            return null;
        }
        DamageSource source = source(
                victim,
                WorldEvents.key(e, SoulEvents.EntityDyingEvent.damage_type),
                WorldEvents.entity(w, uuid(e, SoulEvents.EntityDyingEvent.killer), null),
                WorldEvents.knownCause(e, SoulEvents.EntityDyingEvent.origin));
        return new State<>(
                e,
                MOB,
                new EntityDeathEvent(
                        victim, source, WorldEvents.stacks(e, MOB.drops), e.get(JAVA_INT, MOB.experience)));
    }

    /** A dying player. */
    static Events.State player(MemorySegment e) {
        VPlayer player = Layer.server.players.get(uuid(e, SoulEvents.PlayerDeathEvent.player));
        if (player == null || !Events.listens(EntityDeathEvent.class)) {
            return null;
        }
        VWorld w = world(e, SoulEvents.PlayerDeathEvent.world);
        DamageSource source = source(
                player,
                WorldEvents.key(e, SoulEvents.PlayerDeathEvent.damage_type),
                WorldEvents.entity(w, uuid(e, SoulEvents.PlayerDeathEvent.killer), null),
                WorldEvents.knownCause(e, SoulEvents.PlayerDeathEvent.origin));
        return player(e, player, source, WorldEvents.stacks(e, PLAYER.drops));
    }

    /** The death of {@code player}, which drops {@code drops} by the server. */
    static Events.State player(MemorySegment e, Player player, DamageSource source, List<ItemStack> drops) {
        boolean shown = !str(e, SoulEvents.PlayerDeathEvent.message).isEmpty();
        boolean keep = e.get(JAVA_INT, SoulEvents.PlayerDeathEvent.keep_inventory) != 0;
        int fate = e.get(JAVA_INT, SoulEvents.PlayerDeathEvent.level_fate);
        int exp = e.get(JAVA_INT, PLAYER.experience);
        // Another plugin of the server may have decided against the server's keep_inventory already:
        // of a kept inventory nothing drops, and one that is not kept drops. Older servers still
        // list what they would have dropped.
        if (keep && !drops.isEmpty() && VItemStack.unchanged(drops, inventory(player))) {
            drops = new ArrayList<>();
        } else if (!keep && keptByRule(player)) {
            drops = drops.isEmpty() ? inventory(player) : drops;
            exp = exp == 0 ? reward(player) : exp;
        }
        var event = new PlayerDeathEvent(
                player,
                source,
                drops,
                keep ? 0 : exp,
                0,
                Events.fromJson(str(e, SoulEvents.PlayerDeathEvent.full_message)),
                shown);
        event.setKeepInventory(keep);
        event.setKeepLevel(fate == SoulEvents.LEVEL_FATE_WITH_INVENTORY ? keep : fate == SoulEvents.LEVEL_FATE_KEEP);
        event.setNewLevel(e.get(JAVA_INT, SoulEvents.PlayerDeathEvent.new_level));
        event.setNewTotalExp(e.get(JAVA_INT, SoulEvents.PlayerDeathEvent.new_total_experience));
        event.setNewExp(e.get(JAVA_INT, SoulEvents.PlayerDeathEvent.new_experience));
        return new PlayerState(e, event, shown, exp > 0 ? exp : reward(player));
    }

    /** Whether the player keeps its inventory by the server's rules. */
    private static boolean keptByRule(Player player) {
        return player.getGameMode() == org.bukkit.GameMode.SPECTATOR
                || Boolean.TRUE.equals(player.getWorld().getGameRuleValue(org.bukkit.GameRules.KEEP_INVENTORY));
    }

    /** What {@code dropAllDeathLoot} drops: the inventory without Curse of Vanishing. */
    static List<ItemStack> inventory(Player player) {
        List<ItemStack> drops = new ArrayList<>();
        for (ItemStack stack : player.getInventory().getContents()) {
            if (stack != null && !stack.isEmpty() && !vanishes(stack)) {
                drops.add(stack.clone());
            }
        }
        return drops;
    }

    private static boolean vanishes(ItemStack stack) {
        try {
            return stack.containsEnchantment(org.bukkit.enchantments.Enchantment.VANISHING_CURSE);
        } catch (RuntimeException ex) {
            return false;
        }
    }

    /** {@code getBaseExperienceReward} of a player that loses its level. */
    static int reward(Player player) {
        return Math.min(player.getLevel() * 7, 100);
    }

    /**
     * The source of the death: that of the victim's last damage where it was this hit, which also
     * names the direct entity, else one of the type and the killer.
     */
    private static DamageSource source(
            LivingEntity victim, String type, Entity killer, EntityDamageEvent.DamageCause known) {
        WorldEvents.lastDamage(victim, type, killer, known);
        EntityDamageEvent last = victim.getLastDamageCause();
        DamageSource source = WorldEvents.source(type, killer);
        return last != null
                        && last.getDamageSource().getDamageType().equals(source.getDamageType())
                        && Objects.equals(last.getDamageSource().getCausingEntity(), killer)
                ? last.getDamageSource()
                : source;
    }

    private static SoundCategory category(int source) {
        for (SoundCategory c : SoundCategory.values()) {
            if (VPlayerDisplay.source(c) == source) {
                return c;
            }
        }
        return SoundCategory.MASTER;
    }

    /** One death through the priorities. */
    private static class State<E extends EntityDeathEvent> extends Events.State {
        final E event;
        private final Fields at;
        /** The sound the server's event holds. */
        private Sound sound;

        final Shared<List<ItemStack>> drops;

        State(MemorySegment e, Fields at, E event) {
            super(e);
            this.at = at;
            this.event = event;
            dying(true);
            drops = share(Shared.stacks(e, at.drops, at.dropsOut, event.getDrops()));
            sound = BlockFacts.sound(e.get(JAVA_INT, at.sound));
            event.setDeathSound(sound);
            event.setDeathSoundCategory(category(e.get(JAVA_INT, at.category)));
            event.setDeathSoundVolume(e.get(JAVA_FLOAT, at.volume));
            event.setDeathSoundPitch(e.get(JAVA_FLOAT, at.pitch));
            event.setShouldPlayDeathSound(e.get(JAVA_INT, at.plays) != 0 && !ApiEvents.killing(event.getEntity()));
            event.setReviveHealth(e.get(JAVA_DOUBLE, at.revive));
            event.setCancelled(cancelled());
            follow(e, JAVA_INT, at.experience, v -> experience((int) v));
            follow(e, JAVA_DOUBLE, at.revive, event::setReviveHealth);
            follow(e, JAVA_INT, at.plays, v -> event.setShouldPlayDeathSound(v != 0));
            follow(e, JAVA_INT, at.sound, v -> {
                sound = BlockFacts.sound((int) v);
                event.setDeathSound(sound);
            });
            follow(e, JAVA_INT, at.category, v -> event.setDeathSoundCategory(category((int) v)));
            follow(e, JAVA_FLOAT, at.volume, v -> event.setDeathSoundVolume((float) v));
            follow(e, JAVA_FLOAT, at.pitch, v -> event.setDeathSoundPitch((float) v));
        }

        @Override
        void adopt(boolean cancelled) {
            event.setCancelled(cancelled);
        }

        /** Paper's victim is dead for every thread while its death event runs. */
        final void dying(boolean now) {
            if (event.getEntity() instanceof VEntityBase victim) victim.dying = now;
        }

        /** The experience that drops. */
        int experience() {
            return event.getDroppedExp();
        }

        /** Another plugin of the server set it. */
        void experience(int amount) {
            event.setDroppedExp(Math.max(0, amount));
        }

        /** The drops go back. */
        void writeDrops() {
            drops.write();
        }

        /** What other plugins of the server read between the priorities. */
        void write() {
            cancel(event.isCancelled());
            writeDrops();
            header.set(JAVA_INT, at.experience, Math.max(0, experience()));
            header.set(JAVA_DOUBLE, at.revive, event.getReviveHealth());
            boolean plays = event.shouldPlayDeathSound()
                    && event.getDeathSound() != null
                    && event.getDeathSoundCategory() != null;
            header.set(JAVA_INT, at.plays, plays ? 1 : 0);
            if (plays) {
                if (!event.getDeathSound().equals(sound)) {
                    String key = org.bukkit.Registry.SOUND_EVENT
                            .getKeyOrThrow(event.getDeathSound())
                            .toString();
                    header.set(JAVA_INT, at.sound, Api.key(key));
                }
                header.set(JAVA_INT, at.category, VPlayerDisplay.source(event.getDeathSoundCategory()));
                header.set(JAVA_FLOAT, at.volume, event.getDeathSoundVolume());
                header.set(JAVA_FLOAT, at.pitch, event.getDeathSoundPitch());
            }
        }

        @Override
        final void stage(EventPriority p) {
            try {
                Layer.server.pluginManager.call(event, p);
                write();
            } catch (Throwable failure) {
                dying(false);
                throw failure;
            }
        }

        @Override
        void done() {
            dying(false);
            cancel(event.isCancelled());
            if (event.isCancelled()) {
                return;
            }
            if (event.getEntity() instanceof ArmorStand stand && ApiEvents.killing(stand)) {
                // as Paper: a plugin's kill of an armor stand puts it in the dying pose after its death event
                ApiEvents.pose(stand, Pose.STANDING, Pose.DYING);
            }
        }
    }

    /** A player's death: also its message, the inventory and the level. */
    private static final class PlayerState extends State<PlayerDeathEvent> {
        private final Shared<Component> message;
        /** Whether the drops go back even as they are: the server holds others for this decision. */
        private boolean decided;
        /** The experience that drops when the level goes. */
        private int lostExp;

        PlayerState(MemorySegment e, PlayerDeathEvent event, boolean shown, int lostExp) {
            super(e, PLAYER, event);
            this.lostExp = lostExp;
            message = share(Shared.message(
                    e,
                    SoulEvents.PlayerDeathEvent.message,
                    SoulEvents.PlayerDeathEvent.message_out,
                    () -> event.getShowDeathMessages() ? event.deathMessage() : null,
                    now -> {
                        event.deathMessage(now);
                        if (now != null) event.setShowDeathMessages(true);
                    },
                    shown ? event.deathMessage() : null));
            follow(e, JAVA_INT, SoulEvents.PlayerDeathEvent.keep_inventory, v -> kept(v != 0));
            follow(e, JAVA_INT, SoulEvents.PlayerDeathEvent.level_fate, v -> level((int) v));
            follow(e, JAVA_INT, SoulEvents.PlayerDeathEvent.new_level, v -> event.setNewLevel((int) v));
            follow(e, JAVA_INT, SoulEvents.PlayerDeathEvent.new_total_experience, v -> event.setNewTotalExp((int) v));
            follow(e, JAVA_INT, SoulEvents.PlayerDeathEvent.new_experience, v -> event.setNewExp((int) v));
        }

        /**
         * Another plugin of the server decided whether the player keeps its inventory and
         * experience. As the server does then, nothing drops of what is kept (items that drop
         * and stay would exist twice), and what the player has now drops when it is not.
         */
        private void kept(boolean keep) {
            List<ItemStack> drops = event.getDrops();
            event.setKeepInventory(keep);
            event.getItemsToKeep().clear();
            event.setKeepLevel(keep);
            if (keep) {
                drops.clear();
                serverHolds(List.of());
                lostExp = event.getDroppedExp() == 0 ? lostExp : event.getDroppedExp();
                event.setDroppedExp(0);
                return;
            }
            // What a listener added to the drops of a kept inventory stays, nothing the player has is lost.
            List<ItemStack> all = inventory(event.getEntity());
            for (ItemStack stack : all) {
                if (Collections.frequency(drops, stack) < Collections.frequency(all, stack)) {
                    drops.add(stack.clone());
                }
            }
            serverHolds(all);
            dropExp();
        }

        /** What the server drops by itself after a decision about the inventory. */
        private void serverHolds(List<ItemStack> stacks) {
            if (drops.sent()) {
                decided = true;
            } else {
                drops.assume(stacks);
            }
        }

        @Override
        void writeDrops() {
            boolean kept = event.getKeepInventory() || keepsSome();
            if (kept != (header.get(JAVA_INT, SoulEvents.PlayerDeathEvent.keep_inventory) != 0)) {
                // A listener decided. The server drops what the event lists in place of an
                // inventory it takes from the player, and nothing of a kept one by itself.
                if (kept) {
                    serverHolds(List.of());
                } else {
                    decided = true;
                }
            }
            if (decided) {
                decided = false;
                drops.send(event.getDrops());
            } else {
                drops.write();
            }
        }

        private void level(int fate) {
            boolean keep = fate == SoulEvents.LEVEL_FATE_WITH_INVENTORY
                    ? event.getKeepInventory()
                    : fate == SoulEvents.LEVEL_FATE_KEEP;
            event.setKeepLevel(keep);
            if (!keep) {
                dropExp();
            }
        }

        private void dropExp() {
            if (event.getDroppedExp() == 0) {
                event.setDroppedExp(lostExp);
            }
        }

        @Override
        int experience() {
            return event.shouldDropExperience() ? event.getDroppedExp() : 0;
        }

        /** Whether the player keeps only some items: the server keeps all, the rest is taken here. */
        private boolean keepsSome() {
            return !event.getKeepInventory() && !event.getItemsToKeep().isEmpty();
        }

        @Override
        void write() {
            super.write();
            message.write();
            boolean keep = event.getKeepInventory() || keepsSome();
            header.set(JAVA_INT, SoulEvents.PlayerDeathEvent.keep_inventory, keep ? 1 : 0);
            // Until a listener parts them the level goes with the inventory, so another plugin's
            // decision about the inventory still holds for both.
            if (header.get(JAVA_INT, SoulEvents.PlayerDeathEvent.level_fate) != SoulEvents.LEVEL_FATE_WITH_INVENTORY
                    || event.getKeepLevel() != keep) {
                writeLevel();
            }
            header.set(JAVA_INT, SoulEvents.PlayerDeathEvent.new_level, event.getNewLevel());
            header.set(JAVA_INT, SoulEvents.PlayerDeathEvent.new_total_experience, event.getNewTotalExp());
            header.set(JAVA_INT, SoulEvents.PlayerDeathEvent.new_experience, event.getNewExp());
        }

        private void writeLevel() {
            header.set(
                    JAVA_INT,
                    SoulEvents.PlayerDeathEvent.level_fate,
                    event.getKeepLevel() ? SoulEvents.LEVEL_FATE_KEEP : SoulEvents.LEVEL_FATE_RESET);
        }

        @Override
        void done() {
            dying(false);
            cancel(event.isCancelled());
            if (event.isCancelled()) {
                return;
            }
            writeLevel();
            if (event.getShowDeathMessages() && event.deathScreenMessageOverride() != null) {
                Events.setText(
                        header.get(ADDRESS, SoulEvents.PlayerDeathEvent.screen_message_out),
                        Texts.json(event.deathScreenMessageOverride()),
                        SoulCore.TEXT_FORMAT_JSON);
            }
            if (keepsSome()) {
                keepItems();
            }
        }

        /**
         * {@code getItemsToKeep}: those the player has stay in their slots, the others are added to
         * its inventory; everything else leaves it.
         */
        private void keepItems() {
            Player player = event.getEntity();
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
        }
    }
}

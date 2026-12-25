// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.JAVA_FLOAT;
import static java.lang.foreign.ValueLayout.JAVA_INT;

import com.destroystokyo.paper.event.entity.ExperienceOrbMergeEvent;
import com.destroystokyo.paper.event.entity.PreCreatureSpawnEvent;
import com.destroystokyo.paper.event.entity.PreSpawnerSpawnEvent;
import io.papermc.paper.event.entity.EntityDamageItemEvent;
import io.papermc.paper.event.entity.EntityEquipmentChangedEvent;
import io.papermc.paper.event.entity.EntityToggleSitEvent;
import java.lang.foreign.MemorySegment;
import java.util.Map;
import org.bukkit.Location;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.ExperienceOrb;
import org.bukkit.entity.FishHook;
import org.bukkit.entity.HumanEntity;
import org.bukkit.entity.Item;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.entity.CreatureSpawnEvent;
import org.bukkit.event.entity.EntityExhaustionEvent;
import org.bukkit.event.entity.EntityToggleGlideEvent;
import org.bukkit.event.entity.EntityToggleSwimEvent;
import org.bukkit.event.entity.ItemDespawnEvent;
import org.bukkit.event.entity.ItemMergeEvent;
import org.bukkit.event.player.PlayerFishEvent;
import org.bukkit.event.player.PlayerItemBreakEvent;
import org.bukkit.event.player.PlayerItemDamageEvent;
import org.bukkit.event.player.PlayerItemMendEvent;
import org.bukkit.event.player.PlayerLevelChangeEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.openbukkit.abi.SoulEvents;

/**
 * Native gameplay events (events 1.3) → Bukkit events: exhaustion, item durability, breaking
 * and mending, experience levels, gliding, swimming and sitting, item despawning and merging,
 * spawn attempts and fishing.
 */
final class GameplayEvents {
    private GameplayEvents() {}

    static void kinds(Map<Class<? extends Event>, Integer> m) {
        m.put(EntityExhaustionEvent.class, SoulEvents.EVENT_ENTITY_EXHAUSTION);
        m.put(PlayerItemDamageEvent.class, SoulEvents.EVENT_ITEM_DAMAGE);
        m.put(EntityDamageItemEvent.class, SoulEvents.EVENT_ITEM_DAMAGE);
        m.put(PlayerItemBreakEvent.class, SoulEvents.EVENT_ITEM_BREAK);
        m.put(PlayerItemMendEvent.class, SoulEvents.EVENT_PLAYER_ITEM_MEND);
        m.put(PlayerLevelChangeEvent.class, SoulEvents.EVENT_PLAYER_LEVEL_CHANGE);
        m.put(EntityToggleGlideEvent.class, SoulEvents.EVENT_ENTITY_TOGGLE);
        m.put(EntityToggleSwimEvent.class, SoulEvents.EVENT_ENTITY_TOGGLE);
        m.put(EntityToggleSitEvent.class, SoulEvents.EVENT_ENTITY_TOGGLE);
        m.put(ItemDespawnEvent.class, SoulEvents.EVENT_ITEM_DESPAWN);
        m.put(ItemMergeEvent.class, SoulEvents.EVENT_ENTITY_MERGE);
        m.put(ExperienceOrbMergeEvent.class, SoulEvents.EVENT_ENTITY_MERGE);
        m.put(PreCreatureSpawnEvent.class, SoulEvents.EVENT_PRE_CREATURE_SPAWN);
        m.put(PreSpawnerSpawnEvent.class, SoulEvents.EVENT_PRE_CREATURE_SPAWN);
        m.put(PlayerFishEvent.class, SoulEvents.EVENT_PLAYER_FISH);
        m.put(EntityEquipmentChangedEvent.class, SoulEvents.EVENT_EQUIPMENT_CHANGE);
    }

    static Events.State create(int kind, MemorySegment h) {
        return switch (kind) {
            case SoulEvents.EVENT_ENTITY_EXHAUSTION -> exhaustion(h.reinterpret(SoulEvents.ExhaustionEvent.SIZE));
            case SoulEvents.EVENT_ITEM_DAMAGE -> itemDamage(h.reinterpret(SoulEvents.ItemDamageEvent.SIZE));
            case SoulEvents.EVENT_ITEM_BREAK -> itemBreak(h.reinterpret(SoulEvents.EntityItemEvent.SIZE));
            case SoulEvents.EVENT_PLAYER_ITEM_MEND -> mend(h.reinterpret(SoulEvents.ItemMendEvent.SIZE));
            case SoulEvents.EVENT_PLAYER_LEVEL_CHANGE -> level(h.reinterpret(SoulEvents.LevelChangeEvent.SIZE));
            case SoulEvents.EVENT_ENTITY_TOGGLE -> toggle(h.reinterpret(SoulEvents.EntityToggleEvent.SIZE));
            case SoulEvents.EVENT_ITEM_DESPAWN -> despawn(h.reinterpret(SoulEvents.EntityEvent.SIZE));
            case SoulEvents.EVENT_ENTITY_MERGE -> merge(h.reinterpret(SoulEvents.MergeEvent.SIZE));
            case SoulEvents.EVENT_PRE_CREATURE_SPAWN -> preSpawn(h.reinterpret(SoulEvents.PreSpawnEvent.SIZE));
            case SoulEvents.EVENT_PLAYER_FISH -> fish(h.reinterpret(SoulEvents.FishEvent.SIZE));
            case SoulEvents.EVENT_EQUIPMENT_CHANGE -> equipment(h.reinterpret(SoulEvents.EquipmentChangeEvent.SIZE));
            default -> null;
        };
    }

    private static Entity entity(MemorySegment e, long offset) {
        return EntityEvents.entity(e, offset);
    }

    /** One slot of an {@code EntityEquipmentChangedEvent}. */
    private record Change(ItemStack oldItem, ItemStack newItem)
            implements EntityEquipmentChangedEvent.EquipmentChange {}

    /** The changed slots in {@code EquipmentSlot} order, the stacks as copies. */
    private static Events.State equipment(MemorySegment e) {
        if (!Events.listens(EntityEquipmentChangedEvent.class)
                || !(entity(e, SoulEvents.EquipmentChangeEvent.entity) instanceof LivingEntity who)) {
            return null;
        }
        long size = SoulEvents.EquipmentChange.SIZE;
        int n = WorldEvents.count(e, SoulEvents.EquipmentChangeEvent.changes);
        MemorySegment list = WorldEvents.items(e, SoulEvents.EquipmentChangeEvent.changes, size);
        Map<EquipmentSlot, EntityEquipmentChangedEvent.EquipmentChange> changes = new java.util.LinkedHashMap<>();
        for (int i = 0; i < n; i++) {
            MemorySegment c = list.asSlice(i * size, size);
            EquipmentSlot slot = switch (c.get(JAVA_INT, SoulEvents.EquipmentChange.slot)) {
                case 0 -> EquipmentSlot.HAND;
                case 1 -> EquipmentSlot.OFF_HAND;
                case 2 -> EquipmentSlot.FEET;
                case 3 -> EquipmentSlot.LEGS;
                case 4 -> EquipmentSlot.CHEST;
                case 5 -> EquipmentSlot.HEAD;
                case 6 -> EquipmentSlot.BODY;
                case 7 -> EquipmentSlot.SADDLE;
                default -> null;
            };
            if (slot != null) {
                changes.put(
                        slot,
                        new Change(
                                WorldEvents.stack(c, SoulEvents.EquipmentChange.old_item),
                                WorldEvents.stack(c, SoulEvents.EquipmentChange.new_item)));
            }
        }
        return changes.isEmpty() ? null : EventStates.Fire.of(e, new EntityEquipmentChangedEvent(who, changes));
    }

    private static Events.State exhaustion(MemorySegment e) {
        if (!Events.listens(EntityExhaustionEvent.class)
                || !(entity(e, SoulEvents.ExhaustionEvent.player) instanceof HumanEntity who)) {
            return null;
        }
        EntityExhaustionEvent event = new EntityExhaustionEvent(
                who,
                exhaustionReason(e.get(JAVA_INT, SoulEvents.ExhaustionEvent.reason)),
                e.get(JAVA_FLOAT, SoulEvents.ExhaustionEvent.amount));
        return EventStates.Fire.of(
                        e, event, () -> e.set(JAVA_FLOAT, SoulEvents.ExhaustionEvent.amount, event.getExhaustion()))
                .follows(JAVA_FLOAT, SoulEvents.ExhaustionEvent.amount, v -> event.setExhaustion((float) v));
    }

    private static EntityExhaustionEvent.ExhaustionReason exhaustionReason(int r) {
        return switch (r) {
            case SoulEvents.EXHAUSTION_REASON_BLOCK_MINED -> EntityExhaustionEvent.ExhaustionReason.BLOCK_MINED;
            case SoulEvents.EXHAUSTION_REASON_HUNGER_EFFECT -> EntityExhaustionEvent.ExhaustionReason.HUNGER_EFFECT;
            case SoulEvents.EXHAUSTION_REASON_DAMAGED -> EntityExhaustionEvent.ExhaustionReason.DAMAGED;
            case SoulEvents.EXHAUSTION_REASON_ATTACK -> EntityExhaustionEvent.ExhaustionReason.ATTACK;
            case SoulEvents.EXHAUSTION_REASON_JUMP_SPRINT -> EntityExhaustionEvent.ExhaustionReason.JUMP_SPRINT;
            case SoulEvents.EXHAUSTION_REASON_JUMP -> EntityExhaustionEvent.ExhaustionReason.JUMP;
            case SoulEvents.EXHAUSTION_REASON_SWIM -> EntityExhaustionEvent.ExhaustionReason.SWIM;
            case SoulEvents.EXHAUSTION_REASON_WALK_UNDERWATER -> EntityExhaustionEvent.ExhaustionReason.WALK_UNDERWATER;
            case SoulEvents.EXHAUSTION_REASON_WALK_ON_WATER -> EntityExhaustionEvent.ExhaustionReason.WALK_ON_WATER;
            case SoulEvents.EXHAUSTION_REASON_CROUCH -> EntityExhaustionEvent.ExhaustionReason.CROUCH;
            case SoulEvents.EXHAUSTION_REASON_WALK -> EntityExhaustionEvent.ExhaustionReason.WALK;
            case SoulEvents.EXHAUSTION_REASON_REGEN -> EntityExhaustionEvent.ExhaustionReason.REGEN;
            case SoulEvents.EXHAUSTION_REASON_SPRINT -> EntityExhaustionEvent.ExhaustionReason.SPRINT;
            default -> EntityExhaustionEvent.ExhaustionReason.UNKNOWN;
        };
    }

    private static Events.State itemDamage(MemorySegment e) {
        Entity who = entity(e, SoulEvents.ItemDamageEvent.entity);
        ItemStack item = WorldEvents.stack(e, SoulEvents.ItemDamageEvent.item);
        int damage = e.get(JAVA_INT, SoulEvents.ItemDamageEvent.damage);
        if (who instanceof Player p) {
            if (!Events.listens(PlayerItemDamageEvent.class)) {
                return null;
            }
            PlayerItemDamageEvent event =
                    new PlayerItemDamageEvent(p, item, damage, e.get(JAVA_INT, SoulEvents.ItemDamageEvent.original));
            return wearing(
                    e,
                    who,
                    item,
                    EventStates.Fire.of(
                                    e,
                                    event,
                                    () -> e.set(JAVA_INT, SoulEvents.ItemDamageEvent.damage, event.getDamage()))
                            .follows(JAVA_INT, SoulEvents.ItemDamageEvent.damage, v -> event.setDamage((int) v)));
        }
        if (who == null || !Events.listens(EntityDamageItemEvent.class)) {
            return null;
        }
        EntityDamageItemEvent event = new EntityDamageItemEvent(who, item, damage);
        return wearing(
                e,
                who,
                item,
                EventStates.Fire.of(
                                e, event, () -> e.set(JAVA_INT, SoulEvents.ItemDamageEvent.damage, event.getDamage()))
                        .follows(JAVA_INT, SoulEvents.ItemDamageEvent.damage, v -> event.setDamage((int) v)));
    }

    /** The event's item is the one in its slot, as on Paper ({@link WornItem}). */
    private static Events.State wearing(MemorySegment e, Entity who, ItemStack item, EventStates.Fire fire) {
        WornItem worn = WornItem.begin(who, item, null);
        if (worn == null) {
            return fire;
        }
        return fire.then(() -> e.set(
                JAVA_INT,
                SoulEvents.ItemDamageEvent.damage,
                worn.settle(e.get(JAVA_INT, SoulEvents.ItemDamageEvent.damage), fire.cancelled())));
    }

    private static Events.State itemBreak(MemorySegment e) {
        if (!Events.listens(PlayerItemBreakEvent.class)
                || !(entity(e, SoulEvents.EntityItemEvent.entity) instanceof Player p)) {
            return null;
        }
        VItemStack changed = ((VEntity) p).breaking;
        ((VEntity) p).breaking = null;
        return EventStates.Fire.of(
                e,
                new PlayerItemBreakEvent(
                        p, changed != null ? changed : WorldEvents.stack(e, SoulEvents.EntityItemEvent.item)));
    }

    private static EquipmentSlot slot(int s) {
        return switch (s) {
            case 1 -> EquipmentSlot.OFF_HAND;
            case 2 -> EquipmentSlot.FEET;
            case 3 -> EquipmentSlot.LEGS;
            case 4 -> EquipmentSlot.CHEST;
            case 5 -> EquipmentSlot.HEAD;
            case 6 -> EquipmentSlot.BODY;
            case 7 -> EquipmentSlot.SADDLE;
            default -> EquipmentSlot.HAND;
        };
    }

    private static Events.State mend(MemorySegment e) {
        if (!Events.listens(PlayerItemMendEvent.class)
                || !(entity(e, SoulEvents.ItemMendEvent.player) instanceof Player p)
                || !(entity(e, SoulEvents.ItemMendEvent.orb) instanceof ExperienceOrb orb)) {
            return null;
        }
        PlayerItemMendEvent event = new PlayerItemMendEvent(
                p,
                WorldEvents.stack(e, SoulEvents.ItemMendEvent.item),
                slot(e.get(JAVA_INT, SoulEvents.ItemMendEvent.slot)),
                orb,
                e.get(JAVA_INT, SoulEvents.ItemMendEvent.repair),
                e.get(JAVA_INT, SoulEvents.ItemMendEvent.experience));
        return EventStates.Fire.of(
                        e, event, () -> e.set(JAVA_INT, SoulEvents.ItemMendEvent.repair, event.getRepairAmount()))
                .follows(JAVA_INT, SoulEvents.ItemMendEvent.repair, v -> event.setRepairAmount((int) v));
    }

    private static Events.State level(MemorySegment e) {
        if (!Events.listens(PlayerLevelChangeEvent.class)
                || !(entity(e, SoulEvents.LevelChangeEvent.player) instanceof Player p)) {
            return null;
        }
        return EventStates.Fire.of(
                e,
                new PlayerLevelChangeEvent(
                        p,
                        e.get(JAVA_INT, SoulEvents.LevelChangeEvent.old_level),
                        e.get(JAVA_INT, SoulEvents.LevelChangeEvent.new_level)));
    }

    private static Events.State toggle(MemorySegment e) {
        Entity who = entity(e, SoulEvents.EntityToggleEvent.entity);
        boolean on = e.get(JAVA_INT, SoulEvents.EntityToggleEvent.on) != 0;
        if (who == null) {
            return null;
        }
        Event event = switch (e.get(JAVA_INT, SoulEvents.EntityToggleEvent.toggle)) {
            case SoulEvents.TOGGLE_KIND_GLIDE ->
                Events.listens(EntityToggleGlideEvent.class) && who instanceof LivingEntity l
                        ? new EntityToggleGlideEvent(l, on)
                        : null;
            case SoulEvents.TOGGLE_KIND_SWIM ->
                Events.listens(EntityToggleSwimEvent.class) && who instanceof LivingEntity l
                        ? new EntityToggleSwimEvent(l, on)
                        : null;
            case SoulEvents.TOGGLE_KIND_SIT ->
                Events.listens(EntityToggleSitEvent.class) ? new EntityToggleSitEvent(who, on) : null;
            default -> null;
        };
        return EventStates.Fire.of(e, event);
    }

    private static Events.State despawn(MemorySegment e) {
        if (!Events.listens(ItemDespawnEvent.class)
                || !(entity(e, SoulEvents.EntityEvent.entity) instanceof Item item)) {
            return null;
        }
        return EventStates.Fire.of(e, new ItemDespawnEvent(item, item.getLocation()));
    }

    private static Events.State merge(MemorySegment e) {
        Entity source = entity(e, SoulEvents.MergeEvent.entity);
        Entity target = entity(e, SoulEvents.MergeEvent.target);
        if (source instanceof Item from && target instanceof Item to && Events.listens(ItemMergeEvent.class)) {
            return EventStates.Fire.of(e, new ItemMergeEvent(from, to));
        }
        if (source instanceof ExperienceOrb from
                && target instanceof ExperienceOrb to
                && Events.listens(ExperienceOrbMergeEvent.class)) {
            return EventStates.Fire.of(e, new ExperienceOrbMergeEvent(to, from));
        }
        return null;
    }

    private static Events.State preSpawn(MemorySegment e) {
        Location at = Events.location(e, SoulEvents.PreSpawnEvent.at);
        EntityType type = VEntity.typeOf(WorldEvents.key(e, SoulEvents.PreSpawnEvent.kind));
        if (at.getWorld() == null || type == null) {
            return null;
        }
        PreCreatureSpawnEvent event;
        if (e.get(JAVA_INT, SoulEvents.PreSpawnEvent.reason) == SoulEvents.SPAWN_REASON_SPAWNER) {
            if (!Events.listens(PreSpawnerSpawnEvent.class) && !Events.listens(PreCreatureSpawnEvent.class)) {
                return null;
            }
            int[] p = WorldEvents.pos(e, SoulEvents.PreSpawnEvent.spawner);
            event = new PreSpawnerSpawnEvent(at, type, new Location(at.getWorld(), p[0], p[1], p[2]));
        } else {
            if (!Events.listens(PreCreatureSpawnEvent.class)) {
                return null;
            }
            event = new PreCreatureSpawnEvent(at, type, CreatureSpawnEvent.SpawnReason.NATURAL);
        }
        PreCreatureSpawnEvent ev = event;
        return EventStates.Fire.of(
                        e, ev, () -> e.set(JAVA_INT, SoulEvents.PreSpawnEvent.abort, ev.shouldAbortSpawn() ? 1 : 0))
                .followsFlag(SoulEvents.PreSpawnEvent.abort, ev::setShouldAbortSpawn);
    }

    private static Events.State fish(MemorySegment e) {
        if (!Events.listens(PlayerFishEvent.class) || !(entity(e, SoulEvents.FishEvent.player) instanceof Player p)) {
            return null;
        }
        Entity hookEntity = entity(e, SoulEvents.FishEvent.hook);
        FishHook hook = hookEntity instanceof FishHook f ? f : null;
        Entity caught = entity(e, SoulEvents.FishEvent.caught);
        PlayerFishEvent.State state = switch (e.get(JAVA_INT, SoulEvents.FishEvent.state)) {
            case SoulEvents.FISH_STATE_CAUGHT_ENTITY -> PlayerFishEvent.State.CAUGHT_ENTITY;
            case SoulEvents.FISH_STATE_CAUGHT_FISH -> PlayerFishEvent.State.CAUGHT_FISH;
            case SoulEvents.FISH_STATE_IN_GROUND -> PlayerFishEvent.State.IN_GROUND;
            case SoulEvents.FISH_STATE_REEL_IN -> PlayerFishEvent.State.REEL_IN;
            default -> PlayerFishEvent.State.FISHING;
        };
        java.util.UUID caughtId = Events.uuid(e, SoulEvents.FishEvent.caught);
        if (state == PlayerFishEvent.State.CAUGHT_FISH
                && caught == null
                && !caughtId.equals(WorldEvents.NIL)
                && p.getWorld() instanceof VWorld w) {
            // The catch is not in the world yet.
            caught = VEntity.pending(w, caughtId, EntityType.ITEM, hook != null ? hook.getLocation() : p.getLocation());
        }
        EquipmentSlot hand =
                e.get(JAVA_INT, SoulEvents.FishEvent.hand) == 1 ? EquipmentSlot.OFF_HAND : EquipmentSlot.HAND;
        PlayerFishEvent event = new PlayerFishEvent(p, caught, hook, hand, state);
        event.setExpToDrop(e.get(JAVA_INT, SoulEvents.FishEvent.experience));
        return EventStates.Fire.of(
                        e, event, () -> e.set(JAVA_INT, SoulEvents.FishEvent.experience, event.getExpToDrop()))
                .follows(JAVA_INT, SoulEvents.FishEvent.experience, v -> event.setExpToDrop((int) v));
    }
}

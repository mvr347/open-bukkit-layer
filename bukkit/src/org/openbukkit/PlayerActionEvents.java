// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;
import static org.openbukkit.Events.uuid;

import com.destroystokyo.paper.event.player.PlayerAdvancementCriterionGrantEvent;
import com.destroystokyo.paper.event.player.PlayerRecipeBookClickEvent;
import io.papermc.paper.event.player.PlayerPickBlockEvent;
import io.papermc.paper.event.player.PlayerPickEntityEvent;
import io.papermc.paper.event.player.PlayerPickItemEvent;
import io.papermc.paper.event.player.PlayerTrackEntityEvent;
import io.papermc.paper.event.player.PlayerUntrackEntityEvent;
import java.lang.foreign.MemorySegment;
import java.util.Map;
import java.util.UUID;
import org.bukkit.GameEvent;
import org.bukkit.NamespacedKey;
import org.bukkit.Registry;
import org.bukkit.block.Block;
import org.bukkit.entity.AbstractArrow;
import org.bukkit.entity.Egg;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.event.Event;
import org.bukkit.event.block.BlockReceiveGameEvent;
import org.bukkit.event.player.PlayerBucketEmptyEvent;
import org.bukkit.event.player.PlayerBucketEvent;
import org.bukkit.event.player.PlayerBucketFillEvent;
import org.bukkit.event.player.PlayerEggThrowEvent;
import org.bukkit.event.player.PlayerLocaleChangeEvent;
import org.bukkit.event.player.PlayerPickupArrowEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.openbukkit.abi.SoulCore;
import org.openbukkit.abi.SoulEvents;

/**
 * Native player actions and block reactions → Bukkit events: buckets, the client's language,
 * thrown eggs, picked up arrows, picked blocks and entities, recipe book clicks, advancement criteria,
 * game events reaching sculk blocks, and the entities the tracker shows a player and stops showing.
 */
final class PlayerActionEvents {
    private PlayerActionEvents() {}

    static void kinds(Map<Class<? extends Event>, Integer> m) {
        m.put(PlayerBucketEmptyEvent.class, SoulEvents.EVENT_PLAYER_BUCKET);
        m.put(PlayerBucketFillEvent.class, SoulEvents.EVENT_PLAYER_BUCKET);
        m.put(PlayerLocaleChangeEvent.class, SoulEvents.EVENT_PLAYER_LOCALE_CHANGE);
        m.put(PlayerEggThrowEvent.class, SoulEvents.EVENT_PLAYER_EGG_THROW);
        m.put(PlayerPickupArrowEvent.class, SoulEvents.EVENT_PLAYER_PICKUP_ARROW);
        m.put(PlayerPickItemEvent.class, SoulEvents.EVENT_PLAYER_PICK_BLOCK);
        m.put(PlayerPickBlockEvent.class, SoulEvents.EVENT_PLAYER_PICK_BLOCK);
        m.put(PlayerPickEntityEvent.class, SoulEvents.EVENT_PLAYER_PICK_ENTITY);
        m.put(PlayerRecipeBookClickEvent.class, SoulEvents.EVENT_PLAYER_RECIPE_BOOK_CLICK);
        m.put(PlayerAdvancementCriterionGrantEvent.class, SoulEvents.EVENT_PLAYER_ADVANCEMENT_CRITERION);
        m.put(BlockReceiveGameEvent.class, SoulEvents.EVENT_BLOCK_RECEIVE_GAME_EVENT);
        m.put(PlayerTrackEntityEvent.class, SoulEvents.EVENT_PLAYER_TRACK_ENTITY);
        m.put(PlayerUntrackEntityEvent.class, SoulEvents.EVENT_PLAYER_UNTRACK_ENTITY);
    }

    static Events.State create(int kind, MemorySegment h) {
        return switch (kind) {
            case SoulEvents.EVENT_PLAYER_BUCKET -> bucket(h.reinterpret(SoulEvents.BucketEvent.SIZE));
            case SoulEvents.EVENT_PLAYER_LOCALE_CHANGE -> locale(h.reinterpret(SoulEvents.LocaleChangeEvent.SIZE));
            case SoulEvents.EVENT_PLAYER_EGG_THROW -> egg(h.reinterpret(SoulEvents.EggThrowEvent.SIZE));
            case SoulEvents.EVENT_PLAYER_PICKUP_ARROW -> arrow(h.reinterpret(SoulEvents.PickupArrowEvent.SIZE));
            case SoulEvents.EVENT_PLAYER_PICK_BLOCK, SoulEvents.EVENT_PLAYER_PICK_ENTITY ->
                pick(kind, h.reinterpret(SoulEvents.PickItemEvent.SIZE));
            case SoulEvents.EVENT_PLAYER_RECIPE_BOOK_CLICK ->
                recipe(h.reinterpret(SoulEvents.RecipeBookClickEvent.SIZE));
            case SoulEvents.EVENT_PLAYER_ADVANCEMENT_CRITERION ->
                criterion(h.reinterpret(SoulEvents.AdvancementCriterionEvent.SIZE));
            case SoulEvents.EVENT_BLOCK_RECEIVE_GAME_EVENT -> gameEvent(h.reinterpret(SoulEvents.BlockGameEvent.SIZE));
            case SoulEvents.EVENT_PLAYER_TRACK_ENTITY, SoulEvents.EVENT_PLAYER_UNTRACK_ENTITY ->
                track(kind, h.reinterpret(SoulEvents.TrackEntityEvent.SIZE));
            default -> null;
        };
    }

    private static VPlayer player(MemorySegment e, long offset) {
        return Layer.server.players.get(uuid(e, offset));
    }

    private static Events.State bucket(MemorySegment e) {
        boolean empty = e.get(JAVA_INT, SoulEvents.BucketEvent.action) == SoulEvents.BUCKET_ACTION_EMPTY;
        VWorld w = Events.world(e, SoulEvents.BucketEvent.world);
        VPlayer p = player(e, SoulEvents.BucketEvent.player);
        if (w == null
                || p == null
                || !Events.listens(empty ? PlayerBucketEmptyEvent.class : PlayerBucketFillEvent.class)) {
            return null;
        }
        Block block = WorldEvents.block(w, WorldEvents.pos(e, SoulEvents.BucketEvent.pos));
        Block clicked = WorldEvents.block(w, WorldEvents.pos(e, SoulEvents.BucketEvent.clicked));
        ItemStack bucket = WorldEvents.stack(e, SoulEvents.BucketEvent.bucket);
        ItemStack result = WorldEvents.stack(e, SoulEvents.BucketEvent.result);
        EquipmentSlot hand = e.get(JAVA_INT, SoulEvents.BucketEvent.hand) == SoulCore.HAND_OFF
                ? EquipmentSlot.OFF_HAND
                : EquipmentSlot.HAND;
        var face = WorldEvents.face(e.get(JAVA_INT, SoulEvents.BucketEvent.face));
        PlayerBucketEvent event = empty
                ? new PlayerBucketEmptyEvent(p, block, clicked, face, bucket.getType(), result, hand)
                : new PlayerBucketFillEvent(p, block, clicked, face, bucket.getType(), result, hand);
        ItemStack[] written = {result.clone()};
        return EventStates.Fire.of(e, event, () -> {
            ItemStack now = event.getItemStack();
            if (now != null && !now.equals(written[0])) {
                written[0] = now.clone();
                e.set(
                        JAVA_LONG,
                        SoulEvents.BucketEvent.result,
                        now.isEmpty() ? SoulCore.ITEM_STACK_EMPTY : Api.stack(VItemStack.snbt(now)));
            }
        });
    }

    private static Events.State locale(MemorySegment e) {
        VPlayer p = player(e, SoulEvents.LocaleChangeEvent.player);
        if (p == null || !Events.listens(PlayerLocaleChangeEvent.class)) {
            return null;
        }
        return EventStates.Fire.of(
                e, new PlayerLocaleChangeEvent(p, Events.str(e, SoulEvents.LocaleChangeEvent.locale)));
    }

    private static Events.State egg(MemorySegment e) {
        VWorld w = Events.world(e, SoulEvents.EggThrowEvent.world);
        VPlayer p = player(e, SoulEvents.EggThrowEvent.player);
        if (w == null
                || p == null
                || !Events.listens(PlayerEggThrowEvent.class)
                || !(WorldEvents.entity(w, uuid(e, SoulEvents.EggThrowEvent.egg), "minecraft:egg")
                        instanceof Egg egg)) {
            return null;
        }
        EntityType type = VEntity.typeOf(WorldEvents.key(e, SoulEvents.EggThrowEvent.hatch_type));
        int hatches = e.get(JAVA_INT, SoulEvents.EggThrowEvent.hatches);
        var event = new PlayerEggThrowEvent(
                p,
                egg,
                e.get(JAVA_INT, SoulEvents.EggThrowEvent.hatching) != 0,
                (byte) Math.min(hatches, Byte.MAX_VALUE),
                type == null ? EntityType.CHICKEN : type);
        return EventStates.Fire.of(e, event, () -> {
                    e.set(JAVA_INT, SoulEvents.EggThrowEvent.hatching, event.isHatching() ? 1 : 0);
                    e.set(JAVA_INT, SoulEvents.EggThrowEvent.hatches, Math.max(0, event.getNumHatches()));
                    e.set(
                            JAVA_INT,
                            SoulEvents.EggThrowEvent.hatch_type,
                            Api.key(event.getHatchingType().getKey().toString()));
                })
                .follows(
                        JAVA_INT,
                        SoulEvents.EggThrowEvent.hatches,
                        v -> event.setNumHatches((byte) Math.min((int) v, Byte.MAX_VALUE)))
                .followsFlag(SoulEvents.EggThrowEvent.hatching, event::setHatching);
    }

    /**
     * An arrow or trident a player picks up. As on Paper, the event's item is an item entity of
     * the arrow's stack at its place that never joins the world. It shares the handler list of
     * {@code PlayerPickupItemEvent}, whose listeners get it too.
     */
    private static Events.State arrow(MemorySegment e) {
        VWorld w = Events.world(e, SoulEvents.PickupArrowEvent.world);
        VPlayer p = player(e, SoulEvents.PickupArrowEvent.player);
        if (w == null
                || p == null
                || !Events.listens(PlayerPickupArrowEvent.class)
                || !(WorldEvents.entity(w, uuid(e, SoulEvents.PickupArrowEvent.arrow), null)
                        instanceof AbstractArrow arrow)) {
            return null;
        }
        ItemStack stack = WorldEvents.stack(e, SoulEvents.PickupArrowEvent.item);
        return EventStates.Fire.of(
                e, new PlayerPickupArrowEvent(p, PaperEvents.droppedItem(w, arrow.getLocation(), stack), arrow));
    }

    /**
     * A player picks a block or an entity (middle click): Paper's {@code PlayerPickBlockEvent} or
     * {@code PlayerPickEntityEvent} with the slots the server would use; the slots a plugin sets
     * go back.
     */
    private static Events.State pick(int kind, MemorySegment e) {
        VPlayer p = player(e, SoulEvents.PickItemEvent.player);
        VWorld w = Events.world(e, SoulEvents.PickItemEvent.world);
        if (w == null && p != null && p.getWorld() instanceof VWorld own) {
            w = own;
        }
        if (p == null || w == null) {
            return null;
        }
        ItemStack stack = WorldEvents.stack(e, SoulEvents.PickItemEvent.item);
        boolean data = e.get(JAVA_INT, SoulEvents.PickItemEvent.include_data) != 0;
        int target = e.get(JAVA_INT, SoulEvents.PickItemEvent.target_slot);
        int source = e.get(JAVA_INT, SoulEvents.PickItemEvent.source_slot);
        PlayerPickItemEvent event;
        if (kind == SoulEvents.EVENT_PLAYER_PICK_BLOCK) {
            if (!Events.listens(PlayerPickBlockEvent.class)) {
                return null;
            }
            Block block = WorldEvents.block(w, WorldEvents.pos(e, SoulEvents.PickItemEvent.pos));
            event = new PlayerPickBlockEvent(p, block, stack, data, target, source);
        } else {
            Entity picked = WorldEvents.entity(w, uuid(e, SoulEvents.PickItemEvent.entity), null);
            if (picked == null || !Events.listens(PlayerPickEntityEvent.class)) {
                return null;
            }
            event = new PlayerPickEntityEvent(p, picked, stack, data, target, source);
        }
        return EventStates.Fire.of(e, event, () -> {
                    e.set(JAVA_INT, SoulEvents.PickItemEvent.target_slot, event.getTargetSlot());
                    e.set(JAVA_INT, SoulEvents.PickItemEvent.source_slot, event.getSourceSlot());
                })
                .follows(JAVA_INT, SoulEvents.PickItemEvent.source_slot, v -> event.setSourceSlot((int) v))
                .follows(JAVA_INT, SoulEvents.PickItemEvent.target_slot, v -> event.setTargetSlot((int) v));
    }

    private static Events.State recipe(MemorySegment e) {
        VPlayer p = player(e, SoulEvents.RecipeBookClickEvent.player);
        NamespacedKey key = NamespacedKey.fromString(Events.str(e, SoulEvents.RecipeBookClickEvent.recipe));
        if (p == null || key == null || !Events.listens(PlayerRecipeBookClickEvent.class)) {
            return null;
        }
        var event =
                new PlayerRecipeBookClickEvent(p, key, e.get(JAVA_INT, SoulEvents.RecipeBookClickEvent.make_all) != 0);
        // the recipe a plugin sets instead is not taken (the record has no room for it)
        return EventStates.Fire.of(
                        e,
                        event,
                        () -> e.set(JAVA_INT, SoulEvents.RecipeBookClickEvent.make_all, event.isMakeAll() ? 1 : 0))
                .followsFlag(SoulEvents.RecipeBookClickEvent.make_all, event::setMakeAll);
    }

    private static Events.State criterion(MemorySegment e) {
        VPlayer p = player(e, SoulEvents.AdvancementCriterionEvent.player);
        NamespacedKey key = NamespacedKey.fromString(Events.str(e, SoulEvents.AdvancementCriterionEvent.advancement));
        if (p == null || key == null || !Events.listens(PlayerAdvancementCriterionGrantEvent.class)) {
            return null;
        }
        var advancement = Layer.server.getAdvancement(key);
        if (advancement == null) {
            return null;
        }
        return EventStates.Fire.of(
                e,
                new PlayerAdvancementCriterionGrantEvent(
                        p, advancement, Events.str(e, SoulEvents.AdvancementCriterionEvent.criterion)));
    }

    private static Events.State gameEvent(MemorySegment e) {
        VWorld w = Events.world(e, SoulEvents.BlockGameEvent.world);
        if (w == null || !Events.listens(BlockReceiveGameEvent.class)) {
            return null;
        }
        NamespacedKey key = NamespacedKey.fromString(WorldEvents.key(e, SoulEvents.BlockGameEvent.event));
        GameEvent event = key == null ? null : Registry.GAME_EVENT.get(key);
        if (event == null) {
            return null;
        }
        UUID id = uuid(e, SoulEvents.BlockGameEvent.source);
        VPlayer p = Layer.server.players.get(id);
        Entity source = p != null ? p : id.equals(WorldEvents.NIL) ? null : WorldEvents.entity(w, id, null);
        return EventStates.Fire.of(
                e,
                new BlockReceiveGameEvent(
                        event, WorldEvents.block(w, WorldEvents.pos(e, SoulEvents.BlockGameEvent.pos)), source));
    }

    /**
     * Paper's {@code PlayerTrackEntityEvent} (cancelled, the player is not sent the spawn) and
     * {@code PlayerUntrackEntityEvent} from the server's tracker. An entity that left its world
     * answers as Paper's removed entity, from the place the server reports it was last.
     */
    private static Events.State track(int kind, MemorySegment e) {
        boolean untrack = kind == SoulEvents.EVENT_PLAYER_UNTRACK_ENTITY;
        VPlayer p = player(e, SoulEvents.TrackEntityEvent.player);
        var at = Events.location(e, SoulEvents.TrackEntityEvent.at);
        if (p == null
                || !(at.getWorld() instanceof VWorld w)
                || !Events.listens(untrack ? PlayerUntrackEntityEvent.class : PlayerTrackEntityEvent.class)) {
            return null;
        }
        Entity entity = WorldEvents.entity(
                w, uuid(e, SoulEvents.TrackEntityEvent.entity), WorldEvents.key(e, SoulEvents.TrackEntityEvent.kind));
        if (entity == null) {
            return null;
        }
        if (entity instanceof VEntityBase b) {
            b.networkIdIs(e.get(JAVA_INT, SoulEvents.TrackEntityEvent.network_id));
        }
        if (!untrack) {
            return EventStates.Fire.of(e, new PlayerTrackEntityEvent(p, entity));
        }
        if (e.get(JAVA_INT, SoulEvents.TrackEntityEvent.removed) != 0 && entity instanceof VEntity v) {
            v.leftWorld(at);
        }
        return EventStates.Fire.of(e, new PlayerUntrackEntityEvent(p, entity));
    }
}

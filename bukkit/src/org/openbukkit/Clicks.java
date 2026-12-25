// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.JAVA_DOUBLE;
import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;
import static org.openbukkit.Events.uuid;
import static org.openbukkit.Events.world;

import java.lang.foreign.MemorySegment;
import org.bukkit.FluidCollisionMode;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.event.Event;
import org.bukkit.event.EventPriority;
import org.bukkit.event.block.Action;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.util.RayTraceResult;
import org.bukkit.util.Vector;
import org.openbukkit.abi.SoulCore;
import org.openbukkit.abi.SoulEvents;

/**
 * {@code PlayerInteractEvent} of a player's click or step. Its two results are apart, as on Paper:
 * a listener refuses the block, the item in the hand or both. A server before events 1.67 knows
 * only a cancelled click, there either result refuses all of it.
 */
final class Clicks extends Events.State {
    private static final long REFUSED = SoulEvents.InteractEvent.refused;

    /** The last click on a block a listener heard of: the item's use right after belongs to it. */
    record Last(Block block, EquipmentSlot hand, ItemStack item, boolean refused) {}

    private final PlayerInteractEvent event;
    private final VPlayer player;
    private final int action;
    /** Whether a listener of this layer refused the item, not another plugin of the server. */
    private boolean itemRefusedHere;

    private Clicks(MemorySegment e, VPlayer player, int action, PlayerInteractEvent event) {
        super(e);
        this.player = player;
        this.action = action;
        this.event = event;
        if (apart()) {
            refused(e.get(JAVA_LONG, REFUSED));
            follow(e, JAVA_LONG, REFUSED, v -> refused((long) v));
        }
        if (cancelled()) {
            event.setCancelled(true);
        }
    }

    static Events.State of(MemorySegment e) {
        VPlayer player = Layer.server.players.get(uuid(e, SoulEvents.InteractEvent.player));
        VWorld w = world(e, SoulEvents.InteractEvent.world);
        if (player == null || w == null || !Events.listens(PlayerInteractEvent.class)) {
            return null;
        }
        int action = e.get(JAVA_INT, SoulEvents.InteractEvent.action);
        EquipmentSlot hand = e.get(JAVA_INT, SoulEvents.InteractEvent.hand) == SoulCore.HAND_OFF
                ? EquipmentSlot.OFF_HAND
                : EquipmentSlot.HAND;
        ItemStack item =
                action == SoulEvents.INTERACT_PHYSICAL ? null : WorldEvents.stack(e, SoulEvents.InteractEvent.item);
        if (item != null && item.isEmpty()) {
            item = null;
        }
        return switch (action) {
            case SoulEvents.INTERACT_USE_ITEM -> inAir(e, player, w, hand, item);
            case SoulEvents.INTERACT_LEFT_CLICK_AIR -> swing(e, player, w, item);
            default -> {
                boolean step = action == SoulEvents.INTERACT_PHYSICAL;
                Block block = WorldEvents.block(w, WorldEvents.pos(e, SoulEvents.InteractEvent.pos));
                BlockFace face =
                        step ? BlockFace.SELF : WorldEvents.face(e.get(JAVA_INT, SoulEvents.InteractEvent.face));
                Action what = step
                        ? Action.PHYSICAL
                        : action == SoulEvents.INTERACT_LEFT_CLICK_BLOCK
                                ? Action.LEFT_CLICK_BLOCK
                                : Action.RIGHT_CLICK_BLOCK;
                // A step on a pressure plate or farmland uses no hand (Paper: none).
                yield new Clicks(
                        e,
                        player,
                        action,
                        new PlayerInteractEvent(player, what, item, block, face, step ? null : hand, cursor(e)));
            }
        };
    }

    /**
     * The use of an item in the air. Paper asks what the player looks at: the block of the click
     * just before gets no second event, what was refused there counts; another one gets a click
     * whose block is refused already.
     */
    private static Clicks inAir(MemorySegment e, VPlayer player, VWorld w, EquipmentSlot hand, ItemStack item) {
        if (item == null) {
            // An empty hand uses nothing: Paper has no event.
            return null;
        }
        Last last = player.lastClick;
        Location eye = player.getEyeLocation();
        RayTraceResult hit = w.rayTraceBlocks(
                eye,
                eye.getDirection(),
                range(player, Attribute.BLOCK_INTERACTION_RANGE),
                FluidCollisionMode.NEVER,
                false);
        PlayerInteractEvent event;
        if (hit == null || hit.getHitBlock() == null) {
            // Paper names SOUTH for a click into the air.
            event = new PlayerInteractEvent(player, Action.RIGHT_CLICK_AIR, item, null, BlockFace.SOUTH, hand);
        } else {
            Block block = hit.getHitBlock();
            player.lastClick = null;
            if (last != null && last.hand == hand && last.block.equals(block) && item.isSimilar(last.item)) {
                if (last.refused) {
                    e.set(JAVA_INT, SoulCore.EventHeader.cancelled, 1);
                }
                return null;
            }
            Vector at = hit.getHitPosition().subtract(new Vector(block.getX(), block.getY(), block.getZ()));
            event = new PlayerInteractEvent(
                    player, Action.RIGHT_CLICK_BLOCK, item, block, hit.getHitBlockFace(), hand, at);
            event.setUseInteractedBlock(Event.Result.DENY);
        }
        return new Clicks(e, player, SoulEvents.INTERACT_USE_ITEM, event);
    }

    /**
     * A swing. Paper tells of one that hits nothing the player looks at, and of one at a block in
     * adventure mode; what the listeners answer changes nothing.
     */
    private static Clicks swing(MemorySegment e, VPlayer player, VWorld w, ItemStack item) {
        Location eye = player.getEyeLocation();
        double reach = range(player, Attribute.ENTITY_INTERACTION_RANGE);
        RayTraceResult hit = w.rayTrace(
                eye,
                eye.getDirection(),
                Math.max(range(player, Attribute.BLOCK_INTERACTION_RANGE), reach),
                FluidCollisionMode.NEVER,
                false,
                0,
                other -> !other.equals(player)
                        && player.canSee(other)
                        && VEntityLiving.pickable(other)
                        && !rideTogether(player, other));
        GameMode mode = player.getGameMode();
        PlayerInteractEvent event;
        if (hit != null && hit.getHitBlock() != null && mode == GameMode.ADVENTURE) {
            event = new PlayerInteractEvent(
                    player,
                    Action.LEFT_CLICK_BLOCK,
                    item,
                    hit.getHitBlock(),
                    hit.getHitBlockFace(),
                    EquipmentSlot.HAND);
        } else if (hit == null
                || mode != GameMode.CREATIVE
                        && hit.getHitEntity() != null
                        && hit.getHitPosition().distanceSquared(eye.toVector()) > reach * reach) {
            event = new PlayerInteractEvent(
                    player, Action.LEFT_CLICK_AIR, item, null, BlockFace.SOUTH, EquipmentSlot.HAND);
        } else {
            return null;
        }
        return new Clicks(e, player, SoulEvents.INTERACT_LEFT_CLICK_AIR, event);
    }

    private static boolean rideTogether(VPlayer player, org.bukkit.entity.Entity other) {
        return player.getVehicle() != null && root(player).equals(root(other));
    }

    private static org.bukkit.entity.Entity root(org.bukkit.entity.Entity e) {
        for (var v = e.getVehicle(); v != null; v = e.getVehicle()) {
            e = v;
        }
        return e;
    }

    private static double range(VPlayer player, Attribute kind) {
        AttributeInstance range = player.getAttribute(kind);
        return range == null ? kind == Attribute.BLOCK_INTERACTION_RANGE ? 4.5 : 3 : range.getValue();
    }

    /** Where on the block the cursor of a use is (Bukkit's {@code getClickedPosition}); null for none (or before events 1.11). */
    private static Vector cursor(MemorySegment e) {
        if (!has(e, SoulEvents.InteractEvent.has_cursor, JAVA_INT.byteSize())
                || e.get(JAVA_INT, SoulEvents.InteractEvent.has_cursor) == 0) {
            return null;
        }
        long at = SoulEvents.InteractEvent.cursor;
        return new Vector(
                e.get(JAVA_DOUBLE, at + SoulCore.Vec3.x),
                e.get(JAVA_DOUBLE, at + SoulCore.Vec3.y),
                e.get(JAVA_DOUBLE, at + SoulCore.Vec3.z));
    }

    /** Whether the server's record has the field of {@code size} bytes at {@code field}. */
    private static boolean has(MemorySegment e, long field, long size) {
        return Integer.toUnsignedLong(e.get(JAVA_INT, SoulCore.EventHeader.size)) >= field + size;
    }

    /** Whether the server keeps what is refused of the block and of the item apart here. */
    private boolean apart() {
        return (action == SoulEvents.INTERACT_USE_ON_BLOCK || action == SoulEvents.INTERACT_LEFT_CLICK_BLOCK)
                && has(header, REFUSED, JAVA_LONG.byteSize());
    }

    /** What the server or another plugin refused so far goes to the event. */
    private void refused(long parts) {
        if ((parts & SoulEvents.CLICK_PART_BLOCK) != 0) {
            event.setUseInteractedBlock(Event.Result.DENY);
        } else if (event.useInteractedBlock() == Event.Result.DENY) {
            event.setUseInteractedBlock(Event.Result.ALLOW);
        }
        if ((parts & SoulEvents.CLICK_PART_ITEM) != 0) {
            event.setUseItemInHand(Event.Result.DENY);
        } else if ((parts & SoulEvents.CLICK_PART_PASS) != 0) {
            event.setUseItemInHand(Event.Result.ALLOW);
        } else if (event.useItemInHand() == Event.Result.DENY) {
            event.setUseItemInHand(Event.Result.DEFAULT);
        }
    }

    @Override
    void adopt(boolean cancelled) {
        if (cancelled) {
            event.setCancelled(true);
            return;
        }
        event.setUseItemInHand(Event.Result.DEFAULT);
        if (event.getClickedBlock() != null && action != SoulEvents.INTERACT_USE_ITEM) {
            event.setUseInteractedBlock(Event.Result.ALLOW);
        }
    }

    @Override
    void stage(EventPriority p) {
        boolean before = event.useItemInHand() == Event.Result.DENY;
        Layer.server.pluginManager.call(event, p);
        if (p == EventPriority.MONITOR) {
            return;
        }
        boolean block = event.useInteractedBlock() == Event.Result.DENY;
        boolean item = event.useItemInHand() == Event.Result.DENY;
        itemRefusedHere = item && (itemRefusedHere || !before);
        switch (action) {
            case SoulEvents.INTERACT_USE_ITEM -> cancel(item);
            case SoulEvents.INTERACT_PHYSICAL -> cancel(block);
            case SoulEvents.INTERACT_LEFT_CLICK_AIR -> {}
            default -> {
                if (!apart()) {
                    cancel(block || item);
                    return;
                }
                boolean all = block && (item || action == SoulEvents.INTERACT_LEFT_CLICK_BLOCK);
                cancel(all);
                long parts = 0;
                if (!all && block) {
                    parts = SoulEvents.CLICK_PART_BLOCK;
                    if (event.useItemInHand() == Event.Result.ALLOW) {
                        parts |= SoulEvents.CLICK_PART_PASS;
                    }
                } else if (!all && item) {
                    parts = SoulEvents.CLICK_PART_ITEM;
                }
                header.set(JAVA_LONG, REFUSED, parts);
            }
        }
    }

    @Override
    void done() {
        if (action == SoulEvents.INTERACT_USE_ON_BLOCK) {
            player.lastClick =
                    new Last(event.getClickedBlock(), event.getHand(), copy(event.getItem()), itemRefusedHere);
        }
    }

    private static ItemStack copy(ItemStack item) {
        return item == null ? null : item.clone();
    }
}

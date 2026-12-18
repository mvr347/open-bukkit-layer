// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_BYTE;
import static java.lang.foreign.ValueLayout.JAVA_DOUBLE;
import static java.lang.foreign.ValueLayout.JAVA_FLOAT;
import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;
import static org.openbukkit.Events.location;
import static org.openbukkit.Events.str;
import static org.openbukkit.Events.uuid;
import static org.openbukkit.Events.world;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.invoke.MethodHandle;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.gson.GsonComponentSerializer;
import org.bukkit.ExplosionResult;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.Registry;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.BlockState;
import org.bukkit.damage.DamageSource;
import org.bukkit.damage.DamageType;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.LivingEntity;
import org.bukkit.event.Event;
import org.bukkit.event.EventPriority;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBurnEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.block.BlockFromToEvent;
import org.bukkit.event.block.BlockIgniteEvent;
import org.bukkit.event.block.BlockPistonEvent;
import org.bukkit.event.block.BlockPistonExtendEvent;
import org.bukkit.event.block.BlockPistonRetractEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.CreatureSpawnEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.entity.EntitySpawnEvent;
import org.bukkit.event.entity.EntityTargetEvent;
import org.bukkit.event.entity.EntityTargetLivingEntityEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryAction;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.openbukkit.abi.*;
import org.openbukkit.jvm.Native;

/**
 * Native world, entity and menu events → Bukkit events: block place, interact, damage,
 * explosions, pistons, fluid flow, spawns, moves, fire, and the inventory events of menus.
 */
final class WorldEvents {
    private WorldEvents() {}

    static final UUID NIL = new UUID(0, 0);

    /** The layer's Bukkit event classes (internal names) → native kinds, with these added. */
    @SafeVarargs
    static Map<String, Integer> withKinds(Map.Entry<String, Integer>... base) {
        Map<String, Integer> m = new HashMap<>();
        for (var e : base) {
            m.put(e.getKey(), e.getValue());
        }
        m.put("org/bukkit/event/block/BlockPlaceEvent", SoulEvents.event.BLOCK_PLACE);
        m.put("org/bukkit/event/block/BlockMultiPlaceEvent", SoulEvents.event.BLOCK_PLACE);
        m.put("org/bukkit/event/player/PlayerInteractEvent", SoulEvents.event.PLAYER_INTERACT);
        m.put("org/bukkit/event/player/PlayerInteractEntityEvent", SoulEvents.event.PLAYER_INTERACT_ENTITY);
        m.put("org/bukkit/event/player/PlayerInteractAtEntityEvent", SoulEvents.event.PLAYER_INTERACT_ENTITY);
        if (!ServerStateEvents.NATIVE) {
            m.put("io/papermc/paper/event/player/PlayerItemFrameChangeEvent", SoulEvents.event.PLAYER_INTERACT_ENTITY);
        }
        m.put("org/bukkit/event/entity/EntityDamageEvent", SoulEvents.event.ENTITY_DAMAGE);
        m.put("org/bukkit/event/entity/EntityDamageByEntityEvent", SoulEvents.event.ENTITY_DAMAGE);
        m.put("org/bukkit/event/entity/PlayerDeathEvent", SoulEvents.event.PLAYER_DEATH);
        m.put("org/bukkit/event/entity/EntityDeathEvent", SoulEvents.event.ENTITY_DROPS);
        m.put("org/bukkit/event/entity/EntityExplodeEvent", SoulEvents.event.ENTITY_EXPLODE);
        m.put("org/bukkit/event/block/BlockExplodeEvent", SoulEvents.event.ENTITY_EXPLODE);
        m.put("org/bukkit/event/block/BlockPistonExtendEvent", SoulEvents.event.BLOCK_PISTON);
        m.put("org/bukkit/event/block/BlockPistonRetractEvent", SoulEvents.event.BLOCK_PISTON);
        m.put("org/bukkit/event/block/BlockFromToEvent", SoulEvents.event.BLOCK_FLUID_FLOW);
        m.put("org/bukkit/event/entity/EntityTargetEvent", SoulEvents.event.ENTITY_TARGET);
        m.put("org/bukkit/event/entity/EntityTargetLivingEntityEvent", SoulEvents.event.ENTITY_TARGET);
        m.put("org/bukkit/event/entity/CreatureSpawnEvent", SoulEvents.event.ENTITY_SPAWN);
        m.put("org/bukkit/event/entity/EntitySpawnEvent", SoulEvents.event.ENTITY_SPAWN);
        m.put("org/bukkit/event/entity/ItemSpawnEvent", SoulEvents.event.ENTITY_SPAWN);
        m.put("org/bukkit/event/player/PlayerMoveEvent", SoulEvents.event.PLAYER_MOVE);
        m.put("org/bukkit/event/block/BlockIgniteEvent", SoulEvents.event.BLOCK_IGNITE);
        m.put("org/bukkit/event/block/BlockBurnEvent", SoulEvents.event.BLOCK_BURN);
        m.put("org/bukkit/event/inventory/InventoryOpenEvent", SoulEvents.event.INVENTORY_OPEN);
        m.put("io/papermc/paper/event/block/BlockLockCheckEvent", SoulEvents.event.INVENTORY_OPEN);
        m.put("org/bukkit/event/inventory/InventoryClickEvent", SoulEvents.event.INVENTORY_CLICK);
        m.put("org/bukkit/event/inventory/InventoryDragEvent", SoulEvents.event.INVENTORY_DRAG);
        m.put("org/bukkit/event/inventory/InventoryCloseEvent", SoulEvents.event.INVENTORY_CLOSE);
        EventStates.kinds(m);
        return Map.copyOf(m);
    }

    /** Native kinds a listened kind needs as well (menus: open and close keep the views). */
    static void implied(java.util.Set<Integer> kinds) {
        EventStates.implied(kinds);
        // PreCreatureSpawnEvent of spawn eggs comes with the spawn event.
        if (kinds.contains(SoulEvents.event.PRE_CREATURE_SPAWN)) {
            kinds.add(SoulEvents.event.ENTITY_SPAWN);
        }
        // AsyncChatCommandDecorateEvent decorates the console's chat commands too.
        if (kinds.contains(SoulEvents.event.PLAYER_COMMAND)) {
            kinds.add(SoulEvents.event.SERVER_COMMAND);
        }
        // PlayerPickupArrowEvent shares the handler list of PlayerPickupItemEvent (the item kind).
        if (kinds.contains(SoulEvents.event.ENTITY_PICKUP_ITEM)) {
            kinds.add(SoulEvents.event.PLAYER_PICKUP_ARROW);
        }
        // PlayerPickBlockEvent and PlayerPickEntityEvent share PlayerPickItemEvent's handler list.
        if (kinds.contains(SoulEvents.event.PLAYER_PICK_BLOCK) || kinds.contains(SoulEvents.event.PLAYER_PICK_ENTITY)) {
            kinds.add(SoulEvents.event.PLAYER_PICK_BLOCK);
            kinds.add(SoulEvents.event.PLAYER_PICK_ENTITY);
        }
        // PlayerLaunchProjectileEvent takes the stack of the throw before the launch.
        if (kinds.contains(SoulEvents.event.PROJECTILE_LAUNCH)) {
            kinds.add(SoulEvents.event.PLAYER_LAUNCH_PROJECTILE);
            kinds.add(SoulEvents.event.ENTITY_SPAWN);
        }
        if (kinds.contains(SoulEvents.event.INVENTORY_CLICK)
                || kinds.contains(SoulEvents.event.INVENTORY_DRAG)
                || kinds.contains(SoulEvents.event.INVENTORY_OPEN)
                || kinds.contains(SoulEvents.event.INVENTORY_CLOSE)) {
            kinds.add(SoulEvents.event.INVENTORY_OPEN);
            kinds.add(SoulEvents.event.INVENTORY_CLOSE);
            kinds.add(SoulEvents.event.INVENTORY_CLICK);
        }
        // Death events: a player's death (message, inventory) comes before its drops; the
        // listeners of both share one handler list.
        if (kinds.contains(SoulEvents.event.PLAYER_DEATH) || kinds.contains(SoulEvents.event.ENTITY_DROPS)) {
            kinds.add(SoulEvents.event.PLAYER_DEATH);
            kinds.add(SoulEvents.event.ENTITY_DROPS);
        }
    }

    static Events.State create(int kind, MemorySegment header) {
        return switch (kind) {
            case SoulEvents.event.BLOCK_PLACE -> Place.of(header.reinterpret(SoulEvents.PlayerBlockEvent.SIZE));
            case SoulEvents.event.PLAYER_INTERACT -> Interact.of(header.reinterpret(SoulEvents.InteractEvent.SIZE));
            case SoulEvents.event.ENTITY_DAMAGE ->
                Damage.of(header.reinterpret(
                        NativeProps.hasEvents21()
                                ? SoulEvents.EntityDamageEvent.SIZE
                                : SoulEvents.EntityDamageEvent.protection));
            case SoulEvents.event.PLAYER_DEATH -> PlayerDeath.of(header.reinterpret(SoulEvents.PlayerDeathEvent.SIZE));
            case SoulEvents.event.ENTITY_DROPS -> Drops.of(header.reinterpret(SoulEvents.EntityDropsEvent.SIZE));
            case SoulEvents.event.ENTITY_EXPLODE -> Explode.of(header.reinterpret(SoulEvents.ExplodeEvent.SIZE));
            case SoulEvents.event.BLOCK_PISTON -> Piston.of(header.reinterpret(SoulEvents.PistonEvent.SIZE));
            case SoulEvents.event.BLOCK_FLUID_FLOW -> Simple.flow(header.reinterpret(SoulEvents.FluidFlowEvent.SIZE));
            case SoulEvents.event.ENTITY_SPAWN -> Spawn.of(header.reinterpret(SoulEvents.EntitySpawnEvent.SIZE));
            case SoulEvents.event.ENTITY_TARGET -> Target.of(header.reinterpret(SoulEvents.EntityTargetEvent.SIZE));
            case SoulEvents.event.PLAYER_INTERACT_ENTITY ->
                InteractEntity.of(header.reinterpret(SoulEvents.InteractEntityEvent.SIZE));
            case SoulEvents.event.PLAYER_MOVE -> Move.of(header.reinterpret(SoulEvents.PlayerMoveEvent.SIZE));
            case SoulEvents.event.BLOCK_IGNITE -> Simple.ignite(header.reinterpret(SoulEvents.IgniteEvent.SIZE));
            case SoulEvents.event.BLOCK_BURN -> Simple.burn(header.reinterpret(SoulEvents.BlockChangeEvent.SIZE));
            case SoulEvents.event.INVENTORY_OPEN ->
                MenuStates.MenuOpen.of(header.reinterpret(SoulEvents.MenuEvent.SIZE));
            case SoulEvents.event.INVENTORY_CLICK ->
                MenuStates.Click.of(header.reinterpret(SoulEvents.ClickEvent.SIZE));
            case SoulEvents.event.INVENTORY_DRAG -> MenuStates.Drag.of(header.reinterpret(SoulEvents.DragEvent.SIZE));
            case SoulEvents.event.INVENTORY_CLOSE ->
                MenuStates.MenuClose.of(header.reinterpret(SoulEvents.MenuEvent.SIZE));
            default -> EventStates.create(kind, header);
        };
    }

    // ----- Helpers

    /** The world of the current context (the event's world); null outside a world. */
    static VWorld contextWorld() {
        MemorySegment owner = Native.scratchKept().alloc(SoulCore.Owner.SIZE);
        if (SoulScheduler.current(Ctx.current(), owner) != SoulCore.status.OK) {
            return null;
        }
        int kind = owner.get(JAVA_INT, SoulCore.Owner.kind);
        if (kind != SoulCore.owner.WORLD && kind != SoulCore.owner.REGION && kind != SoulCore.owner.ENTITY) {
            return null;
        }
        return world(owner, SoulCore.Owner.world);
    }

    /** The name of a {@code Key} field, e.g. {@code minecraft:zombie}; empty for none. */
    static String key(MemorySegment e, long offset) {
        String name = Api.keyName(e.get(JAVA_INT, offset));
        return name == null ? "" : name;
    }

    /** The stack of a borrowed item stack handle (an empty stack for none). */
    static ItemStack stack(MemorySegment e, long offset) {
        return VItemStack.fromSnbt(Api.snbt(e.get(JAVA_LONG, offset)));
    }

    /** The entries of an {@code Items} field: its address, sized for {@code count} entries of {@code size} bytes. */
    static MemorySegment items(MemorySegment e, long offset, long size) {
        long len = e.get(JAVA_LONG, offset + SoulCore.Items.len);
        return len == 0
                ? MemorySegment.NULL
                : e.get(ADDRESS, offset + SoulCore.Items.ptr).reinterpret(len * size);
    }

    /** The number of entries of an {@code Items} field. */
    static int count(MemorySegment e, long offset) {
        return (int) e.get(JAVA_LONG, offset + SoulCore.Items.len);
    }

    static int[] pos(MemorySegment e, long offset) {
        return new int[] {
            e.get(JAVA_INT, offset + SoulCore.BlockPos.x),
            e.get(JAVA_INT, offset + SoulCore.BlockPos.y),
            e.get(JAVA_INT, offset + SoulCore.BlockPos.z)
        };
    }

    static Block block(VWorld w, int[] p) {
        return w.getBlockAt(p[0], p[1], p[2]);
    }

    /** A player online, else an entity of the world (typed when its type key is known). */
    static Entity entity(VWorld w, UUID id, String typeKey) {
        if (id == null || id.equals(NIL)) {
            return null;
        }
        VPlayer p = Layer.server.players.get(id);
        if (p != null) {
            return p;
        }
        if (w == null) {
            return null;
        }
        EntityType type = typeKey == null || typeKey.isEmpty() ? null : VEntity.typeOf(typeKey);
        if (type == null) {
            Entity plain = VEntity.create(w, id);
            try {
                type = plain.getType();
            } catch (RuntimeException ex) {
                return plain;
            }
        }
        return VEntity.create(w, id, type);
    }

    static BlockFace face(int index) {
        return switch (index) {
            case 0 -> BlockFace.DOWN;
            case 1 -> BlockFace.UP;
            case 2 -> BlockFace.NORTH;
            case 3 -> BlockFace.SOUTH;
            case 4 -> BlockFace.WEST;
            case 5 -> BlockFace.EAST;
            default -> BlockFace.SELF;
        };
    }

    /** The blocks of an {@code Items<BlockPos>} field. */
    static List<Block> blocks(VWorld w, MemorySegment e, long offset) {
        int n = count(e, offset);
        List<Block> out = new ArrayList<>(n);
        MemorySegment list = items(e, offset, SoulCore.BlockPos.SIZE);
        for (int i = 0; i < n; i++) {
            out.add(block(w, pos(list, i * SoulCore.BlockPos.SIZE)));
        }
        return out;
    }

    /** A stack of one item of a type key such as {@code minecraft:stone}; null for air or none. */
    private static ItemStack itemOf(String key) {
        NamespacedKey k = key == null || key.isEmpty() ? null : NamespacedKey.fromString(key);
        org.bukkit.Material m =
                k == null ? null : org.bukkit.Material.getMaterial(k.getKey().toUpperCase(java.util.Locale.ROOT));
        return m == null || m.isAir() || !m.isItem() ? null : VItemStack.of(m, 1);
    }

    /** A cancellable Bukkit event whose cancel state is the native one. */
    abstract static class Cancellable extends Events.State {
        final Event event;

        Cancellable(MemorySegment header, Event event) {
            super(header);
            this.event = event;
            ((org.bukkit.event.Cancellable) event).setCancelled(cancelled());
        }

        @Override
        void stage(EventPriority p) {
            Layer.server.pluginManager.call(event, p);
            if (p != EventPriority.MONITOR) {
                cancel(((org.bukkit.event.Cancellable) event).isCancelled());
                after();
            }
        }

        /** Writes the event's other changes back. */
        void after() {}
    }

    // ----- Blocks

    private static final class Place extends Cancellable {
        Place(MemorySegment e, BlockPlaceEvent event) {
            super(e, event);
        }

        static Place of(MemorySegment e) {
            VPlayer player = Layer.server.players.get(uuid(e, SoulEvents.PlayerBlockEvent.player));
            VWorld w = world(e, SoulEvents.PlayerBlockEvent.world);
            if (player == null || w == null || !Events.listens(BlockPlaceEvent.class)) {
                return null;
            }
            int[] p = pos(e, SoulEvents.PlayerBlockEvent.pos);
            int placed = e.get(JAVA_INT, SoulEvents.PlayerBlockEvent.state);
            int now = NativeAccess.state(w, p[0], p[1], p[2]);
            Block block = VBlock.withState(w, p[0], p[1], p[2], Math.max(placed, 0));
            BlockState replaced = VBlockState.create(w, p[0], p[1], p[2], Math.max(now, 0));
            ItemStack hand;
            Block against;
            EquipmentSlot slot;
            if (ProtectionEvents.SUPPORTED) {
                // The item, hand and clicked block of the placement (soulshale.events 1.10).
                hand = stack(e, SoulEvents.PlayerBlockEvent.item);
                int[] a = pos(e, SoulEvents.PlayerBlockEvent.against);
                against = block(w, a);
                slot = e.get(JAVA_INT, SoulEvents.PlayerBlockEvent.hand) == 1
                        ? EquipmentSlot.OFF_HAND
                        : EquipmentSlot.HAND;
            } else {
                ItemStack item = itemOf(block.getType().getKey().toString());
                hand = item == null ? VItemStack.empty() : item;
                against = block.getRelative(BlockFace.DOWN);
                slot = EquipmentSlot.HAND;
            }
            List<BlockState> states = multiPlaced(block, replaced);
            // Beds, doors and tall plants: Bukkit's BlockMultiPlaceEvent (a BlockPlaceEvent).
            var event = states == null
                    ? new BlockPlaceEvent(block, replaced, against, hand, player, true, slot)
                    : new org.bukkit.event.block.BlockMultiPlaceEvent(states, against, hand, player, true, slot);
            return new Place(e, event);
        }

        /** The replaced states of a two-block placement (the block, then its other half); null for one block. */
        private static List<BlockState> multiPlaced(Block block, BlockState replaced) {
            org.bukkit.block.data.BlockData data = block.getBlockData();
            Block other;
            if (data instanceof org.bukkit.block.data.type.Bed bed) {
                other = block.getRelative(bed.getFacing());
            } else if (data instanceof org.bukkit.block.data.Bisected half
                    && half.getHalf() == org.bukkit.block.data.Bisected.Half.BOTTOM
                    && !(data instanceof org.bukkit.block.data.type.Stairs)
                    && !(data instanceof org.bukkit.block.data.type.TrapDoor)) {
                other = block.getRelative(BlockFace.UP);
            } else {
                return null;
            }
            List<BlockState> states = new ArrayList<>(2);
            states.add(replaced);
            states.add(other.getState());
            return states;
        }

        @Override
        void after() {
            if (!((BlockPlaceEvent) event).canBuild()) {
                cancel(true);
            }
        }
    }

    /** Where on the block the cursor of a use is (Bukkit's {@code getClickedPosition}); null for none (or before events 1.11). */
    private static org.bukkit.util.Vector cursor(MemorySegment e) {
        if (Integer.toUnsignedLong(e.get(JAVA_INT, SoulCore.EventHeader.size)) < SoulEvents.InteractEvent.SIZE) {
            return null;
        }
        MemorySegment r = e.reinterpret(SoulEvents.InteractEvent.SIZE);
        if (r.get(JAVA_INT, SoulEvents.InteractEvent.has_cursor) == 0) {
            return null;
        }
        long at = SoulEvents.InteractEvent.cursor;
        return new org.bukkit.util.Vector(
                r.get(JAVA_DOUBLE, at + SoulCore.Vec3.x),
                r.get(JAVA_DOUBLE, at + SoulCore.Vec3.y),
                r.get(JAVA_DOUBLE, at + SoulCore.Vec3.z));
    }

    private static final class Interact extends Events.State {
        private final PlayerInteractEvent event;
        private final boolean onBlock;

        private Interact(MemorySegment e, PlayerInteractEvent event, boolean onBlock) {
            super(e);
            this.event = event;
            this.onBlock = onBlock;
            if (cancelled()) {
                event.setCancelled(true);
            }
        }

        static Interact of(MemorySegment e) {
            VPlayer player = Layer.server.players.get(uuid(e, SoulEvents.InteractEvent.player));
            VWorld w = world(e, SoulEvents.InteractEvent.world);
            if (player == null || w == null || !Events.listens(PlayerInteractEvent.class)) {
                return null;
            }
            int a = e.get(JAVA_INT, SoulEvents.InteractEvent.action);
            boolean off = e.get(JAVA_INT, SoulEvents.InteractEvent.hand) == SoulCore.hand.OFF;
            Action action = switch (a) {
                case SoulEvents.interact.USE_ON_BLOCK -> Action.RIGHT_CLICK_BLOCK;
                case SoulEvents.interact.USE_ITEM -> Action.RIGHT_CLICK_AIR;
                case SoulEvents.interact.LEFT_CLICK_BLOCK -> Action.LEFT_CLICK_BLOCK;
                case SoulEvents.interact.LEFT_CLICK_AIR -> Action.LEFT_CLICK_AIR;
                default -> Action.PHYSICAL;
            };
            boolean onBlock = action == Action.RIGHT_CLICK_BLOCK
                    || action == Action.LEFT_CLICK_BLOCK
                    || action == Action.PHYSICAL;
            Block block = onBlock ? block(w, pos(e, SoulEvents.InteractEvent.pos)) : null;
            ItemStack item = action == Action.PHYSICAL ? null : stack(e, SoulEvents.InteractEvent.item);
            if (item != null && item.isEmpty()) {
                item = null;
            }
            // Paper names SOUTH for a click into the air.
            BlockFace face = onBlock && action != Action.PHYSICAL
                    ? face(e.get(JAVA_INT, SoulEvents.InteractEvent.face))
                    : action == Action.PHYSICAL ? BlockFace.SELF : BlockFace.SOUTH;
            // A step on a pressure plate or farmland uses no hand (Paper: none).
            EquipmentSlot hand = action == Action.PHYSICAL ? null : off ? EquipmentSlot.OFF_HAND : EquipmentSlot.HAND;
            var event = new PlayerInteractEvent(player, action, item, block, face, hand, cursor(e));
            return new Interact(e, event, onBlock);
        }

        @Override
        void stage(EventPriority p) {
            Layer.server.pluginManager.call(event, p);
            if (p == EventPriority.MONITOR) {
                return;
            }
            boolean deny = event.useItemInHand() == Event.Result.DENY;
            if (onBlock) {
                deny |= event.useInteractedBlock() == Event.Result.DENY;
            }
            cancel(deny);
        }
    }

    private static final class Piston extends Cancellable {
        Piston(MemorySegment e, BlockPistonEvent event) {
            super(e, event);
        }

        static Piston of(MemorySegment e) {
            VWorld w = world(e, SoulEvents.PistonEvent.world);
            if (w == null) {
                return null;
            }
            Block piston = block(w, pos(e, SoulEvents.PistonEvent.pos));
            BlockFace dir = face(e.get(JAVA_INT, SoulEvents.PistonEvent.facing));
            // Bukkit lists the moved blocks, then the broken ones.
            List<Block> moved = new java.util.ArrayList<>(blocks(w, e, SoulEvents.PistonEvent.moved));
            moved.addAll(blocks(w, e, SoulEvents.PistonEvent.broken));
            boolean extend = e.get(JAVA_INT, SoulEvents.PistonEvent.extending) != 0;
            if (extend
                    ? !Events.listens(BlockPistonExtendEvent.class)
                    : !Events.listens(BlockPistonRetractEvent.class)) {
                return null;
            }
            return new Piston(
                    e,
                    extend
                            ? new BlockPistonExtendEvent(piston, moved, dir)
                            : new BlockPistonRetractEvent(piston, moved, dir));
        }
    }

    private static final class Simple extends Cancellable {
        Simple(MemorySegment e, Event event) {
            super(e, event);
        }

        static Simple flow(MemorySegment e) {
            VWorld w = world(e, SoulEvents.FluidFlowEvent.world);
            if (w == null || !Events.listens(BlockFromToEvent.class)) {
                return null;
            }
            Block source = block(w, pos(e, SoulEvents.FluidFlowEvent.from));
            Block to = block(w, pos(e, SoulEvents.FluidFlowEvent.pos));
            // A flow to a neighbour names its face (Paper's events of fluids), else SELF with the target.
            org.bukkit.block.BlockFace face = source.getFace(to);
            return new Simple(
                    e,
                    face != null && face != org.bukkit.block.BlockFace.SELF
                            ? new BlockFromToEvent(source, face)
                            : new BlockFromToEvent(source, to));
        }

        static Simple ignite(MemorySegment e) {
            VWorld w = world(e, SoulEvents.IgniteEvent.world);
            if (w == null || !Events.listens(BlockIgniteEvent.class)) {
                return null;
            }
            BlockIgniteEvent.IgniteCause cause = switch (e.get(JAVA_INT, SoulEvents.IgniteEvent.cause)) {
                case SoulEvents.ignite_cause.FLINT_AND_STEEL -> BlockIgniteEvent.IgniteCause.FLINT_AND_STEEL;
                case SoulEvents.ignite_cause.LAVA -> BlockIgniteEvent.IgniteCause.LAVA;
                case SoulEvents.ignite_cause.LIGHTNING -> BlockIgniteEvent.IgniteCause.LIGHTNING;
                case SoulEvents.ignite_cause.SPREAD -> BlockIgniteEvent.IgniteCause.SPREAD;
                case SoulEvents.ignite_cause.FIREBALL -> BlockIgniteEvent.IgniteCause.FIREBALL;
                case SoulEvents.ignite_cause.EXPLOSION -> BlockIgniteEvent.IgniteCause.EXPLOSION;
                case SoulEvents.ignite_cause.ARROW -> BlockIgniteEvent.IgniteCause.ARROW;
                default -> BlockIgniteEvent.IgniteCause.FLINT_AND_STEEL;
            };
            UUID who = uuid(e, SoulEvents.IgniteEvent.player);
            Entity igniter = entity(w, who.equals(NIL) ? uuid(e, SoulEvents.IgniteEvent.entity) : who, null);
            return new Simple(e, new BlockIgniteEvent(block(w, pos(e, SoulEvents.IgniteEvent.pos)), cause, igniter));
        }

        static Simple burn(MemorySegment e) {
            VWorld w = world(e, SoulEvents.BlockChangeEvent.world);
            if (w == null || !Events.listens(BlockBurnEvent.class)) {
                return null;
            }
            return new Simple(e, new BlockBurnEvent(block(w, pos(e, SoulEvents.BlockChangeEvent.pos)), null));
        }
    }

    // ----- Explosions

    static final class Explode extends Cancellable {
        private final List<Block> list;
        private final List<Block> original;

        Explode(MemorySegment e, Event event, List<Block> list) {
            super(e, event);
            this.list = list;
            this.original = List.copyOf(list);
        }

        static Explode of(MemorySegment e) {
            VWorld w = world(e, SoulEvents.ExplodeEvent.world);
            if (w == null) {
                return null;
            }
            float radius = e.get(JAVA_FLOAT, SoulEvents.ExplodeEvent.radius);
            List<Block> list = blocks(w, e, SoulEvents.ExplodeEvent.blocks);
            ExplosionResult result =
                    (e.get(JAVA_INT, SoulEvents.ExplodeEvent.flags) & SoulWorlds.explode_flag.BREAK_BLOCKS) != 0
                            ? ExplosionResult.DESTROY
                            : ExplosionResult.KEEP;
            Entity source = entity(w, uuid(e, SoulEvents.ExplodeEvent.source), null);
            float yield = result == ExplosionResult.DESTROY && radius > 0 && decays(w, source) ? 1.0f / radius : 1.0f;
            Event event;
            if (source != null) {
                if (!Events.listens(EntityExplodeEvent.class)) {
                    return null;
                }
                long c = SoulEvents.ExplodeEvent.center;
                Location center = new Location(
                        w,
                        e.get(JAVA_DOUBLE, c + SoulCore.Vec3.x),
                        e.get(JAVA_DOUBLE, c + SoulCore.Vec3.y),
                        e.get(JAVA_DOUBLE, c + SoulCore.Vec3.z));
                if (source instanceof org.bukkit.entity.TNTPrimed) {
                    // primed TNT explodes a sixteenth of its height above its feet; the event has its location
                    try {
                        center.subtract(0, source.getHeight() * 0.0625, 0);
                    } catch (RuntimeException ex) {
                        // its size is not readable any more: the explosion's centre
                    }
                }
                event = new EntityExplodeEvent(source, center, list, yield, result);
            } else {
                if (!Events.listens(BlockExplodeEvent.class)) {
                    return null;
                }
                int[] p = pos(e, SoulEvents.ExplodeEvent.source_pos);
                int state = e.get(JAVA_INT, SoulEvents.ExplodeEvent.source_state);
                event = new BlockExplodeEvent(
                        block(w, p), VBlockState.create(w, p[0], p[1], p[2], Math.max(state, 0)), list, yield, result);
            }
            return new Explode(e, event, list);
        }

        /**
         * Whether the blocks of an explosion drop only by chance (yield {@code 1 / radius}): the
         * game rule of its kind, TNT's, a mob's or a block's (beds, anchors, end crystals).
         */
        static boolean decays(VWorld w, Entity source) {
            org.bukkit.GameRule<Boolean> rule = source instanceof org.bukkit.entity.TNTPrimed
                            || source instanceof org.bukkit.entity.minecart.ExplosiveMinecart
                    ? org.bukkit.GameRules.TNT_EXPLOSION_DROP_DECAY
                    : source == null || source instanceof org.bukkit.entity.EnderCrystal
                            ? org.bukkit.GameRules.BLOCK_EXPLOSION_DROP_DECAY
                            : org.bukkit.GameRules.MOB_EXPLOSION_DROP_DECAY;
            Boolean on = w.getGameRuleValue(rule);
            return on == null ? rule != org.bukkit.GameRules.TNT_EXPLOSION_DROP_DECAY : on;
        }

        /**
         * Blocks plugins removed from the list are kept: their entries of {@code destroy} become 0
         * (the native explosion only takes away; blocks plugins add are not blown up).
         */
        @Override
        void after() {
            if (list.equals(original)) {
                return;
            }
            MemorySegment destroy = items(header, SoulEvents.ExplodeEvent.destroy, 1);
            int n = Math.min(original.size(), count(header, SoulEvents.ExplodeEvent.destroy));
            for (int i = 0; i < n; i++) {
                destroy.set(JAVA_BYTE, i, list.contains(original.get(i)) ? (byte) 1 : (byte) 0);
            }
        }
    }

    // ----- Entities

    private static EntityDamageEvent.DamageCause cause(String damageType) {
        String t = damageType.substring(damageType.indexOf(':') + 1);
        String name = switch (t) {
            case "player_attack", "mob_attack", "mob_attack_no_aggro", "sting", "spear" -> "ENTITY_ATTACK";
            case "player_explosion", "explosion" -> "ENTITY_EXPLOSION";
            case "bad_respawn_point" -> "BLOCK_EXPLOSION";
            case "arrow",
                    "trident",
                    "mob_projectile",
                    "spit",
                    "thrown",
                    "wind_charge",
                    "fireball",
                    "unattributed_fireball",
                    "wither_skull",
                    "fireworks" -> "PROJECTILE";
            case "fall", "ender_pearl" -> "FALL";
            case "in_fire" -> "FIRE";
            case "on_fire" -> "FIRE_TICK";
            case "lava" -> "LAVA";
            case "hot_floor" -> "HOT_FLOOR";
            case "campfire" -> "CAMPFIRE";
            case "drown" -> "DROWNING";
            case "starve" -> "STARVATION";
            case "cactus", "sweet_berry_bush", "stalagmite" -> "CONTACT";
            case "in_wall" -> "SUFFOCATION";
            case "cramming" -> "CRAMMING";
            case "out_of_world" -> "VOID";
            case "generic_kill" -> "KILL";
            case "magic", "indirect_magic" -> "MAGIC";
            case "wither" -> "WITHER";
            case "dragon_breath" -> "DRAGON_BREATH";
            case "lightning_bolt" -> "LIGHTNING";
            case "freeze" -> "FREEZE";
            case "fly_into_wall" -> "FLY_INTO_WALL";
            case "falling_block", "falling_anvil", "falling_stalactite" -> "FALLING_BLOCK";
            case "thorns" -> "THORNS";
            case "sonic_boom" -> "SONIC_BOOM";
            case "dry_out" -> "DRYOUT";
            case "outside_border" -> "WORLD_BORDER";
            default -> "CUSTOM";
        };
        try {
            return EntityDamageEvent.DamageCause.valueOf(name);
        } catch (IllegalArgumentException e) {
            return EntityDamageEvent.DamageCause.CUSTOM;
        }
    }

    /** What a damage type key of an event means to the API, parsed once per key. */
    private record DamageKind(String typeKey, NamespacedKey k, EntityDamageEvent.DamageCause cause) {
        private static volatile DamageKind[] known = new DamageKind[64];

        static DamageKind of(int key) {
            DamageKind[] cache = known;
            DamageKind kind = key > 0 && key < cache.length ? cache[key] : null;
            if (kind == null) {
                String name = Api.keyName(key);
                String typeKey = name == null ? "" : name;
                kind = new DamageKind(typeKey, NamespacedKey.fromString(typeKey), WorldEvents.cause(typeKey));
                remember(key, kind);
            }
            return kind;
        }

        private static synchronized void remember(int key, DamageKind kind) {
            // keys from 65536 on are parsed each time
            if (key <= 0 || key >= 1 << 16) {
                return;
            }
            DamageKind[] cache = known;
            if (key >= cache.length) {
                cache = java.util.Arrays.copyOf(cache, Math.min(1 << 16, Math.max(key + 1, cache.length * 2)));
            }
            cache[key] = kind;
            known = cache;
        }
    }

    private static final class Damage extends Events.State {
        private final EntityDamageEvent event;
        private final io.papermc.paper.event.player.PlayerItemFrameChangeEvent frameEvent;
        private double damage;

        private Damage(
                MemorySegment e,
                EntityDamageEvent event,
                io.papermc.paper.event.player.PlayerItemFrameChangeEvent frameEvent) {
            super(e);
            this.event = event;
            this.frameEvent = frameEvent;
            this.damage = event.getDamage();
            event.setCancelled(cancelled());
            if (frameEvent != null) {
                frameEvent.setCancelled(cancelled());
            }
        }

        @SuppressWarnings("removal")
        static Damage of(MemorySegment e) {
            boolean frameFallback = !ServerStateEvents.NATIVE
                    && Events.listens(io.papermc.paper.event.player.PlayerItemFrameChangeEvent.class);
            if (!Events.listens(EntityDamageEvent.class)
                    && !Events.listens(EntityDamageByEntityEvent.class)
                    && !frameFallback) {
                return null;
            }
            VWorld w = world(e, SoulEvents.EntityDamageEvent.world);
            Entity victim =
                    entity(w, uuid(e, SoulEvents.EntityDamageEvent.entity), key(e, SoulEvents.EntityDamageEvent.kind));
            if (victim == null || ApiEvents.killing(victim)) {
                return null;
            }
            DamageKind kind = DamageKind.of(e.get(JAVA_INT, SoulEvents.EntityDamageEvent.damage_type));
            String typeKey = kind.typeKey;
            double amount = e.get(JAVA_FLOAT, SoulEvents.EntityDamageEvent.amount);
            UUID attackerId = uuid(e, SoulEvents.EntityDamageEvent.attacker);
            UUID directId = uuid(e, SoulEvents.EntityDamageEvent.direct);
            Entity attacker = entity(w, attackerId, null);
            Entity direct = directId.equals(attackerId) ? attacker : entity(w, directId, null);
            DamageType type = kind.k == null ? null : Registry.DAMAGE_TYPE.get(kind.k);
            DamageSource.Builder source = DamageSource.builder(type != null ? type : DamageType.GENERIC);
            if (attacker != null) {
                source.withCausingEntity(attacker);
            }
            if (direct != null) {
                source.withDirectEntity(direct);
            }
            EntityDamageEvent.DamageCause cause = kind.cause;
            // The damager: the player behind a projectile when there is one (protection plugins
            // look for players), else the entity that hit.
            Entity damager = attacker instanceof VPlayer ? attacker : direct != null ? direct : attacker;
            DamageSource built = source.build();
            EntityDamageEvent byBlock =
                    damager != null ? null : ProtectionEvents.byBlock(victim, typeKey, cause, built, amount);
            EntityDamageEvent event;
            if (victim instanceof LivingEntity living && byBlock == null) {
                // with the server's own reductions as modifiers: getFinalDamage is what it takes
                float protection =
                        NativeProps.hasEvents21() ? e.get(JAVA_FLOAT, SoulEvents.EntityDamageEvent.protection) : 0f;
                DamageModifiers.Modifiers m = DamageModifiers.of(living, type, amount, protection);
                event = damager != null
                        ? new EntityDamageByEntityEvent(damager, victim, cause, built, m.values(), m.functions(), false)
                        : new EntityDamageEvent(victim, cause, built, m.values(), m.functions());
            } else {
                event = damager != null
                        ? new EntityDamageByEntityEvent(damager, victim, cause, built, amount)
                        : byBlock != null ? byBlock : new EntityDamageEvent(victim, cause, built, amount);
            }
            io.papermc.paper.event.player.PlayerItemFrameChangeEvent frameEvent = null;
            if (frameFallback && victim instanceof org.bukkit.entity.ItemFrame frame && damager instanceof VPlayer player) {
                ItemStack current = frame.getItem();
                if (current != null && !current.getType().isAir()) {
                    frameEvent = new io.papermc.paper.event.player.PlayerItemFrameChangeEvent(
                            player,
                            frame,
                            current.clone(),
                            io.papermc.paper.event.player.PlayerItemFrameChangeEvent.ItemFrameChangeAction.REMOVE);
                }
            }
            return new Damage(e, event, frameEvent);
        }

        @Override
        void stage(EventPriority p) {
            Layer.server.pluginManager.call(event, p);
            if (frameEvent != null) {
                if (p != EventPriority.MONITOR && event.isCancelled()) {
                    frameEvent.setCancelled(true);
                }
                Layer.server.pluginManager.call(frameEvent, p);
                if (p != EventPriority.MONITOR && frameEvent.isCancelled()) {
                    event.setCancelled(true);
                }
            }
            if (p == EventPriority.MONITOR) {
                if (!event.isCancelled()) {
                    VEntity.rememberDamage(event.getEntity().getUniqueId(), event);
                }
                return;
            }
            cancel(event.isCancelled());
            if (event.getDamage() != damage) {
                damage = event.getDamage();
                header.set(JAVA_FLOAT, SoulEvents.EntityDamageEvent.amount, (float) damage);
            }
        }
    }

    /**
     * The last damage of a dying entity when no damage event recorded one (nobody listened):
     * from the death's damage type, so {@code getLastDamageCause} answers in death handlers.
     */
    @SuppressWarnings("removal")
    private static void lastDamage(Entity victim, String typeKey, Entity killer) {
        if (VEntity.hasLastDamage(victim.getUniqueId())) {
            return;
        }
        EntityDamageEvent.DamageCause cause = cause(typeKey);
        DamageSource source = source(typeKey, killer);
        VEntity.rememberDamage(
                victim.getUniqueId(),
                killer != null
                        ? new EntityDamageByEntityEvent(killer, victim, cause, source, 0)
                        : new EntityDamageEvent(victim, cause, source, 0));
    }

    /** A damage source of a type key with the entity responsible (causing and direct). */
    private static DamageSource source(String typeKey, Entity killer) {
        NamespacedKey k = NamespacedKey.fromString(typeKey);
        DamageType type = k == null ? null : Registry.DAMAGE_TYPE.get(k);
        DamageSource.Builder source = DamageSource.builder(type != null ? type : DamageType.GENERIC);
        if (killer != null) {
            source.withCausingEntity(killer).withDirectEntity(killer);
        }
        return source.build();
    }

    /** The stacks of an {@code Items<ItemStack>} field (empty stacks skipped). */
    static List<ItemStack> stacks(MemorySegment e, long offset) {
        int n = count(e, offset);
        List<ItemStack> out = new ArrayList<>(n);
        MemorySegment list = items(e, offset, JAVA_LONG.byteSize());
        for (int i = 0; i < n; i++) {
            VItemStack stack = VItemStack.fromSnbt(Api.snbt(list.getAtIndex(JAVA_LONG, i)));
            if (stack != null && !stack.getType().isAir()) {
                out.add(stack);
            }
        }
        return out;
    }

    private static final Map<Long, MethodHandle> ITEMS_SETTERS = new HashMap<>();

    /** Writes a list of stacks through a native {@code ItemsOut} (the host copies them). */
    static void setStacks(MemorySegment out, List<ItemStack> stacks) {
        if (out.equals(MemorySegment.NULL)) {
            return;
        }
        MemorySegment rec = out.reinterpret(SoulCore.ItemsOut.SIZE);
        long fn = rec.get(ADDRESS, SoulCore.ItemsOut.set).address();
        MethodHandle set = ITEMS_SETTERS.computeIfAbsent(
                fn, a -> Native.LINKER.downcallHandle(MemorySegment.ofAddress(a), SoulCore.Fn.ItemsSetFn));
        List<Long> handles = new ArrayList<>(stacks.size());
        try (Arena arena = Arena.ofConfined()) {
            for (ItemStack stack : stacks) {
                if (stack != null && !stack.getType().isAir() && stack.getAmount() > 0) {
                    long h = Api.stack(VItemStack.snbt(stack));
                    if (h != SoulCore.item_stack.EMPTY) {
                        handles.add(h);
                    }
                }
            }
            MemorySegment array = arena.allocate(JAVA_LONG, Math.max(1, handles.size()));
            for (int i = 0; i < handles.size(); i++) {
                array.setAtIndex(JAVA_LONG, i, handles.get(i));
            }
            MemorySegment list = arena.allocate(SoulCore.Items.LAYOUT);
            list.set(ADDRESS, SoulCore.Items.ptr, array);
            list.set(JAVA_LONG, SoulCore.Items.len, handles.size());
            set.invokeExact(rec.get(ADDRESS, SoulCore.ItemsOut.state), list);
        } catch (Throwable t) {
            throw Native.rethrow(t);
        } finally {
            handles.forEach(Api::release);
        }
    }

    /** The drops and experience a player's death event decided, for its drops event. */
    private record PendingDrops(List<ItemStack> drops, List<ItemStack> original, int exp, int originalExp) {}

    private static final Map<UUID, PendingDrops> PENDING_DROPS = new HashMap<>();

    /**
     * {@code PlayerDeathEvent} at the native player death: the death message and
     * keepInventory go back at once; the drops and the experience it decided replace the
     * player's drops in the drops event that follows (only when the inventory is not kept).
     */
    private static final class PlayerDeath extends Events.State {
        private final PlayerDeathEvent event;
        private final Component message;
        private final boolean keep;
        private final List<ItemStack> original;
        private final int exp;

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
            Entity killer = entity(w, uuid(e, SoulEvents.PlayerDeathEvent.killer), null);
            String json = str(e, SoulEvents.PlayerDeathEvent.message);
            Component message =
                    json.isEmpty() ? null : GsonComponentSerializer.gson().deserialize(json);
            boolean keep = e.get(JAVA_INT, SoulEvents.PlayerDeathEvent.keep_inventory) != 0;
            // What `dropAllDeathLoot` drops: the inventory without Curse of Vanishing, and
            // `getBaseExperienceReward`.
            List<ItemStack> drops = new ArrayList<>();
            int exp = 0;
            if (!keep && player.getGameMode() != GameMode.SPECTATOR) {
                for (ItemStack stack : player.getInventory().getContents()) {
                    if (stack != null && !stack.getType().isAir() && !vanishes(stack)) {
                        drops.add(stack.clone());
                    }
                }
                exp = Math.min(player.getLevel() * 7, 100);
            }
            String damageType = key(e, SoulEvents.PlayerDeathEvent.damage_type);
            lastDamage(player, damageType, killer);
            var event = new PlayerDeathEvent(
                    player, source(damageType, killer), drops, exp, 0, 0, 0, message, message != null, keep);
            event.setKeepInventory(keep);
            event.setKeepLevel(keep);
            deathDefaults(event, player);
            return new PlayerDeath(e, event, message, keep, List.copyOf(drops), exp);
        }

        /** Paper's values of a player's death: its death sound, revive health and experience drop. */
        private static void deathDefaults(PlayerDeathEvent event, org.bukkit.entity.Player player) {
            event.setDeathSound(org.bukkit.Sound.ENTITY_PLAYER_DEATH);
            event.setDeathSoundCategory(org.bukkit.SoundCategory.PLAYERS);
            event.setDeathSoundVolume(1.0f);
            event.setDeathSoundPitch(1.0f);
            event.setShouldDropExperience(true);
            try {
                event.setShouldPlayDeathSound(
                        !player.isSilent() && !Boolean.TRUE.equals(VPlayer.SET_HEALTH_DEATH.get()));
                var max = VEntity.attributeQuiet(player, org.bukkit.attribute.Attribute.MAX_HEALTH);
                event.setReviveHealth(max == null ? 20.0 : max.getValue());
            } catch (RuntimeException ex) {
                event.setShouldPlayDeathSound(true);
            }
        }

        private static boolean vanishes(ItemStack stack) {
            try {
                return stack.containsEnchantment(org.bukkit.enchantments.Enchantment.VANISHING_CURSE);
            } catch (RuntimeException ex) {
                return false;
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
                        SoulCore.text_format.JSON);
            }
            // One native switch keeps inventory and level together.
            header.set(JAVA_INT, SoulEvents.PlayerDeathEvent.keep_inventory, event.getKeepInventory() ? 1 : 0);
        }

        @Override
        void done() {
            if (!event.getKeepInventory()) {
                int dropped = event.shouldDropExperience() ? event.getDroppedExp() : 0;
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

    /**
     * Native drops: a player's carry out its {@code PlayerDeathEvent}; a mob's are an
     * {@code EntityDeathEvent} with its drops and experience.
     */
    private static final class Drops extends Events.State {
        private final EntityDeathEvent event;
        private final List<ItemStack> original;
        private final int exp;

        private Drops(MemorySegment e, EntityDeathEvent event) {
            super(e);
            this.event = event;
            this.original = List.copyOf(event.getDrops());
            this.exp = event.getDroppedExp();
        }

        static Drops of(MemorySegment e) {
            UUID id = uuid(e, SoulEvents.EntityDropsEvent.entity);
            if (Layer.server.players.get(id) != null) {
                PendingDrops pending = PENDING_DROPS.remove(id);
                if (pending != null) {
                    write(e, pending.drops(), pending.original(), pending.exp(), pending.originalExp());
                }
                return null;
            }
            if (!Events.listens(EntityDeathEvent.class)) {
                return null;
            }
            VWorld w = world(e, SoulEvents.EntityDropsEvent.world);
            if (!(entity(w, id, key(e, SoulEvents.EntityDropsEvent.kind)) instanceof LivingEntity victim)) {
                return null;
            }
            Entity killer = entity(w, uuid(e, SoulEvents.EntityDropsEvent.killer), null);
            int exp = Math.max(0, e.get(JAVA_INT, SoulEvents.EntityDropsEvent.experience));
            String damageType = key(e, SoulEvents.EntityDropsEvent.damage_type);
            lastDamage(victim, damageType, killer);
            EntityDeathEvent event = new EntityDeathEvent(
                    victim, source(damageType, killer), stacks(e, SoulEvents.EntityDropsEvent.drops), exp);
            mobDeathDefaults(event, victim);
            return new Drops(e, event);
        }

        /**
         * Paper's values of a mob's death: the death sound Vanilla plays ({@code getDeathSound}, its sound
         * source, volume 1 and the voice pitch, one random draw as {@code getVoicePitch}) and the revive health
         * (the maximum health).
         */
        // IdentityBinaryExpression: two draws of the random source (Vanilla's triangular spread), not one value twice.
        @SuppressWarnings("IdentityBinaryExpression")
        private static void mobDeathDefaults(EntityDeathEvent event, LivingEntity victim) {
            try {
                event.setDeathSound(victim.getDeathSound());
                event.setDeathSoundCategory(victim.getSoundCategory());
                event.setDeathSoundVolume(1.0f);
                var r = java.util.concurrent.ThreadLocalRandom.current();
                boolean baby = victim instanceof org.bukkit.entity.Ageable a && !a.isAdult();
                event.setDeathSoundPitch((r.nextFloat() - r.nextFloat()) * 0.2f + (baby ? 1.5f : 1.0f));
                var max = VEntity.attributeQuiet(victim, org.bukkit.attribute.Attribute.MAX_HEALTH);
                event.setReviveHealth(max == null ? 20.0 : max.getValue());
            } catch (RuntimeException ex) {
                // the victim's data is not readable here: the event keeps its empty values
            }
        }

        private static void write(
                MemorySegment e, List<ItemStack> drops, List<ItemStack> original, int exp, int originalExp) {
            if (!drops.equals(original)) {
                setStacks(e.get(ADDRESS, SoulEvents.EntityDropsEvent.drops_out), drops);
            }
            if (exp != originalExp) {
                e.set(JAVA_INT, SoulEvents.EntityDropsEvent.experience, Math.max(0, exp));
            }
        }

        @Override
        void stage(EventPriority p) {
            Layer.server.pluginManager.call(event, p);
            if (p != EventPriority.MONITOR) {
                write(header, event.getDrops(), original, event.getDroppedExp(), exp);
            }
        }
    }

    static CreatureSpawnEvent.SpawnReason reason(int r) {
        String name = switch (r) {
            case SoulEvents.spawn_reason.NATURAL -> "NATURAL";
            case SoulEvents.spawn_reason.CHUNK_GENERATION -> "CHUNK_GEN";
            case SoulEvents.spawn_reason.SPAWNER -> "SPAWNER";
            case SoulEvents.spawn_reason.BREEDING -> "BREEDING";
            case SoulEvents.spawn_reason.JOCKEY -> "JOCKEY";
            case SoulEvents.spawn_reason.EVENT -> "RAID";
            case SoulEvents.spawn_reason.REINFORCEMENT -> "REINFORCEMENTS";
            case SoulEvents.spawn_reason.TRIGGERED -> "TRAP";
            case SoulEvents.spawn_reason.BUCKET -> "BUCKET";
            case SoulEvents.spawn_reason.SPAWN_ITEM_USE -> "SPAWNER_EGG";
            case SoulEvents.spawn_reason.COMMAND -> "COMMAND";
            case SoulEvents.spawn_reason.DISPENSER -> "DISPENSE_EGG";
            case SoulEvents.spawn_reason.PATROL -> "PATROL";
            case SoulEvents.spawn_reason.TRIAL_SPAWNER -> "TRIAL_SPAWNER";
            case SoulEvents.spawn_reason.PLUGIN -> "CUSTOM";
            default -> "DEFAULT";
        };
        try {
            return CreatureSpawnEvent.SpawnReason.valueOf(name);
        } catch (IllegalArgumentException e) {
            return CreatureSpawnEvent.SpawnReason.DEFAULT;
        }
    }

    private static final class Spawn extends Cancellable {
        /** Whether listeners cancelled the last spawn event of this thread (read by a plugin's own spawn). */
        static final ThreadLocal<Boolean> CANCELLED = new ThreadLocal<>();

        Spawn(MemorySegment e, Event event) {
            super(e, event);
            if (event instanceof CreatureSpawnEvent spawn && spawn.getEntity() instanceof VEntity v) {
                v.inSpawnEvent = true;
            }
        }

        @Override
        void done() {
            if (event instanceof CreatureSpawnEvent spawn && spawn.getEntity() instanceof VEntity v) {
                v.inSpawnEvent = false;
            }
        }

        @Override
        void after() {
            if (event instanceof CreatureSpawnEvent spawn
                    && spawn.getEntity() instanceof VEntity v
                    && v.removedInSpawnEvent) {
                cancel(true);
            }
            CANCELLED.set(cancelled());
        }

        static Spawn of(MemorySegment e) {
            Location at = location(e, SoulEvents.EntitySpawnEvent.at);
            if (!(at.getWorld() instanceof VWorld w)) {
                return null;
            }
            EntityType type = VEntity.typeOf(key(e, SoulEvents.EntitySpawnEvent.kind));
            CreatureSpawnEvent.SpawnReason reason = reason(e.get(JAVA_INT, SoulEvents.EntitySpawnEvent.reason));
            if (aborted(at, type, reason)) {
                CANCELLED.set(true);
                e.set(JAVA_INT, SoulCore.EventHeader.cancelled, 1);
                return null;
            }
            Entity entity = VEntity.pending(w, uuid(e, SoulEvents.EntitySpawnEvent.entity), type, at);
            if (entity instanceof LivingEntity living) {
                if (!Events.listens(CreatureSpawnEvent.class) && !Events.listens(EntitySpawnEvent.class)) {
                    return null;
                }
                return new Spawn(e, new CreatureSpawnEvent(living, reason));
            }
            if (entity instanceof org.bukkit.entity.Item item) {
                // Paper fires ItemSpawnEvent for items.
                return Events.listens(org.bukkit.event.entity.ItemSpawnEvent.class)
                        ? new Spawn(e, new org.bukkit.event.entity.ItemSpawnEvent(item, at))
                        : null;
            }
            // Paper: a projectile's spawn is its launch (a thrown one's comes with the server's
            // launch event; a plugin's spawn fires it here),
            // a vehicle's (any spawn) its VehicleCreateEvent, and lightning has only its strike event.
            Boolean plugin = PLUGIN_SPAWN.get();
            if (entity instanceof org.bukkit.entity.Projectile projectile) {
                return Boolean.TRUE.equals(plugin)
                                && Events.listens(org.bukkit.event.entity.ProjectileLaunchEvent.class)
                        ? new Spawn(e, new org.bukkit.event.entity.ProjectileLaunchEvent(projectile))
                        : null;
            }
            if (entity instanceof org.bukkit.entity.LightningStrike) {
                return null;
            }
            if (entity instanceof org.bukkit.entity.Vehicle vehicle) {
                return Events.listens(org.bukkit.event.vehicle.VehicleCreateEvent.class)
                        ? new Spawn(e, new org.bukkit.event.vehicle.VehicleCreateEvent(vehicle))
                        : null;
            }
            return Events.listens(EntitySpawnEvent.class) ? new Spawn(e, new EntitySpawnEvent(entity)) : null;
        }

        /**
         * Paper's {@code PreCreatureSpawnEvent}, whole, before the mob exists, for spawn eggs
         * (natural spawns and spawners have their own native event, see {@link GameplayEvents}).
         * Whether a plugin stopped the spawn.
         */
        private static boolean aborted(Location at, EntityType type, CreatureSpawnEvent.SpawnReason reason) {
            if (!type.isAlive()
                    || !Events.listens(com.destroystokyo.paper.event.entity.PreCreatureSpawnEvent.class)
                    || reason != CreatureSpawnEvent.SpawnReason.SPAWNER_EGG) {
                return false;
            }
            var pre = new com.destroystokyo.paper.event.entity.PreCreatureSpawnEvent(at, type, reason);
            Layer.server.pluginManager.callEvent(pre);
            return pre.isCancelled() || pre.shouldAbortSpawn();
        }
    }

    /** Forgets whether a spawn event was cancelled, before a plugin's own spawn. */
    static void spawnStarts() {
        Spawn.CANCELLED.remove();
    }

    /** Set while a plugin's spawn runs on this thread. */
    static final ThreadLocal<Boolean> PLUGIN_SPAWN = new ThreadLocal<>();

    /** Whether listeners cancelled the spawn event of the plugin's spawn that just ran. */
    static boolean spawnCancelled() {
        boolean c = Boolean.TRUE.equals(Spawn.CANCELLED.get());
        Spawn.CANCELLED.remove();
        return c;
    }

    // ----- Targets of mobs

    private static EntityTargetEvent.TargetReason targetReason(int r) {
        return switch (r) {
            case SoulEvents.target_reason.CLOSEST_PLAYER -> EntityTargetEvent.TargetReason.CLOSEST_PLAYER;
            case SoulEvents.target_reason.CLOSEST_ENTITY -> EntityTargetEvent.TargetReason.CLOSEST_ENTITY;
            case SoulEvents.target_reason.RETALIATE -> EntityTargetEvent.TargetReason.TARGET_ATTACKED_ENTITY;
            case SoulEvents.target_reason.OWNER -> EntityTargetEvent.TargetReason.OWNER_ATTACKED_TARGET;
            case SoulEvents.target_reason.DEFEND_VILLAGE -> EntityTargetEvent.TargetReason.DEFEND_VILLAGE;
            case SoulEvents.target_reason.FORGET -> EntityTargetEvent.TargetReason.FORGOT_TARGET;
            case SoulEvents.target_reason.PLUGIN -> EntityTargetEvent.TargetReason.CUSTOM;
            default -> EntityTargetEvent.TargetReason.UNKNOWN;
        };
    }

    /**
     * EntityTargetEvent (EntityTargetLivingEntityEvent for a living target or none). The server
     * takes a yes or no; a plugin that sets another target cancels the change and the mob takes
     * the plugin's target after the event (Mob.setTarget, reason CUSTOM).
     */
    private static final class Target extends Cancellable {
        private final int world;
        private final UUID mob;
        private final UUID original;

        Target(MemorySegment e, EntityTargetEvent event, int world, UUID mob) {
            super(e, event);
            this.world = world;
            this.mob = mob;
            this.original = targetId(event);
        }

        static Target of(MemorySegment e) {
            if (!Events.listens(EntityTargetEvent.class)) {
                return null;
            }
            VWorld w = contextWorld();
            UUID mob = uuid(e, SoulEvents.EntityTargetEvent.entity);
            Entity entity = entity(w, mob, null);
            if (w == null || entity == null) {
                return null;
            }
            Entity target = entity(w, uuid(e, SoulEvents.EntityTargetEvent.target), null);
            EntityTargetEvent.TargetReason reason = targetReason(e.get(JAVA_INT, SoulEvents.EntityTargetEvent.reason));
            EntityTargetEvent event = target == null || target instanceof LivingEntity
                    ? new EntityTargetLivingEntityEvent(entity, (LivingEntity) target, reason)
                    : new EntityTargetEvent(entity, target, reason);
            return new Target(e, event, w.id, mob);
        }

        private static UUID targetId(EntityTargetEvent event) {
            Entity t = event.getTarget();
            return t == null ? NIL : t.getUniqueId();
        }

        private boolean retargeted() {
            return !((EntityTargetEvent) event).isCancelled()
                    && !targetId((EntityTargetEvent) event).equals(original);
        }

        @Override
        void after() {
            if (retargeted()) {
                cancel(true);
            }
        }

        @Override
        void done() {
            if (!retargeted()) {
                return;
            }
            UUID to = targetId((EntityTargetEvent) event);
            Layer.server.scheduler.onWorld(world, () -> {
                var s = Native.scratch();
                SoulAi.set_target(Ctx.current(), s.uuid(mob), s.uuid(to));
            });
        }
    }

    /**
     * A player uses its item on an entity: {@code PlayerInteractAtEntityEvent} (the point it
     * clicked, relative to the entity's position), the one event Paper fires for the client's
     * interact packet (which carries the point); listeners of {@code PlayerInteractEntityEvent}
     * get it too. Cancelling it cancels the interaction.
     */
    private static final class InteractEntity extends Cancellable {
        private final io.papermc.paper.event.player.PlayerItemFrameChangeEvent frameEvent;

        InteractEntity(
                MemorySegment e,
                org.bukkit.event.player.PlayerInteractAtEntityEvent event,
                io.papermc.paper.event.player.PlayerItemFrameChangeEvent frameEvent) {
            super(e, event);
            this.frameEvent = frameEvent;
            if (frameEvent != null) {
                frameEvent.setCancelled(cancelled());
            }
        }

        @Override
        void stage(EventPriority p) {
            super.stage(p);
            if (frameEvent != null) {
                if (p != EventPriority.MONITOR && ((org.bukkit.event.Cancellable) event).isCancelled()) {
                    frameEvent.setCancelled(true);
                }
                Layer.server.pluginManager.call(frameEvent, p);
                if (p != EventPriority.MONITOR && frameEvent.isCancelled()) {
                    ((org.bukkit.event.Cancellable) event).setCancelled(true);
                    cancel(true);
                }
            }
        }

        static InteractEntity of(MemorySegment e) {
            boolean frameFallback = !ServerStateEvents.NATIVE
                    && Events.listens(io.papermc.paper.event.player.PlayerItemFrameChangeEvent.class);
            // The event shares its handlers with PlayerInteractEntityEvent.
            if (!Events.listens(org.bukkit.event.player.PlayerInteractEntityEvent.class)
                    && !Events.listens(org.bukkit.event.player.PlayerInteractAtEntityEvent.class)
                    && !frameFallback) {
                return null;
            }
            VPlayer player = Layer.server.players.get(uuid(e, SoulEvents.InteractEntityEvent.player));
            VWorld w = contextWorld();
            if (player == null || w == null) {
                return null;
            }
            Entity clicked = entity(w, uuid(e, SoulEvents.InteractEntityEvent.entity), null);
            if (clicked == null) {
                return null;
            }
            EquipmentSlot hand = e.get(JAVA_INT, SoulEvents.InteractEntityEvent.hand) == SoulCore.hand.OFF
                    ? EquipmentSlot.OFF_HAND
                    : EquipmentSlot.HAND;
            io.papermc.paper.event.player.PlayerItemFrameChangeEvent frameEvent = null;
            if (frameFallback && clicked instanceof org.bukkit.entity.ItemFrame frame) {
                ItemStack current = frame.getItem();
                if (current == null || current.getType().isAir()) {
                    ItemStack held = player.getInventory().getItem(hand);
                    if (held != null && !held.getType().isAir()) {
                        frameEvent = new io.papermc.paper.event.player.PlayerItemFrameChangeEvent(
                                player,
                                frame,
                                held.clone(),
                                io.papermc.paper.event.player.PlayerItemFrameChangeEvent.ItemFrameChangeAction.PLACE);
                    }
                } else {
                    frameEvent = new io.papermc.paper.event.player.PlayerItemFrameChangeEvent(
                            player,
                            frame,
                            current.clone(),
                            io.papermc.paper.event.player.PlayerItemFrameChangeEvent.ItemFrameChangeAction.ROTATE);
                }
            }
            long point = SoulEvents.InteractEntityEvent.point;
            Location base = clicked.getLocation();
            return new InteractEntity(
                    e,
                    new org.bukkit.event.player.PlayerInteractAtEntityEvent(
                            player,
                            clicked,
                            new org.bukkit.util.Vector(
                                    e.get(JAVA_DOUBLE, point + SoulCore.Vec3.x) - base.getX(),
                                    e.get(JAVA_DOUBLE, point + SoulCore.Vec3.y) - base.getY(),
                                    e.get(JAVA_DOUBLE, point + SoulCore.Vec3.z) - base.getZ()),
                            hand),
                    frameEvent);
        }
    }

    private static final class Move extends Events.State {
        /** Paper fires the event only for a move of more than 1/16 block or a turn of more than 10°. */
        private static final double MIN_MOVE_SQ = 1.0 / 256;

        private static final float MIN_TURN = 10;

        private final PlayerMoveEvent event;
        private final VPlayer player;
        /** Where the player was before the packet. */
        private final Location before;

        private Location to;

        private Move(MemorySegment e, VPlayer player, Location from, Location before, Location to) {
            super(e);
            this.player = player;
            this.before = before;
            this.to = to;
            player.cacheLocation(to);
            event = new PlayerMoveEvent(player, from.clone(), to.clone());
            event.setCancelled(cancelled());
        }

        /**
         * As Paper: the event's {@code from} is where the last event left the player (or where
         * the server last put it), and moves below the thresholds fire none.
         */
        static Move of(MemorySegment e) {
            VPlayer player = Layer.server.players.get(uuid(e, SoulEvents.PlayerMoveEvent.player));
            if (player == null || !Events.listens(PlayerMoveEvent.class)) {
                return null;
            }
            Location before = location(e, SoulEvents.PlayerMoveEvent.from);
            Location to = location(e, SoulEvents.PlayerMoveEvent.to);
            Location from = player.moveEventAt;
            Location seen = player.movePacketTo;
            player.movePacketTo = to;
            if (from == null
                    || seen == null
                    || seen.getWorld() != before.getWorld()
                    || seen.getX() != before.getX()
                    || seen.getY() != before.getY()
                    || seen.getZ() != before.getZ()) {
                from = before;
            }
            player.moveEventAt = from;
            float turn = Math.abs(from.getYaw() - to.getYaw()) + Math.abs(from.getPitch() - to.getPitch());
            if (from.getWorld() == to.getWorld() && from.distanceSquared(to) <= MIN_MOVE_SQ && turn <= MIN_TURN) {
                player.cacheLocation(to);
                return null;
            }
            return new Move(e, player, from, before, to);
        }

        @Override
        void done() {
            player.moveEventAt = event.isCancelled() ? null : to.clone();
            player.movePacketTo = to.clone();
        }

        @Override
        void stage(EventPriority p) {
            // Paper: the player is still where it was before the packet while the event runs,
            // with the packet's onGround.
            player.movedOnGround =
                    (header.get(JAVA_INT, SoulEvents.PlayerMoveEvent.flags) & SoulWorlds.move_flag.ON_GROUND) != 0;
            player.movedFrom = before;
            try {
                Layer.server.pluginManager.call(event, p);
            } finally {
                player.movedFrom = null;
            }
            // Paper sets a cancelled move back to the event's from as it is after MONITOR
            // (anti-cheats move it to their set-back there): the server sets the player back to
            // the record's from, which MONITOR may still write (only its cancelling is ignored).
            if (event.isCancelled()) {
                Events.writeLocation(header, SoulEvents.PlayerMoveEvent.from, event.getFrom());
            }
            if (p == EventPriority.MONITOR) {
                return;
            }
            cancel(event.isCancelled());
            if (!event.getTo().equals(to)) {
                to = event.getTo().clone();
                Events.writeLocation(header, SoulEvents.PlayerMoveEvent.to, to);
            }
        }
    }

    static ClickType clickType(int click, int button, int slot) {
        return switch (click) {
            case SoulEvents.click.QUICK_MOVE -> button == 1 ? ClickType.SHIFT_RIGHT : ClickType.SHIFT_LEFT;
            case SoulEvents.click.SWAP -> button == 40 ? ClickType.SWAP_OFFHAND : ClickType.NUMBER_KEY;
            case SoulEvents.click.CLONE -> ClickType.MIDDLE;
            case SoulEvents.click.THROW ->
                slot == -999
                        ? (button == 1 ? ClickType.RIGHT : ClickType.LEFT)
                        : button == 1 ? ClickType.CONTROL_DROP : ClickType.DROP;
            case SoulEvents.click.PICKUP_ALL -> ClickType.DOUBLE_CLICK;
            default ->
                slot == -999
                        ? (button == 1 ? ClickType.WINDOW_BORDER_RIGHT : ClickType.WINDOW_BORDER_LEFT)
                        : button == 1 ? ClickType.RIGHT : ClickType.LEFT;
        };
    }

    static InventoryAction action(ClickType type, ItemStack current, ItemStack cursor, int slot) {
        boolean hasCurrent = current != null && !current.isEmpty();
        boolean hasCursor = cursor != null && !cursor.isEmpty();
        return switch (type) {
            case SHIFT_LEFT, SHIFT_RIGHT ->
                hasCurrent ? InventoryAction.MOVE_TO_OTHER_INVENTORY : InventoryAction.NOTHING;
            case NUMBER_KEY, SWAP_OFFHAND -> InventoryAction.HOTBAR_SWAP;
            case MIDDLE -> hasCurrent ? InventoryAction.CLONE_STACK : InventoryAction.NOTHING;
            case DROP -> hasCurrent ? InventoryAction.DROP_ONE_SLOT : InventoryAction.NOTHING;
            case CONTROL_DROP -> hasCurrent ? InventoryAction.DROP_ALL_SLOT : InventoryAction.NOTHING;
            case DOUBLE_CLICK -> InventoryAction.COLLECT_TO_CURSOR;
            case WINDOW_BORDER_LEFT -> hasCursor ? InventoryAction.DROP_ALL_CURSOR : InventoryAction.NOTHING;
            case WINDOW_BORDER_RIGHT -> hasCursor ? InventoryAction.DROP_ONE_CURSOR : InventoryAction.NOTHING;
            case RIGHT ->
                !hasCursor
                        ? (hasCurrent ? InventoryAction.PICKUP_HALF : InventoryAction.NOTHING)
                        : !hasCurrent || current.isSimilar(cursor)
                                ? InventoryAction.PLACE_ONE
                                : InventoryAction.SWAP_WITH_CURSOR;
            default ->
                !hasCursor
                        ? (hasCurrent ? InventoryAction.PICKUP_ALL : InventoryAction.NOTHING)
                        : !hasCurrent || current.isSimilar(cursor)
                                ? InventoryAction.PLACE_ALL
                                : InventoryAction.SWAP_WITH_CURSOR;
        };
    }
}

// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_DOUBLE;
import static java.lang.foreign.ValueLayout.JAVA_FLOAT;
import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;
import static org.openbukkit.Events.location;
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
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.Registry;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.BlockState;
import org.bukkit.damage.DamageSource;
import org.bukkit.damage.DamageType;
import org.bukkit.entity.AbstractArrow;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.LivingEntity;
import org.bukkit.event.Event;
import org.bukkit.event.EventPriority;
import org.bukkit.event.block.BlockBurnEvent;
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
import org.bukkit.event.entity.EntitySpawnEvent;
import org.bukkit.event.entity.EntityTargetEvent;
import org.bukkit.event.entity.EntityTargetLivingEntityEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.RegisteredListener;
import org.openbukkit.abi.*;
import org.openbukkit.jvm.Native;

/**
 * Native world, entity and menu events → Bukkit events: block place, interact, damage,
 * pistons, fluid flow, spawns, moves, fire, and the inventory events of menus.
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
        m.put("org/bukkit/event/block/BlockPlaceEvent", SoulEvents.EVENT_BLOCK_PLACE);
        m.put("org/bukkit/event/block/BlockMultiPlaceEvent", SoulEvents.EVENT_BLOCK_PLACE);
        m.put("org/bukkit/event/player/PlayerInteractEvent", SoulEvents.EVENT_PLAYER_INTERACT);
        m.put("org/bukkit/event/player/PlayerInteractEntityEvent", SoulEvents.EVENT_PLAYER_INTERACT_ENTITY);
        m.put("org/bukkit/event/player/PlayerInteractAtEntityEvent", SoulEvents.EVENT_PLAYER_INTERACT_ENTITY);
        m.put("org/bukkit/event/entity/EntityDamageEvent", SoulEvents.EVENT_ENTITY_DAMAGE);
        m.put("org/bukkit/event/entity/EntityDamageByEntityEvent", SoulEvents.EVENT_ENTITY_DAMAGE);
        m.put("org/bukkit/event/entity/PlayerDeathEvent", SoulEvents.EVENT_PLAYER_DEATH);
        m.put("org/bukkit/event/entity/EntityDeathEvent", DyingEvents.kind());
        m.put("org/bukkit/event/entity/EntityExplodeEvent", ExplodeEvents.kind());
        m.put("org/bukkit/event/block/BlockExplodeEvent", ExplodeEvents.kind());
        m.put("org/bukkit/event/block/BlockPistonExtendEvent", SoulEvents.EVENT_BLOCK_PISTON);
        m.put("org/bukkit/event/block/BlockPistonRetractEvent", SoulEvents.EVENT_BLOCK_PISTON);
        m.put("org/bukkit/event/block/BlockFromToEvent", SoulEvents.EVENT_BLOCK_FLUID_FLOW);
        m.put("org/bukkit/event/entity/EntityTargetEvent", SoulEvents.EVENT_ENTITY_TARGET);
        m.put("org/bukkit/event/entity/EntityTargetLivingEntityEvent", SoulEvents.EVENT_ENTITY_TARGET);
        m.put("org/bukkit/event/entity/CreatureSpawnEvent", SoulEvents.EVENT_ENTITY_SPAWN);
        m.put("org/bukkit/event/entity/EntitySpawnEvent", SoulEvents.EVENT_ENTITY_SPAWN);
        m.put("org/bukkit/event/entity/ItemSpawnEvent", SoulEvents.EVENT_ENTITY_SPAWN);
        m.put("org/bukkit/event/player/PlayerMoveEvent", SoulEvents.EVENT_PLAYER_MOVE);
        m.put("org/bukkit/event/block/BlockIgniteEvent", SoulEvents.EVENT_BLOCK_IGNITE);
        m.put("org/bukkit/event/block/BlockBurnEvent", SoulEvents.EVENT_BLOCK_BURN);
        m.put("org/bukkit/event/inventory/InventoryOpenEvent", SoulEvents.EVENT_INVENTORY_OPEN);
        m.put("io/papermc/paper/event/block/BlockLockCheckEvent", MenuLocks.kind());
        m.put("org/bukkit/event/inventory/InventoryClickEvent", SoulEvents.EVENT_INVENTORY_CLICK);
        m.put("org/bukkit/event/inventory/InventoryDragEvent", SoulEvents.EVENT_INVENTORY_DRAG);
        m.put("org/bukkit/event/inventory/InventoryCloseEvent", SoulEvents.EVENT_INVENTORY_CLOSE);
        EventStates.kinds(m);
        return Map.copyOf(m);
    }

    /** Native kinds a listened kind needs as well (menus: open and close keep the views). */
    static void implied(java.util.Set<Integer> kinds) {
        EventStates.implied(kinds);
        // PreCreatureSpawnEvent of spawn eggs comes with the spawn event.
        if (kinds.contains(SoulEvents.EVENT_PRE_CREATURE_SPAWN)) {
            kinds.add(SoulEvents.EVENT_ENTITY_SPAWN);
        }
        // PlayerMoveEvent also comes for who steers a vehicle.
        if (kinds.contains(SoulEvents.EVENT_PLAYER_MOVE)) {
            kinds.add(SoulEvents.EVENT_VEHICLE_STEER);
        }
        // PlayerPickupArrowEvent shares the handler list of PlayerPickupItemEvent (the item kind).
        if (kinds.contains(SoulEvents.EVENT_ENTITY_PICKUP_ITEM)) {
            kinds.add(SoulEvents.EVENT_PLAYER_PICKUP_ARROW);
            // Paper calls the pickup events for an item the player cannot take, too.
            kinds.add(SoulEvents.EVENT_PLAYER_PICKUP_ATTEMPT);
        }
        // PlayerPickBlockEvent and PlayerPickEntityEvent share PlayerPickItemEvent's handler list.
        if (kinds.contains(SoulEvents.EVENT_PLAYER_PICK_BLOCK) || kinds.contains(SoulEvents.EVENT_PLAYER_PICK_ENTITY)) {
            kinds.add(SoulEvents.EVENT_PLAYER_PICK_BLOCK);
            kinds.add(SoulEvents.EVENT_PLAYER_PICK_ENTITY);
        }
        // PlayerLaunchProjectileEvent takes the stack of the throw before the launch.
        if (kinds.contains(SoulEvents.EVENT_PROJECTILE_LAUNCH)) {
            kinds.add(SoulEvents.EVENT_PLAYER_LAUNCH_PROJECTILE);
            kinds.add(SoulEvents.EVENT_ENTITY_SPAWN);
        }
        if (kinds.contains(SoulEvents.EVENT_INVENTORY_CLICK)
                || kinds.contains(SoulEvents.EVENT_INVENTORY_DRAG)
                || kinds.contains(SoulEvents.EVENT_INVENTORY_OPEN)
                || kinds.contains(SoulEvents.EVENT_INVENTORY_CLOSE)) {
            kinds.add(SoulEvents.EVENT_INVENTORY_OPEN);
            kinds.add(SoulEvents.EVENT_INVENTORY_CLOSE);
            kinds.add(SoulEvents.EVENT_INVENTORY_CLICK);
        }
        RespawnEvents.imply(kinds);
        // Death events: the listeners of players' and other deaths share one handler list. On older
        // servers a player's drops come after its death.
        if (kinds.contains(SoulEvents.EVENT_PLAYER_DEATH) || kinds.contains(DyingEvents.kind())) {
            kinds.add(SoulEvents.EVENT_PLAYER_DEATH);
            kinds.add(DyingEvents.kind());
        }
    }

    static Events.State create(int kind, MemorySegment header) {
        return switch (kind) {
            case SoulEvents.EVENT_BLOCK_PLACE -> Place.of(header.reinterpret(SoulEvents.PlayerBlockEvent.SIZE));
            case SoulEvents.EVENT_PLAYER_INTERACT -> Clicks.of(header.reinterpret(SoulEvents.InteractEvent.SIZE));
            case SoulEvents.EVENT_ENTITY_DAMAGE ->
                Damage.of(header.reinterpret(
                        NativeProps.hasEvents41()
                                ? SoulEvents.EntityDamageEvent.SIZE
                                : NativeProps.hasEvents21()
                                        ? SoulEvents.EntityDamageEvent.armor
                                        : SoulEvents.EntityDamageEvent.protection));
            case SoulEvents.EVENT_PLAYER_DEATH ->
                NativeProps.hasEvents50()
                        ? DyingEvents.player(header.reinterpret(SoulEvents.PlayerDeathEvent.SIZE))
                        : PlayerDeath.of(header.reinterpret(SoulEvents.PlayerDeathEvent.level_fate));
            case SoulEvents.EVENT_ENTITY_DYING -> DyingEvents.mob(header.reinterpret(SoulEvents.EntityDyingEvent.SIZE));
            case SoulEvents.EVENT_ENTITY_DROPS -> Drops.of(header.reinterpret(SoulEvents.EntityDropsEvent.SIZE));
            case SoulEvents.EVENT_ENTITY_EXPLODE -> ExplodeEvents.of(header.reinterpret(SoulEvents.ExplodeEvent.SIZE));
            case SoulEvents.EVENT_EXPLOSION_BLOCKS ->
                ExplodeEvents.blast(header.reinterpret(SoulEvents.ExplosionBlocksEvent.SIZE));
            case SoulEvents.EVENT_BLOCK_PISTON -> Piston.of(header.reinterpret(SoulEvents.PistonEvent.SIZE));
            case SoulEvents.EVENT_BLOCK_FLUID_FLOW -> Simple.flow(header.reinterpret(SoulEvents.FluidFlowEvent.SIZE));
            case SoulEvents.EVENT_ENTITY_SPAWN -> Spawn.of(header.reinterpret(SoulEvents.EntitySpawnEvent.SIZE));
            case SoulEvents.EVENT_ENTITY_TARGET -> Target.of(header.reinterpret(SoulEvents.EntityTargetEvent.SIZE));
            case SoulEvents.EVENT_PLAYER_INTERACT_ENTITY ->
                InteractEntity.of(header.reinterpret(SoulEvents.InteractEntityEvent.SIZE));
            case SoulEvents.EVENT_PLAYER_MOVE -> Move.of(header.reinterpret(SoulEvents.PlayerMoveEvent.SIZE));
            case SoulEvents.EVENT_BLOCK_IGNITE -> Simple.ignite(header.reinterpret(SoulEvents.IgniteEvent.SIZE));
            case SoulEvents.EVENT_BLOCK_BURN -> Simple.burn(header.reinterpret(SoulEvents.BlockChangeEvent.SIZE));
            case SoulEvents.EVENT_INVENTORY_OPEN ->
                MenuStates.MenuOpen.of(header.reinterpret(SoulEvents.MenuEvent.SIZE));
            case SoulEvents.EVENT_MENU_LOCK -> MenuLocks.asked(header.reinterpret(SoulEvents.MenuLockEvent.SIZE));
            case SoulEvents.EVENT_INVENTORY_CLICK ->
                MenuStates.Click.of(header.reinterpret(SoulEvents.ClickEvent.SIZE));
            case SoulEvents.EVENT_INVENTORY_DRAG -> MenuStates.Drag.of(header.reinterpret(SoulEvents.DragEvent.SIZE));
            case SoulEvents.EVENT_INVENTORY_CLOSE ->
                MenuStates.MenuClose.of(header.reinterpret(SoulEvents.MenuEvent.SIZE));
            default -> EventStates.create(kind, header);
        };
    }

    // ----- Helpers

    /** The world of the current context (the event's world); null outside a world. */
    static VWorld contextWorld() {
        MemorySegment owner = Native.scratchKept().alloc(SoulCore.Owner.SIZE);
        if (SoulScheduler.current(Ctx.current(), owner) != SoulCore.STATUS_OK) {
            return null;
        }
        int kind = owner.get(JAVA_INT, SoulCore.Owner.kind);
        if (kind != SoulCore.OWNER_WORLD && kind != SoulCore.OWNER_REGION && kind != SoulCore.OWNER_ENTITY) {
            return null;
        }
        return world(owner, SoulCore.Owner.world);
    }

    /** Whether the event has the whole record of {@code size} bytes: an older server's ends earlier. */
    static boolean whole(MemorySegment e, long size) {
        return e.byteSize() >= size && e.get(JAVA_INT, SoulCore.EventHeader.size) >= size;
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
        return Facades.watch(VEntity.create(w, id, type));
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
        void adopt(boolean cancelled) {
            ((org.bukkit.event.Cancellable) event).setCancelled(cancelled);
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

        /** Another plugin that takes the cancelling back allows what {@code setBuild(false)} forbade. */
        @Override
        void adopt(boolean cancelled) {
            super.adopt(cancelled);
            if (!cancelled) {
                ((BlockPlaceEvent) event).setBuild(true);
            }
        }

        @Override
        void after() {
            if (!((BlockPlaceEvent) event).canBuild()) {
                cancel(true);
            }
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
            if (!extend && !moved.isEmpty()) {
                // Paper names the way the pulled blocks go, else the piston's face.
                dir = dir.getOppositeFace();
            } else if (!extend
                    && SoulEvents.hostMinor() >= 67 // older servers never name the pulled blocks
                    && piston.getType() == org.bukkit.Material.STICKY_PISTON
                    && !piston.getRelative(dir, 2).getType().isAir()) {
                // Paper has no event for a sticky piston that leaves the block in front of it.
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

        /** A fluid that flows, or (events 1.75) a dragon egg about to teleport to {@code pos}. */
        static Simple flow(MemorySegment e) {
            VWorld w = world(e, SoulEvents.FluidFlowEvent.world);
            if (w == null || !RestingEvents.heard(SoulEvents.EVENT_BLOCK_FLUID_FLOW)) {
                return null;
            }
            Block source = block(w, pos(e, SoulEvents.FluidFlowEvent.from));
            Block to = block(w, pos(e, SoulEvents.FluidFlowEvent.pos));
            // A flow to a neighbour names its face (Paper's events of fluids), else SELF with the target.
            // A dragon egg always names its target.
            boolean egg = NativeProps.hasEvents75()
                    && VBlockData.of(e.get(JAVA_INT, SoulEvents.FluidFlowEvent.new_state))
                                    .getMaterial()
                            == org.bukkit.Material.DRAGON_EGG;
            org.bukkit.block.BlockFace face = egg ? null : source.getFace(to);
            return new Simple(
                    e,
                    face != null && face != org.bukkit.block.BlockFace.SELF
                            ? new BlockFromToEvent(source, face)
                            : new BlockFromToEvent(source, to));
        }

        static Simple ignite(MemorySegment e) {
            VWorld w = world(e, SoulEvents.IgniteEvent.world);
            if (w == null || !RestingEvents.heard(SoulEvents.EVENT_BLOCK_IGNITE)) {
                return null;
            }
            BlockIgniteEvent.IgniteCause cause = switch (e.get(JAVA_INT, SoulEvents.IgniteEvent.cause)) {
                case SoulEvents.IGNITE_CAUSE_FLINT_AND_STEEL -> BlockIgniteEvent.IgniteCause.FLINT_AND_STEEL;
                case SoulEvents.IGNITE_CAUSE_LAVA -> BlockIgniteEvent.IgniteCause.LAVA;
                case SoulEvents.IGNITE_CAUSE_LIGHTNING -> BlockIgniteEvent.IgniteCause.LIGHTNING;
                case SoulEvents.IGNITE_CAUSE_SPREAD -> BlockIgniteEvent.IgniteCause.SPREAD;
                case SoulEvents.IGNITE_CAUSE_FIREBALL -> BlockIgniteEvent.IgniteCause.FIREBALL;
                case SoulEvents.IGNITE_CAUSE_EXPLOSION -> BlockIgniteEvent.IgniteCause.EXPLOSION;
                case SoulEvents.IGNITE_CAUSE_ARROW -> BlockIgniteEvent.IgniteCause.ARROW;
                case SoulEvents.IGNITE_CAUSE_ENDER_CRYSTAL -> BlockIgniteEvent.IgniteCause.ENDER_CRYSTAL;
                default -> BlockIgniteEvent.IgniteCause.FLINT_AND_STEEL;
            };
            UUID who = uuid(e, SoulEvents.IgniteEvent.player);
            Entity igniter = entity(w, who.equals(NIL) ? uuid(e, SoulEvents.IgniteEvent.entity) : who, null);
            boolean lit = e.get(JAVA_INT, SoulCore.EventHeader.size) >= SoulEvents.IgniteEvent.SIZE
                    && e.get(JAVA_INT, SoulEvents.IgniteEvent.has_source) != 0;
            Block source = lit ? block(w, pos(e, SoulEvents.IgniteEvent.source)) : null;
            return new Simple(
                    e, new BlockIgniteEvent(block(w, pos(e, SoulEvents.IgniteEvent.pos)), cause, igniter, source));
        }

        static Simple burn(MemorySegment e) {
            VWorld w = world(e, SoulEvents.BlockChangeEvent.world);
            if (w == null || !RestingEvents.heard(SoulEvents.EVENT_BLOCK_BURN)) {
                return null;
            }
            Block fire = e.get(JAVA_INT, SoulCore.EventHeader.size) < SoulEvents.BlockChangeEvent.SIZE
                    ? null
                    : block(w, pos(e, SoulEvents.BlockChangeEvent.source));
            return new Simple(e, new BlockBurnEvent(block(w, pos(e, SoulEvents.BlockChangeEvent.pos)), fire));
        }
    }

    // ----- Entities

    /** The cause of a damage type where nothing tells who or what dealt it. */
    static EntityDamageEvent.DamageCause cause(String damageType) {
        String t = damageType.substring(damageType.indexOf(':') + 1);
        String name = switch (t) {
            case "player_attack", "mob_attack", "mob_attack_no_aggro", "sting", "spear", "mace_smash" ->
                "ENTITY_ATTACK";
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
                    "fireworks",
                    "ender_pearl" -> "PROJECTILE";
            case "fall" -> "FALL";
            case "in_fire" -> "FIRE";
            case "on_fire" -> "FIRE_TICK";
            case "lava" -> "LAVA";
            case "drown" -> "DROWNING";
            case "starve" -> "STARVATION";
            // Paper has no HOT_FLOOR and CAMPFIRE: a magma block and a campfire that hurt are a contact.
            case "cactus", "sweet_berry_bush", "stalagmite", "hot_floor", "campfire", "sulfur_cube_hot" -> "CONTACT";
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

    /**
     * The cause of damage that neither an entity nor a block did, as on Paper: types that only
     * those do otherwise, such as {@code thrown}, have none of their own then.
     */
    static EntityDamageEvent.DamageCause causeOfNobody(String typeKey) {
        return switch (typeKey) {
            case "minecraft:out_of_world",
                    "minecraft:lava",
                    "minecraft:starve",
                    "minecraft:wither",
                    "minecraft:in_wall",
                    "minecraft:drown",
                    "minecraft:on_fire",
                    "minecraft:magic",
                    "minecraft:fall",
                    "minecraft:fly_into_wall",
                    "minecraft:cramming",
                    "minecraft:dry_out",
                    "minecraft:freeze",
                    "minecraft:generic_kill",
                    "minecraft:outside_border" -> cause(typeKey);
            default -> EntityDamageEvent.DamageCause.CUSTOM;
        };
    }

    /**
     * The cause of a hit by {@code damager} as on Paper: primed TNT is a block's explosion, a
     * projectile is one whatever its damage, and a type that is not an entity's own way to hurt is
     * an attack, such as the {@code indirect_magic} of a guardian's beam or of owned evoker fangs.
     */
    static EntityDamageEvent.DamageCause causeOfHit(String typeKey, Entity damager) {
        if (DamageKind.explosion(typeKey)) {
            return damager instanceof org.bukkit.entity.TNTPrimed
                    ? EntityDamageEvent.DamageCause.BLOCK_EXPLOSION
                    : EntityDamageEvent.DamageCause.ENTITY_EXPLOSION;
        }
        if (damager instanceof org.bukkit.entity.Projectile) {
            return damager instanceof org.bukkit.entity.ThrownPotion
                    ? EntityDamageEvent.DamageCause.MAGIC
                    : EntityDamageEvent.DamageCause.PROJECTILE;
        }
        return switch (typeKey) {
            case "minecraft:thorns",
                    "minecraft:sonic_boom",
                    "minecraft:falling_stalactite",
                    "minecraft:falling_block",
                    "minecraft:falling_anvil",
                    "minecraft:lightning_bolt",
                    "minecraft:dragon_breath",
                    "minecraft:magic",
                    // its touch, which only servers since events 1.107 tell
                    "minecraft:sulfur_cube_hot" -> cause(typeKey);
            default -> EntityDamageEvent.DamageCause.ENTITY_ATTACK;
        };
    }

    /**
     * The cause of damage {@code causer} is behind when nothing tells what hit: the type names a
     * projectile, and {@code indirect_magic} is a potion's unless the causer has magic of its own.
     */
    static EntityDamageEvent.DamageCause causeOfCauser(String typeKey, Entity causer) {
        if (typeKey.equals("minecraft:indirect_magic")) {
            return causer instanceof org.bukkit.entity.Guardian || causer instanceof org.bukkit.entity.Evoker
                    ? EntityDamageEvent.DamageCause.ENTITY_ATTACK
                    : EntityDamageEvent.DamageCause.MAGIC;
        }
        EntityDamageEvent.DamageCause cause = cause(typeKey);
        return DamageKind.explosion(typeKey) || cause == EntityDamageEvent.DamageCause.CUSTOM
                ? causeOfHit(typeKey, causer)
                : cause;
    }

    /**
     * The cause Paper names at the damage itself, whatever its type and who did it
     * ({@code knownCause}); null for damage whose type tells the cause.
     */
    static EntityDamageEvent.DamageCause knownCause(int origin) {
        return switch (origin) {
            case SoulEvents.DAMAGE_ORIGIN_POISON -> EntityDamageEvent.DamageCause.POISON;
            case SoulEvents.DAMAGE_ORIGIN_MELTING -> EntityDamageEvent.DamageCause.MELTING;
            case SoulEvents.DAMAGE_ORIGIN_SWEEP_ATTACK -> EntityDamageEvent.DamageCause.ENTITY_SWEEP_ATTACK;
            case SoulEvents.DAMAGE_ORIGIN_DRY_OUT -> EntityDamageEvent.DamageCause.DRYOUT;
            case SoulEvents.DAMAGE_ORIGIN_TOUCH -> EntityDamageEvent.DamageCause.CONTACT;
            default -> null;
        };
    }

    /** {@link #knownCause(int)} of the event {@code e}, whose record has its origin at {@code offset}. */
    static EntityDamageEvent.DamageCause knownCause(MemorySegment e, long offset) {
        return NativeProps.hasEvents107() ? knownCause(e.get(JAVA_INT, offset)) : null;
    }

    /**
     * What a damage type key of an event means to the API, parsed once per key: its type (null
     * for one the registry lacks) and that type's {@link DamageModifiers#tags}.
     */
    private record DamageKind(
            String typeKey, EntityDamageEvent.DamageCause cause, DamageType type, int tags, boolean explosion) {
        private static volatile DamageKind[] known = new DamageKind[64];

        static DamageKind of(int key) {
            DamageKind[] cache = known;
            DamageKind kind = key > 0 && key < cache.length ? cache[key] : null;
            if (kind == null) {
                String name = Api.keyName(key);
                String typeKey = name == null ? "" : name;
                NamespacedKey k = NamespacedKey.fromString(typeKey);
                DamageType type = k == null ? null : Registry.DAMAGE_TYPE.get(k);
                kind = new DamageKind(
                        typeKey, WorldEvents.cause(typeKey), type, DamageModifiers.tags(type), explosion(typeKey));
                remember(key, kind);
            }
            return kind;
        }

        private static boolean explosion(String typeKey) {
            return switch (typeKey) {
                case "minecraft:explosion", "minecraft:player_explosion", "minecraft:fireworks" -> true;
                default -> false;
            };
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

    /** A hit the victim's own {@code hurtServer} refuses: Paper fires no event for it. */
    private static final class RefusedDamage extends Events.State {
        private RefusedDamage(MemorySegment e) {
            super(e);
        }

        @Override
        void stage(EventPriority p) {
            if (p != EventPriority.MONITOR) {
                cancel(true);
            }
        }
    }

    private static final class Damage extends Events.State {
        private final EntityDamageEvent event;
        private double damage;
        /** The native event's amount as the layer last saw it. */
        private float amount;

        private final NmsFakeHost.Motion motion;

        private Damage(MemorySegment e, EntityDamageEvent event) {
            super(e);
            this.event = event;
            this.damage = event.getDamage();
            this.amount = e.get(JAVA_FLOAT, SoulEvents.EntityDamageEvent.amount);
            event.setCancelled(cancelled());
            motion = NmsMode.running() ? NmsFakeHost.motion(event.getEntity()) : null;
        }

        @Override
        void done() {
            if (motion != null) NmsFakeHost.motionSet(motion);
        }

        @SuppressWarnings("removal")
        static Events.State of(MemorySegment e) {
            if (!RestingEvents.heard(SoulEvents.EVENT_ENTITY_DAMAGE)) {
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
            // An older server does not name its type: then it is asked of the world, where an end crystal is gone.
            String directKey = WorldEvents.whole(e, SoulEvents.EntityDamageEvent.SIZE)
                    ? key(e, SoulEvents.EntityDamageEvent.direct_kind)
                    : null;
            Entity direct = entity(w, directId, directKey);
            Entity attacker = attackerId.equals(directId) ? direct : entity(w, attackerId, null);
            DamageType type = kind.type;
            DamageSource.Builder source = DamageSource.builder(type != null ? type : DamageType.GENERIC);
            if (attacker != null) {
                source.withCausingEntity(attacker);
            }
            if (direct != null) {
                source.withDirectEntity(direct);
            }
            // As Paper: the entity that hit (the projectile, the TNT); who is behind it is the
            // source's causing entity and the projectile's shooter. Without one in the world any more, who caused it.
            Entity damager = direct != null ? direct : attacker;
            // An explosion nobody made has no cause of its own, as on Paper.
            EntityDamageEvent.DamageCause known = knownCause(e, SoulEvents.EntityDamageEvent.origin);
            EntityDamageEvent.DamageCause cause = known != null
                    ? known
                    : damager != null
                            ? direct != null ? causeOfHit(typeKey, direct) : causeOfCauser(typeKey, attacker)
                            : kind.explosion ? EntityDamageEvent.DamageCause.CUSTOM : kind.cause;
            DamageSource built = source.build();
            if (victim instanceof VPlayer
                    && NmsMode.running()
                    && org.openbukkit.nms.Nms.hurtsItself(victim.getUniqueId())) {
                // A bot plugin's player decides about the hit before the event, as on Paper.
                float own = org.openbukkit.nms.Nms.ownHurt(
                        victim.getUniqueId(), NmsBridge.damageSource(built), (float) amount);
                if (Float.isNaN(own)) {
                    return new RefusedDamage(e);
                }
                if (own != (float) amount) {
                    amount = own;
                    e.set(JAVA_FLOAT, SoulEvents.EntityDamageEvent.amount, own);
                }
            }
            // with the server's own reductions as modifiers: getFinalDamage is what it takes
            DamageModifiers.Modifiers m = victim instanceof LivingEntity living
                    ? DamageModifiers.reported(e, living, kind.type, kind.tags, amount)
                    : null;
            EntityDamageEvent event;
            if (damager != null) {
                boolean critical = direct instanceof AbstractArrow arrow && arrow.isCritical();
                event = m != null
                        ? new EntityDamageByEntityEvent(
                                damager, victim, cause, built, m.values(), m.functions(), critical)
                        : new EntityDamageByEntityEvent(damager, victim, cause, built, amount);
            } else {
                event = ProtectionEvents.byBlock(e, w, victim, typeKey, cause, built, amount, m);
                if (event == null) {
                    // An attacker that is gone by now still counts.
                    if (known == null && attackerId.equals(NIL) && directId.equals(NIL)) {
                        cause = causeOfNobody(typeKey);
                    }
                    event = m != null
                            ? new EntityDamageEvent(victim, cause, built, m.values(), m.functions())
                            : new EntityDamageEvent(victim, cause, built, amount);
                }
            }
            return new Damage(e, event);
        }

        @Override
        void adopt(boolean cancelled) {
            event.setCancelled(cancelled);
        }

        /** Between two stages nobody else changes the event here: one without a listener does nothing. */
        @Override
        boolean idle(EventPriority p) {
            if (p == EventPriority.MONITOR) {
                return false;
            }
            for (RegisteredListener l : event.getHandlers().getRegisteredListeners()) {
                if (l.getPriority() == p) {
                    return false;
                }
            }
            return true;
        }

        @Override
        void stage(EventPriority p) {
            // the amount as another plugin of the server left it
            float now = header.get(JAVA_FLOAT, SoulEvents.EntityDamageEvent.amount);
            if (now != amount) {
                amount = now;
                event.setDamage(now);
                damage = event.getDamage();
            }
            Layer.server.pluginManager.call(event, p);
            if (p == EventPriority.MONITOR) {
                if (!event.isCancelled()) {
                    VEntity.rememberDamage(event.getEntity().getUniqueId(), event);
                }
                return;
            }
            cancel(event.isCancelled());
            if (event.getDamage() != damage) {
                damage = event.getDamage();
                amount = (float) damage;
                header.set(JAVA_FLOAT, SoulEvents.EntityDamageEvent.amount, amount);
            }
        }
    }

    /**
     * The last damage of a dying entity when no damage event recorded one (nobody listened):
     * from the death's damage type, so {@code getLastDamageCause} answers in death handlers.
     */
    @SuppressWarnings("removal")
    static void lastDamage(Entity victim, String typeKey, Entity killer, EntityDamageEvent.DamageCause known) {
        if (VEntity.hasLastDamage(victim.getUniqueId())) {
            return;
        }
        EntityDamageEvent.DamageCause cause = known != null
                ? known
                : killer != null
                        ? causeOfCauser(typeKey, killer)
                        : DamageKind.explosion(typeKey) ? EntityDamageEvent.DamageCause.CUSTOM : cause(typeKey);
        DamageSource source = source(typeKey, killer);
        VEntity.rememberDamage(
                victim.getUniqueId(),
                killer != null
                        ? new EntityDamageByEntityEvent(killer, victim, cause, source, 0)
                        : new EntityDamageEvent(victim, cause, source, 0));
    }

    /** A damage source of a type key with the entity responsible (causing and direct). */
    static DamageSource source(String typeKey, Entity killer) {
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
        setStacks(out, stacks, false);
    }

    /** {@code slots}: an empty stack keeps its place, and one the server refuses changes none. */
    static void setStacks(MemorySegment out, List<ItemStack> stacks, boolean slots) {
        if (out.equals(MemorySegment.NULL)) {
            return;
        }
        MemorySegment rec = out.reinterpret(SoulCore.ItemsOut.SIZE);
        long fn = rec.get(ADDRESS, SoulCore.ItemsOut.set).address();
        MethodHandle set = ITEMS_SETTERS.computeIfAbsent(
                fn, a -> Native.LINKER.downcallHandle(MemorySegment.ofAddress(a), SoulCore.Fn.ItemsSetFn));
        List<Long> handles = new ArrayList<>(stacks.size());
        RuntimeException refused;
        try (Arena arena = Arena.ofConfined()) {
            refused = Api.stacks(stacks, handles, slots);
            if (refused != null && slots) throw refused;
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
        if (refused != null) throw refused;
    }

    /** What the stacks are now: listeners also change the stacks of an event themselves. */
    static List<ItemStack> copies(List<ItemStack> stacks) {
        List<ItemStack> out = new ArrayList<>(stacks.size());
        for (ItemStack stack : stacks) {
            out.add(stack == null ? null : stack.clone());
        }
        return out;
    }

    /**
     * Native drops: a player's carry out its {@code PlayerDeathEvent}; a mob's are an
     * {@code EntityDeathEvent} with its drops and experience.
     */
    private static final class Drops extends Events.State {
        private final EntityDeathEvent event;
        /** What the server's event holds now. */
        private List<ItemStack> original;

        private int exp;

        private Drops(MemorySegment e, EntityDeathEvent event) {
            super(e);
            this.event = event;
            this.original = copies(event.getDrops());
            this.exp = event.getDroppedExp();
        }

        static Drops of(MemorySegment e) {
            UUID id = uuid(e, SoulEvents.EntityDropsEvent.entity);
            if (Layer.server.players.get(id) != null) {
                PlayerDeath.PendingDrops pending = PlayerDeath.PENDING_DROPS.remove(id);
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
            lastDamage(victim, damageType, killer, null);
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
                ApiEvents.deathSound(event, victim);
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
            if (!VItemStack.unchanged(drops, original)) {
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
                original = copies(event.getDrops());
                exp = event.getDroppedExp();
            } else if (event.getEntity() instanceof org.bukkit.entity.ArmorStand stand
                    && !event.isCancelled()
                    && ApiEvents.killing(stand)) {
                // as Paper: a plugin's kill of an armor stand puts it in the dying pose after its death event
                ApiEvents.pose(stand, org.bukkit.entity.Pose.STANDING, org.bukkit.entity.Pose.DYING);
            }
        }
    }

    static CreatureSpawnEvent.SpawnReason reason(int r) {
        String name = switch (r) {
            case SoulEvents.SPAWN_REASON_NATURAL -> "NATURAL";
            case SoulEvents.SPAWN_REASON_CHUNK_GENERATION -> "CHUNK_GEN";
            case SoulEvents.SPAWN_REASON_SPAWNER -> "SPAWNER";
            case SoulEvents.SPAWN_REASON_BREEDING -> "BREEDING";
            case SoulEvents.SPAWN_REASON_JOCKEY -> "JOCKEY";
            case SoulEvents.SPAWN_REASON_EVENT -> "RAID";
            case SoulEvents.SPAWN_REASON_REINFORCEMENT -> "REINFORCEMENTS";
            case SoulEvents.SPAWN_REASON_TRIGGERED -> "TRAP";
            case SoulEvents.SPAWN_REASON_BUCKET -> "BUCKET";
            case SoulEvents.SPAWN_REASON_SPAWN_ITEM_USE -> "SPAWNER_EGG";
            case SoulEvents.SPAWN_REASON_COMMAND -> "COMMAND";
            case SoulEvents.SPAWN_REASON_DISPENSER -> "DISPENSE_EGG";
            case SoulEvents.SPAWN_REASON_PATROL -> "PATROL";
            case SoulEvents.SPAWN_REASON_TRIAL_SPAWNER -> "TRIAL_SPAWNER";
            case SoulEvents.SPAWN_REASON_PLUGIN -> "CUSTOM";
            default -> "DEFAULT";
        };
        try {
            return CreatureSpawnEvent.SpawnReason.valueOf(name);
        } catch (IllegalArgumentException e) {
            return CreatureSpawnEvent.SpawnReason.DEFAULT;
        }
    }

    private static final class Spawn extends Cancellable {
        /**
         * Whether listeners cancelled a spawn event of this thread since a plugin's own spawn started
         * ({@link #spawnStarts}), which reads it. A spawn that went through does not take it back: one
         * a listener made runs before the cancelled one answers.
         */
        static final ThreadLocal<Boolean> CANCELLED = new ThreadLocal<>();

        Spawn(MemorySegment e, Event event) {
            super(e, event);
            if (entity() instanceof VEntity v) {
                v.inSpawnEvent = true;
                v.announced(true);
            }
        }

        /** The entity about to join its world. */
        private Entity entity() {
            if (event instanceof EntitySpawnEvent spawn) return spawn.getEntity();
            return event instanceof org.bukkit.event.vehicle.VehicleCreateEvent v ? v.getVehicle() : null;
        }

        @Override
        void done() {
            if (entity() instanceof VEntity v) {
                if (cancelled()) v.keepRemoved(false, true);
                v.inSpawnEvent = false;
                v.announced(false);
            }
            if (cancelled()) CANCELLED.set(true);
        }

        @Override
        void after() {
            if (entity() instanceof VEntity v && v.removedInSpawnEvent) {
                cancel(true);
            }
            if (cancelled()) CANCELLED.set(true);
        }

        static Spawn of(MemorySegment e) {
            Location at = location(e, SoulEvents.EntitySpawnEvent.at);
            if (!(at.getWorld() instanceof VWorld w)) {
                return null;
            }
            int why = e.get(JAVA_INT, SoulEvents.EntitySpawnEvent.reason);
            // as Paper: no event for the mobs a new chunk starts with, nor for their riders; plugins find them
            // in the chunk at ChunkLoadEvent
            if (why == SoulEvents.SPAWN_REASON_CHUNK_GENERATION
                    || why == SoulEvents.SPAWN_REASON_JOCKEY
                            && VEntityTraits.ofNewChunk(uuid(e, SoulEvents.EntitySpawnEvent.parent))) {
                return null;
            }
            EntityType type = VEntity.typeOf(key(e, SoulEvents.EntitySpawnEvent.kind));
            CreatureSpawnEvent.SpawnReason reason =
                    why == SoulEvents.SPAWN_REASON_STRUCTURE && VEntityTraits.hutMob(type, at.getX(), at.getZ())
                            ? CreatureSpawnEvent.SpawnReason.CHUNK_GEN
                            : reason(why);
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
            Layer.server.pluginManager.fire(pre);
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
            case SoulEvents.TARGET_REASON_CLOSEST_PLAYER -> EntityTargetEvent.TargetReason.CLOSEST_PLAYER;
            case SoulEvents.TARGET_REASON_CLOSEST_ENTITY -> EntityTargetEvent.TargetReason.CLOSEST_ENTITY;
            case SoulEvents.TARGET_REASON_RETALIATE -> EntityTargetEvent.TargetReason.TARGET_ATTACKED_ENTITY;
            case SoulEvents.TARGET_REASON_OWNER -> EntityTargetEvent.TargetReason.OWNER_ATTACKED_TARGET;
            case SoulEvents.TARGET_REASON_DEFEND_VILLAGE -> EntityTargetEvent.TargetReason.DEFEND_VILLAGE;
            case SoulEvents.TARGET_REASON_FORGET -> EntityTargetEvent.TargetReason.FORGOT_TARGET;
            case SoulEvents.TARGET_REASON_TEMPT -> EntityTargetEvent.TargetReason.TEMPT;
            default -> EntityTargetEvent.TargetReason.UNKNOWN;
        };
    }

    /**
     * EntityTargetEvent (EntityTargetLivingEntityEvent for a living target or none). The server
     * takes a yes or no; a plugin that sets another target cancels the change and the mob takes
     * the plugin's target after the event (Mob.setTarget). A mob tempted by food (TEMPT) only stops
     * following then: whom it follows is not its attack target.
     */
    private static final class Target extends Cancellable {
        private final int world;
        private final UUID mob;
        private final Entity target;
        private final UUID original;

        Target(MemorySegment e, EntityTargetEvent event, int world, UUID mob) {
            super(e, event);
            this.world = world;
            this.mob = mob;
            this.target = event.getTarget();
            this.original = targetId(event);
        }

        static Target of(MemorySegment e) {
            if (!RestingEvents.heard(SoulEvents.EVENT_ENTITY_TARGET)) {
                return null;
            }
            VWorld w = contextWorld();
            UUID mob = uuid(e, SoulEvents.EntityTargetEvent.entity);
            Entity entity = entity(w, mob, null);
            if (w == null || entity == null) {
                return null;
            }
            Entity target = entity(w, uuid(e, SoulEvents.EntityTargetEvent.target), null);
            int why = e.get(JAVA_INT, SoulEvents.EntityTargetEvent.reason);
            if (why == SoulEvents.TARGET_REASON_PLUGIN) {
                // as Paper: Mob.setTarget fires no event
                return null;
            }
            EntityTargetEvent.TargetReason reason = targetReason(why);
            EntityTargetEvent event = target == null || target instanceof LivingEntity
                    ? new EntityTargetLivingEntityEvent(entity, (LivingEntity) target, reason)
                    : new EntityTargetEvent(entity, target, reason);
            return new Target(e, event, w.id, mob);
        }

        private static UUID targetId(EntityTargetEvent event) {
            Entity t = event.getTarget();
            return t == null ? NIL : t.getUniqueId();
        }

        /** Another plugin that takes the cancelling of a new target back lets the mob take the server's. */
        @Override
        void adopt(boolean cancelled) {
            super.adopt(cancelled);
            if (!cancelled) {
                ((EntityTargetEvent) event).setTarget(target);
            }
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
            if (!retargeted() || ((EntityTargetEvent) event).getReason() == EntityTargetEvent.TargetReason.TEMPT) {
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
        InteractEntity(MemorySegment e, org.bukkit.event.player.PlayerInteractAtEntityEvent event) {
            super(e, event);
        }

        static InteractEntity of(MemorySegment e) {
            // The event shares its handlers with PlayerInteractEntityEvent.
            if (!Events.listens(org.bukkit.event.player.PlayerInteractEntityEvent.class)
                    && !Events.listens(org.bukkit.event.player.PlayerInteractAtEntityEvent.class)) {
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
            EquipmentSlot hand = e.get(JAVA_INT, SoulEvents.InteractEntityEvent.hand) == SoulCore.HAND_OFF
                    ? EquipmentSlot.OFF_HAND
                    : EquipmentSlot.HAND;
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
                            hand));
        }
    }

    /** Paper fires {@code PlayerMoveEvent} only for a move of more than 1/16 block or a turn of more than 10°. */
    static boolean moved(Location from, Location to) {
        return from.getWorld() != to.getWorld()
                || from.distanceSquared(to) > 1.0 / 256
                || Math.abs(Location.normalizeYaw(from.getYaw() - to.getYaw()))
                                + Math.abs(from.getPitch() - to.getPitch())
                        > 10;
    }

    private static final class Move extends Events.State {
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
                    || seen.getZ() != before.getZ()
                    // a teleport to the same place that only turned the player resets it as well
                    || seen.getYaw() != before.getYaw()
                    || seen.getPitch() != before.getPitch()) {
                from = before;
            }
            player.moveEventAt = from;
            if (!moved(from, to)) {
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
        void adopt(boolean cancelled) {
            event.setCancelled(cancelled);
        }

        @Override
        void stage(EventPriority p) {
            // Paper: the player is still where it was before the packet while the event runs,
            // with the packet's onGround.
            player.movedOnGround =
                    (header.get(JAVA_INT, SoulEvents.PlayerMoveEvent.flags) & SoulWorlds.MOVE_FLAG_ON_GROUND) != 0;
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
}

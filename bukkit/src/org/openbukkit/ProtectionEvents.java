// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.JAVA_INT;

import io.papermc.paper.event.entity.EntityBreakByEntityEvent;
import io.papermc.paper.event.entity.EntityBreakEvent;
import io.papermc.paper.event.player.PlayerOpenSignEvent;
import java.lang.foreign.MemorySegment;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.BlockState;
import org.bukkit.block.Sign;
import org.bukkit.block.sign.Side;
import org.bukkit.damage.DamageSource;
import org.bukkit.damage.DamageType;
import org.bukkit.entity.AbstractArrow;
import org.bukkit.entity.AreaEffectCloud;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.Cushion;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Hanging;
import org.bukkit.entity.Item;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.entity.ThrownPotion;
import org.bukkit.entity.Trident;
import org.bukkit.event.Event;
import org.bukkit.event.entity.EntityDamageByBlockEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityPlaceEvent;
import org.bukkit.event.entity.LingeringPotionSplashEvent;
import org.bukkit.event.hanging.HangingBreakByEntityEvent;
import org.bukkit.event.hanging.HangingBreakEvent;
import org.bukkit.event.hanging.HangingPlaceEvent;
import org.bukkit.event.player.PlayerArmorStandManipulateEvent;
import org.bukkit.event.player.PlayerBucketEntityEvent;
import org.bukkit.event.player.PlayerDropItemEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.util.BoundingBox;
import org.openbukkit.abi.SoulCore;
import org.openbukkit.abi.SoulEvents;
import org.openbukkit.jvm.Native;

/**
 * The events protection plugins (WorldGuard, GriefPrevention, Towny) rely on, from the native
 * events of soulshale.events 1.10: placing and breaking item frames, paintings and leash knots
 * ({@code HangingPlaceEvent}, {@code HangingBreakEvent}, {@code HangingBreakByEntityEvent}),
 * placing armour stands, end crystals, boats and minecarts ({@code EntityPlaceEvent}), taking
 * from and giving to armour stands ({@code PlayerArmorStandManipulateEvent}), dropping items
 * ({@code PlayerDropItemEvent}) and the blocks that hurt ({@code EntityDamageByBlockEvent}).
 */
final class ProtectionEvents {
    private ProtectionEvents() {}

    /** Whether the server has the events of 2.10 (the item entity of a drop, the place actions). */
    static final boolean SUPPORTED =
            !Native.table(SoulEvents.NAME, SoulEvents.MAJOR, 10).equals(MemorySegment.NULL);

    static void kinds(Map<Class<? extends Event>, Integer> m) {
        for (Class<? extends Event> c : java.util.List.<Class<? extends Event>>of(
                HangingPlaceEvent.class,
                HangingBreakEvent.class,
                HangingBreakByEntityEvent.class,
                EntityBreakEvent.class,
                EntityBreakByEntityEvent.class,
                EntityPlaceEvent.class,
                PlayerArmorStandManipulateEvent.class,
                PlayerBucketEntityEvent.class,
                PlayerOpenSignEvent.class,
                org.bukkit.event.player.PlayerSignOpenEvent.class,
                LingeringPotionSplashEvent.class)) {
            m.put(c, SoulEvents.EVENT_GAMEPLAY_ACTION);
        }
        m.put(PlayerDropItemEvent.class, SoulEvents.EVENT_PLAYER_DROP_ITEM);
    }

    static Events.State create(int kind, MemorySegment h) {
        return kind == SoulEvents.EVENT_PLAYER_DROP_ITEM ? drop(h.reinterpret(SoulEvents.PlayerItemEvent.SIZE)) : null;
    }

    /** The actions of 2.10; null for others. */
    static Events.State action(int action, ActionEvents.A a) {
        return switch (action) {
            case SoulEvents.GAMEPLAY_ACTION_HANGING_PLACE -> {
                if (!Events.listens(HangingPlaceEvent.class) || !(a.entity() instanceof Hanging hanging)) {
                    yield null;
                }
                // Paper's block is the one the hanging entity takes (beside the clicked block)
                org.bukkit.block.BlockFace face = face(a.cause());
                Block at = a.block() == null ? null : a.block().getRelative(face);
                var fire = EventStates.Fire.of(
                        a.e(),
                        new HangingPlaceEvent(
                                hanging,
                                a.other() instanceof Player p ? p : null,
                                at,
                                face,
                                hand(a.value()),
                                a.item()));
                // a leash knot is in the world already
                yield face == org.bukkit.block.BlockFace.SELF
                        ? fire
                        : ((VEntity) hanging).unaddedIn(fire, fire::cancelled, false);
            }
            case SoulEvents.GAMEPLAY_ACTION_HANGING_BREAK -> hangingBreak(a);
            case SoulEvents.GAMEPLAY_ACTION_ENTITY_PLACE -> {
                if (!Events.listens(EntityPlaceEvent.class)) {
                    yield null;
                }
                var fire = EventStates.Fire.of(
                        a.e(),
                        new EntityPlaceEvent(
                                a.entity(),
                                a.other() instanceof Player p ? p : null,
                                a.block(),
                                face(a.cause()),
                                hand(a.value())));
                yield ((VEntity) a.entity()).unaddedIn(fire, fire::cancelled, false);
            }
            case SoulEvents.GAMEPLAY_ACTION_ARMOR_STAND_MANIPULATE -> {
                if (!Events.listens(PlayerArmorStandManipulateEvent.class)
                        || !(a.entity() instanceof Player p)
                        || !(a.other() instanceof ArmorStand stand)) {
                    yield null;
                }
                yield EventStates.Fire.of(
                        a.e(),
                        new PlayerArmorStandManipulateEvent(
                                p, stand, a.item(), a.otherItem(), slot(a.cause()), hand(a.value())));
            }
            case SoulEvents.GAMEPLAY_ACTION_BUCKET_ENTITY -> {
                if (!Events.listens(PlayerBucketEntityEvent.class)
                        || !(a.entity() instanceof Player p)
                        || a.other() == null) {
                    yield null;
                }
                yield EventStates.Fire.of(
                        a.e(), new PlayerBucketEntityEvent(p, a.other(), a.item(), a.otherItem(), hand(a.value())));
            }
            case SoulEvents.GAMEPLAY_ACTION_OPEN_SIGN -> {
                // Paper's event, then Bukkit's deprecated one, as Paper fires both.
                boolean legacy = Events.listens(org.bukkit.event.player.PlayerSignOpenEvent.class);
                if (!Events.listens(PlayerOpenSignEvent.class) && !legacy
                        || !(a.entity() instanceof Player p)
                        || !(a.block().getState() instanceof Sign sign)) {
                    yield null;
                }
                Side side = a.value() == 1 ? Side.FRONT : Side.BACK;
                boolean placed = a.cause() == 1;
                List<Event> events = new ArrayList<>();
                events.add(new PlayerOpenSignEvent(
                        p, sign, side, placed ? PlayerOpenSignEvent.Cause.PLACE : PlayerOpenSignEvent.Cause.INTERACT));
                if (legacy) {
                    @SuppressWarnings("deprecation")
                    var old = new org.bukkit.event.player.PlayerSignOpenEvent(
                            p,
                            sign,
                            side,
                            placed
                                    ? org.bukkit.event.player.PlayerSignOpenEvent.Cause.PLACE
                                    : org.bukkit.event.player.PlayerSignOpenEvent.Cause.INTERACT);
                    events.add(old);
                }
                yield new EventStates.Fire(a.e(), events, null).chain();
            }
            case SoulEvents.GAMEPLAY_ACTION_LINGERING_SPLASH -> {
                if (!Events.listens(LingeringPotionSplashEvent.class)
                        || !(a.entity() instanceof ThrownPotion potion)
                        || !(a.other() instanceof AreaEffectCloud cloud)) {
                    yield null;
                }
                Entity hit = EntityEvents.entity(a.e(), SoulEvents.ActionEvent.holder);
                boolean block = (a.flags() & 1) != 0;
                var event = new LingeringPotionSplashEvent(
                        potion, hit, block ? a.block() : null, block ? face(a.cause()) : null, cloud);
                // Flag 2 keeps the cloud of a potion without effects.
                yield EventStates.Fire.of(
                        a.e(),
                        event,
                        () -> a.e().set(
                                        java.lang.foreign.ValueLayout.JAVA_INT,
                                        SoulEvents.ActionEvent.flags,
                                        (block ? 1 : 0) | (event.allowsEmptyCreation() ? 2 : 0)));
            }
            default -> PaperEvents.action(action, a);
        };
    }

    /**
     * Bukkit's event of a hanging entity, then Paper's of any block-attached one, which starts with
     * the first one's answer and decides; a cushion has only Paper's.
     */
    private static Events.State hangingBreak(ActionEvents.A a) {
        Hanging hanging = a.entity() instanceof Hanging h && Events.listens(HangingBreakEvent.class) ? h : null;
        boolean paper = Events.listens(EntityBreakEvent.class);
        if (hanging == null && !paper) {
            return null;
        }
        boolean named = NativeProps.hasEvents75();
        int why = a.cause();
        if (a.entity() instanceof Cushion && why == SoulEvents.HANGING_CAUSE_DEFAULT && a.other() != null) {
            return null; // struck by lightning, which Paper does not ask about
        }
        // Since events 1.75 the server names what hit it itself, as Paper does, beside who is behind it.
        Entity remover = named ? EntityEvents.entity(a.e(), SoulEvents.ActionEvent.holder) : a.other();
        if (named && (why == SoulEvents.HANGING_CAUSE_ENTITY || why == SoulEvents.HANGING_CAUSE_DEFAULT)) {
            why = remover != null ? SoulEvents.HANGING_CAUSE_ENTITY : SoulEvents.HANGING_CAUSE_DEFAULT;
        }
        EntityBreakEvent.RemoveCause cause = switch (why) {
            case SoulEvents.HANGING_CAUSE_ENTITY -> EntityBreakEvent.RemoveCause.ENTITY;
            case SoulEvents.HANGING_CAUSE_EXPLOSION -> EntityBreakEvent.RemoveCause.EXPLOSION;
            case SoulEvents.HANGING_CAUSE_OBSTRUCTION -> EntityBreakEvent.RemoveCause.OBSTRUCTION;
            case SoulEvents.HANGING_CAUSE_PHYSICS -> EntityBreakEvent.RemoveCause.PHYSICS;
            default -> EntityBreakEvent.RemoveCause.DEFAULT;
        };
        HangingBreakEvent.RemoveCause legacy = HangingBreakEvent.RemoveCause.valueOf(cause.name());
        DamageSource source = remover == null ? null : brokenBy(remover, a.other(), cause);
        List<Event> events = new ArrayList<>();
        if (hanging != null) {
            events.add(
                    remover == null
                            ? new HangingBreakEvent(hanging, legacy)
                            : new HangingBreakByEntityEvent(hanging, remover, source, legacy));
        }
        if (paper) {
            events.add(
                    remover == null
                            ? new EntityBreakEvent(a.entity(), cause)
                            : new EntityBreakByEntityEvent(a.entity(), remover, source, cause));
        }
        return new EventStates.Fire(a.e(), events, null).inTurn().lastDecides();
    }

    /** The damage of {@code direct}, with {@code causer} behind it (null: itself). */
    private static DamageSource brokenBy(Entity direct, Entity causer, EntityBreakEvent.RemoveCause cause) {
        DamageType type = cause == EntityBreakEvent.RemoveCause.EXPLOSION
                ? causer instanceof Player ? DamageType.PLAYER_EXPLOSION : DamageType.EXPLOSION
                : direct instanceof Player
                        ? DamageType.PLAYER_ATTACK
                        : direct instanceof Trident
                                ? DamageType.TRIDENT
                                : direct instanceof AbstractArrow
                                        ? DamageType.ARROW
                                        : direct instanceof Projectile ? DamageType.THROWN : DamageType.MOB_ATTACK;
        return DamageSource.builder(type)
                .withCausingEntity(causer != null ? causer : direct)
                .withDirectEntity(direct)
                .build();
    }

    /** {@code PlayerDropItemEvent} with the item entity the server made (not yet in the world). */
    private static Events.State drop(MemorySegment e) {
        VPlayer p = Layer.server.players.get(Events.uuid(e, SoulEvents.PlayerItemEvent.player));
        if (!SUPPORTED || p == null || !Events.listens(PlayerDropItemEvent.class)) {
            return null;
        }
        Entity drop = WorldEvents.entity(
                (VWorld) p.getWorld(), Events.uuid(e, SoulEvents.PlayerItemEvent.entity), "minecraft:item");
        if (!(drop instanceof Item item)) return null;
        var event = new PlayerDropItemEvent(p, item);
        return ((VEntity) item).unaddedIn(EventStates.Fire.of(e, event), event::isCancelled, false);
    }

    /**
     * Bukkit's {@code EntityDamageByBlockEvent} of damage a block deals (cactus, berry bush,
     * magma, lava, fire, campfire, dripstone, conduit): the block the server names; null for other
     * damage. As on Paper its state is only given for a bed or respawn anchor that exploded, which
     * is gone. The void is Paper's block damage without a block. For a server that names no blocks
     * it is the block of that kind the victim touches. {@code m} are the modifiers of a living
     * victim, null for another.
     */
    @SuppressWarnings("removal")
    static EntityDamageEvent byBlock(
            MemorySegment e,
            VWorld w,
            Entity victim,
            String typeKey,
            EntityDamageEvent.DamageCause cause,
            DamageSource source,
            double amount,
            DamageModifiers.Modifiers m) {
        if (typeKey.equals("minecraft:out_of_world")) {
            return blockDamage(null, null, victim, cause, source, amount, m);
        }
        if (e.get(JAVA_INT, SoulCore.EventHeader.size) >= SoulEvents.EntityDamageEvent.SIZE) {
            if (e.get(JAVA_INT, SoulEvents.EntityDamageEvent.has_source) == 0) return null;
            int[] p = WorldEvents.pos(e, SoulEvents.EntityDamageEvent.source);
            if (typeKey.equals("minecraft:bad_respawn_point")) {
                int was = e.get(JAVA_INT, SoulEvents.EntityDamageEvent.source_state);
                BlockState gone = was < 0 ? null : VBlockState.create(w, p[0], p[1], p[2], was);
                return blockDamage(null, gone, victim, cause, source, amount, m);
            }
            Block block = WorldEvents.block(w, p);
            return blockDamage(block, null, victim, touch(typeKey, cause), source, amount, m);
        }
        java.util.Set<Material> blocks = switch (typeKey) {
            case "minecraft:cactus" -> java.util.Set.of(Material.CACTUS);
            case "minecraft:sweet_berry_bush" -> java.util.Set.of(Material.SWEET_BERRY_BUSH);
            case "minecraft:hot_floor" -> java.util.Set.of(Material.MAGMA_BLOCK);
            case "minecraft:lava" -> java.util.Set.of(Material.LAVA);
            case "minecraft:in_fire" -> java.util.Set.of(Material.FIRE, Material.SOUL_FIRE);
            case "minecraft:campfire" -> java.util.Set.of(Material.CAMPFIRE, Material.SOUL_CAMPFIRE);
            case "minecraft:stalagmite" -> java.util.Set.of(Material.POINTED_DRIPSTONE);
            default -> null;
        };
        if (blocks == null) {
            return null;
        }
        Block block = touched(victim, blocks);
        return block == null ? null : blockDamage(block, null, victim, touch(typeKey, cause), source, amount, m);
    }

    /** The cause of a hurting block's damage: on Paper a campfire and a magma block that hurt are a contact. */
    private static EntityDamageEvent.DamageCause touch(String typeKey, EntityDamageEvent.DamageCause cause) {
        return typeKey.equals("minecraft:campfire") || typeKey.equals("minecraft:hot_floor")
                ? EntityDamageEvent.DamageCause.CONTACT
                : cause;
    }

    @SuppressWarnings("removal")
    private static EntityDamageEvent blockDamage(
            Block block,
            BlockState state,
            Entity victim,
            EntityDamageEvent.DamageCause cause,
            DamageSource source,
            double amount,
            DamageModifiers.Modifiers m) {
        return m == null
                ? new EntityDamageByBlockEvent(block, state, victim, cause, source, amount)
                : new EntityDamageByBlockEvent(block, state, victim, cause, source, m.values(), m.functions());
    }

    /** A block of one of `kinds` the entity's box touches (with the block under its feet). */
    private static Block touched(Entity victim, java.util.Set<Material> kinds) {
        BoundingBox box = victim.getBoundingBox().expand(1.0e-3);
        org.bukkit.World w = victim.getWorld();
        int x0 = (int) Math.floor(box.getMinX());
        int y0 = (int) Math.floor(box.getMinY() - 0.5);
        int z0 = (int) Math.floor(box.getMinZ());
        int x1 = (int) Math.floor(box.getMaxX());
        int y1 = (int) Math.floor(box.getMaxY());
        int z1 = (int) Math.floor(box.getMaxZ());
        for (int y = y0; y <= y1; y++) {
            for (int x = x0; x <= x1; x++) {
                for (int z = z0; z <= z1; z++) {
                    Block b = w.getBlockAt(x, y, z);
                    if (kinds.contains(b.getType())) {
                        return b;
                    }
                }
            }
        }
        return null;
    }

    /** A face as the events number it ({@code Direction} index; 6 and above: {@code SELF}). */
    private static BlockFace face(int index) {
        return WorldEvents.face(index);
    }

    private static EquipmentSlot hand(int hand) {
        return hand == 1 ? EquipmentSlot.OFF_HAND : EquipmentSlot.HAND;
    }

    /** An equipment slot as {@code players::equipment_slot} numbers it. */
    private static EquipmentSlot slot(int slot) {
        return switch (slot) {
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
}

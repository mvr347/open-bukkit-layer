// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.JAVA_INT;
import static org.openbukkit.Events.uuid;

import io.papermc.paper.event.entity.EntityFertilizeEggEvent;
import java.lang.foreign.MemorySegment;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import org.bukkit.DyeColor;
import org.bukkit.Location;
import org.bukkit.PortalType;
import org.bukkit.block.Block;
import org.bukkit.entity.AnimalTamer;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Item;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.entity.Sheep;
import org.bukkit.entity.Vehicle;
import org.bukkit.event.Event;
import org.bukkit.event.entity.EntityBreedEvent;
import org.bukkit.event.entity.EntityDismountEvent;
import org.bukkit.event.entity.EntityDropItemEvent;
import org.bukkit.event.entity.EntityMountEvent;
import org.bukkit.event.entity.EntityPickupItemEvent;
import org.bukkit.event.entity.EntityPortalEvent;
import org.bukkit.event.entity.EntityResurrectEvent;
import org.bukkit.event.entity.EntityTameEvent;
import org.bukkit.event.entity.EntityTransformEvent;
import org.bukkit.event.entity.ProjectileHitEvent;
import org.bukkit.event.entity.ProjectileLaunchEvent;
import org.bukkit.event.entity.SheepDyeWoolEvent;
import org.bukkit.event.player.PlayerPortalEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.event.vehicle.VehicleEnterEvent;
import org.bukkit.event.vehicle.VehicleExitEvent;
import org.bukkit.inventory.ItemStack;
import org.openbukkit.abi.SoulCore;
import org.openbukkit.abi.SoulEvents;

/**
 * Native entity events → Bukkit events: picking up items, taming, breeding, portals,
 * transformations, death protection, dyeing sheep, items an entity drops on its own, projectiles
 * launched and hitting, mounting and leaving vehicles.
 */
final class EntityEvents {
    private EntityEvents() {}

    static void kinds(Map<Class<? extends Event>, Integer> m) {
        m.put(EntityPickupItemEvent.class, SoulEvents.EVENT_ENTITY_PICKUP_ITEM);
        m.put(org.bukkit.event.player.PlayerAttemptPickupItemEvent.class, SoulEvents.EVENT_ENTITY_PICKUP_ITEM);
        m.put(legacyPickupClass(), SoulEvents.EVENT_ENTITY_PICKUP_ITEM);
        m.put(EntityTameEvent.class, SoulEvents.EVENT_ENTITY_TAME);
        m.put(EntityBreedEvent.class, SoulEvents.EVENT_ENTITY_BREED);
        m.put(EntityFertilizeEggEvent.class, SoulEvents.EVENT_ENTITY_BREED);
        m.put(EntityPortalEvent.class, SoulEvents.EVENT_ENTITY_PORTAL);
        m.put(PlayerPortalEvent.class, SoulEvents.EVENT_ENTITY_PORTAL);
        m.put(EntityTransformEvent.class, SoulEvents.EVENT_ENTITY_TRANSFORM);
        m.put(EntityResurrectEvent.class, SoulEvents.EVENT_ENTITY_RESURRECT);
        m.put(SheepDyeWoolEvent.class, SoulEvents.EVENT_SHEEP_DYE_WOOL);
        m.put(EntityDropItemEvent.class, SoulEvents.EVENT_ENTITY_DROP_ITEM);
        m.put(ProjectileLaunchEvent.class, SoulEvents.EVENT_PROJECTILE_LAUNCH);
        m.put(ProjectileHitEvent.class, SoulEvents.EVENT_PROJECTILE_HIT);
        m.put(collideClass(), SoulEvents.EVENT_PROJECTILE_HIT);
        m.put(VehicleEnterEvent.class, SoulEvents.EVENT_VEHICLE_ENTER);
        m.put(EntityMountEvent.class, SoulEvents.EVENT_VEHICLE_ENTER);
        m.put(VehicleExitEvent.class, SoulEvents.EVENT_VEHICLE_EXIT);
        m.put(EntityDismountEvent.class, SoulEvents.EVENT_VEHICLE_EXIT);
    }

    /** An entity of the event's world (the context's), a player wherever it is; null for none. */
    static Entity entity(MemorySegment e, long offset) {
        UUID id = uuid(e, offset);
        if (id.equals(WorldEvents.NIL)) {
            return null;
        }
        VPlayer p = Layer.server.players.get(id);
        if (p != null) {
            return p;
        }
        VWorld w = WorldEvents.contextWorld();
        return w == null ? null : WorldEvents.entity(w, id, null);
    }

    /**
     * The entity of a UUID field, its type from a key field: also one the world cannot be asked
     * about at the moment (an item while the server moves it).
     */
    static Entity entity(MemorySegment e, long offset, long kindOffset) {
        UUID id = uuid(e, offset);
        if (id.equals(WorldEvents.NIL)) {
            return null;
        }
        VPlayer p = Layer.server.players.get(id);
        if (p != null) {
            return p;
        }
        VWorld w = WorldEvents.contextWorld();
        return w == null ? null : WorldEvents.entity(w, id, Api.keyName(e.get(JAVA_INT, kindOffset)));
    }

    static Events.State create(int kind, MemorySegment h) {
        return switch (kind) {
            case SoulEvents.EVENT_ENTITY_PICKUP_ITEM -> pickup(h.reinterpret(SoulEvents.PickupEvent.SIZE));
            case SoulEvents.EVENT_PLAYER_PICKUP_ATTEMPT ->
                pickupAttempt(h.reinterpret(SoulEvents.PickupAttemptEvent.SIZE));
            case SoulEvents.EVENT_ENTITY_TAME -> tame(h.reinterpret(SoulEvents.TameEvent.SIZE));
            case SoulEvents.EVENT_ENTITY_BREED -> breed(h.reinterpret(SoulEvents.BreedEvent.SIZE));
            case SoulEvents.EVENT_ENTITY_PORTAL -> portal(h.reinterpret(SoulEvents.PortalEvent.SIZE));
            case SoulEvents.EVENT_ENTITY_TRANSFORM -> transform(h.reinterpret(SoulEvents.TransformEvent.SIZE));
            case SoulEvents.EVENT_ENTITY_RESURRECT -> resurrect(h.reinterpret(SoulEvents.EntityEvent.SIZE));
            case SoulEvents.EVENT_SHEEP_DYE_WOOL -> dye(h.reinterpret(SoulEvents.SheepDyeEvent.SIZE));
            case SoulEvents.EVENT_ENTITY_DROP_ITEM -> dropItem(h.reinterpret(SoulEvents.EntityDropItemEvent.SIZE));
            case SoulEvents.EVENT_PROJECTILE_LAUNCH -> launch(h.reinterpret(SoulEvents.ProjectileLaunchEvent.SIZE));
            case SoulEvents.EVENT_PROJECTILE_HIT -> hit(h.reinterpret(SoulEvents.ProjectileHitEvent.SIZE));
            case SoulEvents.EVENT_VEHICLE_ENTER, SoulEvents.EVENT_VEHICLE_EXIT ->
                vehicle(kind, h.reinterpret(SoulEvents.VehicleEvent.SIZE));
            default -> null;
        };
    }

    /** Whether a plugin ever stopped a player from picking up items ({@code setCanPickupItems(false)}). */
    static volatile boolean pickupsBlocked;

    /** A player may not pick up items any more: the pickup event is needed without a listener too. */
    static void blockPickups() {
        pickupsBlocked = true;
        Events.need(SoulEvents.EVENT_ENTITY_PICKUP_ITEM);
    }

    /** How often a plugin set the pickup delay of an item: the pickup events only read it after a change. */
    static final AtomicInteger PICKUP_DELAYS = new AtomicInteger();

    private static Events.State pickup(MemorySegment e) {
        if (!pickupHeard()) {
            return null;
        }
        int count = e.get(JAVA_INT, SoulEvents.PickupEvent.count);
        int amount = WorldEvents.stack(e, SoulEvents.PickupEvent.item).getAmount();
        boolean animated = e.get(JAVA_INT, SoulCore.EventHeader.size) >= SoulEvents.PickupEvent.SIZE;
        return pickup(
                e,
                entity(e, SoulEvents.PickupEvent.entity),
                uuid(e, SoulEvents.PickupEvent.item_entity),
                true,
                amount,
                Math.max(0, amount - count),
                animated ? SoulEvents.PickupEvent.animation : -1);
    }

    /**
     * An item the player touches and cannot take, every tick: Paper calls the attempt alone when
     * nothing of it fits, all three events when it belongs to somebody else.
     */
    private static Events.State pickupAttempt(MemorySegment e) {
        int fits = e.get(JAVA_INT, SoulEvents.PickupAttemptEvent.fits);
        if (fits == 0 ? !Events.listens(org.bukkit.event.player.PlayerAttemptPickupItemEvent.class) : !pickupHeard()) {
            return null;
        }
        int amount = e.get(JAVA_INT, SoulEvents.PickupAttemptEvent.amount);
        return pickup(
                e,
                entity(e, SoulEvents.PickupAttemptEvent.player),
                uuid(e, SoulEvents.PickupAttemptEvent.item_entity),
                fits > 0,
                amount,
                Math.max(0, amount - fits),
                SoulEvents.PickupAttemptEvent.animation);
    }

    /** Whether anybody hears of a pickup, or a player may not pick up items. */
    @SuppressWarnings("deprecation")
    private static boolean pickupHeard() {
        return pickupsBlocked
                || EventStates.listens(
                        EntityPickupItemEvent.class,
                        org.bukkit.event.player.PlayerAttemptPickupItemEvent.class,
                        org.bukkit.event.player.PlayerPickupItemEvent.class);
    }

    /**
     * The pickup events of {@code picker} in Paper's order.
     *
     * @param fits whether some of the item fits: else only the attempt is called
     * @param total how many items the entity holds, {@code remaining} of which do not fit
     * @param animation where the record holds the animation, negative if it has none
     */
    private static Events.State pickup(
            MemorySegment e, Entity picker, UUID itemId, boolean fits, int total, int remaining, long animation) {
        boolean attempt = Events.listens(org.bukkit.event.player.PlayerAttemptPickupItemEvent.class);
        @SuppressWarnings("deprecation")
        boolean legacy = Events.listens(org.bukkit.event.player.PlayerPickupItemEvent.class);
        if (!(picker instanceof LivingEntity who)) {
            return null;
        }
        boolean blocked = pickupsBlocked && who instanceof Player p && !p.getCanPickupItems();
        // the picker's world: a player's tick names no world of its own
        VWorld w = WorldEvents.contextWorld();
        if (w == null && who.getWorld() instanceof VWorld own) {
            w = own;
        }
        Entity picked = WorldEvents.entity(w, itemId, "minecraft:item");
        if (!(picked instanceof Item item)) {
            return null;
        }
        // Paper: a player's attempt first, then the old player event and the entity event.
        List<Event> events = new ArrayList<>();
        if (who instanceof Player p) {
            if (attempt) {
                events.add(new org.bukkit.event.player.PlayerAttemptPickupItemEvent(p, item, remaining));
            }
            // A listener of one may forbid or allow the next, which nobody else has to hear.
            if (fits && (attempt || legacy || blocked)) {
                events.add(legacyPickup(p, item, remaining));
            }
        }
        if (fits && (Events.listens(EntityPickupItemEvent.class) || !events.isEmpty())) {
            events.add(new EntityPickupItemEvent(who, item, remaining));
        }
        if (events.isEmpty()) {
            return null;
        }
        // Paper calls each of them in turn, the next only while the one before went through. All but
        // the attempt start cancelled for a player that may not pick up items when they are called.
        // A delay the attempt sets ends the pickup, one the others set does nothing.
        int delays = PICKUP_DELAYS.get();
        ItemMirror.Pickup shown = who instanceof Player ? new ItemMirror.Pickup(item, total) : null;
        BooleanSupplier delayed = () -> PICKUP_DELAYS.get() != delays && item.isValid() && item.getPickupDelay() > 0;
        return new EventStates.Fire(e, events, null)
                .chain()
                .inTurn()
                .beginning(event -> {
                    if (event instanceof org.bukkit.event.player.PlayerAttemptPickupItemEvent) {
                        shown.attempt();
                    } else if (shown != null) {
                        shown.fix();
                    }
                    if (pickupsBlocked
                            && who instanceof Player p
                            && !p.getCanPickupItems()
                            && !(event instanceof org.bukkit.event.player.PlayerAttemptPickupItemEvent)) {
                        ((org.bukkit.event.Cancellable) event).setCancelled(true);
                    }
                })
                .stopping(event ->
                        event instanceof org.bukkit.event.player.PlayerAttemptPickupItemEvent && delayed.getAsBoolean())
                .then(() -> {
                    if (shown != null) shown.end();
                    animate(e, events, animation);
                    if (fits && e.get(JAVA_INT, SoulCore.EventHeader.cancelled) == 0 && delayed.getAsBoolean()) {
                        item.setPickupDelay(0);
                    }
                });
    }

    /**
     * {@code setFlyAtPlayer}: Paper asks the last player event it called whether the clients see the
     * item fly to the player, also when that event is cancelled; {@link EntityPickupItemEvent}
     * cancelled shows nothing. The record is written only where that differs from the server's way.
     */
    @SuppressWarnings("deprecation")
    private static void animate(MemorySegment e, List<Event> events, long animation) {
        if (animation < 0) {
            return;
        }
        boolean fly = true;
        boolean stopped = false;
        for (Event event : events) {
            if (event instanceof org.bukkit.event.player.PlayerAttemptPickupItemEvent attempt) {
                fly = attempt.getFlyAtPlayer();
                stopped = attempt.isCancelled();
            } else if (event instanceof org.bukkit.event.player.PlayerPickupItemEvent pickup) {
                fly = pickup.getFlyAtPlayer();
                stopped = pickup.isCancelled();
            }
            if (stopped) {
                break;
            }
        }
        if (stopped ? fly : !fly) {
            e.set(JAVA_INT, animation, fly ? SoulEvents.PICKUP_ANIMATION_ALWAYS : SoulEvents.PICKUP_ANIMATION_NEVER);
        }
    }

    @SuppressWarnings("deprecation")
    private static Class<? extends Event> legacyPickupClass() {
        return org.bukkit.event.player.PlayerPickupItemEvent.class;
    }

    @SuppressWarnings("deprecation")
    private static Event legacyPickup(Player p, Item item, int remaining) {
        return new org.bukkit.event.player.PlayerPickupItemEvent(p, item, remaining);
    }

    private static Events.State tame(MemorySegment e) {
        if (!Events.listens(EntityTameEvent.class)
                || !(entity(e, SoulEvents.TameEvent.entity) instanceof LivingEntity animal)
                || !(entity(e, SoulEvents.TameEvent.owner) instanceof AnimalTamer owner)) {
            return null;
        }
        return EventStates.Fire.of(e, new EntityTameEvent(animal, owner));
    }

    private static Events.State breed(MemorySegment e) {
        if (uuid(e, SoulEvents.BreedEvent.child).equals(WorldEvents.NIL)) {
            return fertilize(e);
        }
        if (!Events.listens(EntityBreedEvent.class)
                || !(entity(e, SoulEvents.BreedEvent.child) instanceof LivingEntity child)
                || !(entity(e, SoulEvents.BreedEvent.mother) instanceof LivingEntity mother)
                || !(entity(e, SoulEvents.BreedEvent.father) instanceof LivingEntity father)) {
            return null;
        }
        LivingEntity breeder = entity(e, SoulEvents.BreedEvent.breeder) instanceof LivingEntity l ? l : null;
        // The food the breeder used is gone by now: Paper reports the item in hand, which the
        // record does not carry.
        EntityBreedEvent event = new EntityBreedEvent(
                child, mother, father, breeder, null, e.get(JAVA_INT, SoulEvents.BreedEvent.experience));
        return EventStates.Fire.of(
                        e, event, () -> e.set(JAVA_INT, SoulEvents.BreedEvent.experience, event.getExperience()))
                .follows(JAVA_INT, SoulEvents.BreedEvent.experience, v -> event.setExperience((int) v));
    }

    /** Turtles, frogs and sniffers get an egg instead of a child: Paper has an event of its own for them. */
    private static Events.State fertilize(MemorySegment e) {
        if (!Events.listens(EntityFertilizeEggEvent.class)
                || !(entity(e, SoulEvents.BreedEvent.mother) instanceof LivingEntity mother)
                || !(entity(e, SoulEvents.BreedEvent.father) instanceof LivingEntity father)) {
            return null;
        }
        Player breeder = entity(e, SoulEvents.BreedEvent.breeder) instanceof Player p ? p : null;
        var event = new EntityFertilizeEggEvent(
                mother, father, breeder, null, e.get(JAVA_INT, SoulEvents.BreedEvent.experience));
        return EventStates.Fire.of(
                        e, event, () -> e.set(JAVA_INT, SoulEvents.BreedEvent.experience, event.getExperience()))
                .follows(JAVA_INT, SoulEvents.BreedEvent.experience, v -> event.setExperience((int) v));
    }

    static Events.State portal(MemorySegment e) {
        Entity who = entity(e, SoulEvents.PortalEvent.entity);
        if (who == null) {
            return null;
        }
        Location from = Events.location(e, SoulEvents.PortalEvent.from);
        Location to = Events.location(e, SoulEvents.PortalEvent.to);
        int portal = e.get(JAVA_INT, SoulEvents.PortalEvent.portal);
        if (portal == SoulEvents.PORTAL_KIND_END_GATEWAY) {
            return null; // as Paper: a gateway only teleports
        }
        if (who instanceof Player p) {
            // as Paper: a player leaves the End by a respawn, which has PlayerRespawnEvent
            if (!Events.listens(PlayerPortalEvent.class)
                    || portal == SoulEvents.PORTAL_KIND_END && RespawnEvents.isEnd(from)) {
                return null;
            }
            return playerPortal(e, p, portal, from, to);
        }
        return Events.listens(EntityPortalEvent.class) ? entityPortal(e, who, portal, from, to) : null;
    }

    /** {@code CraftEventFactory.callPlayerPortalEvent}. */
    static Events.State playerPortal(MemorySegment e, Player player, int portal, Location from, Location to) {
        PlayerTeleportEvent.TeleportCause cause = portal == SoulEvents.PORTAL_KIND_END
                ? PlayerTeleportEvent.TeleportCause.END_PORTAL
                : PlayerTeleportEvent.TeleportCause.NETHER_PORTAL;
        var event = new PlayerPortalEvent(
                player,
                from,
                to,
                cause,
                e.get(JAVA_INT, SoulEvents.PortalEvent.search_radius),
                e.get(JAVA_INT, SoulEvents.PortalEvent.may_create) != 0,
                e.get(JAVA_INT, SoulEvents.PortalEvent.creation_radius));
        return EventStates.Fire.of(e, event, () -> {
                    writeDestination(e, event.getTo());
                    writeExit(e, event.getSearchRadius(), event.getCanCreatePortal(), event.getCreationRadius());
                })
                .stopping(ev -> nowhere(event.getTo()))
                .follows(JAVA_INT, SoulEvents.PortalEvent.search_radius, v -> event.setSearchRadius((int) v))
                .followsFlag(SoulEvents.PortalEvent.may_create, event::setCanCreatePortal)
                .follows(JAVA_INT, SoulEvents.PortalEvent.creation_radius, v -> event.setCreationRadius((int) v));
    }

    /** {@code CraftEventFactory.callEntityPortalEvent}. */
    static Events.State entityPortal(MemorySegment e, Entity entity, int portal, Location from, Location to) {
        PortalType type = portal == SoulEvents.PORTAL_KIND_END ? PortalType.ENDER : PortalType.NETHER;
        var event = new EntityPortalEvent(
                entity,
                from,
                to,
                e.get(JAVA_INT, SoulEvents.PortalEvent.search_radius),
                e.get(JAVA_INT, SoulEvents.PortalEvent.may_create) != 0,
                e.get(JAVA_INT, SoulEvents.PortalEvent.creation_radius),
                type);
        return EventStates.Fire.of(e, event, () -> {
                    writeDestination(e, event.getTo());
                    writeExit(e, event.getSearchRadius(), event.getCanCreatePortal(), event.getCreationRadius());
                })
                .stopping(ev -> nowhere(event.getTo()))
                .follows(JAVA_INT, SoulEvents.PortalEvent.search_radius, v -> event.setSearchRadius((int) v))
                .followsFlag(SoulEvents.PortalEvent.may_create, event::setCanCreatePortal)
                .follows(JAVA_INT, SoulEvents.PortalEvent.creation_radius, v -> event.setCreationRadius((int) v));
    }

    /** As Paper: without a destination or its world the traveller stays. */
    private static boolean nowhere(Location to) {
        return to == null || to.getWorld() == null;
    }

    private static void writeDestination(MemorySegment e, Location to) {
        if (!nowhere(to)) {
            Events.writeLocation(e, SoulEvents.PortalEvent.to, to);
        }
    }

    private static void writeExit(MemorySegment e, int search, boolean create, int creation) {
        e.set(JAVA_INT, SoulEvents.PortalEvent.search_radius, search);
        e.set(JAVA_INT, SoulEvents.PortalEvent.may_create, create ? 1 : 0);
        e.set(JAVA_INT, SoulEvents.PortalEvent.creation_radius, creation);
    }

    private static Events.State transform(MemorySegment e) {
        Entity from = entity(e, SoulEvents.TransformEvent.entity);
        UUID toId = uuid(e, SoulEvents.TransformEvent.new_entity);
        if (from == null || toId.equals(WorldEvents.NIL) || !(from.getWorld() instanceof VWorld w)) {
            return null;
        }
        // Paper's converted mob is not in the world during the event: it answers where the old
        // one is until the server adds it. A server that makes it before the event (as Paper does)
        // answers its reads and keeps its writes; otherwise it answers a new mob's values.
        Entity to = VEntity.pending(
                w, toId, VEntity.typeOf(WorldEvents.key(e, SoulEvents.TransformEvent.new_kind)), from.getLocation());
        boolean fresh = !made(toId);
        // Paper's zap events come first for a lightning conversion.
        Event zap = e.get(JAVA_INT, SoulEvents.TransformEvent.reason) == SoulEvents.TRANSFORM_REASON_LIGHTNING
                ? ActionEventsMore.zap(from, bolt(e), to)
                : null;
        boolean pig = from instanceof org.bukkit.entity.Pig && to instanceof org.bukkit.entity.PigZombie;
        // Paper asks for a pig with its own event only.
        if (pig || !Events.listens(EntityTransformEvent.class)) {
            return zap == null ? null : ((VEntity) to).announcedBy(EventStates.Fire.of(e, zap), fresh);
        }
        EntityTransformEvent.TransformReason reason = switch (e.get(JAVA_INT, SoulEvents.TransformEvent.reason)) {
            case SoulEvents.TRANSFORM_REASON_CURED -> EntityTransformEvent.TransformReason.CURED;
            case SoulEvents.TRANSFORM_REASON_INFECTION -> EntityTransformEvent.TransformReason.INFECTION;
            case SoulEvents.TRANSFORM_REASON_DROWNED -> EntityTransformEvent.TransformReason.DROWNED;
            case SoulEvents.TRANSFORM_REASON_FROZEN -> EntityTransformEvent.TransformReason.FROZEN;
            case SoulEvents.TRANSFORM_REASON_LIGHTNING -> EntityTransformEvent.TransformReason.LIGHTNING;
            case SoulEvents.TRANSFORM_REASON_PIGLIN_ZOMBIFIED -> EntityTransformEvent.TransformReason.PIGLIN_ZOMBIFIED;
            case SoulEvents.TRANSFORM_REASON_SHEARED -> EntityTransformEvent.TransformReason.SHEARED;
            case SoulEvents.TRANSFORM_REASON_SPLIT -> EntityTransformEvent.TransformReason.SPLIT;
            case SoulEvents.TRANSFORM_REASON_METAMORPHOSIS -> EntityTransformEvent.TransformReason.METAMORPHOSIS;
            default -> EntityTransformEvent.TransformReason.UNKNOWN;
        };
        List<Entity> all = new ArrayList<>(List.of(to));
        EntityTransformEvent transform = new EntityTransformEvent(from, all, reason);
        return ((VEntity) to)
                .announcedBy(
                        zap == null
                                ? EventStates.Fire.of(e, transform)
                                : new EventStates.Fire(e, List.of(zap, transform), null),
                        fresh);
    }

    /** The bolt of a transformation by lightning; null from servers before events 1.75. */
    private static org.bukkit.entity.LightningStrike bolt(MemorySegment e) {
        return NativeProps.hasEvents75()
                        && entity(e, SoulEvents.TransformEvent.lightning) instanceof org.bukkit.entity.LightningStrike l
                ? l
                : null;
    }

    /** Whether the server has the entity with this id (made, maybe not added to its world yet). */
    private static boolean made(UUID id) {
        var s = org.openbukkit.jvm.Native.scratch();
        MemorySegment out = s.alloc(org.openbukkit.abi.SoulCore.Location.SIZE);
        return org.openbukkit.abi.SoulEntities.location(Ctx.current(), s.uuid(id), out)
                == org.openbukkit.abi.SoulCore.STATUS_OK;
    }

    private static Events.State resurrect(MemorySegment e) {
        if (!Events.listens(EntityResurrectEvent.class)
                || !(entity(e, SoulEvents.EntityEvent.entity) instanceof LivingEntity who)) {
            return null;
        }
        return EventStates.Fire.of(e, new EntityResurrectEvent(who, totemHand(who)));
    }

    /** The hand holding the death protection item, main hand first as Vanilla checks. */
    private static org.bukkit.inventory.EquipmentSlot totemHand(LivingEntity who) {
        var eq = who.getEquipment();
        if (eq == null) {
            return null;
        }
        ItemStack main = eq.getItemInMainHand();
        if (main.hasData(io.papermc.paper.datacomponent.DataComponentTypes.DEATH_PROTECTION)) {
            return org.bukkit.inventory.EquipmentSlot.HAND;
        }
        return eq.getItemInOffHand().hasData(io.papermc.paper.datacomponent.DataComponentTypes.DEATH_PROTECTION)
                ? org.bukkit.inventory.EquipmentSlot.OFF_HAND
                : null;
    }

    private static Events.State dye(MemorySegment e) {
        if (!Events.listens(SheepDyeWoolEvent.class)
                || !(entity(e, SoulEvents.SheepDyeEvent.entity) instanceof Sheep sheep)) {
            return null;
        }
        DyeColor color;
        try {
            color = DyeColor.valueOf(
                    Events.str(e, SoulEvents.SheepDyeEvent.color).toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            return null;
        }
        Player player = entity(e, SoulEvents.SheepDyeEvent.player) instanceof Player p ? p : null;
        return EventStates.Fire.of(e, new SheepDyeWoolEvent(sheep, color, player));
    }

    /** Whether the server names the item entity of a drop (events 1.32). */
    private static final boolean DROP_ENTITY = !org.openbukkit.jvm.Native.table(SoulEvents.NAME, SoulEvents.MAJOR, 32)
            .equals(MemorySegment.NULL);

    /**
     * An entity drops an item on its own (a chicken's egg, a sheep's wool, a piglin's barter, an
     * item frame's item): {@code EntityDropItemEvent} with the item entity the server made, not yet
     * in the world; cancelled, it goes again and nothing drops. The dropper may already be gone (a
     * broken item frame), so its type comes with it.
     */
    private static Events.State dropItem(MemorySegment e) {
        if (!DROP_ENTITY || !Events.listens(EntityDropItemEvent.class)) {
            return null;
        }
        Entity dropper = entity(e, SoulEvents.EntityDropItemEvent.entity, SoulEvents.EntityDropItemEvent.kind);
        VWorld w = WorldEvents.contextWorld();
        if (w == null && dropper != null && dropper.getWorld() instanceof VWorld own) {
            w = own;
        }
        if (dropper == null
                || w == null
                || !(WorldEvents.entity(w, uuid(e, SoulEvents.EntityDropItemEvent.drop), "minecraft:item")
                        instanceof Item item)) {
            return null;
        }
        var event = new EntityDropItemEvent(dropper, item);
        return ((VEntity) item).unaddedIn(EventStates.Fire.of(e, event), event::isCancelled, false);
    }

    private static Events.State launch(MemorySegment e) {
        boolean player = Events.listens(com.destroystokyo.paper.event.player.PlayerLaunchProjectileEvent.class);
        if (!Events.listens(ProjectileLaunchEvent.class) && !player) {
            return null;
        }
        Entity projectile = entity(e, SoulEvents.ProjectileLaunchEvent.projectile);
        if (projectile == null) {
            return null;
        }
        // Paper: the player's launch of the projectile it made, then its launch into the world.
        List<Event> events = new ArrayList<>();
        Event launch =
                player ? PaperEvents.launched(projectile, entity(e, SoulEvents.ProjectileLaunchEvent.shooter)) : null;
        if (launch != null) {
            events.add(launch);
        }
        if (Events.listens(ProjectileLaunchEvent.class)) {
            events.add(new ProjectileLaunchEvent(projectile));
        }
        if (events.isEmpty()) return null;
        var fire = new EventStates.Fire(e, events, null);
        return ((VEntity) projectile).unaddedIn(fire, fire::cancelled, true);
    }

    @SuppressWarnings("deprecation")
    private static Class<? extends Event> collideClass() {
        return com.destroystokyo.paper.event.entity.ProjectileCollideEvent.class;
    }

    @SuppressWarnings("deprecation")
    private static Events.State hit(MemorySegment e) {
        boolean collide = Events.listens(collideClass());
        if (!Events.listens(ProjectileHitEvent.class) && !collide
                || !(entity(e, SoulEvents.ProjectileHitEvent.projectile) instanceof Projectile projectile)) {
            return null;
        }
        Entity target = entity(e, SoulEvents.ProjectileHitEvent.entity);
        Block block = null;
        org.bukkit.block.BlockFace face = null;
        if (target == null && projectile.getWorld() instanceof VWorld w) {
            block = WorldEvents.block(w, WorldEvents.pos(e, SoulEvents.ProjectileHitEvent.pos));
            face = WorldEvents.face(e.get(JAVA_INT, SoulEvents.ProjectileHitEvent.face));
        }
        ProjectileHitEvent hit = new ProjectileHitEvent(projectile, target, block, face);
        if (target == null) {
            return EventStates.Fire.of(e, hit);
        }
        // Paper (callProjectileHitEvent): an entity hit first fires ProjectileCollideEvent, cancelled
        // without a call for a player's projectile at a player the shooter cannot see; the hit event
        // starts with its state and decides.
        if (projectile.getShooter() instanceof Player shooter
                && target instanceof Player seen
                && !shooter.canSee(seen)) {
            EventStates.Fire fire = EventStates.Fire.of(e, hit);
            hit.setCancelled(true);
            return fire;
        }
        if (!collide) {
            return EventStates.Fire.of(e, hit);
        }
        var event = new com.destroystokyo.paper.event.entity.ProjectileCollideEvent(projectile, target);
        return new EventStates.Fire(e, List.of(event, hit), null).inTurn().lastDecides();
    }

    /** Rider and vehicle of the mounts whose events fired when a plugin seated the rider ({@link #mounted}). */
    private record Mount(java.util.UUID rider, java.util.UUID vehicle) {}

    private static final java.util.Set<Mount> MOUNTED = java.util.concurrent.ConcurrentHashMap.newKeySet();

    /**
     * The mount events of this mount fired already: the server's own for it do not fire again
     * (the server sends them only while a plugin listens).
     */
    static void mounted(java.util.UUID rider, java.util.UUID vehicle) {
        if (Events.listens(EntityMountEvent.class) || Events.listens(VehicleEnterEvent.class)) {
            MOUNTED.add(new Mount(rider, vehicle));
        }
    }

    /** The mount {@link #mounted} announced did not happen. */
    static void notMounted(java.util.UUID rider, java.util.UUID vehicle) {
        MOUNTED.remove(new Mount(rider, vehicle));
    }

    /** {@link #entity} of a passenger or vehicle, also a player that just quit. */
    private static Entity rider(MemorySegment e, long offset) {
        VPlayer player = VServer.onlineOrLeaving(uuid(e, offset));
        return player == null ? entity(e, offset) : player;
    }

    private static Events.State vehicle(int kind, MemorySegment e) {
        boolean enter = kind == SoulEvents.EVENT_VEHICLE_ENTER;
        if (enter && !MOUNTED.isEmpty()) {
            Entity rider = entity(e, SoulEvents.VehicleEvent.passenger);
            Entity on = entity(e, SoulEvents.VehicleEvent.vehicle);
            if (rider != null && on != null && MOUNTED.remove(new Mount(rider.getUniqueId(), on.getUniqueId()))) {
                return null;
            }
        }
        boolean mount = Events.listens(enter ? EntityMountEvent.class : EntityDismountEvent.class);
        boolean vehicleEvent = Events.listens(enter ? VehicleEnterEvent.class : VehicleExitEvent.class);
        if (!mount && !vehicleEvent) {
            return null;
        }
        Entity passenger = rider(e, SoulEvents.VehicleEvent.passenger);
        Entity vehicle = rider(e, SoulEvents.VehicleEvent.vehicle);
        if (passenger == null || vehicle == null) {
            return null;
        }
        List<Event> events = new ArrayList<>();
        if (vehicleEvent && vehicle instanceof Vehicle v) {
            if (enter) {
                events.add(new VehicleEnterEvent(v, passenger));
            } else if (passenger instanceof LivingEntity l) {
                events.add(new VehicleExitEvent(v, l));
            }
        }
        if (mount) {
            events.add(enter ? new EntityMountEvent(passenger, vehicle) : new EntityDismountEvent(passenger, vehicle));
        }
        // Paper fires the mount event only for an entering or leaving the vehicle event let through.
        return events.isEmpty()
                ? null
                : new EventStates.Fire(e, events, null).chain().about(vehicle).about(passenger);
    }
}

// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_INT;

import com.destroystokyo.paper.event.player.PlayerAttackEntityCooldownResetEvent;
import com.destroystokyo.paper.event.player.PlayerLaunchProjectileEvent;
import io.papermc.paper.event.entity.EntityLandEvent;
import java.lang.foreign.MemorySegment;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.block.BlockState;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Item;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Pose;
import org.bukkit.entity.Projectile;
import org.bukkit.event.Event;
import org.bukkit.event.EventPriority;
import org.bukkit.event.block.BlockDropItemEvent;
import org.bukkit.event.entity.ArrowBodyCountChangeEvent;
import org.bukkit.event.entity.EntityPoseChangeEvent;
import org.bukkit.inventory.ItemStack;
import org.openbukkit.abi.SoulCore;
import org.openbukkit.abi.SoulEvents;
import org.openbukkit.jvm.Native;

/**
 * Native events 1.11 → Paper events: attack cooldown resets, landings and pose changes (gameplay
 * actions), and Paper's {@code PlayerLaunchProjectileEvent} of a projectile thrown from an item.
 * Events 1.38: the arrows stuck in a body ({@code ArrowBodyCountChangeEvent}).
 */
final class PaperEvents {
    private PaperEvents() {}

    /** The gameplay actions of 2.11 (the bindings of an older server lack them). */
    static final int ATTACK_COOLDOWN_RESET = 36;

    static final int ENTITY_LAND = 37;
    static final int POSE_CHANGE = 38;

    /** The gameplay action of events 1.38: the arrows stuck in a body change (an older server lacks it). */
    static final int ARROW_BODY_COUNT = 58;

    /** {@code menu_flag.CLIENT} of 2.11: the player closed the menu itself. */
    static final int MENU_CLIENT = 2;

    /** Why the server closed a menu itself ({@code menu_flag} of events 1.48). */
    static final int MENU_REPLACED = 4;

    static final int MENU_WORLD_LEFT = 8;
    static final int MENU_PLAYER_LEFT = 16;
    static final int MENU_UNUSABLE = 32;

    /** The items whose use throws a projectile ({@code PLAYER_LAUNCH_PROJECTILE}). */
    private static final Set<Material> THROWN = Set.of(
            Material.SNOWBALL,
            Material.EGG,
            Material.BLUE_EGG,
            Material.BROWN_EGG,
            Material.EXPERIENCE_BOTTLE,
            Material.ENDER_PEARL,
            Material.WIND_CHARGE,
            Material.ENDER_EYE,
            Material.SPLASH_POTION,
            Material.LINGERING_POTION,
            Material.TRIDENT);

    static void kinds(Map<Class<? extends Event>, Integer> m) {
        for (Class<? extends Event> c : List.<Class<? extends Event>>of(
                PlayerAttackEntityCooldownResetEvent.class, EntityLandEvent.class, EntityPoseChangeEvent.class)) {
            m.put(c, SoulEvents.EVENT_GAMEPLAY_ACTION);
        }
        m.put(PlayerLaunchProjectileEvent.class, SoulEvents.EVENT_PROJECTILE_LAUNCH);
        m.put(BlockDropItemEvent.class, SoulEvents.EVENT_BLOCK_DROP);
    }

    /**
     * {@code BLOCK_DROP} of a block a player broke → {@code BlockDropItemEvent} with the item
     * entities the server made, not in the world yet: what the listeners leave in the list joins
     * it after the event. A host before events 1.48 names stacks only: the event gets stand-ins
     * whose stacks the listeners may change or remove.
     */
    static Events.State blockDrop(MemorySegment e) {
        VWorld w = Events.world(e, SoulEvents.BlockDropEvent.world);
        Player player = Layer.server.players.get(Events.uuid(e, SoulEvents.BlockDropEvent.player));
        int[] p = WorldEvents.pos(e, SoulEvents.BlockDropEvent.pos);
        if (w == null || player == null || !Events.listens(BlockDropItemEvent.class)) {
            return null;
        }
        Block block = WorldEvents.block(w, p);
        int id = e.get(JAVA_INT, SoulEvents.BlockDropEvent.state);
        String nbt = e.get(JAVA_INT, SoulCore.EventHeader.size) >= SoulEvents.BlockDropEvent.entities
                ? Events.str(e, SoulEvents.BlockDropEvent.block_entity)
                : "";
        BlockState state = nbt.isEmpty()
                ? VBlockState.create(w, p[0], p[1], p[2], id)
                : VTileKinds.of(w, p[0], p[1], p[2], id, Snbt.compound(nbt));
        Location at = new Location(w, p[0] + 0.5, p[1] + 0.5, p[2] + 0.5);
        List<ItemStack> stacks = WorldEvents.stacks(e, SoulEvents.BlockDropEvent.drops);
        List<Item> items = new ArrayList<>();
        int made = e.get(JAVA_INT, SoulCore.EventHeader.size) >= SoulEvents.BlockDropEvent.SIZE
                ? WorldEvents.count(e, SoulEvents.BlockDropEvent.entities)
                : 0;
        if (made > 0) {
            MemorySegment ids = WorldEvents.items(e, SoulEvents.BlockDropEvent.entities, SoulCore.Uuid.SIZE);
            for (int i = 0; i < made; i++) {
                UUID uuid = Native.uuid(ids.asSlice(i * SoulCore.Uuid.SIZE, SoulCore.Uuid.SIZE));
                if (WorldEvents.entity(w, uuid, "minecraft:item") instanceof Item item) {
                    ((VEntity) item).unadded(true);
                    items.add(item);
                }
            }
            return new MadeDrops(e, new BlockDropItemEvent(block, state, player, items));
        }
        for (ItemStack s : stacks) {
            items.add(droppedItem(w, at, s));
        }
        List<Item> before = List.copyOf(items);
        BlockDropItemEvent event = new BlockDropItemEvent(block, state, player, items);
        return new Events.State(e) {
            private boolean changed;

            @Override
            void stage(EventPriority priority) {
                Layer.server.pluginManager.call(event, priority);
                if (priority == EventPriority.MONITOR) return;
                // Cancelling the item list leaves the native event's experience intact.
                List<ItemStack> now = new ArrayList<>();
                if (!event.isCancelled()) {
                    for (Item item : event.getItems()) now.add(item.getItemStack());
                }
                boolean modified = event.isCancelled() || !event.getItems().equals(before) || !now.equals(stacks);
                if (changed || modified) {
                    WorldEvents.setStacks(e.get(ADDRESS, SoulEvents.BlockDropEvent.drops_out), now);
                }
                changed = modified;
            }
        };
    }

    /**
     * {@code BlockDropItemEvent} of item entities that join the world after it: the server adds
     * those left in the list (its {@code add} bytes), this one the entities listeners put there.
     */
    private static final class MadeDrops extends Events.State {
        private final BlockDropItemEvent event;
        private final List<Item> made;
        /** The drops this event took out ({@link Followed#keep}). */
        private final boolean[] taken;

        MadeDrops(MemorySegment e, BlockDropItemEvent event) {
            super(e);
            this.event = event;
            made = List.copyOf(event.getItems());
            taken = new boolean[made.size()];
            event.setCancelled(cancelled());
        }

        @Override
        void adopt(boolean cancelled) {
            event.setCancelled(cancelled);
        }

        @Override
        void stage(EventPriority priority) {
            MemorySegment add = WorldEvents.items(header, SoulEvents.BlockDropEvent.add, 1);
            others(add);
            Layer.server.pluginManager.call(event, priority);
            // A cancelled list leaves the native event's experience; only taking a cancel back goes there.
            if (!event.isCancelled()) cancel(false);
            for (int i = 0; i < made.size(); i++) {
                boolean kept = !event.isCancelled() && event.getItems().contains(made.get(i));
                Followed.keep(add, i, kept, taken);
            }
        }

        /**
         * Drops another plugin of the server took out are not in the event's list, so no listener
         * gives them to somebody a second time. One it gives back is in it again; of a cancelled
         * list only those drop.
         */
        private void others(MemorySegment add) {
            List<Item> items = event.getItems();
            boolean back = false;
            for (int i = 0; i < made.size(); i++) back |= Followed.restored(add, i, taken);
            if (back && event.isCancelled()) {
                event.setCancelled(false);
                items.clear();
            }
            for (int i = 0; i < made.size(); i++) {
                Item item = made.get(i);
                if (add.get(java.lang.foreign.ValueLayout.JAVA_BYTE, i) == 0) {
                    if (!taken[i]) items.remove(item);
                } else if (!items.contains(item)) {
                    items.add(item);
                }
            }
        }

        @Override
        void done() {
            MemorySegment add = WorldEvents.items(header, SoulEvents.BlockDropEvent.add, 1);
            for (int i = 0; i < made.size(); i++) {
                VEntity item = (VEntity) made.get(i);
                item.unadded(false);
                if (add.get(java.lang.foreign.ValueLayout.JAVA_BYTE, i) == 0) item.neverAdded();
            }
            if (event.isCancelled()) return;
            for (Item item : event.getItems()) {
                if (!made.contains(item) && VWorldGaps.Unspawned.isUnspawned(item)) {
                    VWorldGaps.Unspawned.spawn(item, null, item.getWorld());
                }
            }
        }
    }

    /** An item entity that is in no world (yet): Paper's event has one, which answers like any other. */
    static Item droppedItem(VWorld w, Location at, ItemStack stack) {
        Item item = w.createEntity(at, Item.class);
        item.setItemStack(stack);
        return item;
    }

    static Events.State action(int action, ActionEvents.A a) {
        return switch (action) {
            case ATTACK_COOLDOWN_RESET -> {
                if (!Events.listens(PlayerAttackEntityCooldownResetEvent.class)
                        || !(a.entity() instanceof Player p)
                        || a.other() == null) {
                    yield null;
                }
                yield EventStates.Fire.of(
                        a.e(), new PlayerAttackEntityCooldownResetEvent(p, a.other(), (float) a.amount()));
            }
            case ENTITY_LAND -> {
                if (!Events.listens(EntityLandEvent.class)) {
                    yield null;
                }
                EntityLandEvent ev = new EntityLandEvent(a.entity(), a.block(), a.amount());
                yield EventStates.Fire.of(a.e(), ev, () -> a.amount(ev.getFallDistance()));
            }
            case POSE_CHANGE -> {
                Pose[] poses = Pose.values();
                int v = a.value();
                if (!Events.listens(EntityPoseChangeEvent.class) || v < 0 || v >= poses.length) {
                    yield null;
                }
                yield EventStates.Fire.of(a.e(), new EntityPoseChangeEvent(a.entity(), poses[v]));
            }
            case ARROW_BODY_COUNT -> {
                if (!Events.listens(ArrowBodyCountChangeEvent.class) || !(a.entity() instanceof LivingEntity living)) {
                    yield null;
                }
                // Paper's setArrowCount: an arrow fell out or hit, never a reset.
                ArrowBodyCountChangeEvent ev = new ArrowBodyCountChangeEvent(living, a.extra(), a.value(), false);
                yield EventStates.Fire.of(a.e(), ev, () -> a.value(ev.getNewAmount()));
            }
            default -> null;
        };
    }

    /**
     * {@code PLAYER_LAUNCH_PROJECTILE}: the player is about to throw from the stack in its hand;
     * the stack is kept for the {@code PlayerLaunchProjectileEvent} of the projectile's launch.
     */
    static Events.State aboutToLaunch(VPlayer p) {
        if (p == null || !Events.listens(PlayerLaunchProjectileEvent.class)) {
            return null;
        }
        ItemStack main = p.getInventory().getItemInMainHand();
        ItemStack stack =
                THROWN.contains(main.getType()) ? main : p.getInventory().getItemInOffHand();
        p.launchStack = stack.clone();
        return null;
    }

    /** The {@code PlayerLaunchProjectileEvent} before the launch of {@code projectile} thrown by {@code shooter}; null for none. */
    static Event launched(Entity projectile, Entity shooter) {
        if (!(shooter instanceof VPlayer p) || p.launchStack == null || !(projectile instanceof Projectile thrown)) {
            return null;
        }
        ItemStack stack = p.launchStack;
        p.launchStack = null;
        return Events.listens(PlayerLaunchProjectileEvent.class)
                ? new PlayerLaunchProjectileEvent(p, stack, thrown)
                : null;
    }
}

// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_DOUBLE;
import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;
import static org.openbukkit.Events.str;
import static org.openbukkit.Events.uuid;
import static org.openbukkit.Events.world;

import io.papermc.paper.event.inventory.ItemCraftedEvent;
import io.papermc.paper.event.inventory.PrepareHopperTransferEvent;
import java.lang.foreign.MemorySegment;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.block.Block;
import org.bukkit.block.Container;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.event.Event;
import org.bukkit.event.EventPriority;
import org.bukkit.event.block.BlockExpEvent;
import org.bukkit.event.inventory.BrewEvent;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.CraftItemEvent;
import org.bukkit.event.inventory.FurnaceBurnEvent;
import org.bukkit.event.inventory.FurnaceExtractEvent;
import org.bukkit.event.inventory.FurnaceSmeltEvent;
import org.bukkit.event.inventory.InventoryAction;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryMoveItemEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.event.inventory.PrepareAnvilEvent;
import org.bukkit.inventory.BlockInventoryHolder;
import org.bukkit.inventory.BrewerInventory;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.InventoryView;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.Recipe;
import org.openbukkit.abi.SoulCore;
import org.openbukkit.abi.SoulEvents;

/**
 * Native container events → Bukkit events: furnaces smelting, burning fuel and giving their
 * results, brewing, hoppers moving items (with Paper's transfer preparation) and players taking
 * crafting results (with Paper's crafted event).
 */
final class ContainerEvents {
    private ContainerEvents() {}

    static void kinds(Map<Class<? extends Event>, Integer> m) {
        m.put(FurnaceSmeltEvent.class, SoulEvents.EVENT_FURNACE_SMELT);
        m.put(FurnaceBurnEvent.class, SoulEvents.EVENT_FURNACE_BURN);
        m.put(FurnaceExtractEvent.class, SoulEvents.EVENT_FURNACE_EXTRACT);
        m.put(
                BlockExpEvent.class,
                NativeProps.hasEvents65() ? SoulEvents.EVENT_BLOCK_EXP : SoulEvents.EVENT_FURNACE_EXTRACT);
        m.put(BrewEvent.class, SoulEvents.EVENT_BREW);
        m.put(InventoryMoveItemEvent.class, SoulEvents.EVENT_INVENTORY_MOVE_ITEM);
        m.put(CraftItemEvent.class, SoulEvents.EVENT_CRAFT_ITEM);
        m.put(PrepareAnvilEvent.class, SoulEvents.EVENT_ANVIL_PREPARE);
        m.put(PrepareHopperTransferEvent.class, SoulEvents.EVENT_INVENTORY_MOVE_ITEM);
        m.put(
                ItemCraftedEvent.class,
                NativeProps.hasEvents63() ? SoulEvents.EVENT_ITEM_CRAFTED : SoulEvents.EVENT_CRAFT_ITEM);
    }

    static Events.State create(int kind, MemorySegment h) {
        return switch (kind) {
            case SoulEvents.EVENT_FURNACE_SMELT -> smelt(h.reinterpret(SoulEvents.SmeltEvent.SIZE));
            case SoulEvents.EVENT_FURNACE_BURN -> burn(h.reinterpret(SoulEvents.FuelBurnEvent.SIZE));
            case SoulEvents.EVENT_FURNACE_EXTRACT -> extract(h.reinterpret(SoulEvents.FurnaceExtractEvent.SIZE));
            case SoulEvents.EVENT_BLOCK_EXP -> experience(h.reinterpret(SoulEvents.BlockExpEvent.SIZE));
            case SoulEvents.EVENT_BREW -> brew(h.reinterpret(SoulEvents.BrewEvent.SIZE));
            case SoulEvents.EVENT_INVENTORY_MOVE_ITEM -> move(h.reinterpret(SoulEvents.ItemMoveEvent.SIZE));
            case SoulEvents.EVENT_CRAFT_ITEM -> craft(h.reinterpret(SoulEvents.CraftEvent.SIZE));
            case SoulEvents.EVENT_ITEM_CRAFTED -> crafted(h.reinterpret(SoulEvents.PlayerItemEvent.SIZE));
            case SoulEvents.EVENT_ANVIL_PREPARE -> AnvilPrepare.of(h.reinterpret(SoulEvents.AnvilPrepareEvent.SIZE));
            default -> null;
        };
    }

    /** A prepare event's result as Paper reads it from the result slot: null when it is empty. */
    static ItemStack result(ItemStack stack) {
        return stack == null || stack.isEmpty() ? null : stack;
    }

    private static Events.State smelt(MemorySegment e) {
        VWorld w = world(e, SoulEvents.SmeltEvent.world);
        if (w == null || !Events.listens(FurnaceSmeltEvent.class)) {
            return null;
        }
        Block block = WorldEvents.block(w, WorldEvents.pos(e, SoulEvents.SmeltEvent.pos));
        ItemStack result = WorldEvents.stack(e, SoulEvents.SmeltEvent.result);
        FurnaceSmeltEvent event = new FurnaceSmeltEvent(
                block, WorldEvents.stack(e, SoulEvents.SmeltEvent.input), result, CookEvents.cooking(e));
        return EventStates.Fire.of(e, event)
                .shares(Shared.stack(e, SoulEvents.SmeltEvent.result, event::getResult, event::setResult, result));
    }

    private static Events.State burn(MemorySegment e) {
        VWorld w = world(e, SoulEvents.FuelBurnEvent.world);
        if (w == null || !Events.listens(FurnaceBurnEvent.class)) {
            return null;
        }
        Block block = WorldEvents.block(w, WorldEvents.pos(e, SoulEvents.FuelBurnEvent.pos));
        return burning(
                e,
                new FurnaceBurnEvent(
                        block,
                        WorldEvents.stack(e, SoulEvents.FuelBurnEvent.fuel),
                        e.get(JAVA_INT, SoulEvents.FuelBurnEvent.burn_ticks)));
    }

    static Events.State burning(MemorySegment e, FurnaceBurnEvent event) {
        return EventStates.Fire.of(e, event, () -> {
                    e.set(JAVA_INT, SoulEvents.FuelBurnEvent.burn_ticks, event.getBurnTime());
                    if (!event.isBurning()) {
                        event.setCancelled(true);
                        e.set(JAVA_INT, SoulCore.EventHeader.cancelled, 1);
                    }
                })
                .follows(JAVA_INT, SoulEvents.FuelBurnEvent.burn_ticks, v -> event.setBurnTime((int) v))
                .onTakenBack(() -> event.setBurning(true));
    }

    private static Events.State extract(MemorySegment e) {
        VPlayer p = Layer.server.players.get(uuid(e, SoulEvents.FurnaceExtractEvent.player));
        if (p == null || !(p.getWorld() instanceof VWorld w) || !Events.listens(FurnaceExtractEvent.class)) {
            return null;
        }
        Block block = WorldEvents.block(w, WorldEvents.pos(e, SoulEvents.FurnaceExtractEvent.pos));
        ItemStack item = WorldEvents.stack(e, SoulEvents.FurnaceExtractEvent.item);
        FurnaceExtractEvent event = new FurnaceExtractEvent(
                p, block, item, item.getAmount(), e.get(JAVA_INT, SoulEvents.FurnaceExtractEvent.experience));
        return EventStates.Fire.of(
                        e,
                        event,
                        () -> e.set(JAVA_INT, SoulEvents.FurnaceExtractEvent.experience, event.getExpToDrop()))
                .follows(JAVA_INT, SoulEvents.FurnaceExtractEvent.experience, v -> event.setExpToDrop((int) v));
    }

    /** {@code BlockExpEvent} of a furnace or grindstone. */
    private static Events.State experience(MemorySegment e) {
        VWorld w = world(e, SoulEvents.BlockExpEvent.world);
        if (w == null || !Events.listens(BlockExpEvent.class)) {
            return null;
        }
        Block block = WorldEvents.block(w, WorldEvents.pos(e, SoulEvents.BlockExpEvent.pos));
        BlockExpEvent event = new BlockExpEvent(block, e.get(JAVA_INT, SoulEvents.BlockExpEvent.experience));
        return EventStates.Fire.of(
                        e, event, () -> e.set(JAVA_INT, SoulEvents.BlockExpEvent.experience, event.getExpToDrop()))
                .follows(JAVA_INT, SoulEvents.BlockExpEvent.experience, v -> event.setExpToDrop((int) v));
    }

    private static Events.State brew(MemorySegment e) {
        VWorld w = world(e, SoulEvents.BrewEvent.world);
        if (w == null || !Events.listens(BrewEvent.class)) {
            return null;
        }
        Block block = WorldEvents.block(w, WorldEvents.pos(e, SoulEvents.BrewEvent.pos));
        if (!(block.getState() instanceof org.bukkit.block.BrewingStand stand)) {
            return null;
        }
        List<ItemStack> results = results(e);
        BrewerInventory inventory = stand.getInventory();
        BrewEvent event = new BrewEvent(block, inventory, results, stand.getFuelLevel());
        return EventStates.Fire.of(e, event)
                .shares(Shared.stacks(
                        e,
                        SoulEvents.BrewEvent.results,
                        new Shared.Ends<>(
                                () -> results(e),
                                event::getResults,
                                now -> Shared.replace(event.getResults(), now),
                                now -> WorldEvents.setStacks(
                                        e.get(ADDRESS, SoulEvents.BrewEvent.results_out), now, true))));
    }

    /** The results of the three slots. */
    private static List<ItemStack> results(MemorySegment e) {
        List<ItemStack> results = new ArrayList<>();
        int n = WorldEvents.count(e, SoulEvents.BrewEvent.results);
        MemorySegment data = WorldEvents.items(e, SoulEvents.BrewEvent.results, 8);
        for (int i = 0; i < n; i++) {
            results.add(VItemStack.fromSnbt(Api.snbt(data.getAtIndex(JAVA_LONG, i))));
        }
        return results;
    }

    /** The inventory at a position: a container block's, else that of the cart or boat there, else the hopper minecart's. */
    static Inventory inventoryAt(VWorld w, MemorySegment e, long offset, Entity minecart) {
        Block b = blockAt(w, e, offset);
        if (b.getState() instanceof Container c) {
            return c.getInventory();
        }
        if (minecart != null && at(minecart, e, offset)) {
            return minecart instanceof InventoryHolder h ? h.getInventory() : null;
        }
        for (Entity there : w.getNearbyEntities(org.bukkit.util.BoundingBox.of(b))) {
            if (there instanceof InventoryHolder h && !(there instanceof LivingEntity) && at(there, e, offset)) {
                return h.getInventory();
            }
        }
        return minecart instanceof InventoryHolder h ? h.getInventory() : null;
    }

    private static Block blockAt(VWorld w, MemorySegment e, long offset) {
        return w.getBlockAt(
                (int) Math.floor(e.get(JAVA_DOUBLE, offset + SoulCore.Vec3.x)),
                (int) Math.floor(e.get(JAVA_DOUBLE, offset + SoulCore.Vec3.y)),
                (int) Math.floor(e.get(JAVA_DOUBLE, offset + SoulCore.Vec3.z)));
    }

    /**
     * The inventory of one side of a hopper's move. The record names the cart or boat it belongs to in the field
     * {@code entity} (NIL: a block's); one of a host before events 1.76 has no such field, and the place tells.
     */
    private static Inventory moved(
            VWorld w, MemorySegment e, long offset, long entity, Entity minecart, ItemStack holds) {
        if (e.get(JAVA_INT, SoulCore.EventHeader.size) <= SoulEvents.ItemMoveEvent.to_entity) {
            return movedAt(w, e, offset, minecart, holds);
        }
        UUID id = uuid(e, entity);
        if (!id.equals(WorldEvents.NIL)) {
            Entity named =
                    minecart != null && id.equals(minecart.getUniqueId()) ? minecart : WorldEvents.entity(w, id, null);
            return named instanceof InventoryHolder h ? h.getInventory() : null;
        }
        Inventory composter = Composter.at(w, e, offset, holds);
        if (composter != null) return composter;
        return blockAt(w, e, offset).getState() instanceof Container c ? c.getInventory() : null;
    }

    /**
     * The inventory a hopper's move names: a composter's (which is a container only while an item goes in or
     * out) before the carts and boats there, else {@link #inventoryAt}'s.
     */
    private static Inventory movedAt(VWorld w, MemorySegment e, long offset, Entity minecart, ItemStack holds) {
        if (minecart == null || !at(minecart, e, offset)) {
            Inventory composter = Composter.at(w, e, offset, holds);
            if (composter != null) return composter;
        }
        return inventoryAt(w, e, offset, minecart);
    }

    /**
     * The composter an item goes into or comes out of, with one slot as on Paper: empty, or holding the bone meal.
     * What a plugin puts there stays out of the block.
     */
    private static final class Composter implements BlockInventoryHolder {
        private final Block block;
        private final Inventory inventory = VCustomInventory.create(InventoryType.COMPOSTER, 1, this, null);

        private Composter(Block block) {
            this.block = block;
            inventory.setMaxStackSize(1);
        }

        static Inventory at(VWorld w, MemorySegment e, long offset, ItemStack holds) {
            Block b = blockAt(w, e, offset);
            if (b.getType() != Material.COMPOSTER) return null;
            Inventory inventory = new Composter(b).inventory;
            if (holds != null) inventory.setItem(0, holds);
            return inventory;
        }

        @Override
        public Block getBlock() {
            return block;
        }

        @Override
        public Inventory getInventory() {
            return inventory;
        }
    }

    /** Whether an entity stands exactly at a position of the event. */
    private static boolean at(Entity entity, MemorySegment e, long offset) {
        return entity.getX() == e.get(JAVA_DOUBLE, offset + SoulCore.Vec3.x)
                && entity.getY() == e.get(JAVA_DOUBLE, offset + SoulCore.Vec3.y)
                && entity.getZ() == e.get(JAVA_DOUBLE, offset + SoulCore.Vec3.z);
    }

    /**
     * Paper's {@code PrepareHopperTransferEvent} first (whole, before the move event, as Paper
     * asks before it picks the stack), then {@code InventoryMoveItemEvent}. The move names no
     * slot: the first source slot holding the moved stack is the one a plugin may disallow, which
     * cancels the move (Paper would try the next slot).
     */
    private static Events.State move(MemorySegment e) {
        VWorld w = world(e, SoulEvents.ItemMoveEvent.world);
        boolean prepare = Events.listens(PrepareHopperTransferEvent.class);
        if (w == null || !prepare && !Events.listens(InventoryMoveItemEvent.class)) {
            return null;
        }
        if (NativeProps.hasEvents75()
                && !uuid(e, SoulEvents.ItemMoveEvent.entity).equals(WorldEvents.NIL)) {
            return null; // Paper has no event for what a copper golem carries
        }
        UUID cart = uuid(e, SoulEvents.ItemMoveEvent.minecart);
        if (cart.equals(WorldEvents.NIL) && jukeboxSwaps(e, w::getType)) {
            return null; // Paper has no event for a jukebox that swaps discs with the container above
        }
        Entity minecart = cart.equals(WorldEvents.NIL) ? null : WorldEvents.entity(w, cart, null);
        ItemStack item = WorldEvents.stack(e, SoulEvents.ItemMoveEvent.item);
        Inventory from =
                moved(w, e, SoulEvents.ItemMoveEvent.from, SoulEvents.ItemMoveEvent.from_entity, minecart, item);
        Inventory to = moved(w, e, SoulEvents.ItemMoveEvent.to, SoulEvents.ItemMoveEvent.to_entity, minecart, null);
        if (from == null || to == null) {
            return null;
        }
        // A dropper or crafter pushes into the container in front (no hopper transfer to prepare).
        boolean ejects = from.getType() == InventoryType.DROPPER || from.getType() == InventoryType.CRAFTER;
        boolean sourceMoves = e.get(JAVA_INT, SoulCore.EventHeader.size) > SoulEvents.ItemMoveEvent.pushed
                ? e.get(JAVA_INT, SoulEvents.ItemMoveEvent.pushed) != 0
                : ejects || from.getType() == InventoryType.HOPPER && to.getType() != InventoryType.HOPPER;
        if (prepare && !(ejects && sourceMoves)) {
            PrepareHopperTransferEvent pre = new PrepareHopperTransferEvent(from, to, sourceMoves);
            Layer.server.pluginManager.fire(pre);
            int slot = firstSlot(from, item);
            if (slot >= 0 && !pre.isSlotAllowed(slot)) {
                e.set(JAVA_INT, SoulCore.EventHeader.cancelled, 1);
                return null;
            }
        }
        if (!Events.listens(InventoryMoveItemEvent.class)) {
            return null;
        }
        InventoryMoveItemEvent move = new InventoryMoveItemEvent(from, item, to, sourceMoves);
        if (!NativeProps.hasEvents53()) {
            return EventStates.Fire.of(e, move);
        }
        return EventStates.Fire.of(e, move).shares(movedStack(e, move));
    }

    /**
     * The stack of a move. A dropper gives its item for one a listener changed in place, or for an
     * equal one, and keeps it when a listener set another ({@code setItem}), as on Paper.
     */
    static Shared<ItemStack> movedStack(MemorySegment e, InventoryMoveItemEvent move) {
        // Servers before events 1.100 always keep the dropper's item.
        boolean says = e.get(JAVA_INT, SoulCore.EventHeader.size) > SoulEvents.ItemMoveEvent.takes_own;
        ItemStack[] own = {move.getItem()};
        return Shared.stack(
                e,
                SoulEvents.ItemMoveEvent.item,
                move::getItem,
                theirs -> {
                    move.setItem(theirs);
                    if (says && e.get(JAVA_INT, SoulEvents.ItemMoveEvent.takes_own) != 0) own[0] = move.getItem();
                },
                now -> {
                    e.set(JAVA_LONG, SoulEvents.ItemMoveEvent.item, EventStacks.current.lend(now));
                    if (says) {
                        boolean same = move.getItem() == own[0] || now.equals(own[0]);
                        e.set(JAVA_INT, SoulEvents.ItemMoveEvent.takes_own, same ? 1 : 0);
                    }
                },
                own[0]);
    }

    /** The block type at a position. */
    interface Types {
        Material at(int x, int y, int z);
    }

    /**
     * Whether a jukebox is the side that moves the item: the source of a push, else the target. At a jukebox a
     * hopper or dropper moves items, the jukebox is the other side.
     */
    static boolean jukeboxSwaps(MemorySegment e, Types types) {
        if (e.get(JAVA_INT, SoulCore.EventHeader.size) <= SoulEvents.ItemMoveEvent.pushed) {
            return false;
        }
        long moves = e.get(JAVA_INT, SoulEvents.ItemMoveEvent.pushed) != 0
                ? SoulEvents.ItemMoveEvent.from
                : SoulEvents.ItemMoveEvent.to;
        return types.at(
                        (int) Math.floor(e.get(JAVA_DOUBLE, moves + SoulCore.Vec3.x)),
                        (int) Math.floor(e.get(JAVA_DOUBLE, moves + SoulCore.Vec3.y)),
                        (int) Math.floor(e.get(JAVA_DOUBLE, moves + SoulCore.Vec3.z)))
                == Material.JUKEBOX;
    }

    /** The first slot of an inventory holding a stack like this one; -1 for none. */
    private static int firstSlot(Inventory inv, ItemStack like) {
        for (int i = 0; i < inv.getSize(); i++) {
            ItemStack s = inv.getItem(i);
            if (s != null && s.isSimilar(like)) {
                return i;
            }
        }
        return -1;
    }

    /** {@code ItemCraftedEvent}, once per craft while the click runs. */
    private static Events.State crafted(MemorySegment e) {
        VPlayer p = Layer.server.players.get(uuid(e, SoulEvents.PlayerItemEvent.player));
        return p == null || !Events.listens(ItemCraftedEvent.class)
                ? null
                : EventStates.Fire.of(
                        e, new ItemCraftedEvent(p, WorldEvents.stack(e, SoulEvents.PlayerItemEvent.item)));
    }

    /**
     * What a click on a crafting result does, as Paper names it: nothing is ever placed there, so a stack on the
     * cursor takes the result when both fit together, and a number key needs its hotbar slot empty.
     */
    private static InventoryAction craftAction(VPlayer p, int input, int button, ItemStack result) {
        ItemStack cursor = p.getItemOnCursor();
        return switch (MenuClicks.type(input, button, 0)) {
            case NUMBER_KEY, SWAP_OFFHAND -> {
                ItemStack there = p.getInventory().getItem(button);
                yield there == null || there.isEmpty() ? InventoryAction.HOTBAR_SWAP : InventoryAction.NOTHING;
            }
            case LEFT, RIGHT ->
                cursor.isEmpty()
                        ? MenuClicks.action(input, button, 0, result, cursor)
                        : VItemStack.stacks(cursor, result)
                                        && result.getAmount() + cursor.getAmount() <= cursor.getMaxStackSize()
                                ? InventoryAction.PICKUP_ALL
                                : InventoryAction.NOTHING;
            default -> MenuClicks.action(input, button, 0, result, cursor);
        };
    }

    /**
     * {@code CraftItemEvent} (a plain click event when the recipe is unknown), then on a server before events 1.63
     * Paper's {@code ItemCraftedEvent} once when the craft was not cancelled.
     */
    private static Events.State craft(MemorySegment e) {
        VPlayer p = Layer.server.players.get(uuid(e, SoulEvents.CraftEvent.player));
        boolean crafted = !NativeProps.hasEvents63() && Events.listens(ItemCraftedEvent.class);
        if (p == null || !crafted && !Events.listens(CraftItemEvent.class)) {
            return null;
        }
        ItemStack result = WorldEvents.stack(e, SoulEvents.CraftEvent.result);
        InventoryClickEvent event = null;
        if (Events.listens(CraftItemEvent.class)) {
            InventoryView view = p.getOpenInventory();
            NamespacedKey name = NamespacedKey.fromString(str(e, SoulEvents.CraftEvent.recipe));
            Recipe recipe = name == null ? null : Layer.server.getRecipe(name);
            int button = e.get(JAVA_INT, SoulEvents.CraftEvent.button);
            int input = e.get(JAVA_INT, SoulEvents.CraftEvent.click);
            ClickType click = MenuClicks.type(input, button, 0);
            InventoryAction action = MenuClicks.told(e, SoulEvents.CraftEvent.action);
            if (action == null) action = craftAction(p, input, button, result);
            int key = click == ClickType.NUMBER_KEY ? button : -1;
            event = recipe != null
                    ? new CraftItemEvent(recipe, view, InventoryType.SlotType.RESULT, 0, click, action, key)
                    : new InventoryClickEvent(view, InventoryType.SlotType.RESULT, 0, click, action, key);
        }
        EventStates.Fire fire = new EventStates.Fire(e, event == null ? List.of() : List.of(event), null);
        if (crafted && !result.isEmpty()) {
            fire.then(() -> {
                if (!fire.cancelled()) {
                    Layer.server.pluginManager.fire(new ItemCraftedEvent(p, result.clone()));
                }
            });
        }
        return fire;
    }

    /**
     * {@code PrepareAnvilEvent}: the anvil view's cost and name are the event's while it runs;
     * the result and cost go back to the anvil.
     */
    private static final class AnvilPrepare extends Events.State {
        private final VMenuViews.Anvil view;
        private final PrepareAnvilEvent event;
        private final Shared<ItemStack> result;

        private AnvilPrepare(MemorySegment e, VMenuViews.Anvil view, ItemStack result) {
            super(e);
            this.view = view;
            this.event = new PrepareAnvilEvent(view, result);
            this.result = share(Shared.stack(
                    e, SoulEvents.AnvilPrepareEvent.result, event::getResult, s -> event.setResult(result(s)), result));
        }

        static AnvilPrepare of(MemorySegment e) {
            VPlayer p = Layer.server.players.get(uuid(e, SoulEvents.AnvilPrepareEvent.player));
            if (p == null || p.closesQuietly || !Events.listens(PrepareAnvilEvent.class)) {
                return null;
            }
            return new AnvilPrepare(
                    e, VMenuViews.anvilView(p), result(WorldEvents.stack(e, SoulEvents.AnvilPrepareEvent.result)));
        }

        @Override
        void stage(EventPriority p) {
            boolean was = Events.inMenuEvent;
            Events.inMenuEvent = true;
            view.event = header;
            try {
                Layer.server.pluginManager.call(event, p);
            } finally {
                view.event = null;
                Events.inMenuEvent = was;
            }
            if (p != EventPriority.MONITOR) {
                result.write();
            }
        }
    }
}

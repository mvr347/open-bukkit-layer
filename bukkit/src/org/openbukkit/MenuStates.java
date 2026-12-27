// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;
import static org.openbukkit.Events.str;
import static org.openbukkit.Events.uuid;
import static org.openbukkit.WorldEvents.*;

import java.lang.foreign.MemorySegment;
import java.util.LinkedHashMap;
import java.util.Map;
import org.bukkit.block.Block;
import org.bukkit.event.Event;
import org.bukkit.event.EventPriority;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryAction;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.inventory.ItemStack;
import org.openbukkit.abi.*;

/** The event states of menus for {@link WorldEvents}: native open, close, click and drag events → Bukkit inventory events. */
final class MenuStates {
    private MenuStates() {}

    private static Menu current;

    /** A listener exception can be caught by the plugin manager. Still reject the native move. */
    static void checkInventory(int status, String operation) {
        if (status != SoulCore.STATUS_OK && Ctx.mine() && current != null) {
            current.failed = true;
        }
        Ctx.check(status, operation);
    }

    /**
     * The view of the menu whose {@code InventoryOpenEvent} runs for {@code p} now, null outside
     * one: events of the menu inside it (a prepare event of what a handler wrote) are on that view,
     * as on Paper, whose menu has its title before the open event.
     */
    static VInventoryView opening(VPlayer p) {
        return current instanceof MenuOpen open && open.player == p ? open.view : null;
    }

    // ----- Menus

    /** The view of a player's menu event: the plugin's when it opened it, else the server menu's. */
    private static VInventoryView view(VPlayer player, String key, int flags, String title) {
        boolean plugin = (flags & SoulEvents.MENU_FLAG_PLUGIN) != 0;
        if (key.equals("minecraft:inventory")) {
            return player.ownView();
        }
        if (plugin && player.pendingView != null) {
            return player.pendingView;
        }
        if (player.openView != null) {
            return player.openView;
        }
        return VInventoryView.create(player, VMenuInventory.create(player, key), Events.fromJson(title));
    }

    /**
     * For a menu event while the layer opens a plugin menu: -1 (the layer fires both events
     * itself). For a plugin menu event while the layer's own menu is open: 1 when it is about
     * that menu, -1 when about another (one the layer replaced). Else 0.
     */
    private static int layerOpened(VPlayer player, MemorySegment e) {
        if (player.openingMenu) {
            return -1;
        }
        VInventoryView open = player.openView;
        if ((e.get(JAVA_INT, SoulEvents.MenuEvent.flags) & SoulEvents.MENU_FLAG_PLUGIN) == 0
                || open == null
                || open.containerId == 0) {
            return 0;
        }
        return e.get(JAVA_INT, SoulEvents.MenuEvent.container) == open.containerId ? 1 : -1;
    }

    /** The view of a {@code MenuEvent}. */
    private static VInventoryView menuView(VPlayer player, MemorySegment e) {
        VInventoryView view = view(
                player,
                str(e, SoulEvents.MenuEvent.menu_type),
                e.get(JAVA_INT, SoulEvents.MenuEvent.flags),
                str(e, SoulEvents.MenuEvent.title));
        if (view.top instanceof VMenuInventory m
                && m.opener == null
                && m.bound == null
                && view != player.pendingView
                && e.get(java.lang.foreign.ValueLayout.JAVA_BYTE, SoulEvents.MenuEvent.has_pos) != 0) {
            m.openedAt(block((VWorld) player.getWorld(), pos(e, SoulEvents.MenuEvent.pos)));
        }
        return view;
    }

    /**
     * The view the open and close events of a block's plain container menu (a chest, a barrel, a
     * hopper, ...) show: as on Paper, its top is the block's inventory, read from the block (the
     * menu is not open yet, or no longer). Else the view itself.
     */
    private static VInventoryView blockView(VPlayer player, MemorySegment e, VInventoryView view) {
        return blockView(player, e, view, false);
    }

    /**
     * {@code closing}: also the player's open view, whose menu copy the core empties as it closes (Paper's
     * close event still shows the block's contents).
     */
    private static VInventoryView blockView(VPlayer player, MemorySegment e, VInventoryView view, boolean closing) {
        if (!closing && view == player.openView
                || view == player.pendingView
                || !(view.top instanceof VMenuInventory m)
                || m.bound != null
                || VMenuViews.viewClass(m.menuType) != null
                || e.get(java.lang.foreign.ValueLayout.JAVA_BYTE, SoulEvents.MenuEvent.has_pos) == 0) {
            return view;
        }
        return blockView(player, view, m, block((VWorld) player.getWorld(), pos(e, SoulEvents.MenuEvent.pos)), closing);
    }

    /** The view of a close event the layer fires while a running step holds the menu ({@link #blockView}). */
    static VInventoryView closingView(VPlayer player, VInventoryView view) {
        return view.top instanceof VMenuInventory m
                        && m.bound == null
                        && m.opener != null
                        && VMenuViews.viewClass(m.menuType) == null
                ? blockView(player, view, m, m.opener.getBlock(), true)
                : view;
    }

    private static VInventoryView blockView(
            VPlayer player, VInventoryView view, VMenuInventory m, Block block, boolean closing) {
        if (block.getState(false) instanceof VContainerState c
                && c.getInventory() instanceof VInventory inv
                && inv.getType() == m.getType()
                && inv.getSize() == m.getSize()) {
            if (!closing && inv instanceof VContainerState.VDoubleChest chest) m.chest = chest;
            return VInventoryView.create(player, inv, view.title);
        }
        return view;
    }

    /**
     * The event's {@code flags} without {@code MENU_CHANGES} where the closed menu's slots could no longer be
     * reached, which on Paper a handler still reads and writes.
     */
    private static int changes(VInventoryView view, int flags) {
        return view.top instanceof VMenuInventory m && !m.readsClosed() ? flags & ~PaperEvents.MENU_CHANGES : flags;
    }

    private abstract static class Menu extends Events.State {
        final Event event;
        private final boolean holds;
        private boolean closed;
        private boolean failed;

        Menu(MemorySegment header, Event event) {
            this(header, event, 0);
        }

        /** {@code flags}: the event's {@code menu_flag} bits. */
        Menu(MemorySegment header, Event event, int flags) {
            super(header);
            this.event = event;
            holds = (flags & PaperEvents.MENU_CHANGES) == 0;
            // A drag starts undecided (`Result.DEFAULT`), a click allowed, as on Paper.
            if (event instanceof org.bukkit.event.Cancellable c
                    && (cancelled() || !(event instanceof InventoryDragEvent))) {
                c.setCancelled(cancelled());
            }
        }

        @Override
        void adopt(boolean cancelled) {
            if (event instanceof org.bukkit.event.Cancellable c) {
                c.setCancelled(cancelled);
            }
        }

        @Override
        void stage(EventPriority p) {
            Menu outer = current;
            current = this;
            VInventoryView view = switch (event) {
                case InventoryOpenEvent open -> (VInventoryView) open.getView();
                case InventoryCloseEvent close -> (VInventoryView) close.getView();
                default -> null;
            };
            VInventory before = view == null ? null : view.player.eventTop;
            if (view != null) view.player.eventTop = closed ? null : view.top;
            boolean was = Events.inMenuEvent;
            Events.inMenuEvent = was || holds;
            try {
                Layer.server.pluginManager.call(event, p);
            } finally {
                if (view != null) {
                    // A handler closed the menu: nobody looks at it in the next stages either.
                    closed = view.player.eventTop == null;
                    view.player.eventTop = before;
                }
                current = outer;
                Events.inMenuEvent = was;
            }
            // No dupes: a click or drag whose plugin write the server refused does not happen.
            if (p != EventPriority.MONITOR
                    && event instanceof org.bukkit.event.inventory.InventoryInteractEvent ie
                    && failed) {
                ie.setCancelled(true);
            }
            if (p != EventPriority.MONITOR && event instanceof org.bukkit.event.Cancellable c) {
                cancel(c.isCancelled());
            }
        }
    }

    static final class MenuOpen extends Menu {
        private final VPlayer player;
        private final VInventoryView view;

        MenuOpen(MemorySegment e, VPlayer player, VInventoryView view) {
            super(e, new InventoryOpenEvent(blockView(player, e, view)));
            this.player = player;
            this.view = view;
            view.window = e.get(JAVA_INT, SoulEvents.MenuEvent.container);
            player.closedWindow = 0;
        }

        static MenuOpen of(MemorySegment e) {
            VPlayer player = Layer.server.players.get(uuid(e, SoulEvents.MenuEvent.player));
            if (player == null) {
                return null;
            }
            if (player.openingMenu || layerOpened(player, e) == 1) {
                // The core's own event of a menu the layer opened and announced already.
                return null;
            }
            if (!NativeProps.hasEvents43()
                    && e.get(java.lang.foreign.ValueLayout.JAVA_BYTE, SoulEvents.MenuEvent.has_pos) != 0
                    && !MenuLocks.opens(player, block((VWorld) player.getWorld(), pos(e, SoulEvents.MenuEvent.pos)))) {
                e.set(JAVA_INT, SoulCore.EventHeader.cancelled, 1);
                return null;
            }
            if (NmsMode.running()) {
                // Paper: the menu that is open closes before the new one's event.
                NmsMode.closePluginMenu(player.getUniqueId(), InventoryCloseEvent.Reason.OPEN_NEW);
            }
            return new MenuOpen(e, player, menuView(player, e));
        }

        @Override
        void done() {
            if (cancelled()) {
                return;
            }
            if (view.top instanceof VCustomInventory c && player.pendingView == view) {
                return;
            }
            player.openView = view;
        }
    }

    static final class MenuClose extends Menu {
        private final VPlayer player;
        private final VInventoryView view;

        MenuClose(MemorySegment e, VPlayer player, VInventoryView view, InventoryCloseEvent.Reason reason) {
            super(
                    e,
                    new InventoryCloseEvent(blockView(player, e, view, true), reason),
                    changes(view, e.get(JAVA_INT, SoulEvents.MenuEvent.flags)));
            this.player = player;
            this.view = view;
        }

        static MenuClose of(MemorySegment e) {
            VPlayer player = Layer.server.players.get(uuid(e, SoulEvents.MenuEvent.player));
            if (player == null) {
                return null;
            }
            InventoryCloseEvent.Reason reason = player.closeReason != null
                    ? player.closeReason
                    : reason(player, e.get(JAVA_INT, SoulEvents.MenuEvent.flags));
            if (e.get(JAVA_INT, SoulEvents.MenuEvent.container) == 0) {
                // The player closed its own inventory (events 1.11).
                return player.openView != null || !(player.getOpenInventory() instanceof VInventoryView own)
                        ? null
                        : new MenuClose(e, player, own, reason);
            }
            int window = e.get(JAVA_INT, SoulEvents.MenuEvent.container);
            if (window == player.closedWindow) {
                // The layer fired its close already.
                player.closedWindow = 0;
                return null;
            }
            if (layerOpened(player, e) == -1 || player.openView != null && player.openView == player.closeAnnounced) {
                // The core closing the menu the layer replaced: the layer fired its close already.
                return null;
            }
            player.closeFired = player.closeReason != null;
            return new MenuClose(e, player, menuView(player, e), reason);
        }

        /** Why the server closed the menu, from the {@code menu_flag} bits. */
        private static InventoryCloseEvent.Reason reason(VPlayer player, int flags) {
            if ((flags & PaperEvents.MENU_CLIENT) != 0) return InventoryCloseEvent.Reason.PLAYER;
            if ((flags & PaperEvents.MENU_REPLACED) != 0) return InventoryCloseEvent.Reason.OPEN_NEW;
            if ((flags & (PaperEvents.MENU_UNUSABLE | PaperEvents.MENU_PLAYER_LEFT)) != 0
                    && player.isDead()
                    && (player.openView == null || !player.openView.openedDead)) {
                return InventoryCloseEvent.Reason.DEATH;
            }
            if ((flags & PaperEvents.MENU_UNUSABLE) != 0) {
                // Another player's inventory: that player left the world.
                boolean left = player.openView != null
                        && player.openView.top instanceof VPlayerInventory top
                        && top != player.getInventory();
                return left ? InventoryCloseEvent.Reason.UNLOADED : InventoryCloseEvent.Reason.CANT_USE;
            }
            if ((flags & PaperEvents.MENU_WORLD_LEFT) != 0) return InventoryCloseEvent.Reason.UNLOADED;
            // Paper closes the menu of a player that left as one it can no longer use.
            if ((flags & PaperEvents.MENU_PLAYER_LEFT) != 0) return InventoryCloseEvent.Reason.CANT_USE;
            return InventoryCloseEvent.Reason.UNKNOWN;
        }

        @Override
        void done() {
            // As on Paper, a menu a handler opened meanwhile closes with it, without another event.
            if (player.openView == view || !super.holds) {
                player.menuClosed();
            }
        }
    }

    static final class Click extends Menu {
        private final VPlayer player;
        private final VInventoryView view;

        Click(MemorySegment e, VPlayer player, VInventoryView view, InventoryClickEvent event) {
            super(e, event, changes(view, e.get(JAVA_INT, SoulEvents.ClickEvent.flags)));
            this.player = player;
            this.view = view;
        }

        static Click of(MemorySegment e) {
            VPlayer player = Layer.server.players.get(uuid(e, SoulEvents.ClickEvent.player));
            if (player == null) {
                return null;
            }
            VInventoryView view = view(
                    player, str(e, SoulEvents.ClickEvent.menu_type), e.get(JAVA_INT, SoulEvents.ClickEvent.flags), "");
            int slot = e.get(JAVA_INT, SoulEvents.ClickEvent.slot);
            int button = e.get(JAVA_INT, SoulEvents.ClickEvent.button);
            int click = e.get(JAVA_INT, SoulEvents.ClickEvent.click);
            ClickType type = MenuClicks.type(click, button, slot);
            ItemStack cursor = stack(e, SoulEvents.ClickEvent.cursor);
            ItemStack current = slot < 0 ? null : stack(e, SoulEvents.ClickEvent.item);
            InventoryType.SlotType slotType = view.getSlotType(slot);
            InventoryAction action = MenuClicks.told(e, SoulEvents.ClickEvent.action);
            if (action == null) {
                action = view.crafterResult(slot) || swapsNothing(player, type, current, button)
                        ? InventoryAction.NOTHING
                        : MenuClicks.action(click, button, slot, current, cursor);
            }
            // The result slot of a smithing or cartography table: Paper's special click events.
            InventoryClickEvent event = MenuEvents.click(view, slotType, slot, type, action, button, current);
            if (event == null) {
                return null;
            }
            if (slot < 0) {
                event.setCurrentItem(current);
            }
            return new Click(e, player, view, event);
        }

        /** Whether a number or off hand key was pressed over an empty slot with nothing in the key's slot. */
        private static boolean swapsNothing(VPlayer player, ClickType type, ItemStack current, int key) {
            if (type != ClickType.NUMBER_KEY && type != ClickType.SWAP_OFFHAND) return false;
            if (current != null && !current.isEmpty()) return false;
            ItemStack held = player.getInventory().getItem(key);
            return held == null || held.isEmpty();
        }
    }

    static final class Drag extends Menu {
        private final VPlayer player;
        /** What stays on the cursor; null before events 1.53. */
        private final Shared<ItemStack> back;
        /** The player's cursor while the event runs: Paper puts the rest there first and the event's afterwards. */
        private ItemStack live;

        Drag(MemorySegment e, VPlayer player, InventoryDragEvent event) {
            super(e, event);
            this.player = player;
            ItemStack rest = event.getCursor();
            live = rest == null ? ItemStack.empty() : rest.clone();
            back = NativeProps.hasEvents53()
                    ? share(Shared.stack(e, SoulEvents.DragEvent.rest, event::getCursor, event::setCursor, rest))
                    : null;
        }

        @Override
        void stage(EventPriority p) {
            ItemStack outer = player.dragCursor;
            player.dragCursor = live;
            try {
                super.stage(p);
            } finally {
                live = player.dragCursor;
                player.dragCursor = outer;
            }
            if (back != null) back.write();
        }

        static Drag of(MemorySegment e) {
            VPlayer player = Layer.server.players.get(uuid(e, SoulEvents.DragEvent.player));
            if (player == null || !Events.listens(InventoryDragEvent.class)) {
                return null;
            }
            VInventoryView view = view(
                    player, str(e, SoulEvents.DragEvent.menu_type), e.get(JAVA_INT, SoulEvents.DragEvent.flags), "");
            ItemStack cursor = stack(e, SoulEvents.DragEvent.cursor);
            Map<Integer, ItemStack> slots = new LinkedHashMap<>();
            int n = count(e, SoulEvents.DragEvent.slots);
            MemorySegment list = items(e, SoulEvents.DragEvent.slots, JAVA_INT.byteSize());
            int type = e.get(JAVA_INT, SoulEvents.DragEvent.drag);
            if (NativeProps.hasEvents53()) {
                MemorySegment results = items(e, SoulEvents.DragEvent.results, JAVA_LONG.byteSize());
                for (int i = 0; i < n; i++) {
                    slots.put(
                            list.getAtIndex(JAVA_INT, i),
                            VItemStack.fromSnbt(Api.snbt(results.getAtIndex(JAVA_LONG, i))));
                }
                return of(e, player, view, stack(e, SoulEvents.DragEvent.rest), cursor, type, slots);
            }
            int each = n == 0
                    ? 0
                    : type == SoulEvents.DRAG_TYPE_ONE_EACH
                            ? 1
                            : type == SoulEvents.DRAG_TYPE_CLONE
                                    ? cursor.getMaxStackSize()
                                    : Math.max(1, cursor.getAmount() / n);
            for (int i = 0; i < n; i++) {
                ItemStack s = cursor.clone();
                s.setAmount(each);
                slots.put(list.getAtIndex(JAVA_INT, i), s);
            }
            ItemStack left = cursor.clone();
            left.setAmount(
                    Math.max(0, cursor.getAmount() - (type == SoulEvents.DRAG_TYPE_CLONE ? 0 : each * slots.size())));
            return of(e, player, view, left, cursor, type, slots);
        }

        private static Drag of(
                MemorySegment e,
                VPlayer player,
                VInventoryView view,
                ItemStack left,
                ItemStack cursor,
                int type,
                Map<Integer, ItemStack> slots) {
            return new Drag(
                    e,
                    player,
                    new InventoryDragEvent(
                            view,
                            left.isEmpty() ? ItemStack.empty() : left,
                            cursor,
                            type == SoulEvents.DRAG_TYPE_ONE_EACH,
                            slots));
        }
    }
}

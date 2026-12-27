// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;

import java.lang.foreign.MemorySegment;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import net.kyori.adventure.text.Component;
import org.bukkit.inventory.PlayerInventory;
import org.openbukkit.abi.*;
import org.openbukkit.jvm.Native;

/** A player's menus: the open view, opening and closing menus, the cursor and the ender chest. */
public abstract class VPlayerMenus extends VPlayerProps {
    protected VPlayerMenus(VWorld world, UUID uuid) {
        super(world, uuid);
    }

    private final AtomicReference<PlayerInventory> inventory = new AtomicReference<>();

    // ----- Menus

    /** The menu the player has open (null: its own inventory), and one being opened by a plugin. */
    VInventoryView openView;
    /** A block inventory is already viewed during its open event and still viewed during close. */
    VInventory eventTop;
    /** The cursor while a drag event of this player runs; null outside of one. */
    org.bukkit.inventory.ItemStack dragCursor;
    /** The view whose {@code InventoryOpenEvent} the layer fires before the server has its menu; null outside it. */
    VInventoryView eventView;

    /** Why a plugin closes the menu while the core closes it ({@code InventoryCloseEvent.getReason}). */
    org.bukkit.event.inventory.InventoryCloseEvent.Reason closeReason;

    /** The core's close event of a plugin's close came (nested) and was fired. */
    boolean closeFired;

    /** The stack in hand of the throw about to launch a projectile ({@code PlayerLaunchProjectileEvent}). */
    org.bukkit.inventory.ItemStack launchStack;
    /** True while the layer opens a plugin menu: the core's close and open events of it are the layer's. */
    boolean openingMenu;

    VInventoryView pendingView;

    /** The item in a slot of the open menu. */
    VItemStack menuSlot(int slot) {
        requireSession();
        var s = Native.scratch();
        MemorySegment out = s.alloc(8);
        MenuStates.checkInventory(
                SoulInventories.menu_slot(Ctx.current(), s.uuid(uuid), slot, out), "InventoryView.getItem");
        String snbt = Api.takeInventory(out.get(JAVA_LONG, 0));
        return VItemStack.fromSnbt(snbt.isEmpty() ? "{}" : snbt);
    }

    void sendMenuSlot(int slot, VItemStack stack) {
        requireSession();
        try (StackHandles handles = new StackHandles(1, Api::inventoryStack)) {
            long handle = handles.of(stack);
            var s = Native.scratch();
            MenuStates.checkInventory(
                    SoulInventories.set_menu_slot(Ctx.current(), s.uuid(uuid), slot, handle), "InventoryView.setItem");
        }
    }

    /**
     * Paper's {@code containerMenu.broadcastChanges()}: the changed inventory slots fire their events now. Where the
     * server cannot (inside an event, an older server) the player's next tick reports them.
     */
    void broadcastChanges() {
        try {
            SoulInventories.broadcast_changes(Ctx.current(), Native.scratch().uuid(uuid));
        } catch (UnsupportedOperationException e) {
            // an older server: the next tick reports the changes
        }
    }

    /** Runs a menu write now; inside an event where the server refuses it, after the event. */
    // ReturnValueIgnored: the write is retried for its effect; a status after the event has no caller to go to.
    @SuppressWarnings("ReturnValueIgnored")
    private void atOnceOrAfter(java.util.function.IntSupplier write) {
        int status = write.getAsInt();
        if (status == SoulCore.STATUS_WRONG_OWNER && Events.depth > 0) {
            VInventoryView view = openView;
            long session = view == null ? 0 : view.session;
            Layer.server.scheduler.onWorld(worldId(), () -> {
                if (openView == view && (view == null || view.session == session)) write.getAsInt();
            });
        }
    }

    private VInventoryView ownView;

    /** The player's own inventory as a view: as on Paper always the same one. */
    VInventoryView ownView() {
        if (ownView == null) {
            ownView = VInventoryView.create(
                    (VPlayer) this,
                    VMenuInventory.create((VPlayer) this, "minecraft:inventory"),
                    Component.translatable("container.crafting"));
        }
        return ownView;
    }

    @Override
    public org.bukkit.inventory.InventoryView getOpenInventory() {
        if (NmsMode.running()) {
            org.bukkit.inventory.InventoryView plugin = NmsMode.pluginMenuView(uuid);
            if (plugin != null) {
                return plugin;
            }
        }
        return openView != null ? openView : ownView();
    }

    @Override
    public org.bukkit.inventory.InventoryView openInventory(org.bukkit.inventory.Inventory inventory) {
        PaperRefusals.syncEvent("InventoryOpenEvent");
        if (NmsMode.running() && inventory instanceof VMojangInventory mojang) {
            return NmsMode.openMenu((VPlayer) this, mojang);
        }
        if (inventory instanceof VCustomInventory custom) {
            VInventoryView view = VInventoryView.create((VPlayer) this, custom, custom.title);
            return opened(view);
        }
        if (inventory instanceof VMenuInventory menu
                && menu.player == this
                && openView != null
                && openView.top == menu) {
            return openView;
        }
        if (inventory instanceof VInventory top && liveMenu(top) != null) {
            VInventoryView view = VInventoryView.create((VPlayer) this, top, liveTitle(top));
            return opened(view);
        }
        if (!(inventory instanceof VInventory)) throw new ClassCastException("Inventory has no server container");
        // As Paper: an inventory whose type has no menu (a jukebox, a decorated pot) opens nothing.
        if (!(inventory instanceof VMountInventory) && VInventoryView.menuTypeOf(inventory) == null) return null;
        if (inventory instanceof VMobInventory mob
                && mob.containerEntity() == null
                && (inventory.getSize() % 9 != 0 || inventory.getSize() > 54)) {
            // Paper shows a mob's own inventory as a chest of its size, which only rows of nine fit.
            throw new IllegalArgumentException("Unsupported custom inventory size " + inventory.getSize());
        }
        // Another player's own menu, a chest half that is gone, a mount in another world or a server
        // without entity menus: nothing opens.
        return null;
    }

    /** The entity whose own menu shows this inventory, or null. */
    private static org.bukkit.entity.Entity menuEntity(VInventory top) {
        if (top instanceof VMountInventory mount) return mount.mount;
        return top instanceof VMobInventory mob ? mob.containerEntity() : null;
    }

    private static boolean sameEntity(VInventory top, org.bukkit.entity.Entity entity) {
        return menuEntity(top) instanceof org.bukkit.entity.Entity e
                && e.getUniqueId().equals(entity.getUniqueId());
    }

    /** The players with the menu of an entity's inventory open (or being opened). */
    static java.util.List<org.bukkit.entity.HumanEntity> entityViewers(VInventory inventory) {
        org.bukkit.entity.Entity entity = menuEntity(inventory);
        if (entity == null) return java.util.List.of();
        java.util.List<org.bukkit.entity.HumanEntity> out = new java.util.ArrayList<>();
        for (VPlayer player : Layer.server.players.values()) {
            VInventoryView view = player.openView;
            if (sameEntity(player.eventTop, entity) || view != null && sameEntity(view.top, entity)) out.add(player);
        }
        return out;
    }

    private static Component customTitle(org.bukkit.inventory.Inventory inventory) {
        return inventory.getHolder() instanceof org.bukkit.Nameable named ? named.customName() : null;
    }

    static Component liveTitle(VInventory top) {
        if (menuEntity(top) instanceof org.bukkit.entity.Entity entity) {
            Component name = entity.customName();
            return name != null ? name : Component.translatable(entity.getType().translationKey());
        }
        if (top instanceof VContainerState.VDoubleChest chest) {
            Component name = customTitle(chest.getLeftSide());
            if (name == null) name = customTitle(chest.getRightSide());
            return name != null ? name : Component.translatable("container.chestDouble");
        }
        Component name = customTitle(top);
        if (name != null) return name;
        if (top instanceof VBlockInventory block) {
            if (block.live())
                return MenuLocks.containerName(block.getLocation().getBlock().getType());
            if (block.menuType() != null) return MenuLocks.containerName(top.getType());
        }
        return top.getType().defaultTitle();
    }

    final String liveMenu(VInventory top) {
        if (top instanceof VPlayerInventory) return "minecraft:generic_9x4";
        if (top instanceof VEnderChest) {
            return "minecraft:ender_chest";
        }
        if (top instanceof VContainerState.VDoubleChest chest) {
            try {
                return ((VBlockInventory) chest.getLeftSide()).live() && ((VBlockInventory) chest.getRightSide()).live()
                        ? "minecraft:generic_9x6"
                        : null;
            } catch (IllegalStateException replaced) {
                return null;
            }
        }
        if (menuEntity(top) instanceof org.bukkit.entity.Entity entity) {
            // The server opens the entity's own menu; the name is only the type the view reports. A
            // container entity's opens in another world too, a mount's not: a client shows a mount's
            // screen only for an entity it tracks.
            if (SoulMenuTargets.hostMinor() < 1 || !VEntityBase.there(entity)) return null;
            if (!(top instanceof VMountInventory))
                return VCustomInventory.menuType(top.getType().name(), top.getSize());
            return entity.getWorld() == getWorld() ? "minecraft:mount" : null;
        }
        return top instanceof VBlockInventory block ? block.menuType() : null;
    }

    @Override
    public void openInventory(org.bukkit.inventory.InventoryView view) {
        if (view == null) {
            return;
        }
        if (!equals(view.getPlayer())) {
            throw new IllegalArgumentException("InventoryView must belong to the opening player");
        }
        PaperRefusals.syncEvent("InventoryOpenEvent");
        org.bukkit.event.inventory.InventoryType top = view.getTopInventory().getType();
        if (top == org.bukkit.event.inventory.InventoryType.CRAFTING
                || top == org.bukkit.event.inventory.InventoryType.CREATIVE) {
            // The player's own inventory: what was open closes, as when the client opens its inventory.
            closeInventory();
            return;
        }
        if (view instanceof VInventoryView v
                && v.player == this
                && (v.top instanceof VCustomInventory
                        || liveMenu(v.top) != null
                        || v.top instanceof VMenuInventory m
                                && (m.bound != null
                                        || m.trader != null
                                        || m.merchant != null
                                        || VMenuTypes.pluginWorkstation(v)
                                        || m.getType() == org.bukkit.event.inventory.InventoryType.BEACON))) {
            openView(v);
        } else if (view.getTopInventory() instanceof VInventory inv
                && (inv instanceof VCustomInventory || liveMenu(inv) != null)) {
            openView(VInventoryView.create((VPlayer) this, inv, view.title()));
        } else {
            openInventory(view.getTopInventory());
        }
    }

    private boolean bindView(VInventoryView view) {
        VCustomInventory custom = view.top instanceof VCustomInventory c
                ? c.store()
                : view.top instanceof VBlockInventory b ? b.backing() : null;
        view.backing = custom;
        if (custom != null && view.target != null) {
            if (view.checkReachable) return false;
            view.target = null;
            view.session = 0;
            view.remote = false;
        }
        if (view.target == null && custom == null && SoulMenuTargets.available())
            view.target = VMenuTarget.capture(view.top);
        if (view.target == null
                && custom == null
                && (view.top instanceof VBlockInventory block && block.world != getWorld()
                        || view.top instanceof VContainerState.VDoubleChest chest
                                && chest.getLocation().getWorld() != getWorld()
                        || view.top instanceof VMenuInventory station
                                && station.bound != null
                                && station.bound.getWorld() != getWorld())) return false;
        if (view.target == null
                && (view.top instanceof VPlayerInventory
                        || view.top instanceof VEnderChest e && e.getHolder() != this
                        || view.top instanceof VMenuInventory m && m.trader != null
                        || menuEntity(view.top) != null)) return false;
        if (view.target != null) view.target.reserve(view);
        if (view.fallback != null
                && view.target != null
                && (view.fallback[0].block.identity() != view.target.first()
                        || view.fallback.length == 2 && view.fallback[1].block.identity() != view.target.second()))
            return false;
        return true;
    }

    /** Opens the view and answers as Paper: null where nothing changed, else what is open now. */
    private org.bukkit.inventory.InventoryView opened(VInventoryView view) {
        VInventoryView before = openView;
        openView(view);
        if (view.scheduled || openView == view) return view;
        return openView == before ? null : getOpenInventory();
    }

    private void openView(VInventoryView view) {
        VInventoryView requestedFrom = openView;
        long expected = requestedFrom == null ? 0 : requestedFrom.session;
        Runnable open = () -> {
            if (openView != requestedFrom || requestedFrom != null && expected != requestedFrom.session) return;
            view.scheduled = false;
            if (openView == view && !closeForNew(view)) return;
            if (!bindView(view)) return;
            if (view.target != null && view.backing == null && !view.target.prepare(view, menuType(view))) return;
            MenuEvents.buildCrafter(view);
            if (openView != null && !closeForNew(view)) return;
            VCustomInventory custom = view.backing;
            VInventoryView old = openView;
            long oldSession = old == null ? 0 : old.session;
            var opening = new org.bukkit.event.inventory.InventoryOpenEvent(view);
            boolean viewing = custom != null && custom.viewers.contains(this);
            if (custom != null && !viewing) custom.viewers.add(this);
            VInventory before = eventTop;
            VInventoryView beforeView = eventView;
            eventTop = view.top;
            eventView = view;
            try {
                Layer.server.pluginManager.fire(opening);
            } finally {
                eventTop = before;
                eventView = beforeView;
                if (custom != null && !viewing && (openView == null || openView.backing != custom))
                    custom.viewerLeft(this);
            }
            if (opening.isCancelled() || openView != old || old != null && old.session != oldSession) return;
            if (view instanceof VMenuViews.Merchants trades && trades.merchant != null) {
                var current = trades.merchant.getTrader();
                if (current != null) {
                    if (view.directTrade) return;
                    current.closeInventory();
                    if (trades.merchant.isTrading()
                            || current != this && openView != old
                            || current == this && openView != null) return;
                }
            }
            show(view, custom, false);
        };
        var context = WorldEvents.contextWorld();
        if (Events.inMenuEvent
                || context != null
                        && (context.id != worldId()
                                || differentWorld(view)
                                || requestedFrom != null && requestedFrom.remote)) {
            view.scheduled = true;
            Layer.server.scheduler.onMain(open);
            holdPackets();
        } else {
            open.run();
        }
    }

    /**
     * As Paper: the open menu closes with its event before the next one asks {@code InventoryOpenEvent}, so
     * also when that is cancelled. A dead player's open menu gives way without an event, unless the next
     * one is of the same merchant. False when it stays open (its close handler opened another one).
     */
    private boolean closeForNew(VInventoryView next) {
        VInventoryView old = openView;
        if (NmsMode.running()) {
            NmsMode.dropPluginMenu(uuid, org.bukkit.event.inventory.InventoryCloseEvent.Reason.OPEN_NEW, isDead());
        }
        Object merchant = merchant(old);
        closesQuietly = isDead() && (merchant == null || !merchant.equals(merchant(next)));
        if (closesQuietly) closeAnnounced = old;
        try {
            closeInventory(org.bukkit.event.inventory.InventoryCloseEvent.Reason.OPEN_NEW);
        } finally {
            closesQuietly = false;
        }
        if (openView == null) return true;
        if (openView != old || deferredClose != old) return false;
        // It closes right after the running world step: its event comes now.
        if (closeAnnounced != old) {
            closeAnnounced = old;
            Layer.server.pluginManager.fire(new org.bukkit.event.inventory.InventoryCloseEvent(
                    MenuStates.closingView((VPlayer) this, old),
                    org.bukkit.event.inventory.InventoryCloseEvent.Reason.OPEN_NEW));
        }
        return openView == old;
    }

    /** Whether the open menu closes without the events of its closing (its result and close events). */
    boolean closesQuietly;

    /** Who trades in the view: a villager or a plugin's merchant; null for other menus. */
    private static Object merchant(VInventoryView view) {
        if (!(view.top instanceof VMenuInventory m)) return null;
        return m.trader != null ? m.trader : m.merchant;
    }

    /** The open view whose close event came already, before the running world step let it close. */
    VInventoryView closeAnnounced;
    /** The container id of a closed menu whose close event the layer fired in the server's place; 0 for none. */
    int closedWindow;
    /** The view that opens once the running event is over ({@link #deferOpen}). */
    private VInventoryView deferredOpen;
    /**
     * The main inventory slots as the slot events of {@link #deferredOpen} told them ({@link
     * PlayerMenuEvents#tellSlots}); null without one.
     */
    org.bukkit.inventory.ItemStack[] toldSlots;

    /** The menu as plugins see it open: also one that shows right after the running world step. */
    VInventoryView shownView() {
        if (deferredOpen != null) return deferredOpen;
        return openView != null ? openView : ownView();
    }

    /** The view a running event closed; it closes once the event is over. */
    private VInventoryView deferredClose;

    /**
     * An event of a running world step lends its world without the menus: a menu opened inside it (a
     * click with an item) shows right after the step. As on Paper, the last one opened counts, and one
     * the action itself opened after the event (the chest clicked at) stays.
     */
    private void deferOpen(VInventoryView view, VCustomInventory custom) {
        VInventoryView old = openView;
        view.scheduled = true;
        deferredOpen = view;
        Layer.server.scheduler.betweenTicks(() -> {
            view.scheduled = false;
            if (deferredOpen != null && deferredOpen != view) return;
            boolean opens = deferredOpen == view && isOnline() && (openView == null || openView == old);
            deferredOpen = null;
            try {
                if (opens) show(view, custom, true);
            } finally {
                toldSlots = null;
            }
        });
        PlayerMenuEvents.tellSlots((VPlayer) this, view);
    }

    /** Shows a view whose open event passed; {@code retry}: after the event that could not show it. */
    private void show(VInventoryView view, VCustomInventory custom, boolean retry) {
        if (NmsMode.running()) {
            NmsMode.dropPluginMenu(uuid, org.bukkit.event.inventory.InventoryCloseEvent.Reason.OPEN_NEW, isDead());
        }
        if (openView != null) {
            closeInventory(org.bukkit.event.inventory.InventoryCloseEvent.Reason.OPEN_NEW);
            if (openView != null) {
                if (deferredClose == openView && !retry) deferOpen(view, custom);
                return;
            }
        }
        // Serialising the title may use the scratch arena itself: build every text before it.
        String menuType = custom != null ? custom.menuType() : menuType(view);
        if (menuType == null) {
            return;
        }
        String title = Texts.json(view.title);
        boolean placeless = custom != null && custom.placeless();
        long container = custom != null && !placeless ? custom.container() : 0;
        if (custom != null && !placeless && container == 0) {
            Native.log(SoulCore.LOG_LEVEL_WARN, "Could not make the menu's container for " + name);
            return;
        }
        if (custom != null) custom.viewers.add(this);
        String offers = view.top instanceof VMenuInventory merchant && merchant.merchant != null
                ? merchant.merchant.offersSnbt()
                : null;
        var s = Native.scratch();
        MemorySegment spec = s.alloc(SoulInventories.MenuSpec.SIZE);
        spec.fill((byte) 0);
        spec.set(JAVA_INT, SoulInventories.MenuSpec.size, (int) SoulInventories.MenuSpec.SIZE);
        MemorySegment.copy(s.str(menuType), 0, spec, SoulInventories.MenuSpec.menu_type, SoulCore.Str.SIZE);
        MemorySegment.copy(EntityApi.json(s, title), 0, spec, SoulInventories.MenuSpec.title, SoulCore.Text.SIZE);
        MemorySegment.copy(
                s.items(s.alloc(SoulInventories.SlotItem.SIZE), 0),
                0,
                spec,
                SoulInventories.MenuSpec.items,
                SoulCore.Items.SIZE);
        spec.set(JAVA_LONG, SoulInventories.MenuSpec.container, container);
        spec.set(JAVA_INT, SoulInventories.MenuSpec.placeless, placeless ? 1 : 0);
        org.bukkit.Location at = switch (view.top) {
            case VMenuInventory m -> m.bound;
            case VContainerState.VDoubleChest chest -> chest.getLeftSide().getLocation();
            case VBlockInventory block -> custom == null && block.live() ? block.getLocation() : null;
            default -> null;
        };
        if (at != null || view.top instanceof VEnderChest) {
            spec.set(JAVA_INT, SoulInventories.MenuSpec.bound, 1);
        }
        if (at != null) {
            spec.set(JAVA_INT, SoulInventories.MenuSpec.block + SoulCore.BlockPos.x, at.getBlockX());
            spec.set(JAVA_INT, SoulInventories.MenuSpec.block + SoulCore.BlockPos.y, at.getBlockY());
            spec.set(JAVA_INT, SoulInventories.MenuSpec.block + SoulCore.BlockPos.z, at.getBlockZ());
        }
        if (offers != null) {
            MemorySegment.copy(s.str(offers), 0, spec, SoulInventories.MenuSpec.offers, SoulCore.Str.SIZE);
        }
        pendingView = view;

        MemorySegment windowId = s.alloc(4);
        int status;
        openingMenu = true;
        try {
            status = view.target != null
                    ? view.target.open(view, menuType, title, windowId)
                    : SoulInventories.open_menu(Ctx.current(), s.uuid(uuid), spec, windowId);
        } finally {
            openingMenu = false;
        }
        if (status == SoulCore.STATUS_OK
                && view.top instanceof VCustomInventory made
                && made.type == org.bukkit.event.inventory.InventoryType.LECTERN) {
            Events.need(SoulEvents.EVENT_LECTERN_TAKE);
            Events.need(SoulEvents.EVENT_LECTERN_PAGE);
        }
        if (status == SoulCore.STATUS_OK && pendingView == view) {
            view.containerId = windowId.get(JAVA_INT, 0);
            view.window = view.containerId;
            closedWindow = 0;
            if (view.top instanceof VMenuInventory again) again.closed = false;
            openView = view;
            view.openedDead = isDead();
            view.watchValidator();
            if (!VMenuTarget.attach(view)) {
                pendingView = null;
                closeInventory();
                return;
            }
            if (view.top instanceof VMenuInventory m) m.installInputs();
            if (view instanceof VMenuViews.Typed typed) typed.syncMachine(true);
            if (view.top instanceof VMenuInventory m && m.merchant != null) m.merchant.trader = (VPlayer) this;
            pendingView = null;
            // The slots the menu shows of the player's inventory, now that it is the open one.
            if (Events.listens(io.papermc.paper.event.player.PlayerInventorySlotChangeEvent.class)) broadcastChanges();
        } else {
            if (status == SoulCore.STATUS_WRONG_OWNER && Events.depth > 0 && !retry) {
                deferOpen(view, custom);
            } else if (status != SoulCore.STATUS_OK) {
                Native.log(SoulCore.LOG_LEVEL_WARN, "Could not open a menu for " + name + " (status " + status + ")");
            }
            if (custom != null) {
                custom.viewerLeft(this);
            }
        }
        pendingView = null;
    }

    /** The menu type of a view of the server's own slots. */
    private String menuType(VInventoryView view) {
        return view.top instanceof VMenuInventory m ? m.menuType : liveMenu(view.top);
    }

    private boolean differentWorld(VInventoryView view) {
        if (view.target != null) return (int) view.target.world() != worldId();
        return switch (view.top) {
            case VBlockInventory b -> b.live() && b.world.id != worldId();
            case VContainerState.VDoubleChest chest -> chest.getLocation().getWorld() != getWorld();
            case VPlayerInventory p -> p.getHolder().getWorld() != getWorld();
            case VEnderChest e -> ((VPlayer) e.getHolder()).worldId() != worldId();
            case VMenuInventory m ->
                m.trader != null && m.trader.getWorld() != getWorld()
                        || m.bound != null && m.bound.getWorld() != getWorld();
            default -> false;
        };
    }

    /** The player left: nobody looks at its inventory, and a menu a handler of the quit opened closes. */
    void closeLeft() {
        ((VPlayerInventory) getInventory()).closeViews();
        if (openView == null) return;
        // The core gives back what the menu holds, without an event.
        Layer.server.pluginManager.fire(new org.bukkit.event.inventory.InventoryCloseEvent(
                openView, org.bukkit.event.inventory.InventoryCloseEvent.Reason.UNLOADED));
        menuClosed();
    }

    /** The open menu closed (its event, or the player left). */
    void menuClosed() {
        menuClosed(false);
    }

    private void menuClosed(boolean refreshed) {
        VInventoryView view = openView;
        if (view instanceof VMenuViews.Typed typed) typed.syncMachine(false);
        if (view != null && view.top instanceof VMenuInventory m && m.merchant != null && m.merchant.trader == this) {
            m.merchant.closed(refreshed);
        }
        if (view != null && view.top instanceof VMenuInventory menu) menu.closed = true;
        // Nobody looks at it any more, also for the rest of the event it closed in.
        eventTop = null;
        openView = null;
        closeAnnounced = null;
        if (view != null && view.backing != null) {
            view.backing.viewerLeft(this);
        }
    }

    @Override
    public void closeInventory(org.bukkit.event.inventory.InventoryCloseEvent.Reason reason) {
        PaperRefusals.syncEvent("InventoryCloseEvent");
        VInventoryView requested = openView;
        long session = requested == null ? 0 : requested.session;
        // A menu the running event opened and closes again never shows.
        if (reason != org.bukkit.event.inventory.InventoryCloseEvent.Reason.OPEN_NEW) deferredOpen = null;
        Runnable close = () -> {
            if (openView != requested || requested != null && requested.session != session) return;
            if (NmsMode.running() && NmsMode.closePluginMenu(uuid, reason)) {
                return;
            }
            VInventoryView told = openView;
            if (told == null || told != closeAnnounced && Events.depth > 0) {
                // The core tells no close of the player's own inventory, and none to a plugin whose handler
                // runs: the event comes here, as on Paper before the close.
                Layer.server.pluginManager.fire(new org.bukkit.event.inventory.InventoryCloseEvent(
                        told != null ? MenuStates.closingView((VPlayer) this, told) : getOpenInventory(), reason));
                // What is open now closes: the menu a handler opened meanwhile, without another event.
                if (told != null && openView == null) return;
                closeAnnounced = openView;
            }
            VInventoryView view = openView;
            long shown = view == null ? 0 : view.session;
            if (view != null && view.top instanceof VMenuInventory m && m.merchant != null) {
                // The trades' uses, read while the menu is still open.
                m.merchant.refresh();
            }
            closeReason = reason;
            closeFired = false;
            try {
                if (shown != 0) {
                    var scratch = Native.scratch();
                    var closed = scratch.alloc(4);
                    int status = view.remote
                            ? SoulMenuTargets.close_remote(Ctx.current(), scratch.uuid(uuid), shown, closed)
                            : SoulMenuTargets.close_target(Ctx.current(), scratch.uuid(uuid), shown, closed);
                    if (status == SoulCore.STATUS_WRONG_OWNER && Events.depth > 0) closeAfterEvent(view, reason);
                    if (status != SoulCore.STATUS_OK) return;
                    if (closed.get(JAVA_INT, 0) == 0) {
                        // The server closed it itself after its event was told.
                        if (openView == closeAnnounced) menuClosed(true);
                        return;
                    }
                } else {
                    int status = SoulInventories.close_menu(
                            Ctx.current(), Native.scratch().uuid(uuid));
                    if (view != null && status == SoulCore.STATUS_WRONG_OWNER && Events.depth > 0) {
                        closeAfterEvent(view, reason);
                        return;
                    }
                    // The server may close it only after the running step: its event comes now, not then.
                    if (view != null && !closeFired && Events.depth > 0) closedWindow = view.window;
                }
            } finally {
                closeReason = null;
            }
            // Where the core's close event re-entered this plugin call it was dropped: fire it here.
            if (!closeFired && view != null && view != closeAnnounced) {
                Layer.server.pluginManager.fire(new org.bukkit.event.inventory.InventoryCloseEvent(
                        MenuStates.closingView((VPlayer) this, view), reason));
            }
            if (openView == view) {
                menuClosed(true);
            }
        };
        boolean elsewhere = requested != null && requested.remote && WorldEvents.contextWorld() != null;
        if (elsewhere && !Events.inMenuEvent && closeAnnounced != requested) {
            // The server closes a menu of another world's slots after the running step: its event comes now, as on
            // Paper, while a player that leaves still has the inventory shown.
            closeAnnounced = requested;
            Layer.server.pluginManager.fire(new org.bukkit.event.inventory.InventoryCloseEvent(requested, reason));
        }
        if (Events.inMenuEvent || elsewhere) {
            Layer.server.scheduler.onMain(close);
            holdPackets();
        } else {
            close.run();
        }
    }

    /**
     * A menu event opens or closes a menu right after it: a task of the player's world due at
     * once makes the server handle the player's further packets in the next tick, so that later
     * clicks no longer meet the old menu.
     */
    private void holdPackets() {
        if (Events.inMenuEvent) Layer.server.scheduler.onWorld(worldId(), () -> {});
    }

    /** {@link #closeInventory} of an event whose world step cannot close menus: right after it. */
    private void closeAfterEvent(VInventoryView view, org.bukkit.event.inventory.InventoryCloseEvent.Reason reason) {
        if (deferredClose == view) return;
        deferredClose = view;
        Layer.server.scheduler.betweenTicks(() -> {
            deferredClose = null;
            if (isOnline() && openView == view) closeInventory(reason);
        });
    }

    @Override
    public void closeInventory() {
        closeInventory(org.bukkit.event.inventory.InventoryCloseEvent.Reason.PLUGIN);
    }

    /** {@code InventoryView.setTitle} of the open menu: its screen opens again with the title. */
    void sendMenuTitle(Component title) {
        String json = Texts.json(title);
        Runnable send = () -> {
            var s = Native.scratch();
            SoulInventories.set_menu_title(Ctx.current(), s.uuid(uuid), EntityApi.json(s, json));
        };
        if (Events.inMenuEvent) {
            Layer.server.scheduler.onWorld(worldId(), send);
        } else {
            send.run();
        }
    }

    @Override
    public org.bukkit.inventory.ItemStack getItemOnCursor() {
        if (ended()) {
            // Paper: the quit closed the player's menus and returned or dropped what it held
            return VItemStack.empty();
        }
        requireSession();
        if (NmsMode.running() && NmsMode.pluginMenuView(uuid) instanceof org.bukkit.inventory.InventoryView plugin) {
            return plugin.getCursor();
        }
        if (dragCursor != null) return dragCursor;
        var s = Native.scratch();
        MemorySegment out = s.alloc(8);
        MenuStates.checkInventory(
                SoulInventories.menu_cursor(Ctx.current(), s.uuid(uuid), out), "InventoryView.getCursor");
        String snbt = Api.takeInventory(out.get(JAVA_LONG, 0));
        return snbt.isEmpty() ? VItemStack.empty() : VItemStack.fromSnbt(snbt);
    }

    @Override
    public void setItemOnCursor(org.bukkit.inventory.ItemStack item) {
        requireSession();
        if (NmsMode.running() && NmsMode.pluginMenuView(uuid) instanceof org.bukkit.inventory.InventoryView plugin) {
            plugin.setCursor(item);
            return;
        }
        if (dragCursor != null) {
            // As on Paper: the cursor of the event replaces it after the event.
            dragCursor = item == null ? VItemStack.empty() : item.clone();
            return;
        }
        String snbt = item == null || item.isEmpty() ? "" : VItemStack.of(item).toSnbt();
        long handle = Api.inventoryStack(snbt);
        try {
            MenuStates.checkInventory(
                    SoulInventories.set_menu_cursor(
                            Ctx.current(), Native.scratch().uuid(uuid), handle),
                    "InventoryView.setCursor");
        } finally {
            Api.release(handle);
        }
    }

    @Override
    public org.bukkit.inventory.Inventory getEnderChest() {
        if (enderChest == null) {
            enderChest = VEnderChest.create((VPlayer) this);
        }
        return enderChest;
    }

    private org.bukkit.inventory.Inventory enderChest;

    /** As CraftBukkit: the player's inventory, which is also its equipment. */
    @Override
    public org.bukkit.inventory.EntityEquipment getEquipment() {
        return (org.bukkit.inventory.EntityEquipment) getInventory();
    }

    @Override
    public void updateInventory() {
        if (SoulPlayers.hostMinor() < 17) {
            broadcastChanges();
            return;
        }
        atOnceOrAfter(() ->
                SoulPlayers.resend_inventory(Ctx.current(), Native.scratch().uuid(uuid)));
    }

    @Override
    public org.bukkit.entity.Entity getSpectatorTarget() {
        if (SoulPlayers.hostMinor() < 17) return null;
        var s = Native.scratch();
        MemorySegment out = s.alloc(SoulCore.Uuid.SIZE);
        int status = SoulPlayers.spectator_target(Ctx.current(), s.uuid(uuid), out);
        return status == SoulCore.STATUS_OK ? Layer.server.getEntity(Native.uuid(out)) : null;
    }

    @Override
    public PlayerInventory getInventory() {
        PlayerInventory current = inventory.get();
        if (current != null) return current;
        PlayerInventory created = VPlayerInventory.create((VPlayer) this);
        return inventory.compareAndSet(null, created) ? created : inventory.get();
    }

    @Override
    public void updateCommands() {
        SoulCommands.update(Native.plugin, Native.scratch().uuid(uuid));
        // All a permission plugin with a permissible of its own (LuckPerms) calls after a change.
        Commands.permissionsChanged(uuid);
    }
}

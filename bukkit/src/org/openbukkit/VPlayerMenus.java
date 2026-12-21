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
        PerfMonitor.countMenuSlot();
        requireSession();
        var s = Native.scratch();
        MemorySegment out = s.alloc(8);
        int status = SoulInventories.menu_slot(Ctx.current(), s.uuid(uuid), slot, out);
        if (status == org.openbukkit.abi.SoulCore.status.WRONG_OWNER
                || status == org.openbukkit.abi.SoulCore.status.INVALID_ARGUMENT) {
            PerfMonitor.recordWrongOwnerDefer("VPlayerMenus.menuSlot");
            return VItemStack.empty();
        }
        MenuStates.checkInventory(status, "InventoryView.getItem");
        String snbt = Api.takeInventory(out.get(JAVA_LONG, 0));
        return VItemStack.fromSnbt(snbt.isEmpty() ? "{}" : snbt);
    }

    void sendMenuSlot(int slot, VItemStack stack) {
        requireSession();
        long handle = Api.inventoryStack(VItemStack.snbt(stack));
        try {
            var s = Native.scratch();
            MenuStates.checkInventory(
                    SoulInventories.set_menu_slot(Ctx.current(), s.uuid(uuid), slot, handle), "InventoryView.setItem");
        } finally {
            Api.release(handle);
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
        if (status == SoulCore.status.WRONG_OWNER && Events.depth > 0) {
            VInventoryView view = openView;
            long session = view == null ? 0 : view.session;
            Layer.server.scheduler.onWorld(worldId(), () -> {
                if (openView == view && (view == null || view.session == session)) write.getAsInt();
            });
        }
    }

    /** The player's own inventory as a view. */
    VInventoryView ownView() {
        return VInventoryView.create(
                (VPlayer) this,
                VMenuInventory.create((VPlayer) this, "minecraft:inventory"),
                Component.translatable("container.crafting"));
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
        if (NmsMode.running() && inventory instanceof VMojangInventory mojang) {
            return NmsMode.openMenu((VPlayer) this, mojang);
        }
        if (inventory instanceof VCustomInventory custom) {
            VInventoryView view = VInventoryView.create((VPlayer) this, custom, custom.title);
            openView(view);
            return view.scheduled || openView == view ? view : null;
        }
        if (inventory instanceof VMenuInventory menu
                && menu.player == this
                && openView != null
                && openView.top == menu) {
            return openView;
        }
        if (inventory instanceof VInventory top && liveMenu(top) != null) {
            VInventoryView view = VInventoryView.create((VPlayer) this, top, liveTitle(top));
            openView(view);
            return view.scheduled || openView == view ? view : null;
        }
        if (!(inventory instanceof VInventory)) throw new ClassCastException("Inventory has no server container");
        throw new UnsupportedOperationException("This inventory has no menu provider");
    }

    private static Component customTitle(org.bukkit.inventory.Inventory inventory) {
        return inventory.getHolder() instanceof org.bukkit.Nameable named ? named.customName() : null;
    }

    static Component liveTitle(VInventory top) {
        if (top instanceof VContainerState.VDoubleChest chest) {
            Component name = customTitle(chest.getLeftSide());
            if (name == null) name = customTitle(chest.getRightSide());
            return name != null ? name : Component.translatable("container.chestDouble");
        }
        Component name = customTitle(top);
        if (name != null) return name;
        if (top instanceof VBlockInventory && top.getType() == org.bukkit.event.inventory.InventoryType.CHEST) {
            return Component.translatable("container.chest");
        }
        return top.getType().defaultTitle();
    }

    final String liveMenu(VInventory top) {
        if (top instanceof VPlayerInventory) return "minecraft:generic_9x4";
        if (top instanceof VEnderChest) {
            return "minecraft:ender_chest";
        }
        if (top instanceof VContainerState.VDoubleChest chest) {
            return chest.getLeftSide() instanceof VBlockInventory block && block.live()
                    ? "minecraft:generic_9x6"
                    : null;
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
        VCustomInventory custom =
                view.top instanceof VCustomInventory c ? c : view.top instanceof VBlockInventory b ? b.backing() : null;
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
                        || view.top instanceof VMenuInventory m && m.trader != null)) return false;
        if (view.target != null) view.target.reserve(view);
        if (view.fallback != null
                && view.target != null
                && (view.fallback[0].block.identity() != view.target.first()
                        || view.fallback.length == 2 && view.fallback[1].block.identity() != view.target.second()))
            return false;
        return true;
    }

    private void openView(VInventoryView view) {
        VInventoryView requestedFrom = openView;
        long expected = requestedFrom == null ? 0 : requestedFrom.session;
        boolean[] retried = new boolean[1];
        Runnable[] openRef = new Runnable[1];
        Runnable open = () -> {
            if (openView != requestedFrom || requestedFrom != null && expected != requestedFrom.session) return;
            view.scheduled = false;
            if (openView == view) return;
            if (!bindView(view)) return;
            VCustomInventory custom = view.backing;
            VInventoryView old = openView;
            var opening = new org.bukkit.event.inventory.InventoryOpenEvent(view);
            boolean viewing = custom != null && custom.viewers.contains(this);
            if (custom != null && !viewing) custom.viewers.add(this);
            VInventory before = eventTop;
            eventTop = view.top;
            try {
                Layer.server.pluginManager.callEvent(opening);
            } finally {
                eventTop = before;
                if (custom != null && !viewing && (openView == null || openView.backing != custom))
                    custom.viewerLeft(this);
            }
            if (opening.isCancelled() || openView != old || old != null && old.session != expected) return;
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
            if (NmsMode.running()) NmsMode.dropPluginMenu(uuid);
            if (openView != null) {
                closeInventory(org.bukkit.event.inventory.InventoryCloseEvent.Reason.OPEN_NEW);
                if (openView != null) return;
            }
            // Serialising the title may use the scratch arena itself: build every text before it.
            String menuType = custom != null
                    ? custom.menuType()
                    : view.top instanceof VMenuInventory m ? m.menuType : liveMenu(view.top);
            if (menuType == null) {
                return;
            }
            String title = Texts.json(view.title);
            long container = custom != null ? custom.container() : 0;
            if (custom != null && container == 0) {
                Native.log(SoulCore.log_level.WARN, "Could not make the menu's container for " + name);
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
            if (status == SoulCore.status.OK && pendingView == view) {
                view.containerId = windowId.get(JAVA_INT, 0);
                openView = view;
                if (!VMenuTarget.attach(view)) {
                    pendingView = null;
                    closeInventory();
                    return;
                }
                if (view.top instanceof VMenuInventory m) m.installInputs();
                if (view instanceof VMenuViews.Typed typed) typed.syncMachine(true);
                if (view.top instanceof VMenuInventory m && m.merchant != null) m.merchant.trader = (VPlayer) this;
            } else {
                if (status == SoulCore.status.WRONG_OWNER && !retried[0]) {
                    PerfMonitor.recordWrongOwnerDefer("VPlayerMenus.openView");
                    retried[0] = true;
                    view.scheduled = true;
                    pendingView = null;
                    Layer.server.scheduler.onMain(openRef[0]);
                    return;
                }
                if (status != SoulCore.status.OK) {
                    Native.log(
                            SoulCore.log_level.WARN, "Could not open a menu for " + name + " (status " + status + ")");
                }
                if (custom != null) {
                    custom.viewerLeft(this);
                }
            }
            pendingView = null;
        };
        openRef[0] = open;
        var context = WorldEvents.contextWorld();
        if (!Ctx.mine()
                || Events.inMenuEvent
                || Events.depth > 0
                || context != null
                        && (context.id != worldId()
                                || differentWorld(view)
                                || requestedFrom != null && requestedFrom.remote)) {
            view.scheduled = true;
            Layer.server.scheduler.onMain(open);
        } else {
            open.run();
        }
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
        openView = null;
        if (view != null && view.backing != null) {
            view.backing.viewerLeft(this);
        }
    }

    @Override
    public void closeInventory(org.bukkit.event.inventory.InventoryCloseEvent.Reason reason) {
        VInventoryView requested = openView;
        long session = requested == null ? 0 : requested.session;
        Runnable close = () -> {
            if (openView != requested || requested != null && requested.session != session) return;
            if (NmsMode.running() && NmsMode.closePluginMenu(uuid)) {
                return;
            }
            VInventoryView view = openView;
            if (view != null && view.top instanceof VMenuInventory m && m.merchant != null) {
                // The trades' uses, read while the menu is still open.
                m.merchant.refresh();
            }
            closeReason = reason;
            closeFired = false;
            try {
                if (session != 0) {
                    var scratch = Native.scratch();
                    var closed = scratch.alloc(4);
                    int status = requested.remote
                            ? SoulMenuTargets.close_remote(Ctx.current(), scratch.uuid(uuid), session, closed)
                            : SoulMenuTargets.close_target(Ctx.current(), scratch.uuid(uuid), session, closed);
                    if (status != SoulCore.status.OK || closed.get(JAVA_INT, 0) == 0) return;
                } else
                    SoulInventories.close_menu(Ctx.current(), Native.scratch().uuid(uuid));
            } finally {
                closeReason = null;
            }
            // Where the core's close event re-entered this plugin call it was dropped: fire it here.
            // With no menu open, Paper closes the player's own inventory view, with its event.
            if (!closeFired) {
                Layer.server.pluginManager.callEvent(new org.bukkit.event.inventory.InventoryCloseEvent(
                        view != null ? view : getOpenInventory(), reason));
            }
            if (openView == view) {
                menuClosed(true);
            }
        };
        if (Events.inMenuEvent
                || Events.depth > 0
                || requested != null && requested.remote && WorldEvents.contextWorld() != null) {
            Layer.server.scheduler.onMain(close);
        } else {
            close.run();
        }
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
        requireSession();
        if (NmsMode.running() && NmsMode.pluginMenuView(uuid) instanceof org.bukkit.inventory.InventoryView plugin) {
            return plugin.getCursor();
        }
        var s = Native.scratch();
        MemorySegment out = s.alloc(8);
        int cursorStatus = SoulInventories.menu_cursor(Ctx.current(), s.uuid(uuid), out);
        if (cursorStatus == org.openbukkit.abi.SoulCore.status.NOT_FOUND
                || cursorStatus == org.openbukkit.abi.SoulCore.status.WRONG_OWNER && !Ctx.mine()) {
            // no menu state (item pickup, packet thread): an empty cursor, as Paper's
            return VItemStack.empty();
        }
        MenuStates.checkInventory(cursorStatus, "InventoryView.getCursor");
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
        if (openView != null) openView.cursor(item);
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
        return status == SoulCore.status.OK ? Layer.server.getEntity(Native.uuid(out)) : null;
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
    }
}

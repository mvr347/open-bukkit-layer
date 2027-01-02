// SPDX-License-Identifier: Apache-2.0
package org.openbukkit.nms;

import io.netty.buffer.Unpooled;
import java.util.Map;
import java.util.Queue;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientboundContainerClosePacket;
import net.minecraft.network.protocol.game.ClientboundContainerSetContentPacket;
import net.minecraft.network.protocol.game.ClientboundOpenScreenPacket;
import net.minecraft.network.protocol.game.ServerGamePacketListener;
import net.minecraft.network.protocol.game.ServerboundContainerButtonClickPacket;
import net.minecraft.network.protocol.game.ServerboundContainerClickPacket;
import net.minecraft.network.protocol.game.ServerboundContainerClosePacket;
import net.minecraft.network.protocol.game.ServerboundContainerSlotStateChangedPacket;
import net.minecraft.network.protocol.game.ServerboundPlaceRecipePacket;
import net.minecraft.network.protocol.game.ServerboundRenameItemPacket;
import net.minecraft.network.protocol.game.ServerboundSelectBundleItemPacket;
import net.minecraft.network.protocol.game.ServerboundSelectTradePacket;
import net.minecraft.network.protocol.game.ServerboundSetBeaconPacket;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;

/**
 * Menus that plugins run themselves: a plugin opened one of Mojang's menus (often its own
 * {@code AbstractContainerMenu} subclass, as InvSee++) for a player mirror, whose connection
 * told the client ({@code ClientboundOpenScreenPacket}). The client's packets for that screen
 * then belong to Mojang's menu, not to Soulshale: the layer hands them over on the network
 * thread ({@link #received}, Soulshale drops them), and at the start of the next tick they run
 * through Mojang's own handlers with Bukkit's click and close events, between syncs of the
 * players' inventories with Soulshale ({@link ShadowInventories}). Every tick the open menus
 * send their changes to the client, as {@code ServerPlayer.tick} does.
 *
 * <p>As on Paper the open menu is {@code containerMenu}, also when the client was never told of it
 * (a plugin assigns the menu without the open screen packet): the plugins see it as the open
 * inventory, clicks in the client's own inventory do nothing and the client's next close ends it.
 */
final class ShadowMenus {
    private ShadowMenus() {}

    /** A plugin menu's container id and whether the client was told to show it. */
    private record Open(int id, boolean shown) {}

    /** The plugin menu of each player. */
    private static final Map<UUID, Open> OPEN = new ConcurrentHashMap<>();
    /** Packets of plugin menus to run: the player and the packet. */
    private static final Queue<Object[]> PACKETS = new ConcurrentLinkedQueue<>();

    private static volatile boolean listening;

    static boolean any() {
        return !OPEN.isEmpty() || !PACKETS.isEmpty();
    }

    /** A packet a mirror's connection sends: a screen it opens, or closes, or the contents of a menu. */
    static void sent(ServerPlayer player, Packet<?> packet) {
        UUID uuid = player.getUUID();
        if (packet instanceof ClientboundOpenScreenPacket open) {
            begin(player, new Open(open.getContainerId(), true));
        } else if (packet instanceof ClientboundContainerClosePacket close) {
            Open open = OPEN.get(uuid);
            if (open != null && open.id == close.getContainerId()) {
                OPEN.remove(uuid, open);
            }
        } else if (packet instanceof ClientboundContainerSetContentPacket content
                && player.containerMenu != player.inventoryMenu
                && player.containerMenu.containerId == content.containerId()) {
            // ServerPlayer.initMenu of a menu the plugin assigned.
            Open open = OPEN.get(uuid);
            if (open == null || open.id != content.containerId()) {
                begin(player, new Open(content.containerId(), false));
            }
        }
    }

    /** Runs the menu a plugin assigned to {@code containerMenu} without telling the client, if there is one. */
    static void notice(ServerPlayer player) {
        AbstractContainerMenu menu = player.containerMenu;
        if (menu != player.inventoryMenu && !OPEN.containsKey(player.getUUID()) && !waiting(player.getUUID())) {
            begin(player, new Open(menu.containerId, false));
        }
    }

    /** Whether a player's packets wait for the tick: its close may be among them, the menu is no new one then. */
    private static boolean waiting(UUID player) {
        for (Object[] e : PACKETS) {
            if (e[0].equals(player)) {
                return true;
            }
        }
        return false;
    }

    private static void begin(ServerPlayer player, Open open) {
        if (!listening) {
            synchronized (ShadowMenus.class) {
                if (!listening) {
                    listening = Nms.host().listenMenus();
                    if (!listening) {
                        Nms.host().log(NmsHost.WARN, "Plugin menus get no clicks: the server passes no menu packets");
                    }
                }
            }
        }
        OPEN.put(player.getUUID(), open);
        ShadowInventories.opening(player);
        Nms.host().menuOpened(player.getUUID(), open.shown);
        Nms.ticking();
    }

    /**
     * A serverbound menu packet of a player (any thread, the body as the server received it):
     * true when it belongs to the plugin menu the player sees; it then runs here at the next
     * tick, and the server must not handle it.
     */
    static boolean received(UUID player, byte[] body) {
        Open open = OPEN.get(player);
        AbstractContainerMenu menu = menu(player);
        boolean shown = open != null && open.shown;
        if (!shown && menu == null) {
            return false;
        }
        Packet<?> packet;
        try {
            packet = Nms.serverbound().codec().decode(Unpooled.wrappedBuffer(body));
        } catch (RuntimeException e) {
            return false;
        }
        int id = shown ? open.id : menu.containerId;
        int named;
        switch (packet) {
            case ServerboundContainerClosePacket p -> {
                // Mojang's handler closes the open menu whichever one the client names.
                named = p.getContainerId();
                if (named != id && shown) {
                    return false;
                }
                PACKETS.add(new Object[] {player, packet});
                if (open != null) {
                    OPEN.remove(player, open);
                }
                Nms.ticking();
                return named == id || named == 0;
            }
            case ServerboundContainerClickPacket p -> named = p.containerId();
            case ServerboundContainerButtonClickPacket p -> named = p.containerId();
            case ServerboundPlaceRecipePacket p -> named = p.containerId();
            case ServerboundContainerSlotStateChangedPacket p -> named = p.containerId();
            case ServerboundRenameItemPacket p -> named = id;
            case ServerboundSelectTradePacket p -> named = id;
            case ServerboundSetBeaconPacket p -> named = id;
            case ServerboundSelectBundleItemPacket p -> named = id;
            default -> {
                return false;
            }
        }
        if (named != id) {
            // The own inventory is not the open menu while the client does not know of the plugin's.
            return !shown && named == 0;
        }
        PACKETS.add(new Object[] {player, packet});
        Nms.ticking();
        return true;
    }

    /** Most packets of one player that run in a tick, far more than a client sends; the others wait in their order. */
    private static final int PACKETS_PER_TICK = 128;

    /** The tick's packets of plugin menus. */
    static void handlePackets() {
        Map<UUID, Integer> run = new java.util.HashMap<>();
        for (var packets = PACKETS.iterator(); packets.hasNext(); ) {
            Object[] e = packets.next();
            if (run.merge((UUID) e[0], 1, Integer::sum) > PACKETS_PER_TICK) {
                continue;
            }
            try {
                ServerPlayer p = Mirrors.player((UUID) e[0]);
                if (p != null) {
                    ShadowInventories.settleAll();
                    handle(p, (Packet<?>) e[1]);
                    ShadowInventories.writeAll();
                }
            } finally {
                packets.remove();
            }
        }
    }

    @SuppressWarnings("unchecked")
    private static void handle(ServerPlayer p, Packet<?> packet) {
        AbstractContainerMenu menu = p.containerMenu;
        if (packet instanceof ServerboundContainerClickPacket click) {
            if (menu.containerId != click.containerId() || p.isSpectator()) {
                ShadowInventories.inMenus(menu::sendAllDataToRemote);
                return;
            }
            if (click.containerInput() == ContainerInput.QUICK_CRAFT) {
                drag(p, menu, click);
                return;
            }
            if (!Nms.host()
                    .menuClick(
                            p,
                            menu,
                            click.slotNum(),
                            click.buttonNum(),
                            click.containerInput().ordinal(),
                            (int) Fields.get(menu, AbstractContainerMenu.class, "quickcraftStatus") != 0)) {
                ShadowInventories.inMenus(menu::sendAllDataToRemote);
                return;
            }
        } else if (packet instanceof ServerboundContainerClosePacket) {
            if (menu == p.inventoryMenu) {
                return;
            }
            Nms.host().menuClose(p, menu, "PLAYER");
            if (p.containerMenu != menu) {
                return;
            }
            dropOfDead(p, menu);
        }
        ShadowInventories.inMenus(
                () -> ShadowPacketProcessor.handleNow(p.connection, (Packet<ServerGamePacketListener>) packet));
        if (packet instanceof ServerboundContainerClosePacket) {
            Nms.host().transferViewers(menu, p.inventoryMenu, Nms.host().bukkitEntity(p));
        }
    }

    /**
     * A step of a drag. Its end over several slots is Bukkit's drag event, over one slot the click
     * Mojang's menu runs it as. The cursor holds the old stack during the event, so a listener that
     * closes the menu gets it back whole.
     */
    @SuppressWarnings("unchecked")
    private static void drag(ServerPlayer p, AbstractContainerMenu menu, ServerboundContainerClickPacket click) {
        Set<Slot> slots = (Set<Slot>) Fields.get(menu, AbstractContainerMenu.class, "quickcraftSlots");
        ItemStack old = menu.getCarried();
        ItemStack cursor = null;
        if (AbstractContainerMenu.getQuickcraftHeader(click.buttonNum()) == AbstractContainerMenu.QUICKCRAFT_HEADER_END
                && (int) Fields.get(menu, AbstractContainerMenu.class, "quickcraftStatus")
                        == AbstractContainerMenu.QUICKCRAFT_HEADER_CONTINUE
                && !slots.isEmpty()
                && !old.isEmpty()) {
            int type = (int) Fields.get(menu, AbstractContainerMenu.class, "quickcraftType");
            boolean allowed;
            if (slots.size() == 1) {
                allowed = Nms.host()
                        .menuClick(
                                p, menu, slots.iterator().next().index, type, ContainerInput.PICKUP.ordinal(), false);
            } else {
                Map<Integer, ItemStack> results = new java.util.TreeMap<>();
                int left = old.getCount();
                for (Slot slot : slots) {
                    if (AbstractContainerMenu.canItemQuickReplace(slot, old, true)
                            && slot.mayPlace(old)
                            && (type == AbstractContainerMenu.QUICKCRAFT_TYPE_CLONE || old.getCount() >= slots.size())
                            && menu.canDragTo(slot)) {
                        int had = slot.getItem().getCount();
                        int now = Math.min(
                                had + AbstractContainerMenu.getQuickCraftPlaceCount(slots.size(), type, old),
                                Math.min(old.getMaxStackSize(), slot.getMaxStackSize(old)));
                        left -= now - had;
                        results.put(slot.index, old.copyWithCount(now));
                    }
                }
                ItemStack rest = left > 0 ? old.copyWithCount(left) : ItemStack.EMPTY;
                ItemStack chosen = Nms.host()
                        .menuDrag(p, menu, type == AbstractContainerMenu.QUICKCRAFT_TYPE_GREEDY, results, rest);
                allowed = chosen != null;
                cursor = chosen == rest ? null : chosen;
            }
            if (!allowed || p.containerMenu != menu) {
                Fields.setInt(menu, AbstractContainerMenu.class, "quickcraftStatus", 0);
                slots.clear();
                if (p.containerMenu == menu) {
                    ShadowInventories.inMenus(menu::sendAllDataToRemote);
                }
                return;
            }
        }
        ShadowInventories.inMenus(() ->
                ShadowPacketProcessor.handleNow(p.connection, (Packet<ServerGamePacketListener>) (Packet<?>) click));
        if (cursor != null) {
            menu.setCarried(cursor);
        }
    }

    /** The open menus send their changes; menus no longer valid close (as {@code ServerPlayer.tick}). */
    static void broadcast() {
        for (Map.Entry<UUID, Open> e : OPEN.entrySet()) {
            ServerPlayer p = Mirrors.player(e.getKey());
            AbstractContainerMenu menu = p == null ? null : p.containerMenu;
            if (menu == null || menu == p.inventoryMenu || menu.containerId != e.getValue().id) {
                OPEN.remove(e.getKey(), e.getValue());
                continue;
            }
            ShadowInventories.inMenus(menu::broadcastChanges);
            // Paper: a menu that does not check the player's reach (checkReachable) stays valid.
            if (Boolean.TRUE.equals(Fields.get(menu, AbstractContainerMenu.class, "checkReachable"))
                    && !menu.stillValid(p)) {
                close(p.getUUID(), "CANT_USE");
            }
        }
    }

    /** The plugin menu a player has open ({@code containerMenu}); null for none. */
    static AbstractContainerMenu menu(UUID player) {
        return Mirrors.byUuid(player) instanceof ServerPlayer p && p.containerMenu != p.inventoryMenu
                ? p.containerMenu
                : null;
    }

    /**
     * Closes the plugin menu a player sees (Bukkit's {@code closeInventory}) for a {@code
     * InventoryCloseEvent.Reason}; false when none is open.
     */
    static boolean close(UUID player, String reason) {
        AbstractContainerMenu menu = menu(player);
        if (menu == null) {
            return false;
        }
        ServerPlayer p = (ServerPlayer) Mirrors.byUuid(player);
        Nms.host().menuClose(p, menu, reason);
        if (p.containerMenu == menu) {
            dropOfDead(p, menu);
            p.closeContainer();
            Nms.host().transferViewers(menu, p.inventoryMenu, Nms.host().bukkitEntity(p));
        }
        OPEN.remove(player);
        ShadowInventories.writeAll();
        return true;
    }

    /**
     * A dead player's inventory dropped already and is empty after the respawn: the stack on the
     * cursor drops too, as Paper closes the menu at the death.
     */
    private static void dropOfDead(ServerPlayer p, AbstractContainerMenu menu) {
        ItemStack carried = menu.getCarried();
        // Soulshale's health: the mirror learns of a death of this tick later.
        if (!carried.isEmpty()
                && Nms.host().bukkitEntity(p) instanceof org.bukkit.entity.Player player
                && player.getHealth() <= 0) {
            menu.setCarried(ItemStack.EMPTY);
            p.drop(carried, false, net.minecraft.util.Prediction.SERVER_ONLY);
        }
    }

    /**
     * The server opens a menu of its own for a player ({@code OPEN_NEW}), or the player leaves
     * ({@code CANT_USE}): the plugin menu ends without a packet; {@code quiet}: without its close
     * event.
     */
    static void drop(UUID player, String reason, boolean quiet) {
        AbstractContainerMenu menu = menu(player);
        if (menu == null) {
            OPEN.remove(player);
            return;
        }
        ServerPlayer p = (ServerPlayer) Mirrors.byUuid(player);
        if (!quiet) {
            Nms.host().menuClose(p, menu, reason);
            if (p.containerMenu != menu) {
                return;
            }
        }
        OPEN.remove(player);
        dropOfDead(p, menu);
        p.doCloseContainer();
        Nms.host().transferViewers(menu, p.inventoryMenu, Nms.host().bukkitEntity(p));
        ShadowInventories.writeAll();
    }

    /** A player left. */
    static void quit(UUID player) {
        OPEN.remove(player);
    }
}

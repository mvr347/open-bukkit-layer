// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import java.util.Set;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Tag;
import org.bukkit.entity.Player;
import org.bukkit.inventory.InventoryView;

/**
 * {@code HumanEntity.openWorkbench} and the other workstation openers (#587): as on Paper, without
 * {@code force} the block at the location (the player's own without one) must be the workstation,
 * else nothing opens. The menu is the server's working menu of the workstation ({@link
 * VMenuTypes}), as a plugin's {@code MenuType} view.
 */
public interface VPlayerStations extends Player {
    private InventoryView openStation(String menu, Set<Material> blocks, Location location, boolean force) {
        Location at = location != null ? location : getLocation();
        if (!force && !blocks.contains(at.getBlock().getType())) {
            return null;
        }
        InventoryView view = new VMenuTypes.Builder(new VMenuTypes.Type(NamespacedKey.minecraft(menu)))
                .location(at)
                .checkReachable(!force)
                .build(this);
        openInventory(view);
        return view;
    }

    @Override
    default InventoryView openWorkbench(Location location, boolean force) {
        return openStation("crafting", Set.of(Material.CRAFTING_TABLE), location, force);
    }

    @Override
    default InventoryView openAnvil(Location location, boolean force) {
        PaperRefusals.OPEN_MENU.check(Material.ANVIL);
        return openStation("anvil", Tag.ANVIL.getValues(), location, force);
    }

    @Override
    default InventoryView openCartographyTable(Location location, boolean force) {
        PaperRefusals.OPEN_MENU.check(Material.CARTOGRAPHY_TABLE);
        return openStation("cartography_table", Set.of(Material.CARTOGRAPHY_TABLE), location, force);
    }

    @Override
    default InventoryView openGrindstone(Location location, boolean force) {
        PaperRefusals.OPEN_MENU.check(Material.GRINDSTONE);
        return openStation("grindstone", Set.of(Material.GRINDSTONE), location, force);
    }

    @Override
    default InventoryView openLoom(Location location, boolean force) {
        PaperRefusals.OPEN_MENU.check(Material.LOOM);
        return openStation("loom", Set.of(Material.LOOM), location, force);
    }

    @Override
    default InventoryView openSmithingTable(Location location, boolean force) {
        PaperRefusals.OPEN_MENU.check(Material.SMITHING_TABLE);
        return openStation("smithing", Set.of(Material.SMITHING_TABLE), location, force);
    }

    @Override
    default InventoryView openStonecutter(Location location, boolean force) {
        PaperRefusals.OPEN_MENU.check(Material.STONECUTTER);
        return openStation("stonecutter", Set.of(Material.STONECUTTER), location, force);
    }

    @Override
    default InventoryView openEnchanting(Location location, boolean force) {
        return openStation("enchantment", Set.of(Material.ENCHANTING_TABLE), location, force);
    }

    /**
     * A plugin's merchant ({@code Server.createMerchant}) or a villager or wandering trader of
     * the player's world trades with this player; null when it trades with another one already,
     * unless {@code force} closes that one's menu first.
     */
    @Override
    default InventoryView openMerchant(org.bukkit.inventory.Merchant merchant, boolean force) {
        VEntityKinds.notNull(merchant, "merchant");
        PaperRefusals.syncEvent("InventoryOpenEvent");
        if (merchant.isTrading()) {
            if (!force) {
                return null;
            }
            merchant.getTrader().closeInventory();
        }
        InventoryView view = new VMenuTypes.Builder(new VMenuTypes.Type(NamespacedKey.minecraft("merchant")))
                .merchant(merchant)
                .build(this);
        if (merchant instanceof org.bukkit.entity.AbstractVillager villager
                && !org.openbukkit.abi.SoulMenuTargets.available()) {
            return openTrader(villager, false);
        }
        ((VInventoryView) view).directTrade = true;
        openInventory(view);
        return ((VInventoryView) view).scheduled || ((VPlayer) this).openView == view ? view : null;
    }

    /** Legacy hosts have no typed targets. */
    private InventoryView openTrader(org.bukkit.entity.AbstractVillager villager, boolean force) {
        VPlayer self = (VPlayer) this;
        if (!villager.getWorld().equals(getWorld())) {
            return null;
        }
        // As Paper's openMenu: the open menu makes way without an InventoryCloseEvent; only the
        // forced end of this player's own trade with the villager fires one.
        boolean own = equals(villager.getTrader());
        VInventoryView view =
                VInventoryView.create(self, VMenuInventory.create(self, "minecraft:merchant"), villager.name());
        if (view instanceof VMenuViews.Merchants m) {
            m.merchant = villager;
        }
        // The core's open event of a menu over another is dropped (see above): the layer fires
        // Paper's InventoryOpenEvent; cancelled, nothing opens.
        if (!own && !force && villager.isTrading()) {
            return null;
        }
        if (!own
                && Events.listens(org.bukkit.event.inventory.InventoryOpenEvent.class)
                && !ApiEvents.call(new org.bukkit.event.inventory.InventoryOpenEvent(view))) {
            return null;
        }
        var s = org.openbukkit.jvm.Native.scratch();
        int status;
        self.openingMenu = !own;
        try {
            status = org.openbukkit.abi.SoulPlayers.open_merchant(
                    Ctx.current(), s.uuid(getUniqueId()), s.uuid(villager.getUniqueId()), force ? 1 : 0);
        } finally {
            self.openingMenu = false;
        }
        if (status == org.openbukkit.abi.SoulCore.STATUS_DENIED) {
            return null;
        }
        Ctx.check(status, "HumanEntity.openMerchant");
        if (!own && self.openView != null) {
            self.menuClosed();
        }
        self.openView = view;
        view.openedDead = self.isDead();
        view.watchValidator();
        return view;
    }
}

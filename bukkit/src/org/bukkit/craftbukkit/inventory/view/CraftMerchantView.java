// SPDX-License-Identifier: GPL-3.0-only
package org.bukkit.craftbukkit.inventory.view;

import org.bukkit.craftbukkit.inventory.CraftInventoryMerchant;
import org.bukkit.craftbukkit.inventory.CraftInventoryView;
import org.bukkit.entity.HumanEntity;
import org.bukkit.inventory.Merchant;
import org.bukkit.inventory.MerchantInventory;
import org.bukkit.inventory.view.MerchantView;

/**
 * Compatibility name of the Bukkit view of one of Mojang's merchant menus that a plugin runs (NMS
 * mode): plugins make the views of their own merchant menus with it (InventoryFramework).
 */
public class CraftMerchantView extends CraftInventoryView implements MerchantView {
    private final net.minecraft.world.item.trading.Merchant trader;

    public CraftMerchantView(
            HumanEntity player,
            MerchantInventory viewing,
            net.minecraft.world.inventory.MerchantMenu container,
            net.minecraft.world.item.trading.Merchant trader) {
        super(player, viewing, container);
        this.trader = trader;
    }

    @Override
    public MerchantInventory getTopInventory() {
        return (MerchantInventory) super.getTopInventory();
    }

    @Override
    public Merchant getMerchant() {
        return CraftInventoryMerchant.bukkit(trader);
    }

    @Override
    public void updateRecipes() {
        if (!(getHandle() instanceof net.minecraft.world.inventory.MerchantMenu menu)) {
            return;
        }
        net.minecraft.world.entity.player.Player viewer = trader.getTradingPlayer();
        if (viewer == null || viewer.containerMenu != menu) {
            return;
        }
        viewer.sendMerchantOffers(
                menu.containerId,
                trader.getOffers(),
                menu.getTraderLevel(),
                trader.getVillagerXp(),
                trader.showProgressBar(),
                trader.canRestock());
        menu.slotsChanged(menu.getSlot(0).container);
    }
}

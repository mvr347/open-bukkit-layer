// SPDX-License-Identifier: GPL-3.0-only
package org.bukkit.craftbukkit.inventory;

import org.bukkit.inventory.Merchant;

/** Compatibility name of merchants (NMS mode). */
public interface CraftMerchant extends Merchant {
    net.minecraft.world.item.trading.Merchant getMerchant();
}

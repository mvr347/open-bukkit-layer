// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import java.util.List;
import org.bukkit.Location;
import org.bukkit.entity.HumanEntity;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;

/**
 * The container part of a menu the server opened for a player (a chest, a furnace, its own
 * crafting grid, ...): every slot is read from and written to the player's open menu.
 */
public abstract class VMenuInventory extends VInventory {
    final VPlayer player;
    final String menuType;
    boolean builder;
    /** It closed: what it showed is its container's, a workstation's inputs went back to the player. */
    boolean closed;

    private VItemStack[] staged;

    private boolean detached() {
        return builder && (player.openView == null || player.openView.top != this);
    }

    /** Whether its slots are known without the open menu: those of an entity's container are not. */
    boolean readsClosed() {
        return opener != null
                || switch (type) {
                    case CHEST, BARREL, ENDER_CHEST, DISPENSER, DROPPER, HOPPER, SHULKER_BOX -> false;
                    default -> true;
                };
    }

    /** The slots a closed menu showed: null for a workstation's, which are empty now. */
    private VInventory shown() {
        return type == InventoryType.ENDER_CHEST ? (VInventory) player.getEnderChest() : (VInventory) container();
    }

    /** Whether it is the player's own crafting grid while another menu is open over it. */
    private boolean under() {
        return type == InventoryType.CRAFTING && player.openView != null && NativeBatch.ownMenus();
    }

    void installInputs() {
        if (staged == null) return;
        for (int i = 0; i < staged.length; i++) {
            if (staged[i] != null) player.sendMenuSlot(i, staged[i]);
        }
        staged = null;
    }
    /** The menu of a {@code PrepareItemCraftEvent} that comes before the player sees it: it has no viewers yet. */
    boolean building;
    /** The workstation block a plugin's menu belongs to, null for none. */
    Location bound;
    /** The plugin merchant a merchant menu trades with, null for none. */
    VMerchant merchant;

    org.bukkit.entity.AbstractVillager trader;
    /** The block the server opened this menu for (a chest, a furnace, a crafting table, ...), null for none. */
    Location opener;
    /** A compound inventory belongs to this opening, while its halves also have independent viewers. */
    VContainerState.VDoubleChest chest;

    private InventoryType type;
    private final int size;

    protected VMenuInventory(VPlayer player, String menuType) {
        this.player = player;
        this.menuType = menuType;
        String t = menuType.substring(menuType.indexOf(':') + 1);
        if (t.startsWith("generic_9x")) {
            type = InventoryType.CHEST;
            size = 9 * (t.charAt(t.length() - 1) - '0');
        } else {
            InventoryType it;
            int n;
            switch (t) {
                case "inventory" -> {
                    it = InventoryType.CRAFTING;
                    n = 5;
                }
                case "generic_3x3" -> {
                    it = InventoryType.DISPENSER;
                    n = 9;
                }
                case "crafter_3x3" -> {
                    it = InventoryType.CRAFTER;
                    n = 10;
                }
                case "hopper" -> {
                    it = InventoryType.HOPPER;
                    n = 5;
                }
                case "shulker_box" -> {
                    it = InventoryType.SHULKER_BOX;
                    n = 27;
                }
                case "furnace" -> {
                    it = InventoryType.FURNACE;
                    n = 3;
                }
                case "blast_furnace" -> {
                    it = InventoryType.BLAST_FURNACE;
                    n = 3;
                }
                case "smoker" -> {
                    it = InventoryType.SMOKER;
                    n = 3;
                }
                case "brewing_stand" -> {
                    it = InventoryType.BREWING;
                    n = 5;
                }
                case "anvil" -> {
                    it = InventoryType.ANVIL;
                    n = 3;
                }
                case "grindstone" -> {
                    it = InventoryType.GRINDSTONE;
                    n = 3;
                }
                case "smithing" -> {
                    it = InventoryType.SMITHING;
                    n = 4;
                }
                case "enchantment" -> {
                    it = InventoryType.ENCHANTING;
                    n = 2;
                }
                case "beacon" -> {
                    it = InventoryType.BEACON;
                    n = 1;
                }
                case "cartography_table" -> {
                    it = InventoryType.CARTOGRAPHY;
                    n = 3;
                }
                case "loom" -> {
                    it = InventoryType.LOOM;
                    n = 4;
                }
                case "stonecutter" -> {
                    it = InventoryType.STONECUTTER;
                    n = 2;
                }
                case "merchant" -> {
                    it = InventoryType.MERCHANT;
                    n = 3;
                }
                case "crafting" -> {
                    it = InventoryType.WORKBENCH;
                    n = 10;
                }
                case "lectern" -> {
                    it = InventoryType.LECTERN;
                    n = 1;
                }
                default -> {
                    it = InventoryType.CHEST;
                    n = 27;
                }
            }
            type = it;
            size = n;
        }
    }

    /**
     * The server opened this menu at a block: barrels, droppers and ender chests share the menu of
     * another kind of inventory.
     */
    void openedAt(org.bukkit.block.Block block) {
        opener = block.getLocation();
        InventoryType own = switch (block.getType()) {
            case BARREL -> InventoryType.BARREL;
            case DROPPER -> InventoryType.DROPPER;
            case ENDER_CHEST -> InventoryType.ENDER_CHEST;
            default -> type;
        };
        if (own.getDefaultSize() == size) type = own;
    }

    /** The menu's slot of an inventory slot: a crafter's result comes after the player's slots. */
    private int menuIndex(int index) {
        return type == InventoryType.CRAFTER && index == VInventoryView.CRAFTER_GRID
                ? VInventoryView.CRAFTER_RESULT
                : index;
    }

    @Override
    int contentsSize() {
        return switch (type) {
            case CRAFTER, ANVIL, GRINDSTONE, SMITHING, CARTOGRAPHY, LOOM, STONECUTTER -> size - 1;
            default -> size;
        };
    }

    @Override
    boolean hasFreeSlots() {
        return type != InventoryType.CRAFTING && type != InventoryType.WORKBENCH;
    }

    /** As on Paper: a crafting inventory has air in its empty slots, any other one null. */
    @Override
    public ItemStack[] getContents() {
        ItemStack[] out = super.getContents();
        if (!hasFreeSlots()) {
            for (int i = 0; i < out.length; i++) {
                if (out[i] == null) out[i] = VItemStack.empty();
            }
        }
        return out;
    }

    /** The kind's inventory interface (its named slots) of a menu type, null for a plain one. */
    private static Class<?> slots(String menuType) {
        return switch (menuType.substring(menuType.indexOf(':') + 1)) {
            case "furnace", "blast_furnace", "smoker" -> InventorySlots.Furnace.class;
            case "brewing_stand" -> InventorySlots.Brewer.class;
            case "inventory", "crafting" -> InventorySlots.Crafting.class;
            case "enchantment" -> InventorySlots.Enchanting.class;
            case "beacon" -> InventorySlots.Beacon.class;
            case "smithing" -> InventorySlots.Smithing.class;
            case "lectern" -> InventorySlots.Lectern.class;
            case "crafter_3x3" -> org.bukkit.inventory.CrafterInventory.class;
            case "anvil" -> org.bukkit.inventory.AnvilInventory.class;
            case "grindstone" -> org.bukkit.inventory.GrindstoneInventory.class;
            case "stonecutter" -> org.bukkit.inventory.StonecutterInventory.class;
            case "cartography_table" -> org.bukkit.inventory.CartographyInventory.class;
            case "loom" -> org.bukkit.inventory.LoomInventory.class;
            case "merchant" -> InventorySlots.Merchant.class;
            default -> null;
        };
    }

    static VMenuInventory create(VPlayer player, String menuType) {
        try {
            Class<?> slots = slots(menuType);
            Class<? extends VMenuInventory> c = slots == org.bukkit.inventory.AnvilInventory.class
                    ? Impl.of(VMenuViews.AnvilSlots.class)
                    : slots == null ? Impl.of(VMenuInventory.class) : Impl.of(VMenuInventory.class, slots);
            return c.getDeclaredConstructor(VPlayer.class, String.class).newInstance(player, menuType);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    @Override
    VItemStack slot(int index) {
        if (type == InventoryType.CRAFTING && NativeBatch.ownMenus()) {
            VItemStack[] own = NativeBatch.stacks(NativeBatch.Holder.ownMenu(player.getUniqueId()), index, 1);
            return own == null || own[0] == null ? null : own[0].mirror(this, index);
        }
        if (closed && !detached()) {
            VInventory shown = shown();
            return shown == null ? null : shown.slot(index);
        }
        VItemStack v = detached() ? staged == null ? null : staged[index] : player.menuSlot(menuIndex(index));
        return v == null || v.isEmpty() ? null : v.mirror(this, index);
    }

    @Override
    void put(int index, VItemStack stack) {
        if (detached()) {
            if (staged == null) staged = new VItemStack[size];
            staged[index] = stack;
            if (player.eventTop == this && player.eventView != null && player.eventView.top == this) {
                MenuEvents.stagedWrite(player.eventView, this, index);
            }
        } else if (under()) {
            MenuStates.checkInventory(
                    NativeBatch.setSlots(
                            NativeBatch.Holder.ownMenu(player.getUniqueId()), index, new ItemStack[] {stack}),
                    "InventoryView.setItem");
        } else if (closed) {
            VInventory shown = shown();
            if (shown != null) shown.put(index, stack);
        } else {
            Inventory container = stack == null || stack.getAmount() == 1 ? null : container();
            if (container != null) {
                int most = Math.min(container.getMaxStackSize(), stack.getMaxStackSize());
                if (stack.getAmount() > most) stack.setAmount(most);
            }
            player.sendMenuSlot(menuIndex(index), stack);
        }
    }

    /** The inventory of the container block the server opened this menu for, null for any other menu. */
    private Inventory container() {
        return bound == null
                        && opener != null
                        && opener.getBlock().getState(false) instanceof org.bukkit.block.Container c
                        && c.getInventory().getSize() == size
                ? c.getInventory()
                : null;
    }

    /** As on Paper, a container has one limit, which the slots of every menu over it follow. */
    @Override
    public int getMaxStackSize() {
        Inventory container = container();
        return container == null ? super.getMaxStackSize() : container.getMaxStackSize();
    }

    @Override
    public void setMaxStackSize(int size) {
        super.setMaxStackSize(size);
        Inventory container = container();
        if (container != null) container.setMaxStackSize(size);
    }

    @Override
    void putAll(int first, VItemStack[] stacks) {
        NativeBatch.checkStacks(stacks);
        super.putAll(first, stacks);
    }

    /** Whether no slot of the menu has a stack staged (a menu the server has not opened yet is empty). */
    boolean stagedEmpty() {
        if (staged != null) {
            for (VItemStack v : staged) {
                if (v != null && !v.isEmpty()) return false;
            }
        }
        return true;
    }

    @Override
    public int getSize() {
        return size;
    }

    @Override
    public List<HumanEntity> getViewers() {
        // As on Paper: nobody once it closed, nor the player's own menu while another one is open over it.
        if (building || closed || type == InventoryType.CRAFTING && player.openView != null) return List.of();
        return chest == null ? List.of(player) : chest.getViewers();
    }

    @Override
    public InventoryType getType() {
        return type;
    }

    /**
     * As on Paper: the container block's state (a double chest's {@code DoubleChest}) for a
     * container's menu, the player for its own inventory, else none.
     */
    @Override
    public InventoryHolder getHolder() {
        if (type == InventoryType.CRAFTING || type == InventoryType.ENDER_CHEST) {
            return player;
        }
        return opener != null && opener.getBlock().getState() instanceof org.bukkit.block.Container c
                ? c.getInventory().getHolder()
                : null;
    }

    /** The block the menu belongs to (a double chest's middle, as its inventory's), null for none. */
    @Override
    public Location getLocation() {
        if (opener == null) {
            return super.getLocation();
        }
        return opener.getBlock().getState() instanceof org.bukkit.block.Container c
                ? c.getInventory().getLocation()
                : opener.clone();
    }
}

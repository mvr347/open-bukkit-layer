// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.Location;
import org.bukkit.entity.HumanEntity;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryView;
import org.bukkit.inventory.ItemStack;

/**
 * A player's open menu as Bukkit sees it: the container ({@code top}) and the player's inventory
 * ({@code bottom}) with Bukkit's raw slot numbers, which are the menu's slot numbers.
 */
public abstract class VInventoryView implements InventoryView {
    final VPlayer player;
    final VInventory top;
    Component title;
    private ItemStack cursor;
    /** The container id of the menu the layer opened for this view (0: not opened by the layer). */
    int containerId;
    /** The container id of the menu that shows it, also of one the server opened. */
    int window;

    long session;
    /** The session {@link VMenuTarget#prepare} asked the block's lock for, 0 for none. */
    long prepared;
    /** A plugin let the player open the locked block ({@link MenuLocks}). */
    boolean unlocked;

    boolean checkReachable;
    boolean directTrade;
    boolean remote;
    boolean scheduled;
    /** A plugin made it of a menu type: its empty slots give air also where the inventory gives null. */
    boolean ofMenuType;
    /** Its player was dead already when a plugin opened it. */
    boolean openedDead;

    /** The player whose inventory is the top left the world or the server, which closes this view. */
    boolean ownerLeft;

    VMenuTarget target;
    VCustomInventory backing;
    VCustomInventory[] fallback;
    /** Paper's view validator ({@code InventoryViewBuilder.validator}), null for none. */
    java.util.function.Predicate<? super org.bukkit.entity.HumanEntity> validator;

    /** Tests the validator every tick while the view is open; false closes it ({@code CANT_USE}). */
    void watchValidator() {
        // Paper's lectern menu closes once its book is gone.
        boolean lectern = this instanceof VMenuViews.Lectern && backing != null;
        if (validator == null && !lectern) {
            return;
        }
        java.util.function.Predicate<VPlayer> test = p -> {
            if (lectern) {
                ItemStack book = top.getItem(0);
                if (book == null
                        || !book.hasData(io.papermc.paper.datacomponent.DataComponentTypes.WRITABLE_BOOK_CONTENT)
                                && !book.hasData(
                                        io.papermc.paper.datacomponent.DataComponentTypes.WRITTEN_BOOK_CONTENT))
                    return false;
            }
            return validator == null || validator.test(p);
        };
        VScheduler.Task[] task = new VScheduler.Task[1];
        task[0] = Layer.server.scheduler.sync(
                null,
                () -> {
                    if (player.openView != this) {
                        task[0].cancel();
                    } else if (!test.test(player)) {
                        task[0].cancel();
                        player.closeInventory(org.bukkit.event.inventory.InventoryCloseEvent.Reason.CANT_USE);
                    }
                },
                1,
                1,
                VScheduler.GLOBAL);
    }

    /** A crafter's grid slots, and its result's slot in the menu: behind the player's slots. */
    static final int CRAFTER_GRID = 9;

    static final int CRAFTER_RESULT = 45;

    /** The menu's slots ahead of the player's. */
    int topSlots() {
        return top instanceof VPlayerInventory ? VPlayerInventory.STORAGE : viewTopSlots();
    }

    /**
     * The slots the view's numbers give the top: as on Paper, all of its size. A player's inventory as the top has
     * more than its menu shows, so the menu's slots from 36 on are the player's below but armour and shifted ones
     * in the view.
     */
    private int viewTopSlots() {
        return crafter() ? CRAFTER_GRID : top.getSize();
    }

    /**
     * Whether Paper's view reads and writes the inventories, not the menu's slots: that of an inventory a plugin
     * opened that no block or entity shows a menu of.
     */
    private boolean ofInventories() {
        return top instanceof VCustomInventory custom && !custom.likeBlock() && !ofMenuType
                || top instanceof VEnderChest
                || top instanceof VPlayerInventory;
    }

    /** Whether the view shows a crafter's menu with its result. */
    private boolean crafter() {
        return top.getType() == InventoryType.CRAFTER && top.getSize() > CRAFTER_GRID;
    }

    boolean crafterResult(int rawSlot) {
        return rawSlot == CRAFTER_RESULT && crafter();
    }

    /** The slots of the menu itself, which the view's numbers of the armour and off hand exceed. */
    private int menuSlots() {
        return own() ? 46 : crafter() ? CRAFTER_RESULT + 1 : topSlots() + 36;
    }

    protected VInventoryView(VPlayer player, VInventory top, Component title) {
        this.player = player;
        this.top = top;
        this.title = title == null ? Component.empty() : title;
    }

    static VInventoryView create(VPlayer player, VInventory top, Component title) {
        if (top instanceof VBlockInventory block) top = block.shownTo(player);
        else if (top instanceof VCustomInventory custom) top = custom.shownTo(player);
        try {
            @SuppressWarnings("unchecked")
            Class<VInventoryView> typed = top instanceof VMenuInventory m
                    ? (Class<VInventoryView>) VMenuViews.viewClass(m.menuType)
                    : top instanceof VCustomInventory custom
                            ? custom.onlyScreen()
                                    ? null
                                    : (Class<VInventoryView>) VMenuViews.viewClass(custom.menuType())
                            : top instanceof VBlockInventory block && block.menuType() != null
                                    ? (Class<VInventoryView>) VMenuViews.viewClass(block.menuType())
                                    : null;
            VInventoryView view = Impl.of(typed != null ? typed : VInventoryView.class)
                    .getDeclaredConstructor(VPlayer.class, VInventory.class, Component.class)
                    .newInstance(player, top, title);
            VMenuViews.bind(view);
            return view;
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    boolean own() {
        return top.getType() == InventoryType.CRAFTING;
    }

    /** The menu the client shows: none for the player's own inventory and entities' inventories. */
    @Override
    public org.bukkit.inventory.MenuType getMenuType() {
        if (own() || top instanceof VMountInventory || top instanceof VMobInventory) {
            return null;
        }
        return menuTypeOf(top);
    }

    /**
     * The menu the client shows for an inventory as the top of a view (CraftBukkit's {@code
     * CraftContainer.getNotchInventoryType}); null when it has no menu of its own.
     */
    public static org.bukkit.inventory.MenuType menuTypeOf(Inventory top) {
        String key = top instanceof VMenuInventory m
                ? m.menuType
                : top instanceof VPlayerInventory
                        ? "minecraft:generic_9x4"
                        : top instanceof VCustomInventory || top.getType() == InventoryType.CHEST
                                ? VCustomInventory.menuType(top.getType().name(), top.getSize())
                                : null;
        if (key != null) {
            org.bukkit.NamespacedKey k = org.bukkit.NamespacedKey.fromString(key);
            return k == null ? null : org.bukkit.Registry.MENU.get(k);
        }
        return top.getType().getMenuType();
    }

    @Override
    public Inventory getTopInventory() {
        return top;
    }

    @Override
    public Inventory getBottomInventory() {
        return player.getInventory();
    }

    @Override
    public HumanEntity getPlayer() {
        return player;
    }

    @Override
    public InventoryType getType() {
        // Paper: a creative player's own inventory is the CREATIVE view.
        return own() && player.getGameMode() == org.bukkit.GameMode.CREATIVE ? InventoryType.CREATIVE : top.getType();
    }

    @Override
    public Inventory getInventory(int rawSlot) {
        if (rawSlot == OUTSIDE || rawSlot == -1) {
            return null;
        }
        if (rawSlot < 0 || rawSlot >= countSlots()) {
            // as Paper: a slot the view does not have
            throw new IllegalArgumentException("Slot " + rawSlot + " is not in the view (" + countSlots() + " slots)");
        }
        return rawSlot < viewTopSlots() || crafterResult(rawSlot) ? top : getBottomInventory();
    }

    @Override
    public int convertSlot(int rawSlot) {
        int n = viewTopSlots();
        if (rawSlot < n) {
            return rawSlot;
        }
        if (own()) {
            if (rawSlot < 9) {
                return 39 - (rawSlot - 5);
            }
            if (rawSlot < 36) {
                return rawSlot;
            }
            return rawSlot < 45 ? rawSlot - 36 : rawSlot - 5;
        }
        int r = rawSlot - n;
        return r < 27 ? r + 9 : r - 27;
    }

    /** As Paper types the raw slots, by the view's type and the top's size. */
    @Override
    public InventoryType.SlotType getSlotType(int slot) {
        if (slot < 0) {
            return InventoryType.SlotType.OUTSIDE;
        }
        InventoryType type = getType();
        if (slot < top.getSize()) {
            if (slot == VMenuViews.resultSlot(type)) {
                return InventoryType.SlotType.RESULT;
            }
            if (slot == VMenuViews.fuelSlot(type)) {
                return InventoryType.SlotType.FUEL;
            }
            return VMenuViews.craftingSlots(type) ? InventoryType.SlotType.CRAFTING : InventoryType.SlotType.CONTAINER;
        }
        boolean quickbar;
        switch (type) {
            case CRAFTING -> {
                if (slot < 9) {
                    return InventoryType.SlotType.ARMOR;
                }
                quickbar = slot > 35;
            }
            case CRAFTER -> {
                if (slot == CRAFTER_RESULT) {
                    return InventoryType.SlotType.RESULT;
                }
                quickbar = slot > 35;
            }
            // under any other menu the hot bar starts two slots late
            default -> quickbar = slot >= top.getSize() + getBottomInventory().getSize() - 14;
        }
        return quickbar ? InventoryType.SlotType.QUICKBAR : InventoryType.SlotType.CONTAINER;
    }

    @Override
    public ItemStack getItem(int slot) {
        boolean ofInventories = ofInventories();
        if (!ofInventories && slot >= menuSlots()) {
            // as Paper: the menu has no such slot
            throw new IndexOutOfBoundsException("Index " + slot + " out of bounds for length " + menuSlots());
        }
        Inventory inv = getInventory(slot);
        if (inv == null) {
            return null;
        }
        // the menu slot's stack as Paper mirrors it: an empty one is air, not null; the inventories'
        // own stacks are null for an empty slot
        ItemStack item = inv.getItem(convertSlot(slot));
        return item == null && !ofInventories ? VItemStack.empty() : item;
    }

    @Override
    public void setItem(int slot, ItemStack item) {
        if (ofInventories()) {
            Inventory inv = getInventory(slot);
            if (inv != null) {
                inv.setItem(convertSlot(slot), item);
            } else if (item != null && !item.isEmpty()) {
                scatter(item);
            }
            return;
        }
        if (slot >= menuSlots()) {
            // as Paper: the menu has no such slot
            throw new IndexOutOfBoundsException("Index " + slot + " out of bounds for length " + menuSlots());
        }
        if (slot >= 0) {
            getInventory(slot).setItem(convertSlot(slot), item);
        } else if (item != null && !item.isEmpty()) {
            // as Paper: any negative slot is outside, the player drops the stack
            dropOutside(item);
        }
    }

    /**
     * Outside a view of inventories: as on Paper the stack falls at the player's feet like a broken container's
     * ({@code Containers.dropItemStack}), which no {@code PlayerDropItemEvent} announces.
     */
    private void scatter(ItemStack item) {
        var random = java.util.concurrent.ThreadLocalRandom.current();
        Location at = player.getLocation().toBlockLocation();
        at.add(0.125 + random.nextDouble() * 0.75, random.nextDouble() * 0.75, 0.125 + random.nextDouble() * 0.75);
        ItemStack left = item.clone();
        while (left.getAmount() > 0) {
            ItemStack part = left.asQuantity(Math.min(left.getAmount(), random.nextInt(21) + 10));
            left.setAmount(left.getAmount() - part.getAmount());
            player.getWorld().dropItem(at, part, e -> {
                e.setPickupDelay(0);
                e.setVelocity(new org.bukkit.util.Vector(spread(random), 0.2 + spread(random), spread(random)));
            });
        }
    }

    /** {@code RandomSource.triangle} around 0 as the drops of containers fly. */
    private static double spread(java.util.random.RandomGenerator random) {
        double up = random.nextDouble();
        return 0.11485000171139836 * (up - random.nextDouble());
    }

    /**
     * Outside the menu: the player drops the stack as Paper's view does ({@code Player.drop}):
     * {@code PlayerDropItemEvent} with the item before it enters the world, from the eyes, picked
     * up after 2 seconds.
     */
    private void dropOutside(ItemStack item) {
        Location at = player.getLocation();
        at.setY(at.getY() + player.getEyeHeight() - 0.3);
        if (!Events.listens(org.bukkit.event.player.PlayerDropItemEvent.class)) {
            player.getWorld().dropItem(at, item.clone(), e -> {
                e.setPickupDelay(40);
                e.setThrower(player.getUniqueId());
            });
            return;
        }
        java.util.Map<String, Object> nbt = new java.util.LinkedHashMap<>();
        nbt.put("Item", VEntityKinds.itemNbt(item));
        nbt.put("PickupDelay", (short) 40);
        nbt.put("Thrower", VEntityKinds.uuidNbt(player.getUniqueId()));
        var drop = (org.bukkit.entity.Item)
                VWorldGaps.Unspawned.create((VWorld) player.getWorld(), org.bukkit.entity.EntityType.ITEM, at, nbt);
        if (ApiEvents.call(new org.bukkit.event.player.PlayerDropItemEvent(player, drop))) {
            if (VWorldGaps.Unspawned.spawn(drop, null, player.getWorld()) == null && !WorldEvents.spawnCancelled())
                throw new IllegalStateException("Could not drop item outside menu");
        }
    }

    @Override
    public ItemStack getCursor() {
        if (player.openView == this || own() && player.openView == null) {
            // the player's own inventory is open: its cursor is the player's
            return player.getItemOnCursor();
        }
        return cachedCursor();
    }

    ItemStack cachedCursor() {
        return cursor == null ? VItemStack.empty() : cursor;
    }

    @Override
    public void setCursor(ItemStack item) {
        if (player.openView == this || own() && player.openView == null) {
            player.setItemOnCursor(item);
        } else {
            cursor = item;
        }
    }

    void cursor(ItemStack item) {
        cursor = item;
    }

    @Override
    public int countSlots() {
        return top.getSize() + getBottomInventory().getSize();
    }

    @Override
    public void close() {
        player.closeInventory();
    }

    @Override
    public void open() {
        if (own()) {
            // as Paper: the player's own inventory is no menu to open
            throw new IllegalArgumentException("The player's own inventory view cannot be opened");
        }
        player.openInventory(this);
    }

    /** A data slot of the menu (furnace progress, enchantment offers): only while the player has this view open. */
    @Override
    public boolean setProperty(Property prop, int value) {
        java.util.Objects.requireNonNull(prop, "prop");
        if (player.getOpenInventory().getTopInventory() != top) {
            return false;
        }
        return player.setWindowProperty(prop, value);
    }

    @Override
    public Component title() {
        return title;
    }

    @Override
    public String getTitle() {
        return LegacyComponentSerializer.legacySection().serialize(title);
    }

    @Override
    public String getOriginalTitle() {
        return getTitle();
    }

    @Override
    public void setTitle(String title) {
        if (own()) {
            throw new IllegalArgumentException("The player's own inventory has no title to change");
        }
        this.title = Texts.legacy(title);
        if (player.openView == this) {
            player.sendMenuTitle(this.title);
        }
    }
}

// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.JAVA_LONG;

import java.lang.foreign.MemorySegment;
import java.util.ArrayList;
import java.util.List;
import net.kyori.adventure.text.Component;
import org.bukkit.entity.HumanEntity;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.inventory.InventoryHolder;
import org.openbukkit.abi.SoulCore;
import org.openbukkit.abi.SoulInventories;
import org.openbukkit.jvm.Native;

/**
 * An inventory a plugin created ({@code Bukkit.createInventory}): its items live here. While
 * players look at it, they live in a container of the server ({@code inventories.create_container})
 * that the menus of all viewers share, as on Paper: their clicks change it at once (no two viewers
 * take the same stack), plugin changes reach every viewer with the next tick, and what players
 * put in stays when they close the menu. The storage of a block that is gone ({@link VirtualStorage})
 * keeps its container until the plugin forgets it.
 */
public abstract class VCustomInventory extends VInventory {
    final InventoryType type;
    final InventoryHolder holder;
    volatile Component title;
    /** {@link #title} as the plugin gave it, null for a component. */
    private volatile String text;

    private final VItemStack[] items;
    final List<HumanEntity> viewers = new java.util.concurrent.CopyOnWriteArrayList<>();
    /** The server's container while players look at it (0: none) and the version of it {@link #items} holds. */
    private long container;

    private long seen;
    /** The block this is the storage of once it is gone. */
    VirtualStorage.Block block;
    /** The inventory whose crafter menu this is the top of, with the menu's result as slot 9; null for any other. */
    private VCustomInventory of;

    private CrafterResult menu;

    protected VCustomInventory(InventoryType type, int size, InventoryHolder holder, Component title) {
        this.type = type;
        this.holder = holder;
        this.title = title == null ? defaultTitle() : title;
        this.items = new VItemStack[size];
    }

    /**
     * Whether Paper makes this inventory as the block's container (its {@code CraftInventoryCreator}):
     * its menu is the block's own one. With a holder it is a plain inventory.
     */
    final boolean likeBlock() {
        return holder == null
                && switch (type) {
                    case DISPENSER, DROPPER, FURNACE, BLAST_FURNACE, SMOKER, BREWING, HOPPER, CRAFTER -> true;
                    default -> false;
                };
    }

    /**
     * Whether Paper opens this inventory as its own {@code CraftContainer}: the menu shows its slots and
     * a plain view, and nothing of the block works.
     */
    final boolean onlyScreen() {
        return type == InventoryType.BEACON
                || type == InventoryType.LECTERN
                || VMenuTypes.workstation(menuType().substring("minecraft:".length())) != null;
    }

    /**
     * Whether this inventory's menu computes results: as on Paper, a grindstone's and a loom's have slots of their
     * own, which start empty, and neither show nor change this inventory's items. What a player leaves in them
     * comes back to the player (Paper loses it).
     */
    final boolean placeless() {
        return (type == InventoryType.GRINDSTONE || type == InventoryType.LOOM) && NativeProps.hasPlacelessMenus();
    }

    private Component defaultTitle() {
        return likeBlock() ? MenuLocks.containerName(type) : type.defaultTitle();
    }

    /** Takes a title given as a string, which the views of a plain inventory return unchanged. */
    final VCustomInventory titled(String title) {
        if (likeBlock()) {
            retitle(title.isEmpty() ? null : Texts.fromString(title));
        } else {
            retitle(Texts.legacy(title));
            text = title;
        }
        return this;
    }

    /** The legacy string of the title a view of this inventory opened with. */
    final String legacy(Component shown) {
        if (likeBlock()) {
            return Texts.toLegacy(shown);
        }
        String given = text;
        return given != null && shown == title
                ? given
                : net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer.legacySection()
                        .serialize(shown);
    }

    /** The inventory as the top of a player's menu: a crafter's has its result as well, as on Paper. */
    VCustomInventory shownTo(VPlayer player) {
        if (type != InventoryType.CRAFTER || menu != null || !likeBlock()) return this;
        VCustomInventory shown = create(type, items.length, null, title);
        shown.of = this;
        shown.menu = new CrafterResult(player);
        return shown;
    }

    /** The inventory that holds the items: this one, for a menu's top the one it shows. */
    VCustomInventory store() {
        return of != null ? of : this;
    }

    private boolean result(int index) {
        return menu != null && index == items.length;
    }

    @Override
    CrafterResult crafterResult() {
        return menu;
    }

    @Override
    int contentsSize() {
        return items.length;
    }

    /** As on Paper, a menu's top equals the inventory it shows. */
    @Override
    public boolean equals(Object o) {
        return o instanceof VCustomInventory other && other.store() == store();
    }

    @Override
    public int hashCode() {
        return System.identityHashCode(store());
    }

    /**
     * Changes the title the next viewer sees (open menus keep theirs), for the layer's plugin
     * adapters: CraftBukkit plugins set it in the field of the inventory's container (Duels).
     */
    public void retitle(Component title) {
        text = null;
        this.title = title == null ? defaultTitle() : title;
    }

    /** The title the next viewer sees (CraftBukkit's menus of this inventory show it). */
    public Component currentTitle() {
        return title;
    }

    static VCustomInventory create(InventoryType type, int size, InventoryHolder holder, Component title) {
        try {
            Class<?> iface = switch (type) {
                case FURNACE, SMOKER, BLAST_FURNACE -> InventorySlots.Furnace.class;
                case BREWING -> InventorySlots.Brewer.class;
                case LECTERN -> InventorySlots.Lectern.class;
                case CRAFTER -> org.bukkit.inventory.CrafterInventory.class;
                default -> null;
            };
            var impl = iface == null ? Impl.of(VCustomInventory.class) : Impl.of(VCustomInventory.class, iface);
            return impl.getDeclaredConstructor(InventoryType.class, int.class, InventoryHolder.class, Component.class)
                    .newInstance(type, size, holder, title);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    /** The server's menu type for this inventory. */
    String menuType() {
        return menuType(type.name(), items.length);
    }

    /** The server's menu type for an inventory type (by name) and size. */
    static String menuType(String type, int size) {
        return switch (type) {
            case "DISPENSER", "DROPPER" -> "minecraft:generic_3x3";
            case "FURNACE" -> "minecraft:furnace";
            case "BLAST_FURNACE" -> "minecraft:blast_furnace";
            case "SMOKER" -> "minecraft:smoker";
            case "BREWING" -> "minecraft:brewing_stand";
            case "LECTERN" -> "minecraft:lectern";
            case "CRAFTER" -> "minecraft:crafter_3x3";
            case "HOPPER" -> "minecraft:hopper";
            case "SHULKER_BOX" -> "minecraft:shulker_box";
            case "WORKBENCH" -> "minecraft:crafting";
            case "ENCHANTING" -> "minecraft:enchantment";
            case "ANVIL" -> "minecraft:anvil";
            case "SMITHING", "SMITHING_NEW" -> "minecraft:smithing";
            case "BEACON" -> "minecraft:beacon";
            case "LOOM" -> "minecraft:loom";
            case "CARTOGRAPHY" -> "minecraft:cartography_table";
            case "GRINDSTONE" -> "minecraft:grindstone";
            case "STONECUTTER" -> "minecraft:stonecutter";
            case "PLAYER" -> "minecraft:generic_9x4";
            default -> "minecraft:generic_9x" + Math.max(1, Math.min(6, (size + 8) / 9));
        };
    }

    /**
     * The server's container of this inventory, made with the items when the first viewer opens
     * it; 0 when the server has none.
     */
    synchronized long container() {
        if (container != 0) {
            return container;
        }
        var s = Native.scratch();
        MemorySegment out = s.alloc(8);
        MenuStates.checkInventory(SoulInventories.create_container(Native.plugin, items.length, out), "Inventory.open");
        container = out.get(JAVA_LONG, 0);
        try {
            if (getMaxStackSize() != 99) limitContainer();
            for (int i = 0; i < items.length; i++) {
                if (items[i] != null && !items[i].isEmpty()) write(i, items[i]);
            }
        } catch (RuntimeException e) {
            SoulInventories.release_container(Native.plugin, container);
            container = 0;
            throw e;
        }
        if (block != null) Layer.server.virtualStorage.retain(this, container);
        seen = version();
        return container;
    }

    /** Only ordinary inventories release the host container with their last viewer. */
    synchronized void viewerLeft(HumanEntity viewer) {
        viewers.remove(viewer);
        if (viewers.isEmpty() && container != 0 && block == null) {
            refresh();
            SoulInventories.release_container(Native.plugin, container);
            container = 0;
        }
    }

    private long version() {
        MemorySegment out = Native.scratch().alloc(8);
        MenuStates.checkInventory(
                SoulInventories.container_version(Native.plugin, container, out), "Inventory.version");
        return out.get(JAVA_LONG, 0);
    }

    /** Reads the container's slots again when clicks or other changes changed them. */
    private void refresh() {
        long v = version();
        if (v == seen) {
            return;
        }
        for (int i = 0; i < items.length; i++) {
            MemorySegment out = Native.scratch().alloc(8);
            MenuStates.checkInventory(
                    SoulInventories.container_slot(Native.plugin, container, i, out), "Inventory.getItem");
            String snbt = Api.takeInventory(out.get(JAVA_LONG, 0));
            items[i] = snbt.isEmpty() ? null : VItemStack.fromSnbt(snbt);
        }
        if (v != version()) MenuStates.checkInventory(SoulCore.STATUS_ERROR, "Inventory changed during read");
        seen = v;
    }

    private void write(int index, VItemStack stack) {
        try (StackHandles handles = new StackHandles(1, Api::inventoryStack)) {
            MenuStates.checkInventory(
                    SoulInventories.set_container_slot(Native.plugin, container, index, handles.of(stack)),
                    "Inventory.setItem");
        }
    }

    @Override
    VItemStack slot(int index) {
        // Without the lock: the menu's result slot is the world's.
        if (result(index)) return menu.slot(this, index);
        if (of != null) return of.slot(index);
        synchronized (this) {
            if (container != 0) {
                refresh();
            }
            VItemStack v = items[index];
            return v == null ? null : v.mirror(this, index);
        }
    }

    /** The slots hold the stacks themselves: a mirror writes through while it is still in its slot. */
    @Override
    public String writeBack(int index, VItemStack stack, String before) {
        if (of != null) return super.writeBack(index, stack, before);
        synchronized (this) {
            if (slot(index) != stack) {
                return null;
            }
            // As on Paper, a change of the stack itself is not cut to the limit.
            store(index, stack.isEmpty() ? null : stack);
            return "";
        }
    }

    @Override
    public int getMaxStackSize() {
        return of != null ? of.getMaxStackSize() : super.getMaxStackSize();
    }

    @Override
    public synchronized void setMaxStackSize(int size) {
        if (of != null) {
            of.setMaxStackSize(size);
            return;
        }
        super.setMaxStackSize(size);
        if (container != 0) limitContainer();
    }

    /** The clicks of the viewers leave what is above the limit where it was. */
    private void limitContainer() {
        if (!NativeProps.hasContainerLimits()) return;
        MenuStates.checkInventory(
                SoulInventories.set_container_max_stack(Native.plugin, container, getMaxStackSize()),
                "Inventory.setMaxStackSize");
    }

    /**
     * What a slot keeps of a stack a plugin puts in: no more than the limit. As on Paper, a block's
     * container also cuts it to the item's own maximum, a plain inventory ignores a limit of 0.
     */
    private VItemStack limited(VItemStack stack) {
        if (stack == null) return null;
        int most = getMaxStackSize();
        if (block != null || likeBlock()) most = Math.min(most, stack.getMaxStackSize());
        else if (most == 0) return stack;
        if (stack.getAmount() > most) stack.setAmount(most);
        return stack.isEmpty() ? null : stack;
    }

    @Override
    void put(int index, VItemStack stack) {
        store(index, result(index) || of != null ? stack : limited(stack));
    }

    private void store(int index, VItemStack stack) {
        if (result(index)) {
            menu.put(this, stack);
        } else if (of != null) {
            of.put(index, stack);
        } else {
            storeHere(index, stack);
        }
    }

    private synchronized void storeHere(int index, VItemStack stack) {
        if (container != 0) {
            refresh();
            write(index, stack);
            long v = version();
            // Only this change since the last read: the items stay current without reading them.
            if (v == seen + 1) {
                seen = v;
            }
        }
        items[index] = stack;
    }

    @Override
    void putAll(int first, VItemStack[] stacks) {
        if (of != null) of.putAll(first, stacks);
        else putAllHere(first, stacks);
    }

    private synchronized void putAllHere(int first, VItemStack[] stacks) {
        for (int i = 0; i < stacks.length; i++) stacks[i] = limited(stacks[i]);
        if (container != 0) {
            refresh();
            withHandles(
                    stacks,
                    (i, handle) -> MenuStates.checkInventory(
                            SoulInventories.set_container_slot(Native.plugin, container, first + i, handle),
                            "Inventory.setItem"));
            long v = version();
            // Only these changes since the last read: the items stay current without reading them.
            if (v == seen + stacks.length) {
                seen = v;
            }
        }
        System.arraycopy(stacks, 0, items, first, stacks.length);
    }

    @Override
    public int getSize() {
        return menu != null ? items.length + 1 : items.length;
    }

    @Override
    public List<HumanEntity> getViewers() {
        return new ArrayList<>(store().viewers);
    }

    @Override
    public InventoryType getType() {
        return type;
    }

    @Override
    public InventoryHolder getHolder() {
        return holder;
    }
}

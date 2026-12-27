// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.bukkit.entity.HumanEntity;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.openbukkit.jvm.Native;

/**
 * The inventory of a container block (a chest, a furnace, a jukebox, ...): its items are the
 * block entity's {@code Items} list (or its one item, e.g. a jukebox's record). The live
 * inventory ({@code Container.getInventory}) reads and writes the block entity at once; the
 * snapshot's ({@code getSnapshotInventory}) reads and changes its block state, which writes it on
 * {@code update()}.
 */
public abstract class VBlockInventory extends VInventory {
    final VWorld world;
    final int x;
    final int y;
    final int z;
    final InventoryType type;
    private final int size;
    /** The key of the one item of a single-item container, null for an {@code Items} list. */
    private final String single;
    /** The block state whose snapshot holds the items; null for the live inventory. */
    private final VTileState snapshot;

    private VTileState bound;
    /** See {@link #holder}. */
    private final NativeBatch.Holder liveHolder;
    /**
     * The live slots as the callback's thread last read them, never handed out (callers get
     * copies), and the read epoch they were read in: no host call and no callback ran since
     * while {@link Native#epoch} is unchanged, so nothing can have changed the block entity
     * (#1413: never kept past that). Only that thread reads and writes them.
     */
    private VItemStack[] liveRead;

    private long liveEpoch;
    /** Whether {@link #liveRead} was read as {@code getItem} reads, after rolling a loot table. */
    private boolean liveRolled;

    private volatile VCustomInventory reserve;
    private volatile boolean removed;
    /**
     * The block entity this live inventory was made for, once its block is gone from its loaded
     * chunk: as Paper, later writes land in the removed block entity, never in the world. Empty at
     * first (breaking the block dropped its items); null while the block entity is there.
     */
    private volatile VCustomInventory removedEntity;

    /** The result (slot 9) of the player's crafter menu this is the top of; null for the block's inventory. */
    private CrafterResult menu;

    /** The inventory as the top of a player's menu: a crafter's has its result as well. */
    VInventory shownTo(VPlayer player) {
        if (type != InventoryType.CRAFTER || menu != null || snapshot == null && !live()) return this;
        try {
            VBlockInventory shown = getClass()
                    .getDeclaredConstructor(
                            VWorld.class,
                            int.class,
                            int.class,
                            int.class,
                            InventoryType.class,
                            int.class,
                            String.class,
                            VTileState.class)
                    .newInstance(world, x, y, z, type, size, single, snapshot);
            shown.bound = bound;
            shown.menu = new CrafterResult(player);
            return shown;
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    private boolean result(int index) {
        return menu != null && index == size;
    }

    @Override
    CrafterResult crafterResult() {
        return menu;
    }

    @Override
    int contentsSize() {
        return size;
    }

    synchronized VCustomInventory reserve(long handle, int identity) {
        if (reserve == null)
            reserve = Layer.server.virtualStorage.reserve(new VirtualStorage.Block(handle, x, y, z, identity), this);
        return reserve;
    }

    private VCustomInventory independent() {
        if (snapshot != null) return snapshot.contents;
        VCustomInventory store = reserve;
        if (store == null) {
            if (bound != null && removedEntity == null && !bound.targetThere()) removedEntity();
            return removedEntity;
        }
        if (!removed && !VMenuTarget.original(store.block)) removed = true;
        return removed ? store : removedEntity;
    }

    String menuType() {
        return switch (type) {
            case LECTERN -> "minecraft:lectern";
            case CRAFTER -> "minecraft:crafter_3x3";
            case FURNACE -> "minecraft:furnace";
            case BLAST_FURNACE -> "minecraft:blast_furnace";
            case SMOKER -> "minecraft:smoker";
            case BREWING -> "minecraft:brewing_stand";
            case CHEST, BARREL, SHULKER_BOX, DISPENSER, DROPPER, HOPPER -> VCustomInventory.menuType(type.name(), size);
            default -> null;
        };
    }

    boolean live() {
        return snapshot == null && world != null && (bound == null || independent() == null);
    }

    protected VBlockInventory(
            VWorld world, int x, int y, int z, InventoryType type, int size, String single, VTileState snapshot) {
        this.world = world;
        this.x = x;
        this.y = y;
        this.z = z;
        this.type = type;
        this.size = size;
        this.single = single;
        this.snapshot = snapshot;
        this.liveHolder = snapshot == null ? NativeBatch.Holder.blockEntity(world, x, y, z) : null;
    }

    /** The inventory of a block entity kind (its id, e.g. {@code minecraft:furnace}); null for a kind without one. */
    static VBlockInventory create(VTileState state, String kind, boolean live) {
        live = state.isPlaced() && (live || !state.isSnapshot());
        Layout l = layout(kind);
        if (l == null) {
            return null;
        }
        try {
            Class<? extends VBlockInventory> c =
                    l.slots == null ? Impl.of(VBlockInventory.class) : Impl.of(VBlockInventory.class, l.slots);
            VBlockInventory inventory = c.getDeclaredConstructor(
                            VWorld.class,
                            int.class,
                            int.class,
                            int.class,
                            InventoryType.class,
                            int.class,
                            String.class,
                            VTileState.class)
                    .newInstance(state.world, state.x, state.y, state.z, l.type, l.size, l.single, live ? null : state);
            if (!state.isSnapshot()) {
                state.requireTarget();
                inventory.bound = state;
            }
            if (!live && inventory.menuType() != null) state.inventoryKey = l.single == null ? "Items" : l.single;
            return inventory;
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    /** The shape of a kind of container. */
    private record Layout(InventoryType type, int size, String single, Class<?> slots) {}

    private static Layout layout(String kind) {
        return switch (kind) {
            case "minecraft:chest", "minecraft:trapped_chest" -> new Layout(InventoryType.CHEST, 27, null, null);
            case "minecraft:barrel" -> new Layout(InventoryType.BARREL, 27, null, null);
            case "minecraft:shulker_box" -> new Layout(InventoryType.SHULKER_BOX, 27, null, null);
            case "minecraft:dispenser" -> new Layout(InventoryType.DISPENSER, 9, null, null);
            case "minecraft:dropper" -> new Layout(InventoryType.DROPPER, 9, null, null);
            case "minecraft:hopper" -> new Layout(InventoryType.HOPPER, 5, null, null);
            case "minecraft:crafter" ->
                new Layout(InventoryType.CRAFTER, 9, null, org.bukkit.inventory.CrafterInventory.class);
            case "minecraft:furnace" -> new Layout(InventoryType.FURNACE, 3, null, InventorySlots.Furnace.class);
            case "minecraft:blast_furnace" ->
                new Layout(InventoryType.BLAST_FURNACE, 3, null, InventorySlots.Furnace.class);
            case "minecraft:smoker" -> new Layout(InventoryType.SMOKER, 3, null, InventorySlots.Furnace.class);
            case "minecraft:brewing_stand" -> new Layout(InventoryType.BREWING, 5, null, InventorySlots.Brewer.class);
            case "minecraft:shelf" -> new Layout(InventoryType.SHELF, 3, null, InventorySlots.Shelf.class);
            case "minecraft:chiseled_bookshelf" ->
                new Layout(InventoryType.CHISELED_BOOKSHELF, 6, null, InventorySlots.Bookshelf.class);
            case "minecraft:jukebox" ->
                new Layout(InventoryType.JUKEBOX, 1, "RecordItem", InventorySlots.Jukebox.class);
            case "minecraft:lectern" -> new Layout(InventoryType.LECTERN, 1, "Book", InventorySlots.Lectern.class);
            case "minecraft:decorated_pot" ->
                new Layout(InventoryType.DECORATED_POT, 1, "item", InventorySlots.DecoratedPot.class);
            default -> null;
        };
    }

    /** Whether a block entity kind has an inventory. */
    static boolean has(String kind) {
        return layout(kind) != null;
    }

    /** All inventory aliases of one tile snapshot share one independent store. */
    VCustomInventory backing() {
        if (snapshot == null) return independent();
        synchronized (snapshot) {
            if (snapshot.contents == null) {
                VCustomInventory copy = VCustomInventory.create(type, size, (InventoryHolder) snapshot, null);
                copy.setContents(all());
                snapshot.contents = copy;
            }
            return snapshot.contents;
        }
    }

    int[] machineData() {
        if (snapshot == null) return null;
        return switch (type) {
            case FURNACE, BLAST_FURNACE, SMOKER ->
                new int[] {
                    snapshot.getInt("lit_time_remaining", 0),
                    snapshot.getInt("lit_total_time", 0),
                    snapshot.getInt("cooking_time_spent", 0),
                    snapshot.getInt("cooking_total_time", 200)
                };
            case BREWING ->
                new int[] {
                    snapshot.getInt("BrewTime", 0), snapshot.getInt("Fuel", 0), snapshot.getInt("total_brew_time", 400)
                };
            case LECTERN -> new int[] {snapshot.getInt("Page", 0)};
            case CRAFTER -> {
                var flags = new int[10];
                if (snapshot.get("disabled_slots") instanceof int[] disabled)
                    for (int slot : disabled) if (slot >= 0 && slot < 9) flags[slot] = 1;
                flags[9] = snapshot.getInt("triggered", 0);
                yield flags;
            }
            default -> null;
        };
    }

    private Map<String, Object> data() {
        return snapshot != null ? snapshot.nbt() : NativeAccess.blockEntityData(world, x, y, z);
    }

    /** False when the server refused a live write. */
    private boolean write(String key, Object value) {
        if (snapshot == null) return NativeAccess.mergeBlockEntityData(world, x, y, z, Map.of(key, value));
        snapshot.put(key, value);
        return true;
    }

    /** A live write the server refused: to the removed block entity when the block is gone, else an error. */
    private void refused(int first, ItemStack[] stacks) {
        if (!toRemoved(first, stacks)) throw new IllegalStateException("Cannot write block inventory");
    }

    /**
     * Writes to the removed block entity when the block is gone from its loaded chunk (broken, or
     * replaced by a block without block entity): Paper writes there without an error. An unloaded
     * chunk or world keeps the server's answer.
     */
    private boolean toRemoved(int first, ItemStack[] stacks) {
        if (bound != null || !removedFromLoadedChunk()) return false;
        VCustomInventory store = removedEntity();
        for (int i = 0; i < stacks.length; i++) store.setItem(first + i, stacks[i]);
        return true;
    }

    private synchronized VCustomInventory removedEntity() {
        if (removedEntity == null) removedEntity = VCustomInventory.create(type, size, null, null);
        return removedEntity;
    }

    private boolean removedFromLoadedChunk() {
        if (snapshot != null || Layer.server.world(world.id) != world || !world.isChunkLoaded(x >> 4, z >> 4))
            return false;
        int state = NativeAccess.state(world, x, y, z);
        return state >= 0
                && !(Materials.of(state).asBlockType() instanceof org.openbukkit.registry.VBlockType t
                        && t.hasBlockEntity());
    }

    /**
     * The live slots as the server holds them, null for the snapshot's inventory.
     */
    private NativeBatch.Holder holder() {
        return liveHolder;
    }

    /**
     * Writes live slots through the server's container path, as a hopper does (comparators see
     * the change); false when the server has no such call, so that the block entity's data is
     * merged instead.
     */
    private boolean setSlots(int first, ItemStack[] stacks) {
        NativeBatch.Holder h = holder();
        if (h == null) {
            return false;
        }
        int status = NativeBatch.setSlots(h, first, stacks);
        // An older server knows no slot of a lectern: its book is merged.
        if (bound != null && status != NativeBatch.MISSING && !"Book".equals(single))
            Ctx.check(status, "Live block slots");
        return status == org.openbukkit.abi.SoulCore.STATUS_OK;
    }

    /**
     * Paper's {@code maxStack} of a chest, barrel, shulker box, dispenser or dropper: the
     * server keeps it with the block entity (setItem, menu slots and comparators follow it).
     * Other containers and snapshots keep it here.
     */
    @Override
    public int getMaxStackSize() {
        NativeBatch.Holder h = maxStackHolder();
        int max = h == null ? -1 : NativeBatch.maxStack(h);
        return max >= 0 ? max : super.getMaxStackSize();
    }

    @Override
    public void setMaxStackSize(int size) {
        super.setMaxStackSize(size);
        VCustomInventory store = independent();
        if (store != null) store.setMaxStackSize(size);
        if (bound == null || store == null) setLiveMaxStack(size);
    }

    /** The live slots when the server keeps their {@code maxStack}; asked for others it warns in the console. */
    private NativeBatch.Holder maxStackHolder() {
        return switch (type) {
            case CHEST, BARREL, SHULKER_BOX, DISPENSER, DROPPER -> holder();
            default -> null;
        };
    }

    private void setLiveMaxStack(int size) {
        NativeBatch.Holder h = maxStackHolder();
        if (h != null && !"Book".equals(single)) {
            int status = NativeBatch.setMaxStack(h, size);
            if (status == org.openbukkit.abi.SoulCore.STATUS_NOT_FOUND && bound == null && removedFromLoadedChunk())
                return;
            if (status != NativeBatch.MISSING && status != org.openbukkit.abi.SoulCore.STATUS_UNSUPPORTED) {
                Ctx.check(status, "Inventory.setMaxStackSize");
            }
        }
    }

    /**
     * The live slots (one read of the block entity, or the read of the current read epoch on the
     * callback's thread), null for an empty slot; null when the server refused. Shared: copy a
     * stack ({@link VItemStack#copyRead}) before handing it out. {@code rolled}: a loot table is
     * rolled first.
     */
    private VItemStack[] liveSlots(NativeBatch.Holder h, boolean rolled) {
        boolean mine = Ctx.mine();
        if (mine && liveRead != null && liveEpoch == Native.epoch && (liveRolled || !rolled)) {
            return liveRead;
        }
        VItemStack[] stacks = rolled ? NativeBatch.rolledStacks(h, 0, size) : NativeBatch.stacks(h, 0, size);
        if (stacks != null) {
            for (int i = 0; i < stacks.length; i++) {
                if (stacks[i] != null && stacks[i].isEmpty()) stacks[i] = null;
            }
        }
        if (mine) {
            liveRead = stacks;
            liveEpoch = Native.epoch;
            liveRolled = rolled;
        }
        return stacks;
    }

    /** All slots at once, new copies (one read of the block entity). */
    private VItemStack[] all() {
        NativeBatch.Holder h = holder();
        VItemStack[] stacks = h == null ? null : liveSlots(h, false);
        if (stacks != null) {
            VItemStack[] out = new VItemStack[size];
            for (int i = 0; i < size; i++) {
                out[i] = stacks[i] == null ? null : stacks[i].copyRead();
            }
            return out;
        }
        return fromData();
    }

    /** All slots read from the block entity's data (a snapshot, a server without holder calls). */
    private VItemStack[] fromData() {
        VItemStack[] out = new VItemStack[size];
        Map<String, Object> d = data();
        if (single != null) {
            if (d.get(single) instanceof Map<?, ?> m && !m.isEmpty()) {
                out[0] = VItemStack.fromSnbt(Snbt.write(m));
            }
            return out;
        }
        for (Object o : VTileState.list(d.get("Items"))) {
            if (o instanceof Map<?, ?> m
                    && m.get("Slot") instanceof Number n
                    && n.intValue() >= 0
                    && n.intValue() < size) {
                Map<Object, Object> item = new LinkedHashMap<>(m);
                item.remove("Slot");
                out[n.intValue()] = VItemStack.fromSnbt(Snbt.write(item));
            }
        }
        return out;
    }

    private void writeAll(VItemStack[] items) {
        if (setSlots(0, items)) {
            return;
        }
        if (single != null) {
            if (!write(single, VTileState.itemNbt(items[0]))) refused(0, items);
            return;
        }
        List<Object> list = new ArrayList<>();
        for (int i = 0; i < items.length; i++) {
            if (items[i] != null && !items[i].isEmpty()) {
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("Slot", (byte) i);
                item.putAll(VTileState.itemNbt(items[i]));
                list.add(item);
            }
        }
        if (!write("Items", list)) refused(0, items);
    }

    @Override
    VItemStack slot(int index) {
        return slot(index, false);
    }

    /** Vanilla's {@code Container.getItem} rolls a loot table, what searches the contents does not. */
    VItemStack slot(int index, boolean rolled) {
        if (result(index)) {
            return menu.slot(this, index);
        }
        if (index < 0 || index >= size) {
            throw new ArrayIndexOutOfBoundsException(index);
        }
        VCustomInventory store = independent();
        if (store != null) return store.slot(index);
        NativeBatch.Holder h = holder();
        VItemStack[] stacks = h == null ? null : liveSlots(h, rolled);
        VItemStack v = stacks != null ? stacks[index] : fromData()[index];
        if (v == null || v.isEmpty()) return null;
        return (stacks != null ? v.copyRead() : v).mirror(this, index);
    }

    @Override
    public ItemStack getItem(int index) {
        // Vanilla's containers with one item have nothing in any other slot.
        if (single != null && index != 0 && !result(index)) return null;
        // Paper rolls the table with the first slot only.
        return slot(index, index == 0);
    }

    /** {@code Container.isEmpty} rolls a loot table too. */
    @Override
    public boolean isEmpty() {
        if (size > 0) slot(0, true);
        return super.isEmpty();
    }

    @Override
    void put(int index, VItemStack stack) {
        if (result(index)) {
            menu.put(this, stack);
            return;
        }
        if (index < 0 || index >= size) {
            throw new ArrayIndexOutOfBoundsException(index);
        }
        VCustomInventory store = independent();
        if (store != null) {
            store.put(index, stack);
            return;
        }
        if (setSlots(index, new ItemStack[] {stack})) {
            return;
        }
        if (single != null) {
            if (!write(single, VTileState.itemNbt(stack))) refused(index, new ItemStack[] {stack});
            return;
        }
        // The other slots stay as the block entity holds them: only the changed one is encoded.
        List<Object> list = new ArrayList<>();
        Map<String, Object> item = null;
        if (stack != null && !stack.isEmpty()) {
            item = new LinkedHashMap<>();
            item.put("Slot", (byte) index);
            item.putAll(VTileState.itemNbt(stack));
        }
        for (Object o : VTileState.list(data().get("Items"))) {
            int slot = o instanceof Map<?, ?> m && m.get("Slot") instanceof Number n ? n.intValue() : -1;
            if (slot == index) {
                continue;
            }
            if (item != null && slot > index) {
                list.add(item);
                item = null;
            }
            list.add(o);
        }
        if (item != null) {
            list.add(item);
        }
        if (!write("Items", list)) refused(index, new ItemStack[] {stack});
    }

    @Override
    public ItemStack[] getContents() {
        VCustomInventory store = independent();
        if (store != null) return store.getContents();
        NativeBatch.Holder h = holder();
        VItemStack[] stacks = h == null ? null : liveSlots(h, false);
        VItemStack[] items = stacks != null ? stacks : fromData();
        ItemStack[] out = new ItemStack[size];
        for (int i = 0; i < size; i++) {
            VItemStack v = items[i];
            if (stacks != null) {
                if (v != null) out[i] = v.copyRead().mirror(this, i);
            } else if (v != null && !v.isEmpty()) {
                out[i] = v.mirror(this, i);
            }
        }
        return out;
    }

    @Override
    void putAll(int first, VItemStack[] stacks) {
        if (first == 0 && stacks.length == size) {
            writeContents(stacks);
        } else {
            NativeBatch.checkStacks(stacks);
            super.putAll(first, stacks);
        }
    }

    @Override
    public void setContents(ItemStack[] items) {
        if (items.length > getSize()) {
            throw new IllegalArgumentException(
                    "Invalid inventory size (" + items.length + "); expected " + getSize() + " or less");
        }
        writeContents(items.length > size ? java.util.Arrays.copyOf(items, size) : items);
        if (menu != null) setItem(size, items.length > size ? items[size] : null);
    }

    private void writeContents(ItemStack[] items) {
        VCustomInventory store = independent();
        if (store != null) {
            store.setContents(items);
            return;
        }
        VItemStack[] out = new VItemStack[size];
        for (int i = 0; i < items.length; i++) {
            out[i] = items[i] == null || items[i].isEmpty()
                    ? null
                    : VItemStack.view(items[i]).clone();
        }
        writeAll(out);
    }

    @Override
    public int getSize() {
        return menu != null ? size + 1 : size;
    }

    @Override
    public List<HumanEntity> getViewers() {
        if (snapshot != null && snapshot.contents != null) return snapshot.contents.getViewers();
        if (snapshot != null || world == null) return List.of();
        return viewers(this);
    }

    static List<HumanEntity> viewers(VInventory inventory) {
        List<HumanEntity> out = new ArrayList<>();
        for (VPlayer player : Layer.server.players.values()) {
            VInventoryView view = player.openView;
            if (shows(player.eventTop, inventory) || view != null && shows(view.top, inventory)) {
                out.add(player);
            }
        }
        return out;
    }

    private static boolean shows(VInventory top, VInventory inventory) {
        if (top instanceof VMenuInventory menu && menu.chest != null) top = menu.chest;
        if (top == inventory) return true;
        if (!(inventory instanceof VBlockInventory block)) return false;
        if (top instanceof VContainerState.VDoubleChest chest) {
            return block.sameBlock((VBlockInventory) chest.getLeftSide())
                    || block.sameBlock((VBlockInventory) chest.getRightSide());
        }
        if (top instanceof VBlockInventory other) return block.sameBlock(other);
        if (!(top instanceof VMenuInventory menu)) return false;
        org.bukkit.Location l = menu.opener != null ? menu.opener : menu.bound;
        return l != null
                && l.getWorld() == block.world
                && l.getBlockX() == block.x
                && l.getBlockY() == block.y
                && l.getBlockZ() == block.z;
    }

    private boolean sameBlock(VBlockInventory other) {
        if (this == other) return true;
        if (other.snapshot != null || other.world != world || other.x != x || other.y != y || other.z != z)
            return false;
        if (reserve != null && other.reserve != null) return reserve.block.equals(other.reserve.block);
        return (reserve == null || VMenuTarget.original(reserve.block))
                && (other.reserve == null || VMenuTarget.original(other.reserve.block));
    }

    @Override
    public InventoryType getType() {
        return type;
    }

    @Override
    public InventoryHolder getHolder() {
        if (snapshot != null) {
            return (InventoryHolder) snapshot;
        }
        if (independent() != null) return null;
        return world.getBlockAt(x, y, z).getState() instanceof InventoryHolder h ? h : null;
    }

    @Override
    public org.bukkit.Location getLocation() {
        return world == null ? null : new org.bukkit.Location(world, x, y, z);
    }
}

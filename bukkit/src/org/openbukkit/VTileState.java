// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.kyori.adventure.text.Component;
import org.bukkit.NamespacedKey;
import org.bukkit.block.TileState;
import org.openbukkit.abi.SoulBlocks;
import org.openbukkit.abi.SoulCore;

/**
 * The state of a block with a block entity, as Bukkit's {@link TileState}: a snapshot of the
 * block entity's data (read on first use), which the kinds of block state read and change;
 * like Paper's snapshot, the changed keys and the persistent data ({@code PublicBukkitValues})
 * are written back on {@link #update}.
 */
public abstract class VTileState
        extends org.bukkit.craftbukkit.block.CraftBlockEntityState<net.minecraft.world.level.block.entity.BlockEntity>
        implements TileState {
    static final String KEY = "PublicBukkitValues";
    /** What the server keeps of a block entity besides its data. */
    private static final Set<String> METADATA = Set.of("id", "x", "y", "z");

    private Map<String, Object> nbt;
    private VirtualStorage.Block binding;
    /** The identity of the block entity this was read from; 0 when none is known. */
    int entity;

    VCustomInventory contents;
    String inventoryKey;

    private void saveInventory() {
        if (contents == null) return;
        if ("Items".equals(inventoryKey)) {
            var list = new java.util.ArrayList<Object>();
            for (int i = 0; i < contents.getSize(); i++) {
                VItemStack item = contents.slot(i);
                if (item == null || item.isEmpty()) continue;
                var entry = new LinkedHashMap<String, Object>();
                entry.put("Slot", (byte) i);
                entry.putAll(itemNbt(item));
                list.add(entry);
            }
            nbt.put(inventoryKey, list);
        } else {
            nbt.put(inventoryKey, itemNbt(contents.slot(0)));
        }
    }

    VLimitedRegion.Tile populationSource;
    private final Set<String> dirty = new LinkedHashSet<>();
    private VPersistentData data;
    /** Values under keys that are no namespaced key (other tools write them); written back as they were. */
    private Map<String, Object> foreign = Map.of();

    protected VTileState(VWorld world, int x, int y, int z, int state) {
        super(world, x, y, z, state);
    }

    final void bind() {
        if (!org.openbukkit.abi.SoulMenuTargets.available())
            throw new UnsupportedOperationException("No block entity identity");
        long handle = world.handle;
        binding = new VirtualStorage.Block(handle, x, y, z, VMenuTarget.identity(handle, getLocation()));
        requireTarget();
    }

    /** Whether the block entity this writes to is still there; throws when its chunk is not loaded. */
    final boolean targetThere() {
        if (VMenuTarget.original(binding)) return true;
        if (Layer.server.world(world.id) != world || !world.isChunkLoaded(x >> 4, z >> 4)) requireTarget();
        return false;
    }

    final void requireTarget() {
        if (binding != null && !VMenuTarget.original(binding))
            throw new IllegalStateException("Block entity was replaced");
        int current = NativeAccess.state(world, x, y, z);
        if (current < 0 || Materials.of(current) != Materials.of(originalState))
            throw new IllegalStateException("Block type changed");
    }

    private Map<String, Object> liveData() {
        requireTarget();
        return NativeAccess.readTile(world, x, y, z);
    }

    /** Whether changes go to the block at once ({@code getState(false)}); a copy keeps them. */
    final boolean writesThrough() {
        return binding != null;
    }

    /** Live data or the captured snapshot. */
    final Map<String, Object> nbt() {
        if (binding != null) return liveData();
        if (nbt == null) throw new IllegalStateException("Missing block entity snapshot");
        saveInventory();
        return nbt;
    }

    @Override
    protected String snapshotSnbt() {
        return Snbt.write(nbt());
    }

    @Override
    protected void loadSnbt(String snbt) {
        Snbt.compound(snbt).forEach((k, v) -> {
            if (!METADATA.contains(k)) {
                put(k, v);
                if (k.equals(KEY)) {
                    data = null;
                }
            }
        });
    }

    /** Takes a block entity's data read already as the snapshot. */
    final void snapshot(Map<String, Object> read) {
        nbt = read;
    }

    /** A value of the snapshot. */
    final Object get(String key) {
        return nbt().get(key);
    }

    /** An integer value of the snapshot, {@code fallback} without one. */
    final int getInt(String key, int fallback) {
        return get(key) instanceof Number n ? n.intValue() : fallback;
    }

    /** A boolean value of the snapshot (a byte), false without one. */
    final boolean getBool(String key) {
        Object v = get(key);
        return v instanceof Boolean b ? b : v instanceof Number n && n.intValue() != 0;
    }

    /** Changes a value of the snapshot; {@link #update} writes it. */
    final void put(String key, Object value) {
        if (binding != null && !KEY.equals(key)) {
            requireTarget();
            if (!NativeAccess.mergeBlockEntityData(world, x, y, z, Map.of(key, value)))
                throw new IllegalStateException("Cannot write " + key);
            return;
        }
        nbt.put(key, value);
        dirty.add(key);
    }

    final void clearField(String key) {
        if (binding != null) {
            requireTarget();
            Ctx.check(clearNow(clearProperty(key)), "Clear " + key);
            return;
        }
        nbt().remove(key);
        dirty.add(key);
    }

    /** A text value of the snapshot (Vanilla's text in NBT), null without one. */
    final Component text(String key) {
        return textOf(get(key));
    }

    static Component textOf(Object v) {
        return v == null ? null : VItemMeta.text(v);
    }

    /** A text as the NBT value Vanilla stores. */
    static Object textNbt(Component c) {
        return VItemMeta.snbtText(c == null ? Component.empty() : c);
    }

    /** A stack of the snapshot (an item compound), null for none or an empty one. */
    final VItemStack item(String key) {
        Object v = get(key);
        if (!(v instanceof Map<?, ?> m) || m.isEmpty()) {
            return null;
        }
        VItemStack s = VItemStack.fromSnbt(Snbt.write(m));
        return s.isEmpty() ? null : s;
    }

    /** Changes a stack of the snapshot (null or empty: none). */
    final void putItem(String key, org.bukkit.inventory.ItemStack item) {
        put(key, itemNbt(item));
    }

    /** An item stack as its compound, an empty compound for none. */
    static Map<String, Object> itemNbt(org.bukkit.inventory.ItemStack item) {
        return item == null || item.isEmpty() ? new LinkedHashMap<>() : Snbt.compound(VItemStack.snbt(item));
    }

    @Override
    @SuppressWarnings("unchecked")
    public org.bukkit.craftbukkit.persistence.CraftPersistentDataContainer getPersistentDataContainer() {
        if (data == null) {
            Map<String, Object> stored = nbt.get(KEY) instanceof Map<?, ?> m ? (Map<String, Object>) m : Map.of();
            data = VPersistentData.fromNbt(stored);
            Map<String, Object> other = new LinkedHashMap<>();
            stored.forEach((k, v) -> {
                if (NamespacedKey.fromString(k) == null) {
                    other.put(k, v);
                }
            });
            foreign = other;
        }
        return data;
    }

    final boolean hasFieldChanges() {
        return !dirty.isEmpty()
                || (data != null && !Snbt.write(nbt.getOrDefault(KEY, Map.of())).equals(Snbt.write(persistentData())));
    }

    /** Whether a plugin read the persistent data (and may have changed it). */
    final boolean persistentDataChanged() {
        return data != null;
    }

    /** The persistent data as written to {@code PublicBukkitValues}. */
    final Map<String, Object> persistentData() {
        Map<String, Object> values = new LinkedHashMap<>(foreign);
        values.putAll(data.toNbt());
        return values;
    }

    @Override
    public boolean isSnapshot() {
        return binding == null;
    }

    @Override
    public boolean update(boolean force, boolean applyPhysics) {
        if (!isPlaced()) return true;
        boolean atomic = SoulBlocks.hostMinor() >= 12;
        if (binding != null && !atomic) requireTarget();
        boolean whole = false;
        if (atomic) {
            if (binding != null && !VMenuTarget.original(binding)) return false;
            int set = setOtherType(force, applyPhysics);
            if (set < 0) return false;
            // As Paper: the data goes to a block entity of the same kind, if the block has one.
            if (binding != null
                    || !VTileKinds.blockEntityId(getType(), Map.of()).equals(nbt.get("id")))
                return set > 0 || NativeBatch.updateState(this, false, applyPhysics, binding, Map.of(), Set.of());
            whole = set > 0 || entity != 0 && VMenuTarget.entityAt(world, x, y, z) != entity;
        }
        if (inventoryKey != null && isSnapshot()) {
            saveInventory();
            dirty.add(inventoryKey);
            nbt.putIfAbsent(inventoryKey, "Items".equals(inventoryKey) ? List.of() : Map.of());
        }
        Map<String, Object> merge = new LinkedHashMap<>();
        Set<String> remove = new LinkedHashSet<>();
        for (String key : dirty) {
            if (nbt.containsKey(key)) merge.put(key, nbt.get(key));
            else remove.add(key);
        }
        if (data != null) {
            var values = persistentData();
            if (!Snbt.write(nbt.getOrDefault(KEY, Map.of())).equals(Snbt.write(values))) merge.put(KEY, values);
        }
        if (whole) {
            // Another block entity than the one this was read from: it knows none of the data.
            nbt.forEach((key, value) -> {
                if (!METADATA.contains(key)) merge.putIfAbsent(key, value);
            });
        }
        if (atomic) {
            if (!NativeBatch.updateState(this, false, applyPhysics, null, merge, remove)) return false;
            entity = VMenuTarget.entityAt(world, x, y, z);
        } else {
            if (merge.isEmpty() && remove.isEmpty()) return super.update(force, applyPhysics);
            if (remove.size() > 1
                    || !remove.isEmpty() && !merge.isEmpty()
                    || Materials.of(originalState) != getType()
                    || NativeAccess.state(world, x, y, z) != state) return false;
            if (!remove.isEmpty()) {
                if (clearNow(clearProperty(remove.iterator().next())) != SoulCore.STATUS_OK) return false;
            } else if (!NativeAccess.mergeBlockEntityData(world, x, y, z, merge)) return false;
        }
        if (merge.containsKey(KEY)) nbt.put(KEY, merge.get(KEY));
        dirty.clear();
        return true;
    }

    private int clearNow(int prop) {
        return NativeProps.setBlockNow(world, x, y, z, prop, () -> NativeProps.flag(true));
    }

    private static int clearProperty(String key) {
        if (SoulBlocks.hostMinor() < 11)
            throw new UnsupportedOperationException("Removing block entity fields requires blocks 1.11");
        return switch (key) {
            case "CustomName", "custom_name" -> SoulBlocks.BLOCK_PROP_CLEAR_CUSTOM_NAME;
            case "profile" -> SoulBlocks.BLOCK_PROP_CLEAR_PROFILE;
            case "note_block_sound" -> SoulBlocks.BLOCK_PROP_CLEAR_NOTE_BLOCK_SOUND;
            case "exit_portal" -> SoulBlocks.BLOCK_PROP_CLEAR_EXIT_PORTAL;
            case "flower_pos" -> SoulBlocks.BLOCK_PROP_CLEAR_FLOWER;
            default -> throw new IllegalStateException(key);
        };
    }

    // ----- Nameable and Lockable (the kinds that are take these)

    public Component customName() {
        return text("CustomName");
    }

    public void customName(Component name) {
        if (name == null) {
            clearField("CustomName");
            return;
        }
        put("CustomName", textNbt(name));
    }

    public String getCustomName() {
        Component c = customName();
        return c == null
                ? null
                : this instanceof org.bukkit.block.Banner
                        ? net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer.legacySection()
                                .serialize(c)
                        : Texts.toLegacy(c);
    }

    public void setCustomName(String name) {
        customName(
                name == null || name.isEmpty()
                        ? null
                        : this instanceof org.bukkit.block.Banner ? Texts.legacy(name) : Texts.fromString(name));
    }

    /** The lock: Vanilla's item predicate a key must match; an empty one is no lock. */
    private Map<?, ?> lock() {
        return get("lock") instanceof Map<?, ?> m ? m : Map.of();
    }

    public boolean isLocked() {
        return !lock().isEmpty();
    }

    /** The name a key needs (Bukkit's lock string): the custom name the lock asks for, else empty. */
    public String getLock() {
        if (lock().get("components") instanceof Map<?, ?> c && c.get("minecraft:custom_name") != null) {
            return net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText()
                    .serialize(VItemMeta.text(c.get("minecraft:custom_name")));
        }
        return "";
    }

    public void setLock(String key) {
        if (key == null || key.isEmpty()) {
            put("lock", new LinkedHashMap<>());
        } else {
            Map<String, Object> lock = new LinkedHashMap<>();
            lock.put("components", new LinkedHashMap<>(Map.of("minecraft:custom_name", textNbt(Component.text(key)))));
            put("lock", lock);
        }
    }

    /** Locks with an item: a key must be of its type and have all of its components. */
    public void setLockItem(org.bukkit.inventory.ItemStack key) {
        if (key == null || key.isEmpty()) {
            put("lock", new LinkedHashMap<>());
            return;
        }
        Map<String, Object> item = itemNbt(key);
        Map<String, Object> lock = new LinkedHashMap<>();
        lock.put("items", item.get("id"));
        if (item.get("components") instanceof Map<?, ?> c && !c.isEmpty()) {
            lock.put("components", c);
        }
        put("lock", lock);
    }

    /** The values of an NBT list, empty when there is none. */
    static List<?> list(Object v) {
        return v instanceof List<?> l ? l : List.of();
    }
}

// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;
import net.kyori.adventure.text.Component;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;

/**
 * The server side of a Bukkit {@link ItemStack} (Paper's API stacks delegate to one): an item type,
 * a count and its components ({@link VItemMeta}). Read from and written to the server as SNBT
 * ({@code {id:"minecraft:stone",count:3,components:{...}}}).
 *
 * <p>This class names no Mojang type, so it works without NMS mode. In NMS mode every stack is its
 * subclass {@link org.bukkit.craftbukkit.inventory.CraftItemStack}, which also has Mojang's stack
 * ({@code handle}): every public method first reads back what a plugin changed there ({@link
 * #pull}) and every change writes through ({@link #push}).
 *
 * <p>Configuration files and {@code BukkitObjectOutputStream} name it {@code ItemStack}'s alias,
 * as CraftBukkit's stacks: read back, it is an {@link ItemStack} again.
 */
@org.bukkit.configuration.serialization.DelegateDeserialization(ItemStack.class)
public class VItemStack extends ItemStack {
    private Material type;
    private int amount;
    /**
     * Its components, null for none. Copies of a stack share the object: it is never changed while
     * a stack holds it, a change replaces it.
     */
    private VItemMeta meta;
    /** NMS mode: what {@code handle} was when the layer last read or wrote it. */
    Object handleSeen;
    /** The slots whose stack this one mirrors (as Paper's {@code CraftItemStack} mirrors), null for a copy. */
    private Slots owner;

    private int ownerSlot;
    /** The mirrored slot's stack ({@link #rawSnbt}) before this stack's first change since it was last written. */
    private String before;

    /**
     * Slots of a server inventory whose stacks the layer hands out as mirrors: a change of such a
     * stack writes through into its slot, as with Paper's {@code CraftItemStack.asCraftMirror}.
     */
    interface Slots {
        /**
         * Writes a mirror's change into its slot when the slot still holds the stack the mirror
         * held before the change ({@code before}); otherwise the mirror is detached, as a Paper
         * mirror whose stack left the slot. Returns the slot's stack afterwards ({@link
         * #rawSnbt}), null for a detached mirror.
         */
        String writeBack(int slot, VItemStack stack, String before);

        /** The {@link #rawSnbt} form of a slot's stack, {@code {}} for an empty one. */
        static String raw(VItemStack stack) {
            return stack == null || stack.isEmpty() ? "{}" : stack.rawSnbt();
        }
    }

    protected VItemStack(Material type, int amount) {
        this.type = type == null ? Material.AIR : type;
        this.amount = this.type.isAir() ? 0 : amount;
    }

    /** A copy of a stack as read from the server: same type, count and components. */
    private VItemStack(VItemStack read) {
        this.type = read.type;
        this.amount = read.amount;
    }

    /**
     * A copy of a stack the layer read from a slot and keeps to itself (never handed out, so no
     * plugin changed it): without Mojang's classes and components a plain copy, else {@link #clone}.
     */
    VItemStack copyRead() {
        return meta == null && !hasHandle() && !NmsMode.attached() ? new VItemStack(this) : clone();
    }

    /** A new stack: a {@code CraftItemStack} once Mojang's classes are attached (NMS mode). */
    private static VItemStack create(Material type, int amount) {
        return NmsMode.attached() ? NmsMode.craftStack(type, amount) : new VItemStack(type, amount);
    }

    /** NMS mode: whether this stack has Mojang's stack ({@code CraftItemStack} overrides it). */
    protected boolean hasHandle() {
        return false;
    }

    /** The empty stack. */
    public static VItemStack empty() {
        return create(Material.AIR, 0).attach();
    }

    /** A stack of the given type and count. */
    public static VItemStack of(Material type, int amount) {
        return create(type, amount).attach();
    }

    /** NMS mode: gives a new stack its Mojang stack. */
    private VItemStack attach() {
        if (NmsMode.running()) {
            NmsMode.attach(this);
        }
        return this;
    }

    /** NMS mode: reads back what a plugin changed in Mojang's stack. */
    private void pull() {
        if (hasHandle()) {
            NmsMode.pull(this);
        }
    }

    /** NMS mode: writes a change through the Bukkit API into Mojang's stack; a mirror writes it into its slot. */
    private void push() {
        if (hasHandle()) {
            NmsMode.push(this);
        }
        writeBack();
    }

    /** Makes this stack a mirror of a slot (Paper's {@code CraftItemStack} mirror): its changes write through. */
    VItemStack mirror(Slots slots, int slot) {
        if (owner != slots || ownerSlot != slot) {
            owner = slots;
            ownerSlot = slot;
            before = null;
        }
        return this;
    }

    /** The slots whose stack this one mirrors, null for a copy. */
    Slots owner() {
        return owner;
    }

    int ownerSlot() {
        return ownerSlot;
    }

    /** A mirror: notes the slot's stack before a change (this stack as it was read or last written). */
    private void beforeChange() {
        if (owner != null && before == null) {
            before = rawSnbt();
        }
    }

    private void writeBack() {
        if (owner != null) {
            before = owner.writeBack(ownerSlot, this, before);
            if (before == null) {
                owner = null;
            }
        }
    }

    /** NMS mode: this stack's state as SNBT, without reading Mojang's stack first. */
    String rawSnbt() {
        return snbtOf(type, amount, meta);
    }

    /** NMS mode: this stack's state from SNBT (what Mojang's stack holds). */
    void load(String snbt) {
        VItemStack v = parse(snbt);
        type = v.type;
        amount = v.amount;
        meta = v.meta;
    }

    /** {@code ItemStack.craftDelegate}: the server stack inside an API stack. */
    private static final java.lang.invoke.VarHandle DELEGATE;

    static {
        try {
            DELEGATE = java.lang.invoke.MethodHandles.privateLookupIn(
                            ItemStack.class, java.lang.invoke.MethodHandles.lookup())
                    .findVarHandle(ItemStack.class, "craftDelegate", ItemStack.class);
        } catch (ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    /**
     * The server form of a stack to read or to copy, never to change or to keep: a server stack
     * itself, the one inside an API stack, the empty stack for null.
     */
    static VItemStack view(ItemStack stack) {
        if (stack instanceof VItemStack v) {
            return v;
        }
        return stack != null && (ItemStack) DELEGATE.get(stack) instanceof VItemStack v ? v : of(stack);
    }

    /** The server form of any stack (an API stack is copied). */
    public static VItemStack of(ItemStack stack) {
        if (stack == null) {
            return empty();
        }
        if (stack instanceof VItemStack v) {
            return v;
        }
        if ((ItemStack) DELEGATE.get(stack) instanceof VItemStack v) {
            return v.clone();
        }
        // a plugin's own subclass without a server stack inside
        VItemStack v = create(stack.getType(), stack.getAmount());
        if (stack.hasItemMeta()) {
            v.setItemMeta(stack.getItemMeta());
        }
        return v.attach();
    }

    /** A stack read from SNBT ({@code {}} or malformed text: the empty stack). */
    public static VItemStack fromSnbt(String snbt) {
        return parse(snbt).attach();
    }

    @SuppressWarnings("unchecked")
    private static VItemStack parse(String snbt) {
        Map<String, Object> m = Snbt.compound(snbt);
        if (!(m.get("id") instanceof String id)) {
            return empty();
        }
        Material type = material(id);
        int count = m.get("count") instanceof Number n
                ? n.intValue()
                : m.get("Count") instanceof Number n2 ? n2.intValue() : 1;
        VItemStack v = create(type == null ? Material.AIR : type, count);
        if (m.get("components") instanceof Map<?, ?> c && !c.isEmpty() && !v.type.isAir()) {
            v.meta = VItemMeta.fromComponents(v.type, (Map<String, Object>) c);
        }
        return v;
    }

    /** The material of an item id as SNBT names it, null for none. */
    private static Material material(String id) {
        NamespacedKey key = NamespacedKey.fromString(id);
        return key == null ? null : Material.getMaterial(key.getKey().toUpperCase(Locale.ROOT));
    }

    /** The materials of the server's items by protocol id ({@code minecraft:item}), and back by ordinal (-1 for none). */
    private record ItemIds(Material[] byId, int[] byOrdinal) {}

    private static volatile ItemIds itemIds;

    private static ItemIds itemIds() {
        ItemIds ids = itemIds;
        if (ids == null) {
            String[] names = VChunkSnapshot.registryEntries("minecraft:item");
            Material[] byId = new Material[names.length];
            int[] byOrdinal = new int[Material.values().length];
            java.util.Arrays.fill(byOrdinal, -1);
            for (int i = 0; i < names.length; i++) {
                Material m = material(names[i]);
                if (m != null && byOrdinal[m.ordinal()] < 0) {
                    byId[i] = m;
                    byOrdinal[m.ordinal()] = i;
                }
            }
            itemIds = ids = new ItemIds(byId, byOrdinal);
        }
        return ids;
    }

    /**
     * The stack of {@code count} items of a protocol id without components, as {@link #fromSnbt}
     * reads it from {@code {id, count}}; null for an id without a material (an empty stack).
     */
    static VItemStack ofItemId(int id, int count) {
        Material[] byId = itemIds().byId;
        Material type = id >= 0 && id < byId.length ? byId[id] : null;
        return type == null ? null : create(type, count).attach();
    }

    /**
     * The protocol id of this stack's item when its {@link #toSnbt} is {@code {id, count}} alone
     * with a count the server reads as it is (1 to 99); -1 otherwise.
     */
    int plainItemId() {
        pull();
        if (meta != null || type.isAir() || amount < 1 || amount > 99) {
            return -1;
        }
        return itemIds().byOrdinal[type.ordinal()];
    }

    /** The SNBT of a stack, {@code {}} for an empty one. */
    public static String snbt(ItemStack stack) {
        return stack == null ? "{}" : view(stack).toSnbt();
    }

    /** Its components, null for none: to compare by identity, never to change. */
    VItemMeta sharedMeta() {
        pull();
        return meta;
    }

    /** This stack as SNBT. */
    public String toSnbt() {
        pull();
        return snbtOf(type, amount, meta);
    }

    static String snbtOf(Material type, int amount, VItemMeta meta) {
        return Snbt.write(nbtOf(type, amount, meta));
    }

    /** The {@link #rawSnbt} form as parsed SNBT; without {@code components} for a stack that has none. */
    Map<String, Object> rawNbt() {
        return nbtOf(type, amount, meta);
    }

    static Map<String, Object> nbtOf(Material type, int amount, VItemMeta meta) {
        Map<String, Object> m = new LinkedHashMap<>();
        if (type.isAir() || amount <= 0) {
            return m;
        }
        m.put("id", type.getKey().toString());
        m.put("count", amount);
        if (meta != null) {
            Map<String, Object> c = meta.toComponents();
            if (!c.isEmpty()) {
                m.put("components", c);
            }
        }
        return m;
    }

    /** Air for a stack whose amount dropped to zero or below, as Paper's (an empty stack is air). */
    @Override
    public Material getType() {
        pull();
        return amount <= 0 ? Material.AIR : type;
    }

    @Override
    public void setType(Material type) {
        pull();
        beforeChange();
        this.type = type == null ? Material.AIR : type.isLegacy() ? LegacyMaterials.modern(type, 0, true) : type;
        if (meta != null) {
            VItemMeta m = VItemMeta.create(this.type);
            m.copyFrom(meta);
            meta = m;
        }
        push();
    }

    @Override
    public ItemStack withType(Material type) {
        VItemStack v = clone();
        v.setType(type);
        return v;
    }

    @Override
    public int getAmount() {
        pull();
        return amount;
    }

    @Override
    public void setAmount(int amount) {
        pull();
        beforeChange();
        // an amount of zero or less empties the stack, as Paper's ItemStack.setAmount
        this.amount = Math.max(amount, 0);
        if (hasHandle()) {
            NmsMode.pushAmount(this, amount);
        }
        writeBack();
    }

    @Override
    @SuppressWarnings("deprecation")
    public void setDurability(short durability) {
        ItemMeta m = getItemMeta();
        if (m instanceof VItemMeta v) {
            v.setDamage(durability);
            setItemMeta(v);
        }
    }

    @Override
    @SuppressWarnings("deprecation")
    public short getDurability() {
        pull();
        return meta == null ? 0 : (short) meta.getDamage();
    }

    @Override
    public int getMaxStackSize() {
        pull();
        if (meta != null && meta.maxStack != null) {
            return meta.maxStack;
        }
        return type.isItem() ? type.getMaxStackSize() : 64;
    }

    @Override
    public boolean isEmpty() {
        pull();
        return type.isAir() || amount <= 0;
    }

    // ----- Meta

    @Override
    public ItemMeta getItemMeta() {
        pull();
        if (type.isAir() || amount <= 0) {
            return null;
        }
        return meta == null ? VItemMeta.create(type) : meta.clone();
    }

    @Override
    public boolean hasItemMeta() {
        pull();
        // an empty stack has no meta, as Paper's
        return amount > 0 && meta != null && !meta.isEmpty();
    }

    @Override
    public boolean setItemMeta(ItemMeta itemMeta) {
        pull();
        if (itemMeta != null && !(itemMeta instanceof VItemMeta)) {
            return false;
        }
        beforeChange();
        if (itemMeta == null) {
            meta = null;
            push();
            return true;
        }
        if (!(itemMeta instanceof VItemMeta v)) {
            return false;
        }
        VItemMeta m = VItemMeta.create(type);
        m.copyFrom(v);
        meta = m;
        push();
        return true;
    }

    @Override
    public io.papermc.paper.persistence.PersistentDataContainerView getPersistentDataContainer() {
        pull();
        // a view, as Paper's: changes go through editPersistentDataContainer
        return new VPersistentDataView(meta == null ? new VPersistentData() : meta.data.copy());
    }

    @Override
    public boolean editPersistentDataContainer(Consumer<PersistentDataContainer> consumer) {
        pull();
        if (type.isAir() || amount <= 0) {
            return false;
        }
        VItemMeta m = (VItemMeta) getItemMeta();
        consumer.accept(m.data);
        // the consumer may keep its container
        m.data = m.data.copy();
        beforeChange();
        meta = m;
        push();
        return true;
    }

    @Override
    public boolean containsEnchantment(Enchantment enchant) {
        pull();
        return meta != null && meta.hasEnchant(enchant);
    }

    @Override
    public int getEnchantmentLevel(Enchantment enchant) {
        pull();
        return meta == null ? 0 : meta.getEnchantLevel(enchant);
    }

    @Override
    public Map<Enchantment, Integer> getEnchantments() {
        pull();
        return meta == null ? Map.of() : meta.getEnchants();
    }

    @Override
    public void addUnsafeEnchantment(Enchantment enchant, int level) {
        VItemMeta m = (VItemMeta) getItemMeta();
        if (m != null) {
            m.addEnchant(enchant, level, true);
            beforeChange();
            meta = m;
            push();
        }
    }

    @Override
    public int removeEnchantment(Enchantment enchant) {
        if (enchant == null) {
            throw new IllegalArgumentException("Enchantment cannot be null");
        }
        pull();
        if (meta == null) {
            return 0;
        }
        int level = meta.getEnchantLevel(enchant);
        beforeChange();
        VItemMeta m = meta.clone();
        m.removeEnchant(enchant);
        meta = m;
        push();
        return level;
    }

    @Override
    public void removeEnchantments() {
        pull();
        if (meta != null) {
            beforeChange();
            VItemMeta m = meta.clone();
            m.removeEnchantments();
            meta = m;
            push();
        }
    }

    // ----- Paper's data components: the stack's own components (its patch), as VComponents converts them

    private Map<String, Object> components() {
        pull();
        return meta == null ? new LinkedHashMap<>() : meta.toComponents();
    }

    private void components(Map<String, Object> c) {
        beforeChange();
        meta = c.isEmpty() || type.isAir() ? null : VItemMeta.fromComponents(type, c);
        push();
    }

    @Override
    @SuppressWarnings("unchecked")
    public <T> T getData(io.papermc.paper.datacomponent.DataComponentType.Valued<T> type) {
        String id = VComponents.id(type);
        Map<String, Object> c = components();
        Object v = c.get(id);
        if (v == null && !c.containsKey("!" + id) && !isEmpty()) {
            // as Paper: the item type's default when the stack does not change it
            return ItemDefaults.data(this.type.getKey(), type);
        }
        return v == null ? null : (T) VComponents.read(id, v);
    }

    @Override
    public <T> T getDataOrDefault(
            io.papermc.paper.datacomponent.DataComponentType.Valued<? extends T> type, T fallback) {
        T v = getData(type);
        return v == null ? fallback : v;
    }

    @Override
    public boolean hasData(io.papermc.paper.datacomponent.DataComponentType type) {
        String id = VComponents.id(type);
        Map<String, Object> c = components();
        if (c.containsKey(id) || c.containsKey("!" + id) || isEmpty()) {
            return c.containsKey(id) && !isEmpty();
        }
        // as Paper: the item type's default components count
        return ItemDefaults.has(this.type.getKey(), type);
    }

    @Override
    public java.util.Set<io.papermc.paper.datacomponent.DataComponentType> getDataTypes() {
        java.util.Set<io.papermc.paper.datacomponent.DataComponentType> out = new java.util.LinkedHashSet<>();
        if (isEmpty()) {
            return out;
        }
        // as Paper: the item type's default components with the stack's changes
        out.addAll(ItemDefaults.types(type.getKey()));
        for (String id : components().keySet()) {
            var t = VComponents.type(id.startsWith("!") ? id.substring(1) : id);
            if (t != null && id.startsWith("!")) {
                out.remove(t);
            } else if (t != null) {
                out.add(t);
            }
        }
        return out;
    }

    @Override
    public <T> void setData(io.papermc.paper.datacomponent.DataComponentType.Valued<T> type, T value) {
        String id = VComponents.id(type);
        Map<String, Object> c = components();
        c.remove("!" + id);
        c.put(id, VComponents.write(id, value));
        components(c);
    }

    @Override
    public void setData(io.papermc.paper.datacomponent.DataComponentType.NonValued type) {
        String id = VComponents.id(type);
        Map<String, Object> c = components();
        c.remove("!" + id);
        c.put(id, new LinkedHashMap<>());
        components(c);
    }

    @Override
    public void unsetData(io.papermc.paper.datacomponent.DataComponentType type) {
        String id = VComponents.id(type);
        Map<String, Object> c = components();
        c.remove(id);
        c.put("!" + id, new LinkedHashMap<>());
        components(c);
    }

    @Override
    public void resetData(io.papermc.paper.datacomponent.DataComponentType type) {
        String id = VComponents.id(type);
        Map<String, Object> c = components();
        c.remove(id);
        c.remove("!" + id);
        components(c);
    }

    @Override
    public boolean isDataOverridden(io.papermc.paper.datacomponent.DataComponentType type) {
        String id = VComponents.id(type);
        Map<String, Object> c = components();
        return c.containsKey(id) || c.containsKey("!" + id);
    }

    @Override
    public void copyDataFrom(
            ItemStack source, java.util.function.Predicate<io.papermc.paper.datacomponent.DataComponentType> filter) {
        Map<String, Object> c = components();
        view(source).components().forEach((id, v) -> {
            var t = VComponents.type(id.startsWith("!") ? id.substring(1) : id);
            if (t != null && filter.test(t)) {
                c.put(id, v);
            }
        });
        components(c);
    }

    @Override
    public boolean matchesWithoutData(
            ItemStack item,
            java.util.Set<io.papermc.paper.datacomponent.DataComponentType> exclude,
            boolean ignoreCount) {
        VItemStack o = view(item);
        if (o.getType() != getType() || (!ignoreCount && o.getAmount() != getAmount())) {
            return false;
        }
        Map<String, Object> a = components();
        Map<String, Object> b = o.components();
        for (var t : exclude) {
            String id = VComponents.id(t);
            a.remove(id);
            a.remove("!" + id);
            b.remove(id);
            b.remove("!" + id);
        }
        return OldItemTexts.same(a, b);
    }

    // ----- Comparison and copies

    @Override
    public boolean isSimilar(ItemStack stack) {
        if (stack == null) {
            return false;
        }
        return similar(stack, false);
    }

    private boolean similar(ItemStack stack, boolean exact) {
        if (stack == this) {
            return true;
        }
        VItemStack o = view(stack);
        pull();
        o.pull();
        if (o.type != type) {
            return false;
        }
        boolean a = hasItemMeta();
        boolean b = o.hasItemMeta();
        return a == b && (!a || meta == o.meta || (exact ? meta.exactly(o.meta) : meta.equals(o.meta)));
    }

    /**
     * Whether the server stacks two stacks: {@link #isSimilar} without the names and lore of older layers
     * it takes for the ones a plugin sets now ({@link OldItemTexts}).
     */
    static boolean stacks(ItemStack a, ItemStack b) {
        return view(a).similar(b, true);
    }

    /** Whether nothing changed from one stack to the other, for writing back what a plugin set. */
    static boolean unchanged(ItemStack a, ItemStack b) {
        return a == b || a != null && b != null && a.getAmount() == b.getAmount() && stacks(a, b);
    }

    static boolean unchanged(java.util.List<? extends ItemStack> a, java.util.List<? extends ItemStack> b) {
        if (a.size() != b.size()) {
            return false;
        }
        for (int i = 0; i < a.size(); i++) {
            if (!unchanged(a.get(i), b.get(i))) {
                return false;
            }
        }
        return true;
    }

    /** A copy of this stack for adding items of a similar one ({@link OldItemTexts#toFill}). */
    VItemStack copyToFill(ItemStack added) {
        VItemStack o = view(added);
        return stacks(this, o) || OldItemTexts.toFill(meta, o.meta) == meta ? clone() : o.clone();
    }

    @Override
    public boolean equals(Object obj) {
        return obj instanceof ItemStack s && getAmount() == s.getAmount() && isSimilar(s);
    }

    @Override
    public int hashCode() {
        pull();
        int h = 31 + type.hashCode();
        h = h * 31 + amount;
        return h * 31 + (hasItemMeta() ? meta.hashCode() : 0);
    }

    @Override
    public VItemStack clone() {
        pull();
        VItemStack v = create(type, amount);
        v.meta = meta;
        if (hasHandle()) {
            NmsMode.attachCopy(v, this);
            return v;
        }
        return v.attach();
    }

    @Override
    public String toString() {
        pull();
        if (amount <= 0) {
            return "ItemStack{AIR x " + amount + "}";
        }
        return "ItemStack{" + type.name() + " x " + amount + (hasItemMeta() ? ", " + meta : "") + "}";
    }

    @Override
    public Map<String, Object> serialize() {
        pull();
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("DataVersion", org.bukkit.Bukkit.getUnsafe().getDataVersion());
        m.put("id", type.getKey().toString());
        m.put("count", amount);
        if (hasItemMeta()) {
            // as Paper: each component's value as SNBT
            Map<String, Object> components = new LinkedHashMap<>();
            for (var e : meta.toComponents().entrySet()) {
                components.put(e.getKey(), Snbt.write(e.getValue()));
            }
            if (!components.isEmpty()) {
                m.put("components", components);
            }
        }
        m.put("schema_version", 1);
        return m;
    }

    /** As Paper: the stack's NBT with the data version, gzip-compressed ({@code NbtIo.writeCompressed}). */
    @Override
    public byte[] serializeAsBytes() {
        if (isEmpty()) {
            throw new IllegalArgumentException("Cannot serialize empty ItemStack");
        }
        Map<String, Object> nbt = new LinkedHashMap<>(Snbt.compound(toSnbt()));
        nbt.put("DataVersion", org.bukkit.Bukkit.getUnsafe().getDataVersion());
        var out = new java.io.ByteArrayOutputStream();
        try (var gz = new java.util.zip.GZIPOutputStream(out)) {
            gz.write(BinaryNbt.write(hashOrdered(nbt)));
        } catch (java.io.IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
        return out.toByteArray();
    }

    /**
     * NBT with every compound's keys in the order Paper's compound tags write them: an open hash
     * table (8 expected entries, load factor 0.8) iterated from its last slot down.
     */
    @SuppressWarnings("unchecked")
    private static <T> T hashOrdered(T v) {
        if (v instanceof Map<?, ?> m) {
            Map<String, Object> out = new LinkedHashMap<>();
            for (String k : tableOrder((java.util.Collection<String>) m.keySet())) {
                out.put(k, hashOrdered(m.get(k)));
            }
            return (T) out;
        }
        if (v instanceof java.util.List<?> l) {
            java.util.List<Object> out = new java.util.ArrayList<>(l.size());
            l.forEach(x -> out.add(hashOrdered(x)));
            return (T) out;
        }
        return v;
    }

    private static java.util.List<String> tableOrder(java.util.Collection<String> keys) {
        float f = 0.8f;
        String[] table = new String[tableSize(8, f)];
        int size = 0;
        for (String k : keys) {
            place(table, k);
            if (size++ >= Math.min((int) Math.ceil(table.length * f), table.length - 1)) {
                String[] grown = new String[tableSize(size + 1, f)];
                for (int i = table.length - 1; i >= 0; i--) {
                    if (table[i] != null) {
                        place(grown, table[i]);
                    }
                }
                table = grown;
            }
        }
        java.util.List<String> out = new java.util.ArrayList<>(size);
        for (int i = table.length - 1; i >= 0; i--) {
            if (table[i] != null) {
                out.add(table[i]);
            }
        }
        return out;
    }

    private static int tableSize(int expected, float f) {
        return Math.max(2, Integer.highestOneBit((int) Math.ceil(expected / f) - 1) << 1);
    }

    private static void place(String[] table, String k) {
        int h = k.hashCode() * 0x9E3779B9;
        int pos = (h ^ (h >>> 16)) & (table.length - 1);
        while (table[pos] != null) {
            pos = (pos + 1) & (table.length - 1);
        }
        table[pos] = k;
    }

    /** A stack of {@link #serializeAsBytes}: Paper's compressed NBT, or the SNBT older layers wrote. */
    static VItemStack fromBytes(byte[] data) {
        if (data.length > 2 && data[0] == (byte) 0x1f && data[1] == (byte) 0x8b) {
            try (var in = new java.util.zip.GZIPInputStream(new java.io.ByteArrayInputStream(data))) {
                Map<String, Object> nbt = new LinkedHashMap<>(BinaryNbt.read(in.readAllBytes()));
                nbt.remove("DataVersion");
                return fromSnbt(Snbt.write(nbt));
            } catch (java.io.IOException e) {
                throw new IllegalArgumentException("Not an item: " + e.getMessage(), e);
            }
        }
        return fromSnbt(new String(data, StandardCharsets.UTF_8));
    }

    /** Vanilla's {@code getStyledHoverName}: the name in its rarity's colour, italic when renamed. */
    @Override
    public Component effectiveName() {
        Component name = Component.empty().append(hoverName()).color(rarityColor());
        return meta != null && meta.displayName() != null
                ? name.decorate(net.kyori.adventure.text.format.TextDecoration.ITALIC)
                : name;
    }

    /** Vanilla's {@code getHoverName}: the custom name, else the item name, else the type's. */
    Component hoverName() {
        pull();
        if (meta != null && meta.displayName() != null) {
            return meta.displayName();
        }
        if (meta != null && meta.itemName != null) {
            return meta.itemName;
        }
        return Component.translatable(translationKey());
    }

    /** The colour of Vanilla's {@code getRarity}: the type's or set rarity, raised for enchanted items. */
    net.kyori.adventure.text.format.NamedTextColor rarityColor() {
        org.bukkit.inventory.ItemRarity r = org.bukkit.inventory.ItemRarity.COMMON;
        if (meta != null && meta.hasRarity()) {
            r = meta.getRarity();
        } else if (getType().isItem()) {
            try {
                r = getType().asItemType().getItemRarity();
            } catch (IllegalStateException e) {
                // the server's item facts are not there yet
            }
        }
        if (meta != null && meta.hasEnchants()) {
            r = r == org.bukkit.inventory.ItemRarity.COMMON || r == org.bukkit.inventory.ItemRarity.UNCOMMON
                    ? org.bukkit.inventory.ItemRarity.RARE
                    : org.bukkit.inventory.ItemRarity.EPIC;
        }
        return switch (r) {
            case UNCOMMON -> net.kyori.adventure.text.format.NamedTextColor.YELLOW;
            case RARE -> net.kyori.adventure.text.format.NamedTextColor.AQUA;
            case EPIC -> net.kyori.adventure.text.format.NamedTextColor.LIGHT_PURPLE;
            default -> net.kyori.adventure.text.format.NamedTextColor.WHITE;
        };
    }

    @Override
    public String translationKey() {
        pull();
        Material type = getType();
        return (type.isBlock() ? "block." : "item.") + type.getKey().getNamespace() + "."
                + type.getKey().getKey();
    }

    @Override
    public boolean isRepairableBy(ItemStack repairMaterial) {
        var repairable = getData(io.papermc.paper.datacomponent.DataComponentTypes.REPAIRABLE);
        return repairable != null
                && repairMaterial != null
                && !repairMaterial.isEmpty()
                && repairable
                        .types()
                        .contains(io.papermc.paper.registry.TypedKey.create(
                                io.papermc.paper.registry.RegistryKey.ITEM,
                                repairMaterial.getType().getKey()));
    }

    /** Vanilla's use duration: its item classes' own ones, else what the stack's components say. */
    @Override
    public int getMaxItemUseDuration(org.bukkit.entity.LivingEntity entity) {
        if (isEmpty()) {
            return 0;
        }
        String item = getType().getKey().getKey();
        switch (item) {
            case "bow", "crossbow", "trident" -> {
                return LONG_USE_TICKS;
            }
            case "spyglass" -> {
                return 1200;
            }
            case "brush" -> {
                return 200;
            }
            case "goat_horn" -> {
                String id = "minecraft:instrument";
                Map<String, Object> c = components();
                Object horn = c.get(id);
                if (horn == null && !c.containsKey("!" + id)) {
                    String snbt = ItemDefaults.component(getType().getKey(), id);
                    horn = snbt == null ? null : Snbt.parse(snbt);
                }
                NamespacedKey key = horn instanceof String name ? NamespacedKey.fromString(name) : null;
                var instrument = key == null ? null : org.bukkit.Registry.INSTRUMENT.get(key);
                return instrument == null ? 0 : (int) Math.floor(instrument.getDuration() * 20.0F);
            }
            default -> {
                if (item.equals("bundle") || item.endsWith("_bundle")) {
                    return 200;
                }
            }
        }
        var consumable = getData(io.papermc.paper.datacomponent.DataComponentTypes.CONSUMABLE);
        if (consumable != null) {
            return (int) (consumable.consumeSeconds() * 20.0F);
        }
        return hasData(io.papermc.paper.datacomponent.DataComponentTypes.BLOCKS_ATTACKS)
                        || hasData(io.papermc.paper.datacomponent.DataComponentTypes.KINETIC_WEAPON)
                ? LONG_USE_TICKS
                : 0;
    }

    /** Vanilla's use duration of what is held as long as the player wants (bows, shields, spears). */
    private static final int LONG_USE_TICKS = 72000;
}

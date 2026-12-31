// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_BYTE;
import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;

import java.lang.foreign.MemorySegment;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import net.kyori.adventure.key.Key;
import org.bukkit.NamespacedKey;
import org.bukkit.persistence.PersistentDataAdapterContext;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.openbukkit.abi.*;
import org.openbukkit.jvm.Native;

/**
 * The persistent data of an entity or player ({@code PersistentDataHolder}): stored by the
 * server with the entity ({@code BukkitValues}, plugin ABI {@code entity_data_*}): primitive
 * values as they are, nested containers and lists as SNBT (converted as {@link VPersistentData}
 * converts them). Read and written on the thread that owns the entity's world.
 */
public abstract class VEntityData extends org.bukkit.craftbukkit.persistence.CraftPersistentDataContainer
        implements PersistentDataContainer, PersistentDataAdapterContext {
    private VEntity entity;

    protected VEntityData() {}

    static VEntityData of(VEntity entity) {
        VEntityData d = Impl.create(VEntityData.class);
        d.entity = entity;
        return d;
    }

    @Override
    public <P, C> void set(NamespacedKey key, PersistentDataType<P, C> type, C value) {
        Object p = VPersistentData.primitiveOf(key, type, value, this);
        setNbt(key.toString(), scalar(p) != null ? p : nested(key, type, value));
    }

    /** The values of the player of the login events ({@link LoginPlayer}); null for every other entity. */
    private Map<String, Object> login() {
        return LoginPlayer.of(entity) instanceof LoginPlayer login ? login.data : null;
    }

    /** A value as the server stores it: its data type and bytes. */
    private record Stored(int kind, byte[] bytes) {}

    /** A primitive value as the server stores it; null for a compound or list. */
    private static Stored scalar(Object p) {
        return switch (p) {
            case Byte b -> new Stored(SoulCore.DATA_TYPE_BYTE, new byte[] {b});
            case Short v ->
                new Stored(SoulCore.DATA_TYPE_SHORT, le(2).putShort(v).array());
            case Integer v -> new Stored(SoulCore.DATA_TYPE_INT, le(4).putInt(v).array());
            case Long v -> new Stored(SoulCore.DATA_TYPE_LONG, le(8).putLong(v).array());
            case Float v ->
                new Stored(SoulCore.DATA_TYPE_FLOAT, le(4).putFloat(v).array());
            case Double v ->
                new Stored(SoulCore.DATA_TYPE_DOUBLE, le(8).putDouble(v).array());
            case byte[] v -> new Stored(SoulCore.DATA_TYPE_BYTE_ARRAY, v.clone());
            case String v -> new Stored(SoulCore.DATA_TYPE_STRING, v.getBytes(StandardCharsets.UTF_8));
            case int[] v -> {
                ByteBuffer b = le(v.length * 4);
                b.asIntBuffer().put(v);
                yield new Stored(SoulCore.DATA_TYPE_INT_ARRAY, b.array());
            }
            case long[] v -> {
                ByteBuffer b = le(v.length * 8);
                b.asLongBuffer().put(v);
                yield new Stored(SoulCore.DATA_TYPE_LONG_ARRAY, b.array());
            }
            default -> null;
        };
    }

    /** A value as NBT (a primitive, a compound or a list) as the server stores it. */
    private static Stored nbtValue(Object nbt) {
        if (nbt instanceof Map<?, ?> || nbt instanceof java.util.List<?>) {
            int kind = nbt instanceof Map<?, ?> ? SoulCore.DATA_TYPE_COMPOUND : SoulCore.DATA_TYPE_LIST;
            return new Stored(kind, Snbt.write(nbt).getBytes(StandardCharsets.UTF_8));
        }
        Stored v = scalar(nbt);
        if (v == null) {
            throw new IllegalArgumentException("Not a persistent data value: " + nbt);
        }
        return v;
    }

    /** Sets a value as NBT (a primitive, a compound or a list) as {@link #set} stores it. */
    void setNbt(String name, Object nbt) {
        Stored stored = nbtValue(nbt);
        write(
                name,
                nbt instanceof Map<?, ?> || nbt instanceof java.util.List<?> ? nbt : kept(nbt),
                () -> store(name, stored),
                "PersistentDataContainer.set");
    }

    /** Writes a value ({@code nbt}, null removes it) with {@code call}, or here for an entity the server does not have. */
    private void write(String name, Object nbt, java.util.function.IntSupplier call, String what) {
        if (entity instanceof VPlayerProps p && p.keepData(name, nbt, () -> entity.write(call, what))) return;
        // the call names the entity by its UUID
        UnloadedEntities.change(entity, live -> live.write(call, what));
        if (writtenHere(name, nbt)) return;
        try {
            entity.write(call, what);
            // its state may have been kept just before this write
            if (Ctx.offMain() && entity.removedNow()) writtenHere(name, nbt);
        } catch (IllegalStateException | UnsupportedOperationException e) {
            // the entity left its world under this write: its kept state takes the value
            if (!entity.removedNow() || !writtenHere(name, nbt)) throw e;
        }
    }

    /**
     * Writes to the values of a player that logs in or of a removed entity, which keeps them as
     * Paper's removed entity its container; false for every other entity.
     */
    private boolean writtenHere(String name, Object nbt) {
        Map<String, Object> login = login();
        if (login != null) {
            put(login, name, nbt);
            return true;
        }
        return VEntity.editRemoved(entity, data -> {
            Map<String, Object> values = new java.util.LinkedHashMap<>(removedValues(data));
            put(values, name, nbt);
            data.put("BukkitValues", values);
        });
    }

    private static void put(Map<String, Object> values, String name, Object nbt) {
        if (nbt == null) {
            values.remove(name);
        } else {
            values.put(name, nbt);
        }
    }

    @Override
    protected String nbtText() {
        return Snbt.write(snapshot());
    }

    /**
     * As Paper's putAll: every tag set, replacing values with the same key. Writes every tag it can
     * before it reports one it cannot store (NBT-API clears the container first, so a value the
     * server refuses must not cost the others).
     */
    @Override
    protected void putNbtText(String snbt) {
        Map<String, Object> tags = Snbt.compound(snbt);
        if (login() == null) entity.checkSession();
        RuntimeException failed = null;
        for (Map.Entry<String, Object> tag : tags.entrySet()) {
            try {
                if (namespaced(tag.getKey())) {
                    setNbt(tag.getKey(), tag.getValue());
                }
            } catch (RuntimeException e) {
                if (failed == null) {
                    failed = e;
                } else {
                    failed.addSuppressed(e);
                }
            }
        }
        if (failed != null) {
            throw failed;
        }
    }

    @Override
    protected void removeRaw(String name) {
        if (namespaced(name)) {
            remove(name);
        }
    }

    @Override
    protected void clearRaw() {
        for (String name : names()) {
            remove(name);
        }
    }

    /** Whether a tag's name is a namespaced key ({@code namespace:key}), the only names the server stores. */
    private static boolean namespaced(String name) {
        return name.indexOf(':') > 0 && NamespacedKey.fromString(name) != null;
    }

    /** All values as NBT, keyed by their key's string. */
    Map<String, Object> snapshot() {
        if (gone() == null && !Ctx.mine() && SoulEntities.hostMinor() >= 17) {
            // Another thread asks for the world with every call: one call gives all values as they are together.
            entity.checkReadable();
            byte[] nbt = EntityBytes.read(entity.getUniqueId());
            if (nbt != null) {
                try {
                    return new java.util.LinkedHashMap<>(removedValues(BinaryNbt.readRoot(nbt)));
                } catch (java.io.IOException e) {
                    throw new IllegalStateException("Unreadable entity data", e);
                }
            }
        }
        Map<String, Object> out = new java.util.LinkedHashMap<>();
        for (String name : names()) {
            Object v = read(name);
            if (v != null) out.put(name, v instanceof Nested n ? n.nbt() : v);
        }
        return out;
    }

    @Override
    public byte[] serializeToBytes() {
        // as Paper: the compound as uncompressed binary NBT
        return BinaryNbt.write(snapshot());
    }

    @Override
    public void readFromBytes(byte[] bytes, boolean clear) throws java.io.IOException {
        Map<String, Object> nbt = VPersistentData.parse(bytes);
        if (clear) {
            for (NamespacedKey key : getKeys()) remove(key);
        }
        nbt.forEach((name, v) -> {
            NamespacedKey key = NamespacedKey.fromString(name);
            if (key != null) setNbt(key.toString(), v);
        });
    }

    @Override
    public void copyTo(PersistentDataContainer other, boolean replace) {
        VEntityKinds.notNull(other, "The target container");
        VPersistentData.fromNbt(snapshot()).copyTo(other, replace);
    }

    private int store(String name, Stored value) {
        byte[] bytes = value.bytes();
        var s = Native.scratch();
        MemorySegment data = s.alloc(Math.max(bytes.length, 1));
        MemorySegment.copy(bytes, 0, data, JAVA_BYTE, 0, bytes.length);
        MemorySegment rec = s.alloc(SoulCore.DataValue.SIZE);
        rec.fill((byte) 0);
        rec.set(JAVA_INT, SoulCore.DataValue.kind, value.kind());
        rec.set(ADDRESS, SoulCore.DataValue.bytes + SoulCore.Bytes.ptr, data);
        rec.set(JAVA_LONG, SoulCore.DataValue.bytes + SoulCore.Bytes.len, bytes.length);
        return SoulEntities.set_data(Ctx.current(), s.uuid(entity.getUniqueId()), s.str(name), rec);
    }

    /** A nested container or list as NBT (a compound or a list), as an item's container holds it. */
    private static <P, C> Object nested(NamespacedKey key, PersistentDataType<P, C> type, C value) {
        VPersistentData one = new VPersistentData();
        one.set(key, type, value);
        Object nbt = one.toNbt().get(key.toString());
        if (!(nbt instanceof java.util.Map<?, ?>) && !(nbt instanceof java.util.List<?>)) {
            throw new UnsupportedOperationException("Open Bukkit Layer: entity persistent data of type "
                    + type.getPrimitiveType().getSimpleName() + " is not stored yet");
        }
        return nbt;
    }

    /** A stored compound or list (parsed SNBT), read through a container that holds only it. */
    private record Nested(Object nbt) {
        VPersistentData holder(NamespacedKey key) {
            return VPersistentData.fromNbt(java.util.Map.of(key.toString(), nbt));
        }
    }

    private static ByteBuffer le(int size) {
        return ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN);
    }

    /** Entity.remove retains the server's NBT before the UUID leaves the world. */
    @SuppressWarnings("unchecked")
    private static Map<String, Object> removedValues(Map<String, Object> data) {
        Object values = data.get("BukkitValues");
        return values == null ? Map.of() : (Map<String, Object>) values;
    }

    /** The stored primitive value of a key; null when there is none. */
    private Object read(NamespacedKey key) {
        return read(key.toString());
    }

    /**
     * The values of an entity that is gone: a removed one's, or a player's as its session ended (or
     * began to, for other threads than the quit listeners'), which Paper's player object keeps.
     * Null while the server has them.
     */
    private Map<String, Object> gone() {
        if (entity instanceof VPlayerProps p) p.settleQuit();
        var removed = entity.removedData;
        if (removed != null) {
            synchronized (removed) {
                return new java.util.LinkedHashMap<>(removedValues(removed));
            }
        }
        return entity instanceof VPlayerProps p ? p.finalData() : null;
    }

    /** {@link #gone} once the server refused a read: another facade may keep the state of the removed entity. */
    private Map<String, Object> goneSince() {
        entity.removedNow();
        return gone();
    }

    private static Object kept(Object value) {
        return switch (value) {
            case byte[] a -> a.clone();
            case int[] a -> a.clone();
            case long[] a -> a.clone();
            case Map<?, ?> m -> new Nested(Snbt.parse(Snbt.write(m)));
            case java.util.List<?> l -> new Nested(Snbt.parse(Snbt.write(l)));
            case null, default -> value;
        };
    }

    /** The stored primitive value of a tag's name; null when there is none. */
    private Object read(String name) {
        var gone = gone();
        if (gone != null) {
            return kept(gone.get(name));
        }
        entity.checkReadable();
        var s = Native.scratch();
        int[] kind = new int[1];
        byte[][] value = new byte[1][];
        int status = Native.forEach(
                sink -> SoulEntities.data(Ctx.current(), s.uuid(entity.getUniqueId()), s.str(name), sink), item -> {
                    kind[0] = item.get(JAVA_INT, SoulCore.DataValue.kind);
                    long len = item.get(JAVA_LONG, SoulCore.DataValue.bytes + SoulCore.Bytes.len);
                    value[0] = len == 0
                            ? new byte[0]
                            : item.get(ADDRESS, SoulCore.DataValue.bytes + SoulCore.Bytes.ptr)
                                    .reinterpret(len)
                                    .toArray(JAVA_BYTE);
                });
        if (status == SoulCore.STATUS_NOT_FOUND) {
            // the read may have waited for the world while the player quit or the entity left
            gone = goneSince();
            if (gone != null) return kept(gone.get(name));
            if (!names().contains(name)) return null;
        }
        Ctx.check(status, "PersistentDataContainer.get");
        if (value[0] == null) throw new IllegalStateException("Missing persistent data payload");
        ByteBuffer b = ByteBuffer.wrap(value[0]).order(ByteOrder.LITTLE_ENDIAN);
        return switch (kind[0]) {
            case SoulCore.DATA_TYPE_BYTE -> b.get();
            case SoulCore.DATA_TYPE_SHORT -> b.getShort();
            case SoulCore.DATA_TYPE_INT -> b.getInt();
            case SoulCore.DATA_TYPE_LONG -> b.getLong();
            case SoulCore.DATA_TYPE_FLOAT -> b.getFloat();
            case SoulCore.DATA_TYPE_DOUBLE -> b.getDouble();
            case SoulCore.DATA_TYPE_BYTE_ARRAY -> b.array();
            case SoulCore.DATA_TYPE_STRING -> new String(b.array(), StandardCharsets.UTF_8);
            case SoulCore.DATA_TYPE_INT_ARRAY -> {
                int[] a = new int[b.remaining() / 4];
                b.asIntBuffer().get(a);
                yield a;
            }
            case SoulCore.DATA_TYPE_LONG_ARRAY -> {
                long[] a = new long[b.remaining() / 8];
                b.asLongBuffer().get(a);
                yield a;
            }
            case SoulCore.DATA_TYPE_COMPOUND, SoulCore.DATA_TYPE_LIST ->
                new Nested(Snbt.parse(new String(b.array(), StandardCharsets.UTF_8)));
            default -> throw new IllegalStateException("Unknown persistent data type " + kind[0]);
        };
    }

    @Override
    public <P, C> C get(NamespacedKey key, PersistentDataType<P, C> type) {
        VPersistentData.check(key, type);
        Object p = read(key);
        if (p == null) {
            return null;
        }
        if (p instanceof Nested n) {
            return n.holder(key).get(key, type);
        }
        if (!type.getPrimitiveType().isInstance(p)) {
            throw new IllegalArgumentException(
                    "The found tag instance (" + p.getClass().getSimpleName() + ") cannot store "
                            + type.getPrimitiveType().getSimpleName());
        }
        return type.fromPrimitive(type.getPrimitiveType().cast(p), this);
    }

    @Override
    public <P, C> C getOrDefault(NamespacedKey key, PersistentDataType<P, C> type, C defaultValue) {
        if (key == null || type == null) {
            throw new IllegalArgumentException("The " + (key == null ? "key" : "type") + " cannot be null");
        }
        C v = get(key, type);
        return v == null ? defaultValue : v;
    }

    @Override
    public <P, C> boolean has(NamespacedKey key, PersistentDataType<P, C> type) {
        VPersistentData.check(key, type);
        Object p = read(key);
        if (p instanceof Nested n) {
            return n.holder(key).has(key, type);
        }
        return p != null && type.getPrimitiveType().isInstance(p);
    }

    @Override
    public boolean has(NamespacedKey key) {
        VEntityKinds.notNull(key, "The NamespacedKey key");
        return read(key) != null;
    }

    @Override
    public void remove(NamespacedKey key) {
        remove(key.toString());
    }

    private void remove(String name) {
        write(
                name,
                null,
                () -> {
                    var s = Native.scratch();
                    return SoulEntities.remove_data(Ctx.current(), s.uuid(entity.getUniqueId()), s.str(name));
                },
                "PersistentDataContainer.remove");
    }

    @Override
    public Set<NamespacedKey> getKeys() {
        return keys(names());
    }

    /** The names of the stored tags. */
    java.util.List<String> names() {
        var gone = gone();
        if (gone != null) {
            return new java.util.ArrayList<>(gone.keySet());
        }
        var s = Native.scratch();
        entity.checkReadable();
        java.util.List<String> names = new java.util.ArrayList<>();
        int status = Native.forEach(
                sink -> SoulEntities.data_keys(Ctx.current(), s.uuid(entity.getUniqueId()), sink),
                item -> names.add(Native.string(item)));
        if (status == SoulCore.STATUS_NOT_FOUND) {
            // the read may have waited for the world while the player quit or the entity left
            gone = goneSince();
            if (gone != null) return new java.util.ArrayList<>(gone.keySet());
        }
        Ctx.check(status, "PersistentDataContainer.getKeys");
        return names;
    }

    private static Set<NamespacedKey> keys(Iterable<String> names) {
        Set<NamespacedKey> keys = new LinkedHashSet<>();
        for (String line : names) {
            NamespacedKey k = line.isEmpty() ? null : NamespacedKey.fromString(line);
            if (k != null) {
                keys.add(k);
            }
        }
        return keys;
    }

    @Override
    public boolean isEmpty() {
        return getKeys().isEmpty();
    }

    @Override
    public int getSize() {
        return getKeys().size();
    }

    @Override
    public PersistentDataType<?, ?> getPrimitiveStorageType(Key key) {
        if (key == null) {
            throw new IllegalArgumentException("The key cannot be null");
        }
        Object p = read(new NamespacedKey(key.namespace(), key.value()));
        return switch (p) {
            case null -> null;
            case Byte b -> PersistentDataType.BYTE;
            case Short v -> PersistentDataType.SHORT;
            case Integer v -> PersistentDataType.INTEGER;
            case Long v -> PersistentDataType.LONG;
            case Float v -> PersistentDataType.FLOAT;
            case Double v -> PersistentDataType.DOUBLE;
            case byte[] v -> PersistentDataType.BYTE_ARRAY;
            case String v -> PersistentDataType.STRING;
            case int[] v -> PersistentDataType.INTEGER_ARRAY;
            case long[] v -> PersistentDataType.LONG_ARRAY;
            case Nested n when n.nbt() instanceof java.util.Map<?, ?> -> PersistentDataType.TAG_CONTAINER;
            case Nested n
            when n.nbt() instanceof java.util.List<?> l
                    && !l.isEmpty()
                    && l.getFirst() instanceof java.util.Map<?, ?> -> PersistentDataType.TAG_CONTAINER_ARRAY;
            default -> null;
        };
    }

    @Override
    public PersistentDataAdapterContext getAdapterContext() {
        // a context of its own, as Paper's (not the container itself)
        return this::newPersistentDataContainer;
    }

    @Override
    public PersistentDataContainer newPersistentDataContainer() {
        return new VPersistentData();
    }
}

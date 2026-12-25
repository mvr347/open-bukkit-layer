// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.kyori.adventure.key.Key;
import org.bukkit.NamespacedKey;
import org.bukkit.persistence.PersistentDataAdapterContext;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;

/**
 * A {@link PersistentDataContainer}: values in their primitive form, keyed by namespaced key. As NBT
 * it is a compound (an item's {@code custom_data.PublicBukkitValues}), written with {@link Snbt}.
 * Tags whose name is not a namespaced key (NBT-API's {@code blocks} in a chunk's container) are kept
 * as they are, as Paper keeps every tag of its compound; {@link #getKeys} leaves them out, as Paper's.
 */
public final class VPersistentData extends org.bukkit.craftbukkit.persistence.DirtyCraftPersistentDataContainer
        implements PersistentDataContainer, PersistentDataAdapterContext {
    private final Map<NamespacedKey, Object> values = new LinkedHashMap<>();
    /** Tags whose name is not a namespaced key, as NBT. */
    private final Map<String, Object> raw = new LinkedHashMap<>();

    public VPersistentData() {}

    /** A container read from its NBT compound. */
    @SuppressWarnings("unchecked")
    static VPersistentData fromNbt(Map<String, Object> nbt) {
        VPersistentData d = new VPersistentData();
        nbt.forEach((k, v) -> {
            NamespacedKey key = namespaced(k);
            if (key != null) {
                d.values.put(key, v instanceof Map<?, ?> m ? fromNbt((Map<String, Object>) m) : v);
            } else {
                d.raw.put(k, v);
            }
        });
        return d;
    }

    /** The namespaced key a tag's name is ({@code namespace:key}), null for any other name. */
    private static NamespacedKey namespaced(String name) {
        return name.indexOf(':') > 0 ? NamespacedKey.fromString(name) : null;
    }

    @Override
    protected String nbtText() {
        return Snbt.write(toNbt());
    }

    @Override
    protected void putNbtText(String snbt) {
        putAll(fromNbt(Snbt.compound(snbt)));
    }

    private void putAll(VPersistentData d) {
        values.putAll(d.values);
        raw.putAll(d.raw);
    }

    @Override
    protected void removeRaw(String key) {
        NamespacedKey k = namespaced(key);
        if (k != null) {
            values.remove(k);
        } else {
            raw.remove(key);
        }
    }

    @Override
    protected void clearRaw() {
        values.clear();
        raw.clear();
    }

    /** The NBT compound of this container. */
    Map<String, Object> toNbt() {
        Map<String, Object> out = new LinkedHashMap<>();
        values.forEach((k, v) -> out.put(k.toString(), nbt(v)));
        out.putAll(raw);
        return out;
    }

    private static Object nbt(Object v) {
        if (v instanceof VPersistentData d) {
            return d.toNbt();
        }
        if (v instanceof PersistentDataContainer[] a) {
            List<Object> l = new ArrayList<>();
            for (PersistentDataContainer c : a) {
                l.add(((VPersistentData) c).toNbt());
            }
            return l;
        }
        if (v instanceof List<?> list) {
            List<Object> l = new ArrayList<>();
            list.forEach(x -> l.add(nbt(x)));
            return l;
        }
        if (v instanceof Boolean b) {
            return (byte) (b ? 1 : 0);
        }
        return v;
    }

    @Override
    public PersistentDataContainer newPersistentDataContainer() {
        return new VPersistentData();
    }

    @Override
    public <P, C> void set(NamespacedKey key, PersistentDataType<P, C> type, C value) {
        values.put(key, primitiveOf(key, type, value, this));
    }

    /** As Paper: the arguments checked (IllegalArgumentException), the value as its primitive type. */
    static <P, C> P primitiveOf(
            NamespacedKey key, PersistentDataType<P, C> type, C value, PersistentDataAdapterContext context) {
        check(key, type);
        VEntityKinds.notNull(value, "The provided value");
        P p = type.toPrimitive(value, context);
        if (!type.getPrimitiveType().isInstance(p)) {
            throw new IllegalArgumentException(
                    "The found tag instance (" + p.getClass().getSimpleName() + ") cannot store "
                            + type.getPrimitiveType().getSimpleName());
        }
        return own(p);
    }

    /**
     * A value as only its container holds it (as Paper's, which stores and reads copies): arrays
     * and containers copied, so that a plugin changing its own never changes a stored one.
     */
    @SuppressWarnings("unchecked")
    private static <P> P own(P v) {
        Object o = switch (v) {
            case byte[] a -> a.clone();
            case int[] a -> a.clone();
            case long[] a -> a.clone();
            case VPersistentData d -> d.copy();
            case PersistentDataContainer[] a -> {
                PersistentDataContainer[] c = a.clone();
                for (int i = 0; i < c.length; i++) {
                    c[i] = own(c[i]);
                }
                yield c;
            }
            case List<?> l
            when !l.isEmpty() && !(l.getFirst() instanceof Number || l.getFirst() instanceof String) -> {
                List<Object> c = new ArrayList<>(l.size());
                l.forEach(x -> c.add(own(x)));
                yield c;
            }
            default -> v;
        };
        return (P) o;
    }

    /** As Paper: a null key or type is an IllegalArgumentException. */
    static void check(NamespacedKey key, PersistentDataType<?, ?> type) {
        VEntityKinds.notNull(key, "The NamespacedKey key");
        VEntityKinds.notNull(type, "The provided type");
    }

    @Override
    public void remove(NamespacedKey key) {
        values.remove(key);
    }

    @Override
    public void readFromBytes(byte[] bytes, boolean clear) throws IOException {
        if (clear) {
            clearRaw();
        }
        putAll(fromNbt(parse(bytes)));
    }

    /** What {@link #serializeToBytes} wrote: binary NBT as Paper's, or SNBT as earlier versions of the layer wrote. */
    static Map<String, Object> parse(byte[] bytes) throws IOException {
        if (bytes.length > 0 && bytes[0] == '{') {
            try {
                return Snbt.compound(new String(bytes, StandardCharsets.UTF_8));
            } catch (RuntimeException e) {
                throw new IOException(e);
            }
        }
        return BinaryNbt.readRoot(bytes);
    }

    @Override
    public <P, C> boolean has(NamespacedKey key, PersistentDataType<P, C> type) {
        check(key, type);
        Object v = values.get(key);
        return v != null && primitive(v, type.getPrimitiveType()) != null;
    }

    @Override
    public boolean has(NamespacedKey key) {
        VEntityKinds.notNull(key, "The NamespacedKey key");
        return values.containsKey(key);
    }

    @Override
    public <P, C> C get(NamespacedKey key, PersistentDataType<P, C> type) {
        check(key, type);
        Object v = values.get(key);
        if (v == null) {
            return null;
        }
        P p = primitive(v, type.getPrimitiveType());
        if (p == null) {
            throw new IllegalArgumentException("The value of " + key + " is not a "
                    + type.getPrimitiveType().getSimpleName());
        }
        return type.fromPrimitive(own(p), this);
    }

    /** A stored value as the primitive type, converting NBT number forms; null when it does not fit. */
    @SuppressWarnings("unchecked")
    private static <P> P primitive(Object v, Class<P> type) {
        if (type.isInstance(v)) {
            return (P) v;
        }
        if (v instanceof Number n) {
            Object c = switch (type.getName()) {
                case "java.lang.Byte" -> n.byteValue();
                case "java.lang.Short" -> n.shortValue();
                case "java.lang.Integer" -> n.intValue();
                case "java.lang.Long" -> n.longValue();
                case "java.lang.Float" -> n.floatValue();
                case "java.lang.Double" -> n.doubleValue();
                case "java.lang.Boolean" -> n.intValue() != 0;
                default -> null;
            };
            return (P) c;
        }
        if (v instanceof Boolean b && type == Byte.class) {
            return (P) (Byte) (byte) (b ? 1 : 0);
        }
        if (v instanceof List<?> l && type == PersistentDataContainer[].class) {
            PersistentDataContainer[] a = new PersistentDataContainer[l.size()];
            for (int i = 0; i < a.length; i++) {
                if (!(l.get(i) instanceof PersistentDataContainer c)) {
                    return null;
                }
                a[i] = c;
            }
            return (P) a;
        }
        return null;
    }

    @Override
    public <P, C> C getOrDefault(NamespacedKey key, PersistentDataType<P, C> type, C defaultValue) {
        if (key == null || type == null) {
            throw new IllegalArgumentException("The " + (key == null ? "key" : "type") + " cannot be null");
        }
        C v = has(key, type) ? get(key, type) : null;
        return v != null ? v : defaultValue;
    }

    @Override
    public PersistentDataType<?, ?> getPrimitiveStorageType(Key key) {
        if (key == null) {
            throw new IllegalArgumentException("The key cannot be null");
        }
        Object v = values.get(key instanceof NamespacedKey k ? k : new NamespacedKey(key.namespace(), key.value()));
        return switch (v) {
            case null -> null;
            case Byte b -> PersistentDataType.BYTE;
            case Short b -> PersistentDataType.SHORT;
            case Integer b -> PersistentDataType.INTEGER;
            case Long b -> PersistentDataType.LONG;
            case Float b -> PersistentDataType.FLOAT;
            case Double b -> PersistentDataType.DOUBLE;
            case Boolean b -> PersistentDataType.BOOLEAN;
            case String b -> PersistentDataType.STRING;
            case byte[] b -> PersistentDataType.BYTE_ARRAY;
            case int[] b -> PersistentDataType.INTEGER_ARRAY;
            case long[] b -> PersistentDataType.LONG_ARRAY;
            case PersistentDataContainer b -> PersistentDataType.TAG_CONTAINER;
            default -> null;
        };
    }

    @Override
    public Set<NamespacedKey> getKeys() {
        return Set.copyOf(values.keySet());
    }

    @Override
    public boolean isEmpty() {
        return values.isEmpty() && raw.isEmpty();
    }

    @Override
    public void copyTo(PersistentDataContainer other, boolean replace) {
        VEntityKinds.notNull(other, "The target container");
        if (!(other instanceof VPersistentData o)) {
            // a stored container (a block's, an entity's, an item's): its values as one write
            Map<String, Object> nbt = toNbt();
            if (!replace) nbt.keySet().removeIf(k -> namespaced(k) instanceof NamespacedKey key && other.has(key));
            if (nbt.isEmpty()) return;
            try {
                other.readFromBytes(BinaryNbt.write(nbt), false);
            } catch (IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
            return;
        }
        values.forEach((k, v) -> {
            if (replace || !o.values.containsKey(k)) {
                o.values.put(k, v);
            }
        });
        raw.forEach((k, v) -> {
            if (replace || !o.raw.containsKey(k)) {
                o.raw.put(k, v);
            }
        });
    }

    @Override
    public PersistentDataAdapterContext getAdapterContext() {
        // a context of its own, as Paper's (not the container itself)
        return this::newPersistentDataContainer;
    }

    @Override
    public byte[] serializeToBytes() {
        // as Paper: the compound as uncompressed binary NBT
        return BinaryNbt.write(toNbt());
    }

    @Override
    public int getSize() {
        return values.size() + raw.size();
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof VPersistentData d && Snbt.write(toNbt()).equals(Snbt.write(d.toNbt()));
    }

    @Override
    public int hashCode() {
        return Snbt.write(toNbt()).hashCode();
    }

    VPersistentData copy() {
        VPersistentData d = new VPersistentData();
        d.putAll(this);
        return d;
    }
}

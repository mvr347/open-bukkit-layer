// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import io.papermc.paper.registry.RegistryAccess;
import io.papermc.paper.registry.RegistryKey;
import java.lang.foreign.MemorySegment;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.Keyed;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.block.data.BlockData;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.inventory.ItemStack;
import org.openbukkit.abi.*;
import org.openbukkit.jvm.Native;

/**
 * The entity kinds: what the API interfaces of entity types ({@code ArmorStand}, {@code
 * TextDisplay}, {@code Villager}, ...) declare, as mixin interfaces whose default methods read and
 * write the entity's data as Vanilla saves it ({@code /data get entity}, {@code /data merge
 * entity}). {@link VEntity#create} adds the mixins of a type to its generated class; what no
 * mixin implements still throws.
 */
public final class VEntityKinds {
    private VEntityKinds() {}

    /** A mixin: the API interface it implements, its interface, and entity types it is not for. */
    private record Mixin(Class<?> api, Class<?> mixin, Set<EntityType> except) {}

    private static final List<Mixin> MIXINS = new ArrayList<>();

    static {
        VEntityObjects.register();
        VEntityProjectiles.register();
        VEntityMobs.register();
        VEntityActions.register();
        VEntityMobsMore.register();
        VEntityState.register();
        VEntityProps.register();
        VEntityCore.register();
        VEntityGameActs.register();
        VMountInventory.register();
        VEntityPaper.register();
        VEntityGaps.register();
        VEntityTraits.register();
        VEntityBody.register();
        VEntityCombat.register();
        VEntityMobState.register();
        VEntityRound3.register();
        register(org.bukkit.entity.LivingEntity.class, VEntityLiving.class);
    }

    /** Adds a mixin for the entity types whose API interface extends {@code api}, except the given ones. */
    static void register(Class<?> api, Class<?> mixin, EntityType... except) {
        MIXINS.add(new Mixin(api, mixin, Set.of(except)));
    }

    /** The interfaces the generated class of an entity type implements: its API interface and its mixins. */
    static Class<?>[] interfaces(EntityType type) {
        Class<?> api = type.getEntityClass();
        List<Class<?>> out = new ArrayList<>();
        out.add(api);
        for (Mixin m : MIXINS) {
            if (m.api.isAssignableFrom(api) && !m.except.contains(type)) {
                out.add(m.mixin);
            }
        }
        return out.toArray(Class<?>[]::new);
    }

    /**
     * The methods two mixins of one entity type both implement without one extending the other
     * (the JVM could not choose between them): empty when the mixins are consistent.
     */
    static List<String> conflicts() {
        List<String> out = new ArrayList<>();
        for (EntityType type : EntityType.values()) {
            if (type.getEntityClass() == null || !type.getEntityClass().isInterface()) {
                continue;
            }
            Map<String, Class<?>> by = new HashMap<>();
            for (Class<?> c : interfaces(type)) {
                if (c == type.getEntityClass()) {
                    continue;
                }
                for (Class<?> i : withSupers(c)) {
                    if (!i.getName().startsWith(VEntityKinds.class.getPackageName() + ".")) {
                        continue;
                    }
                    for (Method m : i.getDeclaredMethods()) {
                        if (!m.isDefault() || Modifier.isStatic(m.getModifiers())) {
                            continue;
                        }
                        String k = m.getName()
                                + java.lang.invoke.MethodType.methodType(m.getReturnType(), m.getParameterTypes());
                        Class<?> other = by.putIfAbsent(k, i);
                        if (other != null
                                && other != i
                                && !other.isAssignableFrom(i)
                                && !i.isAssignableFrom(other)
                                && !mostSpecificOverrides(type, k, other, i)) {
                            out.add(type + ": " + k + " in " + other.getSimpleName() + " and " + i.getSimpleName());
                        }
                    }
                }
            }
        }
        return out;
    }

    /** Whether a third mixin of the type extends both and declares the method itself. */
    private static boolean mostSpecificOverrides(EntityType type, String k, Class<?> a, Class<?> b) {
        for (Class<?> c : interfaces(type)) {
            for (Class<?> i : withSupers(c)) {
                if (i != a && i != b && a.isAssignableFrom(i) && b.isAssignableFrom(i)) {
                    for (Method m : i.getDeclaredMethods()) {
                        if (m.isDefault()
                                && k.equals(m.getName()
                                        + java.lang.invoke.MethodType.methodType(
                                                m.getReturnType(), m.getParameterTypes()))) {
                            return true;
                        }
                    }
                }
            }
        }
        return false;
    }

    private static Set<Class<?>> withSupers(Class<?> c) {
        Set<Class<?>> out = new java.util.LinkedHashSet<>();
        java.util.ArrayDeque<Class<?>> todo = new java.util.ArrayDeque<>(List.of(c));
        while (!todo.isEmpty()) {
            Class<?> i = todo.pop();
            if (out.add(i)) {
                todo.addAll(List.of(i.getInterfaces()));
            }
        }
        return out;
    }

    // ----- Reading and writing an entity's data

    /**
     * The data of entities that exist only in the layer, not in a world (the self test checks the
     * mixins on them): read and merged here instead of through the server.
     */
    static final Map<UUID, Map<String, Object>> DETACHED = new java.util.concurrent.ConcurrentHashMap<>();

    static Map<String, Object> detached(Entity e) {
        var state = VWorldGaps.Unspawned.state(e);
        return state != null ? state.nbt : DETACHED.isEmpty() ? null : DETACHED.get(e.getUniqueId());
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> compound(String text) {
        if (Snbt.parse(text) instanceof Map<?, ?> map) return (Map<String, Object>) map;
        throw new IllegalStateException("Expected entity data compound");
    }

    static void requireSpawnData(Map<String, Object> data) {
        if (data.get("Passengers") instanceof List<?> riders && !riders.isEmpty()) {
            throw new UnsupportedOperationException("Cannot atomically spawn an entity with passengers");
        }
        if (data.get("Bukkit.persist") instanceof Number n && n.intValue() == 0 && SoulEntities.hostMinor() < 20) {
            throw new UnsupportedOperationException("Spawning non-persistent entities requires entities 1.20");
        }
        if (data.containsKey("BukkitValues") && SoulEntities.hostMinor() < 19) {
            throw new UnsupportedOperationException("Spawning persistent data requires entities 1.19");
        }
    }

    static Map<String, Object> nbt(Entity e) {
        if (e instanceof VEntity v && v.shadow != null) return compound(NmsMode.shadowData(v.shadow));
        Map<String, Object> detached = detached(e);
        if (detached != null) {
            var state = VWorldGaps.Unspawned.state(e);
            return state == null ? detached : state.snapshot();
        }
        Map<String, Object> data = compound(NativeAccess.entityData(e));
        if (data.isEmpty()) throw new IllegalStateException("Empty entity data");
        return data;
    }

    static void merge(Entity e, Map<String, Object> values) {
        if (VEntity.editRemoved(e, d -> mergeInto(d, compound(Snbt.write(values))))) {
            return;
        }
        if (LoginPlayer.edit(e, d -> mergeInto(d, compound(Snbt.write(values))))) {
            return;
        }
        if (e instanceof VEntity v && v.shadow != null) {
            Map<String, Object> data = nbt(e);
            mergeInto(data, compound(Snbt.write(values)));
            NmsMode.setShadowData(v.shadow, Snbt.write(data));
            return;
        }
        Map<String, Object> detached = detached(e);
        if (detached != null) {
            var state = VWorldGaps.Unspawned.state(e);
            if (state != null) state.merge(compound(Snbt.write(values)));
            else mergeInto(detached, compound(Snbt.write(values)));
            return;
        }
        if (e instanceof VEntity v) v.checkSession();
        var s = Native.scratch();
        Ctx.check(
                SoulEntities.merge_nbt(Ctx.current(), s.uuid(e.getUniqueId()), s.str(Snbt.write(values))),
                "Entity data");
        if (e instanceof VEntity v && v.queuedSpawn() instanceof Map<String, Object> data) {
            mergeInto(data, compound(Snbt.write(values)));
        }
    }

    /** Changes the data of an entity the server does not have (removed, detached or in a shadow); false for one it has. */
    static boolean changedHere(Entity e, java.util.function.Consumer<Map<String, Object>> change) {
        if (VEntity.editRemoved(e, change) || LoginPlayer.edit(e, change)) {
            return true;
        }
        if (e instanceof VEntity v && v.shadow != null) {
            Map<String, Object> data = nbt(e);
            change.accept(data);
            NmsMode.setShadowData(v.shadow, Snbt.write(data));
            return true;
        }
        Map<String, Object> detached = detached(e);
        if (detached == null) {
            return false;
        }
        change.accept(detached);
        return true;
    }

    /**
     * Sets the item saved under {@code key} (null or empty: none). The old item goes whole: a merge
     * would leave its components in the new one, and an empty item would change nothing.
     */
    static void setItem(Entity e, String key, ItemStack item) {
        Map<String, Object> value = compound(Snbt.write(itemNbt(item)));
        if (changedHere(e, d -> putItem(d, key, value))) {
            return;
        }
        if (SoulEntities.hostMinor() < 25) {
            merge(e, key, value);
            return;
        }
        if (e instanceof VEntity v) v.checkSession();
        if (EntityApi.edit(e.getUniqueId(), data -> putItem(data, key, value))) return;
        Map<String, Object> spawn = e instanceof VEntity v ? v.queuedSpawn() : null;
        if (spawn == null) Ctx.check(SoulCore.STATUS_NOT_FOUND, "Entity data");
        // The server adds it after this callback: the old item goes first, with its components
        if (spawn.get(key) instanceof Map<?, ?> old && old.containsKey("components")) {
            merge(e, key, e instanceof org.bukkit.entity.Item ? Map.of() : "");
        }
        spawn.remove(key);
        merge(e, key, value);
    }

    private static void putItem(Map<String, Object> data, String key, Map<String, Object> item) {
        if (item.isEmpty()) data.remove(key);
        else data.put(key, item);
    }

    static void removeField(Entity entity, String... path) {
        if (changedHere(entity, data -> removeFrom(data, path, 0))) return;
        if (!fieldOperations()) {
            throw new UnsupportedOperationException("Removing entity fields requires entities 1.18");
        }
        String field = path[path.length - 1];
        int prop = switch (field) {
            case "potion" -> SoulEntities.PROP_CLEAR_BASE_POTION;
            case "custom_color" -> SoulEntities.PROP_CLEAR_POTION_COLOR;
            default -> SoulEntities.PROP_FORGET_MEMORY;
        };
        MemorySegment value;
        if (prop == SoulEntities.PROP_FORGET_MEMORY) {
            int key = Api.key(field);
            value = VEntityGameActs.record(SoulCore.VALUE_TAG_KEY);
            value.set(java.lang.foreign.ValueLayout.JAVA_INT, SoulCore.Value.key, key);
        } else {
            Native.scratch();
            value = NativeProps.flag(true);
        }
        int status = SoulEntities.set(Ctx.current(), Native.scratchKept().uuid(entity.getUniqueId()), prop, value);
        Ctx.check(status, "Remove " + field);
    }

    /**
     * Whether {@code e} is in the world of a server with entities 1.{@code minor}: its properties
     * are asked and set there. One that is not (yet or any more) has only its data.
     */
    static boolean live(Entity e, int minor) {
        return SoulEntities.hostMinor() >= minor
                && e instanceof VEntity v
                && v.shadow == null
                && v.queuedSpawn() == null
                && !v.awaitsSpawn()
                && detached(e) == null
                && v.present();
    }

    static boolean fieldOperations() {
        return SoulEntities.hostMinor() >= 18;
    }

    @SuppressWarnings("unchecked")
    private static void removeFrom(Map<String, Object> data, String[] path, int i) {
        String key = path[i];
        if (i == path.length - 1) {
            data.remove(key);
        } else if (data.get(key) instanceof Map<?, ?> nested) {
            var copy = new LinkedHashMap<>((Map<String, Object>) nested);
            removeFrom(copy, path, i + 1);
            data.put(key, copy);
        } else if (data.get(key) instanceof String && i == path.length - 2 && path[i + 1].equals("potion")) {
            data.remove(key);
        }
    }

    /** Vanilla's merge: compounds merge key by key, other values replace. */
    @SuppressWarnings("unchecked")
    static void mergeInto(Map<String, Object> into, Map<String, Object> values) {
        values.forEach((k, v) -> {
            if (v instanceof Map<?, ?> m && into.get(k) instanceof Map<?, ?> old) {
                Map<String, Object> copy = new LinkedHashMap<>((Map<String, Object>) old);
                mergeInto(copy, (Map<String, Object>) m);
                into.put(k, copy);
            } else {
                into.put(k, v);
            }
        });
    }

    static void merge(Entity e, String key, Object value) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put(key, value);
        merge(e, m);
    }

    /**
     * Removes a value from an entity's data. A merge cannot take a key away, so it writes an empty
     * text instead, which the server reads as no value of the kinds this is for (an UUID, a number,
     * a position, a block state or a compound) and does not save.
     */
    static void clear(Entity e, String key) {
        if (!changedHere(e, d -> d.remove(key))) {
            merge(e, key, "");
            if (e instanceof VEntity v && v.queuedSpawn() instanceof Map<String, Object> data) {
                data.remove(key);
            }
        }
    }

    static boolean bool(Entity e, String key) {
        return nbt(e).get(key) instanceof Number n && n.intValue() != 0;
    }

    static boolean bool(Entity e, String key, boolean fallback) {
        return nbt(e).get(key) instanceof Number n ? n.intValue() != 0 : fallback;
    }

    static int integer(Entity e, String key, int fallback) {
        return nbt(e).get(key) instanceof Number n ? n.intValue() : fallback;
    }

    static long longOf(Entity e, String key, long fallback) {
        return nbt(e).get(key) instanceof Number n ? n.longValue() : fallback;
    }

    static float floatOf(Entity e, String key, float fallback) {
        return nbt(e).get(key) instanceof Number n ? n.floatValue() : fallback;
    }

    static double doubleOf(Entity e, String key, double fallback) {
        return nbt(e).get(key) instanceof Number n ? n.doubleValue() : fallback;
    }

    static String string(Entity e, String key) {
        return nbt(e).get(key) instanceof String v ? v : null;
    }

    static byte b(boolean v) {
        return v ? (byte) 1 : (byte) 0;
    }

    /** An UUID as Vanilla saves it (four ints), null for none. */
    static UUID uuid(Object v) {
        if (v instanceof int[] a && a.length == 4) {
            return new UUID((long) a[0] << 32 | (a[1] & 0xffffffffL), (long) a[2] << 32 | (a[3] & 0xffffffffL));
        }
        return null;
    }

    static int[] uuidNbt(UUID id) {
        long m = id.getMostSignificantBits();
        long l = id.getLeastSignificantBits();
        return new int[] {(int) (m >> 32), (int) m, (int) (l >> 32), (int) l};
    }

    /** An entity of the server by its UUID, null when it is not loaded. */
    static Entity entity(UUID id) {
        return id == null ? null : Bukkit.getEntity(id);
    }

    /** A block position as Vanilla saves it (three ints) as a location in the entity's world, null for none. */
    static Location pos(Entity e, Object v) {
        if (v instanceof int[] a && a.length == 3) {
            return new Location(e.getWorld(), a[0], a[1], a[2]);
        }
        return null;
    }

    static int[] posNbt(Location at) {
        return new int[] {at.getBlockX(), at.getBlockY(), at.getBlockZ()};
    }

    /** A location must be in the entity's world. */
    static void sameWorld(Entity e, Location at) {
        World w = at.getWorld();
        if (w != null && !w.equals(e.getWorld())) {
            throw new IllegalArgumentException("The location must be in the entity's world");
        }
    }

    static ItemStack item(Object v) {
        if (!(v instanceof Map<?, ?> m) || m.isEmpty()) {
            return ItemStack.empty();
        }
        return VItemStack.fromSnbt(Snbt.write(m));
    }

    static Map<String, Object> itemNbt(ItemStack item) {
        return VTileState.itemNbt(item);
    }

    static Component text(Object v) {
        return v == null ? null : VItemMeta.text(v);
    }

    static Object textNbt(Component c) {
        return VTileState.textNbt(c);
    }

    /**
     * A saved block state: the block's id for its default state, else {@code id} and
     * {@code properties} ({@code Name} and {@code Properties} in older data); null for none.
     */
    static BlockData blockData(Object v) {
        if (v instanceof String id) {
            return id.isEmpty() ? null : Bukkit.createBlockData(id);
        }
        if (!(v instanceof Map<?, ?> m)
                || !((m.containsKey("id") ? m.get("id") : m.get("Name")) instanceof String name)) {
            return null;
        }
        StringBuilder b = new StringBuilder(name);
        if ((m.containsKey("properties") ? m.get("properties") : m.get("Properties")) instanceof Map<?, ?> p
                && !p.isEmpty()) {
            b.append('[');
            boolean first = true;
            for (var en : p.entrySet()) {
                b.append(first ? "" : ",").append(en.getKey()).append('=').append(en.getValue());
                first = false;
            }
            b.append(']');
        }
        return Bukkit.createBlockData(b.toString());
    }

    /** A block state as Vanilla saves it: the id alone without properties, else with all of them. */
    static Object blockDataNbt(BlockData data) {
        String s = data.getAsString();
        int open = s.indexOf('[');
        if (open < 0) {
            return s;
        }
        Map<String, Object> props = new LinkedHashMap<>();
        for (String kv : s.substring(open + 1, s.length() - 1).split(",")) {
            int eq = kv.indexOf('=');
            props.put(kv.substring(0, eq), kv.substring(eq + 1));
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", s.substring(0, open));
        out.put("properties", props);
        return out;
    }

    /** A value of a registry by its key, null when the key is unknown. */
    static <T extends Keyed> T registry(RegistryKey<T> registry, Object key) {
        if (!(key instanceof String k) || NamespacedKey.fromString(k) == null) {
            return null;
        }
        return RegistryAccess.registryAccess().getRegistry(registry).get(NamespacedKey.fromString(k));
    }

    static String key(Keyed value) {
        return value.getKey().toString();
    }

    /** An enum constant by Vanilla's lowercase name, null for an unknown one. */
    static <E extends Enum<E>> E named(Class<E> type, Object name) {
        if (!(name instanceof String n)) {
            return null;
        }
        try {
            return Enum.valueOf(type, n.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    static String name(Enum<?> value) {
        return value.name().toLowerCase(Locale.ROOT);
    }

    static <T> T notNull(T v, String what) {
        if (v == null) {
            throw new IllegalArgumentException(what + " cannot be null");
        }
        return v;
    }
}

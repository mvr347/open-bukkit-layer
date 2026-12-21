// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.JAVA_DOUBLE;
import static java.lang.foreign.ValueLayout.JAVA_FLOAT;
import static java.lang.foreign.ValueLayout.JAVA_INT;

import java.lang.foreign.MemorySegment;
import java.lang.invoke.MethodHandle;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.openbukkit.abi.*;
import org.openbukkit.jvm.Native;

/**
 * The state every layer entity starts from ({@link VEntity}): its world and UUID, how wrappers
 * are made and typed, the host's data behind it (properties, kept values, writes), its
 * location, type, passengers and metadata, and the answers of entities that are gone.
 */
public abstract class VEntityBase extends org.bukkit.craftbukkit.entity.CraftEntity {
    private static final MethodHandle NEW = Impl.constructor(VEntity.class, VWorld.class, UUID.class);

    protected VWorld world;
    protected final UUID uuid;
    // The position of the last successful getLocation (one call into the layer at a time).
    World lastWorld;
    double lastX;
    double lastY;
    double lastZ;
    float lastYaw;
    float lastPitch;
    private long lastEpoch = -1;
    /** The passengers a plugin gave this entity after it removed it, as Paper's removed vehicle takes them. */
    volatile List<Entity> removedRiders;
    volatile boolean deferredRemove;
    volatile Boolean cachedInvulnerable;

    protected VEntityBase(VWorld world, UUID uuid) {
        this.world = world;
        this.uuid = uuid;
    }

    static Entity create(VWorld world, UUID uuid) {
        Entity npc = Npcs.facade(uuid);
        if (npc != null) {
            return npc;
        }
        try {
            return (VEntity) NEW.invokeExact(world, uuid);
        } catch (Throwable t) {
            throw Native.rethrow(t);
        }
    }

    private static final java.util.Map<EntityType, MethodHandle> TYPED = new java.util.concurrent.ConcurrentHashMap<>();
    /** Its type when known without asking the server (an entity that is not in its world yet). */
    EntityType knownType;

    /**
     * An entity whose type is known: an instance of the type's API interface (a zombie is a
     * {@code Zombie}), so plugins' {@code instanceof} checks work; what the layer does not
     * implement of that interface throws.
     */
    static Entity create(VWorld world, UUID uuid, EntityType type) {
        Entity npc = Npcs.facade(uuid);
        if (npc != null) {
            return npc;
        }
        if (type == null
                || type == EntityType.UNKNOWN
                || type == EntityType.PLAYER
                || type.getEntityClass() == null
                || !type.getEntityClass().isInterface()) {
            return create(world, uuid);
        }
        MethodHandle h = typed(type);
        try {
            VEntity e = (VEntity) h.invokeExact(world, uuid);
            e.knownType = type;
            return e;
        } catch (Throwable t) {
            throw Native.rethrow(t);
        }
    }

    /** The constructor of the class of a type's entities, generated once. */
    static MethodHandle typed(EntityType type) {
        return TYPED.computeIfAbsent(type, t -> {
            try {
                // NMS mode: in CraftBukkit's class hierarchy (plugins cast to CraftLivingEntity, CraftMob, ...).
                Class<? extends VEntity> base = craftBase(t);
                Class<? extends VEntity> c = Impl.of(base, VEntityKinds.interfaces(t));
                return java.lang.invoke.MethodHandles.privateLookupIn(c, java.lang.invoke.MethodHandles.lookup())
                        .findConstructor(
                                c, java.lang.invoke.MethodType.methodType(void.class, VWorld.class, UUID.class))
                        .asType(java.lang.invoke.MethodType.methodType(VEntity.class, VWorld.class, UUID.class));
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException(e);
            }
        });
    }

    private static final java.util.Map<java.util.List<Object>, MethodHandle> ALSO_AS =
            new java.util.concurrent.ConcurrentHashMap<>();

    /**
     * The entity as an instance of the API interface {@code extra} too (another object of the same
     * entity, equal to it), for plugins built against an older API in which its type was one (a
     * magma cube was a {@code Slime}).
     */
    static Entity alsoAs(VEntity e, Class<?> extra) {
        EntityType type = e.knownType != null ? e.knownType : e.getType();
        MethodHandle h = ALSO_AS.computeIfAbsent(java.util.List.of(type, extra), k -> {
            try {
                Class<? extends VEntity> base = craftBase(type);
                java.util.List<Class<?>> interfaces =
                        new java.util.ArrayList<>(java.util.List.of(VEntityKinds.interfaces(type)));
                interfaces.add(extra);
                Class<? extends VEntity> c = Impl.of(base, interfaces.toArray(Class<?>[]::new));
                return java.lang.invoke.MethodHandles.privateLookupIn(c, java.lang.invoke.MethodHandles.lookup())
                        .findConstructor(
                                c, java.lang.invoke.MethodType.methodType(void.class, VWorld.class, UUID.class))
                        .asType(java.lang.invoke.MethodType.methodType(VEntity.class, VWorld.class, UUID.class));
            } catch (ReflectiveOperationException x) {
                throw new IllegalStateException(x);
            }
        });
        try {
            VEntity view = (VEntity) h.invokeExact(e.world, e.uuid);
            view.knownType = type;
            return view;
        } catch (Throwable t) {
            throw Native.rethrow(t);
        }
    }

    /** The class a type's entity classes extend: in NMS mode its CraftBukkit parent ({@link CraftEntities}). */
    private static Class<? extends VEntity> craftBase(EntityType type) {
        return NmsMode.running() ? CraftEntities.base(type.getEntityClass()) : VEntity.class;
    }

    /**
     * NMS mode: generates the classes of the entity types whose CraftBukkit name has nested
     * classes plugins use ({@code CraftCow.CraftVariant}), so that the name resolves before the
     * first such entity exists.
     */
    static void prepareCraftClasses() {
        for (EntityType t : java.util.List.of(
                EntityType.CAT,
                EntityType.CHICKEN,
                EntityType.COW,
                EntityType.FROG,
                EntityType.PIG,
                EntityType.WOLF,
                EntityType.VILLAGER)) {
            typed(t);
        }
    }

    long pendingEpoch = -1;

    /** An entity about to be added at a place: reads before it exists answer from here. */
    static Entity pending(VWorld world, UUID uuid, EntityType type, Location at) {
        VEntity e = (VEntity) create(world, uuid, type);
        e.knownType = type;
        e.pendingEpoch = Native.epoch;
        e.lastWorld = at.getWorld();
        e.lastX = at.getX();
        e.lastY = at.getY();
        e.lastZ = at.getZ();
        e.lastYaw = at.getYaw();
        e.lastPitch = at.getPitch();
        return e;
    }

    /** Remembers where the entity is (from an event): reads the server cannot answer use it. */
    public void cacheLocation(Location at) {
        if (at == null || at.getWorld() == null) {
            return;
        }
        lastEpoch = -1;
        lastWorld = at.getWorld();
        lastX = at.getX();
        lastY = at.getY();
        lastZ = at.getZ();
        lastYaw = at.getYaw();
        lastPitch = at.getPitch();
    }

    private static final java.util.Map<Integer, EntityType> BY_KIND = new java.util.concurrent.ConcurrentHashMap<>();

    /** The API type of an entity type's key id ({@code EntityInfo.kind}). */
    static EntityType typeOfKind(int kind) {
        return BY_KIND.computeIfAbsent(kind, k -> {
            String name = Api.keyName(k);
            return name == null ? EntityType.UNKNOWN : typeOf(name);
        });
    }

    /** The API type of an entity type key such as {@code minecraft:zombie}. */
    static EntityType typeOf(String key) {
        if (key.startsWith("minecraft:")) {
            // the server's own keys, as events carry them: valid by construction
            EntityType t = BY_NAME.get(key);
            if (t != null) {
                return t;
            }
        }
        NamespacedKey k = NamespacedKey.fromString(key);
        if (k == null) {
            return EntityType.UNKNOWN;
        }
        return BY_NAME.getOrDefault(k.getKey(), EntityType.UNKNOWN);
    }

    /** The API types by their lower case name (without {@code UNKNOWN}). */
    private static final java.util.Map<String, EntityType> BY_NAME = byName();

    private static java.util.Map<String, EntityType> byName() {
        java.util.Map<String, EntityType> m = new java.util.HashMap<>();
        for (EntityType t : EntityType.values()) {
            if (t != EntityType.UNKNOWN) {
                String name = t.name().toLowerCase(java.util.Locale.ROOT);
                m.putIfAbsent(name, t);
                m.putIfAbsent("minecraft:" + name, t);
            }
        }
        return java.util.Map.copyOf(m);
    }

    protected int worldId() {
        return world.id;
    }

    @Override
    public UUID getUniqueId() {
        return uuid;
    }

    @Override
    public int getEntityId() {
        if (networkId == 0) {
            // The id stays the entity's for its life.
            double id = prop(SoulEntities.prop.NETWORK_ID, 0);
            if (id > 0) {
                networkId = (int) id;
            } else {
                return uuid.hashCode();
            }
        }
        return networkId;
    }

    /** The network id once read; 0 before. */
    private volatile int networkId;

    // ----- Metadata (Metadatable): kept per entity UUID for the server's lifetime, as Bukkit's
    // entity metadata store does.

    private static final java.util.Map<UUID, java.util.Map<String, List<org.bukkit.metadata.MetadataValue>>> METADATA =
            new java.util.concurrent.ConcurrentHashMap<>();

    @Override
    public void setMetadata(String key, org.bukkit.metadata.MetadataValue value) {
        if (value == null) {
            throw new IllegalArgumentException("Value cannot be null");
        }
        key = String.valueOf(key);
        var owner = value.getOwningPlugin();
        if (owner == null) {
            throw new IllegalArgumentException("Plugin cannot be null");
        }
        var values = METADATA.computeIfAbsent(uuid, u -> new java.util.concurrent.ConcurrentHashMap<>())
                .computeIfAbsent(key, k -> new java.util.concurrent.CopyOnWriteArrayList<>());
        values.removeIf(v -> v.getOwningPlugin() == owner);
        values.add(value);
    }

    @Override
    public List<org.bukkit.metadata.MetadataValue> getMetadata(String key) {
        var map = METADATA.get(uuid);
        var values = map == null ? null : map.get(String.valueOf(key));
        return values == null ? List.of() : List.copyOf(values);
    }

    @Override
    public boolean hasMetadata(String key) {
        var map = METADATA.get(uuid);
        var values = map == null ? null : map.get(String.valueOf(key));
        return values != null && !values.isEmpty();
    }

    @Override
    public void removeMetadata(String key, org.bukkit.plugin.Plugin owner) {
        if (owner == null) {
            throw new IllegalArgumentException("Plugin cannot be null");
        }
        var map = METADATA.get(uuid);
        var values = map == null ? null : map.get(String.valueOf(key));
        if (values != null) {
            values.removeIf(v -> v.getOwningPlugin() == owner);
        }
    }

    @Override
    public org.bukkit.Server getServer() {
        return Layer.server;
    }

    @Override
    public World getWorld() {
        return world;
    }

    @Override
    public Location getLocation() {
        return getLocation(new Location(world, 0, 0, 0));
    }

    @Override
    public Location getLocation(Location into) {
        if (into == null) {
            return null;
        }
        checkSession();
        if (this instanceof VPlayer player) {
            Location at = Commands.origin(player);
            if (at == null && Ctx.mine()) at = player.movedFrom;
            if (at != null) {
                into.setWorld(at.getWorld());
                into.set(at.getX(), at.getY(), at.getZ());
                into.setYaw(at.getYaw());
                into.setPitch(at.getPitch());
                return into;
            }
        }
        boolean mine = Ctx.mine();
        if (lastWorld != null
                && (mine && (lastEpoch == Native.epoch || awaitsSpawn())
                        || VWorldGaps.Unspawned.isUnspawned(this)
                        || this instanceof VEntity v && v.removedData != null)) {
            // Nothing could have moved it since the last read (same read epoch).
            into.setWorld(lastWorld);
            into.set(lastX, lastY, lastZ);
            into.setYaw(lastYaw);
            into.setPitch(lastPitch);
            return into;
        }
        if (Ctx.asyncTask()) return onOwner(() -> getLocation(into));
        var s = Native.scratch();
        MemorySegment out = s.alloc(SoulCore.Location.SIZE);
        int status = SoulEntities.location(Ctx.current(), s.uuid(uuid), out);
        Ctx.check(status, "Entity.getLocation");
        VWorld w = Layer.server.world(EntityApi.worldIndex(out, SoulCore.Location.world));
        if (w == null) throw new IllegalStateException("Entity world is unavailable");
        into.setWorld(w);
        into.set(
                out.get(JAVA_DOUBLE, SoulCore.Location.pos + SoulCore.Vec3.x),
                out.get(JAVA_DOUBLE, SoulCore.Location.pos + SoulCore.Vec3.y),
                out.get(JAVA_DOUBLE, SoulCore.Location.pos + SoulCore.Vec3.z));
        into.setYaw(out.get(JAVA_FLOAT, SoulCore.Location.yaw));
        into.setPitch(out.get(JAVA_FLOAT, SoulCore.Location.pitch));
        if (mine) {
            remember(into.getWorld(), into.getX(), into.getY(), into.getZ(), into.getYaw(), into.getPitch());
        }
        return into;
    }

    /**
     * Keeps a position the server reported during the current read epoch: {@link #getLocation}
     * and {@link #isValid} answer from it until the epoch moves on (the next host call that may
     * change a world, or the end of the callback). Only the thread of the layer's callback calls
     * this: threads outside its lock must not write the cache it relies on.
     */
    final void remember(World w, double x, double y, double z, float yaw, float pitch) {
        if (w instanceof VWorld current) world = current;
        lastWorld = w;
        lastX = x;
        lastY = y;
        lastZ = z;
        lastYaw = yaw;
        lastPitch = pitch;
        lastEpoch = Native.epoch;
    }

    @Override
    public EntityType getType() {
        if (knownType != null) {
            return knownType;
        }
        if (Ctx.asyncTask()) {
            return onOwner(this::getType);
        }
        var s = Native.scratch();
        MemorySegment out = s.alloc(4);
        Ctx.check(SoulEntities.kind(Ctx.current(), s.uuid(uuid), out), "Entity.getType");
        String name = Api.keyName(out.get(JAVA_INT, 0));
        NamespacedKey key = name == null ? null : NamespacedKey.fromString(name);
        for (EntityType t : EntityType.values()) {
            if (t != EntityType.UNKNOWN
                    && key != null
                    && key.getKey().equals(t.name().toLowerCase(java.util.Locale.ROOT))) {
                return t;
            }
        }
        return EntityType.UNKNOWN;
    }

    @Override
    public List<Entity> getPassengers() {
        checkSession();
        if (Ctx.asyncTask()) return onOwner(this::getPassengers);
        if (VWorldGaps.Unspawned.isUnspawned(this)) return List.of();
        List<Entity> riders = removedRiders;
        if (riders != null) {
            return new ArrayList<>(riders);
        }
        var s = Native.scratch();
        int[] status = new int[1];
        List<UUID> ids = EntityApi.uuids(sink -> SoulEntities.passengers(Ctx.current(), s.uuid(uuid), sink), status);
        Ctx.check(status[0], "Entity.getPassengers");
        List<Entity> result = new ArrayList<>(ids.size());
        for (UUID id : ids) {
            VPlayer player = Layer.server.players.get(id);
            result.add(player != null ? player : create(world, id));
        }
        return result;
    }

    /** The online players Soulshale shows this entity to (Paper's tracker). */
    @Override
    public java.util.Set<org.bukkit.entity.Player> getTrackedBy() {
        checkSession();
        if (VWorldGaps.Unspawned.isUnspawned(this) || removedRiders != null) return java.util.Set.of();
        if (Ctx.asyncTask()) return onOwner(this::getTrackedBy);
        var s = Native.scratch();
        int[] status = new int[1];
        List<UUID> ids = EntityApi.uuids(sink -> SoulEntities.viewers(Ctx.current(), s.uuid(uuid), sink), status);
        Ctx.check(status[0], "Entity.getTrackedBy");
        java.util.Set<org.bukkit.entity.Player> result = new java.util.HashSet<>();
        for (UUID id : ids) {
            VPlayer player = Layer.server.players.get(id);
            if (player == null) throw new IllegalStateException("Tracked player is unavailable");
            if (player != this) {
                result.add(player);
            }
        }
        return result;
    }

    @Override
    public boolean isEmpty() {
        return getPassengers().isEmpty();
    }

    @Override
    public boolean isValid() {
        if (deferredRemove
                || awaitsSpawn()
                || VWorldGaps.Unspawned.isUnspawned(this)
                || this instanceof VEntity v && v.removedData != null) {
            return false;
        }
        if (Ctx.asyncTask()) {
            return onOwner(this::isValid);
        }
        // Paper: false once the entity left its world (removed, died, exploded, unloaded).
        boolean mine = Ctx.mine();
        if (mine && lastEpoch == Native.epoch && lastWorld != null) {
            // The server reported it in its world in this read epoch: nothing removed it since.
            return true;
        }
        var s = Native.scratch();
        MemorySegment out = s.alloc(SoulCore.Location.SIZE);
        int status = SoulEntities.location(Ctx.current(), s.uuid(uuid), out);
        if (status == SoulCore.status.OK && mine) {
            VWorld w = Layer.server.world(EntityApi.worldIndex(out, SoulCore.Location.world));
            if (w == null) throw new IllegalStateException("Entity world is unavailable");
            remember(
                    w,
                    out.get(JAVA_DOUBLE, SoulCore.Location.pos + SoulCore.Vec3.x),
                    out.get(JAVA_DOUBLE, SoulCore.Location.pos + SoulCore.Vec3.y),
                    out.get(JAVA_DOUBLE, SoulCore.Location.pos + SoulCore.Vec3.z),
                    out.get(JAVA_FLOAT, SoulCore.Location.yaw),
                    out.get(JAVA_FLOAT, SoulCore.Location.pitch));
        }
        if (status == SoulCore.status.NOT_FOUND) return false;
        if (status == SoulCore.status.WRONG_OWNER && Ctx.mine()) {
            return !(this instanceof VPlayer p) || p.isOnline();
        }
        Ctx.check(status, "Entity.isValid");
        return true;
    }

    boolean awaitsSpawn() {
        return pendingEpoch >= 0 && pendingEpoch == Native.epoch;
    }

    // ----- What the API interfaces of entity kinds ask often (Tameable, Projectile, Ageable,
    // Damageable). Plain public methods: a generated entity class whose interface declares them
    // uses these instead of throwing.

    java.util.Map<String, Object> data() {
        return VEntityKinds.nbt(this);
    }

    static UUID uuidOf(Object o) {
        if (o instanceof int[] a && a.length == 4) {
            return new UUID((long) a[0] << 32 | (a[1] & 0xffffffffL), (long) a[2] << 32 | (a[3] & 0xffffffffL));
        }
        return null;
    }

    static volatile boolean propEpochCache;
    private long propCacheEpoch = -1L;
    private int[] propCacheKeys;
    private double[] propCacheVals;

    static void setPropEpochCache(boolean enabled) {
        propEpochCache = enabled;
    }

    protected double prop(int prop, double fallback) {
        if (this instanceof VEntity v && v.removedData != null) return kept(prop, fallback);
        var state = VWorldGaps.Unspawned.state(this);
        if (state != null) return state.property(prop, fallback);
        if (this instanceof VPlayer && prop == SoulEntities.prop.INVULNERABLE && Ctx.asyncTask()) {
            Boolean cached = cachedInvulnerable;
            if (cached != null) return cached ? 1.0 : 0.0;
        }
        if (Ctx.asyncTask()) return onOwner(() -> prop(prop, fallback));
        checkSession();
        boolean useEpochCache = propEpochCache && Ctx.mine();
        int slot = prop & 15;
        long curEpoch = 0L;
        if (useEpochCache) {
            curEpoch = Native.epoch;
            if (propCacheEpoch == curEpoch && propCacheKeys != null && propCacheKeys[slot] == prop) {
                return propCacheVals[slot];
            }
        }
        Native.scratch();
        int[] status = new int[1];
        double value = Api.prop(uuid, prop, status);
        if (status[0] == SoulCore.status.INVALID_ARGUMENT && localPlayerProperty(prop)) return kept(prop, fallback);
        Ctx.check(status[0], "Entity property " + prop);
        if (useEpochCache && curEpoch == Native.epoch) {
            if (propCacheKeys == null) {
                propCacheKeys = new int[16];
                propCacheVals = new double[16];
                java.util.Arrays.fill(propCacheKeys, -1);
            } else if (propCacheEpoch != curEpoch) {
                java.util.Arrays.fill(propCacheKeys, -1);
            }
            propCacheEpoch = curEpoch;
            propCacheKeys[slot] = prop;
            propCacheVals[slot] = value;
        }
        if (this instanceof VPlayer && prop == SoulEntities.prop.INVULNERABLE) {
            cachedInvulnerable = value != 0;
        }
        return value;
    }

    private boolean localPlayerProperty(int prop) {
        return this instanceof VPlayer
                && (prop == VEntityTraits.JUMPING
                        || prop == VEntityTraits.NO_ACTION_TICKS
                        || prop == SoulEntities.prop.BODY_YAW
                        || prop == SoulEntities.prop.AIR
                        || prop == SoulEntities.prop.FIRE_TICKS);
    }

    /** The kept value of a property ({@link #keep}), null when none. */
    final Double keptValue(int prop) {
        java.util.Map<Integer, Double> k = kept;
        return k == null ? null : k.get(prop);
    }

    /** The server took a value of the property again: the kept one goes. */
    final void unkeep(int prop) {
        java.util.Map<Integer, Double> k = kept;
        if (k != null) {
            k.remove(prop);
        }
    }

    /**
     * Values of properties a plugin set that the server keeps no state for on this entity
     * (Paper keeps every Entity and LivingEntity field on every entity, a player's AI flag or
     * silence, an item's freeze ticks): read back instead of the server's, without effect, until
     * the server takes a value again. Null until one.
     */
    private volatile java.util.Map<Integer, Double> kept;

    /** A kept value that is no server property: the invulnerable ticks of an entity that is not living. */
    static final int KEPT_INVULNERABLE_TIME = -1;

    /** A kept value that is no server property: the default gravity of an entity that was removed. */
    static final int KEPT_DEFAULT_GRAVITY = -2;

    /** A kept value that is no server property: whether a living entity that is no mob picks up items (Paper's own field: players do, others not). */
    static final int KEPT_PICKUP = -3;

    /** A kept value that is no server property: Paper's persistent invisibility ({@code Entity.setInvisible}), which an armor stand's {@code setVisible(true)} does not lift. */
    static final int KEPT_PERSISTENT_INVISIBLE = -5;
    /** A kept mark of an entity a plugin converted (a villager it zombified): no snapshot is made of it any more. */
    static final int KEPT_CONVERTED = -6;

    public final void keep(int prop, double value) {
        java.util.Map<Integer, Double> k = kept;
        if (k == null) {
            synchronized (this) {
                k = kept;
                if (k == null) {
                    kept = k = new java.util.concurrent.ConcurrentHashMap<>();
                }
            }
        }
        k.put(prop, value);
    }

    /** The kept value of a property the server has none of here, else {@code fallback}. */
    public final double kept(int prop, double fallback) {
        java.util.Map<Integer, Double> k = kept;
        Double v = k == null ? null : k.get(prop);
        return v != null ? v : fallback;
    }

    @Override
    public boolean isInWater() {
        org.bukkit.block.Block b = getLocation().getBlock();
        org.bukkit.Material type = b.getType();
        return type == org.bukkit.Material.WATER
                || type == org.bukkit.Material.BUBBLE_COLUMN
                || b.getBlockData().getAsString().contains("waterlogged=true");
    }

    @Override
    public float getFallDistance() {
        return (float) prop(SoulEntities.prop.FALL_DISTANCE, 0);
    }

    @Override
    public void setFallDistance(float distance) {
        setProp(SoulEntities.prop.FALL_DISTANCE, Math.max(0, distance), "Entity.setFallDistance");
    }

    /**
     * A call of an implemented API method failed with {@code e} (generated guard, {@link Impl}):
     * returns when the entity is gone, so the guard answers as Paper's detached entity does
     * ({@link #goneValue}), else throws {@code e} on.
     */
    public static void gone(Object self, IllegalStateException e) {
        if (!(self instanceof VEntity v)
                || e.getClass() == IllegalStateException.class && ANSWERS.contains(e.getMessage())
                || v.removedData == null) {
            throw e;
        }
    }

    /** The messages of {@link IllegalStateException}s that are the API's answer itself, for a gone entity too (as Paper's). */
    private static final java.util.Set<String> ANSWERS = java.util.Set.of(
            "Player session is no longer active",
            "Entity not leashed",
            "Cannot wakeup if not sleeping",
            "Entity not converting",
            "The entity is not converting");

    /** An {@link IllegalStateException} the API answers ({@link #ANSWERS}): a gone entity's guard throws it on. */
    static IllegalStateException answer(String message) {
        assert ANSWERS.contains(message) : message;
        return new IllegalStateException(message);
    }

    /** What plugins set while the entity was gone (property -> value), as Paper's detached entity keeps it; null when nothing. */
    volatile java.util.Map<String, Object> detached;

    /** A guarded setter ({@link Impl}) found the entity gone: keeps {@code value} for the getters of {@code key}. */
    public static void detach(Object self, String key, Object value) {
        if (self instanceof VEntity v && !derived(v, key)) {
            var map = v.detached;
            if (map == null) {
                synchronized (v) {
                    map = v.detached;
                    if (map == null) {
                        v.detached = map = java.util.Collections.synchronizedMap(new java.util.HashMap<>());
                    }
                }
            }
            map.put(key, value);
        }
    }

    /**
     * Properties Paper's detached entity does not keep as set: absorption is capped by the max
     * absorption attribute, the active item time and the saddle need an item, a zombie's age only
     * says whether it is a baby, an armor stand's body yaw is its yaw.
     */
    private static boolean derived(VEntity v, String key) {
        return switch (key) {
            case "AbsorptionAmount", "ActiveItemRemainingTime", "Saddle" -> true;
            case "Age" -> v instanceof org.bukkit.entity.Zombie;
            // an armor stand's body follows its yaw (setBodyYaw turns its head)
            case "BodyYaw" -> v instanceof org.bukkit.entity.ArmorStand;
            default -> false;
        };
    }

    /**
     * Whether a guarded getter of {@code key} answers what a plugin set while the entity was gone
     * ({@link #detached}); an entity that exists again forgets those values.
     */
    public static boolean detachedHas(Object self, String key, Class<?> type, boolean primitive) {
        if (!(self instanceof VEntity v) || v.detached == null) {
            return false;
        }
        var map = v.detached;
        if (!map.containsKey(key)) {
            return false;
        }
        if (!v.goneNow()) {
            v.detached = null;
            return false;
        }
        Object value = map.get(key);
        return value == null ? !primitive : type.isInstance(value);
    }

    public static Object detached(Object self, String key) {
        var map = ((VEntity) self).detached;
        return map == null ? null : map.get(key);
    }

    /** Whether the server has no such entity (any more); false where this thread cannot ask. */
    boolean goneNow() {
        if (VWorldGaps.Unspawned.isUnspawned(this)) {
            return true;
        }
        var s = Native.scratch();
        return SoulEntities.location(Ctx.current(), s.uuid(uuid), s.alloc(SoulCore.Location.SIZE))
                == SoulCore.status.NOT_FOUND;
    }

    /**
     * What a gone entity's guarded getter ({@link Impl}) answers for a reference type: an empty
     * collection, array or optional, else null. A getter the API promises never answers null
     * ({@code notNull}, the guard's exception) gets a value of the entity (where it was last seen,
     * its world, its UUID) or an empty one, as Paper's detached entity answers there; for a type
     * without such a value the exception is thrown on rather than answering null.
     */
    public static Object goneValue(Object self, Class<?> type, IllegalStateException notNull) {
        Object empty = emptyValue(type);
        if (empty != null || notNull == null) {
            return empty;
        }
        Object value = self instanceof VEntityBase e ? e.goneNonNull(type) : null;
        if (value == null) {
            throw notNull;
        }
        return value;
    }

    /** A non-null value of {@code type} for a gone entity, null when there is none ({@link #goneValue}). */
    private Object goneNonNull(Class<?> type) {
        if (type == Location.class) {
            // Where the layer last saw it, else its world's origin: the server keeps no position of an entity it
            // removed.
            return lastWorld != null
                    ? new Location(lastWorld, lastX, lastY, lastZ, lastYaw, lastPitch)
                    : new Location(world, 0, 0, 0);
        }
        if (type == org.bukkit.World.class) {
            return lastWorld != null ? lastWorld : world;
        }
        if (type == UUID.class) {
            return uuid;
        }
        if (type == org.bukkit.util.Vector.class) {
            return new org.bukkit.util.Vector();
        }
        if (type == org.bukkit.util.BoundingBox.class) {
            Location at = (Location) goneNonNull(Location.class);
            return new org.bukkit.util.BoundingBox(at.getX(), at.getY(), at.getZ(), at.getX(), at.getY(), at.getZ());
        }
        if (type == String.class) {
            return "";
        }
        if (type == org.bukkit.inventory.ItemStack.class) {
            return org.bukkit.inventory.ItemStack.empty();
        }
        if (type == org.bukkit.util.EulerAngle.class) {
            return org.bukkit.util.EulerAngle.ZERO;
        }
        if (type == io.papermc.paper.math.Rotations.class) {
            return io.papermc.paper.math.Rotations.ZERO;
        }
        if (type == net.kyori.adventure.text.Component.class) {
            return net.kyori.adventure.text.Component.empty();
        }
        if (type.isEnum()) {
            Object[] values = type.getEnumConstants();
            return values.length == 0 ? null : values[0];
        }
        return null;
    }

    /** An empty collection, array or optional of {@code type}, else null. */
    private static Object emptyValue(Class<?> type) {
        if (type == java.util.List.class || type == java.util.Collection.class || type == Iterable.class) {
            return java.util.List.of();
        }
        if (type == java.util.Set.class) {
            return java.util.Set.of();
        }
        if (type == java.util.Map.class) {
            return java.util.Map.of();
        }
        if (type == java.util.Optional.class) {
            return java.util.Optional.empty();
        }
        if (type == java.util.concurrent.CompletableFuture.class) {
            return java.util.concurrent.CompletableFuture.completedFuture(null);
        }
        if (type.isArray()) {
            return java.lang.reflect.Array.newInstance(type.getComponentType(), 0);
        }
        return null;
    }

    // ----- Properties the server reports per entity (SoulEntities.prop)

    static void checkLiveHandle(Entity entity) {
        if (entity instanceof VEntity v) {
            v.checkSession();
            if (v.draft != null || v.removedData != null) {
                throw new IllegalStateException("Entity is detached");
            }
        }
    }

    final void requirePresent() {
        checkSession();
        var s = Native.scratch();
        Ctx.check(
                SoulEntities.location(Ctx.current(), s.uuid(uuid), s.alloc(SoulCore.Location.SIZE)), "Entity presence");
    }

    final void checkSession() {
        if (this instanceof VPlayer p && Layer.server.players.get(uuid) != p) {
            throw new IllegalStateException("Player session is no longer current");
        }
    }

    protected final <T> T onOwner(java.util.function.Supplier<T> body) {
        return Layer.server.scheduler.onWorldAndWait(worldId(), () -> {
            checkSession();
            return body.get();
        });
    }

    protected final void write(java.util.function.IntSupplier call, String what) {
        if (VWorldGaps.Unspawned.isUnspawned(this) || this instanceof VEntity v && v.removedData != null) {
            throw new UnsupportedOperationException(what + " requires a live entity");
        }
        checkSession();
        int status = Ctx.asyncTask() ? onOwner(call::getAsInt) : call.getAsInt();
        if (status == SoulCore.status.WRONG_OWNER && Events.depth > 0 && getWorld() instanceof VWorld w) {
            Layer.server.scheduler.onWorld(w.id, () -> {
                if (isValid()) {
                    call.getAsInt();
                }
            });
            return;
        }
        Ctx.check(status, what);
    }

    protected void setProp(int prop, double value, String what) {
        if (this instanceof VEntity v && v.removedData != null) {
            keep(prop, value);
            return;
        }
        var state = VWorldGaps.Unspawned.state(this);
        if (state != null) {
            state.setProperty(prop, value);
            return;
        }
        if (Ctx.asyncTask()) {
            onOwner(() -> {
                setProp(prop, value, what);
                return null;
            });
            return;
        }
        checkSession();
        Native.scratch();
        int status = Api.setProp(uuid, prop, value);
        if (status == SoulCore.status.INVALID_ARGUMENT && localPlayerProperty(prop)) {
            keep(prop, value);
            return;
        }
        if (status == SoulCore.status.UNSUPPORTED && prop == SoulEntities.prop.INVULNERABLE) {
            keep(prop, value);
            if (this instanceof VPlayer) {
                cachedInvulnerable = value != 0;
            }
            return;
        }
        if (status == SoulCore.status.WRONG_OWNER && Events.depth > 0 && getWorld() instanceof VWorld w) {
            Layer.server.scheduler.onWorld(w.id, () -> {
                if (isValid()) {
                    setProp(prop, value, what);
                }
            });
            if (this instanceof VPlayer && prop == SoulEntities.prop.INVULNERABLE) {
                cachedInvulnerable = value != 0;
            }
            return;
        }
        Ctx.check(status, what);
        unkeep(prop);
        if (this instanceof VPlayer && prop == SoulEntities.prop.INVULNERABLE) {
            cachedInvulnerable = value != 0;
        }
    }
}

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
    /** Changes only while the entity is outside the world ({@link Facades#renamed}). */
    protected UUID uuid;
    // The position of the last successful getLocation (one call into the layer at a time).
    World lastWorld;
    double lastX;
    double lastY;
    double lastZ;
    float lastYaw;
    float lastPitch;
    long lastEpoch = -1;
    /** The passengers a plugin gave this entity after it removed it, as Paper's removed vehicle takes them. */
    volatile List<Entity> removedRiders;

    /** What it rides while it is stored with its chunk ({@link UnloadedEntities#vehicle}), shared like the riders; else null. */
    volatile Entity[] removedVehicle;

    /** Its riders that left the world before it, with the same chunk. */
    List<Entity> leftFirst;
    /** The goals a removed mob left with ({@link VMobGoals}); null for none. */
    volatile VMobGoals.Draft removedGoals;

    protected VEntityBase(VWorld world, UUID uuid) {
        this.world = world;
        this.uuid = uuid;
    }

    static Entity create(VWorld world, UUID uuid) {
        Entity npc = Npcs.facade(uuid);
        if (npc != null) {
            return npc;
        }
        VEntity cached = Facades.cached(world, uuid, null);
        if (cached == null) cached = UnloadedEntities.backAgain(world, uuid);
        if (cached != null) {
            return cached;
        }
        try {
            return Facades.put((VEntity) NEW.invokeExact(world, uuid));
        } catch (Throwable t) {
            throw Native.rethrow(t);
        }
    }

    /** Another facade of the entity of {@code e}, of the same class, which no lookup answers. */
    static VEntity another(VEntity e) {
        try {
            VEntity other = (VEntity) (e.knownType == null ? NEW : typed(e.knownType)).invokeExact(e.world, e.uuid);
            other.knownType = e.knownType;
            return other;
        } catch (Throwable t) {
            throw Native.rethrow(t);
        }
    }

    private static final java.util.Map<EntityType, MethodHandle> TYPED = new java.util.concurrent.ConcurrentHashMap<>();
    /** Whether its removal is watched, or never is ({@link Facades#watch}). */
    volatile boolean watched;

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
        VEntity cached = Facades.cached(world, uuid, type);
        if (cached == null) cached = UnloadedEntities.backAgain(world, uuid);
        if (cached != null) {
            return cached;
        }
        MethodHandle h = typed(type);
        try {
            VEntity e = (VEntity) h.invokeExact(world, uuid);
            e.knownType = type;
            return Facades.put(e);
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

    /**
     * The entities of running events about something the server adds only after them. The server
     * already has them in its world, on Paper no world finds them yet: queries leave them out.
     * One a listener removed stays here, by the last tick in which the server may still remove it.
     */
    private static final java.util.concurrent.ConcurrentHashMap<UUID, Integer> ANNOUNCED =
            new java.util.concurrent.ConcurrentHashMap<>();

    /** Whether no world finds the entity {@code id}, although the server has it already or still. */
    static boolean hidden(UUID id) {
        if (ANNOUNCED.isEmpty()) return false;
        Integer until = ANNOUNCED.get(id);
        if (until == null) return false;
        if (until >= Layer.server.getCurrentTick()) return true;
        ANNOUNCED.remove(id, until);
        return false;
    }

    /** Notes that the event about this entity starts or ended ({@link #hidden}). */
    final void announced(boolean runs) {
        if (runs) {
            // (the spawn event of one a listener of its place event removed changes nothing)
            if (!hidden(uuid)) ANNOUNCED.put(uuid, Integer.MAX_VALUE);
        } else if (this instanceof VEntity v && v.removedData != null) {
            int now = Layer.server.getCurrentTick();
            ANNOUNCED.values().removeIf(until -> until < now);
            ANNOUNCED.put(uuid, now + 1);
        } else {
            ANNOUNCED.remove(uuid, Integer.MAX_VALUE);
        }
    }

    static void forgetAnnounced() {
        ANNOUNCED.clear();
    }

    long pendingEpoch = -1;
    /**
     * Whether the server made the entity but adds it only after the event that runs (a drop): its
     * values are the server's, but as on Paper it is not valid yet.
     */
    boolean unadded;

    final void unadded(boolean waits) {
        unadded = waits;
        announced(waits);
    }

    /** Whether the event that announced the pending entity still runs (see {@link #announcedBy}). */
    private boolean inAnnouncingEvent;
    /** Whether the server adds the pending entity as a fresh one (see {@link #announcedBy}). */
    private boolean fresh;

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
        return Facades.watch(e);
    }

    /**
     * The data and place of the entity's spawn by a plugin, in callback {@link #spawnCallback}. An
     * event that lends the world read-only (a mob placed in a BlockPlaceEvent) has the server
     * queue the spawn for the world's next apply point: until then reads find no entity, and the
     * callback that spawned it reads it from here, as Paper's entity is in the world at once.
     */
    private volatile java.util.Map<String, Object> spawnData;

    private long spawnCallback = -1;

    /** Notes the spawn of the entity at {@code at} with {@code data} by a plugin's call. */
    final void spawned(Location at, java.util.Map<String, Object> data) {
        cacheLocation(at);
        spawnData = data == null ? null : new java.util.HashMap<>(data);
        spawnCallback = Ctx.outermost;
    }

    /**
     * The data of the entity's spawn while a read that found no entity may be one its server
     * queued: in the callback that spawned it. Null otherwise, also once it was removed there.
     */
    final java.util.Map<String, Object> queuedSpawn() {
        if (spawnData == null || !Ctx.mine() || this instanceof VEntity v && v.removedData != null) return null;
        if (spawnCallback == Ctx.outermost) return spawnData;
        spawnData = null;
        return null;
    }

    /** Where the layer last saw the entity, null when never. */
    Location lastSeen() {
        World w = lastWorld;
        return w == null ? null : new Location(w, lastX, lastY, lastZ, lastYaw, lastPitch);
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
        if (packetOnly()) return (int) prop(SoulEntities.PROP_NETWORK_ID, 0); // the world gives it another
        if (networkId == 0) {
            // The id stays the entity's for its life.
            double id = prop(SoulEntities.PROP_NETWORK_ID, 0);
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

    /** The network id an event of the server names the entity with (its tracking), also once it is gone. */
    final void networkIdIs(int id) {
        if (id > 0 && networkId == 0) {
            networkId = id;
        }
    }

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
        if (this instanceof VPlayerProps p
                && p.ended()
                && lastWorld != null
                && !(this instanceof VPlayer v && FakeSpawn.of(v) != null)) {
            // where the player was when its session ended, as Paper's player object keeps it
            into.setWorld(lastWorld);
            into.set(lastX, lastY, lastZ);
            into.setYaw(lastYaw);
            into.setPitch(lastPitch);
            return into;
        }
        if (this instanceof VPlayer p && FakeSpawn.of(p) instanceof FakeSpawn s) {
            return copy(s.location(), into);
        }
        if (packetOnly()) {
            into.setWorld(world);
            PacketEntities.location((VEntity) this, into);
            return into;
        }
        if (this instanceof VPlayerProps p && p.keptLocation() instanceof Location at) {
            // another thread reads while the quit listeners run: where the quit found the player
            return copy(at, into);
        }
        checkReadable();
        if (VehicleEvents.steppedTo(uuid) instanceof Location at && Ctx.mine()) {
            return copy(at, into);
        }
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
            if (player.publishedLocation(into, false)) return into;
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
        var s = Native.scratch();
        MemorySegment out = s.alloc(SoulCore.Location.SIZE);
        int status = SoulEntities.location(Ctx.current(), s.uuid(uuid), out);
        if (status == SoulCore.STATUS_NOT_FOUND
                && this instanceof VPlayerProps p
                && p.keptLocation() instanceof Location at) {
            // the read waited for the world while the player quit
            return copy(at, into);
        }
        if (status == SoulCore.STATUS_NOT_FOUND
                && (leftDuringRead() || queuedSpawn() != null)
                && lastSeen() instanceof Location at) {
            return copy(at, into);
        }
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

    @Override
    public double getX() {
        return getLocation().getX();
    }

    @Override
    public double getY() {
        return getLocation().getY();
    }

    @Override
    public double getZ() {
        return getLocation().getZ();
    }

    @Override
    public float getYaw() {
        return getLocation().getYaw();
    }

    @Override
    public float getPitch() {
        return getLocation().getPitch();
    }

    private static Location copy(Location from, Location into) {
        into.setWorld(from.getWorld());
        into.set(from.getX(), from.getY(), from.getZ());
        into.setYaw(from.getYaw());
        into.setPitch(from.getPitch());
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
        if (spawnData != null && spawnCallback != Ctx.outermost) spawnData = null; // a later callback
    }

    /** The next read asks the server for the position. */
    final void forgetLocation() {
        lastWorld = null;
    }

    /**
     * The position remembered since read epoch {@code since} still holds: only calls that read
     * (and no plugin code) ran since then.
     */
    final void stillHolds(long since) {
        if (lastEpoch >= since) lastEpoch = Native.epoch;
    }

    @Override
    public EntityType getType() {
        if (knownType != null) {
            return knownType;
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

    /** Whether a {@linkplain #packetOnly packet-only} entity ever rode one of the world. */
    static volatile boolean shadowsRide;

    @Override
    public List<Entity> getPassengers() {
        if (LoginPlayer.of(this) != null) return List.of();
        if (packetOnly()) return PacketEntities.passengers((VEntity) this);
        checkReadable();
        if (VWorldGaps.Unspawned.isUnspawned(this)) return List.of();
        if (this instanceof VEntity v && v.removedData != null) UnloadedEntities.vehicle(v); // settles who rides it
        List<Entity> riders = removedRiders;
        if (riders != null) {
            return new ArrayList<>(riders);
        }
        var s = Native.scratch();
        int[] status = new int[1];
        List<UUID> ids = EntityApi.uuids(sink -> SoulEntities.passengers(Ctx.current(), s.uuid(uuid), sink), status);
        // A queued spawn's riders are added with it: none ride it before.
        if (status[0] == SoulCore.STATUS_NOT_FOUND && queuedSpawn() != null) return List.of();
        Ctx.check(status[0], "Entity.getPassengers");
        List<Entity> result = new ArrayList<>(ids.size());
        for (UUID id : ids) {
            VPlayer player = Layer.server.players.get(id);
            result.add(player != null ? player : create(world, id));
        }
        if (shadowsRide) PacketEntities.riders(this, result);
        return result;
    }

    /** The online players Soulshale shows this entity to (Paper's tracker). */
    @Override
    public java.util.Set<org.bukkit.entity.Player> getTrackedBy() {
        if (LoginPlayer.of(this) != null) return java.util.Set.of();
        checkSession();
        if (unadded
                || packetOnly()
                || VWorldGaps.Unspawned.isUnspawned(this)
                || removedRiders != null
                || awaitsSpawn()) {
            return java.util.Set.of();
        }
        var s = Native.scratch();
        int[] status = new int[1];
        List<UUID> ids = EntityApi.uuids(sink -> SoulEntities.viewers(Ctx.current(), s.uuid(uuid), sink), status);
        Ctx.check(status[0], "Entity.getTrackedBy");
        java.util.Set<org.bukkit.entity.Player> result = new java.util.HashSet<>();
        for (UUID id : ids) {
            VPlayer player = Layer.server.players.get(id);
            // One that is leaving: Paper's tracker has let go of it.
            if (player != null && player != this) {
                result.add(player);
            }
        }
        return result;
    }

    @Override
    public boolean isEmpty() {
        return getPassengers().isEmpty();
    }

    /** The entity's death event runs: every thread finds it dead, as on Paper, without asking the world. */
    volatile boolean dying;

    /** A listener of its death event gave it health: Paper's entity lives again from then on. */
    protected final void revived() {
        if (dying) dying = false;
    }

    /** Its {@code EntityRemoveFromWorldEvent} runs: Paper's entity is in no world then. */
    volatile boolean outside;

    /** The {@code EntitiesUnloadEvent} of its chunk runs: not valid and not found, but still in its world, as on Paper. */
    volatile boolean unloading;

    /**
     * A plugin's {@code remove()} of it, valid until then, runs its {@code EntityRemoveEvent}: other
     * threads find it so without waiting for the thread that removes it.
     */
    volatile boolean staying;

    /** Whether one of the events runs in which Paper's entity is not valid ({@link #dying}, {@link #outside}, {@link #unloading}). */
    protected final boolean leavingWorld() {
        return dying || outside || unloading;
    }

    /** {@link Native#epoch} in which the entity was last found alive ({@link #healthy}). */
    private long healthyEpoch = -1;

    /** Paper's: in its world and alive. A mob whose death animation plays is in its world, but not valid. */
    @Override
    public boolean isValid() {
        if (leavingWorld()) return false;
        if (UnloadedEntities.worldLeft(this)) return UnloadedEntities.alive((VEntity) this);
        if (staying && !Ctx.mine()) return true;
        if (!(this instanceof org.bukkit.entity.LivingEntity)) return there();
        if (Ctx.mine()) return there() && healthy();
        // Another thread's read may wait for the world: one read answers both.
        return !inNoWorld() && healthy();
    }

    /** Whether a living entity the server has is alive: health above 0. False when the server does not have it. */
    protected final boolean healthy() {
        boolean mine = Ctx.mine();
        if (mine && healthyEpoch == Native.epoch) return true;
        Native.scratch();
        int[] status = new int[1];
        double health = Api.prop(uuid, SoulEntities.PROP_HEALTH, status);
        if (status[0] == SoulCore.STATUS_NOT_FOUND) return queuedSpawn() != null;
        if (status[0] == SoulCore.STATUS_OK && !(health > 0)) return false;
        if (status[0] != SoulCore.STATUS_INVALID_ARGUMENT) Ctx.check(status[0], "Entity.isValid");
        if (mine) healthyEpoch = Native.epoch;
        return true;
    }

    /** {@link #there()} of any entity. */
    static boolean there(Entity e) {
        return e instanceof VEntityBase b ? b.there() : e.isValid();
    }

    /** Whether it is the view of a plugin's Mojang entity that is in no world, which answers for it ({@link PacketEntities}). */
    final boolean packetOnly() {
        return this instanceof VEntity v && v.shadow != null;
    }

    /** Whether the entity is known to be in no world without asking the server. */
    private boolean inNoWorld() {
        return unadded
                || packetOnly()
                || awaitsSpawn()
                || VWorldGaps.Unspawned.isUnspawned(this)
                || this instanceof VEntity v && v.removedData != null && !UnloadedEntities.sameAgain(v);
    }

    /** Whether the entity is in its world, dead or alive. */
    protected boolean there() {
        if (inNoWorld()) return false;
        // Paper: false once the entity left its world (removed, died, exploded, unloaded).
        boolean mine = Ctx.mine();
        if (mine && lastEpoch == Native.epoch && lastWorld != null) {
            // The server reported it in its world in this read epoch: nothing removed it since.
            return true;
        }
        var s = Native.scratch();
        MemorySegment out = s.alloc(SoulCore.Location.SIZE);
        int status = SoulEntities.location(Ctx.current(), s.uuid(uuid), out);
        if (status == SoulCore.STATUS_OK && mine) {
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
        if (status == SoulCore.STATUS_NOT_FOUND) return queuedSpawn() != null;
        Ctx.check(status, "Entity.isValid");
        return true;
    }

    /** Whether the server has the entity: also one it adds only after the running event. */
    final boolean present() {
        return unadded ? !(this instanceof VEntity v && v.removedData != null) : there();
    }

    /**
     * Paper's {@code isRemoved}: the entity left its world or was removed. One that is only not in
     * a world yet (its own spawn event runs, a plugin made it) is not valid, but not removed.
     */
    final boolean removed() {
        if (this instanceof VEntity v) {
            if (v.removedData != null && !UnloadedEntities.sameAgain(v)
                    || v.removedInSpawnEvent
                    || v.kept(VEntity.KEPT_CONVERTED, 0) != 0) return true;
            var state = VWorldGaps.Unspawned.state(v);
            if (state != null) return state.removed;
            if (v.shadow != null) return PacketEntities.removed(v);
            if (VEntityKinds.detached(v) != null) return false;
        }
        return !unadded && !awaitsSpawn() && !there();
    }

    boolean awaitsSpawn() {
        return pendingEpoch >= 0
                && (pendingEpoch == Native.epoch || inAnnouncingEvent || this instanceof VEntity v && v.inSpawnEvent);
    }

    /**
     * Lets the pending entity await its spawn in every stage of the event that announced it, not
     * only in the first (each stage is a read epoch of its own). {@code fresh}: the server adds it
     * with a fresh entity's values, which its reads answer until then (Paper's entity has them
     * before it is added).
     */
    EventStates.Fire announcedBy(EventStates.Fire fire, boolean fresh) {
        return announcedBy(fire, fresh, null);
    }

    /** {@link #announcedBy(EventStates.Fire, boolean)}; {@code last} runs after the last stage, the entity still awaiting its spawn. */
    EventStates.Fire announcedBy(EventStates.Fire fire, boolean fresh, Runnable last) {
        if (fire == null) return null;
        inAnnouncingEvent = true;
        announced(true);
        this.fresh = fresh;
        return fire.then(() -> {
            try {
                if (last != null) last.run();
            } finally {
                announced(false);
                inAnnouncingEvent = false;
            }
        });
    }

    /**
     * {@code fire}, an event about this entity before the server adds it. What Paper does with one
     * its listeners refuse ({@code refused}): {@code discards} removes it, else it is only never
     * added; either way it still answers and is copied afterwards.
     */
    EventStates.Fire unaddedIn(EventStates.Fire fire, java.util.function.BooleanSupplier refused, boolean discards) {
        unadded(true);
        return fire.then(() -> {
            unadded(false);
            if (!refused.getAsBoolean()) return;
            if (discards) ((VEntityCommon) this).keepRemoved();
            else ((VEntityCommon) this).neverAdded();
        });
    }

    /** Whether a read answers a fresh entity's value: the entity is not in the world yet. */
    final boolean freshUntilSpawn() {
        return fresh && awaitsSpawn();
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

    protected double prop(int prop, double fallback) {
        if (this instanceof VPlayerProps p) {
            Double last = p.finalProp(prop);
            if (last != null) return last;
        }
        if (this instanceof VEntity v && v.removedData instanceof java.util.Map<String, Object> data) {
            // Paper's removed entity keeps its fields: what a plugin set since, else its data (its
            // health only where it was kept: the data of a converted or killed one is older)
            Double set = keptValue(prop);
            if (set != null || prop == SoulEntities.PROP_HEALTH) return set != null ? set : fallback;
            return VWorldGaps.Unspawned.State.spawnProperty(data, prop, fallback);
        }
        var state = VWorldGaps.Unspawned.state(this);
        if (state != null) return state.property(this, prop, fallback);
        if (packetOnly()) return PacketEntities.property((VEntity) this, prop, fallback);
        if (freshUntilSpawn()) return fallback;
        checkReadable();
        Native.scratch();
        int[] status = new int[1];
        double value = Api.prop(uuid, prop, status);
        if (status[0] == SoulCore.STATUS_NOT_FOUND
                && this instanceof VPlayerProps p
                && p.finalProp(prop) instanceof Double last) {
            return last; // the read waited for the world while the player quit
        }
        if (status[0] == SoulCore.STATUS_NOT_FOUND && leftDuringRead()) return prop(prop, fallback);
        if (status[0] == SoulCore.STATUS_INVALID_ARGUMENT && localPlayerProperty(prop)) return kept(prop, fallback);
        if (status[0] == SoulCore.STATUS_NOT_FOUND && queuedSpawn() instanceof java.util.Map<String, Object> data) {
            // A new mob has its type's full health unless its data gives one.
            if (prop == SoulEntities.PROP_MAX_HEALTH
                    || prop == SoulEntities.PROP_HEALTH && !data.containsKey("Health")) {
                Double max = EntityDefaults.base(getType(), "minecraft:max_health");
                if (max != null) return max;
            }
            return VWorldGaps.Unspawned.State.spawnProperty(data, prop, fallback);
        }
        Ctx.check(status[0], "Entity property " + prop);
        return value;
    }

    /**
     * Whether the server has no such entity because it left its world while this thread's read waited
     * for it: its kept state answers from now on, as the fields of Paper's removed entity.
     */
    final boolean leftDuringRead() {
        return this instanceof VEntity v && v.removedNow();
    }

    private boolean localPlayerProperty(int prop) {
        return this instanceof VPlayer
                && (prop == VEntityTraits.JUMPING
                        || prop == VEntityTraits.NO_ACTION_TICKS
                        || prop == SoulEntities.PROP_BODY_YAW);
    }

    /** Takes the kept state of {@code from}, another facade of the same removed entity: both answer and keep alike from now on. */
    final void shareGone(VEntityBase from) {
        synchronized (from) {
            if (from.kept == null) from.kept = new java.util.concurrent.ConcurrentHashMap<>();
            if (from.detached == null) from.detached = java.util.Collections.synchronizedMap(new java.util.HashMap<>());
        }
        kept = from.kept;
        detached = from.detached;
        removedRiders = from.removedRiders;
        removedVehicle = from.removedVehicle;
        removedGoals = from.removedGoals;
        if (from.lastWorld != null) {
            lastWorld = from.lastWorld;
            lastX = from.lastX;
            lastY = from.lastY;
            lastZ = from.lastZ;
            lastYaw = from.lastYaw;
            lastPitch = from.lastPitch;
        }
    }

    /** The kept value of a property ({@link #keep}), null when none. */
    final Double keptValue(int prop) {
        java.util.Map<Integer, Double> k = kept;
        return k == null ? null : k.get(prop);
    }

    /**
     * What a plugin set on an entity after it was removed ({@link #keep}), null when nothing: Paper's removed entity
     * keeps its fields. Of a player who left or still logs in, the value it holds without the server.
     */
    static Double removedKept(Object e, int prop) {
        if (e instanceof VPlayerProps p) return p.finalProp(prop);
        return e instanceof VEntity v && v.removedData != null ? v.keptValue(prop) : null;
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

    /** Its world was unloaded with it ({@link UnloadedEntities#worldLeft}). */
    static final int KEPT_WORLD_LEFT = -12;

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
        return (float) prop(SoulEntities.PROP_FALL_DISTANCE, 0);
    }

    @Override
    public void setFallDistance(float distance) {
        setProp(SoulEntities.PROP_FALL_DISTANCE, distance, "Entity.setFallDistance");
    }

    /**
     * A call of an implemented API method failed with {@code e} (generated guard, {@link Impl}):
     * returns when the entity is gone, so the guard answers as Paper's detached entity does
     * ({@link #goneValue}), else throws {@code e} on.
     */
    public static void gone(Object self, IllegalStateException e) {
        if (!(self instanceof VEntity v)
                || e.getClass() == IllegalStateException.class && ANSWERS.contains(e.getMessage())
                || !v.removedNow()) {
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

    /** Before a write of the API ({@link Impl}): {@link UnloadedEntities#open}. */
    public static Object openUnloaded(Object self) {
        return UnloadedEntities.open(self);
    }

    /** After it: {@link UnloadedEntities#close}. */
    public static boolean closeUnloaded(Object self) {
        return UnloadedEntities.close(self);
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
        if (packetOnly()) return false; // its Mojang entity answers
        var s = Native.scratch();
        return SoulEntities.location(Ctx.current(), s.uuid(uuid), s.alloc(SoulCore.Location.SIZE))
                == SoulCore.STATUS_NOT_FOUND;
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

    /** {@link #checkSession} of a read: the events of a player that just quit still read it. */
    final void checkReadable() {
        if (!watched && this instanceof VEntity v) Facades.watch(v);
        if (!(this instanceof VPlayer p && Events.quitting(p))) {
            checkSession();
        }
    }

    protected final void write(java.util.function.IntSupplier call, String what) {
        if (VWorldGaps.Unspawned.isUnspawned(this) || this instanceof VEntity v && v.removedData != null) {
            throw new UnsupportedOperationException(what + " requires a live entity");
        }
        checkSession();
        Ctx.check(call.getAsInt(), what);
    }

    protected void setProp(int prop, double value, String what) {
        if (this instanceof VPlayerProps p && p.keepFinal(prop, value)) {
            return;
        }
        if (this instanceof VEntity v && v.removedData != null) {
            keep(prop, value);
            return;
        }
        var state = VWorldGaps.Unspawned.state(this);
        if (state != null) {
            state.setProperty(prop, value);
            return;
        }
        if (packetOnly()) {
            PacketEntities.setProperty((VEntity) this, prop, value);
            return;
        }
        checkSession();
        Native.scratch();
        int status = Api.setProp(uuid, prop, value);
        if (status == SoulCore.STATUS_INVALID_ARGUMENT && localPlayerProperty(prop)) {
            keep(prop, value);
            return;
        }
        if (status == SoulCore.STATUS_NOT_FOUND && this instanceof VEntity v && v.removedNow()) {
            keep(prop, value);
            return;
        }
        Ctx.check(status, what);
        unkeep(prop);
        if (queuedSpawn() instanceof java.util.Map<String, Object> data) {
            VWorldGaps.Unspawned.State.setSpawnProperty(data, prop, value);
        }
    }
}

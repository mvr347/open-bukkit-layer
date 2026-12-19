// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.JAVA_DOUBLE;
import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;

import java.lang.foreign.MemorySegment;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.bukkit.Fluid;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.data.Levelled;
import org.bukkit.block.data.Waterlogged;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Player;
import org.openbukkit.abi.SoulChunks;
import org.openbukkit.abi.SoulCore;
import org.openbukkit.abi.SoulEntities;
import org.openbukkit.abi.SoulWorlds;
import org.openbukkit.jvm.Native;

/**
 * World methods of #588 on top of {@link VWorld} (which implements this interface): entities
 * created outside the world and added later ({@code createEntity}, {@code addEntity},
 * {@code Entity.spawnAt}), fluid data, the two-dimensional biome setter and the players that see
 * a chunk.
 */
interface VWorldGaps extends World {
    private VWorld self() {
        return (VWorld) this;
    }

    // ----- Blocks by position (RegionAccessor): as the block at the position, with physics

    @Override
    default org.bukkit.Material getType(Location location) {
        return self().getType(location.getBlockX(), location.getBlockY(), location.getBlockZ());
    }

    @Override
    default org.bukkit.block.data.BlockData getBlockData(Location location) {
        return self().getBlockData(location.getBlockX(), location.getBlockY(), location.getBlockZ());
    }

    @Override
    default org.bukkit.block.BlockState getBlockState(Location location) {
        return self().getBlockState(location.getBlockX(), location.getBlockY(), location.getBlockZ());
    }

    @Override
    default void setType(int x, int y, int z, org.bukkit.Material material) {
        if (material == null || !material.isBlock()) {
            throw new IllegalArgumentException("Material " + material + " is not a block");
        }
        self().getBlockAt(x, y, z).setType(material);
    }

    @Override
    default void setType(Location location, org.bukkit.Material material) {
        setType(location.getBlockX(), location.getBlockY(), location.getBlockZ(), material);
    }

    @Override
    default void setBlockData(int x, int y, int z, org.bukkit.block.data.BlockData data) {
        // as Paper's world: no argument check, a missing data fails as it is used
        java.util.Objects.requireNonNull(data, "blockData");
        self().getBlockAt(x, y, z).setBlockData(data);
    }

    @Override
    default void setBlockData(Location location, org.bukkit.block.data.BlockData data) {
        setBlockData(location.getBlockX(), location.getBlockY(), location.getBlockZ(), data);
    }

    // ----- Entities outside the world

    @Override
    default <T extends Entity> T createEntity(Location location, Class<T> clazz) {
        VEntityKinds.notNull(location, "Location");
        VEntityKinds.notNull(clazz, "Entity class");
        EntityType type = VWorld.typeOf(clazz);
        if (type == null || !type.isSpawnable() || type == EntityType.PLAYER) {
            throw new IllegalArgumentException("Cannot create an entity for " + clazz.getName());
        }
        T entity = clazz.cast(Unspawned.create(self(), type, location, Map.of()));
        if (entity instanceof org.bukkit.entity.Mob) Unspawned.state(entity).fresh = entity;
        return entity;
    }

    @Override
    default <T extends Entity> T addEntity(T entity) {
        VEntityKinds.notNull(entity, "Entity");
        if (!Unspawned.isUnspawned(entity)) {
            throw new IllegalArgumentException("Entity has already been added to a world");
        }
        @SuppressWarnings("unchecked")
        T added = (T) Unspawned.spawn(entity, null, this);
        if (added == null) {
            throw new IllegalArgumentException("Could not add " + entity.getType() + " to the world");
        }
        return added;
    }

    /**
     * A fresh mob keeps its finalized state in the server until insertion. Additional
     * spawn data and entities made from snapshots keep their original NBT here.
     */
    final class Unspawned {
        private Unspawned() {}

        static final class State {
            final VPersistentData data;
            final Map<String, Object> nbt;
            volatile boolean removed;
            volatile boolean busy;
            volatile boolean deferredSpawn;
            VWorldActions.DropSource source;
            private Entity fresh;
            volatile long prepared;
            private java.lang.ref.Cleaner.Cleanable cleanup;

            synchronized long handle() {
                if (fresh != null && !removed) {
                    prepare(fresh, fresh.getLocation());
                    if (prepared != 0) fresh = null;
                }
                return prepared;
            }

            void prepare(Entity entity, Location at) {
                if (!(entity instanceof org.bukkit.entity.Mob)
                        || Ctx.current().equals(MemorySegment.NULL)
                        || SoulEntities.hostMinor() < 20) return;
                int kind = Api.key(entity.getType().getKey().toString());
                var s = Native.scratchKept();
                MemorySegment out = s.alloc(Long.BYTES);
                int status = SoulEntities.prepare_mob(
                        Ctx.current(),
                        ((VWorld) entity.getWorld()).nativeWorld(),
                        kind,
                        s.vec3(at.getX(), at.getY(), at.getZ()),
                        out);
                if (status == SoulCore.status.WRONG_OWNER && Events.depth > 0) {
                    return;
                }
                Ctx.check(status, "World.createEntity");
                long handle = out.get(JAVA_LONG, 0);
                prepared = handle;
                cleanup = ClientApi.CLEANER.register(this, () -> SoulEntities.discard_prepared(Native.plugin, handle));
            }

            synchronized void discard() {
                removed = true;
                if (cleanup != null) cleanup.clean();
            }

            private boolean nativeProperty(int property) {
                return (property == SoulEntities.prop.HEALTH
                                || property == SoulEntities.prop.MAX_HEALTH
                                || property == SoulEntities.prop.INVISIBLE
                                || property == SoulEntities.prop.PERSISTENT
                                || property == SoulEntities.prop.SAVED)
                        && handle() != 0;
            }

            private static String key(int property) {
                return switch (property) {
                    case SoulEntities.prop.INVULNERABLE -> "Invulnerable";
                    case SoulEntities.prop.NO_GRAVITY -> "NoGravity";
                    case SoulEntities.prop.GLOWING -> "Glowing";
                    case SoulEntities.prop.CUSTOM_NAME_VISIBLE -> "CustomNameVisible";
                    case SoulEntities.prop.SILENT -> "Silent";
                    case SoulEntities.prop.NO_AI -> "NoAI";
                    case SoulEntities.prop.ON_GROUND -> "OnGround";
                    case SoulEntities.prop.FIRE_TICKS -> "Fire";
                    case SoulEntities.prop.FREEZE_TICKS -> "TicksFrozen";
                    case SoulEntities.prop.AIR -> "Air";
                    case SoulEntities.prop.AGE -> "Age";
                    case SoulEntities.prop.HEALTH -> "Health";
                    case SoulEntities.prop.PORTAL_COOLDOWN -> "PortalCooldown";
                    case SoulEntities.prop.FALL_DISTANCE -> "fall_distance";
                    default -> null;
                };
            }

            final Map<Integer, Double> deferredProps = new LinkedHashMap<>();
            final Map<org.bukkit.attribute.Attribute, Double> deferredAttributes = new LinkedHashMap<>();
            final Map<org.bukkit.inventory.EquipmentSlot, org.bukkit.inventory.ItemStack> deferredEquipment =
                    new java.util.EnumMap<>(org.bukkit.inventory.EquipmentSlot.class);

            double property(int property, double fallback) {
                if (nativeProperty(property)) {
                    var out = Native.scratch().alloc(Double.BYTES);
                    Ctx.check(
                            SoulEntities.prepared_property(Native.plugin, prepared, property, out), "Entity property");
                    return out.get(JAVA_DOUBLE, 0);
                }
                if (deferredProps.containsKey(property)) {
                    return deferredProps.get(property);
                }
                String name = key(property);
                if (name != null && nbt.get(name) instanceof Number n) return n.doubleValue();
                if (property == SoulEntities.prop.HEALTH) {
                    throw new UnsupportedOperationException("Property unavailable before spawn: " + property);
                }
                return fallback;
            }

            void setProperty(int property, double value) {
                if (nativeProperty(property)) {
                    Ctx.check(
                            SoulEntities.set_prepared_property(Native.plugin, prepared, property, value),
                            "Set entity property");
                    return;
                }
                String name = key(property);
                if (name == null) {
                    deferredProps.put(property, value);
                    return;
                }
                Object field = switch (property) {
                    case SoulEntities.prop.FIRE_TICKS, SoulEntities.prop.AIR -> (short) value;
                    case SoulEntities.prop.AGE, SoulEntities.prop.FREEZE_TICKS, SoulEntities.prop.PORTAL_COOLDOWN ->
                        (int) value;
                    case SoulEntities.prop.HEALTH -> (float) value;
                    case SoulEntities.prop.FALL_DISTANCE -> value;
                    default -> (byte) (value == 0 ? 0 : 1);
                };
                nbt.put(name, field);
            }

            State(Map<String, Object> nbt) {
                this.nbt = nbt;
                this.data = nbt.get("BukkitValues") instanceof Map<?, ?> values
                        ? VPersistentData.fromNbt(VEntityKinds.compound(Snbt.write(values)))
                        : new VPersistentData();
            }

            Map<String, Object> snapshot() {
                var copy = spawnData();
                if (prepared != 0) {
                    String fields = Native.readString(out -> SoulEntities.prepared_data(Native.plugin, prepared, out));
                    if (fields == null) throw new IllegalStateException("Prepared mob data unavailable");
                    copy.putAll(VEntityKinds.compound(fields));
                }
                return copy;
            }

            Map<String, Object> spawnData() {
                Map<String, Object> copy = new LinkedHashMap<>(nbt);
                if (data.isEmpty()) copy.remove("BukkitValues");
                else copy.put("BukkitValues", data.toNbt());
                return copy;
            }
        }

        static State state(Entity entity) {
            return entity instanceof VEntity v ? v.draft : null;
        }

        /** A new entity of {@code type} at {@code at} with {@code data} (its summon data). */
        static Entity create(VWorld world, EntityType type, Location at, Map<String, Object> data) {
            return create(world, type, at, data, UUID.randomUUID());
        }

        /** As {@link #create(VWorld, EntityType, Location, Map)}, with the entity's UUID. */
        static Entity create(VWorld world, EntityType type, Location at, Map<String, Object> data, UUID id) {
            Map<String, Object> nbt = new LinkedHashMap<>(data);
            nbt.put("Pos", List.of(at.getX(), at.getY(), at.getZ()));
            nbt.putIfAbsent("Rotation", List.of(at.getYaw(), at.getPitch()));
            if (Npcs.facade(id) != null) throw new IllegalArgumentException("UUID already in use");
            VEntity e = (VEntity) VEntity.create(world, id, type);
            e.draft = new State(nbt);
            e.cacheLocation(at);
            return e;
        }

        /** Forgets an entity that is never added (a structure's entity after its transformers): its data then. */
        static Map<String, Object> release(Entity e) {
            State state = state(e);
            if (state == null) return null;
            ((VEntity) e).draft = null;
            return state.removed ? null : state.snapshot();
        }

        static boolean isUnspawned(Entity e) {
            return state(e) != null;
        }

        static Entity spawn(Entity e, Location at, World world) {
            State state = state(e);
            if (state == null || state.removed) return null;
            synchronized (state) {
                if (state.busy || state.removed || state(e) != state) return null;
                state.busy = true;
            }
            return insert(e, at, world, state);
        }

        static Entity insert(Entity e, Location at, World world, State state) {
            synchronized (state) {
                state.fresh = null;
                state.deferredSpawn = false;
            }
            try {
                if (e.getType() == EntityType.LIGHTNING_BOLT
                        || e instanceof org.bukkit.entity.Creeper creeper && creeper.getIgniter() != null) {
                    throw new UnsupportedOperationException("Cannot preserve this entity's spawn data");
                }
                Map<String, Object> data = state.spawnData();
                data.remove("Pos");
                VEntityKinds.requireSpawnData(data);
                Location target = at == null ? e.getLocation() : at;
                if (at != null) data.put("Rotation", List.of(at.getYaw(), at.getPitch()));
                String snbt = VWorld.withUuid(Snbt.write(data), e.getUniqueId());
                VWorld destination = (VWorld) world;
                int status = destination.addDraft(target, e, snbt, state.source, state.prepared);
                if (status != SoulCore.status.OK) {
                    if (status == SoulCore.status.WRONG_OWNER && Events.depth > 0) {
                        state.deferredSpawn = true;
                        Layer.server.scheduler.onWorld(destination.id, () -> {
                            if (!state.removed && state(e) == state) {
                                spawn(e, at, world);
                            }
                        });
                        return e;
                    }
                    return null;
                }
                VEntity v = (VEntity) e;
                v.world = destination;
                v.draft = null;
                if (!state.data.isEmpty()) {
                    try {
                        state.data.copyTo(e.getPersistentDataContainer(), true);
                    } catch (RuntimeException ex) {
                        Native.log(
                                SoulCore.log_level.WARN,
                                "Unspawned PDC copy failed for " + e.getType() + ": " + ex);
                    }
                }
                if (!state.deferredProps.isEmpty()) {
                    for (var entry : state.deferredProps.entrySet()) {
                        try {
                            v.setProp(entry.getKey(), entry.getValue(), "Deferred entity property " + entry.getKey());
                        } catch (RuntimeException ex) {
                            Native.log(
                                    SoulCore.log_level.WARN,
                                    "Unspawned prop " + entry.getKey() + " failed for " + e.getType() + ": " + ex);
                        }
                    }
                }
                if (!state.deferredAttributes.isEmpty()) {
                    for (var entry : state.deferredAttributes.entrySet()) {
                        try {
                            v.setAttributeBase(entry.getKey(), entry.getValue());
                        } catch (RuntimeException ex) {
                            Native.log(
                                    SoulCore.log_level.WARN,
                                    "Unspawned attribute " + entry.getKey() + " failed for " + e.getType() + ": " + ex);
                        }
                    }
                }
                if (!state.deferredEquipment.isEmpty() && e instanceof org.bukkit.entity.LivingEntity living) {
                    var eq = living.getEquipment();
                    if (eq != null) {
                        for (var entry : state.deferredEquipment.entrySet()) {
                            try {
                                eq.setItem(entry.getKey(), entry.getValue());
                            } catch (RuntimeException ex) {
                                Native.log(
                                        SoulCore.log_level.WARN,
                                        "Unspawned equipment " + entry.getKey() + " failed for " + e.getType() + ": " + ex);
                            }
                        }
                    }
                }
                return e;
            } finally {
                if (!state.deferredSpawn && state.prepared != 0) state.discard();
                state.busy = false;
            }
        }
    }

    // ----- Fluids

    @Override
    default io.papermc.paper.block.fluid.FluidData getFluidData(int x, int y, int z) {
        return fluid(getBlockData(x, y, z));
    }

    /**
     * {@code BlockState.getFluidState}: a liquid by its level (0 a source, 1 to 7 flowing with
     * 8 - level, 8 and up falling with 8), waterlogged blocks and bubble columns a water source.
     */
    static io.papermc.paper.block.fluid.FluidData fluid(BlockData data) {
        String id = data.getMaterial().getKey().toString();
        if (id.equals("minecraft:water") || id.equals("minecraft:lava")) {
            boolean water = id.equals("minecraft:water");
            int level = data instanceof Levelled l ? l.getLevel() : 0;
            if (level == 0) {
                return new Fluids(water ? Fluid.WATER : Fluid.LAVA, 8, false);
            }
            Fluid flowing = water ? Fluid.FLOWING_WATER : Fluid.FLOWING_LAVA;
            return level >= 8 ? new Flowing(flowing, 8, true) : new Flowing(flowing, 8 - level, false);
        }
        if (data instanceof Waterlogged w && w.isWaterlogged() || id.equals("minecraft:bubble_column")) {
            return new Fluids(Fluid.WATER, 8, false);
        }
        return new Fluids(Fluid.EMPTY, 0, false);
    }

    /** A flowing fluid's state ({@link io.papermc.paper.block.fluid.type.FallingFluidData} as on Paper; sources and empty are plain fluid data). */
    final class Flowing extends Fluids implements io.papermc.paper.block.fluid.type.FallingFluidData {
        Flowing(Fluid fluid, int amount, boolean falling) {
            super(fluid, amount, falling);
        }

        /** A flowing fluid that falls down (its {@code falling} state). */
        @Override
        public boolean isFalling() {
            return falling;
        }
    }

    /** A fluid state: its fluid, amount (1 to 8) and whether it falls. */
    class Fluids implements io.papermc.paper.block.fluid.FluidData {
        final Fluid fluid;
        final int amount;
        final boolean falling;

        Fluids(Fluid fluid, int amount, boolean falling) {
            this.fluid = fluid;
            this.amount = amount;
            this.falling = falling;
        }

        @Override
        public boolean equals(Object o) {
            return o instanceof Fluids f && f.fluid == fluid && f.amount == amount && f.falling == falling;
        }

        @Override
        public int hashCode() {
            return java.util.Objects.hash(fluid, amount, falling);
        }

        @Override
        public Fluid getFluidType() {
            return fluid;
        }

        @Override
        public io.papermc.paper.block.fluid.FluidData clone() {
            return this;
        }

        @Override
        public int getLevel() {
            return amount;
        }

        @Override
        public boolean isSource() {
            return fluid == Fluid.WATER || fluid == Fluid.LAVA;
        }

        private boolean water() {
            return fluid == Fluid.WATER || fluid == Fluid.FLOWING_WATER;
        }

        private boolean same(Fluids other) {
            return fluid != Fluid.EMPTY && other.fluid != Fluid.EMPTY && water() == other.water();
        }

        private float ownHeight() {
            return amount / 9.0f;
        }

        private static Fluids at(org.bukkit.block.Block b) {
            return (Fluids) VWorldGaps.fluid(b.getBlockData());
        }

        /** {@code FluidState.getHeight}: a full block under the same fluid, else its own height. */
        @Override
        public float computeHeight(Location location) {
            if (fluid == Fluid.EMPTY) {
                return 0;
            }
            return same(at(location.getBlock().getRelative(org.bukkit.block.BlockFace.UP))) ? 1.0f : ownHeight();
        }

        /** {@code FlowingFluid.getFlow}: toward lower neighbours, downward along walls while falling. */
        @Override
        public org.bukkit.util.Vector computeFlowDirection(Location location) {
            if (fluid == Fluid.EMPTY) {
                return new org.bukkit.util.Vector();
            }
            org.bukkit.block.Block block = location.getBlock();
            double x = 0;
            double z = 0;
            for (org.bukkit.block.BlockFace face : HORIZONTAL) {
                org.bukkit.block.Block side = block.getRelative(face);
                Fluids n = at(side);
                if (n.fluid != Fluid.EMPTY && !same(n)) {
                    continue;
                }
                float h = n.ownHeight();
                float diff = 0;
                if (h == 0) {
                    if (!side.getType().isSolid()) {
                        Fluids below = at(side.getRelative(org.bukkit.block.BlockFace.DOWN));
                        if ((below.fluid == Fluid.EMPTY || same(below)) && below.ownHeight() > 0) {
                            diff = ownHeight() - (below.ownHeight() - 0.8888889f);
                        }
                    }
                } else {
                    diff = ownHeight() - h;
                }
                x += face.getModX() * diff;
                z += face.getModZ() * diff;
            }
            org.bukkit.util.Vector flow = new org.bukkit.util.Vector(x, 0, z);
            if (falling) {
                for (org.bukkit.block.BlockFace face : HORIZONTAL) {
                    if (solidFace(block.getRelative(face), face)
                            || solidFace(
                                    block.getRelative(org.bukkit.block.BlockFace.UP)
                                            .getRelative(face),
                                    face)) {
                        flow = normalize(flow).add(new org.bukkit.util.Vector(0, -6, 0));
                        break;
                    }
                }
            }
            return normalize(flow);
        }

        private boolean solidFace(org.bukkit.block.Block b, org.bukkit.block.BlockFace face) {
            if (same(at(b))) {
                return false;
            }
            return b.getBlockData().isFaceSturdy(face.getOppositeFace(), org.bukkit.block.BlockSupport.FULL);
        }

        private static org.bukkit.util.Vector normalize(org.bukkit.util.Vector v) {
            double len = v.length();
            return len < 1.0E-5 ? new org.bukkit.util.Vector() : v.multiply(1 / len);
        }

        private static final org.bukkit.block.BlockFace[] HORIZONTAL = {
            org.bukkit.block.BlockFace.NORTH,
            org.bukkit.block.BlockFace.SOUTH,
            org.bukkit.block.BlockFace.WEST,
            org.bukkit.block.BlockFace.EAST
        };
    }

    // ----- Biomes and chunk viewers

    /** The stored biome at a block ({@code getNoiseBiome} of its quarter cell). */
    @Override
    default org.bukkit.block.Biome getBiome(int x, int y, int z) {
        return self().getBlockAt(x, y, z).getBiome();
    }

    /** {@code Level.getBiome}: as blocks see it, with Vanilla's seeded jitter between cells. */
    @Override
    default org.bukkit.block.Biome getComputedBiome(int x, int y, int z) {
        return self().getBlockAt(x, y, z).getComputedBiome();
    }

    /** The biome of the quarter cell holding the block. */
    @Override
    default void setBiome(int x, int y, int z, org.bukkit.block.Biome biome) {
        VEntityKinds.notNull(biome, "Biome");
        self().getBlockAt(x, y, z).setBiome(biome);
    }

    /** The features of the enabled data packs, {@code minecraft:vanilla} always. */
    @Override
    default java.util.Set<org.bukkit.FeatureFlag> getFeatureFlags() {
        java.util.Set<org.bukkit.FeatureFlag> out = new java.util.LinkedHashSet<>();
        org.bukkit.FeatureFlag vanilla =
                org.bukkit.FeatureFlag.ALL_FLAGS.value(net.kyori.adventure.key.Key.key("minecraft:vanilla"));
        if (vanilla != null) {
            out.add(vanilla);
        }
        for (io.papermc.paper.datapack.Datapack pack :
                org.bukkit.Bukkit.getDatapackManager().getEnabledPacks()) {
            out.addAll(pack.getRequiredFeatures());
        }
        return java.util.Collections.unmodifiableSet(out);
    }

    /** The biome of the whole column, as Bukkit's two-dimensional setter. */
    @Override
    @SuppressWarnings("deprecation")
    default void setBiome(int x, int z, org.bukkit.block.Biome biome) {
        VEntityKinds.notNull(biome, "Biome");
        if (!NativeAccess.setBiome(
                self(),
                x,
                getMinHeight(),
                z,
                x,
                getMaxHeight() - 1,
                z,
                biome.getKey().toString())) {
            throw new IllegalStateException("World.setBiome failed");
        }
    }

    /**
     * The players whose view holds the chunk: Vanilla's {@code ChunkTrackingView} of their chunk
     * with the distance the server sends them (their client's, at most the world's).
     */
    @Override
    default Collection<Player> getPlayersSeeingChunk(int x, int z) {
        List<Player> seeing = new ArrayList<>();
        int world = getViewDistance();
        for (VPlayer p : Layer.server.connectOrder) {
            if (p.worldId() != ((VWorld) this).id) {
                continue;
            }
            Location l = p.getLocation();
            int distance = Math.clamp(p.getClientViewDistance(), 2, Math.max(2, world));
            long dx = Math.max(0, Math.abs(x - (l.getBlockX() >> 4)) - 2L);
            long dz = Math.max(0, Math.abs(z - (l.getBlockZ() >> 4)) - 2L);
            if (dx * dx + dz * dz < (long) distance * distance) {
                seeing.add(p);
            }
        }
        return seeing;
    }

    @Override
    default Collection<Player> getPlayersSeeingChunk(org.bukkit.Chunk chunk) {
        return getPlayersSeeingChunk(chunk.getX(), chunk.getZ());
    }

    // ----- Natural spawning (worlds 1.5)

    /** The server's spawn category of Bukkit's; MISC has none (as on Paper). */
    private static int category(org.bukkit.entity.SpawnCategory c) {
        VEntityKinds.notNull(c, "SpawnCategory");
        return switch (c) {
            case MONSTER -> SoulWorlds.spawn_category.MONSTER;
            case ANIMAL -> SoulWorlds.spawn_category.CREATURE;
            case AMBIENT -> SoulWorlds.spawn_category.AMBIENT;
            case AXOLOTL -> SoulWorlds.spawn_category.AXOLOTLS;
            case WATER_UNDERGROUND_CREATURE -> SoulWorlds.spawn_category.UNDERGROUND_WATER_CREATURE;
            case WATER_ANIMAL -> SoulWorlds.spawn_category.WATER_CREATURE;
            case WATER_AMBIENT -> SoulWorlds.spawn_category.WATER_AMBIENT;
            case MISC -> throw new IllegalArgumentException("SpawnCategory." + c + " are not supported");
        };
    }

    private int worldInt(java.util.function.Function<MemorySegment, Integer> call, String what) {
        if (Ctx.asyncTask()) {
            return Layer.server.scheduler.onWorldAndWait(self().id, () -> worldInt(call, what));
        }
        MemorySegment out = Native.scratch().alloc(4);
        Ctx.check(call.apply(out), what);
        return out.get(JAVA_INT, 0);
    }

    @Override
    default int getSpawnLimit(org.bukkit.entity.SpawnCategory category) {
        int c = category(category);
        return worldInt(
                out -> SoulWorlds.spawn_limit(Ctx.current(), Api.world(self().id), c, out), "World.getSpawnLimit");
    }

    @Override
    default void setSpawnLimit(org.bukkit.entity.SpawnCategory category, int limit) {
        int c = category(category);
        Ctx.check(SoulWorlds.set_spawn_limit(Ctx.current(), Api.world(self().id), c, limit), "World.setSpawnLimit");
    }

    @Override
    default long getTicksPerSpawns(org.bukkit.entity.SpawnCategory category) {
        int c = category(category);
        return worldInt(
                out -> SoulWorlds.ticks_per_spawn(Ctx.current(), Api.world(self().id), c, out),
                "World.getTicksPerSpawns");
    }

    @Override
    default void setTicksPerSpawns(org.bukkit.entity.SpawnCategory category, int ticks) {
        int c = category(category);
        Ctx.check(
                SoulWorlds.set_ticks_per_spawn(Ctx.current(), Api.world(self().id), c, ticks),
                "World.setTicksPerSpawns");
    }

    /** The {@code spawn_flag} bits of what natural spawning spawns here. */
    default int spawnFlags() {
        return worldInt(out -> SoulWorlds.spawn_flags(Ctx.current(), Api.world(self().id), out), "World spawn flags");
    }

    @Override
    default void setSpawnFlags(boolean allowMonsters, boolean allowAnimals) {
        int flags = (allowMonsters ? SoulWorlds.spawn_flag.MONSTERS : 0)
                | (allowAnimals ? SoulWorlds.spawn_flag.ANIMALS : 0);
        Ctx.check(SoulWorlds.set_spawn_flags(Ctx.current(), Api.world(self().id), flags), "World.setSpawnFlags");
    }

    @Override
    default boolean hasBonusChest() {
        return worldInt(out -> SoulWorlds.bonus_chest(Ctx.current(), Api.world(self().id), out), "World.hasBonusChest")
                != 0;
    }

    /** {@code Level.gameEvent}: vibrations, sculk sensors and wardens react to it. */
    @Override
    default void sendGameEvent(Entity sourceEntity, org.bukkit.GameEvent gameEvent, org.bukkit.util.Vector position) {
        VEntityKinds.notNull(gameEvent, "GameEvent");
        VEntityKinds.notNull(position, "Position");
        var s = Native.scratch();
        MemorySegment pos = s.alloc(SoulCore.Vec3.SIZE);
        pos.set(JAVA_DOUBLE, SoulCore.Vec3.x, position.getX());
        pos.set(JAVA_DOUBLE, SoulCore.Vec3.y, position.getY());
        pos.set(JAVA_DOUBLE, SoulCore.Vec3.z, position.getZ());
        MemorySegment source = s.uuid(sourceEntity == null ? new UUID(0, 0) : sourceEntity.getUniqueId());
        Ctx.check(
                SoulWorlds.game_event(
                        Ctx.current(),
                        Api.world(self().id),
                        Api.key(gameEvent.getKey().toString()),
                        pos,
                        source),
                "World.sendGameEvent");
    }

    // ----- Structures

    /** {@code /locate structure} of an id or {@code #tag}; null when there is none in reach. */
    private StructureResult locate(Location origin, String structure, int radius, boolean findUnexplored) {
        var s = Native.scratch();
        MemorySegment from = s.alloc(SoulCore.BlockPos.SIZE);
        from.set(JAVA_INT, SoulCore.BlockPos.x, origin.getBlockX());
        from.set(JAVA_INT, SoulCore.BlockPos.y, origin.getBlockY());
        from.set(JAVA_INT, SoulCore.BlockPos.z, origin.getBlockZ());
        MemorySegment out = s.alloc(SoulWorlds.StructureHit.SIZE);
        out.set(JAVA_INT, SoulWorlds.StructureHit.size, (int) SoulWorlds.StructureHit.SIZE);
        int status = SoulWorlds.locate_structure(
                Ctx.current(), Api.world(self().id), from, s.str(structure), radius, findUnexplored ? 1 : 0, out);
        if (status == SoulCore.status.NOT_FOUND) {
            return null;
        }
        Ctx.check(status, "World.locateNearestStructure");
        long p = SoulWorlds.StructureHit.pos;
        Location at = new Location(
                this,
                out.get(JAVA_INT, p + SoulCore.BlockPos.x),
                out.get(JAVA_INT, p + SoulCore.BlockPos.y),
                out.get(JAVA_INT, p + SoulCore.BlockPos.z));
        String key = Api.keyName(out.get(JAVA_INT, SoulWorlds.StructureHit.structure));
        org.bukkit.generator.structure.Structure found =
                key == null ? null : org.bukkit.Registry.STRUCTURE.get(org.bukkit.NamespacedKey.fromString(key));
        return new StructureResult(found, at);
    }

    /** A biome {@code locateNearestBiome} found. */
    record BiomeHit(org.bukkit.block.Biome getBiome, Location getLocation)
            implements org.bukkit.util.BiomeSearchResult {}

    /**
     * {@code /locate biome}'s search ({@code findClosestBiome3d}) with the given radius and
     * sampling intervals; the radius at most {@code /locate}'s 6400 blocks.
     */
    @Override
    default org.bukkit.util.BiomeSearchResult locateNearestBiome(
            Location origin,
            int radius,
            int horizontalInterval,
            int verticalInterval,
            org.bukkit.block.Biome... biomes) {
        VEntityKinds.notNull(origin, "Origin");
        StringBuilder ids = new StringBuilder();
        for (org.bukkit.block.Biome b : biomes) {
            org.bukkit.NamespacedKey k = b == null ? null : b.getKey();
            if (k != null) {
                ids.append(ids.isEmpty() ? "" : " ").append(k);
            }
        }
        if (ids.isEmpty()) {
            return null;
        }
        var s = Native.scratch();
        MemorySegment search = s.alloc(SoulWorlds.BiomeSearch.SIZE);
        search.fill((byte) 0);
        search.set(JAVA_INT, SoulWorlds.BiomeSearch.size, (int) SoulWorlds.BiomeSearch.SIZE);
        search.set(JAVA_INT, SoulWorlds.BiomeSearch.from + SoulCore.BlockPos.x, origin.getBlockX());
        search.set(JAVA_INT, SoulWorlds.BiomeSearch.from + SoulCore.BlockPos.y, origin.getBlockY());
        search.set(JAVA_INT, SoulWorlds.BiomeSearch.from + SoulCore.BlockPos.z, origin.getBlockZ());
        MemorySegment.copy(s.str(ids.toString()), 0, search, SoulWorlds.BiomeSearch.biomes, SoulCore.Str.SIZE);
        search.set(JAVA_INT, SoulWorlds.BiomeSearch.radius, radius);
        search.set(JAVA_INT, SoulWorlds.BiomeSearch.horizontal_step, horizontalInterval);
        search.set(JAVA_INT, SoulWorlds.BiomeSearch.vertical_step, verticalInterval);
        MemorySegment out = s.alloc(SoulWorlds.BiomeHit.SIZE);
        out.set(JAVA_INT, SoulWorlds.BiomeHit.size, (int) SoulWorlds.BiomeHit.SIZE);
        int status = SoulWorlds.locate_biome(Ctx.current(), Api.world(self().id), search, out);
        if (status == SoulCore.status.NOT_FOUND) {
            return null;
        }
        Ctx.check(status, "World.locateNearestBiome");
        long p = SoulWorlds.BiomeHit.pos;
        Location at = new Location(
                this,
                out.get(JAVA_INT, p + SoulCore.BlockPos.x),
                out.get(JAVA_INT, p + SoulCore.BlockPos.y),
                out.get(JAVA_INT, p + SoulCore.BlockPos.z));
        String key = Api.keyName(out.get(JAVA_INT, SoulWorlds.BiomeHit.biome));
        org.bukkit.block.Biome found =
                key == null ? null : org.bukkit.Registry.BIOME.get(org.bukkit.NamespacedKey.fromString(key));
        return found == null ? null : new BiomeHit(found, at);
    }

    /**
     * The nearest of several structures: one search for all of them (one locate event, as on
     * Paper); on a server before worlds 1.15 the nearest of one search each, by horizontal
     * distance to the origin.
     */
    private StructureResult nearest(
            Location origin, java.util.List<String> structures, int radius, boolean findUnexplored) {
        if (NativeProps.hasLocateMany()) {
            return structures.isEmpty() ? null : locate(origin, String.join(" ", structures), radius, findUnexplored);
        }
        StructureResult best = null;
        for (String structure : structures) {
            StructureResult r = locate(origin, structure, radius, findUnexplored);
            if (r != null && (best == null || flat(origin, r.getLocation()) < flat(origin, best.getLocation()))) {
                best = r;
            }
        }
        return best;
    }

    private static double flat(Location a, Location b) {
        double dx = a.getX() - b.getX();
        double dz = a.getZ() - b.getZ();
        return dx * dx + dz * dz;
    }

    @Override
    default org.bukkit.util.StructureSearchResult locateNearestStructure(
            Location origin, org.bukkit.generator.structure.Structure structure, int radius, boolean findUnexplored) {
        VEntityKinds.notNull(origin, "Origin");
        VEntityKinds.notNull(structure, "Structure");
        return locate(origin, structure.getKey().toString(), radius, findUnexplored);
    }

    /** Every structure of the type, the nearest found. */
    @Override
    default org.bukkit.util.StructureSearchResult locateNearestStructure(
            Location origin, org.bukkit.generator.structure.StructureType type, int radius, boolean findUnexplored) {
        VEntityKinds.notNull(origin, "Origin");
        VEntityKinds.notNull(type, "StructureType");
        java.util.List<String> ids = new ArrayList<>();
        for (org.bukkit.generator.structure.Structure st : org.bukkit.Registry.STRUCTURE) {
            if (st.getStructureType().equals(type)) {
                ids.add(st.getKey().toString());
            }
        }
        return nearest(origin, ids, radius, findUnexplored);
    }

    /** The legacy types as Paper maps them: to the structures (or their tags) of the type. */
    @Override
    @SuppressWarnings("deprecation")
    default Location locateNearestStructure(
            Location origin, org.bukkit.StructureType type, int radius, boolean findUnexplored) {
        VEntityKinds.notNull(origin, "Origin");
        VEntityKinds.notNull(type, "StructureType");
        String id = switch (type.getName()) {
            case "mineshaft" -> "#minecraft:mineshaft";
            case "village" -> "#minecraft:village";
            case "fortress" -> "minecraft:fortress";
            case "ocean_ruin" -> "#minecraft:ocean_ruin";
            case "shipwreck" -> "#minecraft:shipwreck";
            case "ruined_portal" -> "#minecraft:ruined_portal";
            case "monument" -> "minecraft:monument";
            case "mansion" -> "minecraft:mansion";
            default -> "minecraft:" + type.getName();
        };
        StructureResult r = locate(origin, id, radius, findUnexplored);
        return r == null ? null : r.getLocation();
    }

    record StructureResult(org.bukkit.generator.structure.Structure getStructure, Location getLocation)
            implements org.bukkit.util.StructureSearchResult {}

    /** The structures whose starts reach into a loaded chunk, each with the box around its pieces. */
    @Override
    default Collection<org.bukkit.generator.structure.GeneratedStructure> getStructures(int x, int z) {
        if (Ctx.asyncTask()) {
            return Layer.server.scheduler.onWorldAndWait(self().id, () -> getStructures(x, z));
        }
        NativeAccess.requireChunk(this, x, z);
        List<org.bukkit.generator.structure.GeneratedStructure> out = new ArrayList<>();
        int status =
                Native.forEach(sink -> SoulChunks.structures(Ctx.current(), Api.world(self().id), x, z, sink), item -> {
                    MemorySegment r = item.reinterpret(SoulChunks.StructureRef.SIZE);
                    String key = Api.keyName(r.get(JAVA_INT, SoulChunks.StructureRef.structure));
                    org.bukkit.generator.structure.Structure st = key == null
                            ? null
                            : org.bukkit.Registry.STRUCTURE.get(org.bukkit.NamespacedKey.fromString(key));
                    if (st == null) {
                        out.add(null);
                    } else {
                        long min = SoulChunks.StructureRef.min;
                        long max = SoulChunks.StructureRef.max;
                        out.add(new Generated(
                                st,
                                new org.bukkit.util.BoundingBox(
                                        r.get(JAVA_INT, min + SoulCore.BlockPos.x),
                                        r.get(JAVA_INT, min + SoulCore.BlockPos.y),
                                        r.get(JAVA_INT, min + SoulCore.BlockPos.z),
                                        r.get(JAVA_INT, max + SoulCore.BlockPos.x) + 1,
                                        r.get(JAVA_INT, max + SoulCore.BlockPos.y) + 1,
                                        r.get(JAVA_INT, max + SoulCore.BlockPos.z) + 1)));
                    }
                });
        Ctx.check(status, "World.getStructures");
        if (out.contains(null)) throw new IllegalStateException("Unresolved structure in chunk");
        return out;
    }

    @Override
    default Collection<org.bukkit.generator.structure.GeneratedStructure> getStructures(
            int x, int z, org.bukkit.generator.structure.Structure structure) {
        VEntityKinds.notNull(structure, "Structure");
        List<org.bukkit.generator.structure.GeneratedStructure> out = new ArrayList<>();
        for (org.bukkit.generator.structure.GeneratedStructure g : getStructures(x, z)) {
            if (g.getStructure().equals(structure)) {
                out.add(g);
            }
        }
        return out;
    }

    /**
     * A structure start: the structure and the box around its pieces. The server does not hand
     * out the single pieces, and Paper's start data is not kept (an empty container).
     */
    record Generated(org.bukkit.generator.structure.Structure getStructure, org.bukkit.util.BoundingBox box)
            implements org.bukkit.generator.structure.GeneratedStructure {
        @Override
        public org.bukkit.util.BoundingBox getBoundingBox() {
            return box.clone();
        }

        @Override
        public Collection<org.bukkit.generator.structure.StructurePiece> getPieces() {
            return List.of();
        }

        @Override
        public org.bukkit.persistence.PersistentDataContainer getPersistentDataContainer() {
            return new VPersistentData();
        }
    }

    // ----- Loaded chunks and the dragon fight

    /** The loaded (full) chunks, as {@code chunks.loaded} packs them. */
    default long[] loadedChunkKeys() {
        if (Layer.server != null && Layer.server.stopping) {
            return new long[0];
        }
        List<Long> keys = new ArrayList<>();
        int status = Native.forEach(
                sink -> SoulChunks.loaded(Ctx.current(), Api.world(self().id), sink),
                item -> keys.add(item.reinterpret(8).get(JAVA_LONG, 0)));
        if (status == SoulCore.status.WRONG_OWNER && !Ctx.mine()) {
            return new long[0];
        }
        Ctx.check(status, "World.getLoadedChunks");
        long[] out = new long[keys.size()];
        for (int i = 0; i < out.length; i++) {
            out[i] = keys.get(i);
        }
        return out;
    }

    @Override
    default int getChunkCount() {
        return loadedChunkKeys().length;
    }

    @Override
    default org.bukkit.boss.DragonBattle getEnderDragonBattle() {
        return VDragonBattle.of(self());
    }
}

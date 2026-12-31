// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.JAVA_DOUBLE;
import static java.lang.foreign.ValueLayout.JAVA_FLOAT;
import static java.lang.foreign.ValueLayout.JAVA_INT;

import java.lang.foreign.MemorySegment;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.bukkit.Location;
import org.bukkit.block.Block;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.openbukkit.abi.*;
import org.openbukkit.jvm.Native;

/** What plugins do in a world: lightning, spawning, explosions, dropped items, falling blocks, arrows, ray traces and sounds of entities. */
public abstract class VWorldActions extends VWorldRules {
    protected VWorldActions(long handle, String key) {
        super(handle, key);
    }

    // ----- Effects in the world

    @Override
    public org.bukkit.entity.LightningStrike strikeLightning(Location loc) {
        return strike(loc, 0, "World.strikeLightning");
    }

    /** A bolt that only flashes and sounds: no fire, no damage ({@code LightningBolt.setVisualOnly}). */
    @Override
    public org.bukkit.entity.LightningStrike strikeLightningEffect(Location loc) {
        return strike(loc, SoulWorlds.LIGHTNING_FLAG_VISUAL_ONLY, "World.strikeLightningEffect");
    }

    /** A bolt a plugin strikes (the strike event's cause is {@code CUSTOM}, as in Paper). */
    private org.bukkit.entity.LightningStrike strike(Location loc, int flags, String what) {
        VEntityKinds.notNull(loc, "Location");
        PaperRefusals.syncEvent("LightningStrikeEvent");
        var s = Native.scratch();
        MemorySegment out = s.alloc(SoulCore.Uuid.SIZE);
        Ctx.check(
                SoulWorlds.strike_lightning(
                        Ctx.current(), nativeWorld(), s.vec3(loc.getX(), loc.getY(), loc.getZ()), flags, out),
                what);
        return (org.bukkit.entity.LightningStrike)
                VEntity.create((VWorld) this, Native.uuid(out), org.bukkit.entity.EntityType.LIGHTNING_BOLT);
    }

    // ----- Spawning

    /** Spawns an entity of a type as {@code /summon} does, turned as the location. */
    private Entity spawnType(Location loc, org.bukkit.entity.EntityType type) {
        return spawnType(loc, type, "");
    }

    /** Spawns an entity as {@code /summon} does, with its data as SNBT (empty for none). */
    Entity spawnType(Location loc, org.bukkit.entity.EntityType type, String nbt) {
        if (type == null || !type.isSpawnable() || type == org.bukkit.entity.EntityType.PLAYER) {
            throw new IllegalArgumentException("Cannot spawn an entity of type " + type);
        }
        Spawned spawned = spawnNow(loc, type, nbt, null, 0);
        if (spawned.status != SoulCore.STATUS_OK && WorldEvents.spawnCancelled()) {
            // Paper: a spawn a listener cancelled still returns the entity, never added (isValid false).
            return VWorldGaps.Unspawned.create(
                    (VWorld) this, type, loc, nbt.isEmpty() ? java.util.Map.of() : Snbt.compound(nbt));
        }
        Ctx.check(spawned.status, "World.spawn " + type.getKey());
        // watched at once: its chunk may be hidden before the plugin reads it
        Entity entity = Facades.watch(VEntity.create((VWorld) this, spawned.uuid, type));
        if (entity instanceof VEntity v) {
            Location at = loc.clone();
            at.setWorld((VWorld) this);
            v.spawned(at, nbt.isEmpty() ? Map.of() : Snbt.compound(nbt));
        }
        return entity;
    }

    record DropSource(VPlayer player, int slot, String expected, int count) {}

    /** Adds an entity made outside the world; the server's status (OK once it is in the world). */
    int addDraft(Location loc, Entity entity, String nbt, DropSource source, long prepared) {
        Spawned spawned = spawnNow(loc, entity.getType(), nbt, source, prepared);
        if (spawned.status != SoulCore.STATUS_OK) return spawned.status;
        if (!entity.getUniqueId().equals(spawned.uuid)) {
            Ctx.check(
                    SoulEntities.remove(Ctx.current(), Native.scratch().uuid(spawned.uuid)),
                    "Discard mismatched spawn");
            throw new IllegalStateException("Spawn returned a different UUID");
        }
        return SoulCore.STATUS_OK;
    }

    private Spawned spawnNow(
            Location loc, org.bukkit.entity.EntityType type, String nbt, DropSource source, long prepared) {
        PaperRefusals.ENTITY_ADD.check();
        int kind = Api.key(type.getKey().toString());
        WorldEvents.spawnStarts();
        Boolean outer = WorldEvents.PLUGIN_SPAWN.get();
        WorldEvents.PLUGIN_SPAWN.set(true);
        try {
            return spawnNative(loc, kind, nbt, source, prepared);
        } finally {
            if (outer == null) WorldEvents.PLUGIN_SPAWN.remove();
            else WorldEvents.PLUGIN_SPAWN.set(outer);
        }
    }

    <T extends Entity> T configured(
            Location at,
            org.bukkit.entity.EntityType type,
            Map<String, Object> data,
            Class<? extends T> api,
            java.util.function.Consumer<? super T> init,
            DropSource source) {
        Location target = at.clone();
        target.setWorld((VWorld) this);
        T entity = api.cast(VWorldGaps.Unspawned.create((VWorld) this, type, target, data));
        var state = VWorldGaps.Unspawned.state(entity);
        state.busy = true;
        state.source = source;
        try {
            if (data.isEmpty() && source == null) state.prepare(entity, target);
            init.accept(entity);
            if (state.removed) return source == null ? entity : null;
            if (VWorldGaps.Unspawned.insert(entity, null, this, state) != null) return entity;
            if (WorldEvents.spawnCancelled()
                    || state.refused != SoulCore.STATUS_OK && VWorldGaps.Unspawned.taken(entity, this)) {
                return source == null ? entity : null;
            }
            throw new IllegalStateException("Could not spawn " + type + ": " + state.why);
        } finally {
            if (source != null || state.prepared != 0) state.discard();
            state.busy = false;
        }
    }

    /** A spawn's status and, when it succeeded, the entity's UUID. */
    private record Spawned(int status, UUID uuid) {}

    /** Spawns an entity of a kind with its data as SNBT. */
    private Spawned spawnNative(Location loc, int kind, String nbt, DropSource source, long prepared) {
        var s = Native.scratch();
        MemorySegment spec = s.alloc(SoulEntities.SpawnSpec.SIZE);
        spec.set(JAVA_INT, SoulEntities.SpawnSpec.size, (int) SoulEntities.SpawnSpec.SIZE);
        spec.set(JAVA_INT, SoulEntities.SpawnSpec.kind, kind);
        spec.set(JAVA_DOUBLE, SoulEntities.SpawnSpec.pos + SoulCore.Vec3.x, loc.getX());
        spec.set(JAVA_DOUBLE, SoulEntities.SpawnSpec.pos + SoulCore.Vec3.y, loc.getY());
        spec.set(JAVA_DOUBLE, SoulEntities.SpawnSpec.pos + SoulCore.Vec3.z, loc.getZ());
        spec.set(JAVA_FLOAT, SoulEntities.SpawnSpec.yaw, loc.getYaw());
        spec.set(JAVA_FLOAT, SoulEntities.SpawnSpec.pitch, loc.getPitch());
        MemorySegment.copy(s.str(nbt), 0, spec, SoulEntities.SpawnSpec.nbt, SoulCore.Str.SIZE);
        MemorySegment out = s.alloc(SoulCore.Uuid.SIZE);
        int status;
        if (prepared != 0) {
            status = SoulEntities.spawn_prepared(Ctx.current(), nativeWorld(), prepared, spec, out);
        } else if (source == null) {
            status = SoulEntities.spawn(Ctx.current(), nativeWorld(), spec, out);
        } else {
            ((VEntity) source.player).checkSession();
            long expected = Api.inventoryStack(source.expected);
            try {
                status = SoulEntities.drop_slot(
                        Ctx.current(),
                        s.uuid(source.player.getUniqueId()),
                        source.slot,
                        expected,
                        source.count,
                        spec,
                        out);
            } finally {
                Api.release(expected);
            }
        }
        return new Spawned(status, status == SoulCore.STATUS_OK ? Native.uuid(out) : null);
    }

    /** Entity data as SNBT with its {@code UUID} set (as {@code /summon} takes it). */
    static String withUuid(String nbt, UUID uuid) {
        Map<String, Object> data = new java.util.LinkedHashMap<>();
        data.put("UUID", VEntityKinds.uuidNbt(uuid));
        if (nbt != null && !nbt.isBlank()) {
            Map<String, Object> supplied = VEntityKinds.compound(nbt);
            supplied.remove("UUID");
            data.putAll(supplied);
        }
        return Snbt.write(data);
    }

    /** The type Paper spawns for a class several types share; other shared classes have one type. */
    private static final Map<Class<?>, org.bukkit.entity.EntityType> SHARED = Map.of(
            org.bukkit.entity.AbstractHorse.class, org.bukkit.entity.EntityType.HORSE,
            org.bukkit.entity.AbstractCubeMob.class, org.bukkit.entity.EntityType.SLIME,
            org.bukkit.entity.Fireball.class, org.bukkit.entity.EntityType.FIREBALL,
            org.bukkit.entity.SizedFireball.class, org.bukkit.entity.EntityType.FIREBALL,
            org.bukkit.entity.ThrownPotion.class, org.bukkit.entity.EntityType.SPLASH_POTION,
            org.bukkit.entity.Minecart.class, org.bukkit.entity.EntityType.MINECART);

    static org.bukkit.entity.EntityType typeOf(Class<?> clazz) {
        org.bukkit.entity.EntityType fallback = SHARED.get(clazz);
        for (org.bukkit.entity.EntityType t : org.bukkit.entity.EntityType.values()) {
            Class<?> c = t.getEntityClass();
            if (c == clazz) {
                return t;
            }
            if (fallback == null
                    && c != null
                    && t.isSpawnable()
                    && clazz.isAssignableFrom(c)
                    && clazz != Entity.class
                    && clazz != org.bukkit.entity.LivingEntity.class) {
                fallback = t;
            }
        }
        return fallback;
    }

    private <T extends Entity> T spawnClass(
            Location loc, Class<T> clazz, java.util.function.Consumer<? super T> function) {
        if (loc == null || clazz == null) {
            throw new IllegalArgumentException("Location and entity class cannot be null");
        }
        org.bukkit.entity.EntityType type = typeOf(clazz);
        if (type == null || !type.isSpawnable() || type == org.bukkit.entity.EntityType.PLAYER) {
            throw new IllegalArgumentException("Cannot spawn an entity for " + clazz.getName());
        }
        return function == null
                ? clazz.cast(spawnType(loc, type))
                : configured(loc, type, Map.of(), clazz, function, null);
    }

    @Override
    public Entity spawnEntity(Location loc, org.bukkit.entity.EntityType type, boolean randomizeData) {
        return spawnType(loc, type);
    }

    @Override
    public <T extends Entity> T spawn(
            Location location,
            Class<T> clazz,
            java.util.function.Consumer<? super T> function,
            org.bukkit.event.entity.CreatureSpawnEvent.SpawnReason reason) {
        return spawnClass(location, clazz, function);
    }

    @Override
    public <T extends Entity> T spawn(
            Location location, Class<T> clazz, boolean randomizeData, java.util.function.Consumer<? super T> function) {
        return spawnClass(location, clazz, function);
    }

    @Override
    public <T extends org.bukkit.entity.LivingEntity> T spawn(
            Location location,
            Class<T> clazz,
            org.bukkit.event.entity.CreatureSpawnEvent.SpawnReason reason,
            boolean randomizeData,
            java.util.function.Consumer<? super T> function) {
        return spawnClass(location, clazz, function);
    }

    private boolean explode(
            double x, double y, double z, float power, boolean fire, boolean breakBlocks, Entity source) {
        // Paper: a source other than TNT takes blocks as a mob does.
        boolean breaks = breakBlocks
                && (source == null
                        || source instanceof org.bukkit.entity.TNTPrimed
                        || source instanceof org.bukkit.entity.minecart.ExplosiveMinecart
                        || !Boolean.FALSE.equals(getGameRuleValue(org.bukkit.GameRules.MOB_GRIEFING)));
        return ExplodeEvents.uncancelled(() -> explodeNow(x, y, z, power, fire, breaks, source));
    }

    private boolean explodeNow(
            double x, double y, double z, float power, boolean fire, boolean breakBlocks, Entity source) {
        var s = Native.scratch();
        MemorySegment spec = s.alloc(SoulWorlds.ExplosionSpec.SIZE);
        spec.set(JAVA_INT, SoulWorlds.ExplosionSpec.size, (int) SoulWorlds.ExplosionSpec.SIZE);
        spec.set(JAVA_DOUBLE, SoulWorlds.ExplosionSpec.center + SoulCore.Vec3.x, x);
        spec.set(JAVA_DOUBLE, SoulWorlds.ExplosionSpec.center + SoulCore.Vec3.y, y);
        spec.set(JAVA_DOUBLE, SoulWorlds.ExplosionSpec.center + SoulCore.Vec3.z, z);
        spec.set(JAVA_FLOAT, SoulWorlds.ExplosionSpec.radius, power);
        spec.set(
                JAVA_INT,
                SoulWorlds.ExplosionSpec.flags,
                (breakBlocks ? SoulWorlds.EXPLODE_FLAG_BREAK_BLOCKS : 0) | (fire ? SoulWorlds.EXPLODE_FLAG_FIRE : 0));
        MemorySegment.copy(
                s.uuid(source == null ? new UUID(0, 0) : source.getUniqueId()),
                0,
                spec,
                SoulWorlds.ExplosionSpec.source,
                SoulCore.Uuid.SIZE);
        return SoulWorlds.explode(Ctx.current(), nativeWorld(), spec) == SoulCore.STATUS_OK;
    }

    @Override
    public boolean createExplosion(
            double x, double y, double z, float power, boolean setFire, boolean breakBlocks, Entity source) {
        return explode(x, y, z, power, setFire, breakBlocks, source);
    }

    @Override
    public boolean createExplosion(Location loc, float power, boolean setFire, boolean breakBlocks, Entity source) {
        return explode(loc.getX(), loc.getY(), loc.getZ(), power, setFire, breakBlocks, source);
    }

    @Override
    public boolean createExplosion(
            Entity source,
            Location loc,
            float power,
            boolean setFire,
            boolean breakBlocks,
            boolean excludeSourceFromDamage) {
        return explode(loc.getX(), loc.getY(), loc.getZ(), power, setFire, breakBlocks, source);
    }

    /**
     * A ray through the blocks: their collision shapes, with {@code ignorePassableBlocks} off
     * their outline shapes (also blocks without collision, such as grass); with {@code ALWAYS}
     * also fluids, with {@code SOURCE_ONLY} fluid sources. Blocks {@code canCollide} refuses
     * are passed through.
     */
    @Override
    public org.bukkit.util.RayTraceResult rayTraceBlocks(
            io.papermc.paper.math.Position start,
            org.bukkit.util.Vector direction,
            double maxDistance,
            org.bukkit.FluidCollisionMode fluidCollisionMode,
            boolean ignorePassableBlocks,
            java.util.function.Predicate<? super Block> canCollide) {
        if (direction.lengthSquared() <= 0) {
            throw new IllegalArgumentException(
                    "Direction's magnitude (" + direction.length() + ") need to be greater than 0");
        }
        if (maxDistance <= 0) {
            return null;
        }
        org.bukkit.util.Vector dir = direction.clone().normalize();
        int flags = SoulWorlds.RAYTRACE_FLAG_BLOCKS | (ignorePassableBlocks ? 0 : SoulWorlds.RAYTRACE_FLAG_OUTLINE);
        if (fluidCollisionMode == org.bukkit.FluidCollisionMode.ALWAYS) {
            flags |= SoulWorlds.RAYTRACE_FLAG_FLUIDS;
        } else if (fluidCollisionMode == org.bukkit.FluidCollisionMode.SOURCE_ONLY) {
            flags |= SoulWorlds.RAYTRACE_FLAG_FLUIDS | SoulWorlds.RAYTRACE_FLAG_SOURCE_FLUIDS;
        }
        double x = start.x();
        double y = start.y();
        double z = start.z();
        double left = maxDistance;
        // Each refused block is left at its far side and the ray goes on from there.
        for (int i = 0; i < 4096 && left > 0; i++) {
            // The server traces at most RAY_SEGMENT blocks at once; a longer ray goes on in pieces
            // while it stays in loaded chunks (as Paper's, which misses where they end).
            double length = Math.min(left, RAY_SEGMENT);
            org.bukkit.util.RayTraceResult hit = rayTraceOnce(x, y, z, dir, length, flags);
            if (hit == null && left > length) {
                x += dir.getX() * length;
                y += dir.getY() * length;
                z += dir.getZ() * length;
                left -= length;
                if (!isChunkLoaded((int) Math.floor(x) >> 4, (int) Math.floor(z) >> 4)) {
                    return null;
                }
                continue;
            }
            if (hit == null || canCollide == null || canCollide.test(hit.getHitBlock())) {
                return hit;
            }
            Block b = hit.getHitBlock();
            double exit = cellExit(x, y, z, dir, b.getX(), b.getY(), b.getZ());
            double step = (exit == Double.MAX_VALUE ? 1.0e-3 : exit) + 1.0e-7;
            x += dir.getX() * step;
            y += dir.getY() * step;
            z += dir.getZ() * step;
            left -= step;
        }
        return null;
    }

    /** The longest ray the server traces in one call. */
    private static final double RAY_SEGMENT = 1024.0;

    /** How far along {@code dir} (normalized) from the point the ray leaves the block cell at {@code bx, by, bz}. */
    static double cellExit(double x, double y, double z, org.bukkit.util.Vector dir, int bx, int by, int bz) {
        double t = Double.MAX_VALUE;
        t = Math.min(t, axisExit(x, dir.getX(), bx));
        t = Math.min(t, axisExit(y, dir.getY(), by));
        t = Math.min(t, axisExit(z, dir.getZ(), bz));
        return t;
    }

    private static double axisExit(double p, double d, int b) {
        double t = d > 0 ? (b + 1 - p) / d : d < 0 ? (b - p) / d : Double.MAX_VALUE;
        // A hit outside its cell (a fence's top) may be past the plane already.
        return t > 0 ? t : Double.MAX_VALUE;
    }

    /** One ray of the host from a point along a normalized direction. */
    private org.bukkit.util.RayTraceResult rayTraceOnce(
            double x, double y, double z, org.bukkit.util.Vector dir, double length, int flags) {
        var s = Native.scratch();
        MemorySegment ray = s.alloc(SoulWorlds.RaySpec.SIZE);
        ray.fill((byte) 0);
        ray.set(JAVA_INT, SoulWorlds.RaySpec.size, (int) SoulWorlds.RaySpec.SIZE);
        ray.set(JAVA_DOUBLE, SoulWorlds.RaySpec.from + SoulCore.Vec3.x, x);
        ray.set(JAVA_DOUBLE, SoulWorlds.RaySpec.from + SoulCore.Vec3.y, y);
        ray.set(JAVA_DOUBLE, SoulWorlds.RaySpec.from + SoulCore.Vec3.z, z);
        ray.set(JAVA_DOUBLE, SoulWorlds.RaySpec.to + SoulCore.Vec3.x, x + dir.getX() * length);
        ray.set(JAVA_DOUBLE, SoulWorlds.RaySpec.to + SoulCore.Vec3.y, y + dir.getY() * length);
        ray.set(JAVA_DOUBLE, SoulWorlds.RaySpec.to + SoulCore.Vec3.z, z + dir.getZ() * length);
        ray.set(JAVA_INT, SoulWorlds.RaySpec.flags, flags);
        MemorySegment hit = s.alloc(SoulWorlds.RayHit.SIZE);
        hit.set(JAVA_INT, SoulWorlds.RayHit.size, (int) SoulWorlds.RayHit.SIZE);
        Ctx.check(SoulWorlds.raytrace(Ctx.current(), nativeWorld(), ray, hit), "World.rayTraceBlocks");
        if (hit.get(JAVA_INT, SoulWorlds.RayHit.kind) != SoulWorlds.RAY_HIT_BLOCK) {
            return null;
        }
        org.bukkit.util.Vector point = new org.bukkit.util.Vector(
                hit.get(JAVA_DOUBLE, SoulWorlds.RayHit.pos + SoulCore.Vec3.x),
                hit.get(JAVA_DOUBLE, SoulWorlds.RayHit.pos + SoulCore.Vec3.y),
                hit.get(JAVA_DOUBLE, SoulWorlds.RayHit.pos + SoulCore.Vec3.z));
        Block block = getBlockAt(
                hit.get(JAVA_INT, SoulWorlds.RayHit.block + SoulCore.BlockPos.x),
                hit.get(JAVA_INT, SoulWorlds.RayHit.block + SoulCore.BlockPos.y),
                hit.get(JAVA_INT, SoulWorlds.RayHit.block + SoulCore.BlockPos.z));
        org.bukkit.block.BlockFace face = switch (hit.get(JAVA_INT, SoulWorlds.RayHit.face)) {
            case 0 -> org.bukkit.block.BlockFace.DOWN;
            case 1 -> org.bukkit.block.BlockFace.UP;
            case 2 -> org.bukkit.block.BlockFace.NORTH;
            case 3 -> org.bukkit.block.BlockFace.SOUTH;
            case 4 -> org.bukkit.block.BlockFace.WEST;
            default -> org.bukkit.block.BlockFace.EAST;
        };
        return new org.bukkit.util.RayTraceResult(point, block, face);
    }

    // ----- Items, falling blocks and arrows

    /** An item entity as Vanilla drops one: a little upward motion and the drop's pickup delay. */
    org.bukkit.entity.Item drop(
            Location at,
            org.bukkit.inventory.ItemStack item,
            java.util.function.Consumer<? super org.bukkit.entity.Item> function,
            DropSource source) {
        if (item == null || item.isEmpty()) {
            throw new IllegalArgumentException("Cannot drop an empty item");
        }
        java.util.Random random = java.util.concurrent.ThreadLocalRandom.current();
        Map<String, Object> nbt = new java.util.LinkedHashMap<>();
        nbt.put("Item", VTileState.itemNbt(item));
        nbt.put("PickupDelay", (short) 10);
        nbt.put("Motion", List.of(random.nextDouble() * 0.2 - 0.1, 0.2, random.nextDouble() * 0.2 - 0.1));
        // Vanilla's item entity starts with a random yaw, whatever the location's
        Location turned = at.clone();
        turned.setYaw(random.nextFloat() * 360);
        return function == null
                ? (org.bukkit.entity.Item) spawnType(turned, org.bukkit.entity.EntityType.ITEM, Snbt.write(nbt))
                : configured(
                        turned, org.bukkit.entity.EntityType.ITEM, nbt, org.bukkit.entity.Item.class, function, source);
    }

    @Override
    public org.bukkit.entity.Item dropItem(
            Location location,
            org.bukkit.inventory.ItemStack item,
            java.util.function.Consumer<? super org.bukkit.entity.Item> function) {
        return drop(location, item, function, null);
    }

    /** Drops an item at a random place within the block of {@code location}. */
    @Override
    public org.bukkit.entity.Item dropItemNaturally(
            Location location,
            org.bukkit.inventory.ItemStack item,
            java.util.function.Consumer<? super org.bukkit.entity.Item> function) {
        java.util.Random random = java.util.concurrent.ThreadLocalRandom.current();
        Location at = location.clone()
                .add(
                        random.nextDouble() * 0.5 - 0.25,
                        random.nextDouble() * 0.5 - 0.25,
                        random.nextDouble() * 0.5 - 0.25);
        return drop(at, item, function, null);
    }

    @Override
    public org.bukkit.entity.FallingBlock spawnFallingBlock(Location location, org.bukkit.block.data.BlockData data) {
        if (location == null || data == null) {
            throw new IllegalArgumentException("Location and block data cannot be null");
        }
        Map<String, Object> nbt = new java.util.LinkedHashMap<>();
        nbt.put("BlockState", VEntityKinds.blockDataNbt(data));
        nbt.put("Time", 1);
        return (org.bukkit.entity.FallingBlock)
                spawnType(location, org.bukkit.entity.EntityType.FALLING_BLOCK, Snbt.write(nbt));
    }

    @Override
    @SuppressWarnings("deprecation")
    public org.bukkit.entity.FallingBlock spawnFallingBlock(Location location, org.bukkit.material.MaterialData data) {
        return spawnFallingBlock(location, data.getItemType(), data.getData());
    }

    @Override
    @SuppressWarnings("deprecation")
    public org.bukkit.entity.FallingBlock spawnFallingBlock(
            Location location, org.bukkit.Material material, byte data) {
        org.bukkit.block.data.BlockData block = material == null ? null : LegacyMaterials.blockData(material, data);
        if (block == null) {
            throw new IllegalArgumentException("Material must be a block, was " + material);
        }
        return spawnFallingBlock(location, block);
    }

    /** An arrow shot as Vanilla shoots projectiles: the direction with a random spread, times the speed. */
    // IdentityBinaryExpression: two draws of the random source (Vanilla's triangular spread), not one value twice.
    @SuppressWarnings("IdentityBinaryExpression")
    @Override
    public <T extends org.bukkit.entity.AbstractArrow> T spawnArrow(
            Location location, org.bukkit.util.Vector direction, float speed, float spread, Class<T> clazz) {
        if (location == null || direction == null || clazz == null) {
            throw new IllegalArgumentException("Location, direction and arrow class cannot be null");
        }
        // as Paper: a spectral arrow or a trident when asked for one, otherwise a plain arrow
        Class<? extends org.bukkit.entity.AbstractArrow> kind =
                org.bukkit.entity.SpectralArrow.class.isAssignableFrom(clazz)
                        ? org.bukkit.entity.SpectralArrow.class
                        : org.bukkit.entity.Trident.class.isAssignableFrom(clazz)
                                ? org.bukkit.entity.Trident.class
                                : org.bukkit.entity.Arrow.class;
        java.util.Random random = java.util.concurrent.ThreadLocalRandom.current();
        double deviation = 0.0172275 * spread;
        // Vanilla's Vec3.normalize: a direction shorter than 1.0E-5 is none
        double length = direction.length();
        org.bukkit.util.Vector motion = (length < 1.0E-5F
                        ? new org.bukkit.util.Vector()
                        : new org.bukkit.util.Vector(
                                direction.getX() / length, direction.getY() / length, direction.getZ() / length))
                .add(new org.bukkit.util.Vector(
                        deviation * (random.nextDouble() - random.nextDouble()),
                        deviation * (random.nextDouble() - random.nextDouble()),
                        deviation * (random.nextDouble() - random.nextDouble())))
                .multiply(speed);
        motion.checkFinite();
        double horizontal = Math.sqrt(motion.getX() * motion.getX() + motion.getZ() * motion.getZ());
        Location at = location.clone();
        at.setYaw((float) Math.toDegrees(Math.atan2(motion.getX(), motion.getZ())));
        at.setPitch((float) Math.toDegrees(Math.atan2(motion.getY(), horizontal)));
        @SuppressWarnings("unchecked")
        T arrow = (T) spawnType(
                at, typeOf(kind), Snbt.write(Map.of("Motion", List.of(motion.getX(), motion.getY(), motion.getZ()))));
        return arrow;
    }

    // ----- Ray traces

    /**
     * The nearest entity whose box (grown by {@code raySize}) the ray hits; entities the filter
     * leaves out and spectators are skipped.
     */
    @Override
    public org.bukkit.util.RayTraceResult rayTraceEntities(
            io.papermc.paper.math.Position start,
            org.bukkit.util.Vector direction,
            double maxDistance,
            double raySize,
            java.util.function.Predicate<? super Entity> filter) {
        PaperRefusals.NEARBY_ENTITIES.check();
        return hitEntity(start, direction, maxDistance, raySize, filter);
    }

    /** {@link #rayTraceEntities} for an entity's line of sight, which Paper searches on any thread. */
    org.bukkit.util.RayTraceResult hitEntity(
            io.papermc.paper.math.Position start,
            org.bukkit.util.Vector direction,
            double maxDistance,
            double raySize,
            java.util.function.Predicate<? super Entity> filter) {
        if (maxDistance < 0 || direction.lengthSquared() == 0) {
            return null;
        }
        org.bukkit.util.Vector from = new org.bukkit.util.Vector(start.x(), start.y(), start.z());
        org.bukkit.util.Vector dir = direction.clone().normalize();
        org.bukkit.util.BoundingBox area = org.bukkit.util.BoundingBox.of(
                        from, from.clone().add(dir.clone().multiply(maxDistance)))
                .expand(raySize);
        org.bukkit.util.RayTraceResult best = null;
        double bestDistance = Double.MAX_VALUE;
        for (Entity e : ((VWorld) this).entitiesIn(area, null)) {
            if ((filter != null && !filter.test(e))
                    || (e instanceof Player p && p.getGameMode() == org.bukkit.GameMode.SPECTATOR)) {
                continue;
            }
            org.bukkit.util.RayTraceResult hit =
                    e.getBoundingBox().expand(raySize).rayTrace(from, dir, maxDistance);
            if (hit != null) {
                double d = hit.getHitPosition().distanceSquared(from);
                if (d < bestDistance) {
                    bestDistance = d;
                    best = new org.bukkit.util.RayTraceResult(hit.getHitPosition(), e, hit.getHitBlockFace());
                }
            }
        }
        return best;
    }

    /** Blocks first, then the entities in front of the block that was hit. */
    @Override
    public org.bukkit.util.RayTraceResult rayTrace(
            io.papermc.paper.math.Position start,
            org.bukkit.util.Vector direction,
            double maxDistance,
            org.bukkit.FluidCollisionMode fluidCollisionMode,
            boolean ignorePassableBlocks,
            double raySize,
            java.util.function.Predicate<? super Entity> filter,
            java.util.function.Predicate<? super Block> canCollide) {
        org.bukkit.util.RayTraceResult blocks =
                rayTraceBlocks(start, direction, maxDistance, fluidCollisionMode, ignorePassableBlocks, canCollide);
        double entityDistance = maxDistance;
        org.bukkit.util.Vector from = new org.bukkit.util.Vector(start.x(), start.y(), start.z());
        if (blocks != null) {
            entityDistance = blocks.getHitPosition().distance(from);
        }
        org.bukkit.util.RayTraceResult entities = rayTraceEntities(start, direction, entityDistance, raySize, filter);
        return entities != null ? entities : blocks;
    }

    @Override
    public org.bukkit.util.RayTraceResult rayTrace(
            java.util.function.Consumer<io.papermc.paper.raytracing.PositionedRayTraceConfigurationBuilder> configure) {
        RayTraceConfig c = new RayTraceConfig();
        configure.accept(c);
        if (c.start == null || c.direction == null || c.maxDistance < 0) {
            throw new IllegalArgumentException("A ray trace needs a start, a direction and a maximum distance");
        }
        io.papermc.paper.math.Position start = io.papermc.paper.math.Position.fine(c.start);
        boolean blocks = c.targets.contains(io.papermc.paper.raytracing.RayTraceTarget.BLOCK);
        boolean entities = c.targets.contains(io.papermc.paper.raytracing.RayTraceTarget.ENTITY);
        if (blocks && entities) {
            return rayTrace(
                    start,
                    c.direction,
                    c.maxDistance,
                    c.fluid,
                    c.ignorePassable,
                    c.raySize,
                    c.entityFilter,
                    c.blockFilter);
        }
        if (blocks) {
            return rayTraceBlocks(start, c.direction, c.maxDistance, c.fluid, c.ignorePassable, c.blockFilter);
        }
        return entities ? rayTraceEntities(start, c.direction, c.maxDistance, c.raySize, c.entityFilter) : null;
    }

    /** Paper's ray trace settings. */
    private static final class RayTraceConfig
            implements io.papermc.paper.raytracing.PositionedRayTraceConfigurationBuilder {
        Location start;
        org.bukkit.util.Vector direction;
        double maxDistance = -1;
        org.bukkit.FluidCollisionMode fluid = org.bukkit.FluidCollisionMode.NEVER;
        boolean ignorePassable;
        double raySize;
        java.util.function.Predicate<? super Entity> entityFilter;
        java.util.function.Predicate<? super Block> blockFilter;
        java.util.Set<io.papermc.paper.raytracing.RayTraceTarget> targets =
                java.util.EnumSet.allOf(io.papermc.paper.raytracing.RayTraceTarget.class);

        @Override
        public RayTraceConfig start(Location l) {
            start = l.clone();
            return this;
        }

        @Override
        public RayTraceConfig direction(org.bukkit.util.Vector v) {
            direction = v.clone();
            return this;
        }

        @Override
        public RayTraceConfig maxDistance(double d) {
            maxDistance = d;
            return this;
        }

        @Override
        public RayTraceConfig fluidCollisionMode(org.bukkit.FluidCollisionMode m) {
            fluid = m;
            return this;
        }

        /** Vanilla's ray traces collide with collision shapes; another mode is not available. */
        @Override
        public RayTraceConfig blockCollisionMode(io.papermc.paper.raytracing.BlockCollisionMode m) {
            if (m != io.papermc.paper.raytracing.BlockCollisionMode.COLLIDER) {
                throw new UnsupportedOperationException(
                        "Open Bukkit Layer: block collision mode " + m + " is not implemented yet");
            }
            return this;
        }

        @Override
        public RayTraceConfig ignorePassableBlocks(boolean b) {
            ignorePassable = b;
            return this;
        }

        @Override
        public RayTraceConfig raySize(double d) {
            raySize = d;
            return this;
        }

        @Override
        public RayTraceConfig entityFilter(java.util.function.Predicate<? super Entity> p) {
            entityFilter = p;
            return this;
        }

        @Override
        public RayTraceConfig blockFilter(java.util.function.Predicate<? super Block> p) {
            blockFilter = p;
            return this;
        }

        @Override
        public RayTraceConfig targets(
                io.papermc.paper.raytracing.RayTraceTarget first, io.papermc.paper.raytracing.RayTraceTarget... more) {
            targets = java.util.EnumSet.of(first, more);
            return this;
        }
    }

    // ----- Sounds of an entity

    /** A sound at a place for the players of this world in its range. */
    abstract void sound(String key, int source, double x, double y, double z, float volume, float pitch, long seed);

    @Override
    public void playSound(net.kyori.adventure.sound.Sound sound, net.kyori.adventure.sound.Sound.Emitter emitter) {
        PaperRefusals.PLAY_SOUND.check();
        if (emitter instanceof Entity entity) {
            Location at = entity.getLocation();
            // in range of the entity, as on Paper; for a server without the call at its place
            if (SoulWorlds.hostMinor() < 39
                    || !NativeBatch.entitySound(
                            (VWorld) this,
                            entity.getEntityId(),
                            VPlayer.soundSpec(
                                    Native.scratch(),
                                    sound.name().asString(),
                                    sound.source().ordinal(),
                                    at.getX(),
                                    at.getY(),
                                    at.getZ(),
                                    sound.volume(),
                                    sound.pitch(),
                                    VPlayer.seed(sound)))) {
                playSound(sound, at.getX(), at.getY(), at.getZ());
            }
        } else if (emitter == net.kyori.adventure.sound.Sound.Emitter.self()) {
            for (Player p : getPlayers()) p.playSound(sound, emitter);
        } else {
            throw VPlayer.noEmitter(emitter);
        }
    }

    /** A sound that moves along with an entity of this world, for the players that track it and itself. */
    private void soundOf(
            Entity entity, String key, org.bukkit.SoundCategory category, float volume, float pitch, long seed) {
        int source = VPlayer.source(category);
        if (SoulPlayers.hostMinor() < 40) {
            Location at = entity.getLocation();
            sound(key, source, at.getX(), at.getY(), at.getZ(), volume, pitch, seed);
            return;
        }
        for (Player p : entity.getTrackedBy()) ((VPlayer) p).soundOf(entity, key, source, volume, pitch, seed);
        if (entity instanceof VPlayer self) self.soundOf(self, key, source, volume, pitch, seed);
    }

    @Override
    public void playSound(
            Entity entity,
            org.bukkit.Sound sound,
            org.bukkit.SoundCategory category,
            float volume,
            float pitch,
            long seed) {
        PaperRefusals.PLAY_SOUND.check();
        if (entity != null && sound != null && category != null && entity.getWorld() == this) {
            soundOf(entity, VPlayer.soundKey(sound), category, volume, pitch, seed);
        }
    }

    @Override
    public void playSound(
            Entity entity, org.bukkit.Sound sound, org.bukkit.SoundCategory category, float volume, float pitch) {
        PaperRefusals.PLAY_SOUND.check();
        playSound(
                entity,
                sound,
                category,
                volume,
                pitch,
                java.util.concurrent.ThreadLocalRandom.current().nextLong());
    }

    @Override
    public void playSound(
            Entity entity, String sound, org.bukkit.SoundCategory category, float volume, float pitch, long seed) {
        PaperRefusals.PLAY_SOUND.check();
        if (entity != null && sound != null && category != null && entity.getWorld() == this) {
            soundOf(entity, IdentifierException.check(sound), category, volume, pitch, seed);
        }
    }

    @Override
    public void playSound(Entity entity, String sound, org.bukkit.SoundCategory category, float volume, float pitch) {
        PaperRefusals.PLAY_SOUND.check();
        playSound(
                entity,
                sound,
                category,
                volume,
                pitch,
                java.util.concurrent.ThreadLocalRandom.current().nextLong());
    }
}

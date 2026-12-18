// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.JAVA_DOUBLE;

import java.lang.foreign.MemorySegment;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.bukkit.Location;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.openbukkit.abi.*;
import org.openbukkit.jvm.Native;

/**
 * What every layer entity answers on top of {@link VEntityBase} ({@link VEntity}): its flags
 * (fire, gravity, silence, invulnerability, visibility), teleports and rotation, removal and
 * the data kept for it, vehicles and passengers, names, scoreboard tags and permissions.
 */
public abstract class VEntityCommon extends VEntityBase {
    protected VEntityCommon(VWorld world, UUID uuid) {
        super(world, uuid);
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

    @Override
    public org.bukkit.block.BlockFace getFacing() {
        // Vanilla's getMotionDirection: Direction.fromYRot, a minecart's turned clockwise (its opposite's when flipped)
        int turn =
                this instanceof org.bukkit.entity.Minecart ? (VEntityKinds.bool(this, "FlippedRotation") ? 3 : 1) : 0;
        return switch (Math.floorMod((int) Math.floor(getYaw() / 90.0 + 0.5) + turn, 4)) {
            case 0 -> org.bukkit.block.BlockFace.SOUTH;
            case 1 -> org.bukkit.block.BlockFace.WEST;
            case 2 -> org.bukkit.block.BlockFace.NORTH;
            default -> org.bukkit.block.BlockFace.EAST;
        };
    }

    @Override
    public org.bukkit.entity.Pose getPose() {
        int pose = (int) prop(SoulEntities.prop.POSE, -1);
        org.bukkit.entity.Pose[] poses = org.bukkit.entity.Pose.values();
        if (pose >= 0 && pose < poses.length) {
            return poses[pose];
        }
        return isSneaking() ? org.bukkit.entity.Pose.SNEAKING : org.bukkit.entity.Pose.STANDING;
    }

    /** Asleep in a bed: the entity's data has its {@code sleeping_pos} (living entities). */
    public boolean isSleeping() {
        return nbt().containsKey("sleeping_pos");
    }

    @Override
    public boolean isOnGround() {
        if (this instanceof VPlayer player && player.movedFrom != null && Ctx.mine()) {
            return player.movedOnGround;
        }
        return prop(SoulEntities.prop.ON_GROUND, 0) != 0;
    }

    @Override
    public boolean isSneaking() {
        return prop(SoulEntities.prop.SNEAKING, 0) != 0;
    }

    public boolean isSprinting() {
        return prop(SoulEntities.prop.SPRINTING, 0) != 0;
    }

    @Override
    public void setSneaking(boolean sneak) {
        setProp(SoulEntities.prop.SNEAKING, sneak ? 1 : 0, "Entity.setSneaking");
    }

    public void setSprinting(boolean sprinting) {
        setProp(SoulEntities.prop.SPRINTING, sprinting ? 1 : 0, "LivingEntity.setSprinting");
    }

    @Override
    public int getFireTicks() {
        return (int) prop(SoulEntities.prop.FIRE_TICKS, 0);
    }

    @Override
    public void setFireTicks(int ticks) {
        setProp(SoulEntities.prop.FIRE_TICKS, ticks, "Entity.setFireTicks");
    }

    @Override
    public int getMaxFireTicks() {
        // Vanilla's getFireImmuneTicks: 20 for players, 0 for every other entity.
        return this instanceof org.bukkit.entity.Player ? 20 : 0;
    }

    @Override
    public int getFreezeTicks() {
        return (int) prop(SoulEntities.prop.FREEZE_TICKS, 0);
    }

    @Override
    public void setFreezeTicks(int ticks) {
        if (ticks < 0) {
            throw new IllegalArgumentException("Freeze ticks cannot be less than 0");
        }
        setProp(SoulEntities.prop.FREEZE_TICKS, ticks, "Entity.setFreezeTicks");
    }

    @Override
    public int getMaxFreezeTicks() {
        return 140;
    }

    @Override
    public boolean isFrozen() {
        return getFreezeTicks() >= getMaxFreezeTicks();
    }

    @Override
    public boolean hasGravity() {
        return prop(SoulEntities.prop.NO_GRAVITY, 0) == 0;
    }

    @Override
    public void setGravity(boolean gravity) {
        setProp(SoulEntities.prop.NO_GRAVITY, gravity ? 0 : 1, "Entity.setGravity");
    }

    @Override
    public boolean isSilent() {
        return prop(SoulEntities.prop.SILENT, 0) != 0;
    }

    @Override
    public void setSilent(boolean silent) {
        setProp(SoulEntities.prop.SILENT, silent ? 1 : 0, "Entity.setSilent");
    }

    @Override
    public boolean isGlowing() {
        return prop(SoulEntities.prop.GLOWING, 0) != 0;
    }

    @Override
    public void setGlowing(boolean glowing) {
        setProp(SoulEntities.prop.GLOWING, glowing ? 1 : 0, "Entity.setGlowing");
    }

    @Override
    public void setInvulnerable(boolean invulnerable) {
        setProp(SoulEntities.prop.INVULNERABLE, invulnerable ? 1 : 0, "Entity.setInvulnerable");
    }

    @Override
    public boolean isInvulnerable() {
        Double kept = keptValue(SoulEntities.prop.INVULNERABLE);
        return kept != null ? kept != 0 : prop(SoulEntities.prop.INVULNERABLE, 0) != 0;
    }

    /**
     * Vanilla's base check ({@code Entity.isInvulnerableToBase}): a removed entity, the
     * invulnerable tag unless the source bypasses it or comes from a creative player, and fall
     * damage for the entity types immune to it. Fire immunity of entity types is not part of the
     * server's data for plugins and is left out.
     */
    @Override
    public boolean isInvulnerableTo(org.bukkit.damage.DamageSource source) {
        if (!isValid()) {
            return true;
        }
        org.bukkit.damage.DamageType type = source.getDamageType();
        if (isInvulnerable()
                && !org.bukkit.tag.DamageTypeTags.BYPASSES_INVULNERABILITY.isTagged(type)
                && !(source.getCausingEntity() instanceof org.bukkit.entity.HumanEntity h
                        && h.getGameMode() == org.bukkit.GameMode.CREATIVE)) {
            return true;
        }
        return org.bukkit.tag.DamageTypeTags.IS_FALL.isTagged(type)
                && org.bukkit.Tag.ENTITY_TYPES_FALL_DAMAGE_IMMUNE.isTagged(getType());
    }

    @Override
    public boolean isPersistent() {
        return prop(SoulEntities.prop.SAVED, 1) != 0;
    }

    /** Whether the entity is saved with its chunk (a mob's despawning is {@code setPersistenceRequired}). */
    @Override
    public void setPersistent(boolean persistent) {
        setProp(SoulEntities.prop.SAVED, persistent ? 1 : 0, "Entity.setPersistent");
    }

    @Override
    public boolean isCustomNameVisible() {
        return prop(SoulEntities.prop.CUSTOM_NAME_VISIBLE, 0) != 0;
    }

    @Override
    public void setCustomNameVisible(boolean flag) {
        setProp(SoulEntities.prop.CUSTOM_NAME_VISIBLE, flag ? 1 : 0, "Entity.setCustomNameVisible");
    }

    @Override
    public boolean isInvisible() {
        return prop(SoulEntities.prop.INVISIBLE, 0) != 0;
    }

    @Override
    public void setInvisible(boolean invisible) {
        setProp(SoulEntities.prop.INVISIBLE, invisible ? 1 : 0, "Entity.setInvisible");
        keep(KEPT_PERSISTENT_INVISIBLE, invisible ? 1 : 0);
    }

    @Override
    public int getTicksLived() {
        return (int) prop(SoulEntities.prop.TICKS_LIVED, 0);
    }

    @Override
    public void setTicksLived(int value) {
        if (value <= 0) {
            throw new IllegalArgumentException("Age value (" + value + ") must be positive");
        }
        setProp(SoulEntities.prop.TICKS_LIVED, value, "Entity.setTicksLived");
    }

    @Override
    public int getPortalCooldown() {
        return (int) prop(SoulEntities.prop.PORTAL_COOLDOWN, 0);
    }

    @Override
    public void setPortalCooldown(int cooldown) {
        // as Paper: any int (a negative cooldown counts as none)
        setProp(SoulEntities.prop.PORTAL_COOLDOWN, cooldown, "Entity.setPortalCooldown");
    }

    @Override
    public boolean isInLava() {
        return getLocation().getBlock().getType() == org.bukkit.Material.LAVA;
    }

    @Override
    public boolean isInWorld() {
        return isValid();
    }

    @Override
    public org.bukkit.event.entity.CreatureSpawnEvent.SpawnReason getEntitySpawnReason() {
        return VWorldGaps.Unspawned.isUnspawned(this)
                ? org.bukkit.event.entity.CreatureSpawnEvent.SpawnReason.DEFAULT
                : VEntityTraits.spawnReason(this);
    }

    /** Paper's: spawned by a monster spawner (trial spawners are not). */
    @Override
    public boolean fromMobSpawner() {
        return getEntitySpawnReason() == org.bukkit.event.entity.CreatureSpawnEvent.SpawnReason.SPAWNER;
    }

    /** Where the entity entered the world first (Paper's origin, saved with it); null for one the server did not see spawn. */
    @Override
    public Location getOrigin() {
        return VWorldGaps.Unspawned.isUnspawned(this) ? null : VEntityTraits.origin(this);
    }

    @Override
    public double getDefaultGravity() {
        if (removedData != null) {
            return kept(KEPT_DEFAULT_GRAVITY, 0);
        }
        return VEntityTraits.number(this, VEntityTraits.DEFAULT_GRAVITY, "Entity.getDefaultGravity");
    }

    @Override
    public boolean hasNoPhysics() {
        return VEntityTraits.flag(this, VEntityTraits.NO_PHYSICS, "Entity.hasNoPhysics");
    }

    @Override
    public void setNoPhysics(boolean noPhysics) {
        VEntityTraits.set(this, VEntityTraits.NO_PHYSICS, noPhysics, "Entity.setNoPhysics");
    }

    /** Paper's: the pose; {@code fixed} keeps the entity's own tick from changing it until a pose is set without. */
    @Override
    public void setPose(org.bukkit.entity.Pose pose, boolean fixed) {
        VEntityKinds.notNull(pose, "Pose");
        ApiEvents.pose(this, getPose(), pose);
        if (removedData != null) {
            // as Paper's removed entity: the pose reads back what was set
            keep(SoulEntities.prop.POSE, pose.ordinal());
        }
        VEntityTraits.set(this, VEntityTraits.POSE_FIXED, true, "Entity.setPose");
        setProp(SoulEntities.prop.POSE, pose.ordinal(), "Entity.setPose");
        if (!fixed) {
            VEntityTraits.set(this, VEntityTraits.POSE_FIXED, false, "Entity.setPose");
        }
    }

    /** Adds an entity a plugin created ({@code createEntity}) to the location's world; false once it is in one. */
    @Override
    public boolean spawnAt(Location location, org.bukkit.event.entity.CreatureSpawnEvent.SpawnReason reason) {
        // as Paper: a missing location, world or reason fails with a NullPointerException
        java.util.Objects.requireNonNull(location, "Location");
        java.util.Objects.requireNonNull(reason, "Spawn reason");
        java.util.Objects.requireNonNull(location.getWorld(), "Location has no world");
        return VWorldGaps.Unspawned.isUnspawned(this)
                && VWorldGaps.Unspawned.spawn(this, location, location.getWorld()) != null;
    }

    @Override
    public boolean isTicking() {
        if (!isValid()) return false;
        Location at = getLocation();
        return at.getWorld() instanceof VWorld world
                && VChunk.state(world, at.getBlockX() >> 4, at.getBlockZ() >> 4)
                        == SoulChunks.chunk_state.ENTITY_TICKING;
    }

    // ----- Motion, teleports, removal

    java.util.Map<String, Object> nbt() {
        return VEntityKinds.nbt(this);
    }

    static double number(Object o) {
        return o instanceof Number n ? n.doubleValue() : 0;
    }

    @Override
    public org.bukkit.util.Vector getVelocity() {
        if (Ctx.asyncTask()) return onOwner(this::getVelocity);
        checkSession();
        if (removedData == null && VEntityKinds.detached(this) == null && NativeProps.hasVelocity()) {
            var s = Native.scratch();
            MemorySegment out = s.alloc(SoulCore.Vec3.SIZE);
            Ctx.check(SoulEntities.velocity(Ctx.current(), s.uuid(uuid), out), "Entity.getVelocity");
            return new org.bukkit.util.Vector(
                    out.get(JAVA_DOUBLE, SoulCore.Vec3.x),
                    out.get(JAVA_DOUBLE, SoulCore.Vec3.y),
                    out.get(JAVA_DOUBLE, SoulCore.Vec3.z));
        }
        if (nbt().get("Motion") instanceof List<?> m && m.size() == 3) {
            return new org.bukkit.util.Vector(number(m.get(0)), number(m.get(1)), number(m.get(2)));
        }
        return new org.bukkit.util.Vector();
    }

    @Override
    public void setVelocity(org.bukkit.util.Vector velocity) {
        velocity.checkFinite();
        double x = velocity.getX();
        double y = velocity.getY();
        double z = velocity.getZ();
        if (removedData != null || VEntityKinds.detached(this) != null) {
            VEntityKinds.merge(this, "Motion", List.of(x, y, z));
            return;
        }
        write(
                () -> {
                    var s = Native.scratch();
                    return SoulEntities.set_velocity(Ctx.current(), s.uuid(uuid), s.vec3(x, y, z));
                },
                "Entity.setVelocity");
    }

    @Override
    public boolean teleport(Location location) {
        return teleport(location, org.bukkit.event.player.PlayerTeleportEvent.TeleportCause.PLUGIN);
    }

    @Override
    public boolean teleport(Location location, org.bukkit.event.player.PlayerTeleportEvent.TeleportCause cause) {
        if (location == null) {
            throw new IllegalArgumentException("location cannot be null");
        }
        Location to = location.clone();
        if (to.getWorld() == null) {
            to.setWorld(getWorld());
        }
        // as Paper: a vehicle with passengers stays (before any event)
        if (!getPassengers().isEmpty()) {
            return false;
        }
        // Paper's EntityTeleportEvent of a plugin's teleport.
        to = ApiEvents.teleport(this, to);
        if (to == null) {
            return false;
        }
        if (to.getWorld() == null) {
            to.setWorld(getWorld());
        }
        var s = Native.scratch();
        MemorySegment loc = EntityApi.location(s, to, worldId());
        return SoulEntities.teleport(Ctx.current(), s.uuid(uuid), loc) == SoulCore.status.OK;
    }

    @Override
    public boolean teleport(Entity destination) {
        return teleport(destination.getLocation());
    }

    /** A player moves on the global owner once the destination chunk is loaded, also to another world. */
    @Override
    public java.util.concurrent.CompletableFuture<Boolean> teleportAsync(
            Location location,
            org.bukkit.event.player.PlayerTeleportEvent.TeleportCause cause,
            io.papermc.paper.entity.TeleportFlag... flags) {
        if (location == null || this instanceof VPlayer && location.getWorld() == null) {
            throw new IllegalArgumentException("location" + (location == null ? "" : ".world") + " cannot be null");
        }
        if (this instanceof VPlayer player) {
            Location to = location.clone();
            to.checkFinite();
            var options = flags.clone();
            if (!player.isValid() || !(to.getWorld() instanceof VWorld target)) {
                return java.util.concurrent.CompletableFuture.completedFuture(false);
            }
            if (player.getWorld() != target) {
                var future = new java.util.concurrent.CompletableFuture<Boolean>();
                Layer.server.scheduler.onMain(() -> {
                    try {
                        future.complete(player.isValid()
                                && (options.length == 0
                                        ? player.teleport(to, cause)
                                        : player.teleport(to, cause, options)));
                    } catch (RuntimeException e) {
                        future.completeExceptionally(e);
                    }
                });
                return future;
            }
            int x = to.getBlockX() >> 4;
            int z = to.getBlockZ() >> 4;
            var loaded = new java.util.concurrent.CompletableFuture<org.bukkit.Chunk>();
            // Register before enqueueing so even a fast load runs the teleport on the global owner.
            var move = loaded.thenApply(chunk -> player.isValid()
                    && Layer.server.world(target.id) == target
                    && target.isChunkLoaded(x, z)
                    && (options.length == 0 ? player.teleport(to, cause) : player.teleport(to, cause, options)));
            try {
                ChunkLoads.enqueue(target, x, z, true, loaded);
            } catch (RuntimeException e) {
                loaded.completeExceptionally(e);
            }
            return move;
        }
        var future = new java.util.concurrent.CompletableFuture<Boolean>();
        Layer.server.scheduler.onMain(() -> {
            try {
                future.complete(teleport(location, cause));
            } catch (RuntimeException e) {
                future.completeExceptionally(e);
            }
        });
        return future;
    }

    @Override
    public boolean teleport(Entity destination, org.bukkit.event.player.PlayerTeleportEvent.TeleportCause cause) {
        return teleport(destination.getLocation(), cause);
    }

    /** Turns the entity: a player with a teleport to where it is, other entities in place. */
    @Override
    public void setRotation(float yaw, float pitch) {
        if (!Float.isFinite(yaw) || !Float.isFinite(pitch)) {
            throw new IllegalArgumentException(Float.isFinite(yaw) ? "pitch not finite" : "yaw not finite");
        }
        if (VWorldGaps.Unspawned.isUnspawned(this)) {
            lastYaw = Location.normalizeYaw(yaw);
            lastPitch = Location.normalizePitch(pitch);
            VEntityKinds.merge(this, java.util.Map.of("Rotation", List.of(lastYaw, lastPitch)));
            return;
        }
        Location at = getLocation();
        at.setYaw(yaw);
        at.setPitch(pitch);
        if (this instanceof VPlayer player) {
            if (!player.teleport(at, org.bukkit.event.player.PlayerTeleportEvent.TeleportCause.PLUGIN)) {
                throw new IllegalStateException("Player rotation was refused");
            }
            return;
        }
        // Turned in place, also with passengers or in a vehicle; a living entity's head with it,
        // an armor stand's body too (Vanilla's armor stand keeps its body at its yaw).
        float y = Location.normalizeYaw(yaw);
        if (removedData != null) {
            // as Paper's removed entity: it turns, the location reads answer the new rotation
            lastYaw = y;
            lastPitch = Location.normalizePitch(pitch);
            return;
        }
        setProp(SoulEntities.prop.YAW, y, "Entity.setRotation");
        setProp(SoulEntities.prop.PITCH, Location.normalizePitch(pitch), "Entity.setRotation");
        if (this instanceof org.bukkit.entity.LivingEntity) {
            setProp(SoulEntities.prop.HEAD_YAW, y, "Entity.setRotation");
        }
        if (this instanceof org.bukkit.entity.ArmorStand) {
            setProp(SoulEntities.prop.BODY_YAW, y, "Entity.setRotation");
        }
    }

    @Override
    public void setRotation(io.papermc.paper.math.Angle yaw, io.papermc.paper.math.Angle pitch) {
        setRotation(yaw.degrees(), pitch.degrees());
    }

    @Override
    public void remove() {
        var state = VWorldGaps.Unspawned.state(this);
        if (state != null) {
            state.discard();
            return;
        }
        if (removedData != null || deferredRemove) return;
        checkSession();
        if (Ctx.asyncTask()) {
            onOwner(() -> {
                remove();
                return null;
            });
            return;
        }
        if (awaitsSpawn()) {
            if (!(this instanceof VEntity v && v.inSpawnEvent)) {
                throw new IllegalStateException("Cannot remove an entity before spawn");
            }
            v.removedInSpawnEvent = true;
            return;
        }
        if (!isValid()) return;
        if (Ctx.mine()) {
            var s = Native.scratch();
            int probe = SoulEntities.location(Ctx.current(), s.uuid(uuid), s.alloc(SoulCore.Location.SIZE));
            if (probe == SoulCore.status.WRONG_OWNER) {
                if (this instanceof VEntity v && v.world != null) {
                    deferredRemove = true;
                    Layer.server.scheduler.onWorld(v.world.id, () -> {
                        deferredRemove = false;
                        if (isValid()) remove();
                    });
                }
                return;
            }
        }
        getLocation();
        Object[] before = dataNow();
        int[] status = new int[1];
        ApiEvents.removing(
                this,
                () -> {
                    status[0] = SoulEntities.remove(Ctx.current(), Native.scratch().uuid(uuid));
                    if (status[0] == SoulCore.status.WRONG_OWNER
                            && this instanceof VEntity v
                            && v.world != null
                            && (Ctx.mine() || Events.depth > 0)) {
                        return;
                    }
                    Ctx.check(status[0], "Entity.remove");
                });
        if (status[0] == SoulCore.status.WRONG_OWNER && this instanceof VEntity v && v.world != null) {
            ApiEvents.removedNow(this);
            deferredRemove = true;
            Layer.server.scheduler.onWorld(v.world.id, () -> {
                deferredRemove = false;
                if (isValid()) remove();
            });
            return;
        }
        if (before != null) keepData(before);
        NmsMode.removed(uuid);
        ApiEvents.removed(this);
    }

    /** The data, default gravity, no-damage ticks and size of the entity now, to keep with {@link #keepData} when a call may take it away; null for a player or a gone entity. */
    final Object[] dataNow() {
        if (removedData != null || this instanceof org.bukkit.entity.Player) return null;
        var before = nbt();
        double gravity = getDefaultGravity();
        return new Object[] {
            before,
            gravity,
            this instanceof org.bukkit.entity.LivingEntity ? prop(SoulEntities.prop.NO_DAMAGE_TICKS, 0) : 0.0,
            prop(SoulEntities.prop.WIDTH, 0),
            prop(SoulEntities.prop.HEIGHT, 0),
            prop(SoulEntities.prop.POSE, -1)
        };
    }

    /** Keeps the data read before a call ({@link #dataNow}) when the entity is gone after it (an armor stand's kill), as Paper's detached entity keeps its fields. */
    final void keepIfGone(Object[] now) {
        if (now != null && removedData == null && goneNow()) keepData(now);
    }

    @SuppressWarnings("unchecked")
    private void keepData(Object[] data) {
        var before = (java.util.Map<String, Object>) data[0];
        keep(KEPT_DEFAULT_GRAVITY, (Double) data[1]);
        if (this instanceof org.bukkit.entity.LivingEntity) {
            // Paper's removed entity keeps its no-damage ticks
            keep(SoulEntities.prop.NO_DAMAGE_TICKS, (Double) data[2]);
        }
        // and its size (its eyes, its box)
        keep(SoulEntities.prop.WIDTH, (Double) data[3]);
        keep(SoulEntities.prop.HEIGHT, (Double) data[4]);
        if ((Double) data[5] >= 0) {
            // and its pose (a dead one's DYING)
            keep(SoulEntities.prop.POSE, (Double) data[5]);
        }
        removedRiders = new java.util.concurrent.CopyOnWriteArrayList<>();
        removedData = java.util.Collections.synchronizedMap(before);
    }

    /**
     * The data of an entity this facade removed ({@link #remove}): Paper's removed entity keeps
     * its fields, so plugins read back what it had and what they set since. Null while the
     * entity is in its world.
     */
    volatile java.util.Map<String, Object> removedData;

    /** Paper's {@code valid} turned false: the entity left its world (removed, converted), its events are left out. */
    final boolean detached() {
        return removedData != null || kept(KEPT_CONVERTED, 0) != 0;
    }

    /** Changes the kept data of an entity a plugin removed; false (nothing done) for an entity in its world. */
    static boolean editRemoved(Entity e, java.util.function.Consumer<java.util.Map<String, Object>> edit) {
        java.util.Map<String, Object> data = e instanceof VEntity v ? v.removedData : null;
        if (data == null) {
            return false;
        }
        synchronized (data) {
            edit.accept(data);
        }
        return true;
    }

    @Override
    public List<Entity> getNearbyEntities(double x, double y, double z) {
        List<Entity> result = new ArrayList<>(world.getNearbyEntities(getLocation(), x, y, z));
        result.remove(this);
        return result;
    }

    // ----- Vehicles

    @Override
    public Entity getVehicle() {
        if (removedData != null || VWorldGaps.Unspawned.isUnspawned(this)) return null;
        if (Ctx.asyncTask()) return onOwner(this::getVehicle);
        checkSession();
        var s = Native.scratch();
        MemorySegment out = s.alloc(SoulCore.Uuid.SIZE);
        int status = SoulEntities.vehicle(Ctx.current(), s.uuid(uuid), out);
        if (status == SoulCore.status.NOT_FOUND) {
            requirePresent();
            return null;
        }
        Ctx.check(status, "Entity.getVehicle");
        return WorldEvents.entity(world, Native.uuid(out), null);
    }

    @Override
    public boolean isInsideVehicle() {
        return getVehicle() != null;
    }

    @Override
    public boolean leaveVehicle() {
        if (Ctx.asyncTask()) return onOwner(this::leaveVehicle);
        if (!isInsideVehicle()) {
            return false;
        }
        var s = Native.scratch();
        return SoulEntities.dismount(Ctx.current(), s.uuid(uuid)) == SoulCore.status.OK;
    }

    @Override
    public boolean addPassenger(Entity passenger) {
        if (passenger == null) {
            return false;
        }
        if (Ctx.asyncTask()) return onOwner(() -> addPassenger(passenger));
        checkSession();
        if (passenger instanceof VEntity v) v.checkSession();
        if (passenger.equals(this)) {
            throw new IllegalArgumentException("Entity cannot ride itself.");
        }
        List<Entity> riders = removedRiders;
        if (riders == null && kept(KEPT_CONVERTED, 0) != 0) {
            // Paper's converted entity left its world at once: it takes passengers as a detached one
            synchronized (this) {
                if (removedRiders == null) {
                    removedRiders = new java.util.concurrent.CopyOnWriteArrayList<>();
                }
                riders = removedRiders;
            }
        }
        if (riders != null) {
            // Paper's detached vehicle: the mount events still fire (the server's do in the world)
            return riders.contains(passenger) || ApiEvents.mount(passenger, this) && riders.add(passenger);
        }
        var s = Native.scratch();
        if (VWorldGaps.Unspawned.isUnspawned(this)
                || VWorldGaps.Unspawned.isUnspawned(passenger)
                || passenger instanceof VEntity v && v.removedData != null) return false;
        MemorySegment rider = s.uuid(passenger.getUniqueId());
        int status = SoulEntities.mount(Ctx.current(), rider, s.uuid(uuid));
        return status == SoulCore.status.OK;
    }

    @Override
    public boolean removePassenger(Entity passenger) {
        if (passenger == null) {
            return false;
        }
        List<Entity> riders = removedRiders;
        if (riders != null) return riders.remove(passenger);
        if (Ctx.asyncTask()) return onOwner(() -> removePassenger(passenger));
        checkSession();
        return isValid() && equals(passenger.getVehicle()) && passenger.leaveVehicle();
    }

    @Override
    public boolean eject() {
        if (Ctx.asyncTask()) return onOwner(this::eject);
        List<Entity> riders = removedRiders;
        if (riders != null) {
            boolean any = !riders.isEmpty();
            riders.clear();
            return any;
        }
        boolean any = false;
        for (Entity p : getPassengers()) {
            any |= removePassenger(p);
        }
        return any;
    }

    @Override
    @SuppressWarnings("deprecation")
    public Entity getPassenger() {
        List<Entity> passengers = getPassengers();
        return passengers.isEmpty() ? null : passengers.get(0);
    }

    @Override
    @SuppressWarnings("deprecation")
    public boolean setPassenger(Entity passenger) {
        if (Ctx.asyncTask()) return onOwner(() -> setPassenger(passenger));
        if (this.equals(passenger)) {
            throw new IllegalArgumentException("Entity cannot ride itself.");
        }
        eject();
        if (!getPassengers().isEmpty()) return false;
        // Vanilla's unforced mount: nothing rides a player (its type is not saved with the world)
        return passenger != null && !(this instanceof org.bukkit.entity.Player) && addPassenger(passenger);
    }

    // ----- Names and messages

    @Override
    public String getName() {
        String custom = getCustomName();
        if (custom != null) {
            return custom;
        }
        String name = net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText()
                .serialize(typeName());
        if (!name.contains(".")) {
            return name;
        }
        StringBuilder b = new StringBuilder();
        for (String word : getType().name().toLowerCase(java.util.Locale.ROOT).split("_")) {
            if (!word.isEmpty()) {
                b.append(b.isEmpty() ? "" : " ")
                        .append(Character.toUpperCase(word.charAt(0)))
                        .append(word.substring(1));
            }
        }
        return b.toString();
    }

    /** Vanilla's name of an entity without a custom one: its type's, a dropped item's that of its stack. */
    private net.kyori.adventure.text.Component typeName() {
        if (this instanceof org.bukkit.entity.Item item) {
            return net.kyori.adventure.text.Component.translatable(
                    item.getItemStack().translationKey());
        }
        EntityType type = getType();
        return type == EntityType.UNKNOWN
                ? net.kyori.adventure.text.Component.text("unknown")
                : net.kyori.adventure.text.Component.translatable(type.translationKey());
    }

    @Override
    public net.kyori.adventure.text.Component name() {
        net.kyori.adventure.text.Component custom = customName();
        return custom != null ? custom : typeName();
    }

    @Override
    public net.kyori.adventure.text.Component customName() {
        if (Ctx.asyncTask()) {
            return onOwner(this::customName);
        }
        var s = Native.scratch();
        if (removedData != null || VEntityKinds.detached(this) != null)
            return VTileState.textOf(nbt().get("CustomName"));
        checkSession();
        int[] status = new int[1];
        String json = Native.readString(buf -> status[0] = SoulEntities.name(Ctx.current(), s.uuid(uuid), buf));
        if (status[0] == SoulCore.status.NOT_FOUND) {
            if (!awaitsSpawn()) requirePresent();
            return null;
        }
        if (status[0] == SoulCore.status.WRONG_OWNER && Events.depth > 0) {
            return null;
        }
        Ctx.check(status[0], "Entity.customName");
        return net.kyori.adventure.text.serializer.gson.GsonComponentSerializer.gson()
                .deserialize(json);
    }

    @Override
    public void customName(net.kyori.adventure.text.Component name) {
        if (removedData != null || VEntityKinds.detached(this) != null) {
            if (name == null) VEntityKinds.removeField(this, "CustomName");
            else VEntityKinds.merge(this, "CustomName", VEntityKinds.textNbt(name));
            return;
        }
        String json = name == null ? "" : Texts.json(name);
        write(
                () -> {
                    var s = Native.scratch();
                    return SoulEntities.set_name(Ctx.current(), s.uuid(uuid), EntityApi.json(s, json));
                },
                "Entity.customName");
    }

    @Override
    @SuppressWarnings("deprecation")
    public String getCustomName() {
        net.kyori.adventure.text.Component c = customName();
        return c == null
                ? null
                : net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer.legacySection()
                        .serialize(c);
    }

    @Override
    @SuppressWarnings("deprecation")
    public void setCustomName(String name) {
        customName(name == null || name.isEmpty() ? null : Texts.legacy(name));
    }

    /** Messages to entities that are not players go nowhere, as on Paper. */
    @Override
    public void sendMessage(String message) {}

    @Override
    public void sendMessage(String... messages) {}

    @Override
    public void sendMessage(UUID sender, String message) {}

    @Override
    public void sendMessage(UUID sender, String... messages) {}

    @Override
    public String getScoreboardEntryName() {
        return uuid.toString();
    }

    @Override
    public java.util.Set<String> getScoreboardTags() {
        java.util.Set<String> tags = new java.util.LinkedHashSet<>();
        if (nbt().get("Tags") instanceof List<?> l) {
            for (Object o : l) {
                tags.add(String.valueOf(o));
            }
        }
        return tags;
    }

    @Override
    public boolean addScoreboardTag(String tag) {
        if (Ctx.asyncTask()) return onOwner(() -> addScoreboardTag(tag));
        java.util.Set<String> tags = getScoreboardTags();
        if (tags.size() >= 1024 || !tags.add(tag)) {
            return false;
        }
        return writeTags(tags);
    }

    @Override
    public boolean removeScoreboardTag(String tag) {
        if (Ctx.asyncTask()) return onOwner(() -> removeScoreboardTag(tag));
        java.util.Set<String> tags = getScoreboardTags();
        return tags.remove(tag) && writeTags(tags);
    }

    private boolean writeTags(java.util.Set<String> tags) {
        VEntityKinds.merge(this, "Tags", new ArrayList<>(tags));
        return getScoreboardTags().equals(tags);
    }

    // ----- Permissions: entities that are not players share the defaults, as on Paper.

    private org.bukkit.permissions.PermissibleBase entityPerm() {
        return entityPermissible();
    }

    @Override
    public boolean isOp() {
        return false;
    }

    @Override
    public void setOp(boolean value) {
        // Entities are never operators: as on Paper, setting it changes nothing.
    }

    @Override
    public boolean isPermissionSet(String name) {
        return entityPerm().isPermissionSet(name);
    }

    @Override
    public boolean isPermissionSet(org.bukkit.permissions.Permission perm) {
        return entityPerm().isPermissionSet(perm);
    }

    @Override
    public boolean hasPermission(String name) {
        return entityPerm().hasPermission(name);
    }

    @Override
    public boolean hasPermission(org.bukkit.permissions.Permission perm) {
        return entityPerm().hasPermission(perm);
    }

    @Override
    public org.bukkit.permissions.PermissionAttachment addAttachment(
            org.bukkit.plugin.Plugin plugin, String name, boolean value) {
        return entityPerm().addAttachment(plugin, name, value);
    }

    @Override
    public org.bukkit.permissions.PermissionAttachment addAttachment(org.bukkit.plugin.Plugin plugin) {
        return entityPerm().addAttachment(plugin);
    }

    @Override
    public org.bukkit.permissions.PermissionAttachment addAttachment(
            org.bukkit.plugin.Plugin plugin, String name, boolean value, int ticks) {
        return entityPerm().addAttachment(plugin, name, value, ticks);
    }

    @Override
    public org.bukkit.permissions.PermissionAttachment addAttachment(org.bukkit.plugin.Plugin plugin, int ticks) {
        return entityPerm().addAttachment(plugin, ticks);
    }

    @Override
    public void removeAttachment(org.bukkit.permissions.PermissionAttachment attachment) {
        entityPerm().removeAttachment(attachment);
    }

    @Override
    public void recalculatePermissions() {
        entityPerm().recalculatePermissions();
    }

    @Override
    public java.util.Set<org.bukkit.permissions.PermissionAttachmentInfo> getEffectivePermissions() {
        return entityPerm().getEffectivePermissions();
    }

    // ----- What the API interfaces of entity kinds ask often (see VEntityBase)

    /** The server's tame flag; an owner where the server keeps none (layer-only entities). */
    public boolean isTamed() {
        return VEntityKinds.detached(this) != null ? getOwnerUniqueId() != null : prop(SoulEntities.prop.TAMED, 0) != 0;
    }

    public UUID getOwnerUniqueId() {
        return uuidOf(data().get("Owner"));
    }

    public org.bukkit.entity.AnimalTamer getOwner() {
        UUID owner = getOwnerUniqueId();
        if (owner == null) {
            return null;
        }
        VPlayer p = Layer.server.players.get(owner);
        return p != null ? p : org.bukkit.Bukkit.getOfflinePlayer(owner);
    }

    public org.bukkit.projectiles.ProjectileSource getShooter() {
        UUID owner = uuidOf(data().get("Owner"));
        if (owner == null || owner.getMostSignificantBits() == 0 && owner.getLeastSignificantBits() == 0) {
            return VBlockSources.shooter(getUniqueId());
        }
        Entity e = WorldEvents.entity(world, owner, null);
        return e instanceof org.bukkit.projectiles.ProjectileSource ps ? ps : null;
    }

    public double getHealth() {
        return prop(SoulEntities.prop.HEALTH, 0);
    }

    public double getWidth() {
        return prop(SoulEntities.prop.WIDTH, 0);
    }

    public double getHeight() {
        return prop(SoulEntities.prop.HEIGHT, 0);
    }

    public org.bukkit.util.BoundingBox getBoundingBox() {
        Location at = getLocation();
        double half = getWidth() / 2;
        return new org.bukkit.util.BoundingBox(
                at.getX() - half,
                at.getY(),
                at.getZ() - half,
                at.getX() + half,
                at.getY() + getHeight(),
                at.getZ() + half);
    }

    // ----- The last damage (entities here are views by UUID: kept per UUID, bounded)

    private static final java.util.Map<UUID, org.bukkit.event.entity.EntityDamageEvent> LAST_DAMAGE =
            new java.util.concurrent.ConcurrentHashMap<>();
    private static final int LAST_DAMAGE_LIMIT = 8192;

    public org.bukkit.event.entity.EntityDamageEvent getLastDamageCause() {
        return LAST_DAMAGE.get(uuid);
    }

    public void setLastDamageCause(org.bukkit.event.entity.EntityDamageEvent event) {
        rememberDamage(uuid, event);
    }

    /** Records an entity's last damage (null forgets it). */
    static void rememberDamage(UUID id, org.bukkit.event.entity.EntityDamageEvent event) {
        if (event == null) {
            LAST_DAMAGE.remove(id);
            return;
        }
        if (LAST_DAMAGE.size() >= LAST_DAMAGE_LIMIT && !LAST_DAMAGE.containsKey(id)) {
            LAST_DAMAGE.clear();
        }
        LAST_DAMAGE.put(id, event);
    }

    static boolean hasLastDamage(UUID id) {
        return LAST_DAMAGE.containsKey(id);
    }

    public int getAge() {
        return (int) prop(SoulEntities.prop.AGE, 0);
    }

    public boolean isAdult() {
        return !isBaby();
    }

    /** A baby: NBT IsBaby for zombies and piglins, a negative age for animals and villagers. */
    public boolean isBaby() {
        Object flag = nbt().get("IsBaby");
        if (flag != null) {
            return Boolean.TRUE.equals(flag) || number(flag) != 0;
        }
        return getAge() < 0;
    }

    public void setBaby(boolean baby) {
        if (nbt().containsKey("IsBaby")) {
            mergeNbt("{IsBaby:" + baby + "}");
        } else if (baby != (getAge() < 0)) {
            setAge(baby ? -24000 : 0);
        }
    }

    public void setBaby() {
        setBaby(true);
    }

    public void setAdult() {
        setBaby(false);
    }

    public void setAge(int age) {
        setProp(SoulEntities.prop.AGE, age, "Ageable.setAge");
    }

    public boolean isDead() {
        return !isValid();
    }

    /** Merges into the entity's data; a removed or dead entity keeps it as Paper's detached entity keeps its fields. */
    void mergeNbt(String snbt) {
        VEntityKinds.merge(this, VEntityKinds.compound(snbt));
    }
}

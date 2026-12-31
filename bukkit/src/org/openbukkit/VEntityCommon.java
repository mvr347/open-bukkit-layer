// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.JAVA_DOUBLE;
import static java.lang.foreign.ValueLayout.JAVA_INT;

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
        int pose = (int) prop(SoulEntities.PROP_POSE, -1);
        org.bukkit.entity.Pose[] poses = org.bukkit.entity.Pose.values();
        if (pose >= 0 && pose < poses.length) {
            return poses[pose];
        }
        return isSneaking() ? org.bukkit.entity.Pose.SNEAKING : org.bukkit.entity.Pose.STANDING;
    }

    /** Asleep in a bed: the entity's data has its {@code sleeping_pos} (living entities). */
    public boolean isSleeping() {
        return this instanceof VPlayer player ? EntityReads.sleeping(player) : nbt().containsKey("sleeping_pos");
    }

    @Override
    public boolean isOnGround() {
        if (this instanceof VPlayer player && player.movedFrom != null && Ctx.mine()) {
            return player.movedOnGround;
        }
        return prop(SoulEntities.PROP_ON_GROUND, 0) != 0;
    }

    @Override
    public boolean isSneaking() {
        return prop(SoulEntities.PROP_SNEAKING, 0) != 0;
    }

    public boolean isSprinting() {
        return prop(SoulEntities.PROP_SPRINTING, 0) != 0;
    }

    @Override
    public void setSneaking(boolean sneak) {
        setProp(SoulEntities.PROP_SNEAKING, sneak ? 1 : 0, "Entity.setSneaking");
    }

    public void setSprinting(boolean sprinting) {
        setProp(SoulEntities.PROP_SPRINTING, sprinting ? 1 : 0, "LivingEntity.setSprinting");
    }

    @Override
    public int getFireTicks() {
        return (int) prop(SoulEntities.PROP_FIRE_TICKS, 0);
    }

    @Override
    public void setFireTicks(int ticks) {
        // A bolt not in the world yet keeps a fresh entity's fire: setting that changes nothing.
        if (ticks == 0 && freshUntilSpawn()) return;
        setProp(SoulEntities.PROP_FIRE_TICKS, ticks, "Entity.setFireTicks");
    }

    @Override
    public int getMaxFireTicks() {
        // Vanilla's getFireImmuneTicks: 20 for players, 0 for every other entity.
        return this instanceof org.bukkit.entity.Player ? 20 : 0;
    }

    @Override
    public int getFreezeTicks() {
        return (int) prop(SoulEntities.PROP_FREEZE_TICKS, 0);
    }

    @Override
    public void setFreezeTicks(int ticks) {
        if (ticks < 0) {
            throw new IllegalArgumentException("Freeze ticks cannot be less than 0");
        }
        setProp(SoulEntities.PROP_FREEZE_TICKS, ticks, "Entity.setFreezeTicks");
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
        return prop(SoulEntities.PROP_NO_GRAVITY, 0) == 0;
    }

    @Override
    public void setGravity(boolean gravity) {
        setProp(SoulEntities.PROP_NO_GRAVITY, gravity ? 0 : 1, "Entity.setGravity");
    }

    @Override
    public boolean isSilent() {
        return prop(SoulEntities.PROP_SILENT, 0) != 0;
    }

    @Override
    public void setSilent(boolean silent) {
        setProp(SoulEntities.PROP_SILENT, silent ? 1 : 0, "Entity.setSilent");
    }

    @Override
    public boolean isGlowing() {
        return prop(SoulEntities.PROP_GLOWING, 0) != 0;
    }

    @Override
    public void setGlowing(boolean glowing) {
        setProp(SoulEntities.PROP_GLOWING, glowing ? 1 : 0, "Entity.setGlowing");
    }

    @Override
    public void setInvulnerable(boolean invulnerable) {
        setProp(SoulEntities.PROP_INVULNERABLE, invulnerable ? 1 : 0, "Entity.setInvulnerable");
    }

    @Override
    public boolean isInvulnerable() {
        return prop(SoulEntities.PROP_INVULNERABLE, 0) != 0;
    }

    /**
     * Vanilla's base check ({@code Entity.isInvulnerableToBase}): a removed entity, the
     * invulnerable tag unless the source bypasses it or comes from a creative player, and fall
     * damage for the entity types immune to it. Fire immunity of entity types is not part of the
     * server's data for plugins and is left out.
     */
    @Override
    public boolean isInvulnerableTo(org.bukkit.damage.DamageSource source) {
        if (removed()) {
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
        return prop(SoulEntities.PROP_SAVED, 1) != 0;
    }

    /** Whether the entity is saved with its chunk (a mob's despawning is {@code setPersistenceRequired}). */
    @Override
    public void setPersistent(boolean persistent) {
        setProp(SoulEntities.PROP_SAVED, persistent ? 1 : 0, "Entity.setPersistent");
    }

    @Override
    public boolean isCustomNameVisible() {
        return prop(SoulEntities.PROP_CUSTOM_NAME_VISIBLE, 0) != 0;
    }

    @Override
    public void setCustomNameVisible(boolean flag) {
        setProp(SoulEntities.PROP_CUSTOM_NAME_VISIBLE, flag ? 1 : 0, "Entity.setCustomNameVisible");
    }

    @Override
    public boolean isInvisible() {
        return prop(SoulEntities.PROP_INVISIBLE, 0) != 0;
    }

    @Override
    public void setInvisible(boolean invisible) {
        setProp(SoulEntities.PROP_INVISIBLE, invisible ? 1 : 0, "Entity.setInvisible");
        keep(KEPT_PERSISTENT_INVISIBLE, invisible ? 1 : 0);
    }

    @Override
    public int getTicksLived() {
        return (int) prop(SoulEntities.PROP_TICKS_LIVED, 0);
    }

    @Override
    public void setTicksLived(int value) {
        if (value <= 0) {
            throw new IllegalArgumentException("Age value (" + value + ") must be positive");
        }
        setProp(SoulEntities.PROP_TICKS_LIVED, value, "Entity.setTicksLived");
    }

    @Override
    public int getPortalCooldown() {
        return (int) prop(SoulEntities.PROP_PORTAL_COOLDOWN, 0);
    }

    @Override
    public void setPortalCooldown(int cooldown) {
        // as Paper: any int (a negative cooldown counts as none)
        setProp(SoulEntities.PROP_PORTAL_COOLDOWN, cooldown, "Entity.setPortalCooldown");
    }

    @Override
    public boolean isInLava() {
        return getLocation().getBlock().getType() == org.bukkit.Material.LAVA;
    }

    @Override
    public boolean isInWorld() {
        return unloading || there();
    }

    @Override
    public org.bukkit.event.entity.CreatureSpawnEvent.SpawnReason getEntitySpawnReason() {
        return packetOnly() || VWorldGaps.Unspawned.isUnspawned(this) ? null : VEntityTraits.spawnReason(this);
    }

    /** Paper's: spawned by a monster spawner (trial spawners are not). */
    @Override
    public boolean fromMobSpawner() {
        return getEntitySpawnReason() == org.bukkit.event.entity.CreatureSpawnEvent.SpawnReason.SPAWNER;
    }

    /** Where the entity entered the world first (Paper's origin, saved with it); null for one the server did not see spawn. */
    @Override
    public Location getOrigin() {
        return packetOnly() || VWorldGaps.Unspawned.isUnspawned(this) ? null : VEntityTraits.origin(this);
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
        if (pose != getPose()) PaperRefusals.syncEvent("EntityPoseChangeEvent");
        ApiEvents.pose(this, getPose(), pose);
        if (removedData != null) {
            // as Paper's removed entity: the pose reads back what was set
            keep(SoulEntities.PROP_POSE, pose.ordinal());
        }
        VEntityTraits.set(this, VEntityTraits.POSE_FIXED, true, "Entity.setPose");
        setProp(SoulEntities.PROP_POSE, pose.ordinal(), "Entity.setPose");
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
        if (removed()) PaperRefusals.ENTITY_ADD.check();
        if (packetOnly()) return PacketEntities.spawnAt((VEntity) this, location);
        if (inWorld() && !(this instanceof VPlayer)) {
            place(location);
            return false;
        }
        return VWorldGaps.Unspawned.isUnspawned(this)
                && VWorldGaps.Unspawned.spawn(this, location, location.getWorld()) != null;
    }

    /** Whether a world has the entity on Paper too: not before the end of its spawn event, nor once it left. */
    final boolean inWorld() {
        return !packetOnly() && !VWorldGaps.Unspawned.isUnspawned(this) && !hidden(uuid) && !removed();
    }

    /** As Paper's {@code spawnAt} of an entity a world has: it is there now, without a teleport event. */
    private void place(Location to) {
        Location from = getLocation();
        if (!to.getWorld().equals(from.getWorld()) || to.equals(from)) return;
        if (to.toVector().equals(from.toVector())) {
            setRotation(to.getYaw(), to.getPitch());
            return;
        }
        PaperRefusals.ENTITY_MOVE.check();
        var s = Native.scratch();
        int keep = SoulEntities.TELEPORT_FLAG_VELOCITY_X
                | SoulEntities.TELEPORT_FLAG_VELOCITY_Y
                | SoulEntities.TELEPORT_FLAG_VELOCITY_Z;
        MemorySegment at = EntityApi.location(s, to, ((VWorld) from.getWorld()).id);
        Ctx.check(Teleports.within(s, (VEntity) this, at, keep), "Entity.spawnAt");
    }

    /**
     * Called before a change that makes the entity up to {@code factor} times as wide. Vanilla
     * grows one that ticked before around its middle: one with nothing right under it moves down,
     * which Paper refuses off its main thread once the change is made; here the entity stays as it
     * was. Paper also refuses it for one that a wall or a ceiling pushes away. The server moves
     * none there, so the layer lets that pass.
     */
    final void growing(double factor) {
        if (!Ctx.offMain() || !inWorld() || getTicksLived() == 0 || hasNoPhysics()) return;
        Location at = getLocation();
        double half = getWidth() * factor / 2;
        var under = new org.bukkit.util.BoundingBox(
                at.getX() - half, at.getY() - 2e-6, at.getZ() - half, at.getX() + half, at.getY(), at.getZ() + half);
        if (!((VEntity) this).wouldCollideUsing(under)) PaperRefusals.ENTITY_MOVE.check();
    }

    @Override
    public boolean isTicking() {
        // As Paper: whether entities tick where it is or last was, in the world or not
        Location at = packetOnly() || there() ? getLocation() : lastSeen();
        if (at == null || !(at.getWorld() instanceof VWorld world)) return false;
        var s = Native.scratch();
        MemorySegment out = s.alloc(4);
        int status =
                SoulChunks.state(Ctx.current(), Api.world(world.id), at.getBlockX() >> 4, at.getBlockZ() >> 4, out);
        // The launch of a projectile lends no chunks: what launches it ticks there
        if (status == SoulCore.STATUS_WRONG_OWNER && hidden(uuid)) return true;
        Ctx.check(status, "Entity.isTicking");
        return out.get(JAVA_INT, 0) == SoulChunks.CHUNK_STATE_ENTITY_TICKING;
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
        if (packetOnly()) return PacketEntities.velocity((VEntity) this);
        boolean kept = this instanceof VPlayerProps p && p.answersKept();
        if (!kept) checkReadable();
        if (freshUntilSpawn()) return new org.bukkit.util.Vector();
        if (!kept && removedData == null && VEntityKinds.detached(this) == null && NativeProps.hasVelocity()) {
            var s = Native.scratch();
            MemorySegment out = s.alloc(SoulCore.Vec3.SIZE);
            int status = SoulEntities.velocity(Ctx.current(), s.uuid(uuid), out);
            if (status == SoulCore.STATUS_NOT_FOUND && leftDuringRead()) return motion(nbt());
            if (status == SoulCore.STATUS_NOT_FOUND && queuedSpawn() != null) return motion(queuedSpawn());
            Ctx.check(status, "Entity.getVelocity");
            return new org.bukkit.util.Vector(
                    out.get(JAVA_DOUBLE, SoulCore.Vec3.x),
                    out.get(JAVA_DOUBLE, SoulCore.Vec3.y),
                    out.get(JAVA_DOUBLE, SoulCore.Vec3.z));
        }
        return motion(nbt());
    }

    private static org.bukkit.util.Vector motion(java.util.Map<String, Object> data) {
        return data.get("Motion") instanceof List<?> m && m.size() == 3
                ? new org.bukkit.util.Vector(number(m.get(0)), number(m.get(1)), number(m.get(2)))
                : new org.bukkit.util.Vector();
    }

    @Override
    public void setVelocity(org.bukkit.util.Vector velocity) {
        velocity.checkFinite();
        double x = velocity.getX();
        double y = velocity.getY();
        double z = velocity.getZ();
        if (packetOnly()) {
            PacketEntities.setVelocity((VEntity) this, velocity);
            return;
        }
        // A bolt not in the world yet keeps a fresh entity's motion: setting that changes nothing.
        if (velocity.isZero() && freshUntilSpawn()) return;
        if (LoginPlayer.of(this) instanceof LoginPlayer login) {
            login.velocity = velocity.clone();
            ((VPlayerProps) this).loginChanged();
            return;
        }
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
        if (queuedSpawn() instanceof java.util.Map<String, Object> data) data.put("Motion", List.of(x, y, z));
    }

    @Override
    public boolean teleport(Location location) {
        return teleport(location, org.bukkit.event.player.PlayerTeleportEvent.TeleportCause.PLUGIN);
    }

    @Override
    public boolean teleport(Location location, org.bukkit.event.player.PlayerTeleportEvent.TeleportCause cause) {
        return teleport(location, cause, 0);
    }

    /** {@link #teleport(Location)} with the host's flags {@code flags} ({@link Teleports#bits}). */
    boolean teleport(Location location, org.bukkit.event.player.PlayerTeleportEvent.TeleportCause cause, int flags) {
        if (location == null) {
            throw new IllegalArgumentException("location cannot be null");
        }
        Location to = location.clone();
        if (to.getWorld() == null) {
            to.setWorld(getWorld());
        }
        if (Ctx.offMain() && there()) PaperRefusals.syncEvent("EntityTeleportEvent");
        // as Paper: an entity that left its world stays out, without an event
        if (!awaitsSpawn() && queuedSpawn() == null && !present()) return false;
        // Paper's EntityTeleportEvent of a plugin's teleport; a listener that moves the
        // destination ends the motion.
        Location asked = to.clone();
        to = ApiEvents.teleport(this, to);
        if (to == null) {
            return false;
        }
        if (!to.equals(asked)) flags = 0;
        if (to.getWorld() == null) {
            to.setWorld(getWorld());
        }
        boolean moved = Teleports.move((VEntity) this, to, cause, flags);
        // A queued spawn is moved when it is added: its reads until then answer the new place.
        if (moved && (queuedSpawn() != null || awaitsSpawn())) cacheLocation(to);
        return moved;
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
            if (!player.there() || !(to.getWorld() instanceof VWorld target)) {
                return java.util.concurrent.CompletableFuture.completedFuture(false);
            }
            int x = to.getBlockX() >> 4;
            int z = to.getBlockZ() >> 4;
            var loaded = new java.util.concurrent.CompletableFuture<org.bukkit.Chunk>();
            // Register before enqueueing so even a fast load runs the teleport on the global owner.
            var move = loaded.thenApply(chunk -> player.there()
                    && Layer.server.world(target.id) == target
                    && target.isChunkLoaded(x, z)
                    && player.teleport(to, cause, options));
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
                future.complete(teleport(location, cause, Teleports.bits(flags)));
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

    /** Turns the entity: a player with a teleport to where it is (no event), other entities in place. */
    @Override
    public void setRotation(float yaw, float pitch) {
        if (!Float.isFinite(yaw) || !Float.isFinite(pitch)) {
            throw new IllegalArgumentException(Float.isFinite(yaw) ? "pitch not finite" : "yaw not finite");
        }
        if (packetOnly()) {
            PacketEntities.turn((VEntity) this, Location.normalizeYaw(yaw), Location.normalizePitch(pitch));
            return;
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
            // Paper turns the player without a teleport event.
            if (!player.teleport(at, org.bukkit.event.player.PlayerTeleportEvent.TeleportCause.PLUGIN, false)) {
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
        setProp(SoulEntities.PROP_YAW, y, "Entity.setRotation");
        setProp(SoulEntities.PROP_PITCH, Location.normalizePitch(pitch), "Entity.setRotation");
        if (this instanceof org.bukkit.entity.LivingEntity) {
            setProp(SoulEntities.PROP_HEAD_YAW, y, "Entity.setRotation");
        }
        if (this instanceof org.bukkit.entity.ArmorStand) {
            setProp(SoulEntities.PROP_BODY_YAW, y, "Entity.setRotation");
        }
        if (awaitsSpawn()) {
            // its location reads answer from here until the server adds it
            lastYaw = y;
            lastPitch = Location.normalizePitch(pitch);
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
        if (packetOnly()) {
            PacketEntities.remove((VEntity) this);
            return;
        }
        if (VEntityBody.standKilledQuietly(this) && !there()) {
            ApiEvents.removedOutsideWorld(this);
            return;
        }
        if (ApiEvents.announcing(this)) return;
        if (removedData != null && !UnloadedEntities.sameAgain(this)) {
            // Another listener of the same event: the server checks what each one drops after its removal.
            if (Ctx.mine() && removedIn == Ctx.outermost) {
                SoulEntities.remove(Ctx.current(), Native.scratch().uuid(uuid));
            }
            UnloadedEntities.remove(this);
            return;
        }
        PaperRefusals.syncEvent("EntityRemoveEvent");
        checkSession();
        if (awaitsSpawn() && !unadded) {
            if (!(this instanceof VEntity v && v.inSpawnEvent)) {
                throw new IllegalStateException("Cannot remove an entity before spawn");
            }
            if (!v.removedInSpawnEvent) {
                Object[] data = dataNow();
                v.removedInSpawnEvent = true;
                ApiEvents.removedOutsideWorld(this);
                keepAtRemoval(data);
            }
            return;
        }
        if (!present()) return;
        getLocation();
        Object[] before = null;
        try {
            before = dataNow();
        } catch (IllegalStateException e) {
            // A queued spawn has no data in the server yet: its removal waits for it there.
            // An entity spawned in this callback that is in the world keeps its data as any.
            if (queuedSpawn() == null) throw e;
        }
        Object[] data = before;
        if (data != null) LEAVING.put(uuid, new Leaving(this, data));
        try {
            ApiEvents.removing(
                    this,
                    () -> {
                        // The server announces no removal of an item that never joined the world.
                        if (unadded && this instanceof org.bukkit.entity.Item) ApiEvents.removedByCall(this);
                        Ctx.check(
                                SoulEntities.remove(
                                        Ctx.current(), Native.scratch().uuid(uuid)),
                                "Entity.remove");
                    },
                    () -> {
                        if (data != null) keepAtRemoval(data);
                    });
        } finally {
            LEAVING.remove(uuid);
        }
        if (Ctx.mine()) removedIn = Ctx.outermost;
        if (data == null) spawned(null, null);
        NmsMode.removed(uuid);
    }

    /** An entity a plugin's {@link #remove} takes out of the world now, with its state before ({@link #dataNow}). */
    private record Leaving(VEntityCommon entity, Object[] data) {}

    /**
     * The entities {@link #remove} runs for, by UUID: a thread whose read finds the entity gone
     * before the removing thread kept its state keeps it itself ({@link #adoptRemoved}).
     */
    private static final java.util.Map<UUID, Leaving> LEAVING = new java.util.concurrent.ConcurrentHashMap<>();

    /** {@link #keepData}, and the health as it was at the removal (a converted entity's left with it before); once for the same {@code data}. */
    void keepAtRemoval(Object[] data) {
        synchronized (data) {
            if (data[0] == null) return; // another thread's read found it gone and kept it
            if (kept(KEPT_CONVERTED, 0) == 0
                    && data[0] instanceof java.util.Map<?, ?> nbt
                    && nbt.get("Health") instanceof Number n) {
                keep(SoulEntities.PROP_HEALTH, n.doubleValue());
            }
            keepData(data);
            // as Paper: the removal ended them
            if (removedData != null) removedData.remove("active_effects");
            data[0] = null;
        }
    }

    /** The data, default gravity, no-damage ticks, size, max health, absorption, spawn reason, goals and age of the entity now, to keep with {@link #keepData} when a call may take it away; null for a player or a gone entity. */
    final Object[] dataNow() {
        if (removedData != null || this instanceof org.bukkit.entity.Player) return null;
        var before = readLater();
        if (before == null) {
            before = nbt();
            VMobInventory.keepSlots(this, before);
        }
        double gravity = getDefaultGravity();
        boolean living = this instanceof org.bukkit.entity.LivingEntity;
        return new Object[] {
            before,
            gravity,
            living ? prop(SoulEntities.PROP_NO_DAMAGE_TICKS, 0) : 0.0,
            prop(SoulEntities.PROP_WIDTH, 0),
            prop(SoulEntities.PROP_HEIGHT, 0),
            prop(SoulEntities.PROP_POSE, -1),
            living ? prop(SoulEntities.PROP_MAX_HEALTH, 20) : 0.0,
            living ? prop(SoulEntities.PROP_ABSORPTION, 0) : 0.0,
            VEntityTraits.on() ? VEntityTraits.spawnReasonCode(this) : 0.0,
            this instanceof org.bukkit.entity.Mob mob ? VMobGoals.last(mob) : null,
            ageNow()
        };
    }

    /** The entity's age; 0 from a server that has none for its kind (projectiles, before Soulshale kept it). */
    private double ageNow() {
        try {
            return prop(SoulEntities.PROP_TICKS_LIVED, 0);
        } catch (IllegalStateException | IllegalArgumentException e) {
            return 0;
        }
    }

    /**
     * The entity's data, parsed only when something reads it: most entities that leave the world are
     * never asked again. Null where {@link #nbt} answers otherwise.
     */
    private java.util.Map<String, Object> readLater() {
        if (!EntityBytes.available()
                || this instanceof org.bukkit.inventory.InventoryHolder
                || ((VEntity) this).shadow != null
                || VEntityKinds.detached(this) != null
                || queuedSpawn() != null) {
            return null;
        }
        checkReadable();
        byte[] data = EntityBytes.read(uuid);
        return data == null ? null : new LaterNbt(data);
    }

    /**
     * The server is about to remove the entity (its removal event, {@link Facades}): this facade
     * keeps the entity's state and answers from it from now on, as Paper's removed entity keeps
     * its fields. Nothing when it answers as removed already or the entity cannot be read.
     */
    final void keepRemoved() {
        keepRemoved(false, false);
    }

    /**
     * {@link #keepRemoved()}; {@code unloaded}: with its chunk, so that it may load again (as another
     * object); {@code health}: its health too (not of one that died, which has none).
     */
    final void keepRemoved(boolean unloaded, boolean health) {
        if (removedData != null || packetOnly() || VWorldGaps.Unspawned.isUnspawned(this)) return;
        try {
            getLocation();
            Object[] now = dataNow();
            if (now == null) return;
            boolean lives = health && this instanceof org.bukkit.entity.LivingEntity;
            double points = lives ? prop(SoulEntities.PROP_HEALTH, 0) : 0;
            if (lives) keep(SoulEntities.PROP_HEALTH, points);
            Entity vehicle = unloaded ? getVehicle() : null;
            List<Entity> riders = !unloaded ? null : leftFirst != null ? leftFirst : getPassengers();
            keepData(now, unloaded);
            if (unloaded) UnloadedEntities.rides(this, vehicle, riders);
        } catch (IllegalStateException e) {
            // gone before its event ended: it answers as an entity the layer never read
        }
    }

    /** The server drops the entity it made without adding it: from now on it is one in no world ({@code World.addEntity} adds it). */
    final void neverAdded() {
        if (removedData != null) return;
        try {
            Location at = getLocation();
            ((VEntity) this).draft = new VWorldGaps.Unspawned.State(nbt());
            cacheLocation(at);
        } catch (IllegalStateException e) {
            // gone before its event ended: it answers as an entity the layer never read
        }
    }

    /** Keeps the data read before a call ({@link #dataNow}) when the entity is gone after it (an armor stand's kill), as Paper's detached entity keeps its fields. */
    final void keepIfGone(Object[] now) {
        if (now != null && removedData == null && goneNow()) {
            // an armor stand a hit breaks answers no health
            if (this instanceof org.bukkit.entity.LivingEntity) keep(SoulEntities.PROP_HEALTH, 0);
            keepData(now);
        }
    }

    void keepData(Object[] data) {
        keepData(data, false);
    }

    /** {@link #keepData(Object[])}; {@code unloaded}: the entity is saved with its chunk and may come back as another object. */
    @SuppressWarnings("unchecked")
    void keepData(Object[] data, boolean unloaded) {
        var before = (java.util.Map<String, Object>) data[0];
        keep(KEPT_DEFAULT_GRAVITY, (Double) data[1]);
        keep(VEntityTraits.SPAWN_REASON, (Double) data[8]);
        keep(SoulEntities.PROP_TICKS_LIVED, (Double) data[10]);
        if (this instanceof org.bukkit.entity.LivingEntity) {
            // Paper's removed entity keeps its no-damage ticks and attributes
            keep(SoulEntities.PROP_NO_DAMAGE_TICKS, (Double) data[2]);
            keep(SoulEntities.PROP_MAX_HEALTH, (Double) data[6]);
            keep(SoulEntities.PROP_ABSORPTION, (Double) data[7]);
        }
        // and its size (its eyes, its box)
        keep(SoulEntities.PROP_WIDTH, (Double) data[3]);
        keep(SoulEntities.PROP_HEIGHT, (Double) data[4]);
        if ((Double) data[5] >= 0) {
            // and its pose (a dead one's DYING)
            keep(SoulEntities.PROP_POSE, (Double) data[5]);
        }
        removedRiders = new java.util.concurrent.CopyOnWriteArrayList<>();
        removedGoals = (VMobGoals.Draft) data[9];
        // last: other threads answer from the kept state from here on
        removedData = java.util.Collections.synchronizedMap(before);
        share(unloaded);
    }

    /** Shares the kept state with the entity's other facades ({@link #adoptRemoved}). */
    private void share(boolean unloaded) {
        if (unloaded) {
            unloadedAt = System.nanoTime();
            life = ++lives;
        }
        REMOVED.put(uuid, this);
    }

    /** Counts the unloads of entities whose state is kept: an entity unloaded may load again, a removed one does not. */
    private static volatile int lives;

    /** Of a facade that keeps an unloaded entity's state: its number in {@link #lives} (0: removed for good) and when. */
    int life;

    private long unloadedAt;
    /** Whether a plugin removed the unloaded entity ({@link UnloadedEntities#remove}). */
    volatile boolean removeAsked;
    /** {@link #lives} when this facade was made. */
    private final int madeIn = lives;

    /** Whether the state {@code from} keeps is of this facade's entity, not of the same one before it loaded again. */
    private boolean sameLife(VEntityCommon from) {
        return from.life == 0
                || madeIn < from.life
                || System.nanoTime() - from.unloadedAt < 1_000_000_000L && goneNow();
    }

    /**
     * The facades that removed their entity ({@link #keepData}), by UUID, the latest few: Paper
     * has one object per entity, so another facade of a removed entity (the one its event holds)
     * answers from the same kept state ({@link #adoptRemoved}).
     */
    static final java.util.Map<UUID, VEntityCommon> REMOVED =
            java.util.Collections.synchronizedMap(new java.util.LinkedHashMap<>() {
                @Override
                protected boolean removeEldestEntry(java.util.Map.Entry<UUID, VEntityCommon> eldest) {
                    return size() > 256;
                }
            });

    /**
     * Whether this facade answers as a removed entity: it removed it, or another facade did
     * ({@link #REMOVED}) and this one now shares that facade's kept state. Never a player: its
     * object lives on through world changes, and the facade its viewers' untrack event holds does not.
     */
    final boolean adoptRemoved() {
        if (removedData != null) {
            return true;
        }
        if (this instanceof org.bukkit.entity.Player) {
            return false;
        }
        Leaving leaving = LEAVING.get(uuid);
        if (leaving != null && goneNow()) {
            leaving.entity.keepAtRemoval(leaving.data);
            if (removedData != null) return true;
        }
        VEntityCommon from = REMOVED.get(uuid);
        if (from == null || from == this || from.removedData == null || !sameLife(from)) {
            return false;
        }
        shareGone(from);
        removedData = from.removedData;
        return true;
    }

    /** {@link #adoptRemoved} where the server has not said that the entity is gone: an unloaded one may be loaded again. */
    final boolean removedNow() {
        if (removedData != null) {
            return true;
        }
        VEntityCommon from = REMOVED.get(uuid);
        return from != null && (from.life == 0 || goneNow()) && adoptRemoved();
    }

    /**
     * The server reports that the entity left its world (removed, unloaded) from {@code at}:
     * this facade answers as Paper's removed entity from there on, sharing the kept state of a
     * facade that removed it ({@link #adoptRemoved}). A player stays: Paper keeps its object
     * through respawns and world changes, and an ended session answers from its own final state.
     */
    final void leftWorld(org.bukkit.Location at) {
        if (this instanceof org.bukkit.entity.Player || adoptRemoved()) {
            return;
        }
        remember(at.getWorld(), at.getX(), at.getY(), at.getZ(), at.getYaw(), at.getPitch());
        removedRiders = new java.util.concurrent.CopyOnWriteArrayList<>();
        removedData = java.util.Collections.synchronizedMap(new java.util.HashMap<>());
        share(true);
    }

    /**
     * The data of an entity this facade removed ({@link #remove}): Paper's removed entity keeps
     * its fields, so plugins read back what it had and what they set since. Null while the
     * entity is in its world.
     */
    volatile java.util.Map<String, Object> removedData;

    /** The callback ({@link Ctx#outermost}) in which a plugin removed this entity; 0 for none. */
    private long removedIn;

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
        if (!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)) {
            // as Paper: Vanilla's entity lookup in a box without finite bounds finds none
            return new ArrayList<>();
        }
        // in the world it is in now (a player that changed worlds keeps its first facade)
        org.bukkit.Location at = getLocation();
        VWorld in = at.getWorld() instanceof VWorld now ? now : world;
        List<Entity> result = new ArrayList<>(in.getNearbyEntities(at, x, y, z));
        result.remove(this);
        return result;
    }

    // ----- Vehicles

    @Override
    public Entity getVehicle() {
        if (removedData != null) return UnloadedEntities.vehicle(this);
        if (LoginPlayer.of(this) != null || VWorldGaps.Unspawned.isUnspawned(this)) return null;
        if (packetOnly()) return PacketEntities.vehicle((VEntity) this);
        checkReadable();
        var s = Native.scratch();
        MemorySegment out = s.alloc(SoulCore.Uuid.SIZE);
        int status = SoulEntities.vehicle(Ctx.current(), s.uuid(uuid), out);
        if (status == SoulCore.STATUS_NOT_FOUND) {
            if (queuedSpawn() == null) requirePresent();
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
        if (!isInsideVehicle()) return false;
        if (packetOnly()) return PacketEntities.dismount((VEntity) this);
        if (UnloadedEntities.left(this)) return UnloadedEntities.act(this, VEntity::leaveVehicle);
        PaperRefusals.syncEvent(
                getVehicle() instanceof org.bukkit.entity.Vehicle ? "VehicleExitEvent" : "EntityDismountEvent");
        VehicleEvents.moved(uuid);
        var s = Native.scratch();
        return SoulEntities.dismount(Ctx.current(), s.uuid(uuid)) == SoulCore.STATUS_OK;
    }

    @Override
    public boolean addPassenger(Entity passenger) {
        if (passenger == null) {
            return false;
        }
        checkSession();
        if (passenger instanceof VEntity v) v.checkSession();
        if (passenger.equals(this)) {
            throw new IllegalArgumentException("Entity cannot ride itself.");
        }
        if (UnloadedEntities.left(this)) return UnloadedEntities.mount(this, passenger);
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
        if (packetOnly() || passenger instanceof VEntity v && v.packetOnly()) {
            return passenger instanceof VEntity rider && PacketEntities.mount(rider, (VEntity) this);
        }
        var s = Native.scratch();
        if (VWorldGaps.Unspawned.isUnspawned(this)
                || VWorldGaps.Unspawned.isUnspawned(passenger)
                || passenger instanceof VEntity v && v.removedData != null) return false;
        PaperRefusals.syncEvent("EntityMountEvent");
        MemorySegment rider = s.uuid(passenger.getUniqueId());
        int status = SoulEntities.mount(Ctx.current(), rider, s.uuid(uuid));
        return status == SoulCore.STATUS_OK;
    }

    @Override
    public boolean removePassenger(Entity passenger) {
        VEntityKinds.notNull(passenger, "Entity");
        List<Entity> riders = removedRiders;
        boolean left = UnloadedEntities.left(this);
        if (riders != null && !left) {
            riders.remove(passenger);
            return true;
        }
        checkSession();
        if ((left || packetOnly() || there()) && equals(passenger.getVehicle())) {
            passenger.leaveVehicle();
        }
        // as Paper: true also when it did not ride this entity
        return true;
    }

    @Override
    public boolean eject() {
        List<Entity> riders = removedRiders;
        if (riders != null && !UnloadedEntities.left(this)) {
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
        // a command minecart answers with the name of its command block, "@" without one
        if (this instanceof org.bukkit.entity.minecart.CommandMinecart
                && NativeProps.hasEntities28()
                && VEntityTraits.placed(this)) {
            String json =
                    NativeProps.actText(this, SoulEntities.ENTITY_ACTION_COMMAND_BLOCK_NAME, "CommandMinecart.getName");
            return json.isEmpty()
                    ? "@"
                    : Texts.toLegacy(net.kyori.adventure.text.serializer.gson.GsonComponentSerializer.gson()
                            .deserialize(json));
        }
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

    /**
     * Vanilla's name of an entity without a custom one: its type's, a dropped item's that of its stack, a command
     * minecart's "@", a villager's its profession, a falling block's with its block.
     */
    private net.kyori.adventure.text.Component typeName() {
        if (this instanceof org.bukkit.entity.Item item) {
            return net.kyori.adventure.text.Component.translatable(
                    item.getItemStack().translationKey());
        }
        // a command minecart answers with the name of its command block, "@" without one
        if (this instanceof org.bukkit.entity.minecart.CommandMinecart) {
            return net.kyori.adventure.text.Component.text("@");
        }
        if (this instanceof org.bukkit.entity.Villager villager) {
            return net.kyori.adventure.text.Component.translatable(
                    villager.getProfession().translationKey());
        }
        if (this instanceof org.bukkit.entity.FallingBlock falling) {
            return net.kyori.adventure.text.Component.translatable(
                    "entity.minecraft.falling_block_type",
                    net.kyori.adventure.text.Component.translatable(
                            falling.getBlockData().getMaterial().translationKey()));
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

    /** Whether the custom name is one of the saved values kept here: the server does not have the entity. */
    private boolean nameInData() {
        return removedData != null
                || packetOnly()
                || VEntityKinds.detached(this) != null
                || LoginPlayer.of(this) != null;
    }

    @Override
    public net.kyori.adventure.text.Component customName() {
        var s = Native.scratch();
        if (nameInData()) return VTileState.textOf(nbt().get("CustomName"));
        checkReadable();
        int[] status = new int[1];
        String json = Native.readString(buf -> status[0] = SoulEntities.name(Ctx.current(), s.uuid(uuid), buf));
        // An entity a spawn event announced (a struck bolt) is not in the world before the event
        // ends, nor readable while the world is busy adding it: it has no name of its own yet, in
        // every stage of the event (each stage is a read epoch of its own).
        if (status[0] == SoulCore.STATUS_NOT_FOUND) {
            if (leftDuringRead()) return customName();
            if (queuedSpawn() instanceof java.util.Map<String, Object> data)
                return VTileState.textOf(data.get("CustomName"));
            if (pendingEpoch < 0) requirePresent();
            return null;
        }
        if (status[0] == SoulCore.STATUS_WRONG_OWNER && pendingEpoch >= 0) return null;
        Ctx.check(status[0], "Entity.customName");
        return net.kyori.adventure.text.serializer.gson.GsonComponentSerializer.gson()
                .deserialize(json);
    }

    @Override
    public void customName(net.kyori.adventure.text.Component name) {
        if (nameInData()) {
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
        if (queuedSpawn() instanceof java.util.Map<String, Object> data) {
            if (name == null) data.remove("CustomName");
            else data.put("CustomName", VEntityKinds.textNbt(name));
        }
    }

    @Override
    @SuppressWarnings("deprecation")
    public String getCustomName() {
        net.kyori.adventure.text.Component c = customName();
        return c == null ? null : Texts.toLegacy(c);
    }

    @Override
    @SuppressWarnings("deprecation")
    public void setCustomName(String name) {
        customName(name == null || name.isEmpty() ? null : Texts.fromString(name));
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
        java.util.Set<String> tags = getScoreboardTags();
        if (tags.size() >= 1024 || !tags.add(tag)) {
            return false;
        }
        return writeTags(tags);
    }

    @Override
    public boolean removeScoreboardTag(String tag) {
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
        if (VEntityKinds.detached(this) != null && getOwnerUniqueId() != null) return true;
        return prop(SoulEntities.PROP_TAMED, 0) != 0;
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
        VPlayer player = Layer.server.shooter(owner);
        if (player != null) {
            return player;
        }
        Entity e = WorldEvents.entity(world, owner, null);
        return e instanceof org.bukkit.projectiles.ProjectileSource ps ? ps : null;
    }

    public double getHealth() {
        return prop(SoulEntities.PROP_HEALTH, 0);
    }

    public double getWidth() {
        return prop(SoulEntities.PROP_WIDTH, 0);
    }

    public double getHeight() {
        return prop(SoulEntities.PROP_HEIGHT, 0);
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

    /** No adult is more times as wide as its baby (the happy ghast: 4.2). */
    private static final double GROWN_WIDTH = 4.5;

    public int getAge() {
        if (ageless()) {
            // as Paper: -1 for a baby, 0 for an adult
            return isBaby() ? -1 : 0;
        }
        return (int) prop(SoulEntities.PROP_AGE, 0);
    }

    /** Zombies, piglins and zoglins are babies or not: they have no age. */
    private boolean ageless() {
        return this instanceof org.bukkit.entity.Zombie
                || this instanceof org.bukkit.entity.Piglin
                || this instanceof org.bukkit.entity.Zoglin;
    }

    public boolean isAdult() {
        return !isBaby();
    }

    /** A baby: NBT IsBaby for zombies and piglins, a negative age for animals and villagers. */
    public boolean isBaby() {
        if (ageless()) {
            Object flag = nbt().get("IsBaby");
            return Boolean.TRUE.equals(flag) || number(flag) != 0;
        }
        return prop(SoulEntities.PROP_AGE, 0) < 0;
    }

    public void setBaby(boolean baby) {
        if (!baby && Ctx.offMain() && isBaby()) growing(GROWN_WIDTH);
        // The ageless keep IsBaby; a prepared mob's data leaves it out, so the flag is written
        // even where it is not seen (Vanilla makes a spawned zombie a baby at random)
        if (ageless()) {
            mergeNbt("{IsBaby:" + baby + "}");
        } else if (baby != isBaby()) {
            setProp(SoulEntities.PROP_AGE, baby ? -24000 : 0, "Ageable.setAge");
        }
    }

    public void setBaby() {
        setBaby(true);
    }

    public void setAdult() {
        setBaby(false);
    }

    public void setAge(int age) {
        if (ageless()) {
            // as Paper: a negative age makes a baby, any other an adult
            setBaby(age < 0);
            return;
        }
        if (age >= 0 && Ctx.offMain() && isBaby()) growing(GROWN_WIDTH);
        setProp(SoulEntities.PROP_AGE, age, "Ageable.setAge");
    }

    /** Paper's: removed, or a living entity without health (its death animation plays). */
    public boolean isDead() {
        if (dying || outside) return true;
        if (packetOnly()) return !PacketEntities.alive((VEntity) this);
        if (staying && !Ctx.mine()) return false;
        if (removed()) {
            // Paper's is not dead while its chunk is only hidden
            return removedData == null || !UnloadedEntities.alive(this);
        }
        return this instanceof org.bukkit.entity.LivingEntity
                && !unadded
                && !awaitsSpawn()
                && VEntityKinds.detached(this) == null
                && !healthy();
    }

    /** Merges into the entity's data; a removed or dead entity keeps it as Paper's detached entity keeps its fields. */
    void mergeNbt(String snbt) {
        VEntityKinds.merge(this, VEntityKinds.compound(snbt));
    }
}

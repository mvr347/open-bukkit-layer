// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import java.util.ArrayList;
import java.util.List;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.phys.Vec3;
import org.bukkit.Location;
import org.bukkit.entity.Entity;
import org.bukkit.util.Vector;
import org.openbukkit.abi.SoulEntities;
import org.openbukkit.nms.PaperBridge;

/**
 * NMS mode: what the Bukkit object of a Mojang entity answers that a plugin never added to a world
 * and only sends as packets (CMI's chat bubbles, {@link VEntity#shadow}). As on Paper the Mojang
 * entity itself has the answers: the server knows no such entity. Only loaded for one.
 */
final class PacketEntities {
    private PacketEntities() {}

    private static net.minecraft.world.entity.Entity of(VEntity view) {
        return (net.minecraft.world.entity.Entity) view.shadow;
    }

    // ----- Place, motion, life

    static void location(VEntity view, Location into) {
        var e = of(view);
        into.set(e.getX(), e.getY(), e.getZ());
        into.setYaw(e.getYRot());
        into.setPitch(e.getXRot());
    }

    static void turn(VEntity view, float yaw, float pitch) {
        of(view).forceSetRotation(yaw, false, pitch, false);
    }

    static Vector velocity(VEntity view) {
        Vec3 v = of(view).getDeltaMovement();
        return new Vector(v.x, v.y, v.z);
    }

    static void setVelocity(VEntity view, Vector v) {
        of(view).setDeltaMovement(new Vec3(v.getX(), v.getY(), v.getZ()));
    }

    static boolean alive(VEntity view) {
        return of(view).isAlive();
    }

    static boolean removed(VEntity view) {
        return of(view).isRemoved();
    }

    /** Paper fires the removal event of an entity in no world too. */
    static void remove(VEntity view) {
        PaperRefusals.syncEvent("EntityRemoveEvent");
        ApiEvents.removedOutsideWorld(view);
        of(view).discard();
    }

    // ----- Riding: without events, which Paper fires only for a vehicle in a world

    private static Entity bukkit(net.minecraft.world.entity.Entity e) {
        return (Entity) PaperBridge.bukkitEntity(e);
    }

    static Entity vehicle(VEntity view) {
        var vehicle = of(view).getVehicle();
        return vehicle == null ? null : bukkit(vehicle);
    }

    static List<Entity> passengers(VEntity view) {
        List<Entity> riders = new ArrayList<>();
        for (var rider : of(view).getPassengers()) {
            riders.add(bukkit(rider));
        }
        return riders;
    }

    static boolean dismount(VEntity view) {
        of(view).stopRiding();
        return true;
    }

    /**
     * On an entity of the world it rides for everyone who sees that one ({@code
     * org.openbukkit.nms.PacketRiders}). False for one of the world on such an entity: the server
     * cannot seat it on what it does not have.
     */
    static boolean mount(VEntity rider, VEntity vehicle) {
        if (!rider.packetOnly()) return false;
        if (vehicle.packetOnly()) return of(rider).startRiding(of(vehicle), true, true);
        if (VWorldGaps.Unspawned.isUnspawned(vehicle) || !vehicle.there()) return false;
        VEntityBase.shadowsRide = true;
        return of(rider).startRiding((net.minecraft.world.entity.Entity) EntityHandles.of(vehicle), true, true);
    }

    /** Those that ride an entity of the world, after its own passengers. */
    static void riders(VEntityBase vehicle, List<Entity> into) {
        for (var rider : org.openbukkit.nms.Nms.packetRiders(vehicle.uuid)) {
            into.add(bukkit(rider));
        }
    }

    // ----- Properties

    /** A property of the Mojang entity; one it has no field for is what a plugin set, else a new entity's. */
    static double property(VEntity view, int prop, double fallback) {
        var e = of(view);
        if (e instanceof LivingEntity living) {
            switch (prop) {
                case SoulEntities.PROP_HEALTH:
                    return living.getHealth();
                case SoulEntities.PROP_MAX_HEALTH:
                    return living.getMaxHealth();
                case SoulEntities.PROP_ABSORPTION:
                    return living.getAbsorptionAmount();
                case SoulEntities.PROP_BODY_YAW:
                    return living.yBodyRot;
                case SoulEntities.PROP_GLIDING:
                    return flag(living.isFallFlying());
                case VEntityTraits.DEFAULT_GRAVITY:
                    return living.getAttributeValue(Attributes.GRAVITY);
                default:
            }
        }
        return switch (prop) {
            case SoulEntities.PROP_NETWORK_ID -> e.getId();
            case SoulEntities.PROP_POSE -> e.getPose().ordinal();
            case SoulEntities.PROP_ON_GROUND -> flag(e.onGround());
            case SoulEntities.PROP_SNEAKING -> flag(e.isShiftKeyDown());
            case SoulEntities.PROP_SPRINTING -> flag(e.isSprinting());
            case SoulEntities.PROP_SWIMMING -> flag(e.isSwimming());
            case SoulEntities.PROP_FIRE_TICKS -> e.getRemainingFireTicks();
            case SoulEntities.PROP_FREEZE_TICKS -> e.getTicksFrozen();
            case SoulEntities.PROP_NO_GRAVITY -> flag(e.isNoGravity());
            case SoulEntities.PROP_SILENT -> flag(e.isSilent());
            case SoulEntities.PROP_GLOWING -> flag(e.hasGlowingTag());
            case SoulEntities.PROP_CUSTOM_NAME_VISIBLE -> flag(e.isCustomNameVisible());
            case SoulEntities.PROP_INVULNERABLE -> flag(e.isInvulnerable());
            case SoulEntities.PROP_INVISIBLE -> flag(e.isInvisible());
            case SoulEntities.PROP_TICKS_LIVED -> e.tickCount;
            case SoulEntities.PROP_PORTAL_COOLDOWN -> e.getPortalCooldown();
            case SoulEntities.PROP_FALL_DISTANCE -> e.fallDistance;
            case SoulEntities.PROP_AIR -> e.getAirSupply();
            case SoulEntities.PROP_YAW -> e.getYRot();
            case SoulEntities.PROP_PITCH -> e.getXRot();
            case SoulEntities.PROP_HEAD_YAW -> e.getYHeadRot();
            case SoulEntities.PROP_WIDTH -> e.getBbWidth();
            case SoulEntities.PROP_HEIGHT -> e.getBbHeight();
            case VEntityTraits.NO_PHYSICS -> flag(e.noPhysics);
            default -> {
                Double set = view.keptValue(prop);
                yield set != null ? set : DraftProps.fresh(view, prop, fallback);
            }
        };
    }

    private static double flag(boolean on) {
        return on ? 1 : 0;
    }

    static void setProperty(VEntity view, int prop, double value) {
        var e = of(view);
        boolean on = value != 0;
        switch (prop) {
            case SoulEntities.PROP_POSE -> e.setPose(net.minecraft.world.entity.Pose.values()[(int) value]);
            case SoulEntities.PROP_ON_GROUND -> e.setOnGround(on);
            case SoulEntities.PROP_SNEAKING -> e.setShiftKeyDown(on);
            case SoulEntities.PROP_SPRINTING -> e.setSprinting(on);
            case SoulEntities.PROP_SWIMMING -> e.setSwimming(on);
            case SoulEntities.PROP_FIRE_TICKS -> e.setRemainingFireTicks((int) value);
            case SoulEntities.PROP_FREEZE_TICKS -> e.setTicksFrozen((int) value);
            case SoulEntities.PROP_NO_GRAVITY -> e.setNoGravity(on);
            case SoulEntities.PROP_SILENT -> e.setSilent(on);
            case SoulEntities.PROP_GLOWING -> e.setGlowingTag(on);
            case SoulEntities.PROP_CUSTOM_NAME_VISIBLE -> e.setCustomNameVisible(on);
            case SoulEntities.PROP_INVULNERABLE -> VEntityKinds.merge(view, "Invulnerable", VEntityKinds.b(on));
            case SoulEntities.PROP_INVISIBLE -> e.setInvisible(on);
            case SoulEntities.PROP_TICKS_LIVED -> e.tickCount = (int) value;
            case SoulEntities.PROP_PORTAL_COOLDOWN -> e.setPortalCooldown((int) value);
            case SoulEntities.PROP_FALL_DISTANCE -> e.fallDistance = value;
            case SoulEntities.PROP_AIR -> e.setAirSupply((int) value);
            case SoulEntities.PROP_HEAD_YAW -> e.setYHeadRot((float) value);
            case SoulEntities.PROP_BODY_YAW -> e.setYBodyRot((float) value);
            case VEntityTraits.NO_PHYSICS -> e.noPhysics = on;
            default -> {
                if (e instanceof LivingEntity living && prop == SoulEntities.PROP_HEALTH) {
                    living.setHealth((float) value);
                } else if (e instanceof LivingEntity living && prop == SoulEntities.PROP_ABSORPTION) {
                    living.setAbsorptionAmount((float) value);
                } else {
                    view.keep(prop, value);
                }
            }
        }
    }

    // ----- Effects of a mob

    static boolean addEffect(VEntity view, org.bukkit.potion.PotionEffect effect) {
        return of(view) instanceof LivingEntity living
                && living.addEffect(org.bukkit.craftbukkit.potion.CraftPotionUtil.fromBukkit(effect));
    }

    @SuppressWarnings("unchecked")
    static boolean removeEffect(VEntity view, org.bukkit.potion.PotionEffectType type) {
        var effect = (net.minecraft.core.Holder<net.minecraft.world.effect.MobEffect>)
                org.bukkit.craftbukkit.potion.CraftPotionEffectType.bukkitToMinecraftHolder(type);
        return of(view) instanceof LivingEntity living && living.removeEffect(effect);
    }

    // ----- Into the world

    /** Paper's {@code spawnAt}: the Mojang entity itself is added; the spawn event has the reason of any it adds. */
    static boolean spawnAt(VEntity view, Location at) {
        var e = of(view);
        var level = (net.minecraft.server.level.ServerLevel) NmsBridge.level((VWorld) at.getWorld());
        if (e.level() != level) {
            // Paper sets the level under who rides it; here they would be left in two worlds
            e.stopRiding();
            e.ejectPassengers();
            org.openbukkit.nms.Nms.setLevel(e, level);
        }
        e.setPos(at.getX(), at.getY(), at.getZ());
        e.forceSetRotation(at.getYaw(), false, at.getPitch(), false);
        return level.addFreshEntity(e);
    }

    // ----- Persistent data

    /** Its persistent data, which Mojang's entity has no field for. */
    static VPersistentData values(VEntity view) {
        synchronized (view) {
            if (view.shadowValues == null) view.shadowValues = new VPersistentData();
            return view.shadowValues;
        }
    }

    /** The entity is in the world now: the server keeps its persistent data from here on. */
    static void adopted(VEntity view) {
        VPersistentData values = view.shadowValues;
        view.shadowValues = null;
        if (values == null || values.isEmpty()) return;
        try {
            values.copyTo(view.getPersistentDataContainer(), true);
        } catch (IllegalStateException queued) {
            // the server adds it after this callback
            Layer.server.scheduler.onWorld(view.world.id, () -> values.copyTo(view.getPersistentDataContainer(), true));
        }
    }
}

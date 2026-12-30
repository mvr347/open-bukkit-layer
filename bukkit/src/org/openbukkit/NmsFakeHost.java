// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.JAVA_INT;

import java.lang.foreign.MemorySegment;
import java.util.UUID;
import org.openbukkit.abi.*;
import org.openbukkit.jvm.Native;
import org.openbukkit.nms.NmsHost;

/**
 * {@link NmsBridge}'s part for players without a client: a bot plugin's own players, placed and
 * removed through Soulshale's {@code soulshale.fakeplayers}, and the packets their listeners get.
 */
abstract class NmsFakeHost implements NmsHost {
    @Override
    public int placeFake(
            UUID id,
            String name,
            String properties,
            String dimension,
            double x,
            double y,
            double z,
            float yaw,
            float pitch,
            int viewDistance) {
        if (!SoulFakePlayers.available()) {
            return FAKE_UNSUPPORTED;
        }
        VWorld world = null;
        for (org.bukkit.World w : Layer.server.getWorlds()) {
            if (((VWorld) w).dimensionKey().equals(dimension)) {
                world = (VWorld) w;
            }
        }
        if (world == null) {
            return SoulCore.STATUS_NOT_FOUND;
        }
        var s = Native.scratch();
        MemorySegment spec = s.alloc(SoulFakePlayers.FakePlayerSpec.SIZE);
        spec.set(JAVA_INT, SoulFakePlayers.FakePlayerSpec.size, (int) SoulFakePlayers.FakePlayerSpec.SIZE);
        spec.asSlice(SoulFakePlayers.FakePlayerSpec.id, SoulCore.Uuid.SIZE).copyFrom(s.uuid(id));
        spec.asSlice(SoulFakePlayers.FakePlayerSpec.name, SoulCore.Str.SIZE).copyFrom(s.str(name));
        spec.asSlice(SoulFakePlayers.FakePlayerSpec.properties, SoulCore.Str.SIZE)
                .copyFrom(s.str(properties));
        spec.asSlice(SoulFakePlayers.FakePlayerSpec.at, SoulCore.Location.SIZE)
                .copyFrom(s.location(world.handle, x, y, z, yaw, pitch));
        spec.set(JAVA_INT, SoulFakePlayers.FakePlayerSpec.view_distance, viewDistance);
        return SoulFakePlayers.place(Ctx.current(), spec);
    }

    @Override
    public void placing(UUID id, String name, String dimension, double x, double y, double z, float yaw, float pitch) {
        Layer.server.placing(id, name, new org.bukkit.Location(NmsBridge.world(dimension), x, y, z, yaw, pitch));
    }

    @Override
    public void placingFailed(UUID id) {
        Layer.server.placingFailed(id);
    }

    @Override
    public boolean removeFake(UUID id) {
        return SoulFakePlayers.available()
                && SoulFakePlayers.remove(Ctx.current(), Native.scratch().uuid(id)) == SoulCore.STATUS_OK;
    }

    @Override
    public byte[] takeFakePacket(UUID id) {
        if (SoulFakePlayers.hostMinor() < 1) {
            return null;
        }
        var s = Native.scratch();
        MemorySegment out = Native.sink(s);
        if (SoulFakePlayers.take_packet(Ctx.current(), s.uuid(id), out) != SoulCore.STATUS_OK) {
            return null;
        }
        byte[] body = Native.sunkBytes();
        return body.length == 0 ? null : body;
    }

    /** A placed player's mirror and its motion before an event's listeners ran. */
    record Motion(
            VPlayer player, net.minecraft.server.level.ServerPlayer mirror, net.minecraft.world.phys.Vec3 before) {}

    /** The motion of {@code entity}'s mirror when it is a placed player; null for any other entity. */
    static Motion motion(org.bukkit.entity.Entity entity) {
        var mirror = entity instanceof VPlayer p ? org.openbukkit.nms.Nms.placedMirror(p.getUniqueId()) : null;
        return mirror == null ? null : new Motion((VPlayer) entity, mirror, mirror.getDeltaMovement());
    }

    /**
     * After an event's listeners: a motion they set on the mirror itself ({@code setDeltaMovement},
     * as bot plugins do on a hit) goes to Soulshale's player, as on Paper, where it is the player's
     * own and the knockback after the event starts from it.
     */
    static void motionSet(Motion m) {
        var now = m.mirror.getDeltaMovement();
        if (!now.equals(m.before)) {
            m.player.setVelocity(new org.bukkit.util.Vector(now.x, now.y, now.z));
            org.openbukkit.nms.Nms.motionSet(m.mirror);
        }
    }

    @Override
    public net.minecraft.world.phys.Vec3 velocity(UUID player) {
        var v = Layer.server.getPlayer(player) instanceof VPlayer p ? p.getVelocity() : null;
        return v == null ? null : new net.minecraft.world.phys.Vec3(v.getX(), v.getY(), v.getZ());
    }

    @Override
    public void betweenTicks(Runnable task) {
        Layer.server.scheduler.betweenTicks(task);
    }

    @Override
    public boolean receivePacket(UUID player, byte[] body) {
        var s = Native.scratch();
        return SoulNetwork.receive(Native.plugin, s.uuid(player), ServerPackets.bytes(s, body), 0)
                == SoulCore.STATUS_OK;
    }

    // ----- A bot plugin's player that ticks itself (nms.FakeActions)

    @Override
    public Vitals vitals(UUID id) {
        if (!(Layer.server.getPlayer(id) instanceof VPlayer p)) {
            return null;
        }
        return new Vitals(
                (float) p.getHealth(),
                (float) p.getAbsorptionAmount(),
                p.getFoodLevel(),
                p.getSaturation(),
                p.getNoDamageTicks(),
                p.isDead());
    }

    @Override
    public void vitals(UUID id, Vitals before, Vitals now) {
        if (!(Layer.server.getPlayer(id) instanceof VPlayer p)) {
            return;
        }
        if (now.health() != before.health()) {
            if (p.isDead() && now.health() > 0) {
                p.spigot().respawn();
            }
            p.setHealth(now.health());
        }
        if (now.absorption() != before.absorption()) {
            p.setAbsorptionAmount(now.absorption());
        }
        if (now.food() != before.food()) {
            p.setFoodLevel(now.food());
        }
        if (now.saturation() != before.saturation()) {
            p.setSaturation(now.saturation());
        }
    }

    @Override
    public void stance(UUID id, int slot, boolean sprinting, boolean sneaking) {
        if (Layer.server.getPlayer(id) instanceof VPlayer p) {
            if (p.getInventory().getHeldItemSlot() != slot) {
                p.getInventory().setHeldItemSlot(slot);
            }
            p.setSprinting(sprinting);
            p.setSneaking(sneaking);
        }
    }

    @Override
    public boolean sprinting(UUID id) {
        return Layer.server.getPlayer(id) instanceof VPlayer p && p.isSprinting();
    }

    @Override
    public void swing(UUID id, boolean offHand) {
        if (Layer.server.getPlayer(id) instanceof VPlayer p) {
            if (offHand) {
                p.swingOffHand();
            } else {
                p.swingMainHand();
            }
        }
    }

    @Override
    public boolean attack(UUID id, net.minecraft.world.entity.Entity target) {
        if (!(Layer.server.getPlayer(id) instanceof VPlayer p)
                || !(bukkitEntity(target) instanceof org.bukkit.entity.Entity victim)
                || !victim.getWorld().equals(p.getWorld())) {
            return false;
        }
        p.attack(victim);
        return true;
    }

    @Override
    public boolean hurt(UUID id, net.minecraft.world.damagesource.DamageSource source, float amount) {
        if (!(Layer.server.getPlayer(id) instanceof VPlayer p) || p.isDead()) {
            return false;
        }
        var type = org.bukkit.Registry.DAMAGE_TYPE.get(org.bukkit.NamespacedKey.fromString(
                source.typeHolder().unwrapKey().orElseThrow().identifier().toString()));
        var built = org.bukkit.damage.DamageSource.builder(type);
        if (source.getEntity() != null && bukkitEntity(source.getEntity()) instanceof org.bukkit.entity.Entity e) {
            built.withCausingEntity(e);
        }
        if (source.getDirectEntity() != null
                && bukkitEntity(source.getDirectEntity()) instanceof org.bukkit.entity.Entity e) {
            built.withDirectEntity(e);
        }
        double before = p.getHealth() + p.getAbsorptionAmount();
        p.damage(amount, built.build());
        return p.isDead() || p.getHealth() + p.getAbsorptionAmount() < before;
    }

    @Override
    public java.util.List<net.minecraft.world.effect.MobEffectInstance> effects(UUID id) {
        if (!(Layer.server.getPlayer(id) instanceof VPlayer p)) {
            return null;
        }
        java.util.List<net.minecraft.world.effect.MobEffectInstance> out = new java.util.ArrayList<>();
        for (org.bukkit.potion.PotionEffect e : p.getActivePotionEffects()) {
            var type = effectType(e.getType());
            if (type != null) {
                out.add(new net.minecraft.world.effect.MobEffectInstance(
                        type, e.getDuration(), e.getAmplifier(), e.isAmbient(), e.hasParticles(), e.hasIcon()));
            }
        }
        return out;
    }

    @SuppressWarnings("unchecked")
    private static net.minecraft.core.Holder<net.minecraft.world.effect.MobEffect> effectType(
            org.bukkit.potion.PotionEffectType type) {
        return (net.minecraft.core.Holder<net.minecraft.world.effect.MobEffect>)
                NmsRegistries.registryHolder("mob_effect", type.getKey());
    }

    private static org.bukkit.potion.PotionEffectType effectType(
            net.minecraft.core.Holder<net.minecraft.world.effect.MobEffect> type) {
        return org.bukkit.Registry.EFFECT.get(org.bukkit.NamespacedKey.fromString(
                type.unwrapKey().orElseThrow().identifier().toString()));
    }

    @Override
    public boolean addEffect(UUID id, net.minecraft.world.effect.MobEffectInstance e) {
        var type = effectType(e.getEffect());
        return type != null
                && Layer.server.getPlayer(id) instanceof VPlayer p
                && PotionEffects.byItself(() -> p.addPotionEffect(new org.bukkit.potion.PotionEffect(
                        type, e.getDuration(), e.getAmplifier(), e.isAmbient(), e.isVisible(), e.showIcon())));
    }

    @Override
    public boolean removeEffect(UUID id, net.minecraft.core.Holder<net.minecraft.world.effect.MobEffect> effect) {
        if (!(Layer.server.getPlayer(id) instanceof VPlayer p)) {
            return false;
        }
        if (effect == null) {
            return PotionEffects.byItself(p::clearActivePotionEffects);
        }
        var type = effectType(effect);
        return type != null
                && p.hasPotionEffect(type)
                && PotionEffects.byItself(() -> {
                    p.removePotionEffect(type);
                    return !p.hasPotionEffect(type);
                });
    }

    @Override
    public net.minecraft.world.damagesource.DamageSource lastDamage(UUID id) {
        var last = Layer.server.getPlayer(id) instanceof VPlayer p ? p.getLastDamageCause() : null;
        var source = last != null
                ? last.getDamageSource()
                : org.bukkit.damage.DamageSource.builder(org.bukkit.damage.DamageType.GENERIC)
                        .build();
        return (net.minecraft.world.damagesource.DamageSource) NmsBridge.damageSource(source);
    }

    @Override
    public void tickFailed(UUID id, Throwable error) {
        org.bukkit.entity.Player p = Layer.server.getPlayer(id);
        var at = p == null ? null : p.getLocation();
        String message = "Entity threw exception at "
                + (at == null ? id : at.getWorld().getName() + ":" + at.getX() + "," + at.getY() + "," + at.getZ());
        Layer.server.getLogger().log(java.util.logging.Level.SEVERE, message, error);
        Layer.server
                .getPluginManager()
                .callEvent(new com.destroystokyo.paper.event.server.ServerExceptionEvent(
                        new com.destroystokyo.paper.exception.ServerInternalException(message, error)));
    }
}

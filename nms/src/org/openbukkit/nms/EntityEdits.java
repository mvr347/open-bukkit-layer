// SPDX-License-Identifier: Apache-2.0
package org.openbukkit.nms;

import com.google.common.collect.ImmutableList;
import com.mojang.serialization.MapCodec;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtIo;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Mth;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.decoration.HangingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.storage.TagValueInput;
import net.minecraft.world.level.storage.TagValueOutput;
import net.minecraft.world.level.storage.ValueOutput;

/**
 * What Mojang's entity code does with the mirror of an entity ({@link Mirrors}), done to
 * Soulshale's entity, and what it reads of it. {@code boot.EntityHooks} puts the calls into
 * Mojang's classes. Places and rotations are collected and go to the server together before
 * anything reads the world ({@link EditHost#defer}): a plugin's {@code snapTo} is three setters.
 * Entities that are no mirror (a plugin's own that is not in a world) stay Mojang's alone, and so
 * does everything off the thread that runs the callback.
 */
public final class EntityEdits {
    private EntityEdits() {}

    private static final int POSITION = 1;
    private static final int ROTATION = 2;
    private static final int HEAD = 4;
    private static final int BODY = 8;

    /** What a plugin changed on mirrors since the last flush. */
    private static Map<Entity, Integer> pending = new LinkedHashMap<>();

    /** Whether the layer itself changes a mirror (it brings it up to date): nothing goes to the server. */
    private static boolean quiet;

    /** The fields {@code boot.MirrorMembers} adds to {@code Entity}: when a mirror last read its riding and its custom data. */
    private static final VarHandle RIDING = field("openbukkitRidingRead");

    private static final VarHandle DATA = field("openbukkitDataRead");

    private static VarHandle field(String name) {
        try {
            return MethodHandles.publicLookup().findVarHandle(Entity.class, name, long.class);
        } catch (ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    /** The server's side for the mirror {@code e} on the thread that runs the callback; null for any other entity. */
    private static EntityHost host(Entity e) {
        if (quiet || !(e.level() instanceof ShadowLevel)) {
            return null;
        }
        EntityHost host = Nms.host().entityData();
        return host != null && host.owned() && Mirrors.isMirror(e) ? host : null;
    }

    /** {@link #host} of a mirror that is not a player's: a player's place and data go their own way. */
    private static EntityHost entityHost(Entity e) {
        return e instanceof Player ? null : host(e);
    }

    // ----- Place and rotation

    public static void moved(Object entity) {
        record((Entity) entity, POSITION);
    }

    public static void turned(Object entity) {
        record((Entity) entity, ROTATION);
    }

    public static void headTurned(Object entity) {
        record((Entity) entity, HEAD);
    }

    public static void bodyTurned(Object entity) {
        record((Entity) entity, BODY);
    }

    /** A hanging entity got another direction or (an item frame) another rotation of its item. */
    public static void hung(Object entity, Object direction) {
        record((Entity) entity, POSITION);
    }

    public static void hung(Object entity) {
        record((Entity) entity, POSITION);
    }

    private static void record(Entity e, int what) {
        EntityHost host = entityHost(e);
        if (host == null) {
            return;
        }
        if (pending.isEmpty()) {
            host.defer(EntityEdits::flush);
        }
        pending.merge(e, what, (a, b) -> a | b);
    }

    private static void flush() {
        Map<Entity, Integer> all = pending;
        pending = new LinkedHashMap<>();
        for (Map.Entry<Entity, Integer> change : all.entrySet()) {
            Entity e = change.getKey();
            EntityHost host = e.isRemoved() ? null : entityHost(e);
            if (host == null) {
                continue;
            }
            int what = change.getValue();
            if (e instanceof HangingEntity) {
                hang(host, e);
                continue;
            }
            if ((what & (POSITION | ROTATION)) != 0) {
                host.move(e.getUUID(), (what & POSITION) != 0, e.getX(), e.getY(), e.getZ(), e.getYRot(), e.getXRot());
            }
            if ((what & HEAD) != 0) {
                host.turnHead(e.getUUID(), e.getYHeadRot());
            }
            if ((what & BODY) != 0 && e instanceof LivingEntity living) {
                host.turnBody(e.getUUID(), living.yBodyRot);
            }
        }
    }

    private static final List<String> HANGING =
            List.of("Pos", "Rotation", "block_pos", "Facing", "facing", "ItemRotation");

    /** The block, direction and item rotation of a hanging entity, from which its place follows. */
    private static void hang(EntityHost host, Entity e) {
        CompoundTag own = own(e);
        CompoundTag change = new CompoundTag();
        for (String key : HANGING) {
            if (own.get(key) != null) {
                change.put(key, own.get(key));
            }
        }
        host.merge(e.getUUID(), bytes(change));
        // The direction set the rotation again, as it does when Mojang's class loads it.
        host.move(e.getUUID(), false, e.getX(), e.getY(), e.getZ(), e.getYRot(), e.getXRot());
    }

    /**
     * Brings the mirror of an entity to the place the server reports. A hanging entity's place
     * follows from its direction, so one that is elsewhere takes all its data.
     */
    static void place(Entity e, NmsHost.Entity info) {
        if (e instanceof HangingEntity) {
            boolean there = Math.abs(e.getX() - info.x()) < 1e-4
                    && Math.abs(e.getY() - info.y()) < 1e-4
                    && Math.abs(e.getZ() - info.z()) < 1e-4
                    && Math.abs(Mth.wrapDegrees(e.getYRot() - info.yaw())) < 1e-2
                    && Math.abs(Mth.wrapDegrees(e.getXRot() - info.pitch())) < 1e-2;
            if (there || refresh(e)) {
                return;
            }
        }
        EntityHost host = Nms.host().entityData();
        if (host == null || !host.owned()) {
            e.snapTo(info.x(), info.y(), info.z(), info.yaw(), info.pitch());
            return;
        }
        boolean before = quiet;
        quiet = true;
        try {
            e.snapTo(info.x(), info.y(), info.z(), info.yaw(), info.pitch());
        } finally {
            quiet = before;
        }
    }

    /** A plugin asked for this one entity: what it reads next is what the server has now. */
    static void asked(Entity e) {
        DATA.set(e, 0L);
        if (e instanceof HangingEntity && pending.get(e) == null) {
            refresh(e);
        }
    }

    /** Loads the server's data into a mirror; false when that is not possible here. */
    private static boolean refresh(Entity e) {
        EntityHost host = entityHost(e);
        CompoundTag data = host == null ? null : read(host.data(e.getUUID()));
        if (data == null) {
            return false;
        }
        boolean before = quiet;
        quiet = true;
        try {
            e.load(TagValueInput.create(ProblemReporter.DISCARDING, e.registryAccess(), data));
            // Its direction set the rotation again; the server's may be another since.
            ListTag rotation = data.getListOrEmpty("Rotation");
            e.setYRot(rotation.getFloatOr(0, e.getYRot()));
            e.setXRot(rotation.getFloatOr(1, e.getXRot()));
        } finally {
            quiet = before;
        }
        return true;
    }

    // ----- Data

    /** {@code Entity.saveWithoutId(output)}: a mirror has its place only, the server all data. True when it wrote them. */
    public static boolean save(Object entity, Object output) {
        Entity e = (Entity) entity;
        EntityHost host = entityHost(e);
        CompoundTag data = host == null ? null : read(host.data(e.getUUID()));
        if (data == null) {
            return false;
        }
        ((ValueOutput) output).store(MapCodec.assumeMapUnsafe(CompoundTag.CODEC), data);
        return true;
    }

    /** {@code Entity.load(input)} ran: the data goes to the server's entity. */
    public static void loaded(Object entity, Object input) {
        Entity e = (Entity) entity;
        EntityHost host = entityHost(e);
        if (host == null) {
            return;
        }
        // The data names its place and rotation: what the load itself set is in it.
        pending.remove(e);
        CompoundTag data =
                input instanceof TagValueInput ? (CompoundTag) Fields.get(input, TagValueInput.class, "input") : own(e);
        host.load(e.getUUID(), bytes(data));
        DATA.set(e, 0L);
    }

    /** How long a mirror answers its custom data without asking: plugins read all markers every tick. */
    private static final long DATA_NANOS = 250_000_000L;

    /** {@code Entity.get(component)}: the custom data of a mirror ({@code data} of a marker) are the server's. */
    public static void component(Object entity, Object type) {
        if (type != DataComponents.CUSTOM_DATA) {
            return;
        }
        Entity e = (Entity) entity;
        EntityHost host = entityHost(e);
        long now = System.nanoTime() | 1;
        long read = host == null ? 0 : (long) DATA.get(e);
        if (host == null || read != 0 && now - read < DATA_NANOS) {
            return;
        }
        CompoundTag data = read(host.data(e.getUUID()));
        if (data != null) {
            CustomData custom = data.getCompound("data").map(CustomData::of).orElse(CustomData.EMPTY);
            Fields.set(e, Entity.class, "customData", custom);
            DATA.set(e, now);
        }
    }

    /** What Mojang's own code saves of an entity object. */
    private static CompoundTag own(Entity e) {
        boolean before = quiet;
        quiet = true;
        try {
            TagValueOutput out = TagValueOutput.createWithContext(ProblemReporter.DISCARDING, e.registryAccess());
            e.saveWithoutId(out);
            return out.buildResult();
        } finally {
            quiet = before;
        }
    }

    private static CompoundTag read(byte[] nbt) {
        if (nbt == null || nbt.length == 0) {
            return null;
        }
        try {
            return NbtIo.read(new DataInputStream(new ByteArrayInputStream(nbt)));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static byte[] bytes(CompoundTag tag) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try {
            NbtIo.write(tag, new DataOutputStream(out));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return out.toByteArray();
    }

    /**
     * {@code ServerPlayer.setGameMode(mode)}: a mirror's player changes its mode in Soulshale.
     * Whether it changed; null for a player that is no mirror.
     */
    public static Object gameMode(Object player, Object mode) {
        ServerPlayer p = (ServerPlayer) player;
        if (host(p) == null) {
            return null;
        }
        boolean changed = Nms.host().setGameMode(p.getUUID(), ((GameType) mode).getId());
        Mirrors.stale(p.getUUID());
        Mirrors.player(p.getUUID());
        return changed;
    }

    // ----- What a bot plugin's own player does (FakeActions)

    public static boolean attack(Object player, Object target) {
        return FakeActions.attack(player, target);
    }

    public static Object hurt(Object player, Object level, Object source, float amount) {
        return FakeActions.hurt(player, source, amount);
    }

    public static boolean die(Object player, Object source) {
        return FakeActions.die(player, source);
    }

    public static boolean swung(boolean swings, Object entity, Object hand, Object animation) {
        if (swings) {
            FakeActions.swung(entity, hand);
        }
        return swings;
    }

    public static void usingItem(Object entity, Object hand) {
        FakeActions.usingItem(entity, hand);
    }

    public static boolean releasingItem(Object entity) {
        return FakeActions.releasingItem(entity);
    }

    public static boolean usedItem(Object entity) {
        return FakeActions.usedItem(entity);
    }

    public static Object addEffect(Object entity, Object effect, Object source) {
        return FakeActions.addEffect(entity, effect);
    }

    public static boolean forceEffect(Object entity, Object effect, Object source) {
        return FakeActions.addEffect(entity, effect) != null;
    }

    public static Object removeEffect(Object entity, Object type) {
        return FakeActions.removeEffect(entity, type);
    }

    public static Object removeEffects(Object entity) {
        return FakeActions.removeEffect(entity, null);
    }

    public static boolean tickEffects(Object entity) {
        return FakeActions.tickingEffects(entity);
    }

    // ----- Riding

    /** Mojang's code reads what a mirror rides and carries: both as the server has them now. */
    public static void riding(Object entity) {
        Entity e = (Entity) entity;
        EntityHost host = host(e);
        if (host == null) {
            EntityHost data = quiet ? null : Nms.host().entityData();
            if (data != null && data.owned()) PacketRiders.settle(e, data);
            return;
        }
        if ((long) RIDING.get(e) == host.epoch()) {
            return;
        }
        String dimension = ((ShadowLevel) e.level()).dimensionName();
        UUID vehicle = host.vehicle(e.getUUID());
        List<UUID> riders = host.passengers(e.getUUID());
        Entity rides = vehicle == null ? null : (Entity) Nms.host().entity(dimension, vehicle);
        List<Entity> packetRiders = PacketRiders.of(e, host);
        ImmutableList.Builder<Entity> carries = ImmutableList.builder();
        for (UUID rider : riders) {
            if (Nms.host().entity(dimension, rider) instanceof Entity r) {
                Fields.set(r, Entity.class, "vehicle", e);
                carries.add(r);
            }
        }
        carries.addAll(packetRiders);
        Fields.set(e, Entity.class, "vehicle", rides);
        Fields.set(e, Entity.class, "passengers", carries.build());
        RIDING.set(e, host.epoch());
    }

    /** {@code Entity.hasPassenger(test)}. */
    public static void riding(Object entity, Object test) {
        riding(entity);
    }

    public static void mounting(Object entity, Object vehicle) {
        riding(entity);
        riding(vehicle);
    }

    /**
     * {@code Entity.startRiding(vehicle, force, …)} ran on the mirrors: Soulshale's entities do the
     * same, with the mount events as on Paper; false when one is cancelled. An entity that is only
     * sent as packets rides for the clients ({@link PacketRiders}).
     */
    public static boolean mounted(boolean result, Object entity, Object vehicle) {
        Entity e = (Entity) entity;
        Entity v = (Entity) vehicle;
        if (!result || quiet || !Mirrors.isMirror(v)) {
            return result;
        }
        if (!Mirrors.isMirror(e)) {
            EntityHost data = Nms.host().entityData();
            return data == null || !(v.level() instanceof ShadowLevel) || PacketRiders.mount(e, v, data);
        }
        if (host(e) == null) {
            return result;
        }
        if (Nms.host().mount(e.getUUID(), Mirrors.info(v))) {
            return true;
        }
        RIDING.set(e, 0L);
        RIDING.set(v, 0L);
        return false;
    }

    /** {@code Entity.removeVehicle()} ran on a mirror. */
    public static void dismounted(Object entity) {
        Entity e = (Entity) entity;
        EntityHost host = host(e);
        if (host == null) {
            PacketRiders.left(e);
        } else if (host.vehicle(e.getUUID()) != null) {
            host.dismount(e.getUUID());
        }
    }
}

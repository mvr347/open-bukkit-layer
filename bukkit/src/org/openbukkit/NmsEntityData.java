// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_DOUBLE;
import static java.lang.foreign.ValueLayout.JAVA_FLOAT;
import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;

import java.lang.foreign.MemorySegment;
import java.util.List;
import java.util.UUID;
import org.openbukkit.abi.*;
import org.openbukkit.jvm.Native;
import org.openbukkit.nms.EntityHost;

/** Whole entity data, places and riding for the mirrors, through {@code soulshale.entities} 1.25. */
final class NmsEntityData extends NmsEdits implements EntityHost {
    @Override
    public UUID vehicle(UUID entity) {
        var s = Native.scratch();
        MemorySegment out = s.alloc(SoulCore.Uuid.SIZE);
        return SoulEntities.vehicle(Ctx.current(), s.uuid(entity), out) == SoulCore.STATUS_OK ? Native.uuid(out) : null;
    }

    @Override
    public List<UUID> passengers(UUID entity) {
        var s = Native.scratch();
        return EntityApi.uuids(sink -> SoulEntities.passengers(Ctx.current(), s.uuid(entity), sink), new int[1]);
    }

    @Override
    public void dismount(UUID entity) {
        var s = Native.scratch();
        VehicleEvents.moved(entity);
        known(SoulEntities.dismount(Ctx.current(), s.uuid(entity)), "Entity.stopRiding");
    }

    @Override
    public boolean showPassengers(UUID entity, int[] networkIds) {
        if (SoulEntities.hostMinor() < 40) return false;
        var s = Native.scratch();
        MemorySegment ids = s.alloc(Math.max(4, 4L * networkIds.length));
        MemorySegment.copy(networkIds, 0, ids, JAVA_INT, 0, networkIds.length);
        MemorySegment items = s.alloc(SoulCore.Items.SIZE);
        items.set(ADDRESS, SoulCore.Items.ptr, ids);
        items.set(JAVA_LONG, SoulCore.Items.len, networkIds.length);
        return SoulEntities.set_shown_passengers(Ctx.current(), s.uuid(entity), items) == SoulCore.STATUS_OK;
    }

    @Override
    public int shownPassengers(UUID entity) {
        if (SoulEntities.hostMinor() < 40) return -1;
        var s = Native.scratch();
        MemorySegment out = s.alloc(4);
        return switch (SoulEntities.shown_passengers(Ctx.current(), s.uuid(entity), out)) {
            case SoulCore.STATUS_OK -> out.get(JAVA_INT, 0);
            case SoulCore.STATUS_NOT_FOUND -> 0;
            default -> -1;
        };
    }

    @Override
    public byte[] data(UUID entity) {
        return EntityBytes.read(entity);
    }

    @Override
    public void load(UUID entity, byte[] nbt) {
        var s = Native.scratch();
        known(SoulEntities.load_nbt_bytes(Ctx.current(), s.uuid(entity), EntityApi.bytes(s, nbt)), "Entity.load");
    }

    @Override
    public void merge(UUID entity, byte[] nbt) {
        var s = Native.scratch();
        known(SoulEntities.merge_nbt_bytes(Ctx.current(), s.uuid(entity), EntityApi.bytes(s, nbt)), "Entity data");
    }

    @Override
    public void move(UUID entity, boolean position, double x, double y, double z, float yaw, float pitch) {
        var s = Native.scratch();
        MemorySegment id = s.uuid(entity);
        MemorySegment at = s.alloc(SoulCore.Location.SIZE);
        if (!known(SoulEntities.location(Ctx.current(), id, at), "Entity position")) {
            return;
        }
        double hx = at.get(JAVA_DOUBLE, SoulCore.Location.pos + SoulCore.Vec3.x);
        double hy = at.get(JAVA_DOUBLE, SoulCore.Location.pos + SoulCore.Vec3.y);
        double hz = at.get(JAVA_DOUBLE, SoulCore.Location.pos + SoulCore.Vec3.z);
        boolean moves = position
                && (hx != x || hy != y || hz != z)
                && SoulEntities.vehicle(Ctx.current(), id, s.alloc(SoulCore.Uuid.SIZE)) != SoulCore.STATUS_OK;
        if (!moves
                && at.get(JAVA_FLOAT, SoulCore.Location.yaw) == yaw
                && at.get(JAVA_FLOAT, SoulCore.Location.pitch) == pitch) {
            return;
        }
        if (moves) {
            at.set(JAVA_DOUBLE, SoulCore.Location.pos + SoulCore.Vec3.x, x);
            at.set(JAVA_DOUBLE, SoulCore.Location.pos + SoulCore.Vec3.y, y);
            at.set(JAVA_DOUBLE, SoulCore.Location.pos + SoulCore.Vec3.z, z);
        }
        at.set(JAVA_FLOAT, SoulCore.Location.yaw, yaw);
        at.set(JAVA_FLOAT, SoulCore.Location.pitch, pitch);
        // The server turns the head with the entity; Mojang's setters leave it.
        int[] living = new int[1];
        double head = Api.prop(entity, SoulEntities.PROP_HEAD_YAW, living);
        VehicleEvents.moved(entity);
        if (known(SoulEntities.teleport_with(Ctx.current(), id, at, KEEP), "Entity position")
                && living[0] == SoulCore.STATUS_OK
                && (float) head != yaw) {
            turnHead(entity, (float) head);
        }
    }

    private static final int KEEP = SoulEntities.TELEPORT_FLAG_VELOCITY_X
            | SoulEntities.TELEPORT_FLAG_VELOCITY_Y
            | SoulEntities.TELEPORT_FLAG_VELOCITY_Z
            | SoulEntities.TELEPORT_FLAG_VEHICLE;

    @Override
    public void turnHead(UUID entity, float yaw) {
        Native.scratch();
        known(Api.setProp(entity, SoulEntities.PROP_HEAD_YAW, yaw), "Entity.setYHeadRot");
    }

    @Override
    public void turnBody(UUID entity, float yaw) {
        Native.scratch();
        known(Api.setProp(entity, SoulEntities.PROP_BODY_YAW, yaw), "Entity.setYBodyRot");
    }

    /** Whether the call found the entity; one that is gone is no error. */
    private static boolean known(int status, String what) {
        return Ctx.found(status, what);
    }
}

// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.JAVA_DOUBLE;
import static java.lang.foreign.ValueLayout.JAVA_FLOAT;
import static java.lang.foreign.ValueLayout.JAVA_INT;

import java.lang.foreign.MemorySegment;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Entity;
import org.openbukkit.abi.*;
import org.openbukkit.jvm.Native;

/**
 * The server's NPCs ({@code ai.spawn_npc}) for the layer's plugin adapters ({@code
 * compat/}, e.g. Citizens): spawning mobs and player NPCs a plugin controls, their profile,
 * properties, navigation and attacks, and the adapter's own entity objects for them, which the
 * layer hands out wherever the entity appears (events, lookups). Without NPCs nothing of this
 * costs anything.
 */
public final class Npcs {
    private Npcs() {}

    /** The adapters' entity objects of NPCs by UUID. */
    private static final Map<UUID, Entity> FACADES = new ConcurrentHashMap<>();

    /** Makes {@code facade} the entity object of an NPC everywhere in the layer. */
    public static void register(Entity facade) {
        FACADES.put(facade.getUniqueId(), facade);
    }

    /** Forgets the entity object of an NPC (not a newer one of the same UUID). */
    public static void unregister(Entity facade) {
        // By identity: entities are equal by UUID, and a respawned NPC has the old one's.
        FACADES.computeIfPresent(facade.getUniqueId(), (id, known) -> known == facade ? null : known);
    }

    /** Whether no newer entity object of the same UUID took this one's place. */
    public static boolean current(Entity facade) {
        Entity known = FACADES.get(facade.getUniqueId());
        return known == null || known == facade;
    }

    /** The adapter's entity object of an NPC, null for every other entity. */
    static Entity facade(UUID id) {
        return FACADES.isEmpty() ? null : FACADES.get(id);
    }

    /**
     * A new instance of an adapter's entity class (a subclass of {@link VEntity} with a {@code
     * (VWorld, UUID)} constructor) that also implements {@code api}: its methods the class does
     * not have throw, as the layer's own entities do.
     */
    public static <T extends VEntity> T create(Class<T> base, World world, UUID id, Class<?>... api) {
        try {
            Class<? extends T> c = Impl.of(base, api);
            var ctor = c.getDeclaredConstructor(VWorld.class, UUID.class);
            ctor.setAccessible(true);
            return base.cast(ctor.newInstance((VWorld) world, id));
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("cannot create " + base.getName(), e);
        }
    }

    private static MemorySegment world(Native.Scratch s, World world) {
        return s.world(Api.handle(((VWorld) world).id));
    }

    /**
     * Spawns an NPC: {@code type} {@code minecraft:player} for a player NPC with a profile
     * ({@code name}, {@code properties} as JSON), else a living entity's type. False when the
     * server refuses it.
     */
    public static boolean spawn(
            Location at, UUID id, String type, String name, String properties, boolean listed, boolean ai) {
        int kind = Api.key(type);
        if (kind == 0) {
            Native.log(SoulCore.log_level.WARN, "NPC " + type + " " + id + " not spawned (unknown type)");
            return false;
        }
        var s = Native.scratch();
        MemorySegment spec = s.alloc(SoulAi.NpcSpec.SIZE);
        spec.fill((byte) 0);
        spec.set(JAVA_INT, SoulAi.NpcSpec.size, (int) SoulAi.NpcSpec.SIZE);
        spec.set(JAVA_INT, SoulAi.NpcSpec.kind, kind);
        spec.set(JAVA_DOUBLE, SoulAi.NpcSpec.pos + SoulCore.Vec3.x, at.getX());
        spec.set(JAVA_DOUBLE, SoulAi.NpcSpec.pos + SoulCore.Vec3.y, at.getY());
        spec.set(JAVA_DOUBLE, SoulAi.NpcSpec.pos + SoulCore.Vec3.z, at.getZ());
        spec.set(JAVA_FLOAT, SoulAi.NpcSpec.yaw, at.getYaw());
        spec.set(JAVA_FLOAT, SoulAi.NpcSpec.pitch, at.getPitch());
        MemorySegment.copy(s.uuid(id), 0, spec, SoulAi.NpcSpec.uuid, SoulCore.Uuid.SIZE);
        MemorySegment.copy(s.str(name == null ? "" : name), 0, spec, SoulAi.NpcSpec.name, SoulCore.Str.SIZE);
        MemorySegment.copy(
                s.str(properties == null ? "" : properties), 0, spec, SoulAi.NpcSpec.properties, SoulCore.Str.SIZE);
        spec.set(JAVA_INT, SoulAi.NpcSpec.flags, (listed ? SoulAi.npc_flag.LISTED : 0) | (ai ? SoulAi.npc_flag.AI : 0));
        MemorySegment out = s.alloc(SoulCore.Uuid.SIZE);
        int status = SoulAi.spawn_npc(Ctx.current(), world(s, at.getWorld()), spec, out);
        if (status != SoulCore.status.OK) {
            Native.log(SoulCore.log_level.WARN, "NPC " + type + " " + id + " not spawned (status " + status + ")");
            return false;
        }
        return true;
    }

    /** Changes a player NPC's profile; its viewers see it again. */
    public static boolean setProfile(Entity npc, String name, String properties) {
        var s = Native.scratch();
        return SoulAi.set_npc_profile(
                        Ctx.current(),
                        s.uuid(npc.getUniqueId()),
                        s.str(name),
                        s.str(properties == null ? "" : properties))
                == SoulCore.status.OK;
    }

    /** A property ({@code SoulEntities.prop}) of a live entity. */
    public static double get(Entity e, int prop) {
        Native.scratch();
        int[] status = new int[1];
        double value = Api.prop(e.getUniqueId(), prop, status);
        Ctx.check(status[0], "NPC property " + prop);
        return value;
    }

    /** Sets a property ({@code SoulEntities.prop}) of an entity; false when the server refuses. */
    public static boolean set(Entity e, int prop, double value) {
        Native.scratch();
        return Api.setProp(e.getUniqueId(), prop, value) == SoulCore.status.OK;
    }

    /** Lets a mob walk to a point with Soulshale's pathfinding (speed 0 stops it); false without a path. */
    public static boolean navigate(Entity mob, double x, double y, double z, double speed) {
        var s = Native.scratch();
        return SoulAi.navigate(Ctx.current(), s.uuid(mob.getUniqueId()), s.vec3(x, y, z), speed) == SoulCore.status.OK;
    }

    /** Lets a mob walk straight towards a point for its next AI tick. */
    public static boolean moveTo(Entity mob, double x, double y, double z, double speed) {
        var s = Native.scratch();
        return SoulAi.move_to(Ctx.current(), s.uuid(mob.getUniqueId()), s.vec3(x, y, z), speed) == SoulCore.status.OK;
    }

    /** Sets (null: forgets) a mob's target. */
    public static boolean target(Entity mob, Entity target) {
        var s = Native.scratch();
        return SoulAi.set_target(
                        Ctx.current(),
                        s.uuid(mob.getUniqueId()),
                        s.uuid(target == null ? new UUID(0, 0) : target.getUniqueId()))
                == SoulCore.status.OK;
    }

    /** A mob's melee attack on an entity, with the swing of its arm; whether it hit. */
    public static boolean attack(Entity mob, Entity target) {
        var s = Native.scratch();
        MemorySegment hit = s.alloc(4);
        return SoulAi.attack(Ctx.current(), s.uuid(mob.getUniqueId()), s.uuid(target.getUniqueId()), hit)
                        == SoulCore.status.OK
                && hit.get(JAVA_INT, 0) != 0;
    }

    /** Removes an NPC from its world. */
    public static void remove(Entity npc) {
        var s = Native.scratch();
        int status = SoulEntities.remove(Ctx.current(), s.uuid(npc.getUniqueId()));
        if (status != SoulCore.status.NOT_FOUND) {
            Ctx.check(status, "NPC removal");
        }
    }

    /** The UUIDs of the players that see an entity. */
    public static java.util.List<UUID> viewers(Entity e) {
        return viewers(e.getUniqueId());
    }

    static java.util.List<UUID> viewers(UUID id) {
        var s = Native.scratch();
        int[] status = new int[1];
        var viewers = EntityApi.uuids(sink -> SoulEntities.viewers(Ctx.current(), s.uuid(id), sink), status);
        if (status[0] == SoulCore.status.UNSUPPORTED || status[0] == SoulCore.status.NOT_FOUND) {
            Entity entity = Layer.server.getEntity(id);
            org.bukkit.World world = entity != null ? entity.getWorld() : null;
            java.util.List<UUID> fallback = new java.util.ArrayList<>();
            for (org.bukkit.entity.Player p : Layer.server.getOnlinePlayers()) {
                if (world == null || p.getWorld() == world) {
                    fallback.add(p.getUniqueId());
                }
            }
            return fallback;
        }
        Ctx.check(status[0], "Entity viewers");
        return viewers;
    }

    /**
     * Sends a play packet (its name in this version, e.g. {@code animate}, and its fields after
     * the id) to one player; false when the packet is unknown or the player offline.
     */
    public static boolean send(UUID player, String packet, byte[] fields) {
        var s = Native.scratch();
        MemorySegment idOut = s.alloc(4);
        if (SoulNetwork.packet_id(
                        Native.plugin,
                        SoulNetwork.packet_state.PLAY,
                        SoulNetwork.packet_direction.CLIENTBOUND,
                        s.str(packet),
                        idOut)
                != SoulCore.status.OK) {
            return false;
        }
        java.io.ByteArrayOutputStream body = new java.io.ByteArrayOutputStream(fields.length + 5);
        writeVarInt(body, idOut.get(JAVA_INT, 0));
        body.writeBytes(fields);
        byte[] b = body.toByteArray();
        MemorySegment data = s.alloc(b.length);
        MemorySegment.copy(b, 0, data, java.lang.foreign.ValueLayout.JAVA_BYTE, 0, b.length);
        MemorySegment bytes = s.alloc(SoulCore.Bytes.SIZE);
        bytes.set(java.lang.foreign.ValueLayout.ADDRESS, SoulCore.Bytes.ptr, data);
        bytes.set(java.lang.foreign.ValueLayout.JAVA_LONG, SoulCore.Bytes.len, b.length);
        return SoulNetwork.send(Native.plugin, s.uuid(player), bytes, 0) == SoulCore.status.OK;
    }

    /** Appends a protocol VarInt. */
    public static void writeVarInt(java.io.ByteArrayOutputStream out, int value) {
        while ((value & ~0x7F) != 0) {
            out.write((value & 0x7F) | 0x80);
            value >>>= 7;
        }
        out.write(value);
    }
}

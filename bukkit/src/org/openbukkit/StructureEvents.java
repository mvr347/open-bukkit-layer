// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.block.BlockState;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.event.world.AsyncStructureGenerateEvent;
import org.bukkit.event.world.AsyncStructureSpawnEvent;
import org.bukkit.generator.LimitedRegion;
import org.bukkit.generator.structure.Structure;
import org.bukkit.util.BlockTransformer;
import org.bukkit.util.BoundingBox;
import org.bukkit.util.EntityTransformer;
import org.openbukkit.abi.*;
import org.openbukkit.jvm.Native;

/**
 * Paper's {@code AsyncStructureSpawnEvent} and Bukkit's {@code AsyncStructureGenerateEvent} on the
 * server's world generation threads ({@code STRUCTURE_GENERATE}, soulshale.events 1.24): before a
 * structure places its part in a generating chunk, once per structure and chunk. A cancelled spawn
 * event leaves the part out; the block and entity transformers of the generate event go to the
 * server (soulshale.worldgen), which runs them on each block and entity the part places. The
 * handler runs outside the layer's lock, on many threads at once, and the world is not reachable
 * from there: the transformers' {@link LimitedRegion} refuses every call, block entity data a
 * block transformer returns is not placed.
 */
final class StructureEvents {
    private StructureEvents() {}

    /** {@code event::STRUCTURE_GENERATE} (soulshale.events 1.24). */
    static final int KIND = SoulEvents.EVENT_STRUCTURE_GENERATE;

    /** Whether the server fires the structure events (soulshale.events 1.24 and soulshale.worldgen). */
    static final boolean SUPPORTED = NativeProps.hasEvents24() && SoulWorldgen.available();

    private static final long BOUNDS = SoulEvents.StructureGenerateEvent.bounds;

    /** The transformers handed to the server, by the {@code user} value they went with. */
    private static final Map<Long, Transformers> LIVE = new ConcurrentHashMap<>();

    private static final AtomicLong NEXT = new AtomicLong(1);

    /** Subscribes the concurrent handler; whether the server took it. */
    static boolean subscribe() {
        if (!SUPPORTED) {
            return false;
        }
        var upcall = Native.upcall(StructureEvents.class, "event", SoulEvents.Fn.EventFn);
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment spec = arena.allocate(SoulEvents.SubscribeSpec.LAYOUT);
            MemorySegment out = arena.allocate(JAVA_LONG);
            spec.set(JAVA_INT, SoulEvents.SubscribeSpec.size, (int) SoulEvents.SubscribeSpec.SIZE);
            spec.set(JAVA_INT, SoulEvents.SubscribeSpec.kind, KIND);
            spec.set(JAVA_INT, SoulEvents.SubscribeSpec.priority, SoulCore.PRIORITY_LOWEST);
            spec.set(JAVA_INT, SoulEvents.SubscribeSpec.flags, SoulEvents.SUBSCRIBE_FLAG_CONCURRENT);
            spec.set(ADDRESS, SoulEvents.SubscribeSpec.run, upcall);
            spec.set(ADDRESS, SoulEvents.SubscribeSpec.drop, MemorySegment.NULL);
            spec.set(ADDRESS, SoulEvents.SubscribeSpec.user, MemorySegment.NULL);
            return SoulEvents.subscribe(Native.plugin, spec, out) == SoulCore.STATUS_OK;
        }
    }

    private static int event(MemorySegment user, MemorySegment ctx, MemorySegment header) {
        try {
            MemorySegment e = header.reinterpret(SoulEvents.StructureGenerateEvent.SIZE);
            VWorld world = Events.world(e, SoulEvents.StructureGenerateEvent.world);
            String key = Api.keyName(e.get(JAVA_INT, SoulEvents.StructureGenerateEvent.structure));
            Structure structure = key == null ? null : org.bukkit.Registry.STRUCTURE.get(NamespacedKey.fromString(key));
            if (world == null || structure == null) {
                return SoulCore.STATUS_OK;
            }
            int cx = e.get(JAVA_INT, SoulEvents.StructureGenerateEvent.chunk_x);
            int cz = e.get(JAVA_INT, SoulEvents.StructureGenerateEvent.chunk_z);
            long min = BOUNDS + SoulCore.BlockBox.min;
            long max = BOUNDS + SoulCore.BlockBox.max;
            BoundingBox box = new BoundingBox(
                    e.get(JAVA_INT, min + SoulCore.BlockPos.x),
                    e.get(JAVA_INT, min + SoulCore.BlockPos.y),
                    e.get(JAVA_INT, min + SoulCore.BlockPos.z),
                    e.get(JAVA_INT, max + SoulCore.BlockPos.x) + 1,
                    e.get(JAVA_INT, max + SoulCore.BlockPos.y) + 1,
                    e.get(JAVA_INT, max + SoulCore.BlockPos.z) + 1);
            if (Events.listens(AsyncStructureSpawnEvent.class)) {
                AsyncStructureSpawnEvent spawn = new AsyncStructureSpawnEvent(world, structure, box.clone(), cx, cz);
                Layer.server.pluginManager.fire(spawn);
                if (spawn.isCancelled()) {
                    e.set(JAVA_INT, SoulCore.EventHeader.cancelled, 1);
                    return SoulCore.STATUS_OK;
                }
            }
            if (Events.listens(AsyncStructureGenerateEvent.class)) {
                AsyncStructureGenerateEvent generate = new AsyncStructureGenerateEvent(
                        world,
                        true,
                        AsyncStructureGenerateEvent.Cause.WORLD_GENERATION,
                        structure,
                        box.clone(),
                        cx,
                        cz);
                Layer.server.pluginManager.fire(generate);
                List<BlockTransformer> blocks =
                        new ArrayList<>(generate.getBlockTransformers().values());
                List<EntityTransformer> entities =
                        new ArrayList<>(generate.getEntityTransformers().values());
                if (!blocks.isEmpty() || !entities.isEmpty()) {
                    hand(new Transformers(world, cx, cz, blocks, entities));
                }
            }
        } catch (Throwable t) {
            Native.log(SoulCore.LOG_LEVEL_ERROR, "Structure event dispatch failed: " + Native.trace(t));
        }
        return SoulCore.STATUS_OK;
    }

    /** Gives the server the transformers of the part whose event runs on this thread. */
    private static void hand(Transformers t) {
        long id = NEXT.getAndIncrement();
        LIVE.put(id, t);
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment spec = arena.allocate(SoulWorldgen.StructureTransformer.LAYOUT);
            spec.set(JAVA_INT, SoulWorldgen.StructureTransformer.size, (int) SoulWorldgen.StructureTransformer.SIZE);
            spec.set(ADDRESS, SoulWorldgen.StructureTransformer.user, MemorySegment.ofAddress(id));
            spec.set(
                    ADDRESS,
                    SoulWorldgen.StructureTransformer.block,
                    t.blocks.isEmpty() ? MemorySegment.NULL : Stubs.BLOCK);
            spec.set(
                    ADDRESS,
                    SoulWorldgen.StructureTransformer.entity,
                    t.entities.isEmpty() ? MemorySegment.NULL : Stubs.ENTITY);
            spec.set(ADDRESS, SoulWorldgen.StructureTransformer.drop, Stubs.DROP);
            if (SoulWorldgen.transform(Native.plugin, spec) != SoulCore.STATUS_OK) {
                // Refused: the server keeps nothing and calls no drop.
                LIVE.remove(id);
            }
        }
    }

    /** The upcall stubs of the transformer functions. */
    private static final class Stubs {
        static final MemorySegment BLOCK =
                Native.upcall(StructureEvents.class, "block", SoulWorldgen.Fn.TransformBlockFn);
        static final MemorySegment ENTITY =
                Native.upcall(StructureEvents.class, "entity", SoulWorldgen.Fn.TransformEntityFn);
        static final MemorySegment DROP = Native.upcall(StructureEvents.class, "drop", SoulCore.Fn.DropFn);
    }

    private static int block(MemorySegment user, MemorySegment pos, int current, int world, MemorySegment out) {
        try {
            Transformers t = LIVE.get(user.address());
            if (t != null) {
                out.reinterpret(4)
                        .set(
                                JAVA_INT,
                                0,
                                t.block(
                                        pos.get(JAVA_INT, SoulCore.BlockPos.x),
                                        pos.get(JAVA_INT, SoulCore.BlockPos.y),
                                        pos.get(JAVA_INT, SoulCore.BlockPos.z),
                                        current,
                                        world));
            }
        } catch (Throwable ex) {
            Native.log(SoulCore.LOG_LEVEL_ERROR, "A structure block transformer failed: " + Native.trace(ex));
        }
        return SoulCore.STATUS_OK;
    }

    private static int entity(MemorySegment user, MemorySegment data, MemorySegment dataOut, MemorySegment keep) {
        try {
            Transformers t = LIVE.get(user.address());
            if (t != null) {
                String snbt = Events.str(data, 0);
                String changed = t.entity(snbt);
                if (changed == null) {
                    keep.reinterpret(4).set(JAVA_INT, 0, 0);
                } else if (!changed.equals(snbt)) {
                    Events.setText(dataOut, changed, SoulCore.TEXT_FORMAT_PLAIN);
                }
            }
        } catch (Throwable ex) {
            Native.log(SoulCore.LOG_LEVEL_ERROR, "A structure entity transformer failed: " + Native.trace(ex));
        }
        return SoulCore.STATUS_OK;
    }

    private static void drop(MemorySegment user) {
        LIVE.remove(user.address());
    }

    /** The transformers of one structure part. */
    static final class Transformers {
        final VWorld world;
        final LimitedRegion region;
        final List<BlockTransformer> blocks;
        final List<EntityTransformer> entities;

        Transformers(VWorld world, int cx, int cz, List<BlockTransformer> blocks, List<EntityTransformer> entities) {
            this.world = world;
            this.region = noRegion(world, cx, cz);
            this.blocks = blocks;
            this.entities = entities;
        }

        /** The block to place at the position, as numeric state. */
        int block(int x, int y, int z, int current, int there) {
            BlockState now = chain(
                    x, y, z, VBlockState.create(null, x, y, z, current), VBlockState.create(null, x, y, z, there));
            return now.getBlockData() instanceof VBlockData d
                    ? d.stateId()
                    : ((VBlockData) VBlockData.parse(now.getBlockData().getAsString())).stateId();
        }

        /** The block transformers in turn on the structure's block {@code original}. */
        BlockState chain(int x, int y, int z, BlockState original, BlockState inWorld) {
            BlockTransformer.TransformationState state = new BlockTransformer.TransformationState() {
                @Override
                public BlockState getOriginal() {
                    return original.copy();
                }

                @Override
                public BlockState getWorld() {
                    return inWorld.copy();
                }
            };
            BlockState now = original.copy();
            for (BlockTransformer b : blocks) {
                BlockState next = b.transform(region, x, y, z, now, state);
                if (next != null) {
                    now = next;
                }
            }
            return now;
        }

        /** The entity's SNBT after the transformers, null when they keep it out. */
        String entity(String snbt) {
            Map<String, Object> nbt = new LinkedHashMap<>(Snbt.compound(snbt));
            String id = nbt.get("id") instanceof String s ? s : "";
            EntityType type = VEntity.typeOf(id);
            if (type == null || !(nbt.get("Pos") instanceof List<?> pos) || pos.size() != 3) {
                return snbt;
            }
            double x = ((Number) pos.get(0)).doubleValue();
            double y = ((Number) pos.get(1)).doubleValue();
            double z = ((Number) pos.get(2)).doubleValue();
            Entity entity = VWorldGaps.Unspawned.create(world, type, new Location(world, x, y, z), nbt);
            String start = Snbt.write(VEntityKinds.nbt(entity));
            boolean allowed = true;
            try {
                for (EntityTransformer t : entities) {
                    allowed = t.transform(
                            region, (int) Math.floor(x), (int) Math.floor(y), (int) Math.floor(z), entity, allowed);
                }
            } finally {
                nbt = VWorldGaps.Unspawned.release(entity);
            }
            if (!allowed || nbt == null) {
                return null;
            }
            if (Snbt.write(nbt).equals(start)) {
                return snbt;
            }
            nbt.put("id", id);
            return Snbt.write(nbt);
        }
    }

    /**
     * The region a transformer gets: the generating chunk cannot be reached from its thread, so
     * every read and write is refused; only its centre is known.
     */
    static LimitedRegion noRegion(VWorld world, int cx, int cz) {
        return (LimitedRegion) java.lang.reflect.Proxy.newProxyInstance(
                LimitedRegion.class.getClassLoader(),
                new Class<?>[] {LimitedRegion.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getCenterChunkX" -> cx;
                    case "getCenterChunkZ" -> cz;
                    case "getCenterBlockX" -> cx << 4;
                    case "getCenterBlockZ" -> cz << 4;
                    case "getBuffer" -> 0;
                    case "getWorld" -> world;
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == args[0];
                    case "toString" -> "LimitedRegion of a structure transformer";
                    default ->
                        throw new UnsupportedOperationException(
                                "Open Bukkit Layer: the region of a structure transformer cannot be read or changed ("
                                        + method.getName() + ")");
                });
    }
}

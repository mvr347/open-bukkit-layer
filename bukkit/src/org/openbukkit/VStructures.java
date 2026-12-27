// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.ConcurrentHashMap;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.RegionAccessor;
import org.bukkit.World;
import org.bukkit.block.BlockState;
import org.bukkit.block.data.BlockData;
import org.bukkit.block.structure.Mirror;
import org.bukkit.block.structure.StructureRotation;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.structure.Palette;
import org.bukkit.structure.Structure;
import org.bukkit.structure.StructureManager;
import org.bukkit.util.BlockTransformer;
import org.bukkit.util.BlockVector;
import org.bukkit.util.BoundingBox;
import org.bukkit.util.EntityTransformer;

/**
 * Bukkit's structure templates ({@code StructureManager}): Vanilla's structure files
 * ({@code generated/<namespace>/structures/<path>.nbt} of the main world, data packs, the
 * Vanilla jar) read and written in the layer; placing and filling go through the world's blocks
 * and entities.
 */
final class VStructures implements StructureManager {
    private final Map<NamespacedKey, Structure> registered = new ConcurrentHashMap<>();
    /** The main world's folder: its {@code generated} structures and data packs. */
    private final File world;

    VStructures(File world) {
        this.world = world;
    }

    /** A block of a palette: position, state and block entity data (null without one). */
    record Block(int x, int y, int z, BlockData data, Map<String, Object> nbt) {}

    /** An entity of a template: exact position, block position and data (without UUID). */
    record EntityEntry(double x, double y, double z, int bx, int by, int bz, Map<String, Object> nbt) {}

    /** A structure template. */
    static final class VStructure implements Structure {
        int sizeX;
        int sizeY;
        int sizeZ;
        final List<List<Block>> palettes = new ArrayList<>();
        final List<EntityEntry> entities = new ArrayList<>();
        VPersistentData data = new VPersistentData();

        @Override
        public BlockVector getSize() {
            return new BlockVector(sizeX, sizeY, sizeZ);
        }

        @Override
        public List<Palette> getPalettes() {
            List<Palette> out = new ArrayList<>();
            for (List<Block> p : palettes) {
                out.add(new VPalette(p));
            }
            return Collections.unmodifiableList(out);
        }

        @Override
        public int getPaletteCount() {
            return palettes.size();
        }

        @Override
        public List<Entity> getEntities() {
            // Copies outside any world, at their offsets in the structure (as Paper's).
            VWorld world = (VWorld) org.bukkit.Bukkit.getWorlds().getFirst();
            List<Entity> out = new ArrayList<>();
            for (EntityEntry e : entities) {
                Map<String, Object> nbt = new LinkedHashMap<>(e.nbt());
                org.bukkit.NamespacedKey key =
                        nbt.remove("id") instanceof String id ? org.bukkit.NamespacedKey.fromString(id) : null;
                org.bukkit.entity.EntityType type = key == null ? null : org.bukkit.Registry.ENTITY_TYPE.get(key);
                if (type == null || !type.isSpawnable()) {
                    continue;
                }
                nbt.remove("Pos");
                nbt.remove("UUID");
                out.add(VWorldGaps.Unspawned.create(world, type, new Location(world, e.x(), e.y(), e.z()), nbt));
            }
            return Collections.unmodifiableList(out);
        }

        @Override
        public int getEntityCount() {
            return entities.size();
        }

        @Override
        public PersistentDataContainer getPersistentDataContainer() {
            return data;
        }

        @Override
        public void place(
                Location location,
                boolean includeEntities,
                StructureRotation rotation,
                Mirror mirror,
                int palette,
                float integrity,
                Random random) {
            if (location.getWorld() == null) {
                throw new IllegalArgumentException("location must have a world");
            }
            placeIn(
                    location.getWorld(),
                    location.getBlockX(),
                    location.getBlockY(),
                    location.getBlockZ(),
                    includeEntities,
                    rotation,
                    mirror,
                    palette,
                    integrity,
                    random);
        }

        @Override
        public void place(
                Location location,
                boolean includeEntities,
                StructureRotation rotation,
                Mirror mirror,
                int palette,
                float integrity,
                Random random,
                Collection<BlockTransformer> blockTransformers,
                Collection<EntityTransformer> entityTransformers) {
            noTransformers(blockTransformers, entityTransformers);
            place(location, includeEntities, rotation, mirror, palette, integrity, random);
        }

        @Override
        public void place(
                RegionAccessor region,
                BlockVector location,
                boolean includeEntities,
                StructureRotation rotation,
                Mirror mirror,
                int palette,
                float integrity,
                Random random) {
            if (!(region instanceof World || region instanceof VLimitedRegion)) {
                throw new IllegalArgumentException("Unknown region accessor");
            }
            placeIn(
                    region,
                    location.getBlockX(),
                    location.getBlockY(),
                    location.getBlockZ(),
                    includeEntities,
                    rotation,
                    mirror,
                    palette,
                    integrity,
                    random);
        }

        @Override
        public void place(
                RegionAccessor region,
                BlockVector location,
                boolean includeEntities,
                StructureRotation rotation,
                Mirror mirror,
                int palette,
                float integrity,
                Random random,
                Collection<BlockTransformer> blockTransformers,
                Collection<EntityTransformer> entityTransformers) {
            noTransformers(blockTransformers, entityTransformers);
            place(region, location, includeEntities, rotation, mirror, palette, integrity, random);
        }

        private static void noTransformers(
                Collection<BlockTransformer> blocks, Collection<EntityTransformer> entities) {
            if ((blocks != null && !blocks.isEmpty()) || (entities != null && !entities.isEmpty())) {
                throw new UnsupportedOperationException(
                        "Open Bukkit Layer: block and entity transformers of structures");
            }
        }

        /** {@code StructureTemplate.placeInWorld} with a {@code BlockRotProcessor} for the integrity. */
        void placeIn(
                RegionAccessor region,
                int ox,
                int oy,
                int oz,
                boolean includeEntities,
                StructureRotation rotation,
                Mirror mirror,
                int palette,
                float integrity,
                Random random) {
            if (!(integrity >= 0 && integrity <= 1)) {
                throw new IllegalArgumentException("Integrity must be between 0 and 1 inclusive");
            }
            if (palette < -1 || palette >= palettes.size()) {
                throw new IllegalArgumentException("Invalid palette index " + palette);
            }
            if (palettes.isEmpty()) {
                return;
            }
            int chosen = palette == -1 ? random.nextInt(palettes.size()) : palette;
            List<Block> blocks = palettes.get(chosen);
            if (blocks.isEmpty() && (!includeEntities || entities.isEmpty())) return;
            if (region instanceof World world) {
                if (sizeX <= 0 || sizeY <= 0 || sizeZ <= 0)
                    throw new IllegalArgumentException("Invalid structure size");
                int[] end = transform(sizeX - 1, sizeZ - 1, mirror, rotation);
                int ex = Math.addExact(ox, end[0]), ez = Math.addExact(oz, end[1]);
                loadArea(
                        world,
                        Math.min(ox, ex),
                        oy,
                        Math.min(oz, ez),
                        Math.max(ox, ex),
                        Math.addExact(oy, sizeY - 1),
                        Math.max(oz, ez));
                if (includeEntities)
                    for (EntityEntry e : entities) {
                        double[] at = transform(e.x(), e.z(), mirror, rotation);
                        int x = Location.locToBlock(ox + at[0]), z = Location.locToBlock(oz + at[1]);
                        int y = Location.locToBlock(oy + e.y());
                        loadArea(world, x, y, z, x, y, z);
                    }
                if (StructuresApi.on()) {
                    long template = StructuresApi.load(BinaryNbt.write(save(this)));
                    try {
                        StructuresApi.place(
                                world,
                                template,
                                ox,
                                oy,
                                oz,
                                rotation,
                                mirror,
                                integrity,
                                random.nextLong(),
                                chosen,
                                includeEntities);
                    } finally {
                        StructuresApi.release(template);
                    }
                    return;
                }
            }
            for (Block b : blocks) {
                if (integrity < 1.0F && random.nextFloat() > integrity) {
                    continue;
                }
                int[] p = transform(b.x(), b.z(), mirror, rotation);
                int x = ox + p[0];
                int y = oy + b.y();
                int z = oz + p[1];
                BlockData d = b.data().clone();
                d.mirror(mirror);
                d.rotate(rotation);
                if (region instanceof VLimitedRegion limited) {
                    if (!limited.isInRegion(x, y, z)) continue;
                    if (b.nbt() != null) limited.placeTile(x, y, z, d, b.nbt());
                    else limited.setBlockData(x, y, z, d);
                    continue;
                }
                World world = (World) region;
                int state = ((VBlockData) d).stateId();
                // As Vanilla's placeInWorld: a block that cannot be set is skipped, never an error.
                if (!NativeAccess.setStructureState(world, x, y, z, state, false)) continue;
                if (b.nbt() != null) {
                    Map<String, Object> nbt = new LinkedHashMap<>(b.nbt());
                    nbt.remove("id");
                    nbt.remove("x");
                    nbt.remove("y");
                    nbt.remove("z");
                    if (NativeAccess.state(world, x, y, z) == state)
                        NativeAccess.mergeBlockEntityData(world, x, y, z, nbt);
                }
            }
            if (!includeEntities) {
                return;
            }
            for (EntityEntry e : entities) {
                double[] p = transform(e.x(), e.z(), mirror, rotation);
                Map<String, Object> nbt = new LinkedHashMap<>(e.nbt());
                Object id = nbt.remove("id");
                if (!(id instanceof String type)) throw new IllegalArgumentException("Missing structure entity id");
                nbt.remove("Pos");
                nbt.remove("UUID");
                if (nbt.get("Rotation") instanceof List<?> r && r.size() == 2 && r.get(0) instanceof Number yaw) {
                    float y0 = yaw.floatValue();
                    float rotated = y0
                            + switch (rotation) {
                                case CLOCKWISE_90 -> 90.0F;
                                case CLOCKWISE_180 -> 180.0F;
                                case COUNTERCLOCKWISE_90 -> 270.0F;
                                default -> 0.0F;
                            };
                    float mirrored = switch (mirror) {
                        case LEFT_RIGHT -> 180.0F - y0;
                        case FRONT_BACK -> -y0;
                        default -> y0;
                    };
                    nbt.put("Rotation", List.of(rotated + mirrored - y0, r.get(1)));
                }
                if (region instanceof VLimitedRegion limited) {
                    Location at = new Location(limited.getWorld(), ox + p[0], oy + e.y(), oz + p[1]);
                    if (!limited.isInRegion(at)) continue;
                    NamespacedKey key = NamespacedKey.fromString(type);
                    var kind = key == null ? null : org.bukkit.Registry.ENTITY_TYPE.get(key);
                    if (kind == null) throw new IllegalArgumentException("Unknown entity " + type);
                    limited.addEntity(limited.create(at, kind, nbt));
                } else {
                    NativeAccess.spawnStructureEntity(
                            (World) region, type, ox + p[0], oy + e.y(), oz + p[1], Snbt.write(nbt));
                }
            }
        }

        private static void loadArea(World world, int x, int y, int z, int ex, int ey, int ez) {
            if (x < -30000000
                    || ex >= 30000000
                    || z < -30000000
                    || ez >= 30000000
                    || y < world.getMinHeight()
                    || ey >= world.getMaxHeight()
                    || ex < x
                    || ey < y
                    || ez < z
                    || (long) (ex - x + 1) * (ez - z + 1) > (512L * 384 * 512) / (ey - y + 1))
                throw new IllegalArgumentException("Structure area outside supported bounds");
            for (int cx = x >> 4; cx <= ex >> 4; cx++)
                for (int cz = z >> 4; cz <= ez >> 4; cz++) NativeAccess.requireChunk(world, cx, cz);
        }

        private void fillNative(World world, int ox, int oy, int oz, int sx, int sy, int sz, boolean includeEntities) {
            long template = StructuresApi.capture(world, ox, oy, oz, sx, sy, sz, includeEntities);
            byte[] nbt;
            try {
                nbt = StructuresApi.save(template);
            } finally {
                StructuresApi.release(template);
            }
            VStructure captured;
            try {
                captured =
                        load(BinaryNbt.read(new GZIPInputStream(new java.io.ByteArrayInputStream(nbt)).readAllBytes()));
            } catch (IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
            if (captured.sizeX != sx || captured.sizeY != sy || captured.sizeZ != sz || captured.palettes.size() != 1)
                throw new IllegalStateException("Invalid captured structure");
            palettes.clear();
            palettes.addAll(captured.palettes);
            entities.clear();
            entities.addAll(captured.entities);
            sizeX = sx;
            sizeY = sy;
            sizeZ = sz;
        }

        @Override
        public void fill(Location corner1, Location corner2, boolean includeEntities) {
            if (corner1.getWorld() == null || !corner1.getWorld().equals(corner2.getWorld())) {
                throw new IllegalArgumentException("The corners must be in the same world");
            }
            // The box between the two points: corners one block apart make a structure of one block.
            BoundingBox box = BoundingBox.of(corner1, corner2);
            Location origin = new Location(
                    corner1.getWorld(),
                    Math.floor(box.getMinX()),
                    Math.floor(box.getMinY()),
                    Math.floor(box.getMinZ()));
            fill(
                    origin,
                    new BlockVector((int) box.getWidthX(), (int) box.getHeight(), (int) box.getWidthZ()),
                    includeEntities);
        }

        /** {@code StructureTemplate.fillFromWorld}, ignoring structure voids as Paper does. */
        @Override
        public void fill(Location origin, BlockVector size, boolean includeEntities) {
            World world = origin.getWorld();
            if (world == null) {
                throw new IllegalArgumentException("origin must have a world");
            }
            int sx = size.getBlockX();
            int sy = size.getBlockY();
            int sz = size.getBlockZ();
            if (sx < 1 || sy < 1 || sz < 1) {
                throw new IllegalArgumentException("Size must be at least 1x1x1 but was " + sx + "x" + sy + "x" + sz);
            }
            int ox = origin.getBlockX();
            int oy = origin.getBlockY();
            int oz = origin.getBlockZ();
            loadArea(
                    world, ox, oy, oz, Math.addExact(ox, sx - 1), Math.addExact(oy, sy - 1), Math.addExact(oz, sz - 1));
            if (StructuresApi.on()) {
                fillNative(world, ox, oy, oz, sx, sy, sz, includeEntities);
                return;
            }
            List<Block> full = new ArrayList<>();
            List<Block> withEntity = new ArrayList<>();
            List<Block> other = new ArrayList<>();
            for (int x = 0; x < sx; x++) {
                for (int y = 0; y < sy; y++) {
                    for (int z = 0; z < sz; z++) {
                        BlockData d = world.getBlockData(ox + x, oy + y, oz + z);
                        if (d.getMaterial() == org.bukkit.Material.STRUCTURE_VOID) {
                            continue;
                        }
                        Map<String, Object> nbt = NativeAccess.blockEntityData(world, ox + x, oy + y, oz + z);
                        if (!nbt.isEmpty()) {
                            nbt.remove("x");
                            nbt.remove("y");
                            nbt.remove("z");
                            withEntity.add(new Block(x, y, z, d, nbt));
                        } else if (d.getMaterial().isOccluding()) {
                            full.add(new Block(x, y, z, d, null));
                        } else {
                            other.add(new Block(x, y, z, d, null));
                        }
                    }
                }
            }
            List<Block> blocks = new ArrayList<>(full);
            blocks.addAll(other);
            blocks.addAll(withEntity);
            List<EntityEntry> captured = new ArrayList<>();
            if (includeEntities) {
                BoundingBox box = new BoundingBox(ox, oy, oz, ox + sx, oy + sy, oz + sz);
                for (Entity e : ((VWorld) world).entitiesIn(box, e -> !(e instanceof Player))) {
                    org.bukkit.entity.EntitySnapshot snap = e.createSnapshot();
                    if (snap == null) throw new IllegalStateException("Missing structure entity snapshot");
                    Map<String, Object> nbt = new LinkedHashMap<>(Snbt.compound(snap.getAsString()));
                    if (nbt.isEmpty()) throw new IllegalStateException("Missing structure entity NBT");
                    nbt.remove("UUID");
                    nbt.put("id", e.getType().getKey().toString());
                    Location l = e.getLocation();
                    captured.add(new EntityEntry(
                            l.getX() - ox,
                            l.getY() - oy,
                            l.getZ() - oz,
                            l.getBlockX() - ox,
                            l.getBlockY() - oy,
                            l.getBlockZ() - oz,
                            nbt));
                }
            }
            palettes.clear();
            palettes.add(blocks);
            entities.clear();
            entities.addAll(captured);
            sizeX = sx;
            sizeY = sy;
            sizeZ = sz;
        }
    }

    /** {@code StructureTemplate.transform(BlockPos)} around the origin: mirror, then rotation. */
    static int[] transform(int x, int z, Mirror mirror, StructureRotation rotation) {
        switch (mirror) {
            case LEFT_RIGHT -> z = -z;
            case FRONT_BACK -> x = -x;
            default -> {}
        }
        return switch (rotation) {
            case CLOCKWISE_90 -> new int[] {-z, x};
            case CLOCKWISE_180 -> new int[] {-x, -z};
            case COUNTERCLOCKWISE_90 -> new int[] {z, -x};
            default -> new int[] {x, z};
        };
    }

    /** {@code StructureTemplate.transform(Vec3)} around the origin. */
    static double[] transform(double x, double z, Mirror mirror, StructureRotation rotation) {
        switch (mirror) {
            case LEFT_RIGHT -> z = 1.0 - z;
            case FRONT_BACK -> x = 1.0 - x;
            default -> {}
        }
        return switch (rotation) {
            case CLOCKWISE_90 -> new double[] {1.0 - z, x};
            case CLOCKWISE_180 -> new double[] {1.0 - x, 1.0 - z};
            case COUNTERCLOCKWISE_90 -> new double[] {z, 1.0 - x};
            default -> new double[] {x, z};
        };
    }

    /** A palette's blocks as states that are not placed in a world. */
    record VPalette(List<Block> blocks) implements Palette {
        @Override
        public List<BlockState> getBlocks() {
            List<BlockState> out = new ArrayList<>(blocks.size());
            for (Block b : blocks) {
                BlockState s = VBlockState.create(null, b.x(), b.y(), b.z(), ((VBlockData) b.data()).state);
                if (s instanceof VTileState t && b.nbt() != null) {
                    t.snapshot(new LinkedHashMap<>(b.nbt()));
                }
                out.add(s);
            }
            return Collections.unmodifiableList(out);
        }

        @Override
        public int getBlockCount() {
            return blocks.size();
        }
    }

    // ----- The file format (Vanilla's StructureTemplate.save / load)

    /** A template as Vanilla saves it. */
    static Map<String, Object> save(VStructure s) {
        Map<String, Object> root = new LinkedHashMap<>();
        List<Object> blocks = new ArrayList<>();
        List<String> ids = new ArrayList<>();
        List<List<Object>> palettes = new ArrayList<>();
        for (int j = 0; j < s.palettes.size(); j++) {
            palettes.add(new ArrayList<>());
        }
        List<Block> first = s.palettes.isEmpty() ? List.of() : s.palettes.get(0);
        // As Vanilla: the blocks are the first palette's; the others map their i-th block's state to its id.
        for (int i = 0; i < first.size(); i++) {
            Block b = first.get(i);
            String state = b.data().getAsString();
            int index = ids.indexOf(state);
            if (index < 0) {
                index = ids.size();
                ids.add(state);
                for (int j = 0; j < s.palettes.size(); j++) {
                    List<Block> p = s.palettes.get(j);
                    palettes.get(j).add(stateNbt(i < p.size() ? p.get(i).data() : b.data()));
                }
            }
            Map<String, Object> e = new LinkedHashMap<>();
            e.put("pos", List.of(b.x(), b.y(), b.z()));
            e.put("state", index);
            if (b.nbt() != null) {
                e.put("nbt", b.nbt());
            }
            blocks.add(e);
        }
        root.put("size", List.of(s.sizeX, s.sizeY, s.sizeZ));
        root.put(
                "entities",
                s.entities.stream()
                        .map(e -> {
                            Map<String, Object> m = new LinkedHashMap<>();
                            m.put("pos", List.of(e.x(), e.y(), e.z()));
                            m.put("blockPos", List.of(e.bx(), e.by(), e.bz()));
                            m.put("nbt", e.nbt());
                            return (Object) m;
                        })
                        .toList());
        root.put("blocks", blocks);
        if (palettes.size() <= 1) {
            root.put("palette", palettes.isEmpty() ? List.of() : palettes.get(0));
        } else {
            root.put("palettes", palettes);
        }
        if (!s.data.isEmpty()) {
            root.put("BukkitValues", s.data.toNbt());
        }
        root.put("DataVersion", Layer.server.getUnsafe().getDataVersion());
        return root;
    }

    /** A block state as a palette entry ({@code id}, {@code properties}, as Vanilla writes it). */
    private static Map<String, Object> stateNbt(BlockData d) {
        String s = d.getAsString();
        Map<String, Object> m = new LinkedHashMap<>();
        int bracket = s.indexOf('[');
        m.put("id", bracket < 0 ? s : s.substring(0, bracket));
        if (bracket >= 0 && s.endsWith("]") && bracket + 1 < s.length() - 1) {
            Map<String, Object> props = new LinkedHashMap<>();
            for (String kv : s.substring(bracket + 1, s.length() - 1).split(",")) {
                int eq = kv.indexOf('=');
                if (eq > 0) {
                    props.put(kv.substring(0, eq), kv.substring(eq + 1));
                }
            }
            m.put("properties", props);
        }
        return m;
    }

    /**
     * A palette entry as block data ({@code id} and {@code properties}, or the {@code Name} and
     * {@code Properties} of older files).
     */
    private static BlockData blockData(Object entry) {
        if (!(entry instanceof Map<?, ?> m)
                || !((m.containsKey("id") ? m.get("id") : m.get("Name")) instanceof String name)) {
            throw new IllegalArgumentException("Invalid block palette entry");
        }
        Object properties = m.containsKey("properties") ? m.get("properties") : m.get("Properties");
        StringBuilder b = new StringBuilder(name);
        if (properties != null && !(properties instanceof Map<?, ?>))
            throw new IllegalArgumentException("Invalid block properties");
        if (properties instanceof Map<?, ?> props && !props.isEmpty()) {
            b.append('[');
            boolean comma = false;
            for (Map.Entry<?, ?> p : props.entrySet()) {
                if (comma) {
                    b.append(',');
                }
                b.append(p.getKey()).append('=').append(p.getValue());
                comma = true;
            }
            b.append(']');
        }
        return Bukkit.createBlockData(b.toString());
    }

    private static int intAt(Object list, int i) {
        if (list instanceof List<?> l && l.size() == 3 && l.get(i) instanceof Integer n) return n;
        throw new IllegalArgumentException("Invalid structure vector");
    }

    private static double doubleAt(Object list, int i) {
        if (list instanceof List<?> l
                && l.size() == 3
                && l.get(i) instanceof Number n
                && Double.isFinite(n.doubleValue())) return n.doubleValue();
        throw new IllegalArgumentException("Invalid entity position");
    }

    @SuppressWarnings("unchecked")
    static VStructure load(Map<String, Object> root) {
        VStructure s = new VStructure();
        Object size = root.get("size");
        s.sizeX = intAt(size, 0);
        s.sizeY = intAt(size, 1);
        s.sizeZ = intAt(size, 2);
        if (s.sizeX < 0 || s.sizeY < 0 || s.sizeZ < 0) throw new IllegalArgumentException("Invalid structure size");
        List<List<BlockData>> stateLists = new ArrayList<>();
        if (root.get("palettes") instanceof List<?> ps) {
            for (Object p : ps) {
                if (!(p instanceof List<?> l)) throw new IllegalArgumentException("Invalid structure palette");
                stateLists.add(l.stream().map(VStructures::blockData).toList());
            }
        } else if (root.get("palette") instanceof List<?> p) {
            stateLists.add(p.stream().map(VStructures::blockData).toList());
        }
        if (stateLists.isEmpty() || !(root.get("blocks") instanceof List<?> blocks))
            throw new IllegalArgumentException("Missing structure palette or blocks");
        for (List<BlockData> states : stateLists) {
            List<Block> palette = new ArrayList<>(blocks.size());
            for (Object o : blocks) {
                if (!(o instanceof Map<?, ?> b)
                        || !(b.get("state") instanceof Integer index)
                        || index.intValue() < 0
                        || index.intValue() >= states.size()
                        || b.containsKey("nbt") && !(b.get("nbt") instanceof Map<?, ?>)) {
                    throw new IllegalArgumentException("Invalid structure block");
                }
                Object pos = b.get("pos");
                int x = intAt(pos, 0), y = intAt(pos, 1), z = intAt(pos, 2);
                if (x < 0 || x >= s.sizeX || y < 0 || y >= s.sizeY || z < 0 || z >= s.sizeZ)
                    throw new IllegalArgumentException("Block outside structure");
                Map<String, Object> nbt =
                        b.get("nbt") instanceof Map<?, ?> n ? new LinkedHashMap<>((Map<String, Object>) n) : null;
                palette.add(new Block(x, y, z, states.get(index), nbt));
            }
            s.palettes.add(palette);
        }
        if (root.containsKey("entities") && !(root.get("entities") instanceof List<?>))
            throw new IllegalArgumentException("Invalid structure entities");
        if (root.get("entities") instanceof List<?> es) {
            for (Object o : es) {
                if (o instanceof Map<?, ?> e
                        && e.get("nbt") instanceof Map<?, ?> n
                        && n.get("id") instanceof String id
                        && !id.isBlank()) {
                    Object pos = e.get("pos");
                    Object bp = e.get("blockPos");
                    s.entities.add(new EntityEntry(
                            doubleAt(pos, 0),
                            doubleAt(pos, 1),
                            doubleAt(pos, 2),
                            intAt(bp, 0),
                            intAt(bp, 1),
                            intAt(bp, 2),
                            new LinkedHashMap<>((Map<String, Object>) n)));
                } else throw new IllegalArgumentException("Invalid structure entity");
            }
        }
        if (root.get("BukkitValues") instanceof Map<?, ?> values) {
            s.data = VPersistentData.fromNbt((Map<String, Object>) values);
        }
        return s;
    }

    private static VStructure checked(Structure structure) {
        if (!(structure instanceof VStructure s)) {
            throw new IllegalArgumentException("Not a structure of this server: " + structure);
        }
        return s;
    }

    // ----- StructureManager

    @Override
    public Map<NamespacedKey, Structure> getStructures() {
        return Collections.unmodifiableMap(registered);
    }

    @Override
    public Structure getStructure(NamespacedKey key) {
        return registered.get(key);
    }

    /**
     * Registers in the layer and, with {@code soulshale.structures}, in the server: structure
     * blocks, {@code /place template} and jigsaws find it as on Paper.
     */
    @Override
    public Structure registerStructure(NamespacedKey key, Structure structure) {
        VStructure s = checked(structure);
        if (StructuresApi.on()) {
            long template = StructuresApi.load(BinaryNbt.write(save(s)));
            try {
                StructuresApi.store(key.toString(), template);
            } finally {
                StructuresApi.release(template);
            }
        }
        return registered.put(key, s);
    }

    @Override
    public Structure unregisterStructure(NamespacedKey key) {
        if (StructuresApi.on()) {
            StructuresApi.forget(key.toString());
        }
        return registered.remove(key);
    }

    /** {@code StructureTemplateManager.get}: the world's generated file, data packs, then Vanilla's. */
    @Override
    public Structure loadStructure(NamespacedKey key, boolean register) {
        Structure s = registered.get(key);
        if (s != null) {
            return s;
        }
        try {
            s = find(key);
        } catch (IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
        if (s != null && register) {
            registered.put(key, s);
        }
        return s;
    }

    private Structure find(NamespacedKey key) throws IOException {
        if (key.getKey().startsWith("/")
                || java.util.Arrays.asList(key.getKey().split("/")).contains("..")
                || key.getNamespace().equals("..")) throw new IllegalArgumentException("Invalid structure key");
        File generated = getStructureFile(key);
        if (!Files.notExists(generated.toPath())) return loadStructure(generated);
        if (StructuresApi.on()) {
            // The host also searches the singular folder, where a parse failure would fall through to packs.
            var path = world.toPath()
                    .resolve("generated")
                    .resolve(key.getNamespace())
                    .resolve("structure")
                    .resolve(key.getKey() + ".nbt");
            if (!Files.notExists(path)) return loadStructure(path.toFile());
            byte[] nbt = StructuresApi.find(key.toString());
            if (nbt != null) {
                return loadStructure(new java.io.ByteArrayInputStream(nbt));
            }
        }
        String inPack = "data/" + key.getNamespace() + "/structure/" + key.getKey() + ".nbt";
        File packs = new File(world, "datapacks");
        if (!Files.notExists(packs.toPath())) {
            File[] list = packs.listFiles(File::isDirectory);
            if (list == null) throw new IOException("Cannot list data packs");
            for (File pack : list) {
                File f = new File(pack, inPack);
                if (!Files.notExists(f.toPath())) {
                    return loadStructure(f);
                }
            }
        }
        byte[] bytes = VanillaJar.readChecked(inPack::equals).get(inPack);
        if (bytes != null) {
            return loadStructure(new java.io.ByteArrayInputStream(bytes));
        }
        return null;
    }

    @Override
    public Structure loadStructure(NamespacedKey key) {
        return loadStructure(key, true);
    }

    @Override
    public void saveStructure(NamespacedKey key) {
        Structure s = registered.get(key);
        if (s == null) {
            return;
        }
        try {
            saveStructure(key, s);
        } catch (IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }

    @Override
    public void saveStructure(NamespacedKey key, Structure structure) throws IOException {
        File f = getStructureFile(key);
        Files.createDirectories(f.toPath().getParent());
        saveStructure(f, structure);
    }

    @Override
    public void deleteStructure(NamespacedKey key) throws IOException {
        deleteStructure(key, true);
    }

    @Override
    public void deleteStructure(NamespacedKey key, boolean unregister) throws IOException {
        if (unregister) {
            registered.remove(key);
        }
        Files.deleteIfExists(getStructureFile(key).toPath());
    }

    @Override
    public File getStructureFile(NamespacedKey key) {
        return world.toPath()
                .resolve("generated")
                .resolve(key.getNamespace())
                .resolve("structures")
                .resolve(key.getKey() + ".nbt")
                .toFile();
    }

    @Override
    public Structure loadStructure(File file) throws IOException {
        try (InputStream in = Files.newInputStream(file.toPath())) {
            return loadStructure(in);
        }
    }

    @Override
    public Structure loadStructure(InputStream input) throws IOException {
        try {
            return load(BinaryNbt.read(new GZIPInputStream(input).readAllBytes()));
        } catch (java.io.UncheckedIOException e) {
            throw e.getCause();
        } catch (IllegalArgumentException e) {
            throw new IOException(e);
        }
    }

    @Override
    public void saveStructure(File file, Structure structure) throws IOException {
        try (OutputStream out = Files.newOutputStream(file.toPath())) {
            saveStructure(out, structure);
        }
    }

    @Override
    public void saveStructure(OutputStream output, Structure structure) throws IOException {
        GZIPOutputStream gz = new GZIPOutputStream(output);
        gz.write(BinaryNbt.write(save(checked(structure))));
        gz.finish();
    }

    @Override
    public Structure createStructure() {
        return new VStructure();
    }

    @Override
    public Structure copy(Structure structure) {
        return load(save(checked(structure)));
    }
}

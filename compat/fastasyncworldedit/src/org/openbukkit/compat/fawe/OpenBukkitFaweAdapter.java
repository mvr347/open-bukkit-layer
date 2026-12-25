// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit.compat.fawe;

import com.fastasyncworldedit.bukkit.adapter.CachedBukkitAdapter;
import com.fastasyncworldedit.core.extent.processor.lighting.RelighterFactory;
import com.fastasyncworldedit.core.nbt.FaweCompoundTag;
import com.fastasyncworldedit.core.queue.IChunkGet;
import com.sk89q.worldedit.blocks.BaseItemStack;
import com.sk89q.worldedit.bukkit.adapter.BukkitImplAdapter;
import com.sk89q.worldedit.entity.BaseEntity;
import com.sk89q.worldedit.internal.wna.WorldNativeAccess;
import com.sk89q.worldedit.math.BlockVector3;
import com.sk89q.worldedit.registry.state.BooleanProperty;
import com.sk89q.worldedit.registry.state.DirectionalProperty;
import com.sk89q.worldedit.registry.state.EnumProperty;
import com.sk89q.worldedit.registry.state.IntegerProperty;
import com.sk89q.worldedit.registry.state.Property;
import com.sk89q.worldedit.util.Direction;
import com.sk89q.worldedit.util.SideEffect;
import com.sk89q.worldedit.util.concurrency.LazyReference;
import com.sk89q.worldedit.util.formatting.text.Component;
import com.sk89q.worldedit.util.formatting.text.TranslatableComponent;
import com.sk89q.worldedit.world.DataFixer;
import com.sk89q.worldedit.world.biome.BiomeType;
import com.sk89q.worldedit.world.block.BaseBlock;
import com.sk89q.worldedit.world.block.BlockState;
import com.sk89q.worldedit.world.block.BlockType;
import com.sk89q.worldedit.world.block.BlockTypes;
import com.sk89q.worldedit.world.block.BlockTypesCache;
import com.sk89q.worldedit.world.entity.EntityType;
import com.sk89q.worldedit.world.item.ItemType;
import com.sk89q.worldedit.world.registry.BlockMaterial;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.OptionalInt;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.block.data.BlockData;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.util.BoundingBox;
import org.enginehub.linbus.format.snbt.LinStringIO;
import org.enginehub.linbus.tree.LinCompoundTag;
import org.enginehub.linbus.tree.LinDoubleTag;
import org.enginehub.linbus.tree.LinFloatTag;
import org.enginehub.linbus.tree.LinListTag;
import org.enginehub.linbus.tree.LinStringTag;
import org.enginehub.linbus.tree.LinTag;
import org.enginehub.linbus.tree.LinTagType;
import org.openbukkit.NativeAccess;
import org.openbukkit.VBlockData;
import org.openbukkit.VWorld;
import org.openbukkit.abi.*;
import org.openbukkit.jvm.Native;

/**
 * FastAsyncWorldEdit's Bukkit adapter for the Open Bukkit Layer. Chunks are read and written as whole
 * sections through the server's batch block functions ({@link OpenBukkitGetBlocks}), so FAWE's
 * own threads edit the world without Minecraft's internals; FAWE's block state ordinals map to
 * the server's state ids by a table built once from the names. The layer adds this class to
 * FAWE's class path and names it in {@code -Dworldedit.bukkit.adapter}.
 */
public final class OpenBukkitFaweAdapter extends CachedBukkitAdapter implements BukkitImplAdapter<LinTag<?>> {
    private static final Set<SideEffect> SIDE_EFFECTS =
            EnumSet.of(SideEffect.NEIGHBORS, SideEffect.UPDATE, SideEffect.LIGHTING, SideEffect.NETWORK);
    private static final int BLOCK_ENTITY = 64;

    /** A block type's states as the server numbers them. */
    private record TypeInfo(int first, int flags, Map<String, Property<?>> properties, Map<String, Integer> ids) {}

    private final Map<String, TypeInfo> types = new ConcurrentHashMap<>();
    private volatile int[] idToOrdinal;
    private volatile int[] ordinalToId;
    private volatile BiomeType[] biomes;
    private volatile Map<String, Integer> biomeIds;

    public OpenBukkitFaweAdapter() {
        if (!(Bukkit.getServer() instanceof org.openbukkit.VServer)) {
            throw new IllegalStateException("Not running on the Open Bukkit Layer");
        }
    }

    // ----- Block types and states

    private static Map<String, String> props(String name) {
        Map<String, String> out = new LinkedHashMap<>();
        int open = name.indexOf('[');
        if (open < 0) {
            return out;
        }
        for (String p : name.substring(open + 1, name.length() - 1).split(",")) {
            int eq = p.indexOf('=');
            if (eq > 0) {
                out.put(p.substring(0, eq), p.substring(eq + 1));
            }
        }
        return out;
    }

    /** The properties sorted by name as {@code a=1,b=x}: one key per state, whatever the order. */
    private static String canonical(Map<String, String> props) {
        StringBuilder b = new StringBuilder();
        new TreeMap<>(props).forEach((k, v) -> b.append(k).append('=').append(v).append(','));
        return b.toString();
    }

    private TypeInfo info(String key) {
        return types.computeIfAbsent(key, k -> {
            int[] t = NativeAccess.blockType(k);
            if (t == null) {
                return new TypeInfo(-1, 0, Map.of(), Map.of());
            }
            Map<String, LinkedHashSet<String>> values = new LinkedHashMap<>();
            Map<String, Integer> ids = new HashMap<>();
            for (int id = t[1]; id < t[1] + t[2]; id++) {
                String name = NativeAccess.stateName(id);
                if (name == null) {
                    continue;
                }
                Map<String, String> p = props(name);
                p.forEach((n, v) ->
                        values.computeIfAbsent(n, x -> new LinkedHashSet<>()).add(v));
                ids.put(canonical(p), id);
            }
            Map<String, Property<?>> properties = new LinkedHashMap<>();
            values.forEach((n, v) -> properties.put(n, property(n, new ArrayList<>(v))));
            return new TypeInfo(t[1], t[3], properties, ids);
        });
    }

    private static final Set<String> DIRECTIONS = Set.of("north", "south", "east", "west", "up", "down");

    private static Property<?> property(String name, List<String> values) {
        if (values.size() == 2 && values.contains("true") && values.contains("false")) {
            return new BooleanProperty(
                    name,
                    new ArrayList<>(List.of(Boolean.parseBoolean(values.get(0)), Boolean.parseBoolean(values.get(1)))));
        }
        if (values.stream().allMatch(v -> v.matches("-?\\d+"))) {
            return new IntegerProperty(
                    name, new ArrayList<>(values.stream().map(Integer::valueOf).toList()));
        }
        if (values.stream().allMatch(DIRECTIONS::contains)) {
            return new DirectionalProperty(
                    name,
                    new ArrayList<>(values.stream()
                            .map(v -> Direction.valueOf(v.toUpperCase(Locale.ROOT)))
                            .toList()));
        }
        return new EnumProperty(name, new ArrayList<>(values));
    }

    @Override
    public Map<String, ? extends Property<?>> getProperties(BlockType blockType) {
        return info(blockType.id()).properties();
    }

    @Override
    public Map<String, List<Property<?>>> getAllProperties() {
        Map<String, List<Property<?>>> out = new TreeMap<>();
        for (Material m : Material.values()) {
            if (m.isLegacy() || !m.isBlock()) {
                continue;
            }
            info(m.getKey().toString()).properties().forEach((name, p) -> {
                List<Property<?>> list = out.computeIfAbsent(name, x -> new ArrayList<>());
                if (!list.contains(p)) {
                    list.add(p);
                }
            });
        }
        return out;
    }

    @Override
    public OptionalInt getInternalBlockStateId(BlockState state) {
        TypeInfo info = info(state.getBlockType().id());
        Map<String, String> p = new HashMap<>();
        state.getStates()
                .forEach((prop, value) -> p.put(
                        prop.getName(),
                        value instanceof Direction d ? d.name().toLowerCase(Locale.ROOT) : String.valueOf(value)));
        Integer id = info.ids().get(canonical(p));
        return id == null ? OptionalInt.empty() : OptionalInt.of(id);
    }

    @Override
    public OptionalInt getInternalBlockStateId(BlockData data) {
        return data instanceof VBlockData v ? OptionalInt.of(v.stateId()) : OptionalInt.empty();
    }

    /** Builds the tables between FAWE's ordinals and the server's state ids once. */
    private void ensureInit() {
        if (idToOrdinal != null) {
            return;
        }
        synchronized (this) {
            if (idToOrdinal != null) {
                return;
            }
            int ordinals = BlockTypesCache.states.length;
            int[] toId = new int[ordinals];
            Arrays.fill(toId, -1);
            int max = 0;
            Map<Integer, Integer> found = new HashMap<>();
            for (BlockType type : BlockTypesCache.values) {
                if (type == null) {
                    continue;
                }
                // FAWE reads a state's block entity only once the state knows its material is a
                // container, which it learns on its first getMaterial() call.
                boolean container = hasBlockEntity(type);
                for (BlockState state : type.getAllStates()) {
                    if (container) {
                        state.getMaterial();
                    }
                    OptionalInt id = getInternalBlockStateId(state);
                    if (id.isPresent()) {
                        toId[state.getOrdinal()] = id.getAsInt();
                        found.put(id.getAsInt(), state.getOrdinal());
                        max = Math.max(max, id.getAsInt());
                    }
                }
            }
            int[] toOrdinal = new int[max + 1];
            Arrays.fill(toOrdinal, -1);
            found.forEach((id, ordinal) -> toOrdinal[id] = ordinal);
            ordinalToId = toId;
            idToOrdinal = toOrdinal;
        }
    }

    /** FAWE ordinal by server state id. */
    int[] idToOrdinal() {
        ensureInit();
        return idToOrdinal;
    }

    /** Server state id by FAWE ordinal, -1 for none. */
    int[] ordinalToId() {
        ensureInit();
        return ordinalToId;
    }

    @Override
    protected int[] getIbdToOrdinal() {
        return idToOrdinal();
    }

    @Override
    protected int[] getOrdinalToIbdID() {
        return ordinalToId();
    }

    /** The FAWE state of a server state id. */
    BlockState state(int id) {
        int[] table = idToOrdinal();
        if (id < 0 || id >= table.length || table[id] < 0) {
            throw new IllegalStateException("Unknown block state " + id);
        }
        return BlockTypesCache.states[table[id]];
    }

    /** The server state id of a FAWE state. */
    int id(BlockState state) {
        int id = ordinalToId()[state.getOrdinal()];
        return id >= 0
                ? id
                : getInternalBlockStateId(state)
                        .orElseThrow(() -> new IllegalArgumentException("Unknown block state " + state));
    }

    boolean hasBlockEntity(BlockType type) {
        return (info(type.id()).flags() & BLOCK_ENTITY) != 0;
    }

    @Override
    public BlockState getBlock(Location location) {
        return onOwner(() -> read(location));
    }

    /** The state at a position; air outside the world, as from a chunk on Paper. */
    private BlockState read(Location location) {
        int id = NativeAccess.state(
                location.getWorld(), location.getBlockX(), location.getBlockY(), location.getBlockZ());
        return id < 0 ? BlockTypes.AIR.getDefaultState() : state(id);
    }

    @Override
    public BaseBlock getFullBlock(Location location) {
        return onOwner(() -> fullBlock(location));
    }

    private BaseBlock fullBlock(Location location) {
        BlockState state = read(location);
        if (!hasBlockEntity(state.getBlockType())) {
            return state.toBaseBlock();
        }
        String snbt = NativeAccess.blockEntity(
                location.getWorld(), location.getBlockX(), location.getBlockY(), location.getBlockZ());
        LinCompoundTag tag = snbt == null ? null : tag(snbt);
        if (tag == null) {
            throw new IllegalStateException("Missing block entity data at " + location);
        }
        return state.toBaseBlock(LazyReference.computed(tag));
    }

    static LinCompoundTag tag(String snbt) {
        return Snbt.compound(snbt);
    }

    @Override
    public WorldNativeAccess<?, ?, ?> createWorldNativeAccess(World world) {
        return new OpenBukkitWorldAccess(this, world);
    }

    @Override
    public BlockMaterial getMaterial(BlockType blockType) {
        int[] t = NativeAccess.blockType(blockType.id());
        float[] f = NativeAccess.blockFacts(blockType.id());
        return t == null || f == null ? null : new OpenBukkitBlockMaterial(blockType.id(), t[3], f[0], f[1], f[2]);
    }

    @Override
    public BlockMaterial getMaterial(BlockState state) {
        return getMaterial(state.getBlockType());
    }

    // ----- Chunks: FAWE's queue

    @Override
    public IChunkGet get(World world, int chunkX, int chunkZ) {
        return new OpenBukkitGetBlocks(this, world, ((VWorld) world).id(), chunkX, chunkZ);
    }

    @Override
    public RelighterFactory getRelighterFactory() {
        // The server relights changed blocks itself.
        return ServerRelighterFactory.INSTANCE;
    }

    // ----- Biomes

    // FAWE requests IDs while it is still registering biome types. Only cache keys at that point.
    private Map<String, Integer> biomeIds() {
        Map<String, Integer> ids = biomeIds;
        if (ids == null) {
            java.lang.foreign.MemorySegment registry = Native.scratch().str("minecraft:worldgen/biome");
            List<String> entries = Native.strings(sink -> SoulData.registry_entries(Native.plugin, registry, sink));
            if (entries == null) {
                throw new IllegalStateException("Cannot read biome registry");
            }
            ids = new LinkedHashMap<>();
            for (String key : entries) {
                if (!key.isEmpty()) {
                    ids.put(key, ids.size());
                }
            }
            biomeIds = ids;
        }
        return ids;
    }

    @Override
    public Iterable<NamespacedKey> getRegisteredBiomes() {
        return biomeIds().keySet().stream().map(NamespacedKey::fromString).toList();
    }

    private BiomeType[] biomes() {
        BiomeType[] table = biomes;
        if (table == null) {
            table = biomeIds().keySet().stream().map(BiomeType.REGISTRY::get).toArray(BiomeType[]::new);
            biomes = table;
        }
        return table;
    }

    /** The FAWE biome of a server biome id. */
    BiomeType faweBiome(int id) {
        BiomeType[] table = biomes();
        if (id < 0 || id >= table.length || table[id] == null) {
            throw new IllegalStateException("Unknown biome id " + id);
        }
        return table[id];
    }

    /** The server biome ids of FAWE's 64 biome cells, {@link BatchChunks#NO_BLOCK} for unset ones. */
    int[] serverBiomes(BiomeType[] cells) {
        int[] out = new int[64];
        for (int i = 0; i < 64; i++) {
            BiomeType b = i < cells.length ? cells[i] : null;
            out[i] = b == null ? BatchChunks.NO_BLOCK : getInternalBiomeId(b);
        }
        return out;
    }

    @Override
    public int getInternalBiomeId(BiomeType biome) {
        Integer id = biomeIds().get(biome.id());
        if (id == null) {
            throw new IllegalArgumentException("Unknown biome " + biome.id());
        }
        return id;
    }

    @Override
    public BiomeType getBiome(Location location) {
        String key = onOwner(() -> NativeAccess.biome(
                location.getWorld(), location.getBlockX(), location.getBlockY(), location.getBlockZ()));
        BiomeType b = key == null ? null : BiomeType.REGISTRY.get(key);
        if (b == null) {
            throw new IllegalStateException("Unavailable biome at " + location);
        }
        return b;
    }

    @Override
    public void setBiome(Location location, BiomeType biome) {
        int x = location.getBlockX();
        int y = location.getBlockY();
        int z = location.getBlockZ();
        if (!onOwner(() -> NativeAccess.setBiome(location.getWorld(), x, y, z, x, y, z, biome.id()))) {
            throw new IllegalStateException("Could not set biome at " + location);
        }
    }

    @Override
    public void initializeRegistries() {
        for (String key : biomeIds().keySet()) {
            if (BiomeType.REGISTRY.get(key) == null) {
                BiomeType.REGISTRY.register(key, new BiomeType(key));
            }
        }
    }

    // ----- Entities

    /** Runs {@code task} on the world's owner: here on the callback thread, else as a main-thread task. */
    static <T> T onOwner(Callable<T> task) {
        try {
            if (BatchChunks.inCallback()) {
                return task.call();
            }
            var plugin = Bukkit.getPluginManager().getPlugin("FastAsyncWorldEdit");
            var future = Bukkit.getScheduler().callSyncMethod(plugin, task);
            boolean interrupted = false;
            try {
                for (; ; ) {
                    try {
                        return future.get();
                    } catch (InterruptedException e) {
                        interrupted = true;
                    }
                }
            } finally {
                if (interrupted) {
                    Thread.currentThread().interrupt();
                }
            }
        } catch (Exception e) {
            throw new IllegalStateException("World access failed", e);
        }
    }

    private static List<Entity> entitiesIn(World world, int chunkX, int chunkZ) {
        BoundingBox box = new BoundingBox(
                chunkX << 4,
                world.getMinHeight(),
                chunkZ << 4,
                (chunkX << 4) + 16,
                world.getMaxHeight(),
                (chunkZ << 4) + 16);
        List<Entity> out = new ArrayList<>();
        for (Entity e : world.getNearbyEntities(box)) {
            if (e instanceof Player) {
                continue;
            }
            Location at = e.getLocation();
            if ((at.getBlockX() >> 4) == chunkX && (at.getBlockZ() >> 4) == chunkZ) {
                out.add(e);
            }
        }
        return out;
    }

    /** The entities of a chunk (not players). */
    List<Entity> bukkitEntities(World world, int chunkX, int chunkZ) {
        return onOwner(() -> entitiesIn(world, chunkX, chunkZ));
    }

    /** The entities of a chunk (not players) as NBT with {@code id}, by UUID. */
    Map<UUID, FaweCompoundTag> chunkEntities(World world, int chunkX, int chunkZ) {
        return onOwner(() -> {
            Map<UUID, FaweCompoundTag> out = new LinkedHashMap<>();
            for (Entity e : entitiesIn(world, chunkX, chunkZ)) {
                out.put(e.getUniqueId(), entityTag(e));
            }
            return out;
        });
    }

    private static FaweCompoundTag entityTag(Entity e) {
        return FaweCompoundTag.of(entityData(e, NativeAccess.entityData(e)).toBuilder()
                .put("id", LinStringTag.of(e.getType().getKey().toString()))
                .build());
    }

    private static LinCompoundTag entityData(Entity e, String snbt) {
        LinCompoundTag tag = snbt == null ? null : tag(snbt);
        if (tag == null) {
            throw new IllegalStateException("Missing entity data for " + e.getUniqueId());
        }
        return tag;
    }

    private record Spawn(UUID id, String type, double x, double y, double z, String snbt) {
        static Spawn parse(FaweCompoundTag data) {
            LinCompoundTag tag = data.linTag();
            LinStringTag type = tag.findTag("id", LinTagType.stringTag());
            if (type == null) {
                type = tag.findTag("Id", LinTagType.stringTag());
            }
            LinListTag<LinDoubleTag> pos = tag.findListTag("Pos", LinTagType.doubleTag());
            if (type == null
                    || type.value().isBlank()
                    || pos == null
                    || pos.value().size() != 3) {
                throw new IllegalArgumentException("Missing entity type or position");
            }
            double x = pos.get(0).valueAsDouble();
            double y = pos.get(1).valueAsDouble();
            double z = pos.get(2).valueAsDouble();
            if (!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)) {
                throw new IllegalArgumentException("Invalid entity position");
            }
            LinCompoundTag.Builder b = tag.toBuilder();
            var passengers = tag.findListTag("Passengers", LinTagType.compoundTag());
            if (passengers != null && !passengers.value().isEmpty()) {
                throw new UnsupportedOperationException("Nested passenger spawns cannot be confirmed individually");
            }
            UUID id = com.fastasyncworldedit.core.util.NbtUtils.uuid(data);
            if (id == null) {
                throw new IllegalArgumentException("Missing entity UUID for edit history");
            }
            long high = id.getMostSignificantBits();
            long low = id.getLeastSignificantBits();
            b.put(
                    "UUID",
                    org.enginehub.linbus.tree.LinIntArrayTag.of(
                            (int) (high >> 32), (int) high, (int) (low >> 32), (int) low));
            for (String k : List.of("Pos", "id", "Id", "UUIDMost", "UUIDLeast")) {
                b.remove(k);
            }
            return new Spawn(id, type.value(), x, y, z, LinStringIO.writeToString(b.build()));
        }
    }

    private record Target(Entity entity, int networkId) {
        Target(Entity entity) {
            this(entity, entity.getEntityId());
        }

        void remove(World world) {
            UUID id = entity.getUniqueId();
            Entity current = world.getEntity(id);
            if (current == null || current instanceof Player || current.getEntityId() != networkId) {
                throw new IllegalStateException("Removal target changed " + id);
            }
            entity.remove();
            if (world.getEntity(id) != null) {
                throw new IllegalStateException("Failed to remove " + id);
            }
        }
    }

    /** Validate the whole edit before writing. Keep the originals until every spawn succeeds. */
    void applyEntities(
            World world,
            Collection<FaweCompoundTag> add,
            Set<UUID> remove,
            java.util.function.Consumer<Map<UUID, FaweCompoundTag>> blocks) {
        List<Spawn> spawns = add.stream().map(Spawn::parse).toList();
        onOwner(() -> {
            Set<UUID> ids = new LinkedHashSet<>();
            for (Spawn s : spawns) {
                if (!ids.add(s.id()) || world.getEntity(s.id()) != null) {
                    throw new IllegalStateException("Duplicate spawn UUID " + s.id());
                }
            }
            Map<UUID, FaweCompoundTag> originals = new LinkedHashMap<>();
            List<Target> targets = new ArrayList<>();
            for (UUID id : remove) {
                Entity e = world.getEntity(id);
                if (e == null || e instanceof Player) {
                    throw new IllegalStateException("Invalid removal target " + id);
                }
                originals.put(id, entityTag(e));
                targets.add(new Target(e));
            }
            blocks.accept(originals);
            List<Entity> created = new ArrayList<>();
            List<UUID> removed = new ArrayList<>();
            try {
                for (Spawn s : spawns) {
                    Entity e = NativeAccess.spawn(world, s.type(), s.x(), s.y(), s.z(), s.snbt());
                    if (e == null) {
                        throw new IllegalStateException("Failed to spawn " + s.type());
                    }
                    created.add(e);
                    if (!s.id().equals(e.getUniqueId())) {
                        throw new IllegalStateException("Unexpected spawn UUID " + e.getUniqueId());
                    }
                }
                for (Target target : targets) {
                    target.remove(world);
                    removed.add(target.entity().getUniqueId());
                }
            } catch (RuntimeException failure) {
                // Once originals are gone, deleting their possible replacements would lose data.
                if (!removed.isEmpty() || !originalsPresent(world, targets, failure)) {
                    throw new IllegalStateException(
                            "Partial entity edit, removed " + removed + ", created "
                                    + created.stream().map(Entity::getUniqueId).toList(),
                            failure);
                }
                for (Entity e : created) {
                    try {
                        new Target(e).remove(world);
                    } catch (RuntimeException rollback) {
                        failure.addSuppressed(rollback);
                    }
                }
                throw failure;
            }
            return null;
        });
    }

    private static boolean originalsPresent(World world, List<Target> targets, RuntimeException failure) {
        try {
            for (Target target : targets) {
                Entity e = world.getEntity(target.entity().getUniqueId());
                if (e == null || e.getEntityId() != target.networkId()) {
                    return false;
                }
            }
            return true;
        } catch (RuntimeException unavailable) {
            failure.addSuppressed(unavailable);
            return false;
        }
    }

    @Override
    public BaseEntity getEntity(Entity entity) {
        if (entity instanceof Player) {
            return null;
        }
        EntityType type = EntityType.REGISTRY.get(entity.getType().getKey().toString());
        if (type == null) {
            throw new IllegalStateException("Unknown entity type " + entity.getType());
        }
        String snbt = onOwner(() -> NativeAccess.entityData(entity));
        // The disk clipboard reconstructs BaseEntity from "Id", while queued spawns use "id".
        LinStringTag id = LinStringTag.of(type.id());
        LinCompoundTag tag =
                entityData(entity, snbt).toBuilder().put("id", id).put("Id", id).build();
        return new BaseEntity(type, LazyReference.computed(tag));
    }

    @Override
    public Entity createEntity(Location location, BaseEntity state) {
        LinCompoundTag tag = state.getNbt();
        String snbt = "";
        if (tag != null) {
            LinCompoundTag.Builder b = tag.toBuilder();
            for (String k :
                    List.of("UUID", "Pos", "id", "Id", "UUIDMost", "UUIDLeast", "WorldUUIDMost", "WorldUUIDLeast")) {
                b.remove(k);
            }
            b.put(
                    "Rotation",
                    LinListTag.builder(LinTagType.floatTag())
                            .add(LinFloatTag.of(location.getYaw()))
                            .add(LinFloatTag.of(location.getPitch()))
                            .build());
            snbt = LinStringIO.writeToString(b.build());
        }
        String data = snbt;
        return onOwner(() -> NativeAccess.spawn(
                location.getWorld(), state.getType().id(), location.getX(), location.getY(), location.getZ(), data));
    }

    // ----- Names

    private static String translationKey(String prefix, String id) {
        int colon = id.indexOf(':');
        return prefix + "." + id.substring(0, colon) + "."
                + id.substring(colon + 1).replace('/', '.');
    }

    @Override
    public Component getRichBlockName(BlockType blockType) {
        return TranslatableComponent.of(translationKey("block", blockType.id()));
    }

    @Override
    public Component getRichItemName(ItemType itemType) {
        String id = itemType.id();
        return TranslatableComponent.of(translationKey(BlockType.REGISTRY.get(id) != null ? "block" : "item", id));
    }

    @Override
    public Component getRichItemName(BaseItemStack itemStack) {
        return getRichItemName(itemStack.getType());
    }

    // ----- Items

    @Override
    public ItemStack adapt(BaseItemStack item) {
        NamespacedKey key = NamespacedKey.fromString(item.getType().id());
        Material m = key == null ? null : Material.getMaterial(key.getKey().toUpperCase(Locale.ROOT));
        return new ItemStack(m == null ? Material.AIR : m, item.getAmount());
    }

    @Override
    public BaseItemStack adapt(ItemStack itemStack) {
        ItemType type = ItemType.REGISTRY.get(itemStack.getType().getKey().toString());
        return new BaseItemStack(
                type == null ? com.sk89q.worldedit.world.item.ItemTypes.AIR : type, itemStack.getAmount());
    }

    // ----- The rest

    @Override
    public DataFixer getDataFixer() {
        return FIXER;
    }

    /** Old block, item and biome ids under their current names (FAWE's {@code minecraft:grass}); other data as it is. */
    private static final DataFixer FIXER = new DataFixer() {
        @Override
        @SuppressWarnings("unchecked")
        public <T> T fixUp(DataFixer.FixType<T> type, T original, int srcVer) {
            if (type == DataFixer.FixTypes.BLOCK_STATE || type == DataFixer.FixTypes.ITEM_TYPE) {
                return (T) org.openbukkit.LegacyNames.renamedId((String) original, "org/bukkit/Material");
            }
            if (type == DataFixer.FixTypes.BIOME) {
                return (T) org.openbukkit.LegacyNames.renamedId((String) original, "org/bukkit/block/Biome");
            }
            return original;
        }
    };

    @Override
    public void sendFakeNBT(
            Player player, BlockVector3 pos, com.sk89q.worldedit.blocks.TileEntityBlock block, LinCompoundTag nbtData) {
        // No fake block entity data (WorldEdit CUI structure blocks).
    }

    @Override
    public void sendFakeOP(Player player) {
        // The client's operator level is the server's.
    }

    @Override
    public boolean canPlaceAt(World world, BlockVector3 position, BlockState blockState) {
        return true;
    }

    @Override
    public Set<SideEffect> getSupportedSideEffects() {
        return SIDE_EFFECTS;
    }
}

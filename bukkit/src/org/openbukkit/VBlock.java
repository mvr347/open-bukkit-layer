// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.JAVA_DOUBLE;
import static java.lang.foreign.ValueLayout.JAVA_FLOAT;
import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;

import java.lang.foreign.MemorySegment;
import java.lang.invoke.MethodHandle;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.inventory.ItemStack;
import org.openbukkit.abi.*;
import org.openbukkit.jvm.Native;

/** A block position of a world as a Bukkit {@link Block}; reads and writes go to the host. */
public abstract class VBlock extends org.bukkit.craftbukkit.block.CraftBlock {
    private static final MethodHandle NEW =
            Impl.constructor(VBlock.class, VWorld.class, int.class, int.class, int.class);

    final VWorld world;
    final int x;
    final int y;
    final int z;

    protected VBlock(VWorld world, int x, int y, int z) {
        this.world = world;
        this.x = x;
        this.y = y;
        this.z = z;
    }

    /** A fixed state this block reports (a block about to be placed), -1 to read the world. */
    private int fixedState = -1;

    /** A block that reports {@code state} instead of the world's (Bukkit fires place events after placing). */
    static Block withState(VWorld world, int x, int y, int z, int state) {
        VBlock b = (VBlock) create(world, x, y, z);
        b.fixedState = state;
        return b;
    }

    static Block create(VWorld world, int x, int y, int z) {
        try {
            return (VBlock) NEW.invokeExact(world, x, y, z);
        } catch (Throwable t) {
            throw Native.rethrow(t);
        }
    }

    private MemorySegment pos(Native.Scratch s) {
        MemorySegment pos = s.alloc(SoulCore.BlockPos.SIZE);
        pos.set(JAVA_INT, SoulCore.BlockPos.x, x);
        pos.set(JAVA_INT, SoulCore.BlockPos.y, y);
        pos.set(JAVA_INT, SoulCore.BlockPos.z, z);
        return pos;
    }

    public int stateId() {
        if (fixedState >= 0) return fixedState;
        int state = NativeAccess.state(world, x, y, z);
        return state < 0 ? Materials.state(Material.VOID_AIR) : state;
    }

    @Override
    public Material getType() {
        return Materials.of(stateId());
    }

    @Override
    public void setType(Material type) {
        setType(type, true);
    }

    @Override
    public void setType(Material type, boolean applyPhysics) {
        set(Materials.state(type), applyPhysics, "Block.setType");
    }

    @Override
    public org.bukkit.block.data.BlockData getBlockData() {
        return VBlockData.of(stateId());
    }

    @Override
    public void setBlockData(org.bukkit.block.data.BlockData data) {
        setBlockData(data, true);
    }

    @Override
    public void setBlockData(org.bukkit.block.data.BlockData data, boolean applyPhysics) {
        set(((VBlockData) data).state, applyPhysics, "Block.setBlockData");
    }

    private void set(int state, boolean applyPhysics, String what) {
        if (applyPhysics && !NativeAccess.preparePhysics(world, x, z)) {
            throw new IllegalStateException(what + ": neighbouring chunk unavailable");
        }
        // CraftBukkit removes the old block entity first: no contents, experience, record or book drop.
        int mode = (applyPhysics ? SoulBlocks.set_mode.UPDATE : SoulBlocks.set_mode.NO_PHYSICS)
                | NativeProps.skipBlockEntityDrops();
        java.util.function.IntSupplier call = () -> {
            var s = Native.scratch();
            return SoulBlocks.set(Ctx.current(), Api.world(world.id), pos(s), state, mode, s.alloc(4));
        };
        int status = call.getAsInt();
        // Paper loads the chunk of a block a plugin sets (VoxelBench's chunk ticking test).
        if (status == SoulCore.status.NOT_LOADED && NativeAccess.loadChunk(world.id, x >> 4, z >> 4)) {
            status = call.getAsInt();
        }
        if (status == SoulCore.status.WRONG_OWNER && Events.depth > 0) {
            Layer.server.scheduler.onWorld(world.id, () -> set(state, applyPhysics, what));
            return;
        }
        Ctx.check(status, what);
    }

    @Override
    public org.bukkit.block.BlockState getState() {
        return getState(true);
    }

    @Override
    public org.bukkit.block.BlockState getState(boolean useSnapshot) {
        if (Ctx.asyncTask()) return Layer.server.scheduler.onWorldAndWait(world.id, () -> getState(useSnapshot));
        int id = stateId();
        var state = VBlockState.create(world, x, y, z, id, fixedState < 0);
        if (!useSnapshot && state instanceof VTileState tile) tile.bind();
        return state;
    }

    @Override
    public boolean isEmpty() {
        return getType().isAir();
    }

    @Override
    public boolean isLiquid() {
        Material m = getType();
        return m == Material.WATER || m == Material.LAVA;
    }

    /** {@code getDestroyProgress}: the share of the block the player breaks per tick with what it holds. */
    @Override
    public float getBreakSpeed(org.bukkit.entity.Player player) {
        VEntityKinds.notNull(player, "Player");
        var s = Native.scratch();
        MemorySegment pos = s.alloc(SoulCore.BlockPos.SIZE);
        pos.set(JAVA_INT, SoulCore.BlockPos.x, x);
        pos.set(JAVA_INT, SoulCore.BlockPos.y, y);
        pos.set(JAVA_INT, SoulCore.BlockPos.z, z);
        MemorySegment out = s.alloc(4);
        Ctx.check(
                SoulBlocks.destroy_progress(Ctx.current(), Api.world(world.id), pos, s.uuid(player.getUniqueId()), out),
                "Block.getBreakSpeed");
        return out.get(JAVA_FLOAT, 0);
    }

    @Override
    public boolean isSuffocating() {
        return VBlockSources.blockCall(world, x, y, z, SoulBlocks::is_suffocating, "Block.isSuffocating");
    }

    /**
     * {@code Level.getBiome}: the stored biome of the nearest quarter-block corner after Vanilla's
     * seeded jitter ({@code BiomeManager}'s zoom), as blocks see it (grass colour, rain).
     */
    @Override
    public org.bukkit.block.Biome getComputedBiome() {
        long seed = zoomSeed(world.getSeed());
        int bx = x - 2;
        int by = y - 2;
        int bz = z - 2;
        int qx = bx >> 2;
        int qy = by >> 2;
        int qz = bz >> 2;
        double fx = (bx & 3) / 4.0;
        double fy = (by & 3) / 4.0;
        double fz = (bz & 3) / 4.0;
        int best = 0;
        double nearest = Double.POSITIVE_INFINITY;
        for (int corner = 0; corner < 8; corner++) {
            boolean lx = (corner & 4) == 0;
            boolean ly = (corner & 2) == 0;
            boolean lz = (corner & 1) == 0;
            double d = fiddledDistance(
                    seed,
                    lx ? qx : qx + 1,
                    ly ? qy : qy + 1,
                    lz ? qz : qz + 1,
                    lx ? fx : fx - 1,
                    ly ? fy : fy - 1,
                    lz ? fz : fz - 1);
            if (nearest > d) {
                best = corner;
                nearest = d;
            }
        }
        int cx = (best & 4) == 0 ? qx : qx + 1;
        int cy = (best & 2) == 0 ? qy : qy + 1;
        int cz = (best & 1) == 0 ? qz : qz + 1;
        int minY = world.getMinHeight();
        int qyClamped = Math.clamp(cy, minY >> 2, (world.getMaxHeight() - 1) >> 2);
        String key = NativeAccess.biome(world, cx << 2, qyClamped << 2, cz << 2);
        org.bukkit.NamespacedKey k = key == null ? null : org.bukkit.NamespacedKey.fromString(key);
        org.bukkit.block.Biome b = k == null ? null : org.bukkit.Registry.BIOME.get(k);
        return b != null ? b : org.bukkit.block.Biome.PLAINS;
    }

    /** {@code BiomeManager.obfuscateSeed}: the first 8 bytes (little-endian) of SHA-256 of the seed's little-endian bytes. */
    private static long zoomSeed(long seed) {
        try {
            byte[] in = java.nio.ByteBuffer.allocate(8)
                    .order(java.nio.ByteOrder.LITTLE_ENDIAN)
                    .putLong(seed)
                    .array();
            byte[] hash = java.security.MessageDigest.getInstance("SHA-256").digest(in);
            return java.nio.ByteBuffer.wrap(hash, 0, 8)
                    .order(java.nio.ByteOrder.LITTLE_ENDIAN)
                    .getLong();
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** {@code LinearCongruentialGenerator.next}. */
    private static long lcg(long a, long b) {
        return a * (a * 6364136223846793005L + 1442695040888963407L) + b;
    }

    /** {@code BiomeManager.getFiddledDistance}. */
    private static double fiddledDistance(long seed, int x, int y, int z, double fx, double fy, double fz) {
        long l = lcg(seed, x);
        l = lcg(l, y);
        l = lcg(l, z);
        l = lcg(l, x);
        l = lcg(l, y);
        l = lcg(l, z);
        double dx = fiddle(l);
        l = lcg(l, seed);
        double dy = fiddle(l);
        l = lcg(l, seed);
        double dz = fiddle(l);
        return (fz + dz) * (fz + dz) + (fy + dy) * (fy + dy) + (fx + dx) * (fx + dx);
    }

    /** {@code BiomeManager.getFiddle}. */
    private static double fiddle(long l) {
        double d = Math.floorMod(l >> 24, 1024) / 1024.0;
        return (d - 0.5) * 0.9;
    }

    @Override
    public org.bukkit.block.Biome getBiome() {
        String key = NativeAccess.biome(world, x, y, z);
        org.bukkit.NamespacedKey k = key == null ? null : org.bukkit.NamespacedKey.fromString(key);
        org.bukkit.block.Biome b = k == null ? null : org.bukkit.Registry.BIOME.get(k);
        if (b == null) throw new IllegalStateException("Unknown biome " + key);
        return b;
    }

    @Override
    public boolean isPassable() {
        return !getType().isSolid();
    }

    @Override
    public int getX() {
        return x;
    }

    @Override
    public int getY() {
        return y;
    }

    @Override
    public int getZ() {
        return z;
    }

    @Override
    public World getWorld() {
        return world;
    }

    @Override
    public Location getLocation() {
        return new Location(world, x, y, z);
    }

    @Override
    public Block getRelative(int dx, int dy, int dz) {
        return create(world, x + dx, y + dy, z + dz);
    }

    @Override
    public Block getRelative(BlockFace face) {
        return getRelative(face.getModX(), face.getModY(), face.getModZ());
    }

    @Override
    public Location getLocation(Location loc) {
        if (loc != null) {
            loc.setWorld(world);
            loc.set(x, y, z);
            loc.setYaw(0);
            loc.setPitch(0);
        }
        return loc;
    }

    @Override
    public Block getRelative(BlockFace face, int distance) {
        return getRelative(face.getModX() * distance, face.getModY() * distance, face.getModZ() * distance);
    }

    @Override
    public BlockFace getFace(Block block) {
        for (BlockFace face : BlockFace.values()) {
            if (block.getX() == x + face.getModX()
                    && block.getY() == y + face.getModY()
                    && block.getZ() == z + face.getModZ()) {
                return face;
            }
        }
        return null;
    }

    @Override
    public org.bukkit.Chunk getChunk() {
        return world.getChunkAt(x >> 4, z >> 4);
    }

    @Override
    @SuppressWarnings("deprecation")
    public byte getData() {
        return LegacyMaterials.data(getBlockData()).getData();
    }

    /** {@code {sky, block}} light here. */
    private int[] light() {
        if (Ctx.asyncTask()) {
            return Layer.server.scheduler.onWorldAndWait(world.id, this::light);
        }
        NativeAccess.requireChunk(world, x >> 4, z >> 4);
        var s = Native.scratch();
        MemorySegment out = s.alloc(SoulBlocks.Light.SIZE);
        int status = SoulBlocks.light(Ctx.current(), Api.world(world.id), pos(s), out);
        Ctx.check(status, "Block light");
        return new int[] {out.get(JAVA_INT, SoulBlocks.Light.sky), out.get(JAVA_INT, SoulBlocks.Light.block)};
    }

    /** Vanilla's {@code getMaxLocalRawBrightness}: block light or sky light less the sky's darkness. */
    @Override
    public byte getLightLevel() {
        int[] light = light();
        return (byte) Math.max(light[1], light[0] - world.skyDarken());
    }

    @Override
    public byte getLightFromSky() {
        return (byte) light()[0];
    }

    @Override
    public byte getLightFromBlocks() {
        return (byte) light()[1];
    }

    /** {@code Biome.getTemperature(pos, seaLevel)}: the biome's temperature adjusted for the height (blocks 1.6). */
    @Override
    public double getTemperature() {
        if (!NativeProps.hasBlocks()) {
            return world.getTemperature(x, y, z);
        }
        return NativeProps.temperature(this);
    }

    @Override
    public double getHumidity() {
        return world.getHumidity(x, y, z);
    }

    @Override
    public boolean isSolid() {
        return getType().isSolid();
    }

    /** Vanilla's {@code hasCollision} of the block's type. */
    @Override
    public boolean isCollidable() {
        return getType().asBlockType().hasCollision();
    }

    @Override
    public boolean isBurnable() {
        return getType().isBurnable();
    }

    @Override
    public boolean isReplaceable() {
        int[] info = NativeAccess.blockType(getType().getKey().toString());
        return info != null && (info[3] & SoulData.block_type_flag.REPLACEABLE) != 0;
    }

    @Override
    public String translationKey() {
        return getType().getBlockTranslationKey();
    }

    @Override
    @SuppressWarnings("deprecation")
    public String getTranslationKey() {
        return translationKey();
    }

    @Override
    public void setBiome(org.bukkit.block.Biome biome) {
        if (!NativeAccess.setBiome(world, x, y, z, x, y, z, biome.getKey().toString())) {
            throw new IllegalStateException("Block.setBiome failed");
        }
    }

    // ----- Metadata (Metadatable): per block position, kept for the server's lifetime as
    // Bukkit's block metadata store does.

    private static final java.util.Map<Block, java.util.Map<String, java.util.List<org.bukkit.metadata.MetadataValue>>>
            METADATA = new java.util.concurrent.ConcurrentHashMap<>();

    @Override
    public void setMetadata(String key, org.bukkit.metadata.MetadataValue value) {
        if (value == null) {
            throw new IllegalArgumentException("Value cannot be null");
        }
        key = String.valueOf(key);
        var owner = value.getOwningPlugin();
        if (owner == null) {
            throw new IllegalArgumentException("Plugin cannot be null");
        }
        var values = METADATA.computeIfAbsent(this, b -> new java.util.concurrent.ConcurrentHashMap<>())
                .computeIfAbsent(key, k -> new java.util.concurrent.CopyOnWriteArrayList<>());
        values.removeIf(v -> v.getOwningPlugin() == owner);
        values.add(value);
    }

    @Override
    public java.util.List<org.bukkit.metadata.MetadataValue> getMetadata(String key) {
        var map = METADATA.get(this);
        var values = map == null ? null : map.get(String.valueOf(key));
        return values == null ? java.util.List.of() : java.util.List.copyOf(values);
    }

    @Override
    public boolean hasMetadata(String key) {
        var map = METADATA.get(this);
        var values = map == null ? null : map.get(String.valueOf(key));
        return values != null && !values.isEmpty();
    }

    @Override
    public void removeMetadata(String key, org.bukkit.plugin.Plugin owner) {
        if (owner == null) {
            throw new IllegalArgumentException("Plugin cannot be null");
        }
        var map = METADATA.get(this);
        var values = map == null ? null : map.get(String.valueOf(key));
        if (values != null) {
            values.removeIf(v -> v.getOwningPlugin() == owner);
            if (values.isEmpty()) {
                map.remove(key);
                if (map.isEmpty()) {
                    METADATA.remove(this);
                }
            }
        }
    }

    // ----- Breaking, drops, redstone, bone meal and ticks (blocks 1.1)

    /** Destroys the block as Vanilla does (flags from {@code SoulBlocks.destroy_flag}); whether it changed. */
    private boolean destroy(ItemStack tool, int flags) {
        long handle = tool == null || tool.isEmpty() ? SoulCore.item_stack.EMPTY : Api.stack(VItemStack.snbt(tool));
        try {
            var s = Native.scratch();
            MemorySegment out = s.alloc(4);
            Ctx.check(
                    SoulBlocks.destroy(Ctx.current(), Api.world(world.id), pos(s), handle, s.uuid(NIL), flags, out),
                    "Block.breakNaturally");
            return out.get(JAVA_INT, 0) != 0;
        } finally {
            Api.release(handle);
        }
    }

    private static final java.util.UUID NIL = new java.util.UUID(0, 0);

    @Override
    public boolean breakNaturally() {
        return breakNaturally((ItemStack) null);
    }

    @Override
    public boolean breakNaturally(boolean triggerEffect, boolean dropExperience) {
        return breakNaturally(null, triggerEffect, dropExperience);
    }

    @Override
    public boolean breakNaturally(ItemStack tool) {
        return breakNaturally(tool, false, true);
    }

    @Override
    public boolean breakNaturally(ItemStack tool, boolean triggerEffect, boolean dropExperience) {
        return breakNaturally(tool, triggerEffect, dropExperience, false);
    }

    /**
     * As Paper: drops when no tool is given or the tool is the preferred one; {@code forceEffect}
     * shows the effects even without drops. Whether the block broke and dropped.
     */
    @Override
    public boolean breakNaturally(ItemStack tool, boolean triggerEffect, boolean dropExperience, boolean forceEffect) {
        boolean drops = tool == null || BlockFacts.preferredTool(tool, stateId());
        int flags = (drops ? SoulBlocks.destroy_flag.DROP_ITEMS : 0)
                | (dropExperience ? SoulBlocks.destroy_flag.DROP_XP : 0)
                | (triggerEffect && (drops || forceEffect) ? SoulBlocks.destroy_flag.EFFECTS : 0);
        return destroy(tool, flags) && drops;
    }

    @Override
    public java.util.Collection<ItemStack> getDrops() {
        return getDrops(null, null);
    }

    @Override
    public java.util.Collection<ItemStack> getDrops(ItemStack tool) {
        return getDrops(tool, null);
    }

    /** As Paper: nothing when a tool is given that is not the preferred one. */
    @Override
    public java.util.Collection<ItemStack> getDrops(ItemStack tool, org.bukkit.entity.Entity entity) {
        if (Ctx.asyncTask()) {
            return Layer.server.scheduler.onWorldAndWait(world.id, () -> getDrops(tool, entity));
        }
        return tool == null || BlockFacts.preferredTool(tool, stateId()) ? drops(tool, entity) : java.util.List.of();
    }

    private java.util.List<ItemStack> drops(ItemStack tool, org.bukkit.entity.Entity entity) {
        NativeAccess.requireChunk(world, x >> 4, z >> 4);
        long handle = tool == null || tool.isEmpty() ? SoulCore.item_stack.EMPTY : Api.stack(VItemStack.snbt(tool));
        java.util.List<Long> stacks = new java.util.ArrayList<>();
        try {
            var s = Native.scratch();
            MemorySegment pos = pos(s);
            MemorySegment breaker = s.uuid(entity == null ? NIL : entity.getUniqueId());
            MemorySegment handleWorld = Api.world(world.id);
            int status = Native.forEach(
                    sink -> SoulBlocks.drops(Ctx.current(), handleWorld, pos, handle, breaker, sink),
                    item -> stacks.add(item.get(JAVA_LONG, 0)));
            if (status != SoulCore.status.OK) stacks.forEach(Api::release);
            Ctx.check(status, "Block.getDrops");
        } finally {
            Api.release(handle);
        }
        java.util.List<ItemStack> out = new java.util.ArrayList<>(stacks.size());
        for (long stack : stacks) {
            out.add(VItemStack.fromSnbt(Api.take(stack)));
        }
        return out;
    }

    @Override
    public boolean isPreferredTool(ItemStack tool) {
        return BlockFacts.preferredTool(tool, stateId());
    }

    /** As Paper: a tool is valid when the block drops something with it. */
    @Override
    public boolean isValidTool(ItemStack tool) {
        return !getDrops(tool).isEmpty();
    }

    private int signal(int face, int kind) {
        if (Ctx.asyncTask()) {
            return Layer.server.scheduler.onWorldAndWait(world.id, () -> signal(face, kind));
        }
        NativeAccess.requireChunk(world, x >> 4, z >> 4);
        var s = Native.scratch();
        MemorySegment out = s.alloc(4);
        int status = SoulBlocks.signal(Ctx.current(), Api.world(world.id), pos(s), face, kind, out);
        Ctx.check(status, "Block redstone signal");
        return out.get(JAVA_INT, 0);
    }

    /** Vanilla's {@code canSurvive} of {@code data} here: whether it would stay on its support. */
    @Override
    public boolean canPlace(org.bukkit.block.data.BlockData data) {
        if (data == null) {
            throw new IllegalArgumentException("Data cannot be null");
        }
        if (Ctx.asyncTask()) {
            return Layer.server.scheduler.onWorldAndWait(world.id, () -> canPlace(data));
        }
        NativeAccess.requireChunk(world, x >> 4, z >> 4);
        var s = Native.scratch();
        MemorySegment out = s.alloc(4);
        int status =
                SoulBlocks.can_survive(Ctx.current(), Api.world(world.id), pos(s), ((VBlockData) data).stateId(), out);
        Ctx.check(status, "Block.canPlace");
        return out.get(JAVA_INT, 0) != 0;
    }

    private static int face(BlockFace face) {
        int f = BlockFacts.face(face);
        if (f < 0) {
            throw new IllegalArgumentException("not a block face: " + face);
        }
        return f;
    }

    @Override
    public boolean isBlockPowered() {
        return signal(0, SoulBlocks.signal_kind.DIRECT_TO) > 0;
    }

    @Override
    public boolean isBlockIndirectlyPowered() {
        return signal(0, SoulBlocks.signal_kind.NEIGHBOR) > 0;
    }

    /** As Paper: the signal this block gives towards {@code face} ({@code hasSignal(pos, face)}). */
    @Override
    public boolean isBlockFacePowered(BlockFace face) {
        if (face == null) {
            throw new IllegalArgumentException("face cannot be null");
        }
        return signal(face(face), SoulBlocks.signal_kind.SIGNAL) > 0;
    }

    /** As Paper: that signal, or the power of a redstone wire on that side. */
    @Override
    public boolean isBlockFaceIndirectlyPowered(BlockFace face) {
        return Math.max(signal(face(face), SoulBlocks.signal_kind.SIGNAL), wirePower(getRelative(face))) > 0;
    }

    private static int wirePower(Block block) {
        return block.getBlockData() instanceof org.bukkit.block.data.type.RedstoneWire wire ? wire.getPower() : 0;
    }

    /**
     * The strongest signal into the block from {@code face} ({@code SELF}: every side) that the
     * neighbour gives towards it, a wire's own power counting; 15 if powered otherwise, else 0.
     */
    @Override
    public int getBlockPower(BlockFace face) {
        if (face == null) {
            throw new IllegalArgumentException("face cannot be null");
        }
        int power = 0;
        for (BlockFace side : SIDES) {
            if (face != BlockFace.SELF && face != side) {
                continue;
            }
            VBlock next = (VBlock) getRelative(side);
            int signal = next.signal(face(side), SoulBlocks.signal_kind.SIGNAL);
            if (signal > 0) {
                power = Math.max(power, Math.max(signal, wirePower(next)));
            }
        }
        if (power > 0) {
            return power;
        }
        boolean powered = face == BlockFace.SELF ? isBlockIndirectlyPowered() : isBlockFaceIndirectlyPowered(face);
        return powered ? 15 : 0;
    }

    private static final BlockFace[] SIDES = {
        BlockFace.DOWN, BlockFace.UP, BlockFace.NORTH, BlockFace.SOUTH, BlockFace.WEST, BlockFace.EAST,
    };

    @Override
    public int getBlockPower() {
        return getBlockPower(BlockFace.SELF);
    }

    @Override
    public boolean applyBoneMeal(BlockFace face) {
        var s = Native.scratch();
        MemorySegment out = s.alloc(4);
        Ctx.check(
                SoulBlocks.bone_meal(Ctx.current(), Api.world(world.id), pos(s), face(face), out),
                "Block.applyBoneMeal");
        return out.get(JAVA_INT, 0) != 0;
    }

    private void tick(int kind, String what) {
        var s = Native.scratch();
        Ctx.check(SoulBlocks.tick_block(Ctx.current(), Api.world(world.id), pos(s), kind), what);
    }

    @Override
    public void tick() {
        tick(SoulBlocks.tick_kind.SCHEDULED, "Block.tick");
    }

    @Override
    public void randomTick() {
        tick(SoulBlocks.tick_kind.RANDOM, "Block.randomTick");
    }

    @Override
    public void fluidTick() {
        tick(SoulBlocks.tick_kind.FLUID, "Block.fluidTick");
    }

    @Override
    public org.bukkit.SoundGroup getBlockSoundGroup() {
        return BlockFacts.of(stateId()).sound();
    }

    @SuppressWarnings("deprecation")
    @Override
    public com.destroystokyo.paper.block.BlockSoundGroup getSoundGroup() {
        return BlockFacts.of(stateId()).sound().paper();
    }

    @Override
    public org.bukkit.block.PistonMoveReaction getPistonMoveReaction() {
        return BlockFacts.pistonReaction(stateId());
    }

    /** Vanilla's legacy {@code isSolid} of the block, as {@link #isSolid()}. */
    @Override
    public boolean isBuildable() {
        return isSolid();
    }

    /** The block's collision boxes relative to the block. */
    @Override
    public org.bukkit.util.VoxelShape getCollisionShape() {
        java.util.List<org.bukkit.util.BoundingBox> boxes = new java.util.ArrayList<>();
        for (double[] b : ownBoxes()) {
            boxes.add(new org.bukkit.util.BoundingBox(b[0] - x, b[1] - y, b[2] - z, b[3] - x, b[4] - y, b[5] - z));
        }
        return new BlockFacts.Shape(java.util.List.copyOf(boxes));
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof VBlock b && b.world == world && b.x == x && b.y == y && b.z == z;
    }

    @Override
    public int hashCode() {
        return ((y * 31 + z) * 31 + x) * 31 + world.id;
    }

    /**
     * The bounds of the block's collision boxes (Vanilla's collision shape), in world
     * coordinates; an empty box at the block's corner when it has none (air, flowers).
     */
    @Override
    public org.bukkit.util.BoundingBox getBoundingBox() {
        double[] lo = {Double.MAX_VALUE, Double.MAX_VALUE, Double.MAX_VALUE};
        double[] hi = {-Double.MAX_VALUE, -Double.MAX_VALUE, -Double.MAX_VALUE};
        java.util.List<double[]> own = ownBoxes();
        for (double[] box : own) {
            for (int a = 0; a < 3; a++) {
                lo[a] = Math.min(lo[a], box[a]);
                hi[a] = Math.max(hi[a], box[3 + a]);
            }
        }
        // no shape: Paper's empty box at the origin
        return !own.isEmpty()
                ? new org.bukkit.util.BoundingBox(lo[0], lo[1], lo[2], hi[0], hi[1], hi[2])
                : new org.bukkit.util.BoundingBox();
    }

    /** The offsets of {@code Vec3.x}, {@code y} and {@code z}. */
    private static final long[] AXES = {SoulCore.Vec3.x, SoulCore.Vec3.y, SoulCore.Vec3.z};

    /** The block's collision boxes in world coordinates ({@code min} then {@code max}). */
    private java.util.List<double[]> ownBoxes() {
        if (Ctx.asyncTask()) return Layer.server.scheduler.onWorldAndWait(world.id, this::ownBoxes);
        NativeAccess.requireChunk(world, x >> 4, z >> 4);
        var s = Native.scratch();
        MemorySegment area = s.alloc(SoulCore.Aabb.SIZE);
        setVec(area, SoulCore.Aabb.min, x + 1e-7, y + 1e-7, z + 1e-7);
        setVec(area, SoulCore.Aabb.max, x + 1 - 1e-7, y + 1 - 1e-7, z + 1 - 1e-7);
        MemorySegment handle = Api.world(world.id);
        java.util.List<double[]> found = new java.util.ArrayList<>();
        int status = Native.forEach(sink -> SoulWorlds.collision_boxes(Ctx.current(), handle, area, 0, sink), item -> {
            double[] box = new double[6];
            for (int a = 0; a < 3; a++) {
                box[a] = item.get(JAVA_DOUBLE, SoulCore.Aabb.min + AXES[a]);
                box[3 + a] = item.get(JAVA_DOUBLE, SoulCore.Aabb.max + AXES[a]);
            }
            found.add(box);
        });
        Ctx.check(status, "Block collision shape");
        double[] cell = {x, y, z};
        // A box of this block starts in its cell (a fence below reaches in from outside).
        found.removeIf(box -> {
            for (int a = 0; a < 3; a++) {
                if (box[a] < cell[a] - 1e-7 || box[a] >= cell[a] + 1) {
                    return true;
                }
            }
            return false;
        });
        return found;
    }

    private static void setVec(MemorySegment seg, long offset, double vx, double vy, double vz) {
        seg.set(JAVA_DOUBLE, offset + SoulCore.Vec3.x, vx);
        seg.set(JAVA_DOUBLE, offset + SoulCore.Vec3.y, vy);
        seg.set(JAVA_DOUBLE, offset + SoulCore.Vec3.z, vz);
    }

    @Override
    public String toString() {
        return "OpenBukkitBlock{world=" + world.getName() + ",x=" + x + ",y=" + y + ",z=" + z + "}";
    }

    /**
     * A ray that only this block stops (its outline shape, with {@code ALWAYS} or {@code
     * SOURCE_ONLY} also its fluid); the blocks before it are passed through.
     */
    @Override
    public org.bukkit.util.RayTraceResult rayTrace(
            org.bukkit.Location start,
            org.bukkit.util.Vector direction,
            double maxDistance,
            org.bukkit.FluidCollisionMode fluidCollisionMode) {
        if (start == null || direction == null) {
            throw new IllegalArgumentException("start and direction cannot be null");
        }
        if (maxDistance <= 0 || direction.lengthSquared() == 0) {
            return null;
        }
        org.bukkit.util.Vector dir = direction.clone().normalize();
        // Start just before the ray enters this block's cell; nothing is hit before it.
        double enter = 0;
        double exit = maxDistance;
        double[] p = {start.getX(), start.getY(), start.getZ()};
        double[] d = {dir.getX(), dir.getY(), dir.getZ()};
        int[] b = {x, y, z};
        for (int i = 0; i < 3; i++) {
            if (d[i] == 0) {
                if (p[i] < b[i] || p[i] > b[i] + 1) {
                    return null;
                }
                continue;
            }
            double t1 = (b[i] - p[i]) / d[i];
            double t2 = (b[i] + 1 - p[i]) / d[i];
            enter = Math.max(enter, Math.min(t1, t2));
            exit = Math.min(exit, Math.max(t1, t2));
        }
        if (enter > exit) {
            return null;
        }
        double from = Math.max(0, enter - 1.0e-4);
        io.papermc.paper.math.Position at =
                io.papermc.paper.math.Position.fine(p[0] + d[0] * from, p[1] + d[1] * from, p[2] + d[2] * from);
        return world.rayTraceBlocks(
                at,
                dir,
                Math.min(maxDistance, exit + 1.0e-4) - from,
                fluidCollisionMode,
                false,
                hit -> hit.getX() == x && hit.getY() == y && hit.getZ() == z);
    }
}

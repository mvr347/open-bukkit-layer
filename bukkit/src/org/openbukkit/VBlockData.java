// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import java.lang.invoke.MethodHandle;
import org.bukkit.Material;
import org.bukkit.block.data.BlockData;
import org.openbukkit.jvm.Native;

/**
 * A block state as Bukkit {@link BlockData}: its state id; text and type come from the server.
 * Each block is an instance of its data class ({@code Ageable} for wheat, {@code Stairs} for
 * stairs, as {@code BlockType.Typed} names it), with the properties of {@link BlockProperties}.
 */
public abstract class VBlockData extends BlockProperties implements BlockData, Cloneable {
    /**
     * A block data of each material's data class, by ordinal, that new ones are copied from (a
     * copy allocates as a plain {@code new} would, a constructor handle that is not constant does
     * not); filled on first use (a race only builds one twice), never handed out.
     */
    private static final VBlockData[] PROTOTYPES = new VBlockData[Material.values().length];

    protected VBlockData(int state) {
        super(state);
    }

    public static BlockData of(int state) {
        Material material = Materials.of(state);
        VBlockData prototype = PROTOTYPES[material.ordinal()];
        if (prototype == null) {
            try {
                prototype = (VBlockData) constructor(material).invokeExact(state);
            } catch (Throwable t) {
                throw Native.rethrow(t);
            }
            PROTOTYPES[material.ordinal()] = prototype;
        }
        VBlockData data = prototype.copy();
        data.state = state;
        return data;
    }

    /** A field by field copy: the constructors only store the state. */
    private VBlockData copy() {
        try {
            return (VBlockData) fieldCopy();
        } catch (CloneNotSupportedException e) {
            throw new IllegalStateException(e);
        }
    }

    private static MethodHandle constructor(Material material) {
        Class<?> data = dataClass(material);
        Class<? extends VBlockData> base = BlockDataKinds.base(data);
        if (NmsMode.attached() && data.getPackageName().equals("org.bukkit.block.data.type")) {
            // CraftBukkit's class name of the block's data (CMILib casts a beehive's to CraftBeehive).
            Class<?> c = named(data);
            try {
                return java.lang.invoke.MethodHandles.privateLookupIn(c, java.lang.invoke.MethodHandles.lookup())
                        .findConstructor(c, java.lang.invoke.MethodType.methodType(void.class, int.class))
                        .asType(java.lang.invoke.MethodType.methodType(VBlockData.class, int.class));
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException(e);
            }
        }
        return data == BlockData.class
                ? Impl.constructor(base, int.class)
                        .asType(java.lang.invoke.MethodType.methodType(VBlockData.class, int.class))
                : Impl.constructorWith(base, data, VBlockData.class, int.class);
    }

    private static final String CRAFT_IMPL = "org.bukkit.craftbukkit.block.impl.Craft";

    /** NMS mode: the block data class of a specific block data interface, under CraftBukkit's name. */
    private static Class<?> named(Class<?> data) {
        return Impl.named(
                BlockDataKinds.base(data),
                CRAFT_IMPL + data.getSimpleName(),
                org.bukkit.craftbukkit.block.impl.BlockDataClasses.class,
                data);
    }

    /**
     * NMS mode: the block data class of a CraftBukkit name ({@code block.impl.CraftBeehive}), made
     * when a plugin asks for it by name before any such block data exists; null for other names.
     */
    static Class<?> craftClass(String name) {
        if (!name.startsWith(CRAFT_IMPL)) {
            return null;
        }
        try {
            Class<?> data = Class.forName(
                    "org.bukkit.block.data.type." + name.substring(CRAFT_IMPL.length()),
                    false,
                    VBlockData.class.getClassLoader());
            return BlockData.class.isAssignableFrom(data) && data.isInterface() ? named(data) : null;
        } catch (ClassNotFoundException e) {
            return null;
        }
    }

    /**
     * The block data interface of a block type, as the API declares it ({@code BlockType.Typed<Ageable> WHEAT});
     * {@code BlockData} for blocks without one.
     */
    public static Class<? extends BlockData> dataClass(Material material) {
        if (material == null || !material.isBlock() || material.isLegacy()) {
            return BlockData.class;
        }
        try {
            java.lang.reflect.Type t = org.bukkit.block.BlockType.class
                    .getField(material.getKey().getKey().toUpperCase(java.util.Locale.ROOT))
                    .getGenericType();
            if (t instanceof java.lang.reflect.ParameterizedType p
                    && p.getActualTypeArguments()[0] instanceof Class<?> c
                    && BlockData.class.isAssignableFrom(c)) {
                return c.asSubclass(BlockData.class);
            }
        } catch (NoSuchFieldException e) {
            return BlockData.class;
        }
        return BlockData.class;
    }

    /** The block data of a text such as {@code minecraft:oak_log[axis=x]} (missing properties: defaults). */
    public static BlockData parse(String text) {
        String t = text.strip();
        if (!t.contains(":")) {
            t = "minecraft:" + t;
        }
        int id = NativeAccess.stateId(t);
        if (id < 0 && t.contains("[")) {
            // Fill the properties the text leaves out from the default state.
            String type = t.substring(0, t.indexOf('['));
            int def = NativeAccess.stateId(type);
            String full = def < 0 ? null : NativeAccess.stateName(def);
            if (full != null && full.contains("[")) {
                java.util.Map<String, String> props = props(full);
                props.putAll(props(t));
                StringBuilder b = new StringBuilder(type).append('[');
                props.forEach((k, v) -> b.append(b.charAt(b.length() - 1) == '[' ? "" : ",")
                        .append(k)
                        .append('=')
                        .append(v));
                id = NativeAccess.stateId(b.append(']').toString());
            }
        }
        if (id < 0) {
            throw new IllegalArgumentException("Could not parse data: " + text);
        }
        BlockData data = of(id);
        if (t.contains("[") && data instanceof VBlockData v) {
            v.specified = props(t).keySet();
        }
        return data;
    }

    /** The properties the text this data was parsed from named; null when not parsed from text. */
    private java.util.Set<String> specified;

    private static java.util.Map<String, String> props(String name) {
        java.util.Map<String, String> out = new java.util.LinkedHashMap<>();
        int open = name.indexOf('[');
        if (open < 0) {
            return out;
        }
        for (String p : name.substring(open + 1, name.length() - 1).split(",")) {
            int eq = p.indexOf('=');
            if (eq > 0) {
                out.put(p.substring(0, eq).trim(), p.substring(eq + 1).trim());
            }
        }
        return out;
    }

    @Override
    public int stateId() {
        return state;
    }

    @Override
    public Material getMaterial() {
        return Materials.of(state);
    }

    @Override
    public String getAsString() {
        String s = NativeAccess.stateName(state);
        return s == null ? "minecraft:air" : s;
    }

    @Override
    public String getAsString(boolean hideUnspecified) {
        String full = getAsString();
        int open = full.indexOf('[');
        if (!hideUnspecified || specified == null || open < 0) {
            return full;
        }
        // as Paper: only the properties the parsed text named, in the state's order
        StringBuilder b = new StringBuilder(full.substring(0, open));
        String sep = "[";
        for (var e : props(full).entrySet()) {
            if (specified.contains(e.getKey())) {
                b.append(sep).append(e.getKey()).append('=').append(e.getValue());
                sep = ",";
            }
        }
        return sep.equals("[") ? b.toString() : b.append(']').toString();
    }

    /** A detached block state of this data (no world), with an empty block entity where it has one. */
    @Override
    public org.bukkit.block.BlockState createBlockState() {
        return ArgumentValues.blockState(getAsString(), java.util.Map.of());
    }

    /** The state can occlude ({@code canOcclude}), unlike the block type's, which is whether it conducts redstone. */
    @Override
    public boolean isOccluding() {
        return BlockFacts.of(state).has(org.openbukkit.abi.SoulData.BLOCK_STATE_FLAG_OCCLUDING);
    }

    @Override
    public org.bukkit.SoundGroup getSoundGroup() {
        return BlockFacts.of(state).sound();
    }

    @Override
    public org.bukkit.block.PistonMoveReaction getPistonMoveReaction() {
        return BlockFacts.pistonReaction(state);
    }

    @Override
    public int getLightEmission() {
        return BlockFacts.of(state).lightEmission();
    }

    @Override
    public org.bukkit.Color getMapColor() {
        return BlockFacts.mapColor(state);
    }

    @Override
    public boolean isRandomlyTicked() {
        return BlockFacts.of(state).has(org.openbukkit.abi.SoulData.BLOCK_STATE_FLAG_RANDOM_TICKS);
    }

    @Override
    public boolean requiresCorrectToolForDrops() {
        return BlockFacts.of(state).has(org.openbukkit.abi.SoulData.BLOCK_STATE_FLAG_REQUIRES_TOOL);
    }

    @Override
    public boolean isPreferredTool(org.bukkit.inventory.ItemStack tool) {
        VEntityKinds.notNull(tool, "tool");
        return BlockFacts.preferredTool(tool, state);
    }

    @Override
    public float getDestroySpeed(org.bukkit.inventory.ItemStack tool, boolean considerEnchantments) {
        java.util.Objects.requireNonNull(tool, "itemStack");
        return BlockFacts.destroySpeed(tool, state, considerEnchantments);
    }

    /** {@code isFaceSturdy} on an empty level ({@code soulshale.blocks} 1.2). */
    @Override
    public boolean isFaceSturdy(org.bukkit.block.BlockFace face, org.bukkit.block.BlockSupport support) {
        VEntityKinds.notNull(face, "face");
        VEntityKinds.notNull(support, "support");
        int f = BlockFacts.face(face);
        if (f < 0) {
            // as Paper: a face that is no side of a block has no direction
            throw new NullPointerException("The face must be one of the six sides of a block (" + face + ")");
        }
        int kind = switch (support) {
            case FULL -> org.openbukkit.abi.SoulBlocks.SUPPORT_TYPE_FULL;
            case CENTER -> org.openbukkit.abi.SoulBlocks.SUPPORT_TYPE_CENTER;
            case RIGID -> org.openbukkit.abi.SoulBlocks.SUPPORT_TYPE_RIGID;
        };
        var s = org.openbukkit.jvm.Native.scratch();
        java.lang.foreign.MemorySegment out = s.alloc(4);
        Ctx.check(
                org.openbukkit.abi.SoulBlocks.face_sturdy(org.openbukkit.jvm.Native.plugin, state, f, kind, out),
                "BlockData.isFaceSturdy");
        return out.get(java.lang.foreign.ValueLayout.JAVA_INT, 0) != 0;
    }

    /** {@code canSurvive}: whether this state could stay where {@code block} is, with its neighbours now. */
    @Override
    public boolean isSupported(org.bukkit.block.Block block) {
        if (block == null) {
            throw new IllegalArgumentException("block cannot be null");
        }
        VWorld world = (VWorld) block.getWorld();
        var s = org.openbukkit.jvm.Native.scratch();
        java.lang.foreign.MemorySegment pos = s.alloc(org.openbukkit.abi.SoulCore.BlockPos.SIZE);
        pos.set(java.lang.foreign.ValueLayout.JAVA_INT, org.openbukkit.abi.SoulCore.BlockPos.x, block.getX());
        pos.set(java.lang.foreign.ValueLayout.JAVA_INT, org.openbukkit.abi.SoulCore.BlockPos.y, block.getY());
        pos.set(java.lang.foreign.ValueLayout.JAVA_INT, org.openbukkit.abi.SoulCore.BlockPos.z, block.getZ());
        java.lang.foreign.MemorySegment out = s.alloc(4);
        Ctx.check(
                org.openbukkit.abi.SoulBlocks.can_survive(Ctx.current(), Api.world(world.id), pos, state, out),
                "BlockData.isSupported");
        return out.get(java.lang.foreign.ValueLayout.JAVA_INT, 0) != 0;
    }

    @Override
    public boolean isSupported(org.bukkit.Location location) {
        return isSupported(location.getBlock());
    }

    /** The collision shape of this state at {@code location} (with bamboo's and dripstone's offset there). */
    @Override
    public org.bukkit.util.VoxelShape getCollisionShape(org.bukkit.Location location) {
        if (location == null || location.getWorld() == null) {
            throw new IllegalArgumentException("location must have a world");
        }
        var s = org.openbukkit.jvm.Native.scratch();
        java.lang.foreign.MemorySegment pos = s.alloc(org.openbukkit.abi.SoulCore.BlockPos.SIZE);
        pos.set(java.lang.foreign.ValueLayout.JAVA_INT, org.openbukkit.abi.SoulCore.BlockPos.x, location.getBlockX());
        pos.set(java.lang.foreign.ValueLayout.JAVA_INT, org.openbukkit.abi.SoulCore.BlockPos.y, location.getBlockY());
        pos.set(java.lang.foreign.ValueLayout.JAVA_INT, org.openbukkit.abi.SoulCore.BlockPos.z, location.getBlockZ());
        java.util.List<org.bukkit.util.BoundingBox> boxes = new java.util.ArrayList<>();
        int status = org.openbukkit.jvm.Native.forEach(
                sink -> org.openbukkit.abi.SoulBlocks.state_shape(org.openbukkit.jvm.Native.plugin, state, pos, sink),
                b -> {
                    double[] v = new double[6];
                    for (int i = 0; i < 3; i++) {
                        v[i] = b.get(
                                java.lang.foreign.ValueLayout.JAVA_DOUBLE,
                                org.openbukkit.abi.SoulCore.Aabb.min + i * 8L);
                        v[3 + i] = b.get(
                                java.lang.foreign.ValueLayout.JAVA_DOUBLE,
                                org.openbukkit.abi.SoulCore.Aabb.max + i * 8L);
                    }
                    boxes.add(new org.bukkit.util.BoundingBox(v[0], v[1], v[2], v[3], v[4], v[5]));
                });
        Ctx.check(status, "BlockData.getCollisionShape");
        return new BlockFacts.Shape(java.util.List.copyOf(boxes));
    }

    /** Replaceable when placing a block, a fact of the block type. */
    @Override
    public boolean isReplaceable() {
        int[] info = NativeAccess.blockType(getMaterial().getKey().toString());
        return info != null && (info[3] & org.openbukkit.abi.SoulData.BLOCK_TYPE_FLAG_REPLACEABLE) != 0;
    }

    @Override
    public boolean matches(BlockData data) {
        return data instanceof VBlockData d && d.state == state;
    }

    @Override
    public BlockData merge(BlockData data) {
        java.util.Objects.requireNonNull(data, "data");
        if (data.getMaterial() != getMaterial()) {
            throw new IllegalArgumentException("States have different types (got " + data + ", expected " + this + ")");
        }
        return data;
    }

    @Override
    public BlockData clone() {
        return of(state);
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof VBlockData d && d.state == state;
    }

    @Override
    public int hashCode() {
        return state;
    }

    @Override
    public String toString() {
        return "OpenBukkitBlockData{" + getAsString() + "}";
    }
}

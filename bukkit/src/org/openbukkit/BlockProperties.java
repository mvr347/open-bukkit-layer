// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.bukkit.Axis;
import org.bukkit.block.BlockFace;
import org.bukkit.block.Orientation;
import org.bukkit.block.data.Bisected;
import org.bukkit.block.data.FaceAttachable;
import org.bukkit.block.data.SideChaining;
import org.bukkit.block.data.type.Bamboo;
import org.bukkit.block.data.type.Bed;
import org.bukkit.block.data.type.Bell;
import org.bukkit.block.data.type.BigDripleaf;
import org.bukkit.block.data.type.CopperGolemStatue;
import org.bukkit.block.data.type.CreakingHeart;
import org.bukkit.block.data.type.Door;
import org.bukkit.block.data.type.RedstoneWire;
import org.bukkit.block.data.type.SculkSensor;
import org.bukkit.block.data.type.Speleothem;
import org.bukkit.block.data.type.TrialSpawner;
import org.bukkit.block.data.type.Vault;
import org.bukkit.block.data.type.Wall;

/**
 * The properties of a block state ({@code minecraft:oak_stairs[facing=north,half=bottom,...]})
 * behind the Bukkit block data interfaces ({@code Ageable}, {@code Directional}, {@code Stairs}
 * ...): every getter reads the property of the state's name, every setter switches to the state
 * with the new value (the object is mutable, as Bukkit's block data is). The allowed values come
 * from the server's states. Methods that several interfaces declare with other meanings or types
 * ({@code getType}, {@code getShape}, {@code getMode}, {@code getFaces}) are in {@link BlockDataKinds}.
 */
public abstract class BlockProperties extends org.bukkit.craftbukkit.block.data.CraftBlockData {
    /** The state id; setters change it. */
    int state;

    /** The allowed values of a property per block type: {@code minecraft:wheat/age} → {@code [0..7]}. */
    private static final Map<String, Set<String>> VALUES = new ConcurrentHashMap<>();

    protected BlockProperties(int state) {
        this.state = state;
    }

    // ----- Reading and writing properties

    private String name() {
        String s = NativeAccess.stateName(state);
        return s == null ? "minecraft:air" : s;
    }

    private static String type(String name) {
        int open = name.indexOf('[');
        return open < 0 ? name : name.substring(0, open);
    }

    private static Map<String, String> props(String name) {
        Map<String, String> out = new LinkedHashMap<>();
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

    /** The value of a property; IllegalStateException when the block has none of that name. */
    protected final String prop(String key) {
        String v = props(name()).get(key);
        if (v == null) {
            throw new IllegalStateException("Open Bukkit Layer: " + type(name()) + " has no property " + key);
        }
        return v;
    }

    protected final boolean has(String key) {
        return props(name()).containsKey(key);
    }

    /** Switches to the state with {@code key=value}; IllegalArgumentException for a value the block does not allow. */
    protected final void set(String key, String value) {
        String name = name();
        Map<String, String> p = props(name);
        if (!p.containsKey(key)) {
            throw new IllegalStateException("Open Bukkit Layer: " + type(name) + " has no property " + key);
        }
        p.put(key, value);
        StringBuilder b = new StringBuilder(type(name)).append('[');
        p.forEach((k, v) -> b.append(b.charAt(b.length() - 1) == '[' ? "" : ",")
                .append(k)
                .append('=')
                .append(v));
        int id = NativeAccess.stateId(b.append(']').toString());
        if (id < 0) {
            throw new IllegalArgumentException("Invalid value " + value + " of " + key + " for " + type(name));
        }
        state = id;
    }

    protected final boolean bool(String key) {
        return Boolean.parseBoolean(prop(key));
    }

    protected final void bool(String key, boolean value) {
        set(key, Boolean.toString(value));
    }

    protected final int integer(String key) {
        return Integer.parseInt(prop(key));
    }

    protected final void integer(String key, int value) {
        if (!values(key).contains(Integer.toString(value))) {
            throw new IllegalArgumentException(
                    "Value " + value + " of " + key + " must be between " + min(key) + " and " + max(key));
        }
        set(key, Integer.toString(value));
    }

    /** The values a property allows for this block, found by trying them on the server's states. */
    protected final Set<String> values(String key) {
        String name = name();
        String type = type(name);
        return VALUES.computeIfAbsent(type + "/" + key, k -> {
            Map<String, String> p = props(name);
            Set<String> out = new LinkedHashSet<>();
            String current = p.get(key);
            if (current == null) {
                return out;
            }
            java.util.List<String> candidates = new java.util.ArrayList<>();
            if (current.equals("true") || current.equals("false")) {
                candidates.addAll(java.util.List.of("false", "true"));
            } else if (current.chars().allMatch(Character::isDigit)) {
                for (int i = 0; i <= 25; i++) {
                    candidates.add(Integer.toString(i));
                }
            } else {
                candidates.addAll(ENUM_VALUES);
            }
            for (String c : candidates) {
                p.put(key, c);
                StringBuilder b = new StringBuilder(type).append('[');
                p.forEach((pk, pv) -> b.append(b.charAt(b.length() - 1) == '[' ? "" : ",")
                        .append(pk)
                        .append('=')
                        .append(pv));
                if (NativeAccess.stateId(b.append(']').toString()) >= 0) {
                    out.add(c);
                }
            }
            return Set.copyOf(out);
        });
    }

    /** Every value an enum-like property of a Vanilla block can take (tried by {@link #values}). */
    private static final java.util.List<String> ENUM_VALUES = buildEnumValues();

    private static java.util.List<String> buildEnumValues() {
        Set<String> all = new LinkedHashSet<>();
        for (Class<? extends Enum<?>> e : java.util.List.<Class<? extends Enum<?>>>of(
                BlockFace.class,
                Axis.class,
                Orientation.class,
                org.bukkit.block.data.Rail.Shape.class,
                org.bukkit.block.data.type.Stairs.Shape.class,
                org.bukkit.block.data.type.Slab.Type.class,
                org.bukkit.block.data.type.Chest.Type.class,
                org.bukkit.block.data.type.Comparator.Mode.class,
                org.bukkit.block.data.type.StructureBlock.Mode.class,
                org.bukkit.block.data.type.TechnicalPiston.Type.class,
                Bamboo.Leaves.class,
                Bed.Part.class,
                Bell.Attachment.class,
                BigDripleaf.Tilt.class,
                CopperGolemStatue.Pose.class,
                CreakingHeart.State.class,
                Door.Hinge.class,
                RedstoneWire.Connection.class,
                SculkSensor.Phase.class,
                Speleothem.Thickness.class,
                TrialSpawner.State.class,
                Vault.State.class,
                Wall.Height.class,
                FaceAttachable.AttachedFace.class,
                SideChaining.ChainPart.class,
                org.bukkit.block.data.type.TestBlock.Mode.class)) {
            for (Enum<?> c : e.getEnumConstants()) {
                all.add(c.name().toLowerCase(Locale.ROOT));
            }
        }
        all.addAll(java.util.List.of(
                "upper",
                "lower",
                "top",
                "bottom",
                "double",
                "inner_left",
                "inner_right",
                "outer_left",
                "outer_right",
                "straight",
                "sticky",
                "normal"));
        return java.util.List.copyOf(all);
    }

    protected final int min(String key) {
        return values(key).stream().mapToInt(Integer::parseInt).min().orElse(0);
    }

    protected final int max(String key) {
        return values(key).stream().mapToInt(Integer::parseInt).max().orElse(0);
    }

    protected final <E extends Enum<E>> E enumValue(String key, Class<E> type) {
        return Enum.valueOf(type, prop(key).toUpperCase(Locale.ROOT));
    }

    protected final void enumValue(String key, Enum<?> value) {
        set(key, value.name().toLowerCase(Locale.ROOT));
    }

    protected final <E extends Enum<E>> Set<E> enumValues(String key, Class<E> type) {
        Set<E> out = EnumSet.noneOf(type);
        for (String v : values(key)) {
            try {
                out.add(Enum.valueOf(type, v.toUpperCase(Locale.ROOT)));
            } catch (IllegalArgumentException e) {
                // A value the enum does not name.
            }
        }
        return out;
    }

    private static String face(BlockFace face) {
        return face.name().toLowerCase(Locale.ROOT);
    }

    // ----- BlockData

    /** Copies the properties both blocks have to {@code other}. */
    public void copyTo(org.bukkit.block.data.BlockData other) {
        if (!(other instanceof BlockProperties o)) {
            return;
        }
        Map<String, String> theirs = props(o.name());
        for (Map.Entry<String, String> e : props(name()).entrySet()) {
            if (theirs.containsKey(e.getKey())) {
                o.set(e.getKey(), e.getValue());
            }
        }
    }

    public org.bukkit.Material getPlacementMaterial() {
        return Materials.of(state);
    }

    private static final BlockFace[] HORIZONTAL = {BlockFace.NORTH, BlockFace.EAST, BlockFace.SOUTH, BlockFace.WEST};

    /** Turns {@code facing}, {@code rotation} and {@code axis} as Vanilla's {@code BlockState.rotate} does for them. */
    public void rotate(org.bukkit.block.structure.StructureRotation rotation) {
        int steps = switch (rotation) {
            case CLOCKWISE_90 -> 1;
            case CLOCKWISE_180 -> 2;
            case COUNTERCLOCKWISE_90 -> 3;
            default -> 0;
        };
        if (steps == 0) {
            return;
        }
        Map<String, String> p = props(name());
        String facing = p.get("facing");
        for (int i = 0; facing != null && i < 4; i++) {
            if (HORIZONTAL[i].name().equalsIgnoreCase(facing)) {
                set("facing", face(HORIZONTAL[(i + steps) & 3]));
            }
        }
        if (p.containsKey("rotation")) {
            set("rotation", Integer.toString((Integer.parseInt(p.get("rotation")) + steps * 4) & 15));
        }
        if ((steps & 1) == 1 && ("x".equals(p.get("axis")) || "z".equals(p.get("axis")))) {
            set("axis", "x".equals(p.get("axis")) ? "z" : "x");
        }
    }

    /** Mirrors {@code facing} and {@code rotation} as Vanilla's {@code BlockState.mirror} does for them. */
    public void mirror(org.bukkit.block.structure.Mirror mirror) {
        if (mirror == org.bukkit.block.structure.Mirror.NONE) {
            return;
        }
        boolean frontBack = mirror == org.bukkit.block.structure.Mirror.FRONT_BACK;
        Map<String, String> p = props(name());
        String facing = p.get("facing");
        if (facing != null) {
            String to = frontBack
                    ? (facing.equals("east") ? "west" : facing.equals("west") ? "east" : facing)
                    : (facing.equals("north") ? "south" : facing.equals("south") ? "north" : facing);
            if (!to.equals(facing)) {
                set("facing", to);
            }
        }
        if (p.containsKey("rotation")) {
            int r = Integer.parseInt(p.get("rotation"));
            int j = r > 8 ? r - 16 : r;
            set("rotation", Integer.toString(frontBack ? (16 - j) % 16 : (8 - j + 16) % 16));
        }
    }

    // ----- org.bukkit.block.data

    public int getAge() {
        return integer("age");
    }

    public void setAge(int age) {
        integer("age", age);
    }

    public int getMaximumAge() {
        return max("age");
    }

    public int getPower() {
        return integer("power");
    }

    public void setPower(int power) {
        integer("power", power);
    }

    public int getMaximumPower() {
        return max("power");
    }

    public boolean isAttached() {
        return bool("attached");
    }

    public void setAttached(boolean attached) {
        bool("attached", attached);
    }

    /** {@code half}: top/bottom (stairs, trapdoors) or upper/lower (doors, tall plants). */
    protected Bisected.Half getHalf() {
        String v = prop("half");
        return v.equals("top") || v.equals("upper") ? Bisected.Half.TOP : Bisected.Half.BOTTOM;
    }

    protected void setHalf(Bisected.Half half) {
        if (half == null) {
            throw new IllegalArgumentException("half cannot be null");
        }
        boolean tall = values("half").contains("upper");
        set("half", half == Bisected.Half.TOP ? (tall ? "upper" : "top") : (tall ? "lower" : "bottom"));
    }

    public int getDusted() {
        return integer("dusted");
    }

    public void setDusted(int dusted) {
        integer("dusted", dusted);
    }

    public int getMaximumDusted() {
        return max("dusted");
    }

    protected BlockFace getFacing() {
        return enumValue("facing", BlockFace.class);
    }

    protected void setFacing(BlockFace facing) {
        if (facing == null) {
            throw new IllegalArgumentException("facing cannot be null");
        }
        if (!values("facing").contains(face(facing))) {
            throw new IllegalArgumentException(
                    "Invalid face, only " + values("facing") + " are allowed for this block");
        }
        enumValue("facing", facing);
    }

    /** {@code Directional}: the facings this block allows. */
    public Set<BlockFace> getFaces() {
        return enumValues("facing", BlockFace.class);
    }

    protected FaceAttachable.AttachedFace getAttachedFace() {
        return enumValue("face", FaceAttachable.AttachedFace.class);
    }

    protected void setAttachedFace(FaceAttachable.AttachedFace face) {
        enumValue("face", face);
    }

    public boolean isHanging() {
        return bool("hanging");
    }

    public void setHanging(boolean hanging) {
        bool("hanging", hanging);
    }

    public int getHatch() {
        return integer("hatch");
    }

    public void setHatch(int hatch) {
        integer("hatch", hatch);
    }

    public int getMaximumHatch() {
        return max("hatch");
    }

    public int getLevel() {
        return integer("level");
    }

    public void setLevel(int level) {
        integer("level", level);
    }

    public int getMaximumLevel() {
        return max("level");
    }

    public int getMinimumLevel() {
        return min("level");
    }

    public boolean isLit() {
        return bool("lit");
    }

    public void setLit(boolean lit) {
        bool("lit", lit);
    }

    public boolean hasFace(BlockFace face) {
        return has(face(face)) && prop(face(face)).equals("true");
    }

    public void setFace(BlockFace face, boolean has) {
        if (!has(face(face))) {
            throw new IllegalArgumentException("Invalid face " + face);
        }
        bool(face(face), has);
    }

    /** {@code MultipleFacing}: the faces this block may have. */
    public Set<BlockFace> getAllowedFaces() {
        Set<BlockFace> out = EnumSet.noneOf(BlockFace.class);
        for (BlockFace f : new BlockFace[] {
            BlockFace.NORTH, BlockFace.EAST, BlockFace.SOUTH, BlockFace.WEST, BlockFace.UP, BlockFace.DOWN
        }) {
            if (has(face(f))) {
                out.add(f);
            }
        }
        return out;
    }

    public boolean isOpen() {
        return bool("open");
    }

    public void setOpen(boolean open) {
        bool("open", open);
    }

    protected Axis getAxis() {
        return enumValue("axis", Axis.class);
    }

    protected void setAxis(Axis axis) {
        if (!values("axis").contains(axis.name().toLowerCase(Locale.ROOT))) {
            throw new IllegalArgumentException("Invalid axis, only " + values("axis") + " are allowed for this block");
        }
        enumValue("axis", axis);
    }

    public Set<Axis> getAxes() {
        return enumValues("axis", Axis.class);
    }

    public boolean isPowered() {
        return bool("powered");
    }

    public void setPowered(boolean powered) {
        bool("powered", powered);
    }

    /** The 16 directions of {@code rotation}, 0 = south, clockwise. */
    private static final BlockFace[] ROTATIONS = {
        BlockFace.SOUTH,
        BlockFace.SOUTH_SOUTH_WEST,
        BlockFace.SOUTH_WEST,
        BlockFace.WEST_SOUTH_WEST,
        BlockFace.WEST,
        BlockFace.WEST_NORTH_WEST,
        BlockFace.NORTH_WEST,
        BlockFace.NORTH_NORTH_WEST,
        BlockFace.NORTH,
        BlockFace.NORTH_NORTH_EAST,
        BlockFace.NORTH_EAST,
        BlockFace.EAST_NORTH_EAST,
        BlockFace.EAST,
        BlockFace.EAST_SOUTH_EAST,
        BlockFace.SOUTH_EAST,
        BlockFace.SOUTH_SOUTH_EAST
    };

    protected BlockFace getRotation() {
        return ROTATIONS[integer("rotation") & 15];
    }

    protected void setRotation(BlockFace rotation) {
        for (int i = 0; i < ROTATIONS.length; i++) {
            if (ROTATIONS[i] == rotation) {
                integer("rotation", i);
                return;
            }
        }
        throw new IllegalArgumentException("Illegal rotation " + rotation);
    }

    /** {@code Segmentable}: pink petals and wildflowers count {@code flower_amount}, leaf litter {@code segment_amount}. */
    private String segmentKey() {
        return has("flower_amount") ? "flower_amount" : "segment_amount";
    }

    public int getSegmentAmount() {
        return integer(segmentKey());
    }

    public void setSegmentAmount(int amount) {
        integer(segmentKey(), amount);
    }

    public int getMaximumSegmentAmount() {
        return max(segmentKey());
    }

    public int getMinimumSegmentAmount() {
        return min(segmentKey());
    }

    protected SideChaining.ChainPart getSideChain() {
        return enumValue("side_chain", SideChaining.ChainPart.class);
    }

    protected void setSideChain(SideChaining.ChainPart part) {
        enumValue("side_chain", part);
    }

    public boolean isSnowy() {
        return bool("snowy");
    }

    public void setSnowy(boolean snowy) {
        bool("snowy", snowy);
    }

    public boolean isWaterlogged() {
        return bool("waterlogged");
    }

    public void setWaterlogged(boolean waterlogged) {
        bool("waterlogged", waterlogged);
    }

    // ----- org.bukkit.block.data.type

    protected Bamboo.Leaves getLeaves() {
        return enumValue("leaves", Bamboo.Leaves.class);
    }

    protected void setLeaves(Bamboo.Leaves leaves) {
        enumValue("leaves", leaves);
    }

    protected Bed.Part getPart() {
        return enumValue("part", Bed.Part.class);
    }

    protected void setPart(Bed.Part part) {
        enumValue("part", part);
    }

    public boolean isOccupied() {
        return bool("occupied");
    }

    public void setOccupied(boolean occupied) {
        bool("occupied", occupied);
    }

    public int getHoneyLevel() {
        return integer("honey_level");
    }

    public void setHoneyLevel(int level) {
        integer("honey_level", level);
    }

    public int getMaximumHoneyLevel() {
        return max("honey_level");
    }

    protected Bell.Attachment getAttachment() {
        return enumValue("attachment", Bell.Attachment.class);
    }

    protected void setAttachment(Bell.Attachment attachment) {
        enumValue("attachment", attachment);
    }

    protected BigDripleaf.Tilt getTilt() {
        return enumValue("tilt", BigDripleaf.Tilt.class);
    }

    protected void setTilt(BigDripleaf.Tilt tilt) {
        enumValue("tilt", tilt);
    }

    public boolean hasBottle(int bottle) {
        return bool("has_bottle_" + bottle);
    }

    public void setBottle(int bottle, boolean has) {
        bool("has_bottle_" + bottle, has);
    }

    public Set<Integer> getBottles() {
        Set<Integer> out = new LinkedHashSet<>();
        for (int i = 0; has("has_bottle_" + i); i++) {
            if (hasBottle(i)) {
                out.add(i);
            }
        }
        return out;
    }

    public int getMaximumBottles() {
        int n = 0;
        while (has("has_bottle_" + n)) {
            n++;
        }
        return n;
    }

    public boolean isDrag() {
        return bool("drag");
    }

    public void setDrag(boolean drag) {
        bool("drag", drag);
    }

    public int getBites() {
        return integer("bites");
    }

    public void setBites(int bites) {
        integer("bites", bites);
    }

    public int getMaximumBites() {
        return max("bites");
    }

    public boolean isSignalFire() {
        return bool("signal_fire");
    }

    public void setSignalFire(boolean signalFire) {
        bool("signal_fire", signalFire);
    }

    public int getCandles() {
        return integer("candles");
    }

    public void setCandles(int candles) {
        integer("candles", candles);
    }

    public int getMaximumCandles() {
        return max("candles");
    }

    public int getMinimumCandles() {
        return min("candles");
    }

    public boolean hasBerries() {
        return bool("berries");
    }

    public void setBerries(boolean berries) {
        bool("berries", berries);
    }

    public boolean isSlotOccupied(int slot) {
        return bool("slot_" + slot + "_occupied");
    }

    public void setSlotOccupied(int slot, boolean occupied) {
        bool("slot_" + slot + "_occupied", occupied);
    }

    public Set<Integer> getOccupiedSlots() {
        Set<Integer> out = new LinkedHashSet<>();
        for (int i = 0; has("slot_" + i + "_occupied"); i++) {
            if (isSlotOccupied(i)) {
                out.add(i);
            }
        }
        return out;
    }

    public int getMaximumOccupiedSlots() {
        int n = 0;
        while (has("slot_" + n + "_occupied")) {
            n++;
        }
        return n;
    }

    public boolean isConditional() {
        return bool("conditional");
    }

    public void setConditional(boolean conditional) {
        bool("conditional", conditional);
    }

    protected CopperGolemStatue.Pose getCopperGolemPose() {
        return enumValue("copper_golem_pose", CopperGolemStatue.Pose.class);
    }

    protected void setCopperGolemPose(CopperGolemStatue.Pose pose) {
        enumValue("copper_golem_pose", pose);
    }

    protected Orientation getOrientation() {
        return enumValue("orientation", Orientation.class);
    }

    protected void setOrientation(Orientation orientation) {
        enumValue("orientation", orientation);
    }

    public boolean isCrafting() {
        return bool("crafting");
    }

    public void setCrafting(boolean crafting) {
        bool("crafting", crafting);
    }

    public boolean isTriggered() {
        return bool("triggered");
    }

    public void setTriggered(boolean triggered) {
        bool("triggered", triggered);
    }

    protected CreakingHeart.State getCreakingHeartState() {
        return enumValue("creaking_heart_state", CreakingHeart.State.class);
    }

    protected void setCreakingHeartState(CreakingHeart.State state) {
        enumValue("creaking_heart_state", state);
    }

    public boolean isNatural() {
        return bool("natural");
    }

    public void setNatural(boolean natural) {
        bool("natural", natural);
    }

    public boolean isInverted() {
        return bool("inverted");
    }

    public void setInverted(boolean inverted) {
        bool("inverted", inverted);
    }

    public boolean isCracked() {
        return bool("cracked");
    }

    public void setCracked(boolean cracked) {
        bool("cracked", cracked);
    }

    protected Door.Hinge getHinge() {
        return enumValue("hinge", Door.Hinge.class);
    }

    protected void setHinge(Door.Hinge hinge) {
        enumValue("hinge", hinge);
    }

    public int getHydration() {
        return integer("hydration");
    }

    public void setHydration(int hydration) {
        integer("hydration", hydration);
    }

    public int getMaximumHydration() {
        return max("hydration");
    }

    public boolean hasEye() {
        return bool("eye");
    }

    public void setEye(boolean eye) {
        bool("eye", eye);
    }

    public int getMoisture() {
        return integer("moisture");
    }

    public void setMoisture(int moisture) {
        integer("moisture", moisture);
    }

    public int getMaximumMoisture() {
        return max("moisture");
    }

    public int getFlowerAmount() {
        return integer("flower_amount");
    }

    public void setFlowerAmount(int amount) {
        integer("flower_amount", amount);
    }

    public int getMaximumFlowerAmount() {
        return max("flower_amount");
    }

    public int getMinimumFlowerAmount() {
        return min("flower_amount");
    }

    public boolean isInWall() {
        return bool("in_wall");
    }

    public void setInWall(boolean inWall) {
        bool("in_wall", inWall);
    }

    public boolean isTip() {
        return bool("tip");
    }

    public void setTip(boolean tip) {
        bool("tip", tip);
    }

    public boolean isEnabled() {
        return bool("enabled");
    }

    public void setEnabled(boolean enabled) {
        bool("enabled", enabled);
    }

    public boolean hasRecord() {
        return bool("has_record");
    }

    public void setHasRecord(boolean has) {
        bool("has_record", has);
    }

    public boolean isPlaylistMode() {
        return bool("playlist_mode");
    }

    public void setPlaylistMode(boolean playlist) {
        bool("playlist_mode", playlist);
    }

    public int getDistance() {
        return integer("distance");
    }

    public void setDistance(int distance) {
        integer("distance", distance);
    }

    public int getMaximumDistance() {
        return max("distance");
    }

    public int getMinimumDistance() {
        return min("distance");
    }

    public boolean isPersistent() {
        return bool("persistent");
    }

    public void setPersistent(boolean persistent) {
        bool("persistent", persistent);
    }

    public boolean hasBook() {
        return bool("has_book");
    }

    public void setHasBook(boolean has) {
        bool("has_book", has);
    }

    public boolean isBottom() {
        return bool("bottom");
    }

    public void setBottom(boolean bottom) {
        bool("bottom", bottom);
    }

    /** {@code Wall} and {@code MossyCarpet}: the height of a side ({@code north=low}). */
    public Wall.Height getHeight(BlockFace face) {
        return Wall.Height.valueOf(prop(face(face)).toUpperCase(Locale.ROOT));
    }

    public void setHeight(BlockFace face, Wall.Height height) {
        set(face(face), height.name().toLowerCase(Locale.ROOT));
    }

    public boolean isUp() {
        return bool("up");
    }

    public void setUp(boolean up) {
        bool("up", up);
    }

    public org.bukkit.Note getNote() {
        return new org.bukkit.Note(integer("note"));
    }

    public void setNote(org.bukkit.Note note) {
        integer("note", note.getId());
    }

    /**
     * The note block's {@code instrument}: the Bukkit instrument whose sound is the property's
     * ({@code block.note_block.<value>} or {@code block.note_block.imitate.<value>}); the one
     * without a sound for a value with none ({@code custom_head}).
     */
    protected org.bukkit.Instrument getInstrument() {
        String value = prop("instrument");
        org.bukkit.Instrument soundless = null;
        for (org.bukkit.Instrument i : org.bukkit.Instrument.values()) {
            String v = instrumentValue(i);
            if (v == null) {
                soundless = i;
            } else if (v.equals(value)) {
                return i;
            }
        }
        if (soundless != null && values("instrument").contains(value)) {
            return soundless;
        }
        throw new IllegalStateException("Unknown note block instrument " + value);
    }

    protected void setInstrument(org.bukkit.Instrument instrument) {
        String v = instrumentValue(instrument);
        if (v == null) {
            java.util.Set<String> known = new java.util.HashSet<>();
            for (org.bukkit.Instrument i : org.bukkit.Instrument.values()) {
                known.add(instrumentValue(i));
            }
            v = values("instrument").stream()
                    .filter(x -> !known.contains(x))
                    .findFirst()
                    .orElseThrow(() -> new IllegalArgumentException("No instrument value for " + instrument));
        }
        set("instrument", v);
    }

    /** The {@code instrument} value of an instrument, from its sound's key; null without a sound. */
    private static String instrumentValue(org.bukkit.Instrument instrument) {
        org.bukkit.Sound sound = instrument.getSound();
        if (sound == null) {
            return null;
        }
        String path = org.bukkit.Registry.SOUNDS.getKeyOrThrow(sound).getKey();
        return path.substring(path.lastIndexOf('.') + 1);
    }

    protected org.bukkit.block.data.type.PotentSulfur.State getPotentSulfurState() {
        return enumValue("potent_sulfur_state", org.bukkit.block.data.type.PotentSulfur.State.class);
    }

    protected void setPotentSulfurState(org.bukkit.block.data.type.PotentSulfur.State state) {
        enumValue("potent_sulfur_state", state);
    }

    public boolean isExtended() {
        return bool("extended");
    }

    public void setExtended(boolean extended) {
        bool("extended", extended);
    }

    public boolean isShort() {
        return bool("short");
    }

    public void setShort(boolean value) {
        bool("short", value);
    }

    /** {@code RedstoneWire}: the connection of a side. */
    public RedstoneWire.Connection getFace(BlockFace face) {
        return RedstoneWire.Connection.valueOf(prop(face(face)).toUpperCase(Locale.ROOT));
    }

    public void setFace(BlockFace face, RedstoneWire.Connection connection) {
        set(face(face), connection.name().toLowerCase(Locale.ROOT));
    }

    public int getDelay() {
        return integer("delay");
    }

    public void setDelay(int delay) {
        integer("delay", delay);
    }

    public int getMaximumDelay() {
        return max("delay");
    }

    public int getMinimumDelay() {
        return min("delay");
    }

    public boolean isLocked() {
        return bool("locked");
    }

    public void setLocked(boolean locked) {
        bool("locked", locked);
    }

    public int getCharges() {
        return integer("charges");
    }

    public void setCharges(int charges) {
        integer("charges", charges);
    }

    public int getMaximumCharges() {
        return max("charges");
    }

    public int getStage() {
        return integer("stage");
    }

    public void setStage(int stage) {
        integer("stage", stage);
    }

    public int getMaximumStage() {
        return max("stage");
    }

    public boolean isBloom() {
        return bool("bloom");
    }

    public void setBloom(boolean bloom) {
        bool("bloom", bloom);
    }

    protected SculkSensor.Phase getSculkSensorPhase() {
        return enumValue("sculk_sensor_phase", SculkSensor.Phase.class);
    }

    protected void setSculkSensorPhase(SculkSensor.Phase phase) {
        enumValue("sculk_sensor_phase", phase);
    }

    public boolean isCanSummon() {
        return bool("can_summon");
    }

    public void setCanSummon(boolean canSummon) {
        bool("can_summon", canSummon);
    }

    public boolean isShrieking() {
        return bool("shrieking");
    }

    public void setShrieking(boolean shrieking) {
        bool("shrieking", shrieking);
    }

    public int getPickles() {
        return integer("pickles");
    }

    public void setPickles(int pickles) {
        integer("pickles", pickles);
    }

    public int getMaximumPickles() {
        return max("pickles");
    }

    public int getMinimumPickles() {
        return min("pickles");
    }

    public int getLayers() {
        return integer("layers");
    }

    public void setLayers(int layers) {
        integer("layers", layers);
    }

    public int getMaximumLayers() {
        return max("layers");
    }

    public int getMinimumLayers() {
        return min("layers");
    }

    protected Speleothem.Thickness getThickness() {
        return enumValue("thickness", Speleothem.Thickness.class);
    }

    protected void setThickness(Speleothem.Thickness thickness) {
        enumValue("thickness", thickness);
    }

    protected BlockFace getVerticalDirection() {
        return enumValue("vertical_direction", BlockFace.class);
    }

    protected void setVerticalDirection(BlockFace direction) {
        enumValue("vertical_direction", direction);
    }

    public Set<BlockFace> getVerticalDirections() {
        return enumValues("vertical_direction", BlockFace.class);
    }

    public boolean isUnstable() {
        return bool("unstable");
    }

    public void setUnstable(boolean unstable) {
        bool("unstable", unstable);
    }

    protected TrialSpawner.State getTrialSpawnerState() {
        return enumValue("trial_spawner_state", TrialSpawner.State.class);
    }

    protected void setTrialSpawnerState(TrialSpawner.State state) {
        enumValue("trial_spawner_state", state);
    }

    public boolean isOminous() {
        return bool("ominous");
    }

    public void setOminous(boolean ominous) {
        bool("ominous", ominous);
    }

    public boolean isDisarmed() {
        return bool("disarmed");
    }

    public void setDisarmed(boolean disarmed) {
        bool("disarmed", disarmed);
    }

    public int getEggs() {
        return integer("eggs");
    }

    public void setEggs(int eggs) {
        integer("eggs", eggs);
    }

    public int getMaximumEggs() {
        return max("eggs");
    }

    public int getMinimumEggs() {
        return min("eggs");
    }

    protected Vault.State getVaultState() {
        return enumValue("vault_state", Vault.State.class);
    }

    protected void setVaultState(Vault.State state) {
        enumValue("vault_state", state);
    }
}

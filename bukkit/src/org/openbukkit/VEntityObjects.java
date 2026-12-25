// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static org.openbukkit.VEntityKinds.b;
import static org.openbukkit.VEntityKinds.bool;
import static org.openbukkit.VEntityKinds.floatOf;
import static org.openbukkit.VEntityKinds.integer;
import static org.openbukkit.VEntityKinds.merge;
import static org.openbukkit.VEntityKinds.nbt;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.Color;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.OfflinePlayer;
import org.bukkit.Rotation;
import org.bukkit.block.data.BlockData;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.BlockDisplay;
import org.bukkit.entity.Display;
import org.bukkit.entity.EnderCrystal;
import org.bukkit.entity.EnderSignal;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EvokerFangs;
import org.bukkit.entity.ExperienceOrb;
import org.bukkit.entity.FallingBlock;
import org.bukkit.entity.Interaction;
import org.bukkit.entity.Item;
import org.bukkit.entity.ItemDisplay;
import org.bukkit.entity.ItemFrame;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Mannequin;
import org.bukkit.entity.Minecart;
import org.bukkit.entity.OminousItemSpawner;
import org.bukkit.entity.Painting;
import org.bukkit.entity.TNTPrimed;
import org.bukkit.entity.TextDisplay;
import org.bukkit.entity.minecart.CommandMinecart;
import org.bukkit.entity.minecart.ExplosiveMinecart;
import org.bukkit.entity.minecart.HopperMinecart;
import org.bukkit.entity.minecart.PoweredMinecart;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.MainHand;
import org.bukkit.util.EulerAngle;
import org.bukkit.util.Transformation;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/**
 * The entity kinds that are objects rather than mobs: armor stands, display and interaction
 * entities, dropped items, item frames, falling blocks, primed TNT, experience orbs, end
 * crystals, minecarts, paintings, evoker fangs, ominous item spawners, eyes of ender, mannequins.
 */
final class VEntityObjects {
    private VEntityObjects() {}

    static void register() {
        VEntityKinds.register(ArmorStand.class, KArmorStand.class);
        VEntityKinds.register(Display.class, KDisplay.class);
        VEntityKinds.register(TextDisplay.class, KTextDisplay.class);
        VEntityKinds.register(ItemDisplay.class, KItemDisplay.class);
        VEntityKinds.register(BlockDisplay.class, KBlockDisplay.class);
        VEntityKinds.register(Interaction.class, KInteraction.class);
        VEntityKinds.register(Item.class, KItem.class);
        VEntityKinds.register(ItemFrame.class, KItemFrame.class);
        VEntityKinds.register(FallingBlock.class, KFallingBlock.class);
        VEntityKinds.register(TNTPrimed.class, KTNTPrimed.class);
        VEntityKinds.register(ExperienceOrb.class, KExperienceOrb.class);
        VEntityKinds.register(EnderCrystal.class, KEnderCrystal.class);
        VEntityKinds.register(Minecart.class, VEntityMinecarts.KMinecart.class);
        VEntityKinds.register(CommandMinecart.class, VEntityMinecarts.KCommandMinecart.class);
        VEntityKinds.register(PoweredMinecart.class, VEntityMinecarts.KPoweredMinecart.class);
        VEntityKinds.register(
                org.bukkit.entity.minecart.StorageMinecart.class, VEntityMinecarts.KStorageMinecart.class);
        VEntityKinds.register(org.bukkit.entity.ChestBoat.class, VEntityMinecarts.KChestBoat.class);
        VEntityKinds.register(
                org.bukkit.entity.minecart.SpawnerMinecart.class, VEntityMinecarts.KSpawnerMinecart.class);
        VEntityKinds.register(HopperMinecart.class, VEntityMinecarts.KHopperMinecart.class);
        VEntityKinds.register(ExplosiveMinecart.class, VEntityMinecarts.KExplosiveMinecart.class);
        VEntityKinds.register(org.bukkit.entity.Cushion.class, KCushion.class);
        VEntityKinds.register(Painting.class, KPainting.class);
        VEntityKinds.register(EvokerFangs.class, KEvokerFangs.class);
        VEntityKinds.register(OminousItemSpawner.class, KOminousItemSpawner.class);
        VEntityKinds.register(EnderSignal.class, KEnderSignal.class);
        VEntityKinds.register(Mannequin.class, KMannequin.class);
        VEntityKinds.register(org.bukkit.entity.CopperGolem.class, KCopperGolem.class);
    }

    // ----- Armor stands

    /** Vanilla's default pose of each part (degrees), used for parts its data leaves out. */
    private static final Map<String, float[]> DEFAULT_POSE = Map.of(
            "Head", new float[] {0, 0, 0},
            "Body", new float[] {0, 0, 0},
            "LeftArm", new float[] {-10, 0, -10},
            "RightArm", new float[] {-15, 0, 10},
            "LeftLeg", new float[] {-1, 0, -1},
            "RightLeg", new float[] {1, 0, 1});

    static float[] pose(Entity e, String part) {
        if (nbt(e).get("Pose") instanceof Map<?, ?> pose && pose.get(part) instanceof List<?> l && l.size() == 3) {
            return new float[] {num(l.get(0)), num(l.get(1)), num(l.get(2))};
        }
        return DEFAULT_POSE.get(part).clone();
    }

    static void setPose(Entity e, String part, double x, double y, double z) {
        Map<String, Object> pose = new LinkedHashMap<>();
        pose.put(part, List.of((float) x, (float) y, (float) z));
        merge(e, "Pose", pose);
    }

    static EulerAngle angle(Entity e, String part) {
        float[] p = pose(e, part);
        return new EulerAngle(Math.toRadians(p[0]), Math.toRadians(p[1]), Math.toRadians(p[2]));
    }

    static void setAngle(Entity e, String part, EulerAngle a) {
        VEntityKinds.notNull(a, "Pose");
        setPose(e, part, Math.toDegrees(a.getX()), Math.toDegrees(a.getY()), Math.toDegrees(a.getZ()));
    }

    static io.papermc.paper.math.Rotations rotations(Entity e, String part) {
        float[] p = pose(e, part);
        return io.papermc.paper.math.Rotations.ofDegrees(p[0], p[1], p[2]);
    }

    static void setRotations(Entity e, String part, io.papermc.paper.math.Rotations r) {
        VEntityKinds.notNull(r, "Rotations");
        setPose(e, part, r.x(), r.y(), r.z());
    }

    private static float num(Object o) {
        return o instanceof Number n ? n.floatValue() : 0;
    }

    /** The bit of a slot in Vanilla's disabled slot mask (its filter flag), -1 for none. */
    static int slotBit(EquipmentSlot slot) {
        return switch (slot) {
            case HAND -> 0;
            case FEET -> 1;
            case LEGS -> 2;
            case CHEST -> 3;
            case HEAD -> 4;
            case OFF_HAND -> 5;
            case BODY -> 6;
            case SADDLE -> 7;
        };
    }

    /** The offset of a lock type in the mask: changing with an item in hand, taking out, putting in. */
    static int lockOffset(ArmorStand.LockType type) {
        return switch (type) {
            case ADDING_OR_CHANGING -> 0;
            case REMOVING_OR_CHANGING -> 8;
            case ADDING -> 16;
        };
    }

    static int disabled(Entity e) {
        return integer(e, "DisabledSlots", 0);
    }

    /** A slot disabled by {@code setDisabledSlots}: all three of its locks. */
    static int fullLock(EquipmentSlot slot) {
        int bit = slotBit(slot);
        return 1 << bit | 1 << (bit + 8) | 1 << (bit + 16);
    }

    public interface KArmorStand extends ArmorStand {
        @Override
        default ItemStack getItemInHand() {
            return getEquipment().getItemInMainHand();
        }

        @Override
        default void setItemInHand(ItemStack item) {
            getEquipment().setItemInMainHand(item);
        }

        @Override
        default ItemStack getBoots() {
            return getEquipment().getBoots();
        }

        @Override
        default void setBoots(ItemStack item) {
            getEquipment().setBoots(item);
        }

        @Override
        default ItemStack getLeggings() {
            return getEquipment().getLeggings();
        }

        @Override
        default void setLeggings(ItemStack item) {
            getEquipment().setLeggings(item);
        }

        @Override
        default ItemStack getChestplate() {
            return getEquipment().getChestplate();
        }

        @Override
        default void setChestplate(ItemStack item) {
            getEquipment().setChestplate(item);
        }

        @Override
        default ItemStack getHelmet() {
            return getEquipment().getHelmet();
        }

        @Override
        default void setHelmet(ItemStack item) {
            getEquipment().setHelmet(item);
        }

        @Override
        default ItemStack getItem(EquipmentSlot slot) {
            return getEquipment().getItem(VEntityKinds.notNull(slot, "Slot"));
        }

        @Override
        default void setItem(EquipmentSlot slot, ItemStack item) {
            getEquipment().setItem(VEntityKinds.notNull(slot, "Slot"), item);
        }

        @Override
        default EulerAngle getBodyPose() {
            return angle(this, "Body");
        }

        @Override
        default void setBodyPose(EulerAngle pose) {
            setAngle(this, "Body", pose);
        }

        @Override
        default EulerAngle getLeftArmPose() {
            return angle(this, "LeftArm");
        }

        @Override
        default void setLeftArmPose(EulerAngle pose) {
            setAngle(this, "LeftArm", pose);
        }

        @Override
        default EulerAngle getRightArmPose() {
            return angle(this, "RightArm");
        }

        @Override
        default void setRightArmPose(EulerAngle pose) {
            setAngle(this, "RightArm", pose);
        }

        @Override
        default EulerAngle getLeftLegPose() {
            return angle(this, "LeftLeg");
        }

        @Override
        default void setLeftLegPose(EulerAngle pose) {
            setAngle(this, "LeftLeg", pose);
        }

        @Override
        default EulerAngle getRightLegPose() {
            return angle(this, "RightLeg");
        }

        @Override
        default void setRightLegPose(EulerAngle pose) {
            setAngle(this, "RightLeg", pose);
        }

        @Override
        default EulerAngle getHeadPose() {
            return angle(this, "Head");
        }

        @Override
        default void setHeadPose(EulerAngle pose) {
            setAngle(this, "Head", pose);
        }

        @Override
        default io.papermc.paper.math.Rotations getBodyRotations() {
            return rotations(this, "Body");
        }

        @Override
        default void setBodyRotations(io.papermc.paper.math.Rotations r) {
            setRotations(this, "Body", r);
        }

        @Override
        default io.papermc.paper.math.Rotations getLeftArmRotations() {
            return rotations(this, "LeftArm");
        }

        @Override
        default void setLeftArmRotations(io.papermc.paper.math.Rotations r) {
            setRotations(this, "LeftArm", r);
        }

        @Override
        default io.papermc.paper.math.Rotations getRightArmRotations() {
            return rotations(this, "RightArm");
        }

        @Override
        default void setRightArmRotations(io.papermc.paper.math.Rotations r) {
            setRotations(this, "RightArm", r);
        }

        @Override
        default io.papermc.paper.math.Rotations getLeftLegRotations() {
            return rotations(this, "LeftLeg");
        }

        @Override
        default void setLeftLegRotations(io.papermc.paper.math.Rotations r) {
            setRotations(this, "LeftLeg", r);
        }

        @Override
        default io.papermc.paper.math.Rotations getRightLegRotations() {
            return rotations(this, "RightLeg");
        }

        @Override
        default void setRightLegRotations(io.papermc.paper.math.Rotations r) {
            setRotations(this, "RightLeg", r);
        }

        @Override
        default io.papermc.paper.math.Rotations getHeadRotations() {
            return rotations(this, "Head");
        }

        @Override
        default void setHeadRotations(io.papermc.paper.math.Rotations r) {
            setRotations(this, "Head", r);
        }

        @Override
        default boolean hasBasePlate() {
            return !bool(this, "NoBasePlate");
        }

        @Override
        default void setBasePlate(boolean plate) {
            merge(this, "NoBasePlate", b(!plate));
        }

        @Override
        default boolean isVisible() {
            // as Paper: the persistent invisibility of Entity.setInvisible counts too
            return !bool(this, "Invisible")
                    && !(this instanceof VEntity v && v.kept(VEntity.KEPT_PERSISTENT_INVISIBLE, 0) != 0);
        }

        @Override
        default void setVisible(boolean visible) {
            if (visible && this instanceof VEntity v && v.kept(VEntity.KEPT_PERSISTENT_INVISIBLE, 0) != 0) {
                // as Paper: an entity made invisible through Entity.setInvisible stays so
                return;
            }
            merge(this, "Invisible", b(!visible));
        }

        @Override
        default boolean hasArms() {
            return bool(this, "ShowArms");
        }

        @Override
        default void setArms(boolean arms) {
            merge(this, "ShowArms", b(arms));
        }

        @Override
        default boolean isSmall() {
            return bool(this, "Small");
        }

        @Override
        default void setSmall(boolean small) {
            merge(this, "Small", b(small));
        }

        @Override
        default boolean isMarker() {
            return bool(this, "Marker");
        }

        @Override
        default void setMarker(boolean marker) {
            merge(this, "Marker", b(marker));
        }

        @Override
        default void addEquipmentLock(EquipmentSlot slot, ArmorStand.LockType type) {
            merge(this, "DisabledSlots", disabled(this) | 1 << (slotBit(slot) + lockOffset(type)));
        }

        @Override
        default void removeEquipmentLock(EquipmentSlot slot, ArmorStand.LockType type) {
            merge(this, "DisabledSlots", disabled(this) & ~(1 << (slotBit(slot) + lockOffset(type))));
        }

        @Override
        default boolean hasEquipmentLock(EquipmentSlot slot, ArmorStand.LockType type) {
            return (disabled(this) & 1 << (slotBit(slot) + lockOffset(type))) != 0;
        }

        @Override
        default Set<EquipmentSlot> getDisabledSlots() {
            int mask = disabled(this);
            Set<EquipmentSlot> out = EnumSet.noneOf(EquipmentSlot.class);
            for (EquipmentSlot slot : EquipmentSlot.values()) {
                if (isSlotDisabled(slot)) {
                    out.add(slot);
                }
            }
            return out;
        }

        @Override
        default void setDisabledSlots(EquipmentSlot... slots) {
            int mask = 0;
            for (EquipmentSlot slot : slots) {
                mask |= fullLock(slot);
            }
            merge(this, "DisabledSlots", mask);
        }

        @Override
        default void addDisabledSlots(EquipmentSlot... slots) {
            int mask = disabled(this);
            for (EquipmentSlot slot : slots) {
                mask |= fullLock(slot);
            }
            merge(this, "DisabledSlots", mask);
        }

        @Override
        default void removeDisabledSlots(EquipmentSlot... slots) {
            int mask = disabled(this);
            for (EquipmentSlot slot : slots) {
                mask &= ~fullLock(slot);
            }
            merge(this, "DisabledSlots", mask);
        }

        /** Locked, or a hand of a stand without arms (Vanilla's {@code ArmorStand.isDisabled}). */
        @Override
        default boolean isSlotDisabled(EquipmentSlot slot) {
            if ((slot == EquipmentSlot.HAND || slot == EquipmentSlot.OFF_HAND) && !hasArms()) {
                return true;
            }
            return (disabled(this) & fullLock(slot)) == fullLock(slot);
        }
    }

    // ----- Display entities

    static Transformation transformation(Object v) {
        if (v instanceof Map<?, ?> m) {
            return new Transformation(
                    vec(m.get("translation"), 0),
                    quat(m.get("left_rotation")),
                    vec(m.get("scale"), 1),
                    quat(m.get("right_rotation")));
        }
        if (v instanceof List<?> l && l.size() == 16) {
            // A matrix in row-major order.
            float[] a = new float[16];
            for (int i = 0; i < 16; i++) {
                a[i] = num(l.get(i));
            }
            Matrix4f m = new Matrix4f().set(a).transpose();
            return new Transformation(
                    m.getTranslation(new Vector3f()),
                    m.getNormalizedRotation(new Quaternionf()),
                    m.getScale(new Vector3f()),
                    new Quaternionf());
        }
        return new Transformation(new Vector3f(), new Quaternionf(), new Vector3f(1, 1, 1), new Quaternionf());
    }

    private static Vector3f vec(Object v, float fallback) {
        if (v instanceof List<?> l && l.size() == 3) {
            return new Vector3f(num(l.get(0)), num(l.get(1)), num(l.get(2)));
        }
        return new Vector3f(fallback);
    }

    private static Quaternionf quat(Object v) {
        if (v instanceof List<?> l && l.size() == 4) {
            return new Quaternionf(num(l.get(0)), num(l.get(1)), num(l.get(2)), num(l.get(3)));
        }
        return new Quaternionf();
    }

    static Map<String, Object> transformationNbt(Transformation t) {
        Vector3f tr = t.getTranslation();
        Quaternionf l = t.getLeftRotation();
        Vector3f s = t.getScale();
        Quaternionf r = t.getRightRotation();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("translation", List.of(tr.x, tr.y, tr.z));
        out.put("left_rotation", List.of(l.x, l.y, l.z, l.w));
        out.put("scale", List.of(s.x, s.y, s.z));
        out.put("right_rotation", List.of(r.x, r.y, r.z, r.w));
        return out;
    }

    public interface KDisplay extends Display {
        @Override
        default Transformation getTransformation() {
            return transformation(nbt(this).get("transformation"));
        }

        @Override
        default void setTransformation(Transformation t) {
            merge(this, "transformation", transformationNbt(VEntityKinds.notNull(t, "Transformation")));
        }

        @Override
        default void setTransformationMatrix(Matrix4f matrix) {
            float[] rowMajor = new Matrix4f(VEntityKinds.notNull(matrix, "Matrix"))
                    .transpose()
                    .get(new float[16]);
            List<Float> values = new ArrayList<>(16);
            for (float f : rowMajor) {
                values.add(f);
            }
            merge(this, "transformation", values);
        }

        @Override
        default int getInterpolationDuration() {
            return integer(this, "interpolation_duration", 0);
        }

        @Override
        default void setInterpolationDuration(int ticks) {
            merge(this, "interpolation_duration", ticks);
        }

        @Override
        default int getTeleportDuration() {
            return integer(this, "teleport_duration", 0);
        }

        @Override
        default void setTeleportDuration(int ticks) {
            if (ticks < 0 || ticks > 59) {
                throw new IllegalArgumentException("Teleport duration must be between 0 and 59");
            }
            merge(this, "teleport_duration", ticks);
        }

        @Override
        default float getViewRange() {
            return floatOf(this, "view_range", 1);
        }

        @Override
        default void setViewRange(float range) {
            merge(this, "view_range", range);
        }

        @Override
        default float getShadowRadius() {
            return floatOf(this, "shadow_radius", 0);
        }

        @Override
        default void setShadowRadius(float radius) {
            merge(this, "shadow_radius", radius);
        }

        @Override
        default float getShadowStrength() {
            return floatOf(this, "shadow_strength", 1);
        }

        @Override
        default void setShadowStrength(float strength) {
            merge(this, "shadow_strength", strength);
        }

        @Override
        default float getDisplayWidth() {
            return floatOf(this, "width", 0);
        }

        @Override
        default void setDisplayWidth(float width) {
            merge(this, "width", width);
        }

        @Override
        default float getDisplayHeight() {
            return floatOf(this, "height", 0);
        }

        @Override
        default void setDisplayHeight(float height) {
            merge(this, "height", height);
        }

        @Override
        default int getInterpolationDelay() {
            return integer(this, "start_interpolation", 0);
        }

        @Override
        default void setInterpolationDelay(int ticks) {
            merge(this, "start_interpolation", ticks);
        }

        @Override
        default Display.Billboard getBillboard() {
            Display.Billboard b =
                    VEntityKinds.named(Display.Billboard.class, nbt(this).get("billboard"));
            return b == null ? Display.Billboard.FIXED : b;
        }

        @Override
        default void setBillboard(Display.Billboard billboard) {
            merge(this, "billboard", VEntityKinds.name(VEntityKinds.notNull(billboard, "Billboard")));
        }

        @Override
        default Color getGlowColorOverride() {
            int c = integer(this, "glow_color_override", -1);
            return c == -1 ? null : Color.fromARGB(c);
        }

        @Override
        default void setGlowColorOverride(Color color) {
            merge(this, "glow_color_override", color == null ? -1 : color.asARGB());
        }

        @Override
        default Display.Brightness getBrightness() {
            if (nbt(this).get("brightness") instanceof Map<?, ?> m
                    && m.get("block") instanceof Number block
                    && m.get("sky") instanceof Number sky) {
                return new Display.Brightness(block.intValue(), sky.intValue());
            }
            return null;
        }

        @Override
        default void setBrightness(Display.Brightness brightness) {
            if (brightness == null) {
                VEntityKinds.clear(this, "brightness");
                return;
            }
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("block", brightness.getBlockLight());
            m.put("sky", brightness.getSkyLight());
            merge(this, "brightness", m);
        }
    }

    public interface KTextDisplay extends TextDisplay {
        @Override
        default Component text() {
            Component c = VEntityKinds.text(nbt(this).get("text"));
            return c == null ? Component.empty() : c;
        }

        @Override
        default void text(Component text) {
            merge(this, "text", VEntityKinds.textNbt(text == null ? Component.empty() : text));
        }

        @Override
        default String getText() {
            return LegacyComponentSerializer.legacySection().serialize(text());
        }

        @Override
        default void setText(String text) {
            text(text == null ? Component.empty() : Texts.legacy(text));
        }

        @Override
        default int getLineWidth() {
            return integer(this, "line_width", 200);
        }

        @Override
        default void setLineWidth(int width) {
            merge(this, "line_width", width);
        }

        @Override
        default Color getBackgroundColor() {
            return Color.fromARGB(integer(this, "background", 0x40000000));
        }

        @Override
        default void setBackgroundColor(Color color) {
            merge(this, "background", color == null ? 0x40000000 : color.asARGB());
        }

        @Override
        default byte getTextOpacity() {
            return (byte) integer(this, "text_opacity", -1);
        }

        @Override
        default void setTextOpacity(byte opacity) {
            merge(this, "text_opacity", opacity);
        }

        @Override
        default boolean isShadowed() {
            return bool(this, "shadow");
        }

        @Override
        default void setShadowed(boolean shadow) {
            merge(this, "shadow", b(shadow));
        }

        @Override
        default boolean isSeeThrough() {
            return bool(this, "see_through");
        }

        @Override
        default void setSeeThrough(boolean seeThrough) {
            merge(this, "see_through", b(seeThrough));
        }

        @Override
        default boolean isDefaultBackground() {
            return bool(this, "default_background");
        }

        @Override
        default void setDefaultBackground(boolean defaultBackground) {
            merge(this, "default_background", b(defaultBackground));
        }

        @Override
        default TextDisplay.TextAlignment getAlignment() {
            TextDisplay.TextAlignment a = VEntityKinds.named(
                    TextDisplay.TextAlignment.class, nbt(this).get("alignment"));
            return a == null ? TextDisplay.TextAlignment.CENTER : a;
        }

        @Override
        default void setAlignment(TextDisplay.TextAlignment alignment) {
            merge(this, "alignment", VEntityKinds.name(VEntityKinds.notNull(alignment, "Alignment")));
        }
    }

    public interface KItemDisplay extends ItemDisplay {
        @Override
        default ItemStack getItemStack() {
            return VEntityKinds.item(nbt(this).get("item"));
        }

        @Override
        default void setItemStack(ItemStack item) {
            VEntityKinds.setItem(this, "item", item);
        }

        @Override
        default ItemDisplay.ItemDisplayTransform getItemDisplayTransform() {
            ItemDisplay.ItemDisplayTransform t = VEntityKinds.named(
                    ItemDisplay.ItemDisplayTransform.class, nbt(this).get("item_display"));
            return t == null ? ItemDisplay.ItemDisplayTransform.NONE : t;
        }

        @Override
        default void setItemDisplayTransform(ItemDisplay.ItemDisplayTransform transform) {
            merge(this, "item_display", VEntityKinds.name(VEntityKinds.notNull(transform, "Transform")));
        }
    }

    public interface KBlockDisplay extends BlockDisplay {
        @Override
        default BlockData getBlock() {
            BlockData d = VEntityKinds.blockData(nbt(this).get("block_state"));
            return d == null ? Bukkit.createBlockData(Material.AIR) : d;
        }

        @Override
        default void setBlock(BlockData block) {
            merge(this, "block_state", VEntityKinds.blockDataNbt(VEntityKinds.notNull(block, "Block")));
        }
    }

    // ----- Interaction entities

    /** A player's last attack or interaction with an interaction entity. */
    record PreviousInteraction(UUID player, long timestamp) implements Interaction.PreviousInteraction {
        @Override
        public OfflinePlayer getPlayer() {
            return Bukkit.getOfflinePlayer(player);
        }

        @Override
        public long getTimestamp() {
            return timestamp;
        }
    }

    static Interaction.PreviousInteraction previous(Object v) {
        if (v instanceof Map<?, ?> m
                && VEntityKinds.uuid(m.get("player")) != null
                && m.get("timestamp") instanceof Number t) {
            return new PreviousInteraction(VEntityKinds.uuid(m.get("player")), t.longValue());
        }
        return null;
    }

    public interface KInteraction extends Interaction {
        @Override
        default float getInteractionWidth() {
            return floatOf(this, "width", 1);
        }

        @Override
        default void setInteractionWidth(float width) {
            merge(this, "width", width);
        }

        @Override
        default float getInteractionHeight() {
            return floatOf(this, "height", 1);
        }

        @Override
        default void setInteractionHeight(float height) {
            merge(this, "height", height);
        }

        @Override
        default boolean isResponsive() {
            return bool(this, "response");
        }

        @Override
        default void setResponsive(boolean response) {
            merge(this, "response", b(response));
        }

        @Override
        default Interaction.PreviousInteraction getLastAttack() {
            return previous(nbt(this).get("attack"));
        }

        @Override
        default Interaction.PreviousInteraction getLastInteraction() {
            return previous(nbt(this).get("interaction"));
        }
    }

    // ----- Dropped items and item frames

    /** An item's age that keeps it from ever despawning. */
    static final short UNLIMITED_AGE = Short.MIN_VALUE;

    public interface KItem extends Item {
        @Override
        default ItemStack getItemStack() {
            return VEntityKinds.item(nbt(this).get("Item"));
        }

        @Override
        default void setItemStack(ItemStack item) {
            if (item == null || item.isEmpty()) {
                // Paper empties the item entity; it goes with its next tick.
                merge(this, "Item", new java.util.LinkedHashMap<String, Object>());
                if (this instanceof VEntity v && v.queuedSpawn() instanceof Map<String, Object> spawn) {
                    spawn.put("Item", Map.of());
                }
                return;
            }
            VEntityKinds.setItem(this, "Item", item);
        }

        @Override
        default int getPickupDelay() {
            return integer(this, "PickupDelay", 0);
        }

        @Override
        default void setPickupDelay(int delay) {
            EntityEvents.PICKUP_DELAYS.incrementAndGet();
            merge(this, "PickupDelay", (short) Math.max(Short.MIN_VALUE, Math.min(Short.MAX_VALUE, delay)));
        }

        @Override
        default boolean isUnlimitedLifetime() {
            return integer(this, "Age", 0) == UNLIMITED_AGE;
        }

        @Override
        default void setUnlimitedLifetime(boolean unlimited) {
            if (unlimited) {
                merge(this, "Age", UNLIMITED_AGE);
            } else if (isUnlimitedLifetime()) {
                merge(this, "Age", (short) 0);
            }
        }

        @Override
        default UUID getOwner() {
            return VEntityKinds.uuid(nbt(this).get("Owner"));
        }

        @Override
        default void setOwner(UUID owner) {
            if (owner == null) {
                VEntityKinds.clear(this, "Owner");
                return;
            }
            merge(this, "Owner", VEntityKinds.uuidNbt(owner));
        }

        @Override
        default UUID getThrower() {
            return VEntityKinds.uuid(nbt(this).get("Thrower"));
        }

        @Override
        default void setThrower(UUID thrower) {
            if (thrower == null) {
                VEntityKinds.clear(this, "Thrower");
                return;
            }
            merge(this, "Thrower", VEntityKinds.uuidNbt(thrower));
        }

        @Override
        default int getHealth() {
            return integer(this, "Health", 5);
        }

        @Override
        default void setHealth(int health) {
            if (health <= 0) {
                remove();
                return;
            }
            merge(this, "Health", (short) Math.min(Short.MAX_VALUE, health));
        }
    }

    public interface KItemFrame extends ItemFrame {
        @Override
        default ItemStack getItem() {
            return VEntityKinds.item(nbt(this).get("Item"));
        }

        @Override
        default void setItem(ItemStack item) {
            VEntityKinds.setItem(this, "Item", item);
        }

        /** Sets the item; the data change plays no sound either way. */
        @Override
        default void setItem(ItemStack item, boolean playSound) {
            setItem(item);
        }

        @Override
        default float getItemDropChance() {
            return floatOf(this, "ItemDropChance", 1);
        }

        @Override
        default void setItemDropChance(float chance) {
            merge(this, "ItemDropChance", chance);
        }

        @Override
        default Rotation getRotation() {
            return Rotation.values()[Math.floorMod(integer(this, "ItemRotation", 0), 8)];
        }

        @Override
        default void setRotation(Rotation rotation) {
            merge(this, "ItemRotation", (byte)
                    VEntityKinds.notNull(rotation, "Rotation").ordinal());
        }

        @Override
        default boolean isVisible() {
            return !bool(this, "Invisible");
        }

        @Override
        default void setVisible(boolean visible) {
            merge(this, "Invisible", b(!visible));
        }

        @Override
        default boolean isFixed() {
            return bool(this, "Fixed");
        }

        @Override
        default void setFixed(boolean fixed) {
            merge(this, "Fixed", b(fixed));
        }
    }

    // ----- Falling blocks, primed TNT, experience orbs, end crystals

    public interface KFallingBlock extends FallingBlock {
        @Override
        default BlockData getBlockData() {
            BlockData d = VEntityKinds.blockData(nbt(this).get("BlockState"));
            return d == null ? Bukkit.createBlockData(Material.SAND) : d;
        }

        @Override
        default void setBlockData(BlockData data) {
            merge(this, "BlockState", VEntityKinds.blockDataNbt(VEntityKinds.notNull(data, "Block data")));
        }

        @Override
        default Material getMaterial() {
            return getBlockData().getMaterial();
        }

        @Override
        default boolean getDropItem() {
            return VEntityKinds.bool(this, "DropItem", true);
        }

        @Override
        default void setDropItem(boolean drop) {
            merge(this, "DropItem", b(drop));
        }

        @Override
        default boolean getCancelDrop() {
            return bool(this, "CancelDrop");
        }

        @Override
        default void setCancelDrop(boolean cancel) {
            merge(this, "CancelDrop", b(cancel));
        }

        @Override
        default boolean canHurtEntities() {
            return bool(this, "HurtEntities");
        }

        @Override
        default void setHurtEntities(boolean hurt) {
            merge(this, "HurtEntities", b(hurt));
        }

        @Override
        default float getDamagePerBlock() {
            return floatOf(this, "FallHurtAmount", 0);
        }

        @Override
        default void setDamagePerBlock(float damage) {
            if (damage < 0) {
                throw new IllegalArgumentException("Damage per block must not be negative");
            }
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("FallHurtAmount", damage);
            if (damage > 0) {
                m.put("HurtEntities", b(true));
            }
            merge(this, m);
        }

        @Override
        default int getMaxDamage() {
            return integer(this, "FallHurtMax", 40);
        }

        @Override
        default void setMaxDamage(int max) {
            if (max < 0) {
                throw new IllegalArgumentException("Max damage must not be negative");
            }
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("FallHurtMax", max);
            if (max > 0) {
                m.put("HurtEntities", b(true));
            }
            merge(this, m);
        }
    }

    public interface KTNTPrimed extends TNTPrimed {
        @Override
        default int getFuseTicks() {
            return integer(this, "fuse", 80);
        }

        @Override
        default void setFuseTicks(int ticks) {
            merge(this, "fuse", (short) Math.max(Short.MIN_VALUE, Math.min(Short.MAX_VALUE, ticks)));
        }

        @Override
        default Entity getSource() {
            return VEntityKinds.entity(VEntityKinds.uuid(nbt(this).get("owner")));
        }

        @Override
        default void setSource(Entity source) {
            if (source == null) {
                VEntityKinds.clear(this, "owner");
                return;
            }
            if (!(source instanceof LivingEntity)) {
                return;
            }
            merge(this, "owner", VEntityKinds.uuidNbt(source.getUniqueId()));
        }

        @Override
        default BlockData getBlockData() {
            BlockData d = VEntityKinds.blockData(nbt(this).get("block_state"));
            return d == null ? Bukkit.createBlockData(Material.TNT) : d;
        }

        @Override
        default void setBlockData(BlockData data) {
            merge(this, "block_state", VEntityKinds.blockDataNbt(VEntityKinds.notNull(data, "Block data")));
        }
    }

    public interface KExperienceOrb extends ExperienceOrb {
        @Override
        default int getExperience() {
            return integer(this, "Value", 0);
        }

        @Override
        default void setExperience(int value) {
            merge(this, "Value", (short) Math.max(0, Math.min(Short.MAX_VALUE, value)));
        }

        @Override
        default int getCount() {
            return integer(this, "Count", 1);
        }

        @Override
        default void setCount(int count) {
            if (count < 1) {
                throw new IllegalArgumentException("Count must be at least 1");
            }
            merge(this, "Count", count);
        }
    }

    public interface KEnderCrystal extends EnderCrystal {
        @Override
        default boolean isShowingBottom() {
            return VEntityKinds.bool(this, "ShowBottom", true);
        }

        @Override
        default void setShowingBottom(boolean show) {
            merge(this, "ShowBottom", b(show));
        }

        @Override
        default Location getBeamTarget() {
            return VEntityKinds.pos(this, nbt(this).get("beam_target"));
        }

        @Override
        default void setBeamTarget(Location at) {
            if (at == null) {
                VEntityKinds.clear(this, "beam_target");
                return;
            }
            VEntityKinds.sameWorld(this, at);
            merge(this, "beam_target", VEntityKinds.posNbt(at));
        }
    }

    // ----- Paintings, evoker fangs, ominous item spawners, eyes of ender, mannequins, copper golems

    public interface KCushion extends org.bukkit.entity.Cushion {
        @Override
        default org.bukkit.DyeColor getColor() {
            var color = VEntityKinds.named(org.bukkit.DyeColor.class, nbt(this).get("color"));
            return color == null ? org.bukkit.DyeColor.WHITE : color;
        }

        @Override
        default void setColor(org.bukkit.DyeColor color) {
            merge(this, "color", color.name().toLowerCase(java.util.Locale.ROOT));
        }
    }

    public interface KPainting extends Painting {
        @Override
        default org.bukkit.Art getArt() {
            // Without a variant in its data, the registry's first painting, as Vanilla's
            return VEntityMobs.variant(
                    this, "variant", io.papermc.paper.registry.RegistryKey.PAINTING_VARIANT, "minecraft:kebab");
        }
    }

    public interface KEvokerFangs extends EvokerFangs {
        @Override
        default LivingEntity getOwner() {
            return VEntityKinds.entity(VEntityKinds.uuid(nbt(this).get("Owner"))) instanceof LivingEntity l ? l : null;
        }

        @Override
        default void setOwner(LivingEntity owner) {
            if (owner == null) {
                VEntityKinds.clear(this, "Owner");
                return;
            }
            merge(this, "Owner", VEntityKinds.uuidNbt(owner.getUniqueId()));
        }

        @Override
        default int getAttackDelay() {
            return integer(this, "Warmup", 0);
        }

        @Override
        default void setAttackDelay(int delay) {
            merge(this, "Warmup", delay);
        }
    }

    public interface KOminousItemSpawner extends OminousItemSpawner {
        @Override
        default ItemStack getItem() {
            return VEntityKinds.item(nbt(this).get("item"));
        }

        @Override
        default void setItem(ItemStack item) {
            VEntityKinds.setItem(this, "item", item);
        }

        @Override
        default long getSpawnItemAfterTicks() {
            return VEntityKinds.longOf(this, "spawn_item_after_ticks", 0);
        }

        @Override
        default void setSpawnItemAfterTicks(long ticks) {
            merge(this, "spawn_item_after_ticks", ticks);
        }
    }

    public interface KEnderSignal extends EnderSignal {
        @Override
        default ItemStack getItem() {
            ItemStack item = VEntityKinds.item(nbt(this).get("Item"));
            return item.isEmpty() ? ItemStack.of(Material.ENDER_EYE) : item;
        }

        @Override
        default void setItem(ItemStack item) {
            VEntityKinds.setItem(
                    this, "Item", item == null || item.isEmpty() ? ItemStack.of(Material.ENDER_EYE) : item);
        }
    }

    public interface KMannequin extends Mannequin {
        @Override
        default boolean isImmovable() {
            return bool(this, "immovable");
        }

        @Override
        default void setImmovable(boolean immovable) {
            merge(this, "immovable", b(immovable));
        }

        @Override
        default Component getDescription() {
            Map<String, Object> n = nbt(this);
            if (n.get("hide_description") instanceof Number h && h.intValue() != 0) {
                return null;
            }
            Component c = VEntityKinds.text(n.get("description"));
            return c == null ? Component.translatable("entity.minecraft.mannequin.label") : c;
        }

        @Override
        default void setDescription(Component description) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("hide_description", b(description == null));
            if (description != null) {
                m.put("description", VEntityKinds.textNbt(description));
            }
            merge(this, m);
        }

        @Override
        default com.destroystokyo.paper.SkinParts.Mutable getSkinParts() {
            return VSkinParts.mutable(
                    VSkinParts.fromHidden(nbt(this).get("hidden_layers") instanceof List<?> l ? l : List.of()));
        }

        @Override
        default void setSkinParts(com.destroystokyo.paper.SkinParts parts) {
            merge(
                    this,
                    "hidden_layers",
                    VSkinParts.hidden(VEntityKinds.notNull(parts, "Skin parts").getRaw()));
        }

        @Override
        default MainHand getMainHand() {
            return "left".equals(VEntityKinds.string(this, "main_hand")) ? MainHand.LEFT : MainHand.RIGHT;
        }

        @Override
        default void setMainHand(MainHand hand) {
            merge(this, "main_hand", VEntityKinds.notNull(hand, "Hand").name().toLowerCase(Locale.ROOT));
        }
    }

    public interface KCopperGolem extends org.bukkit.entity.CopperGolem {
        @Override
        default io.papermc.paper.world.WeatheringCopperState getWeatheringState() {
            var s = VEntityKinds.named(
                    io.papermc.paper.world.WeatheringCopperState.class,
                    nbt(this).get("weather_state"));
            return s == null ? io.papermc.paper.world.WeatheringCopperState.UNAFFECTED : s;
        }

        @Override
        default void setWeatheringState(io.papermc.paper.world.WeatheringCopperState state) {
            merge(this, "weather_state", VEntityKinds.name(VEntityKinds.notNull(state, "State")));
        }

        /** {@code nextWeatheringTick}: -2 waxed, -1 not yet rolled, else the game time it weathers next. */
        @Override
        default org.bukkit.entity.CopperGolem.Oxidizing getOxidizing() {
            long next = VEntityKinds.longOf(this, "next_weather_age", -1);
            if (next == -2) {
                return org.bukkit.entity.CopperGolem.Oxidizing.waxed();
            }
            return next == -1
                    ? org.bukkit.entity.CopperGolem.Oxidizing.unset()
                    : org.bukkit.entity.CopperGolem.Oxidizing.atTime(next);
        }

        @Override
        default void setOxidizing(org.bukkit.entity.CopperGolem.Oxidizing oxidizing) {
            VEntityKinds.notNull(oxidizing, "Oxidizing");
            long next;
            if (oxidizing instanceof org.bukkit.entity.CopperGolem.Oxidizing.AtTime at) {
                next = at.time();
            } else if (oxidizing instanceof org.bukkit.entity.CopperGolem.Oxidizing.Waxed) {
                next = -2;
            } else {
                next = -1;
            }
            merge(this, "next_weather_age", next);
        }
    }
}

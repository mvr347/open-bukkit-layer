// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import java.lang.classfile.ClassBuilder;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassHierarchyResolver;
import java.lang.classfile.ClassModel;
import java.lang.classfile.ClassTransform;
import java.lang.classfile.CodeElement;
import java.lang.classfile.CodeTransform;
import java.lang.classfile.MethodModel;
import java.lang.classfile.Opcode;
import java.lang.classfile.TypeKind;
import java.lang.classfile.instruction.FieldInstruction;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.lang.constant.MethodTypeDesc;
import java.lang.reflect.AccessFlag;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.bukkit.Material;

/**
 * Plugins without an {@code api-version} (built for 1.12 and older) see the legacy materials, as
 * on Paper: their classes are rewritten when they load so that
 *
 * <ul>
 *   <li>{@code Material.STONE} reads {@code Material.LEGACY_STONE} (when there is one), and
 *       {@code Material.values()}, {@code valueOf}, {@code getMaterial}, {@code matchMaterial}
 *       and {@code ordinal()} answer with the legacy materials (so {@code switch} maps work);
 *   <li>a material an API method returns is turned into its legacy one ({@code Block.getType()}
 *       of red wool is {@code LEGACY_WOOL});
 *   <li>a legacy material passed to an API method is turned into today's one first (by a bridge
 *       method added to the class), with the data value when a {@code byte} follows it
 *       ({@code sendBlockChange(location, LEGACY_WOOL, (byte) 14)}).
 * </ul>
 *
 * <p>{@code new ItemStack(LEGACY_WOOL, 1, (short) 14)} and {@code MaterialData} convert through
 * {@link VUnsafe}. Classes that never name {@code Material} are not touched.
 */
public final class LegacyMaterialCalls {
    private LegacyMaterialCalls() {}

    private static final String MATERIAL = "org/bukkit/Material";
    private static final ClassDesc CD_MATERIAL = ClassDesc.of("org.bukkit.Material");
    private static final ClassDesc SELF = ClassDesc.of("org.openbukkit.LegacyMaterialCalls");
    private static final byte[] NAME = MATERIAL.getBytes(StandardCharsets.ISO_8859_1);
    private static final MethodTypeDesc MATERIAL_MATERIAL = MethodTypeDesc.of(CD_MATERIAL, CD_MATERIAL);
    private static final MethodTypeDesc MATERIAL_BYTE_MATERIAL =
            MethodTypeDesc.of(CD_MATERIAL, CD_MATERIAL, ConstantDescs.CD_byte);
    private static final Material[] ALL = Material.values();
    private static final Material[] LEGACY = java.util.Arrays.copyOfRange(ALL, LegacyMaterials.FIRST, ALL.length);
    private static volatile Map<Integer, Material> byId;

    // Called by rewritten plugin classes.

    /** {@code Material.values()}: the legacy materials. */
    public static Material[] values() {
        return LEGACY.clone();
    }

    /** {@code Material.valueOf}: the legacy material of the name, else today's one as its legacy one. */
    public static Material valueOf(String name) {
        Material m = getMaterial(name);
        if (m == null) {
            throw new IllegalArgumentException("No enum constant org.bukkit.Material." + name);
        }
        return m;
    }

    /** {@code Material.getMaterial}: the legacy material of the name, else today's one as its legacy one. */
    public static Material getMaterial(String name) {
        if (name == null) {
            return null;
        }
        Material m =
                Material.getMaterial(name.startsWith(Material.LEGACY_PREFIX) ? name : Material.LEGACY_PREFIX + name);
        if (m != null) {
            return m;
        }
        m = Material.getMaterial(name);
        return m != null ? LegacyMaterials.legacy(m, false) : null;
    }

    /** {@code Material.matchMaterial} of 1.12: also a numeric id, and names in any case with spaces. */
    public static Material matchMaterial(String name) {
        if (name == null) {
            throw new IllegalArgumentException("Name cannot be null");
        }
        String n = name.startsWith("minecraft:") ? name.substring("minecraft:".length()) : name;
        try {
            return byId().get(Integer.parseInt(n.trim()));
        } catch (NumberFormatException e) {
            // a name
        }
        return getMaterial(n.toUpperCase(Locale.ROOT).replaceAll("\\s+", "_").replaceAll("\\W", ""));
    }

    private static Map<Integer, Material> byId() {
        Map<Integer, Material> m = byId;
        if (m == null) {
            m = new java.util.HashMap<>();
            for (Material legacy : LEGACY) {
                m.putIfAbsent(legacy.getId(), legacy);
            }
            byId = m;
        }
        return m;
    }

    /** {@code Material.ordinal()}: the place among the legacy materials. */
    public static int ordinal(Material m) {
        Material legacy = m.isLegacy() ? m : LegacyMaterials.legacy(m, false);
        return legacy.ordinal() - LegacyMaterials.FIRST;
    }

    /** A material an API method returns, as a legacy one (the block first). */
    public static Material toLegacy(Material m) {
        return LegacyMaterials.legacy(m, false);
    }

    /** A material an inventory or item method returns, as a legacy one (the item first). */
    public static Material toLegacyItem(Material m) {
        return LegacyMaterials.legacy(m, true);
    }

    /** A material passed to an API method, as today's one (the block first). */
    public static Material modern(Material m) {
        return LegacyMaterials.modern(m, 0, false);
    }

    /** A material passed to an inventory or item method, as today's one (the item first). */
    public static Material modernItem(Material m) {
        return LegacyMaterials.modern(m, 0, true);
    }

    /** A material passed to an API method with its data value, as today's one. */
    public static Material modern(Material m, byte data) {
        return LegacyMaterials.modern(m, data, false);
    }

    // The rewriting.

    /** A call that gets a bridge: the materials it is passed are converted first. */
    private record Call(Opcode opcode, ClassDesc owner, String name, MethodTypeDesc type, boolean isInterface) {}

    /** The class rewritten for a plugin without api-version; the same array when it needs nothing. */
    static byte[] rewrite(byte[] bytes, VPluginClassLoader plugin) {
        if (LegacyNames.indexOf(bytes, NAME) < 0) {
            return bytes;
        }
        ClassModel model;
        try {
            model = ClassFile.of().parse(bytes);
        } catch (IllegalArgumentException e) {
            return bytes;
        }
        boolean bridges = !model.flags().has(AccessFlag.INTERFACE);
        Map<Call, String> calls = new LinkedHashMap<>();
        boolean any = false;
        for (MethodModel m : model.methods()) {
            for (CodeElement e : m.code().map(c -> c.elementList()).orElse(List.of())) {
                if (e instanceof FieldInstruction f && f.opcode() == Opcode.GETSTATIC && legacyField(f) != null) {
                    any = true;
                } else if (e instanceof InvokeInstruction ii) {
                    String owner = ii.owner().asInternalName();
                    if (owner.equals(MATERIAL) && redirected(ii) != null) {
                        any = true;
                    } else if (bridges && takesMaterial(ii)) {
                        calls.computeIfAbsent(
                                new Call(
                                        ii.opcode(),
                                        ii.owner().asSymbol(),
                                        ii.name().stringValue(),
                                        ii.typeSymbol(),
                                        ii.isInterface()),
                                k -> "openbukkit$legacy$" + calls.size());
                        any = true;
                    } else if (returnsMaterial(ii)) {
                        any = true;
                    }
                }
            }
        }
        if (!any) {
            return bytes;
        }
        ClassDesc self = model.thisClass().asSymbol();
        CodeTransform code = (b, e) -> {
            if (e instanceof FieldInstruction f && f.opcode() == Opcode.GETSTATIC) {
                String to = legacyField(f);
                if (to != null) {
                    b.getstatic(CD_MATERIAL, to, CD_MATERIAL);
                    return;
                }
            }
            if (e instanceof InvokeInstruction ii) {
                String owner = ii.owner().asInternalName();
                if (owner.equals(MATERIAL)) {
                    MethodTypeDesc to = redirected(ii);
                    if (to != null) {
                        b.invokestatic(SELF, ii.name().stringValue(), to);
                        return;
                    }
                }
                String bridge = calls.get(new Call(
                        ii.opcode(),
                        ii.owner().asSymbol(),
                        ii.name().stringValue(),
                        ii.typeSymbol(),
                        ii.isInterface()));
                if (bridge != null) {
                    b.invokestatic(
                            self, bridge, bridgeType(ii.opcode(), ii.owner().asSymbol(), ii.typeSymbol()));
                    return;
                }
                if (returnsMaterial(ii)) {
                    b.with(ii);
                    b.invokestatic(SELF, items(owner) ? "toLegacyItem" : "toLegacy", MATERIAL_MATERIAL);
                    return;
                }
            }
            b.with(e);
        };
        ClassTransform transform = ClassTransform.transformingMethodBodies(code);
        if (!calls.isEmpty()) {
            transform = transform.andThen(
                    ClassTransform.endHandler(cb -> calls.forEach((call, name) -> bridge(cb, call, name))));
        }
        ClassHierarchyResolver files = ClassHierarchyResolver.ofResourceParsing(d -> plugin == null
                ? null
                : plugin.classFile(
                        d.descriptorString().substring(1, d.descriptorString().length() - 1)));
        ClassFile cf = ClassFile.of(ClassFile.ClassHierarchyResolverOption.of(ClassHierarchyResolver.defaultResolver()
                .orElse(files)
                .orElse(d -> ClassHierarchyResolver.ClassHierarchyInfo.ofClass(ConstantDescs.CD_Object))));
        try {
            return cf.transformClass(model, transform);
        } catch (RuntimeException e) {
            org.openbukkit.jvm.Native.log(
                    org.openbukkit.abi.SoulCore.LOG_LEVEL_WARN,
                    "Class " + model.thisClass().asInternalName() + " could not be adapted to legacy materials (" + e
                            + "); it is loaded as it is");
            return bytes;
        }
    }

    /** The legacy constant a read of {@code Material.X} becomes; null when it stays. */
    private static String legacyField(FieldInstruction f) {
        if (!f.owner().asInternalName().equals(MATERIAL) || !f.typeSymbol().equals(CD_MATERIAL)) {
            return null;
        }
        String name = f.name().stringValue();
        if (name.startsWith(Material.LEGACY_PREFIX)) {
            return null;
        }
        Material legacy = Material.getMaterial(Material.LEGACY_PREFIX + name);
        return legacy != null ? legacy.name() : null;
    }

    /** The helper type of a {@code Material} method that answers with legacy materials; null for the others. */
    private static MethodTypeDesc redirected(InvokeInstruction ii) {
        String n = ii.name().stringValue() + ii.type().stringValue();
        return switch (n) {
            case "values()[Lorg/bukkit/Material;",
                    "valueOf(Ljava/lang/String;)Lorg/bukkit/Material;",
                    "getMaterial(Ljava/lang/String;)Lorg/bukkit/Material;",
                    "matchMaterial(Ljava/lang/String;)Lorg/bukkit/Material;" ->
                ii.opcode() == Opcode.INVOKESTATIC ? ii.typeSymbol() : null;
            case "ordinal()I" ->
                ii.opcode() == Opcode.INVOKEVIRTUAL ? MethodTypeDesc.of(ConstantDescs.CD_int, CD_MATERIAL) : null;
            default -> null;
        };
    }

    /** An API method (not of {@code Material}, {@code MaterialData} or {@code UnsafeValues}). */
    private static boolean api(String owner) {
        return owner.startsWith("org/bukkit/")
                && !owner.equals(MATERIAL)
                && !owner.startsWith("org/bukkit/material/")
                && !owner.equals("org/bukkit/UnsafeValues");
    }

    private static boolean items(String owner) {
        return owner.startsWith("org/bukkit/inventory/");
    }

    private static boolean takesMaterial(InvokeInstruction ii) {
        return ii.opcode() != Opcode.INVOKESPECIAL
                && api(ii.owner().asInternalName())
                && ii.typeSymbol().parameterList().contains(CD_MATERIAL);
    }

    private static boolean returnsMaterial(InvokeInstruction ii) {
        return api(ii.owner().asInternalName()) && ii.typeSymbol().returnType().equals(CD_MATERIAL);
    }

    private static MethodTypeDesc bridgeType(Opcode opcode, ClassDesc owner, MethodTypeDesc type) {
        return opcode == Opcode.INVOKESTATIC ? type : type.insertParameterTypes(0, owner);
    }

    /** {@code private static} bridge: converts the materials, calls the method, converts a returned material. */
    private static void bridge(ClassBuilder cb, Call call, String name) {
        MethodTypeDesc type = bridgeType(call.opcode, call.owner, call.type);
        boolean items = items(call.owner
                .descriptorString()
                .substring(1, call.owner.descriptorString().length() - 1));
        cb.withMethodBody(name, type, ClassFile.ACC_PRIVATE | ClassFile.ACC_STATIC | ClassFile.ACC_SYNTHETIC, b -> {
            List<ClassDesc> params = new ArrayList<>(type.parameterList());
            int slot = 0;
            for (int i = 0; i < params.size(); i++) {
                ClassDesc p = params.get(i);
                TypeKind kind = TypeKind.from(p);
                b.loadLocal(kind, slot);
                if (p.equals(CD_MATERIAL)) {
                    if (i + 1 < params.size() && params.get(i + 1).equals(ConstantDescs.CD_byte)) {
                        b.iload(slot + 1);
                        b.invokestatic(SELF, "modern", MATERIAL_BYTE_MATERIAL);
                    } else {
                        b.invokestatic(SELF, items ? "modernItem" : "modern", MATERIAL_MATERIAL);
                    }
                }
                slot += kind.slotSize();
            }
            switch (call.opcode) {
                case INVOKESTATIC -> b.invokestatic(call.owner, call.name, call.type, call.isInterface);
                case INVOKEINTERFACE -> b.invokeinterface(call.owner, call.name, call.type);
                default -> b.invokevirtual(call.owner, call.name, call.type);
            }
            ClassDesc ret = call.type.returnType();
            if (ret.equals(CD_MATERIAL)) {
                b.invokestatic(SELF, items ? "toLegacyItem" : "toLegacy", MATERIAL_MATERIAL);
            }
            b.return_(TypeKind.from(ret));
        });
    }
}

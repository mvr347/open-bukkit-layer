// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.constantpool.ClassEntry;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Classes that extend or implement one of nms.jar cannot load without NMS mode, not even for a
 * static method: only the NMS classes and those that ask for the mode first may refer to them.
 */
final class SelfTestNmsClasses {
    private static final String LAYER = "org/openbukkit/";
    /** They ask {@link NmsMode} before each use, or only NMS mode makes them ({@link DetachedInventory}). */
    private static final Set<String> ASK_FIRST = Set.of(
            "ClientEvents",
            "DetachedInventory",
            "Events$Login",
            "HttpPort",
            "PacketEntities",
            "VMojangInventory",
            "WarmUp",
            "WorldEvents$Damage");

    private SelfTestNmsClasses() {}

    static void run() throws Exception {
        headOwnerSetter();
        List<ClassModel> classes = new ArrayList<>();
        Path root = Path.of(VEntity.class
                .getProtectionDomain()
                .getCodeSource()
                .getLocation()
                .toURI());
        try (var files = Files.list(root.resolve(LAYER))) {
            for (Path file : files.filter(f -> f.toString().endsWith(".class")).toList()) {
                classes.add(ClassFile.of().parse(file));
            }
        }
        Set<String> needNms = new HashSet<>();
        for (int known = -1; known != needNms.size(); ) {
            known = needNms.size();
            for (ClassModel type : classes) {
                List<ClassEntry> parents = new ArrayList<>(type.interfaces());
                type.superclass().ifPresent(parents::add);
                for (ClassEntry parent : parents) {
                    String name = parent.asInternalName();
                    if (name.startsWith(LAYER + "nms/") || needNms.contains(name)) needNms.add(name(type));
                }
            }
        }
        if (!needNms.contains(LAYER + "NmsEntityData")) throw new AssertionError("NMS classes: " + needNms);
        for (ClassModel type : classes) {
            String name = name(type).substring(LAYER.length());
            if (name.startsWith("Nms") || ASK_FIRST.contains(name)) continue;
            for (var entry : type.constantPool()) {
                if (entry instanceof ClassEntry used && needNms.contains(used.asInternalName())) {
                    throw new AssertionError(name + " uses " + used.asInternalName() + ", which needs NMS mode");
                }
            }
        }
    }

    /** XSeries looks Paper's {@code setProfile} up among CraftMetaSkull's own methods. */
    private static void headOwnerSetter() throws Exception {
        String type = "/org/bukkit/craftbukkit/inventory/CraftMetaSkull.class";
        try (var in = VEntity.class.getResourceAsStream(type)) {
            if (ClassFile.of().parse(in.readAllBytes()).methods().stream()
                    .noneMatch(m -> m.methodName().equalsString("setProfile")
                            && m.methodType()
                                    .equalsString("(Lnet/minecraft/world/item/component/ResolvableProfile;)V"))) {
                throw new AssertionError("CraftMetaSkull declares no setProfile(ResolvableProfile)");
            }
        }
    }

    private static String name(ClassModel type) {
        return type.thisClass().asInternalName();
    }
}

// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import org.bukkit.generator.ChunkGenerator;
import org.bukkit.plugin.java.JavaPlugin;
import org.openbukkit.abi.SoulCore;
import org.openbukkit.jvm.Native;

/**
 * The dimension type of a world a plugin creates with its own generator. Bukkit has no API for
 * it: plugins whose worlds need their own heights (a data pack's dimension type) change the
 * level stem while Paper constructs the world's {@code ServerLevel}, through an agent. Soulshale
 * constructs no {@code ServerLevel}; the layer asks such plugins for the world as they staged it
 * instead: plugins on VolmLib's native terrain (Iris) through its world lifecycle policy.
 */
final class WorldStems {
    private WorldStems() {}

    /** VolmLib's registry of world lifecycle policies, by plugin name. */
    private static final String VOLMLIB_POLICIES = "art.arcane.volmlib.nativelib.terrain.NativeWorldLifecyclePolicies";
    /** VolmLib's world lifecycle policy. */
    private static final String VOLMLIB_POLICY = "art.arcane.volmlib.nativelib.terrain.NativeWorldLifecyclePolicy";

    /** The data pack dimension type the generator's plugin staged for the world; null for its environment's. */
    static String dimensionType(String world, ChunkGenerator generator) {
        if (generator == null || !NmsMode.attached()) {
            return null;
        }
        try {
            String plugin = JavaPlugin.getProvidingPlugin(generator.getClass()).getName();
            Class<?> policies =
                    Class.forName(VOLMLIB_POLICIES, true, generator.getClass().getClassLoader());
            Object policy = policies.getMethod("policy", String.class).invoke(null, plugin);
            if (policy == null) {
                return null;
            }
            Object staged = Class.forName(VOLMLIB_POLICY, true, policies.getClassLoader())
                    .getMethod("stagedWorld", String.class, ChunkGenerator.class, boolean.class)
                    .invoke(policy, world, generator, false);
            return staged == null
                    ? null
                    : (String) staged.getClass().getMethod("dimensionTypeKey").invoke(staged);
        } catch (ClassNotFoundException | IllegalArgumentException e) {
            return null;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            Native.log(
                    SoulCore.LOG_LEVEL_WARN,
                    "World " + world + ": the dimension type its plugin staged could not be read (" + e
                            + "); the environment's is used");
            return null;
        }
    }
}

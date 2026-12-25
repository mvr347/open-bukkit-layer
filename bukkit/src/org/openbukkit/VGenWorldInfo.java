// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import java.lang.invoke.MethodHandle;
import java.util.UUID;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.generator.WorldInfo;
import org.openbukkit.jvm.Native;

/** The {@link WorldInfo} a Bukkit generator gets: the world it generates, without a world object. */
public abstract class VGenWorldInfo implements WorldInfo {
    private static final MethodHandle NEW = Impl.constructor(
            VGenWorldInfo.class,
            String.class,
            String.class,
            UUID.class,
            World.Environment.class,
            long.class,
            int.class,
            int.class);

    private final String name;
    private final String key;
    private final UUID uid;
    private final World.Environment environment;
    private final long seed;
    private final int minY;
    private final int height;

    protected VGenWorldInfo(
            String name, String key, UUID uid, World.Environment environment, long seed, int minY, int height) {
        this.name = name;
        this.key = key;
        this.uid = uid;
        this.environment = environment;
        this.seed = seed;
        this.minY = minY;
        this.height = height;
    }

    static VGenWorldInfo create(
            String name, String key, UUID uid, World.Environment environment, long seed, int minY, int height) {
        try {
            return (VGenWorldInfo) NEW.invokeExact(name, key, uid, environment, seed, minY, height);
        } catch (Throwable t) {
            throw Native.rethrow(t);
        }
    }

    @Override
    public String getName() {
        return name;
    }

    /** The UUID {@link VWorld} gives the same dimension. */
    @Override
    public UUID getUID() {
        return uid;
    }

    /** The environment {@link VWorld} gives the same dimension. */
    @Override
    public World.Environment getEnvironment() {
        return environment;
    }

    @Override
    public long getSeed() {
        return seed;
    }

    @Override
    public int getMinHeight() {
        return minY;
    }

    @Override
    public int getMaxHeight() {
        return minY + height;
    }

    @Override
    public NamespacedKey getKey() {
        return NamespacedKey.fromString(key);
    }
}

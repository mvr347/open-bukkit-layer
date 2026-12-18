// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import java.io.DataInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The UUID of a world ({@code World.getUID}): the {@code uid.dat} of the world's own folder, as
 * Paper and Spigot read it, else a UUID derived from the dimension key.
 *
 * <p>Each world has its own UUID. The default world's {@code <level>/uid.dat} belongs to its
 * overworld only: its other dimensions (the nether, the end, a data pack's) look in their own
 * folders ({@code <level>/dimensions/<namespace>/<path>/}, Spigot's {@code <level>_nether/},
 * {@code <level>_the_end/}, {@code <level>_<namespace>_<path>/}), never in the overworld's, else
 * {@code Server.getWorld(UUID)} would find the overworld for every one of them.
 *
 * <p>A UUID never changes within a run: it is resolved once per dimension key and kept, also
 * across an unload and a new load of the world, so a plugin that keeps the UUID finds the world
 * again. Nothing is written: a world without a {@code uid.dat} keeps the derived UUID in every run.
 */
final class WorldUids {
    private WorldUids() {}

    private static final Map<String, UUID> RESOLVED = new ConcurrentHashMap<>();

    /** The UUID of a world without a {@code uid.dat}: derived from its dimension key, the same in every run. */
    static UUID derived(String key) {
        return UUID.nameUUIDFromBytes(key.getBytes(StandardCharsets.UTF_8));
    }

    /** The UUID this run gave the dimension {@code key}, null before one was resolved. */
    static UUID known(String key) {
        return RESOLVED.get(key);
    }

    /**
     * The UUID of the world of the dimension {@code key}: the one this run already gave it, else
     * the first {@code uid.dat} of {@link #candidates}, else {@link #derived}. With {@code info}
     * null (the server could not say where the world lies) the derived UUID is answered and not
     * kept, so a later call with the info can still find the world's {@code uid.dat}.
     */
    static UUID of(String key, WorldApi.Info info) {
        UUID known = RESOLVED.get(key);
        if (known != null) {
            return known;
        }
        if (info == null) {
            return derived(key);
        }
        String level = Layer.server != null ? Layer.server.levelName() : "world";
        boolean extra = (info.flags() & org.openbukkit.abi.SoulWorlds.world_flag.EXTRA) != 0;
        UUID found = null;
        for (File f : candidates(new File("."), level, key, extra, info.folder(), info.dimensionDir())) {
            found = read(f);
            if (found != null) {
                break;
            }
        }
        UUID uid = found != null ? found : derived(key);
        UUID raced = RESOLVED.putIfAbsent(key, uid);
        return raced != null ? raced : uid;
    }

    /**
     * Where the {@code uid.dat} of a world may lie, in the order they are read, relative to the
     * server folder {@code root}. {@code folder} is the world's folder name (the level name for
     * the default world's dimensions), {@code dimensionDir} the folder of its chunks (empty before
     * the world was first loaded).
     */
    static List<File> candidates(
            File root, String level, String key, boolean extra, String folder, String dimensionDir) {
        List<File> out = new ArrayList<>();
        int colon = key.indexOf(':');
        String namespace = colon > 0 ? key.substring(0, colon) : "minecraft";
        String path = colon > 0 ? key.substring(colon + 1) : key;
        if (extra) {
            addDimensionDir(out, root, dimensionDir);
            if (folder != null && !folder.isEmpty() && !folder.equals(level)) {
                add(out, new File(new File(root, folder), "uid.dat"));
            }
            File own = new File(new File(new File(new File(root, level), "dimensions"), namespace), path);
            add(out, new File(own, "uid.dat"));
            return out;
        }
        if (key.equals("minecraft:overworld")) {
            out.add(new File(new File(root, level), "uid.dat"));
            return out;
        }
        addDimensionDir(out, root, dimensionDir);
        File own = new File(new File(new File(new File(root, level), "dimensions"), namespace), path);
        add(out, new File(own, "uid.dat"));
        // Spigot's world folder of the dimension (Paper's name of the world: VWorld.defaultName)
        add(out, new File(new File(root, spigotFolder(level, key, namespace, path)), "uid.dat"));
        return out;
    }

    private static String spigotFolder(String level, String key, String namespace, String path) {
        return switch (key) {
            case "minecraft:the_nether" -> level + "_nether";
            case "minecraft:the_end" -> level + "_the_end";
            default -> level + "_" + namespace + "_" + path;
        };
    }

    private static void addDimensionDir(List<File> out, File root, String dimensionDir) {
        if (dimensionDir != null && !dimensionDir.isEmpty()) {
            add(out, new File(new File(root, dimensionDir), "uid.dat"));
        }
    }

    private static void add(List<File> out, File f) {
        if (!out.contains(f)) {
            out.add(f);
        }
    }

    /** The UUID a {@code uid.dat} holds (two big-endian longs, as Paper writes it); null without a readable one. */
    static UUID read(File f) {
        if (!f.isFile() || f.length() < 16) {
            return null;
        }
        try (DataInputStream in = new DataInputStream(new FileInputStream(f))) {
            return new UUID(in.readLong(), in.readLong());
        } catch (IOException e) {
            return null;
        }
    }

    /** Forgets every resolved UUID (self test only). */
    static void reset() {
        RESOLVED.clear();
    }
}

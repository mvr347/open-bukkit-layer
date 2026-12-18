// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import java.io.DataOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.util.List;
import java.util.UUID;

/**
 * Where a world's {@code uid.dat} is read from ({@link WorldUids}): the default world's
 * {@code <level>/uid.dat} is its overworld's only, the other dimensions read their own folders
 * (Vanilla's {@code dimensions/} tree, Spigot's {@code <level>_nether/}), and a world without one
 * gets the UUID of its key.
 */
final class SelfTestWorldUids {
    private SelfTestWorldUids() {}

    private static void check(boolean ok, String what) {
        if (!ok) {
            throw new AssertionError(what);
        }
    }

    private static void write(File f, UUID id) throws IOException {
        f.getParentFile().mkdirs();
        try (DataOutputStream out = new DataOutputStream(new FileOutputStream(f))) {
            out.writeLong(id.getMostSignificantBits());
            out.writeLong(id.getLeastSignificantBits());
        }
    }

    private static UUID first(List<File> candidates) {
        for (File f : candidates) {
            UUID id = WorldUids.read(f);
            if (id != null) {
                return id;
            }
        }
        return null;
    }

    static void run() throws IOException {
        File root = Files.createTempDirectory("world-uids").toFile();
        try {
            UUID overworld = UUID.randomUUID();
            UUID nether = UUID.randomUUID();
            UUID lobby = UUID.randomUUID();
            write(new File(root, "world/uid.dat"), overworld);
            write(new File(root, "world_nether/uid.dat"), nether);
            write(new File(root, "lobby/uid.dat"), lobby);

            check(overworld.equals(first(WorldUids.candidates(root, "world", "minecraft:overworld", false, "world", ""))),
                    "the overworld reads <level>/uid.dat");
            List<File> netherFiles =
                    WorldUids.candidates(root, "world", "minecraft:the_nether", false, "world", "world/dimensions/minecraft/the_nether");
            check(!netherFiles.contains(new File(new File(root, "world"), "uid.dat")),
                    "the nether never reads the overworld's uid.dat: " + netherFiles);
            check(nether.equals(first(netherFiles)), "the nether reads Spigot's <level>_nether/uid.dat");
            check(first(WorldUids.candidates(root, "world", "minecraft:the_end", false, "world", "")) == null,
                    "the end without its own uid.dat has none (the derived UUID), not the overworld's");
            check(first(WorldUids.candidates(root, "world", "minecraft:spawn", false, "world", "")) == null,
                    "a data pack dimension without its own uid.dat has none, not the overworld's");

            UUID spawn = UUID.randomUUID();
            write(new File(root, "world/dimensions/minecraft/spawn/uid.dat"), spawn);
            check(spawn.equals(first(WorldUids.candidates(root, "world", "minecraft:spawn", false, "world", ""))),
                    "a data pack dimension reads its folder in dimensions/");
            check(lobby.equals(first(WorldUids.candidates(root, "world", "minecraft:lobby", true, "lobby", ""))),
                    "an extra world reads its own folder");

            check(WorldUids.derived("minecraft:the_end").equals(WorldUids.derived("minecraft:the_end"))
                            && !WorldUids.derived("minecraft:the_end").equals(WorldUids.derived("minecraft:spawn")),
                    "derived UUIDs are stable and differ per key");
            File shortFile = new File(root, "short/uid.dat");
            shortFile.getParentFile().mkdirs();
            Files.write(shortFile.toPath(), new byte[3]);
            check(WorldUids.read(shortFile) == null, "a truncated uid.dat is ignored");

            WorldUids.reset();
            UUID unknown = WorldUids.of("selftest:nowhere", null);
            check(unknown.equals(WorldUids.derived("selftest:nowhere")) && WorldUids.known("selftest:nowhere") == null,
                    "without world info the derived UUID is answered and not kept");
        } finally {
            WorldUids.reset();
            try (var walk = Files.walk(root.toPath())) {
                walk.sorted(java.util.Comparator.reverseOrder()).forEach(p -> p.toFile().delete());
            }
        }
    }
}

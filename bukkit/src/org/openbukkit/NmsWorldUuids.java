// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import net.minecraft.SharedConstants;
import net.minecraft.core.UUIDUtil;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;

/** The UUID of a world a plugin asks for before its level exists (NMS mode: Mojang's NBT). */
public final class NmsWorldUuids {
    private NmsWorldUuids() {}

    /**
     * The UUID of the world of the dimension {@code key}: a loaded world's own, else the one in
     * Paper's {@code data/paper/metadata.dat} of its folder. A world without a folder is a new
     * one: it gets a random one there, which the server then creates it with.
     */
    public static UUID of(String key) {
        for (VWorld world : Layer.server.worlds) {
            if (world != null && world.dimensionKey().equals(key)) {
                return world.getUID();
            }
        }
        int colon = key.indexOf(':');
        Path folder = Layer.server
                .getLevelDirectory()
                .resolve("dimensions")
                .resolve(key.substring(0, colon))
                .resolve(key.substring(colon + 1));
        Path file = folder.resolve("data/paper/metadata.dat");
        UUID byKey = UUID.nameUUIDFromBytes(key.getBytes(StandardCharsets.UTF_8));
        try {
            if (Files.exists(file)) {
                int[] uuid = NbtIo.readCompressed(file, NbtAccounter.unlimitedHeap())
                        .getCompoundOrEmpty("data")
                        .getIntArray("uuid")
                        .orElse(new int[0]);
                return uuid.length == 4 ? UUIDUtil.uuidFromIntArray(uuid) : byKey;
            }
            if (Files.exists(folder)) {
                return byKey; // the server decides when it loads the world
            }
            UUID uuid = UUID.randomUUID();
            CompoundTag data = new CompoundTag();
            data.putIntArray("uuid", UUIDUtil.uuidToIntArray(uuid));
            CompoundTag root = new CompoundTag();
            root.putInt(
                    "DataVersion",
                    SharedConstants.getCurrentVersion().dataVersion().version());
            root.put("data", data);
            Files.createDirectories(file.getParent());
            NbtIo.writeCompressed(root, file);
            return uuid;
        } catch (IOException e) {
            Layer.server.getLogger().warning("World " + key + ": cannot use its UUID file " + file + ": " + e);
            return byKey;
        }
    }
}

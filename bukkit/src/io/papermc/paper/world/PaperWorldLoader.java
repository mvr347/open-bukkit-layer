// SPDX-License-Identifier: GPL-3.0-only
package io.papermc.paper.world;

import io.papermc.paper.world.saveddata.PaperLevelOverrides;
import io.papermc.paper.world.saveddata.PaperWorldPDC;
import java.util.UUID;
import net.minecraft.core.HolderLookup;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.levelgen.WorldGenSettings;
import net.minecraft.world.level.storage.LevelStorageSource;
import net.minecraft.world.level.storage.WritableLevelData;

/**
 * Paper's loader of the worlds of a server folder, as plugins that create worlds (Worlds) use
 * it: the data of a world before its level exists. Soulshale loads the worlds of its folder
 * itself (NMS mode only: its types are Mojang's).
 */
public record PaperWorldLoader(MinecraftServer server, String levelId) {
    public static PaperWorldLoader create(MinecraftServer server, String levelId) {
        return new PaperWorldLoader(server, levelId);
    }

    /**
     * The data of the world of {@code dimension} named {@code name}: the UUID Soulshale gives the
     * dimension's world, an empty persistent data container and the server's level data (a
     * hardcore flag the plugin sets stays on this view).
     */
    public static LoadedWorldData loadWorldData(MinecraftServer server, ResourceKey<Level> dimension, String name) {
        String key = dimension.identifier().toString();
        UUID uuid = org.openbukkit.NmsWorldUuids.of(key);
        return new LoadedWorldData(
                name,
                uuid,
                new PaperWorldPDC(new org.openbukkit.VPersistentData()),
                new PaperLevelOverrides(
                        (WritableLevelData) server.getWorldData().overworldData()));
    }

    /** Loads the worlds of the server folder: Soulshale loaded them before plugins enable. */
    public void loadInitialWorlds() {}

    /** The world generation settings a dimension's folder saved; null when it saved none. */
    public static WorldGenSettings loadWorldGenSettings(
            LevelStorageSource.LevelStorageAccess storage,
            HolderLookup.Provider registries,
            ResourceKey<Level> dimension) {
        return org.openbukkit.nms.PaperMembers.readExistingSavedData(
                        storage, dimension, registries, WorldGenSettings.TYPE)
                .result()
                .orElse(null);
    }

    /** A world's data before its level exists: its Bukkit name, UUID, persistent data and level data. */
    public record LoadedWorldData(
            String bukkitName, UUID uuid, PaperWorldPDC pdc, PaperLevelOverrides levelOverrides) {}
}

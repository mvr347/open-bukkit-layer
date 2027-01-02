// SPDX-License-Identifier: Apache-2.0
package org.openbukkit.nms;

import java.nio.file.Path;
import net.minecraft.core.HolderGetter;
import net.minecraft.world.level.saveddata.SavedData;
import net.minecraft.world.level.saveddata.SavedDataType;
import net.minecraft.world.level.storage.SavedDataStorage;

/**
 * Mojang's saved data store ({@code getDataStorage()} of the server and of a level) for plugins'
 * own types only: the game's ({@code minecraft:} map ids, raids, world border) are Soulshale's
 * files, which a second writer would overwrite. It is saved with its world, when that unloads and
 * when the layer stops ({@link Nms#saveData}).
 */
public final class PluginDataStorage extends SavedDataStorage {
    private final Path folder;

    PluginDataStorage(Path folder, HolderGetter.Provider registries) {
        super(folder, ShadowServer.LAZY_FIXER, registries);
        this.folder = folder;
    }

    /**
     * Writes what plugins changed since the last time.
     *
     * @param wait returns once it is written (the world unloads, the server stops)
     */
    void save(boolean wait) {
        try {
            if (wait) {
                saveAndJoin();
            } else {
                scheduleSave();
            }
        } catch (RuntimeException e) {
            Nms.host().log(NmsHost.ERROR, "Plugins' data in " + folder + " was not saved: " + e);
        }
    }

    private static void own(SavedDataType<?> type) {
        if ("minecraft".equals(type.id().getNamespace())) {
            throw new UnsupportedOperationException("the game's saved data " + type.id() + " is the server's own");
        }
    }

    @Override
    public <T extends SavedData> T computeIfAbsent(SavedDataType<T> type) {
        own(type);
        return super.computeIfAbsent(type);
    }

    @Override
    public <T extends SavedData> T get(SavedDataType<T> type) {
        own(type);
        return super.get(type);
    }

    @Override
    public <T extends SavedData> void set(SavedDataType<T> type, T data) {
        own(type);
        super.set(type, data);
    }
}

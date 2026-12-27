// SPDX-License-Identifier: Apache-2.0
package org.openbukkit.nms;

import com.mojang.serialization.Codec;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.datafix.DataFixTypes;
import net.minecraft.world.level.saveddata.SavedData;
import net.minecraft.world.level.saveddata.SavedDataType;

/** What a plugin keeps in {@code ServerLevel.getDataStorage()} is saved with its world and read again. */
final class SelfTestData {
    private SelfTestData() {}

    private static final class Counter extends SavedData {
        private int count;

        private Counter(int count) {
            this.count = count;
        }
    }

    private static final SavedDataType<Counter> TYPE = new SavedDataType<>(
            Identifier.parse("selftest:counter"),
            () -> new Counter(0),
            Codec.INT.xmap(Counter::new, c -> c.count),
            DataFixTypes.SAVED_DATA_COMMAND_STORAGE);

    private static Counter read(ServerLevel level) {
        return level.getDataStorage().computeIfAbsent(TYPE);
    }

    static void run(ServerLevel level) {
        String dimension = level.dimension().identifier().toString();
        Counter first = read(level);
        first.count = 7;
        first.setDirty();
        SelfTest.check(read(level) == first, "a level's saved data is one object");
        Nms.closeData(dimension);
        Counter again = read(level);
        SelfTest.check(again != first && again.count == 7, "a level's saved data survives an unload: " + again.count);
        again.count = 8;
        again.setDirty();
        Nms.saveAllData();
        Nms.closeData(dimension);
        SelfTest.check(read(level).count == 8, "a level's saved data is saved when the layer stops");
        ServerLevel nether = Nms.level("minecraft:the_nether");
        SelfTest.check(read(nether).count == 0, "each level has its own saved data");
        try {
            level.getDataStorage()
                    .get(new SavedDataType<>(
                            Identifier.parse("minecraft:counter"),
                            TYPE.constructor(),
                            TYPE.codec(),
                            TYPE.dataFixType()));
            throw new AssertionError("the game's saved data is the server's own");
        } catch (UnsupportedOperationException e) {
            // Soulshale writes it
        }
    }
}

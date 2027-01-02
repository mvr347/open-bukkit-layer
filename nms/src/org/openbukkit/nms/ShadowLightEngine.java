// SPDX-License-Identifier: Apache-2.0
package org.openbukkit.nms;

import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.server.level.ThreadedLevelLightEngine;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.chunk.DataLayer;
import net.minecraft.world.level.lighting.LayerLightEventListener;
import net.minecraft.world.level.lighting.LevelLightEngine;

/**
 * The light engine of a shadow level: it gives the light of Soulshale's loaded chunks (a plugin
 * builds chunk and light packets from it) and lights nothing itself, Soulshale does when blocks
 * change.
 */
public final class ShadowLightEngine extends ThreadedLevelLightEngine {
    private ShadowLevel level;
    private Layer sky;
    private Layer block;

    private ShadowLightEngine() {
        super(null, null, false, null, null);
        throw new AssertionError("allocated, never constructed");
    }

    static ShadowLightEngine create(ShadowLevel level) {
        ShadowLightEngine engine = Fields.allocate(ShadowLightEngine.class);
        engine.level = level;
        engine.sky = engine.new Layer(0);
        engine.block = engine.new Layer(1);
        Fields.set(engine, LevelLightEngine.class, "levelHeightAccessor", level);
        return engine;
    }

    /** A chunk's light as it was read, for the reads of its other sections right after. */
    private record Read(Thread thread, long chunk, long epoch, long nanos, byte[][][] light) {}

    private static final long FRESH_NANOS = 1_000_000;
    private volatile Read last;

    private byte[][][] light(int x, int z) {
        ChunkHost host = Nms.host().chunks();
        if (host == null || ShadowLevel.networkThread()) {
            return null;
        }
        long chunk = ChunkPos.pack(x, z);
        boolean owned = host.owned();
        Read read = last;
        if (read != null
                && read.thread == Thread.currentThread()
                && read.chunk == chunk
                // In a callback nothing changes the light between two host calls; elsewhere only time tells.
                && (owned ? read.epoch == host.epoch() : System.nanoTime() - read.nanos < FRESH_NANOS)) {
            return read.light;
        }
        byte[][][] light = host.light(level.dimensionName(), x, z);
        last = light == null
                ? null
                : new Read(Thread.currentThread(), chunk, owned ? host.epoch() : 0, System.nanoTime(), light);
        return light;
    }

    @Override
    public LayerLightEventListener getLayerListener(LightLayer layer) {
        return layer == LightLayer.SKY ? sky : block;
    }

    @Override
    public int getRawBrightness(BlockPos pos, int skyDampen) {
        return Math.max(block.getLightValue(pos), sky.getLightValue(pos) - skyDampen);
    }

    @Override
    public void checkBlock(BlockPos pos) {}

    @Override
    public void updateSectionStatus(SectionPos pos, boolean sectionEmpty) {}

    @Override
    public boolean hasLightWork() {
        return false;
    }

    @Override
    public void tryScheduleUpdate() {}

    public final class Layer implements LayerLightEventListener {
        private final int kind;

        Layer(int kind) {
            this.kind = kind;
        }

        private byte[] section(int x, int y, int z) {
            byte[][][] light = light(x, z);
            int i = y - level.getMinSectionY();
            return light == null || i < 0 || i >= light[kind].length ? null : light[kind][i];
        }

        @Override
        public DataLayer getDataLayerData(SectionPos pos) {
            byte[] data = section(pos.x(), pos.y(), pos.z());
            if (data == null) {
                return null;
            }
            for (byte b : data) {
                if (b != 0) {
                    return new DataLayer(data.clone());
                }
            }
            return new DataLayer();
        }

        @Override
        public int getLightValue(BlockPos pos) {
            ChunkHost host = Nms.host().chunks();
            return host == null || ShadowLevel.networkThread()
                    ? 0
                    : host.lightAt(level.dimensionName(), pos.getX(), pos.getY(), pos.getZ(), kind == 0);
        }

        @Override
        public void checkBlock(BlockPos pos) {}

        @Override
        public boolean hasLightWork() {
            return false;
        }

        @Override
        public int runLightUpdates() {
            return 0;
        }

        @Override
        public void updateSectionStatus(SectionPos pos, boolean sectionEmpty) {}

        @Override
        public void setLightEnabled(ChunkPos pos, boolean enable) {}

        @Override
        public void propagateLightSources(ChunkPos pos) {}
    }
}

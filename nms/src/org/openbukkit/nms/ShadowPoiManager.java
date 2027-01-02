// SPDX-License-Identifier: Apache-2.0
package org.openbukkit.nms;

import java.util.Optional;
import java.util.function.Predicate;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.entity.ai.village.poi.PoiManager;
import net.minecraft.world.entity.ai.village.poi.PoiRecord;
import net.minecraft.world.entity.ai.village.poi.PoiType;
import net.minecraft.world.entity.ai.village.poi.PoiTypes;

/**
 * The points of interest of a shadow level: Soulshale's follow its blocks however they are written,
 * so a plugin that keeps them itself beside a section it writes has nothing to do. What is at a
 * position is told by its block.
 */
public final class ShadowPoiManager extends PoiManager {
    private ShadowLevel level;

    private ShadowPoiManager() {
        super(null, null, null, false, null, null);
        throw new AssertionError("allocated, never constructed");
    }

    static ShadowPoiManager create(ShadowLevel level) {
        ShadowPoiManager manager = Fields.allocate(ShadowPoiManager.class);
        manager.level = level;
        return manager;
    }

    /** Null, as for a point that is there already. */
    @Override
    public PoiRecord add(BlockPos pos, Holder<PoiType> type) {
        return null;
    }

    @Override
    public void remove(BlockPos pos) {}

    @Override
    public Optional<Holder<PoiType>> getType(BlockPos pos) {
        return PoiTypes.forState(level.getBlockState(pos));
    }

    @Override
    public boolean exists(BlockPos pos, Predicate<Holder<PoiType>> predicate) {
        return getType(pos).filter(predicate).isPresent();
    }

    @Override
    public boolean existsAtPosition(ResourceKey<PoiType> type, BlockPos pos) {
        return exists(pos, t -> t.is(type));
    }
}

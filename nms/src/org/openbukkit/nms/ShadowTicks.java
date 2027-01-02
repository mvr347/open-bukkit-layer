// SPDX-License-Identifier: Apache-2.0
package org.openbukkit.nms;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.ticks.LevelTicks;
import net.minecraft.world.ticks.ScheduledTick;

/**
 * The scheduled ticks of a shadow level: a tick Mojang's code asks for (a repeater placed beside
 * power, {@code DiodeBlock.setPlacedBy}) runs in Soulshale's world when it is due, if the block is
 * still there. Soulshale's own ticks are not listed.
 */
public final class ShadowTicks<T> extends LevelTicks<T> {
    private final ShadowLevel level;
    private final boolean fluid;

    ShadowTicks(ShadowLevel level, boolean fluid) {
        super(chunk -> true);
        this.level = level;
        this.fluid = fluid;
    }

    @Override
    public void schedule(ScheduledTick<T> tick) {
        ChunkHost host = Nms.host().chunks();
        if (host == null) {
            return;
        }
        BlockPos pos = tick.pos().immutable();
        host.tickLater(
                level.dimensionName(),
                pos.getX(),
                pos.getY(),
                pos.getZ(),
                fluid,
                tick.triggerTick() - level.getGameTime(),
                () -> fluid
                        ? level.getFluidState(pos).is((Fluid) tick.type())
                        : level.getBlockState(pos).is((Block) tick.type()));
    }
}

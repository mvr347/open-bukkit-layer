// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit.compat.fawe;

import com.fastasyncworldedit.core.extent.processor.lighting.RelightMode;
import com.fastasyncworldedit.core.extent.processor.lighting.Relighter;
import com.fastasyncworldedit.core.extent.processor.lighting.RelighterFactory;
import com.fastasyncworldedit.core.queue.IQueueExtent;
import com.sk89q.worldedit.world.World;

/** Hands FAWE the no-op relighter; a named class so FAWE's startup log shows a real class name. */
final class ServerRelighterFactory implements RelighterFactory {
    static final ServerRelighterFactory INSTANCE = new ServerRelighterFactory();

    private ServerRelighterFactory() {}

    @Override
    public Relighter createRelighter(RelightMode mode, World world, IQueueExtent<?> queue) {
        return ServerRelighter.INSTANCE;
    }
}

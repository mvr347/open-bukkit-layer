// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import org.openbukkit.jvm.Native;
import org.openbukkit.nms.EditHost;

/** {@link EditHost} on the callback contexts of {@link Ctx}. */
abstract class NmsEdits implements EditHost {
    @Override
    public boolean owned() {
        return Ctx.mine();
    }

    @Override
    public long epoch() {
        return Native.epoch;
    }

    @Override
    public void defer(Runnable flush) {
        Ctx.defer(flush);
    }

    @Override
    public void atEnd(Runnable end) {
        Ctx.atEnd(end);
    }
}

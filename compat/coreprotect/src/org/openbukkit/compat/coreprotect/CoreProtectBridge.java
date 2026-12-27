// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit.compat.coreprotect;

import net.coreprotect.CoreProtect;
import net.coreprotect.CoreProtectAPI;
import org.bukkit.Material;
import org.bukkit.block.BlockState;
import org.bukkit.block.ShulkerBox;
import org.bukkit.block.data.Bisected;
import org.bukkit.block.data.type.Door;
import org.bukkit.inventory.BlockInventoryHolder;
import org.bukkit.plugin.Plugin;
import org.openbukkit.BulkEdits;

/**
 * CoreProtect records what native plugins change in bulk, started by the layer when CoreProtect is
 * enabled: through its API, the old block as removed and the new one as placed, by the player the
 * plugin names or by {@code #<plugin id>}. The API takes no contents of containers and no text of
 * signs, so those are not recorded; what it reads from the block itself (shulker boxes, banners,
 * heads, spawners, command blocks) is.
 */
public final class CoreProtectBridge {
    private CoreProtectBridge() {}

    /** CoreProtect is enabled. */
    public static void enable(Plugin coreProtect) {
        CoreProtectAPI api = ((CoreProtect) coreProtect).getAPI();
        if (api != null) {
            BulkEdits.listen(edit -> record(api, edit));
        }
    }

    /** CoreProtect is disabled: it gets what is left before. */
    public static void disable(Plugin coreProtect) {
        BulkEdits.stop();
    }

    private static void record(CoreProtectAPI api, BulkEdits.Edit edit) {
        if (!api.isEnabled()) {
            return;
        }
        String user = edit.playerName() != null ? edit.playerName() : "#" + edit.plugin();
        edit.forEach(change -> {
            if (keepsItems(change)) {
                return;
            }
            BlockState before = removed(edit, change);
            if (before != null) {
                api.logRemoval(user, before);
            }
            BlockState after = change.after();
            if (!after.getType().isAir()) {
                api.logPlacement(user, after);
            }
        });
    }

    /**
     * A container that only turns keeps its items, and a rollback would empty it: CoreProtect clears what
     * it takes back as placed and has no contents to put in, except those of shulker boxes.
     */
    private static boolean keepsItems(BulkEdits.Change change) {
        BlockState before = change.before();
        return before instanceof BlockInventoryHolder
                && !(before instanceof ShulkerBox)
                && before.getType() == change.after().getType();
    }

    /**
     * What is recorded as removed, null for nothing. CoreProtect records two blocks high doors and
     * plants by their lower half, which it looks up in the world: that is gone by now.
     */
    private static BlockState removed(BulkEdits.Edit edit, BulkEdits.Change change) {
        BlockState before = change.before();
        if (before.getType().isAir()) {
            return null;
        }
        if (!(before.getBlockData() instanceof Bisected half)
                || half.getHalf() != Bisected.Half.TOP
                || !(half instanceof Door || tallPlant(before.getType()))) {
            return before;
        }
        BlockState lower = edit.before(change.x(), change.y() - 1, change.z());
        // A lower half that changed as well is recorded as its own change.
        return lower == null
                        || lower.getType() != before.getType()
                        || ((Bisected) lower.getBlockData()).getHalf() != Bisected.Half.BOTTOM
                        || !lower.getBlockData()
                                .equals(edit.after(change.x(), change.y() - 1, change.z())
                                        .getBlockData())
                ? null
                : lower;
    }

    private static boolean tallPlant(Material type) {
        return switch (type) {
            case SUNFLOWER, LILAC, ROSE_BUSH, PEONY, TALL_GRASS, LARGE_FERN -> true;
            default -> false;
        };
    }
}

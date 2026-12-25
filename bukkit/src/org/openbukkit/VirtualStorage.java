// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.JAVA_INT;

import java.io.IOException;
import java.lang.ref.ReferenceQueue;
import java.lang.ref.WeakReference;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiPredicate;
import org.openbukkit.abi.SoulCore;
import org.openbukkit.abi.SoulInventories;
import org.openbukkit.abi.SoulMenuStorage;
import org.openbukkit.jvm.Native;

/**
 * The storage of block inventories whose block is gone: a plugin's menu of one stays open, and what
 * is in it then belongs to the inventory, as on Paper. It lives until the plugin forgets the
 * inventory, with everything in it. Also hands out what older versions saved for players who had put
 * something into such an inventory.
 */
final class VirtualStorage {
    record Block(long world, int x, int y, int z, int identity) {}

    private final Map<Block, WeakReference<VCustomInventory>> blocks =
            java.util.Collections.synchronizedMap(new java.util.WeakHashMap<>());
    private final ReferenceQueue<VCustomInventory> collected = new ReferenceQueue<>();
    private final Set<Lease> leases = ConcurrentHashMap.newKeySet();
    private VScheduler.Task sweep;

    private static final class Lease extends WeakReference<VCustomInventory> {
        final long handle;
        final Block block;

        Lease(VCustomInventory storage, long handle, ReferenceQueue<VCustomInventory> queue) {
            super(storage, queue);
            this.handle = handle;
            block = storage.block;
        }
    }

    synchronized VCustomInventory reserve(Block key, VBlockInventory owner) {
        var old = blocks.get(key);
        var storage = old == null ? null : old.get();
        if (storage == null) {
            storage = VCustomInventory.create(owner.type, owner.contentsSize(), null, null);
            storage.block = key;
            blocks.remove(key);
            blocks.put(key, new WeakReference<>(storage));
        }
        return storage;
    }

    /** Keeps the server's container {@code handle} of {@code storage} until the plugin forgets it. */
    synchronized void retain(VCustomInventory storage, long handle) {
        leases.add(new Lease(storage, handle, collected));
        if (sweep == null) sweep = Layer.server.scheduler.sync(null, this::collect, 40, 40, VScheduler.GLOBAL);
    }

    private synchronized void collect() {
        while (collected.poll() instanceof Lease lease) {
            SoulInventories.release_container(Native.plugin, lease.handle);
            leases.remove(lease);
            blocks.computeIfPresent(lease.block, (key, value) -> value.get() == null ? null : value);
        }
        if (leases.isEmpty() && sweep != null) {
            sweep.cancel();
            sweep = null;
        }
    }

    private static final class RetryAfterSave extends RuntimeException {
        private static final long serialVersionUID = 1L;
    }

    private static boolean give(UUID player, String item, UUID receipt) {
        long stack = Api.stack(item);
        if (stack == SoulCore.ITEM_STACK_EMPTY) throw new IllegalStateException("Unreadable saved deposit " + receipt);
        try {
            var s = Native.scratch();
            var out = s.alloc(4);
            int status = SoulMenuStorage.restore_saved(Ctx.current(), s.uuid(player), stack, s.uuid(receipt), out);
            if (status == SoulCore.STATUS_DENIED) throw new RetryAfterSave();
            Ctx.check(status, "restore saved deposit " + receipt);
            return out.get(JAVA_INT, 0) != 0;
        } finally {
            Api.release(stack);
        }
    }

    private static Path directory(UUID player) {
        return Path.of(System.getProperty("openbukkit.jvm.dir"), "menu-returns", player.toString());
    }

    /** Main thread only. Resolve the last receipt before allowing another to replace it. */
    static void deliver(Path folder, BiPredicate<UUID, String> give) throws IOException {
        Path active = null;
        var pending = new java.util.ArrayList<Path>();
        try (var files = Files.newDirectoryStream(folder)) {
            for (Path file : files) {
                String name = file.getFileName().toString();
                if (name.endsWith(".returning")) {
                    if (active != null) throw new IOException("Multiple active returns in " + folder);
                    active = file;
                } else if (name.endsWith(".pending")) {
                    pending.add(file);
                } else if (name.endsWith(".claimed")) {
                    Native.log(SoulCore.LOG_LEVEL_ERROR, "Legacy deposit without receipt, check manually: " + file);
                }
            }
        }
        if (active != null) {
            String name = active.getFileName().toString();
            UUID receipt = UUID.fromString(name.substring(0, name.length() - ".returning".length()));
            settle(active, receipt, give);
        }
        for (Path file : pending) {
            UUID receipt = UUID.randomUUID();
            Path claim = Files.move(file, folder.resolve(receipt + ".returning"), StandardCopyOption.ATOMIC_MOVE);
            settle(claim, receipt, give);
        }
    }

    private static void settle(Path claim, UUID receipt, BiPredicate<UUID, String> give) throws IOException {
        // Only a definite "no room" permits requeueing. An interrupted call keeps its ID.
        if (give.test(receipt, Files.readString(claim))) Files.delete(claim);
        else Files.move(claim, claim.resolveSibling(receipt + ".pending"), StandardCopyOption.ATOMIC_MOVE);
    }

    static void joined(UUID player) {
        if (!SoulMenuStorage.available()) return;
        Path folder = directory(player);
        if (!Files.isDirectory(folder)) return;
        VPlayer session = Layer.server.players.get(player);
        if (session != null) Layer.server.scheduler.onMain(() -> deliverOnline(folder, player, session, 1));
    }

    private static void deliverOnline(Path folder, UUID player, VPlayer session, int delay) {
        if (Layer.server.players.get(player) != session) return;
        try {
            if (SoulMenuStorage.hostMinor() < 1) throw new IOException("Saved deposits require menu_storage 1.1");
            deliver(folder, (receipt, stack) -> give(player, stack, receipt));
        } catch (RetryAfterSave retry) {
            // Leave the active receipt in place until the joint save has finished.
            Layer.server.scheduler.sync(
                    null,
                    () -> deliverOnline(folder, player, session, Math.min(40, delay * 2)),
                    delay,
                    0,
                    VScheduler.GLOBAL);
        } catch (IOException | RuntimeException ex) {
            Native.log(SoulCore.LOG_LEVEL_ERROR, "Delivering virtual inventory: " + ex);
        }
    }
}

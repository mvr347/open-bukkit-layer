// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit.examples.otherworlds;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.function.BiConsumer;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.World;
import org.bukkit.WorldCreator;
import org.bukkit.WorldType;
import org.bukkit.plugin.Plugin;

/**
 * {@code World.getChunkAtAsync} in a world of its own: one load after the other faster than one per
 * tick, more at once than the server holds for a plugin, without generating, with a plugin ticket
 * taken in the callback, and with loads open while the world unloads.
 */
final class ChunkLoadChecks {
    private static final int CHAIN = 40;
    private static final int SIDE = 36;
    private static final int OPEN = 300;

    private final Plugin plugin;
    private final BiConsumer<String, Boolean> check;
    private final World world;

    ChunkLoadChecks(Plugin plugin, BiConsumer<String, Boolean> check) {
        this.plugin = plugin;
        this.check = check;
        this.world = new WorldCreator("maker_loads").type(WorldType.FLAT).createWorld();
    }

    CompletableFuture<Void> run() {
        int start = Bukkit.getCurrentTick();
        return chain(0).thenCompose(ok -> {
                    int ticks = Bukkit.getCurrentTick() - start;
                    check.accept("loads one after the other, each loaded on the main thread", ok);
                    check.accept(CHAIN + " loads one after the other in " + ticks + " ticks", ticks < CHAIN);
                    return many();
                })
                .thenCompose(loaded -> {
                    check.accept(loaded + " loads at once", loaded == SIDE * SIDE);
                    return world.getChunkAtAsync(-3000, 0, false);
                })
                .thenCompose(chunk -> {
                    check.accept("no chunk without generating", chunk == null);
                    return world.getChunkAtAsync(1000, 0, false);
                })
                .thenCompose(chunk -> {
                    check.accept("a generated chunk without generating", there(chunk));
                    return world.getChunkAtAsync(3000, 0);
                })
                .thenCompose(chunk -> {
                    check.accept("ticket taken in the callback", chunk.addPluginChunkTicket(plugin));
                    return unloaded(1200);
                })
                .thenCompose(gone -> {
                    check.accept("loaded chunks unload again", gone);
                    check.accept("the chunk with the ticket stays", world.isChunkLoaded(3000, 0));
                    return unloadWorld();
                })
                .thenAccept(ended -> check.accept("loads end with their world", ended));
    }

    private static boolean there(Chunk chunk) {
        return chunk != null && Bukkit.isPrimaryThread() && chunk.getWorld().isChunkLoaded(chunk.getX(), chunk.getZ());
    }

    private CompletableFuture<Boolean> chain(int i) {
        return world.getChunkAtAsync(1000 + i, 0)
                .thenCompose(chunk -> !there(chunk) || i + 1 == CHAIN
                        ? CompletableFuture.completedFuture(there(chunk))
                        : chain(i + 1));
    }

    private CompletableFuture<Integer> many() {
        int[] loaded = {0};
        List<CompletableFuture<?>> all = new ArrayList<>();
        for (int i = 0; i < SIDE * SIDE; i++) {
            all.add(world.getChunkAtAsync(2000 + i % SIDE, i / SIDE).thenAccept(chunk -> {
                if (there(chunk)) loaded[0]++;
            }));
        }
        return CompletableFuture.allOf(all.toArray(CompletableFuture[]::new)).thenApply(v -> loaded[0]);
    }

    /** Whether the chunks the loads let go of unload within some ticks. */
    private CompletableFuture<Boolean> unloaded(int ticks) {
        var result = new CompletableFuture<Boolean>();
        int until = Bukkit.getCurrentTick() + ticks;
        Bukkit.getScheduler()
                .runTaskTimer(
                        plugin,
                        task -> {
                            boolean gone = !world.isChunkLoaded(1000, 0) && !world.isChunkLoaded(2000, 0);
                            if (gone || Bukkit.getCurrentTick() > until) {
                                task.cancel();
                                result.complete(gone);
                            }
                        },
                        1,
                        1);
        return result;
    }

    private CompletableFuture<Boolean> unloadWorld() {
        int[] ended = {0};
        for (int i = 0; i < OPEN; i++) {
            world.getChunkAtAsync(4000 + i, 0).whenComplete((chunk, error) -> {
                if (error != null || there(chunk)) ended[0]++;
            });
        }
        var result = new CompletableFuture<Boolean>();
        // Some are loaded by then, others under way.
        Bukkit.getScheduler().runTaskLater(plugin, () -> unload(result, ended), 2);
        return result;
    }

    private void unload(CompletableFuture<Boolean> result, int[] ended) {
        int before = ended[0];
        check.accept("unload the world with " + (OPEN - before) + " loads open", Bukkit.unloadWorld(world, true));
        Bukkit.getScheduler().runTaskLater(plugin, () -> result.complete(ended[0] == OPEN), 20);
    }

    /** Leaves loads open for a disabled plugin and a server that stops. */
    static void leaveOpen(Plugin plugin) {
        World world = Bukkit.getWorlds().getFirst();
        for (int i = 0; i < OPEN; i++) {
            world.getChunkAtAsync(5000 + i * 3, 0).thenAccept(chunk -> {
                if (!there(chunk)) plugin.getLogger().severe("FAILED: a load without its chunk");
            });
        }
        Bukkit.getPluginManager().disablePlugin(plugin);
    }
}

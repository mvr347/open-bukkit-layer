// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.JAVA_LONG;

import java.lang.foreign.MemorySegment;
import java.util.ArrayList;
import java.util.List;
import org.bukkit.NamespacedKey;
import org.bukkit.Server;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemCraftResult;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.Recipe;
import org.openbukkit.abi.SoulCore;
import org.openbukkit.abi.SoulRecipes;
import org.openbukkit.abi.SoulServer;
import org.openbukkit.jvm.Native;

/**
 * Server methods of #692 (server 1.4, recipes 1.2): the player limit, pause when empty and the
 * respawn world set at run time, reloading the data packs' resources, whether worlds tick, and
 * crafting a grid without a menu with the server's recipes.
 */
interface VServerPaper extends Server {
    /** {@code pause-when-empty-seconds} as a plugin set it; -1 before (then server.properties' value). */
    java.util.concurrent.atomic.AtomicInteger PAUSE_WHEN_EMPTY = new java.util.concurrent.atomic.AtomicInteger(-1);

    /**
     * Paper's restart: the server saves, stops and exits with its restart exit code (as
     * {@code /soulshale restart 0}), so the start script or container starts it again.
     */
    @Override
    default void restart() {
        var s = Native.scratch();
        int status = SoulServer.schedule_restart(Native.plugin, 0, s.str(""));
        // Blocked by the operator (commands.blocked): the server's console says so.
        if (status != SoulCore.STATUS_DENIED) Ctx.check(status, "Server.restart");
    }

    /**
     * Registers the permissions again: clears them, adds those of the server's permissions file,
     * every plugin's declared ones, Bukkit's own and Minecraft's, then recalculates the players' and the console's.
     */
    @Override
    default void reloadPermissions() {
        org.bukkit.plugin.PluginManager pm = getPluginManager();
        pm.clearPermissions();
        boolean first = CustomPermissions.beforePlugins();
        if (first) CustomPermissions.load();
        for (org.bukkit.plugin.Plugin plugin : pm.getPlugins()) {
            for (org.bukkit.permissions.Permission perm : plugin.getPluginMeta().getPermissions()) {
                try {
                    pm.addPermission(perm);
                } catch (IllegalArgumentException e) {
                    getLogger()
                            .warning("Plugin " + plugin.getDescription().getFullName()
                                    + " tried to register permission '" + perm.getName()
                                    + "' but it's already registered");
                }
            }
        }
        if (!first) CustomPermissions.load();
        org.bukkit.util.permissions.DefaultPermissions.registerCorePermissions();
        VanillaPermissions.register();
        for (Player p : getOnlinePlayers()) {
            p.recalculatePermissions();
        }
        getConsoleSender().recalculatePermissions();
    }

    @Override
    default void setMaxPlayers(int maxPlayers) {
        if (maxPlayers < 0) {
            throw new IllegalArgumentException("Max players must not be negative");
        }
        if (Api.setting(SoulServer.SERVER_SETTING_MAX_PLAYERS, maxPlayers, "Server.setMaxPlayers")) {
            return;
        }
        NativeProps.server("Server.setMaxPlayers");
        Ctx.check(SoulServer.set_max_players(Native.plugin, maxPlayers), "Server.setMaxPlayers");
    }

    /** The server's own number (server 1.16): also what a native plugin set. */
    @Override
    default int getPauseWhenEmptyTime() {
        if (SoulServer.hostMinor() >= 16) {
            MemorySegment out = Native.scratch().alloc(4);
            Ctx.check(SoulServer.pause_when_empty(Native.plugin, out), "Server.getPauseWhenEmptyTime");
            return out.get(java.lang.foreign.ValueLayout.JAVA_INT, 0);
        }
        int set = PAUSE_WHEN_EMPTY.get();
        if (set >= 0) return set;
        try {
            return Integer.parseInt(((VServer) this).property("pause-when-empty-seconds", "60"));
        } catch (NumberFormatException e) {
            return 60;
        }
    }

    @Override
    default void setPauseWhenEmptyTime(int seconds) {
        NativeProps.server("Server.setPauseWhenEmptyTime");
        Ctx.check(SoulServer.set_pause_when_empty(Native.plugin, seconds), "Server.setPauseWhenEmptyTime");
        PAUSE_WHEN_EMPTY.set(seconds);
    }

    @Override
    default void setRespawnWorld(World world) {
        VEntityKinds.notNull(world, "world");
        if (!(world instanceof VWorld w)) throw new IllegalArgumentException("Invalid respawn world");
        int id = w.id;
        if (Layer.server.world(id) != world) throw new IllegalStateException("Respawn world not loaded");
        var out = Native.scratch().alloc(SoulCore.Location.SIZE);
        Ctx.check(org.openbukkit.abi.SoulWorlds.spawn(Ctx.current(), Api.world(id), out), "Server.setRespawnWorld");
        var at = Events.location(out, 0);
        WorldSystemEvents.respawnWorldChange = true;
        try {
            VanillaDispatch.apply(
                    id,
                    "setworldspawn " + at.getBlockX() + " " + at.getBlockY() + " " + at.getBlockZ() + " " + at.getYaw()
                            + " " + at.getPitch(),
                    "Server.setRespawnWorld");
        } finally {
            WorldSystemEvents.respawnWorldChange = false;
        }
    }

    /** {@code reloadResources} with the selected data packs: recipes, advancements, tags and loot again. */
    @Override
    default void updateResources() {
        NativeProps.server("Server.updateResources");
        Ctx.check(SoulServer.update_resources(Native.plugin), "Server.updateResources");
    }

    /** Whether the worlds are ticking: plugin code runs in an event a world's tick fired. */
    @Override
    default boolean isTickingWorlds() {
        return Ctx.mine() && Events.depth > 0;
    }

    // ----- Crafting without a menu

    /** The stack handles of a 3×3 grid (null and air are empty). */
    private static long[] handles(ItemStack[] matrix) {
        long[] out = new long[matrix.length];
        for (int i = 0; i < matrix.length; i++) {
            ItemStack item = matrix[i];
            out[i] = item == null || item.isEmpty() ? SoulCore.ITEM_STACK_EMPTY : Api.stack(VItemStack.snbt(item));
        }
        return out;
    }

    private static MemorySegment items(Native.Scratch s, long[] handles) {
        MemorySegment data = s.alloc(8L * handles.length);
        for (int i = 0; i < handles.length; i++) {
            data.setAtIndex(JAVA_LONG, i, handles[i]);
        }
        return s.items(data, handles.length);
    }

    private static void check(ItemStack[] matrix, World world) {
        VEntityKinds.notNull(world, "world");
        VEntityKinds.notNull(matrix, "craftingMatrix");
        if (matrix.length != 9) {
            throw new IllegalArgumentException("craftingMatrix must contain 9 items");
        }
    }

    /** The result and the grid after the craft; the grid unchanged and air when no recipe matches. */
    private static ItemCraftResult craft(ItemStack[] matrix, World world) {
        check(matrix, world);
        NativeProps.recipes("Server.craftItemResult");
        long[] grid = handles(matrix);
        List<Long> out = new ArrayList<>();
        try {
            var s = Native.scratch();
            MemorySegment items = items(s, grid);
            MemorySegment handle = s.world(Api.handle(((VWorld) world).id));
            Ctx.check(
                    Native.forEach(
                            sink -> SoulRecipes.craft(Ctx.current(), handle, items, sink),
                            item -> out.add(item.reinterpret(8).get(JAVA_LONG, 0))),
                    "Server.craftItemResult");
        } finally {
            for (long h : grid) {
                Api.release(h);
            }
        }
        if (out.isEmpty()) {
            return new Crafted(ItemStack.empty(), matrix.clone(), List.of());
        }
        ItemStack result = VItemStack.fromSnbt(Api.take(out.getFirst()));
        for (int i = 0; i < matrix.length; i++) {
            long h = i + 1 < out.size() ? out.get(i + 1) : SoulCore.ITEM_STACK_EMPTY;
            String snbt = Api.take(h);
            matrix[i] = snbt.isEmpty() ? ItemStack.empty() : VItemStack.fromSnbt(snbt);
        }
        return new Crafted(result, matrix.clone(), List.of());
    }

    record Crafted(ItemStack result, ItemStack[] matrix, List<ItemStack> overflow) implements ItemCraftResult {
        @Override
        public ItemStack getResult() {
            return result;
        }

        @Override
        public ItemStack[] getResultingMatrix() {
            return matrix;
        }

        @Override
        public List<ItemStack> getOverflowItems() {
            return overflow;
        }
    }

    @Override
    default ItemCraftResult craftItemResult(ItemStack[] craftingMatrix, World world) {
        return craft(craftingMatrix, world);
    }

    /** As without a player: the player's recipe book and crafting events do not take part. */
    @Override
    default ItemCraftResult craftItemResult(ItemStack[] craftingMatrix, World world, Player player) {
        return craft(craftingMatrix, world);
    }

    @Override
    default Recipe getCraftingRecipe(ItemStack[] craftingMatrix, World world) {
        check(craftingMatrix, world);
        NativeProps.recipes("Server.getCraftingRecipe");
        long[] grid = handles(craftingMatrix);
        String id;
        try {
            var s = Native.scratch();
            MemorySegment items = items(s, grid);
            MemorySegment handle = s.world(Api.handle(((VWorld) world).id));
            int[] status = {0};
            id = Native.readString(buf -> status[0] = SoulRecipes.craft_recipe(Ctx.current(), handle, items, buf));
            if (id == null) {
                Ctx.check(status[0], "Server.getCraftingRecipe");
            }
        } finally {
            for (long h : grid) {
                Api.release(h);
            }
        }
        return id == null || id.isEmpty() ? null : getRecipe(NamespacedKey.fromString(id));
    }
}

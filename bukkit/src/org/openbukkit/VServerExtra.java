// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.JAVA_DOUBLE;
import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;

import java.lang.foreign.MemorySegment;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.bukkit.Keyed;
import org.bukkit.NamespacedKey;
import org.bukkit.Server;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.Recipe;
import org.openbukkit.abi.*;
import org.openbukkit.jvm.Native;

/**
 * Server methods that need none of {@link VServer}'s state: tick statistics from the server,
 * its recipes ({@link VRecipes}) and advancements ({@link VAdvancements}).
 */
public abstract class VServerExtra implements Server, VServerPaper {
    /** The recipes plugins added, as they added them. */
    private final Map<NamespacedKey, Recipe> recipes = new LinkedHashMap<>();

    protected VServerExtra() {}

    /** The server's tick statistics ({@code SoulServer.ServerStats}). */
    static MemorySegment stats() {
        var s = Native.scratch();
        MemorySegment out = s.alloc(SoulServer.ServerStats.SIZE);
        out.set(JAVA_INT, SoulServer.ServerStats.size, (int) SoulServer.ServerStats.SIZE);
        Ctx.check(SoulServer.stats(Native.plugin, out), "server statistics");
        return out;
    }

    /** Ticks per second; the server measures the last 100 ticks, so all three averages are that value. */
    @Override
    public double[] getTPS() {
        double tps = stats().get(JAVA_DOUBLE, SoulServer.ServerStats.tps);
        return new double[] {tps, tps, tps};
    }

    @Override
    public double getAverageTickTime() {
        return stats().get(JAVA_DOUBLE, SoulServer.ServerStats.mspt);
    }

    /** The last 100 tick times in nanoseconds; entry {@code tick % 100} is that tick's, as in Paper. */
    @Override
    public long[] getTickTimes() {
        Native.scratch();
        long[] out = new long[100];
        int[] n = {0};
        int status = Native.forEach(sink -> SoulServer.tick_times(Native.plugin, sink), item -> {
            if (n[0] < out.length) {
                out[n[0]++] = item.reinterpret(8).get(JAVA_LONG, 0);
            }
        });
        Ctx.check(status, "Server.getTickTimes");
        if (n[0] != out.length) throw new IllegalStateException("Incomplete tick history");
        return out;
    }

    private final org.bukkit.craftbukkit.metadata.EntityMetadataStore entityMetadata =
            new org.bukkit.craftbukkit.metadata.EntityMetadataStore();

    /** CraftBukkit's store of entity metadata (Citizens). */
    public org.bukkit.craftbukkit.metadata.EntityMetadataStore getEntityMetadata() {
        return entityMetadata;
    }

    /** The server's command map as CraftBukkit's older builds typed it. */
    @Override
    public abstract org.bukkit.command.SimpleCommandMap getCommandMap();

    /** CraftBukkit's {@code syncCommands} (PlugManX after loading a plugin): every online player gets its command tree again. */
    @Impl.Mirrored
    public void syncCommands() {
        Commands.updateAll();
    }

    static boolean serverFlag(int flag) {
        return SoulServer.hostMinor() >= 7 && (VTickManager.state() & flag) != 0;
    }

    @Override
    public boolean isPaused() {
        return serverFlag(SoulServer.TICK_FLAG_PAUSED);
    }

    // ----- Recipes (VRecipes): the server's recipe manager; the recipes plugins added come back as they added them.

    @Override
    public synchronized boolean addRecipe(Recipe recipe) {
        PaperRefusals.RECIPE_ADD.check();
        if (!(recipe instanceof Keyed keyed) || recipes.containsKey(keyed.getKey())) {
            return false;
        }
        if (!VRecipes.available()) return false;
        try {
            if (!VRecipes.add(recipe)) return false;
        } catch (VRecipes.Unsupported e) {
            Native.log(SoulCore.LOG_LEVEL_WARN, "Recipe " + keyed.getKey() + " rejected: " + e.getMessage());
            return false;
        }
        recipes.put(keyed.getKey(), recipe);
        return true;
    }

    @Override
    public synchronized boolean addRecipes(Iterable<Recipe> list) {
        PaperRefusals.RECIPES_ADD.check();
        boolean all = true;
        for (Recipe r : list) {
            all &= addRecipe(r);
        }
        return all;
    }

    @Override
    public synchronized Recipe getRecipe(NamespacedKey key) {
        if (key == null) {
            throw new IllegalArgumentException("NamespacedKey cannot be null");
        }
        Recipe added = recipes.get(key);
        return added != null ? added : VRecipes.get(key);
    }

    @Override
    public synchronized boolean hasRecipe(NamespacedKey key) {
        return key != null && (recipes.containsKey(key) || VRecipes.has(key));
    }

    @Override
    public synchronized boolean removeRecipe(NamespacedKey key) {
        if (key == null) {
            throw new IllegalArgumentException("NamespacedKey cannot be null");
        }
        if (!VRecipes.remove(key)) return false;
        recipes.remove(key);
        return true;
    }

    @Override
    public synchronized boolean removeRecipes(Iterable<NamespacedKey> keys) {
        boolean all = true;
        for (NamespacedKey k : keys) {
            all &= removeRecipe(k);
        }
        return all;
    }

    @Override
    @SuppressWarnings("deprecation")
    public synchronized List<Recipe> getRecipesFor(ItemStack result) {
        if (result == null) {
            throw new IllegalArgumentException("ItemStack cannot be null");
        }
        List<Recipe> out = new ArrayList<>();
        Iterator<Recipe> it = recipeIterator();
        while (it.hasNext()) {
            Recipe r = it.next();
            ItemStack made = r.getResult();
            if (made != null
                    && made.getType() == result.getType()
                    && (result.getDurability() == -1 || result.getDurability() == made.getDurability())) {
                out.add(r);
            }
        }
        return out;
    }

    /** Every recipe of the server (special recipes without a Bukkit class left out), read as the iterator goes. */
    @Override
    public synchronized Iterator<Recipe> recipeIterator() {
        List<String> all = new ArrayList<>();
        recipes.keySet().forEach(k -> all.add(k.toString()));
        for (String id : VRecipes.ids()) {
            NamespacedKey k = NamespacedKey.fromString(id);
            if (k != null && !recipes.containsKey(k)) all.add(id);
        }
        Iterator<String> ids = all.iterator();
        return new Iterator<>() {
            private Recipe next;
            private Recipe last;

            @Override
            public boolean hasNext() {
                while (next == null && ids.hasNext()) {
                    NamespacedKey k = NamespacedKey.fromString(ids.next());
                    next = k == null ? null : getRecipe(k);
                }
                return next != null;
            }

            @Override
            public Recipe next() {
                if (!hasNext()) {
                    throw new java.util.NoSuchElementException();
                }
                last = next;
                next = null;
                return last;
            }

            @Override
            public void remove() {
                if (!(last instanceof Keyed k) || !removeRecipe(k.getKey())) {
                    throw new IllegalStateException("No current recipe to remove");
                }
                last = null;
            }
        };
    }

    /** Every recipe goes, the data packs' too, until the next reload (Bukkit's). */
    @Override
    public synchronized void clearRecipes() {
        Ctx.check(SoulRecipes.clear(Native.plugin), "Server.clearRecipes");
        recipes.clear();
    }

    /** Back to the data pack recipes: every recipe the plugins added goes. */
    @Override
    public synchronized void resetRecipes() {
        for (NamespacedKey k : new ArrayList<>(recipes.keySet())) {
            if (!removeRecipe(k)) throw new IllegalStateException("Could not remove recipe " + k);
        }
    }

    /** The server sends recipe changes to every player at the next tick itself. */
    @Override
    public void updateRecipes() {}

    // ----- Advancements (VAdvancements)

    @Override
    public org.bukkit.advancement.Advancement getAdvancement(NamespacedKey key) {
        if (key == null) {
            throw new IllegalArgumentException("NamespacedKey cannot be null");
        }
        return VAdvancements.get(key);
    }

    @Override
    public Iterator<org.bukkit.advancement.Advancement> advancementIterator() {
        return VAdvancements.iterator();
    }

    private final org.bukkit.ServerTickManager tickManager = Impl.create(VTickManager.class);

    @Override
    public org.bukkit.ServerTickManager getServerTickManager() {
        return tickManager;
    }

    /** The server's tick rate ({@code /tick}): the rate from the server's statistics, changes as the command. */
    public abstract static class VTickManager implements org.bukkit.ServerTickManager {
        protected VTickManager() {}

        @Override
        public float getTickRate() {
            return (float) stats().get(JAVA_DOUBLE, SoulServer.ServerStats.tick_rate);
        }

        @Override
        public void setTickRate(float rate) {
            if (!Float.isFinite(rate) || rate < 1 || rate > 10000) {
                throw new IllegalArgumentException("The tick rate must be between 1 and 10000");
            }
            VanillaDispatch.apply("tick rate " + rate, "ServerTickManager.setTickRate");
        }

        @Override
        public void setFrozen(boolean frozen) {
            VanillaDispatch.apply(frozen ? "tick freeze" : "tick unfreeze", "ServerTickManager.setFrozen");
        }

        private static int state() {
            MemorySegment out = Native.scratch().alloc(4);
            Ctx.check(SoulServer.tick_state(Native.plugin, out), "ServerTickManager");
            return out.get(java.lang.foreign.ValueLayout.JAVA_INT, 0);
        }

        @Override
        public boolean isFrozen() {
            return (state() & SoulServer.TICK_FLAG_FROZEN) != 0;
        }

        /** The ticks {@code /tick step} still runs while frozen; 0 when not stepping. */
        @Override
        public int getFrozenTicksToRun() {
            if (Native.table(SoulServer.NAME, SoulServer.MAJOR, 5).equals(MemorySegment.NULL)) {
                throw new UnsupportedOperationException(
                        "Open Bukkit Layer: getFrozenTicksToRun needs a newer server (server 1.5)");
            }
            MemorySegment out = Native.scratch().alloc(4);
            Ctx.check(SoulServer.frozen_ticks_to_run(Native.plugin, out), "ServerTickManager.getFrozenTicksToRun");
            return out.get(java.lang.foreign.ValueLayout.JAVA_INT, 0);
        }

        @Override
        public boolean isSprinting() {
            return (state() & SoulServer.TICK_FLAG_SPRINTING) != 0;
        }

        @Override
        public boolean isStepping() {
            return (state() & SoulServer.TICK_FLAG_STEPPING) != 0;
        }

        /** {@code TickRateManager.runsNormally}: not frozen, or stepping. */
        @Override
        public boolean isRunningNormally() {
            int st = state();
            return (st & SoulServer.TICK_FLAG_FROZEN) == 0 || (st & SoulServer.TICK_FLAG_STEPPING) != 0;
        }

        /** {@code isEntityFrozen}: while the game does not run normally, all but players and what they ride. */
        @Override
        public boolean isFrozen(org.bukkit.entity.Entity entity) {
            VEntityKinds.notNull(entity, "Entity");
            if (isRunningNormally() || entity instanceof org.bukkit.entity.Player) {
                return false;
            }
            for (org.bukkit.entity.Entity p : entity.getPassengers()) {
                if (p instanceof org.bukkit.entity.Player) {
                    return false;
                }
            }
            return true;
        }

        /** As {@code /tick sprint}; whether it ended a running sprint. */
        @Override
        public boolean requestGameToSprint(int ticks) {
            if (ticks <= 0) throw new IllegalArgumentException("Sprint duration must be positive");
            MemorySegment out = Native.scratch().alloc(4);
            Ctx.check(SoulServer.request_sprint(Native.plugin, ticks, out), "ServerTickManager.requestGameToSprint");
            return out.get(JAVA_INT, 0) != 0;
        }

        @Override
        public boolean stopSprinting() {
            return VanillaDispatch.execute("tick sprint stop");
        }

        @Override
        public boolean stepGameIfFrozen(int ticks) {
            return VanillaDispatch.execute("tick step " + ticks);
        }

        @Override
        public boolean stopStepping() {
            return VanillaDispatch.execute("tick step stop");
        }
    }

    // ----- Server settings of #588 (server 1.1)

    /** The plugins that keep the server from pausing while empty. */
    private final java.util.Set<String> noPausing = java.util.concurrent.ConcurrentHashMap.newKeySet();

    /** Paper's: the server pauses when empty only while no plugin forbids it. */
    @Override
    public void allowPausing(org.bukkit.plugin.Plugin plugin, boolean value) {
        VEntityKinds.notNull(plugin, "Plugin");
        if (value) {
            noPausing.remove(plugin.getName());
        } else {
            noPausing.add(plugin.getName());
        }
        Ctx.check(SoulServer.set_pause_allowed(Native.plugin, noPausing.isEmpty() ? 1 : 0), "Server.allowPausing");
    }

    /** Saves every online player's data now. */
    @Override
    public void savePlayers() {
        if (SoulServer.hostMinor() < 9)
            throw new UnsupportedOperationException("Server.savePlayers requires server 1.9");
        Ctx.check(SoulServer.save_players_now(Ctx.current()), "Server.savePlayers");
    }

    @Override
    public void setWhitelistEnforced(boolean value) {
        Ctx.check(SoulServer.set_whitelist_enforced(Native.plugin, value ? 1 : 0), "Server.setWhitelistEnforced");
    }

    /** The spawn protection radius ({@code spawn-protection}), changed for this run. */
    @Override
    public void setSpawnRadius(int value) {
        Ctx.check(SoulServer.set_spawn_protection(Native.plugin, value), "Server.setSpawnRadius");
    }

    /** The world players respawn in without a bed or anchor (the dimension of the world spawn). */
    @Override
    public org.bukkit.World getRespawnWorld() {
        MemorySegment out = Native.scratch().alloc(SoulCore.WorldHandle.SIZE);
        Ctx.check(SoulServer.respawn_world(Native.plugin, out), "Server.getRespawnWorld");
        org.bukkit.World w = Events.world(out, 0);
        if (w == null) throw new IllegalStateException("Respawn world not loaded");
        return w;
    }

    @Override
    public org.bukkit.inventory.Merchant createMerchant() {
        return new VMerchant(null);
    }

    @Override
    public org.bukkit.inventory.Merchant createMerchant(net.kyori.adventure.text.Component title) {
        return new VMerchant(title);
    }

    @Override
    @SuppressWarnings("deprecation")
    public org.bukkit.inventory.Merchant createMerchant(String title) {
        return new VMerchant(
                title == null
                        ? null
                        : net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer.legacySection()
                                .deserialize(title));
    }

    // ----- Explorer maps

    /**
     * {@code MapItem.create} at scale 2 around the structure found, tracking positions without a
     * limit, with the target's decoration ({@code map_decorations} key "+") on the structure found
     * as a cartographer's map finds it; null when there is none in reach. The biome preview of
     * Vanilla's explorer maps is not drawn: the map fills in as it is explored.
     */
    private org.bukkit.inventory.ItemStack explorerMap(
            org.bukkit.World world,
            org.bukkit.Location location,
            org.bukkit.Location target,
            org.bukkit.map.MapCursor.Type cursor) {
        if (target == null) {
            return null;
        }
        MemorySegment out = Native.scratch().alloc(4);
        Ctx.check(
                SoulMaps.create(
                        Native.plugin,
                        Api.key(((VWorld) world).dimensionKey()),
                        target.getBlockX(),
                        target.getBlockZ(),
                        2,
                        SoulMaps.MAP_FLAG_TRACKING_POSITION | SoulMaps.MAP_FLAG_UNLIMITED_TRACKING,
                        out),
                "Server.createExplorerMap");
        int id = out.get(java.lang.foreign.ValueLayout.JAVA_INT, 0);
        String type = cursor.getKey().toString();
        String snbt = "{id:\"minecraft:filled_map\",count:1,components:{\"minecraft:map_id\":" + id
                + ",\"minecraft:map_decorations\":{\"+\":{type:\"" + type + "\",x:" + target.getBlockX() + "d,z:"
                + target.getBlockZ() + "d,rotation:180.0f}}}}";
        return VItemStack.fromSnbt(snbt);
    }

    @Override
    @SuppressWarnings("deprecation")
    public org.bukkit.inventory.ItemStack createExplorerMap(
            org.bukkit.World world,
            org.bukkit.Location location,
            org.bukkit.StructureType structureType,
            int radius,
            boolean findUnexplored) {
        VEntityKinds.notNull(world, "World");
        VEntityKinds.notNull(location, "Location");
        org.bukkit.Location target = world.locateNearestStructure(location, structureType, radius, findUnexplored);
        return explorerMap(world, location, target, org.bukkit.map.MapCursor.Type.RED_X);
    }

    @Override
    public org.bukkit.inventory.ItemStack createExplorerMap(
            org.bukkit.World world,
            org.bukkit.Location location,
            org.bukkit.generator.structure.StructureType structureType,
            org.bukkit.map.MapCursor.Type mapIcon,
            int radius,
            boolean findUnexplored) {
        VEntityKinds.notNull(world, "World");
        VEntityKinds.notNull(location, "Location");
        org.bukkit.util.StructureSearchResult r =
                world.locateNearestStructure(location, structureType, radius, findUnexplored);
        return explorerMap(world, location, r == null ? null : r.getLocation(), mapIcon);
    }

    @Override
    public org.bukkit.inventory.ItemStack createExplorerMap(
            org.bukkit.World world,
            org.bukkit.Location location,
            org.bukkit.generator.structure.Structure structure,
            org.bukkit.map.MapCursor.Type mapIcon,
            int radius,
            boolean findUnexplored) {
        VEntityKinds.notNull(world, "World");
        VEntityKinds.notNull(location, "Location");
        org.bukkit.util.StructureSearchResult r =
                world.locateNearestStructure(location, structure, radius, findUnexplored);
        return explorerMap(world, location, r == null ? null : r.getLocation(), mapIcon);
    }

    // ----- Spawning defaults: the server's are the main world's as it started (Vanilla's caps
    // unless configured); what plugins set on a world stays that world's, as on Paper.

    /** As Paper: the server's spawn limit is the main world's current one. */
    @Override
    public int getSpawnLimit(org.bukkit.entity.SpawnCategory category) {
        if (category == null) {
            throw new IllegalArgumentException("SpawnCategory cannot be null");
        }
        return getWorlds().getFirst().getSpawnLimit(category);
    }

    /** As Paper: the server's spawn interval is the main world's current one. */
    @Override
    public int getTicksPerSpawns(org.bukkit.entity.SpawnCategory category) {
        if (category == null) {
            throw new IllegalArgumentException("SpawnCategory cannot be null");
        }
        return (int) getWorlds().getFirst().getTicksPerSpawns(category);
    }

    @Override
    @SuppressWarnings("removal")
    public int getMonsterSpawnLimit() {
        return getSpawnLimit(org.bukkit.entity.SpawnCategory.MONSTER);
    }

    @Override
    @SuppressWarnings("removal")
    public int getAnimalSpawnLimit() {
        return getSpawnLimit(org.bukkit.entity.SpawnCategory.ANIMAL);
    }

    @Override
    @SuppressWarnings("removal")
    public int getWaterAnimalSpawnLimit() {
        return getSpawnLimit(org.bukkit.entity.SpawnCategory.WATER_ANIMAL);
    }

    @Override
    @SuppressWarnings("removal")
    public int getWaterAmbientSpawnLimit() {
        return getSpawnLimit(org.bukkit.entity.SpawnCategory.WATER_AMBIENT);
    }

    @Override
    @SuppressWarnings("removal")
    public int getWaterUndergroundCreatureSpawnLimit() {
        return getSpawnLimit(org.bukkit.entity.SpawnCategory.WATER_UNDERGROUND_CREATURE);
    }

    @Override
    @SuppressWarnings("removal")
    public int getAmbientSpawnLimit() {
        return getSpawnLimit(org.bukkit.entity.SpawnCategory.AMBIENT);
    }

    @Override
    @SuppressWarnings("removal")
    public int getTicksPerAnimalSpawns() {
        return getTicksPerSpawns(org.bukkit.entity.SpawnCategory.ANIMAL);
    }

    @Override
    @SuppressWarnings("removal")
    public int getTicksPerMonsterSpawns() {
        return getTicksPerSpawns(org.bukkit.entity.SpawnCategory.MONSTER);
    }

    @Override
    @SuppressWarnings("removal")
    public int getTicksPerWaterSpawns() {
        return getTicksPerSpawns(org.bukkit.entity.SpawnCategory.WATER_ANIMAL);
    }

    @Override
    @SuppressWarnings("removal")
    public int getTicksPerWaterAmbientSpawns() {
        return getTicksPerSpawns(org.bukkit.entity.SpawnCategory.WATER_AMBIENT);
    }

    @Override
    @SuppressWarnings("removal")
    public int getTicksPerWaterUndergroundCreatureSpawns() {
        return getTicksPerSpawns(org.bukkit.entity.SpawnCategory.WATER_UNDERGROUND_CREATURE);
    }

    @Override
    @SuppressWarnings("removal")
    public int getTicksPerAmbientSpawns() {
        return getTicksPerSpawns(org.bukkit.entity.SpawnCategory.AMBIENT);
    }

    // ----- Server links (sent to every player as it joins)

    private final VServerLinks links = new VServerLinks();

    @Override
    public org.bukkit.ServerLinks getServerLinks() {
        return links;
    }

    /** The links of the players' {@code PlayerLinksSendEvent}s, until they join. */
    private final Map<java.util.UUID, org.bukkit.ServerLinks> joinLinks =
            new java.util.concurrent.ConcurrentHashMap<>();

    /**
     * Paper's {@code PlayerLinksSendEvent} of a player's configuration: the links it gets when it
     * joins, which the plugins may change.
     */
    void linksEvent(com.destroystokyo.paper.profile.PlayerProfile profile, java.net.InetAddress address) {
        if (!Events.listens(org.bukkit.event.player.PlayerLinksSendEvent.class) || profile.getId() == null) {
            return;
        }
        org.bukkit.ServerLinks copy = links.copy();
        getPluginManager()
                .callEvent(new org.bukkit.event.player.PlayerLinksSendEvent(
                        new VConfigConnection(profile, address), copy));
        if (joinLinks.size() > 1024) {
            // logins that never joined
            joinLinks.clear();
        }
        joinLinks.put(profile.getId(), copy);
    }

    /** Sends the server links (or those of its links event) to a player that joined, when there are any. */
    void sendLinks(org.bukkit.entity.Player player) {
        org.bukkit.ServerLinks own = joinLinks.remove(player.getUniqueId());
        org.bukkit.ServerLinks send = own == null ? links : own;
        if (!send.getLinks().isEmpty()) {
            player.sendLinks(send);
        }
    }
}

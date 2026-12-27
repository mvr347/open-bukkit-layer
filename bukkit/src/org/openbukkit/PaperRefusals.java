// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import java.util.Set;
import org.openbukkit.abi.SoulInventories;

/**
 * Paper's refusals off its main thread, in one place: what Paper throws when a plugin calls the
 * API from a thread that is not its main thread (an async task, a plugin's own thread, a
 * network thread, an async event's listener). Everything else works from every thread here, as
 * on Paper. The server itself refuses nothing on Paper's behalf: its plugins of other kinds have
 * no such limits.
 *
 * <p>{@link #sites} lists every place where the pinned Paper server checks the thread, with the
 * refusal that stands for it here or why a plugin does not meet it; the quick check compares it
 * and {@link #placedWithoutCheck} with that server ({@code scripts/PaperRefusalScan.java}).
 * Besides these checks Paper refuses a synchronous event fired off its main thread ({@link
 * #syncEvent}).
 */
public enum PaperRefusals {
    /** Spawning or adding an entity ({@code ServerLevel.addEntity}). */
    ENTITY_ADD(true, "entity add"),
    /** A removal without a Bukkit cause ({@code Entity.discard()}); {@code Entity.remove} fires its event first. */
    ENTITY_REMOVE(false, "Cannot remove entity off-main"),
    /**
     * Moving an entity of a world without a teleport event: {@code Entity.spawnAt} of a spawned
     * one, and what makes one larger ({@link VEntityCommon#growing}).
     */
    ENTITY_MOVE(false, "Cannot move entity off-main"),
    /** {@code LivingEntity.addPotionEffect(s)}. */
    EFFECT_ADD(true, "effect add"),
    /** {@code Player.kick}, {@code kickPlayer}, {@code ban} and {@code banIp} with a kick. */
    PLAYER_KICK(true, "player kick"),
    /** Every {@code World.playSound}, {@code Server.playSound} at a position. */
    PLAY_SOUND(true, "play sound"),
    /** {@code Server.playSound} of a sound without a seed. */
    SOUND_SEED(true, "play sound; cannot generate seed with world random"),
    /** {@code Server.playSound} from an entity. */
    SOUND_EMITTER(true, "play sound; cannot use entity emitter"),
    /** {@code Player.hideEntity} of an entity in the player's world ({@link #visibility}). */
    TRACKER_CLEAR(true, "player tracker clear"),
    /** {@code Player.showEntity} of an entity in the player's world ({@link #visibility}). */
    TRACKER_UPDATE(true, "player tracker update"),
    /** {@code World.getNearbyEntities}, {@code Entity.getNearbyEntities}, {@code World.rayTraceEntities}. */
    NEARBY_ENTITIES(true, "getNearbyEntities"),
    /** A world's entity list: {@code World.getEntities} and its kinds, {@code getEntity(UUID)}. */
    ENTITIES(true, "Chunk getEntities call"),
    /** {@code Player.getSentChunks}, {@code getSentChunkKeys}, {@code isChunkSent}. */
    SENT_CHUNKS(true, "accessing sent chunks"),
    /** {@code Server.addRecipe}. */
    RECIPE_ADD(true, "Recipe Add"),
    /** {@code Server.addRecipes}. */
    RECIPES_ADD(true, "Recipes Add"),
    /** {@code PotionBrewer.resetPotionMixes}. */
    POTION_MIXES(true, "Resetting potion mixes"),
    /** {@code World.loadChunk} and {@code Chunk.load} (not {@code getChunkAt}: Paper loads it on the main thread). */
    CHUNK_LOAD(true, "chunk load"),
    /** {@code World.unloadChunk}, {@code unloadChunkRequest} and {@code Chunk.unload}. */
    CHUNK_UNLOAD(true, "chunk unload"),
    /** {@code World.save}. */
    WORLD_SAVE(true, "world save"),
    /** {@code ScoreboardManager.getNewScoreboard}. */
    NEW_SCOREBOARD(true, "scoreboard creation"),
    /** The menus opened at a location: anvil, cartography table, grindstone, loom, smithing table, stonecutter. */
    OPEN_MENU(true, "open{}"),
    /** {@code Server.dispatchCommand} and {@code Player.performCommand}. */
    DISPATCH_COMMAND(true, "Command Dispatched Async: {}"),
    /** {@code Player.chat} of a line that is no command, by a player who sees chat. */
    PLAYER_CHAT(true, "Asynchronous player chat is not allowed here"),
    /** Setting a block with physics whose placement reaches the check ({@link #blockPlace}). */
    BLOCK_PLACE(true, "block onPlace"),
    /** {@code World.locateNearestPoi} and the other searches of points of interest. */
    POI(false, "Accessing poi chunk off-main");

    /** Paper's message: {@code AsyncCatcher}'s "Asynchronous reason!" or the tick thread's reason. */
    private final String message;

    PaperRefusals(boolean asyncCatcher, String reason) {
        this.message = asyncCatcher ? "Asynchronous " + reason + "!" : reason;
    }

    /** Throws as Paper does when this thread is not Paper's main thread ({@link Ctx#offMain}). */
    public void check() {
        if (Ctx.offMain()) throw new IllegalStateException(message);
    }

    /** As {@link #check}, with the part Paper adds to the message ({} in its reason). */
    public void check(Object detail) {
        if (Ctx.offMain()) throw new IllegalStateException(message.replace("{}", String.valueOf(detail)));
    }

    /** Throws as Paper's event manager does for a synchronous event fired off the main thread. */
    public static void syncEvent(String eventName) {
        if (Ctx.offMain()) throw new IllegalStateException(eventName + " may only be triggered synchronously.");
    }

    /**
     * A change of what a player sees ({@code hideEntity}, {@code showEntity}): Paper clears or
     * updates the player's tracker entry of an entity in the player's world, then fires its
     * synchronous event. Paper changes its visibility table first; the layer refuses before it.
     */
    static void visibility(org.bukkit.entity.Player viewer, org.bukkit.entity.Entity entity, boolean hide) {
        if (!Ctx.offMain()) return;
        if (VEntityBase.there(entity) && viewer.getWorld().equals(entity.getWorld())) {
            (hide ? TRACKER_CLEAR : TRACKER_UPDATE).check();
        }
        syncEvent(hide ? "PlayerHideEntityEvent" : "PlayerShowEntityEvent");
    }

    /**
     * A block set with physics: Paper runs the new block's {@code onPlace}, which refuses off the
     * main thread unless the state is unchanged or that block's {@code onPlace} skips the check.
     * Paper throws after its write; the layer refuses before it on purpose: there the new block
     * stands without its neighbours' updates (a torch over the removed block floats) and what the
     * container it replaced held is gone, and a plugin that gives the item back because the call
     * failed doubles it.
     */
    static void blockPlace(int state, java.util.function.IntSupplier current) {
        if (Ctx.offMain() && placeChecked(NativeAccess.stateName(state)) && current.getAsInt() != state) {
            BLOCK_PLACE.check();
        }
    }

    /**
     * {@code Player.give}: Paper fills the inventory, then refuses to drop what did not fit
     * ({@code PlayerDropItemEvent}) or to grant the criterion of an advancement its items meet. The
     * layer refuses before it gives anything, so a plugin that gives them again on the main thread
     * does not double them. A server that does not tell what the items would do gives them.
     */
    static void give(VPlayer player, java.util.Collection<org.bukkit.inventory.ItemStack> items, boolean dropIfFull) {
        if (!Ctx.offMain() || items.isEmpty() || SoulInventories.hostMinor() < 13) return;
        int outcome =
                NativeBatch.giveOutcome(player.getUniqueId(), items.toArray(org.bukkit.inventory.ItemStack[]::new));
        if (dropIfFull && (outcome & SoulInventories.GIVE_EFFECT_LEFT_OVER) != 0) syncEvent("PlayerDropItemEvent");
        if ((outcome & SoulInventories.GIVE_EFFECT_ADVANCES) != 0) syncEvent("PlayerAdvancementCriterionGrantEvent");
    }

    /** Whether setting a block state (its text, e.g. {@code minecraft:oak_log[axis=y]}) with physics reaches the check. */
    static boolean placeChecked(String stateName) {
        if (stateName == null) return false;
        int end = stateName.indexOf('[');
        return !PLACED_WITHOUT_CHECK.contains(end < 0 ? stateName : stateName.substring(0, end));
    }

    /** The blocks whose own {@code onPlace} does not call the one that checks the thread. */
    static Set<String> placedWithoutCheck() {
        return PLACED_WITHOUT_CHECK;
    }

    private static final Set<String> PLACED_WITHOUT_CHECK = Set.of(
            "minecraft:acacia_shelf",
            "minecraft:activator_rail",
            "minecraft:anvil",
            "minecraft:bamboo_shelf",
            "minecraft:birch_shelf",
            "minecraft:black_concrete_powder",
            "minecraft:blue_concrete_powder",
            "minecraft:brain_coral",
            "minecraft:brain_coral_fan",
            "minecraft:brain_coral_wall_fan",
            "minecraft:brown_concrete_powder",
            "minecraft:bubble_coral",
            "minecraft:bubble_coral_fan",
            "minecraft:bubble_coral_wall_fan",
            "minecraft:calibrated_sculk_sensor",
            "minecraft:carved_pumpkin",
            "minecraft:cherry_shelf",
            "minecraft:chipped_anvil",
            "minecraft:comparator",
            "minecraft:composter",
            "minecraft:copper_bulb",
            "minecraft:crimson_shelf",
            "minecraft:cyan_concrete_powder",
            "minecraft:damaged_anvil",
            "minecraft:dark_oak_shelf",
            "minecraft:detector_rail",
            "minecraft:dragon_egg",
            "minecraft:exposed_copper_bulb",
            "minecraft:exposed_lightning_rod",
            "minecraft:fire_coral",
            "minecraft:fire_coral_fan",
            "minecraft:fire_coral_wall_fan",
            "minecraft:frogspawn",
            "minecraft:frosted_ice",
            "minecraft:gravel",
            "minecraft:gray_concrete_powder",
            "minecraft:green_concrete_powder",
            "minecraft:hopper",
            "minecraft:horn_coral",
            "minecraft:horn_coral_fan",
            "minecraft:horn_coral_wall_fan",
            "minecraft:jack_o_lantern",
            "minecraft:jungle_shelf",
            "minecraft:lava",
            "minecraft:light_blue_concrete_powder",
            "minecraft:light_gray_concrete_powder",
            "minecraft:lightning_rod",
            "minecraft:lime_concrete_powder",
            "minecraft:magenta_concrete_powder",
            "minecraft:mangrove_shelf",
            "minecraft:oak_shelf",
            "minecraft:observer",
            "minecraft:orange_concrete_powder",
            "minecraft:oxidized_copper_bulb",
            "minecraft:oxidized_lightning_rod",
            "minecraft:pale_oak_shelf",
            "minecraft:pink_concrete_powder",
            "minecraft:piston",
            "minecraft:poplar_shelf",
            "minecraft:powered_rail",
            "minecraft:purple_concrete_powder",
            "minecraft:rail",
            "minecraft:red_concrete_powder",
            "minecraft:red_sand",
            "minecraft:redstone_torch",
            "minecraft:redstone_wall_torch",
            "minecraft:redstone_wire",
            "minecraft:repeater",
            "minecraft:sand",
            "minecraft:scaffolding",
            "minecraft:sculk_sensor",
            "minecraft:sniffer_egg",
            "minecraft:sponge",
            "minecraft:spruce_shelf",
            "minecraft:sticky_piston",
            "minecraft:suspicious_gravel",
            "minecraft:suspicious_sand",
            "minecraft:target",
            "minecraft:tnt",
            "minecraft:tripwire",
            "minecraft:tube_coral",
            "minecraft:tube_coral_fan",
            "minecraft:tube_coral_wall_fan",
            "minecraft:turtle_egg",
            "minecraft:warped_shelf",
            "minecraft:water",
            "minecraft:waxed_copper_bulb",
            "minecraft:waxed_exposed_copper_bulb",
            "minecraft:waxed_exposed_lightning_rod",
            "minecraft:waxed_lightning_rod",
            "minecraft:waxed_oxidized_copper_bulb",
            "minecraft:waxed_oxidized_lightning_rod",
            "minecraft:waxed_weathered_copper_bulb",
            "minecraft:waxed_weathered_lightning_rod",
            "minecraft:weathered_copper_bulb",
            "minecraft:weathered_lightning_rod",
            "minecraft:wet_sponge",
            "minecraft:white_concrete_powder",
            "minecraft:yellow_concrete_powder");

    private static final String INTERNAL =
            "the server's own work (ticks, chunk system, saving): no API call reaches it";
    private static final String UNUSED = "Paper's chunk system replaces this entity manager: never called";
    private static final String AFTER = "only reached after the refusal of ";

    /**
     * Every thread check of the pinned Paper server: its class and method, its reason (as Paper
     * builds it, {} for what it adds), and the refusal that stands for it here or why none does.
     */
    static String[][] sites() {
        String moonrise = "ca.spottedleaf.moonrise.patches.chunk_system.";
        String lookup = moonrise + "level.entity.EntityLookup";
        String loader = moonrise + "player.RegionizedPlayerChunkLoader";
        String holders = moonrise + "scheduling.ChunkHolderManager";
        String holder = moonrise + "scheduling.NewChunkHolder";
        String poi = "net.minecraft.world.entity.ai.village.poi.PoiManager";
        String level = "net.minecraft.server.level.ServerLevel";
        String packets = "net.minecraft.server.network.ServerGamePacketListenerImpl";
        String server = "org.bukkit.craftbukkit.CraftServer";
        String world = "org.bukkit.craftbukkit.CraftWorld";
        String player = "org.bukkit.craftbukkit.entity.CraftPlayer";
        String[][] api = {
            {lookup + "$EntityCallback.onRemove", "Cannot remove entity off-main", ENTITY_REMOVE.name()},
            {lookup + ".addEntity", "Cannot add entity off-main thread", AFTER + ENTITY_ADD.name()},
            {lookup + ".entitySectionLoad", "Cannot load in entity section off-main", INTERNAL},
            {lookup + ".entitySectionUnload", "Cannot unload entity section off-main", INTERNAL},
            {lookup + ".entityStatusChange", "Entity status change must only happen on the main thread", INTERNAL},
            // Entity.teleport of an entity other than a player refuses first with its EntityTeleportEvent (syncEvent).
            {lookup + ".moveEntity", "Cannot move entity off-main", ENTITY_MOVE.name()},
            {lookup + ".removeEntity", "Cannot remove entity off-main", AFTER + ENTITY_REMOVE.name()},
            {moonrise + "level.poi.PoiChunk.load", "Loading in poi chunk off-main", AFTER + POI.name()},
            {loader + "$PlayerChunkLoaderData.add", "Cannot add player asynchronously", INTERNAL},
            {loader + "$PlayerChunkLoaderData.remove", "Cannot add player asynchronously", INTERNAL},
            {loader + "$PlayerChunkLoaderData.update", "Cannot update player asynchronously", INTERNAL},
            {loader + "$PlayerChunkLoaderData.updateQueues", "Cannot tick player chunk loader async", INTERNAL},
            {loader + ".addPlayer", "Cannot add player to player chunk loader async", INTERNAL},
            {loader + ".removePlayer", "Cannot remove player from player chunk loader async", INTERNAL},
            {loader + ".tick", "Cannot tick player chunk loader async", INTERNAL},
            {
                holders + ".close",
                "Closing world off-main",
                "Server.unloadWorld refuses with its WorldUnloadEvent first (syncEvent)"
            },
            {holders + ".fullTaskLoadEntityChunk", "Cannot create entity chunk off-main", INTERNAL},
            {holders + ".getOrCreateEntityChunk", "Cannot create entity chunk off-main", INTERNAL},
            {holders + ".loadPoiChunk", "Cannot create poi chunk off-main", AFTER + POI.name()},
            {holders + ".processTicketUpdates", "Cannot asynchronously process ticket updates", INTERNAL},
            {holders + ".processUnloads", "Cannot unload chunks off-main", INTERNAL},
            {
                moonrise + "scheduling.ChunkTaskScheduler.executeMainThreadTask",
                "Cannot execute main thread task off-main",
                "Paper runs a chunk access off the main thread on the main thread and waits: allowed"
            },
            {holder + ".handleFullStatusChange", "Cannot update full status thread off-main", INTERNAL},
            {holder + ".loadInEntityChunk", "Cannot sync load entity data off-main", INTERNAL},
            {holder + ".save", "Cannot save data off-main", AFTER + WORLD_SAVE.name()},
            {"io.papermc.paper.potion.PaperPotionBrewer.resetPotionMixes", "Resetting potion mixes", POTION_MIXES.name()
            },
            {
                "io.papermc.paper.threadedregions.EntityScheduler.executeTick",
                "May not tick entity scheduler asynchronously",
                INTERNAL
            },
            {
                "net.minecraft.commands.Commands.performCommand",
                "Cannot perform command async",
                AFTER + DISPATCH_COMMAND.name()
            },
            // Paper changes its visibility table, then throws; the layer throws first: half a change helps no plugin.
            {
                "net.minecraft.server.level.ChunkMap$TrackedEntity.removePlayer",
                "player tracker clear",
                TRACKER_CLEAR.name()
            },
            // Paper changes its visibility table, then throws; the layer throws first: half a change helps no plugin.
            {
                "net.minecraft.server.level.ChunkMap$TrackedEntity.updatePlayer",
                "player tracker update",
                TRACKER_UPDATE.name()
            },
            {"net.minecraft.server.level.ChunkMap.addEntity", "entity track", AFTER + ENTITY_ADD.name()},
            {"net.minecraft.server.level.ChunkMap.removeEntity", "entity untrack", AFTER + ENTITY_REMOVE.name()},
            {
                "net.minecraft.server.level.ServerChunkCache.getChunkFutureInternal",
                "Scheduling chunk load off-main",
                "Paper runs a chunk load off the main thread on the main thread and waits: allowed"
            },
            {level + "$EntityCallbacks.onTrackingEnd", "entity unregister", AFTER + ENTITY_REMOVE.name()},
            {level + "$EntityCallbacks.onTrackingStart", "entity register", AFTER + ENTITY_ADD.name()},
            {level + ".addEntity", "entity add", ENTITY_ADD.name()},
            {level + ".getEntities", "Chunk getEntities call", ENTITIES.name()},
            {level + ".moonrise$addPlayerTickingRequest", "Cannot add ticking request async", INTERNAL},
            {level + ".moonrise$removePlayerTickingRequest", "Cannot remove ticking request async", INTERNAL},
            {level + ".tickNonPassenger", "Cannot tick an entity off-main", INTERNAL},
            {packets + ".chat", "Asynchronous player chat is not allowed here", PLAYER_CHAT.name()},
            {
                packets + ".internalTeleport",
                "teleport",
                "Player.teleport refuses with its PlayerTeleportEvent first (syncEvent)"
            },
            {"net.minecraft.world.entity.Entity.move", "Cannot move an entity off-main", INTERNAL},
            {poi + ".get", "Accessing poi chunk off-main", POI.name()},
            {poi + ".getOrCreate", "Accessing poi chunk off-main", POI.name()},
            {poi + ".getOrLoad", "Accessing poi chunk off-main", POI.name()},
            {poi + ".moonrise$loadInPoiChunk", "Loading poi chunk off-main", AFTER + POI.name()},
            {poi + ".moonrise$onUnload", "Unloading poi chunk off-main", INTERNAL},
            {"net.minecraft.world.item.crafting.RecipeManager.addRecipe", "Recipe Add", RECIPE_ADD.name()},
            {
                "net.minecraft.world.level.BaseCommandBlock$CloseableCommandBlockSource.sendSystemMessage",
                "sendSystemMessage to a command block",
                "BlockCommandSender.sendMessage reaches it; the sender exists while its command block runs on the main"
                        + " thread, so the layer lets a later message through"
            },
            // Paper changes its block, then throws; the layer throws first (blockPlace).
            {"net.minecraft.world.level.block.state.BlockBehaviour.onPlace", "block onPlace", BLOCK_PLACE.name()},
            {server + ".addRecipes", "Recipes Add", RECIPES_ADD.name()},
            {server + ".dispatchCommand", "Command Dispatched Async: {}", DISPATCH_COMMAND.name()},
            {server + ".playSound", "play sound", PLAY_SOUND.name()},
            {server + ".playSound", "play sound; cannot generate seed with world random", SOUND_SEED.name()},
            {server + ".playSound", "play sound; cannot use entity emitter", SOUND_EMITTER.name()},
            {world + ".getNearbyEntities", "getNearbyEntities", NEARBY_ENTITIES.name()},
            {world + ".loadChunk", "chunk load", CHUNK_LOAD.name()},
            {world + ".playSound", "play sound", PLAY_SOUND.name()},
            {world + ".save", "world save", WORLD_SAVE.name()},
            {world + ".unloadChunk0", "chunk unload", CHUNK_UNLOAD.name()},
            {world + ".unloadChunkRequest", "chunk unload", CHUNK_UNLOAD.name()},
            {"org.bukkit.craftbukkit.entity.CraftEntity.getNearbyEntities", "getNearbyEntities", NEARBY_ENTITIES.name()
            },
            {"org.bukkit.craftbukkit.entity.CraftHumanEntity.openInventory", "open{}", OPEN_MENU.name()},
            {"org.bukkit.craftbukkit.entity.CraftLivingEntity.addPotionEffect", "effect add", EFFECT_ADD.name()},
            {player + ".getSentChunkKeys", "accessing sent chunks", SENT_CHUNKS.name()},
            {player + ".getSentChunks", "accessing sent chunks", SENT_CHUNKS.name()},
            {player + ".isChunkSent", "accessing sent chunks", SENT_CHUNKS.name()},
            {player + ".kick", "player kick", PLAYER_KICK.name()},
            {player + ".kickPlayer", "player kick", PLAYER_KICK.name()},
            {
                "org.bukkit.craftbukkit.scoreboard.CraftScoreboardManager.getNewScoreboard",
                "scoreboard creation",
                NEW_SCOREBOARD.name()
            },
            {
                "org.bukkit.craftbukkit.scoreboard.CraftScoreboardManager.registerScoreboardForVanilla",
                "scoreboard registration",
                "Scoreboard.registerNewObjective reaches it only for some criteria of a plugin's scoreboard; the layer "
                        + "registers the objective"
            },
        };
        String[][] unused = unusedSites();
        String[][] all = java.util.Arrays.copyOf(api, api.length + unused.length);
        System.arraycopy(unused, 0, all, api.length, unused.length);
        return all;
    }

    /** The checks of the entity manager that Paper's chunk system replaced: never called. */
    private static String[][] unusedSites() {
        String manager = "net.minecraft.world.level.entity.PersistentEntitySectionManager";
        return new String[][] {
            {manager + "$Callback.onMove", "Entity move", UNUSED},
            {manager + "$Callback.onRemove", "Entity remove", UNUSED},
            {manager + ".addEntity", "Entity add", UNUSED},
            {manager + ".addEntityUuid", "Entity add by UUID", UNUSED},
            {manager + ".autoSave", "Entity manager autosave", UNUSED},
            {manager + ".ensureChunkQueuedForLoad", "Entity chunk save", UNUSED},
            {manager + ".processChunkUnload", "Entity chunk unload process", UNUSED},
            {manager + ".processPendingLoads", "Entity chunk process pending loads", UNUSED},
            {manager + ".requestChunkLoad", "Entity chunk load request", UNUSED},
            {manager + ".saveAll", "Entity manager save", UNUSED},
            {manager + ".startTicking", "Entity start ticking", UNUSED},
            {manager + ".startTracking", "Entity start tracking", UNUSED},
            {manager + ".stopTicking", "Entity stop ticking", UNUSED},
            {manager + ".stopTracking", "Entity stop tracking", UNUSED},
            {manager + ".tick", "Entity manager tick", UNUSED},
            {manager + ".updateChunkStatus", "Update chunk status", UNUSED},
        };
    }
}

// SPDX-License-Identifier: Apache-2.0
package org.openbukkit.nms;

import java.util.List;
import java.util.UUID;

/**
 * What the shadow server needs from the layer that hosts it: Soulshale's state (read when a
 * mirror is refreshed) and the hand-over points for effects. Implemented by the API layer on
 * the plugin ABI; this module itself knows neither the ABI nor the Bukkit API.
 */
public interface NmsHost {
    /** Log levels of {@link #log}. */
    int INFO = 0, WARN = 1, ERROR = 2, DEBUG = 3;

    void log(int level, String message);

    /** Whether the calling thread may touch the worlds (the layer's server thread). */
    boolean isServerThread();

    /** Reserves {@code count} consecutive network entity ids; the first. */
    int reserveEntityIds(int count);

    /** Sends a play packet body (id and fields) to a player. */
    void sendPacket(UUID player, byte[] body);

    /**
     * Sends a play packet body to a player; {@code skipListeners}: past the server's packet
     * listeners (it passed the plugins' Netty handlers already).
     */
    default void sendPacket(UUID player, byte[] body, boolean skipListeners) {
        sendPacket(player, body);
    }

    /**
     * Starts or stops passing every packet of every connection to {@link Taps#packet} (while a
     * plugin taps the network); false when the server cannot.
     */
    default boolean packetTap(boolean on) {
        return false;
    }

    /** {@link #httpWrite}: written. */
    int HTTP_OK = 0;
    /** {@link #httpWrite}: the connection's buffer is full; an event tells when it has room. */
    int HTTP_FULL = 1;
    /** {@link #httpWrite}: the connection is closed. */
    int HTTP_CLOSED = 2;

    /**
     * Starts or stops passing HTTP requests of the game port to {@link HttpChannel} (plugin
     * interface {@code soulshale.network} 1.5); false when the server cannot.
     */
    default boolean httpTap(boolean on) {
        return false;
    }

    /** Writes bytes to an HTTP connection a plugin took: {@link #HTTP_OK} or another result. */
    default int httpWrite(long connection, byte[] data) {
        return HTTP_CLOSED;
    }

    /** Closes an HTTP connection a plugin took once what was written is sent. */
    default void httpClose(long connection) {}

    /**
     * Whether the server talks to a connection in any state ({@link #sendConnection} and the
     * others; plugin interface {@code soulshale.network} 1.1).
     */
    default boolean connections() {
        return false;
    }

    /**
     * Sends a body (id and fields, of the connection's current state) to a connection in any
     * state, in order with its packets and past the packet listeners; false when it cannot.
     */
    default boolean sendConnection(long connection, byte[] body) {
        return false;
    }

    /** Feeds a serverbound body into a connection in its current state, past the packet listeners. */
    default boolean receiveConnection(long connection, byte[] body) {
        return false;
    }

    /**
     * Gives a logging-in connection the profile it joins with (a plugin authenticated it, as
     * Floodgate does Bedrock players); false when the server does not take it.
     *
     * @param properties the profile's properties as a JSON array, empty for none
     */
    default boolean loginProfile(long connection, UUID id, String name, String properties) {
        return false;
    }

    /** Keeps a connection in configuration until {@link #releaseConfiguration}; false when it cannot. */
    default boolean holdConfiguration(long connection) {
        return false;
    }

    /** Lets a connection held by {@link #holdConfiguration} finish its configuration. */
    default void releaseConfiguration(long connection) {}

    /** The mods the client of a connection says it has. */
    io.papermc.paper.mods.ModList connectionMods(long connection);

    /**
     * Whether a connection is still open; true when the server cannot tell. Must not be asked
     * once the connection may be in configuration (it releases this plugin's hold on it).
     */
    default boolean connectionOpen(long connection) {
        return true;
    }

    /** Whether a plugin listens to {@link #initialConfigure}: only then a connection waits for it. */
    default boolean configuresConnections() {
        return false;
    }

    /**
     * Paper's {@code PlayerConnectionInitialConfigureEvent} for a connection that enters the
     * configuration ({@code connection} is its {@code PlayerConfigurationConnection}), on the
     * server thread.
     */
    default void initialConfigure(Object connection) {}

    /** Whether a plugin listens to {@link #validateConfiguration}. */
    default boolean validatesConfiguration() {
        return false;
    }

    /**
     * Paper's {@code PlayerConnectionValidateLoginEvent} for a connection that finished its
     * configuration ({@code connection} is its {@code PlayerConfigurationConnection}), on the
     * network thread before its first play packet.
     *
     * @return the kick message (JSON text) when a plugin refused the connection, else null
     */
    default String validateConfiguration(Object connection) {
        return null;
    }

    /**
     * A plugin message the client sent in configuration, to the plugins' message listeners
     * ({@code connection} is its {@code PlayerConfigurationConnection}).
     */
    default void configurationMessage(Object connection, String channel, byte[] data) {}

    /** Disconnects a player with a reason (JSON text). */
    void kick(UUID player, String reasonJson);

    /** {@link #placeFake}: the server cannot place players of plugins. */
    int FAKE_UNSUPPORTED = -1;

    /**
     * Places a player a plugin made itself, without a client (Paper's {@code placeNewPlayer} with
     * the plugin's connection; {@code soulshale.fakeplayers}): online and in its world when this
     * returns. Its saved data wins over the position, as on joining.
     *
     * @return 0 when placed, else the status ({@link #FAKE_UNSUPPORTED} without the interface)
     */
    default int placeFake(
            UUID id,
            String name,
            String properties,
            String dimension,
            double x,
            double y,
            double z,
            float yaw,
            float pitch,
            int viewDistance) {
        return FAKE_UNSUPPORTED;
    }

    /** Lets a player {@link #placeFake} placed quit at once; false when it is none. */
    default boolean removeFake(UUID id) {
        return false;
    }

    /**
     * The oldest packet body the server kept for a player {@link #placeFake} placed: the motion of
     * its own entity, which Paper sends to the plugin's connection; null when none is left.
     */
    default byte[] takeFakePacket(UUID id) {
        return null;
    }

    /** A player's motion on the server ({@code getDeltaMovement}); null when it is not online. */
    default net.minecraft.world.phys.Vec3 velocity(UUID player) {
        return null;
    }

    /** Runs {@code task} on the server thread as soon as the server is between ticks. */
    default void betweenTicks(Runnable task) {}

    /**
     * Feeds a serverbound play body into a player's connection as its client's, checked like
     * one; false when it cannot.
     */
    default boolean receivePacket(UUID player, byte[] body) {
        return false;
    }

    /** A world of Soulshale: its dimension key and its type in the {@code dimension_type} registry. */
    record World(String dimension, String type) {}

    List<World> worlds();

    /**
     * What a player mirror shows of a player; {@code viewDistance}: the view distance its client
     * asks for; {@code client}: what its client last reported (skin parts, main hand);
     * {@code invisible} and {@code glowingTag}: its shared invisible flag and glowing tag.
     */
    record Player(
            UUID uuid,
            String name,
            int entityId,
            String dimension,
            double x,
            double y,
            double z,
            float yaw,
            float pitch,
            int gameMode,
            int ping,
            String skinValue,
            String skinSignature,
            int viewDistance,
            net.minecraft.server.level.ClientInformation client,
            boolean invisible,
            boolean glowingTag) {}

    /** An online player; null when offline. */
    Player player(UUID uuid);

    List<UUID> onlinePlayers();

    /**
     * Whether a player plays. Unlike {@link #player}, which reads the player's entity, it never
     * waits for a world: the network loop must not, a world's owner waits for the loop when it
     * registers a player's channel.
     */
    boolean online(UUID uuid);

    /** A block state id at a position; {@code -1} when the chunk is not loaded. */
    int blockState(String dimension, int x, int y, int z);

    /** Whether the server changed the block now. */
    boolean setBlockState(String dimension, int x, int y, int z, int state);

    /** The world's game time and day time. */
    long[] time(String dimension);

    /** The world's difficulty (0 peaceful to 3 hard). */
    int difficulty(String dimension);

    /** A player's operator level (0 for none, 4 for an operator). */
    int opLevel(UUID player);

    /** A player's health, absorption, food and saturation, the ticks no weaker hit hurts it, and whether it is dead. */
    record Vitals(float health, float absorption, int food, float saturation, int hurtTicks, boolean dead) {}

    /** What a player {@link #placeFake} placed has now; null when it is offline. */
    default Vitals vitals(UUID player) {
        return null;
    }

    /** Gives a player what a plugin changed from {@code before} to {@code now}; a dead one with health respawns. */
    default void vitals(UUID player, Vitals before, Vitals now) {}

    /** The selected hotbar slot, sprinting and sneaking of a player. */
    default void stance(UUID player, int slot, boolean sprinting, boolean sneaking) {}

    default boolean sprinting(UUID player) {
        return false;
    }

    default void swing(UUID player, boolean offHand) {}

    /** A player's melee attack; false when it has none on {@code target}. */
    default boolean attack(UUID player, net.minecraft.world.entity.Entity target) {
        return false;
    }

    /** Damages a player; whether it was hurt. */
    default boolean hurt(UUID player, net.minecraft.world.damagesource.DamageSource source, float amount) {
        return false;
    }

    /** The effects a player has, without those hidden behind them; null when it is offline. */
    default List<net.minecraft.world.effect.MobEffectInstance> effects(UUID player) {
        return null;
    }

    /** Gives a player an effect; whether it changed what it has. */
    default boolean addEffect(UUID player, net.minecraft.world.effect.MobEffectInstance effect) {
        return false;
    }

    /** Takes an effect, or all with null, from a player; whether it had it. */
    default boolean removeEffect(UUID player, net.minecraft.core.Holder<net.minecraft.world.effect.MobEffect> effect) {
        return false;
    }

    /** What hurt a player last. */
    default net.minecraft.world.damagesource.DamageSource lastDamage(UUID player) {
        return null;
    }

    /** The {@code tick()} of a plugin's player threw: logged, with Paper's {@code ServerExceptionEvent}. */
    default void tickFailed(UUID player, Throwable error) {}

    /** The server's tick count. */
    int tickCount();

    /** The player limit. */
    int maxPlayers();

    /** The entries of a registry in protocol id order (Soulshale's view; for the consistency check). */
    List<String> registryEntries(String registry);

    /** The text of a block state id ({@code minecraft:oak_log[axis=y]}); null for an unknown id. */
    String blockStateName(int id);

    /** The players Soulshale shows an entity of a world to (its tracker's viewers). */
    java.util.List<java.util.UUID> viewers(String dimension, java.util.UUID entity);

    /** The sea level of a world by dimension ({@code ServerLevel.getSeaLevel}, which mobs read when created). */
    int seaLevel(String dimension);

    /** What an entity mirror shows of a (non-player) entity. */
    record Entity(
            UUID uuid,
            String type,
            int entityId,
            String dimension,
            double x,
            double y,
            double z,
            float yaw,
            float pitch) {}

    /** The Bukkit object for a mirror ({@code CraftEntity}), null for an entity Soulshale does not have. */
    Object bukkitEntity(Object entity);

    /** The {@code CraftWorld} of a dimension. */
    Object bukkitWorld(String dimension);

    /**
     * Spigot's world settings of a dimension's shadow level ({@code Level.spigotConfig}, an
     * {@code org.spigotmc.SpigotWorldConfig}); null for none.
     */
    default Object spigotConfig(String dimension) {
        return null;
    }

    /** The {@code CraftServer}. */
    Object bukkitServer();

    /** A new empty persistent data container (Paper's {@code DirtyCraftPersistentDataContainer}); null without one. */
    default Object newPersistentData() {
        return null;
    }

    /**
     * NMS mode let go of much heap (Mojang's data fixer after its last use): a moment for the
     * layer's collection while nobody is online.
     */
    default void heapReleased() {}

    /**
     * The item in a slot of a player as SNBT ({@code /item} slot names: {@code container.5},
     * {@code player.cursor}, {@code enderchest.3}; {@code {}} for none); null when the calling
     * thread cannot read it now.
     */
    default String item(java.util.UUID player, String slot) {
        return null;
    }

    /**
     * A stamp of each of a player's first {@code count} stacks: the inventory (0 to 40), the
     * cursor, the crafting grid (4), the ender chest (27). Equal stamps are equal stacks, 0 is a
     * stack to read again; null when the server tells none.
     */
    default long[] itemStamps(java.util.UUID player, int count) {
        return null;
    }

    /** Puts an item (SNBT, {@code {}} for none) into a slot of a player; false when it cannot now. */
    default boolean setItem(java.util.UUID player, String slot, String snbt) {
        return false;
    }

    /**
     * Starts or stops calling {@link Nms#tick} at the start of every tick on the layer's server
     * thread (which may use every world).
     */
    default void ticking(boolean on) {}

    /**
     * Passes the serverbound packets of menus (clicks, closing, buttons) of every player to
     * {@link Nms#menuPacket} from now on; false when the server cannot.
     */
    default boolean listenMenus() {
        return false;
    }

    /**
     * A plugin opened a menu of its own for a player (the shadow server runs it): the server's
     * own open menu of the player closes. {@code shown}: the client was told to show it.
     */
    default void menuOpened(java.util.UUID player, boolean shown) {}

    /**
     * A player clicks in a plugin's menu ({@code ContainerInput} ordinal as {@code input}):
     * Bukkit's click event; false when a listener cancelled it. {@code endsDrag}: the click only
     * ends a drag the client did not finish.
     */
    default boolean menuClick(Object player, Object menu, int slot, int button, int input, boolean endsDrag) {
        return true;
    }

    /**
     * A player drags the cursor's stack over several slots of a plugin's menu: Bukkit's drag event
     * with the slots' stacks after it ({@code results}) and what is left ({@code rest}, both Mojang's
     * stacks). The stack to leave on the cursor ({@code rest} itself when no listener changed it);
     * null when a listener cancelled the drag.
     */
    default <T> T menuDrag(Object player, Object menu, boolean single, java.util.Map<Integer, T> results, T rest) {
        return rest;
    }

    /** A player's plugin menu closes (Bukkit's close event) for a {@code InventoryCloseEvent.Reason}. */
    default void menuClose(Object player, Object menu, String reason) {}

    /** The Bukkit view ({@code InventoryView}) of a menu that has no own. */
    default Object bukkitView(Object menu) {
        return null;
    }

    /**
     * Paper's {@code AbstractContainerMenu.transferTo}: a player ({@code CraftHumanEntity})
     * stops viewing the inventories of one menu's Bukkit view and views those of another's.
     */
    default void transferViewers(Object from, Object to, Object player) {}

    /** The folder of the main world's player data files ({@code players/data}); null for none. */
    default java.io.File playerDataDir() {
        return null;
    }

    /**
     * A player's saved data through Soulshale (its file, upgraded to the current format) as
     * uncompressed NBT with a named root; null when it has none.
     */
    default byte[] playerData(UUID player) {
        return null;
    }

    /**
     * Merges uncompressed NBT (a named root, current format) into an offline player's saved data
     * through Soulshale: its top-level keys replace those of the file, and the keys {@code gone}
     * leave it. False when refused (the player is online or joining).
     */
    default boolean savePlayerData(UUID player, byte[] nbt, java.util.List<String> gone) {
        return false;
    }

    /**
     * A plugin replaces a player's data file itself, by {@code nbt} (as in {@link #savePlayerData}).
     * False when the server does not take it: then the file is replaced, as on Paper.
     */
    default boolean playerFileReplaced(UUID player, byte[] nbt, java.util.List<String> gone) {
        return false;
    }

    /**
     * What Bukkit's part of a player saves with it, for a plugin's own Bukkit object of the player: its
     * persistent data and Paper's keys. Empty for every other object.
     */
    default net.minecraft.nbt.CompoundTag playerKeys(Object bukkit) {
        return new net.minecraft.nbt.CompoundTag();
    }

    /** The block entity at a position as SNBT with its id and position ({@code /data get block}); null without one. */
    default String blockEntity(String dimension, int x, int y, int z) {
        return null;
    }

    /** Merges SNBT into the block entity at a position ({@code /data merge block}); false without one. */
    default boolean mergeBlockEntity(String dimension, int x, int y, int z, String snbt) {
        return false;
    }

    /**
     * CraftBukkit's {@code CommandSourceStack.getBukkitSender()}: the Bukkit sender of a Mojang
     * command source (the one it was made for, else its entity, else the console).
     */
    default Object bukkitSender(Object stack) {
        return null;
    }

    /**
     * The result of Paper's entity or player selector argument in the form command libraries
     * read a parsed Minecraft selector in (cloud: public methods that take the command source and
     * return holders with {@code getBukkitEntity()}); the resolver itself without one.
     */
    default Object selection(Object resolver) {
        return resolver;
    }

    /** A world's spawn position {@code {x, y, z}}; null when unknown. */
    default int[] spawn(String dimension) {
        return null;
    }

    /**
     * A chunk as Vanilla's chunk NBT (a region file's record: named root, uncompressed), later:
     * captured on its world's owner (now when this thread is it, else in its next tick),
     * completed off it. Null when the chunk was never saved and is not loaded.
     */
    default java.util.concurrent.CompletableFuture<byte[]> chunkNbt(String dimension, int x, int z) {
        return java.util.concurrent.CompletableFuture.completedFuture(null);
    }

    /** Runs a task on the server's main thread in its next tick ({@code MinecraftServer.execute} from another thread). */
    default void runOnServer(Runnable task) {
        task.run();
    }

    /** A world's border {@code {centerX, centerZ, size}}; null when unknown. */
    default double[] border(String dimension) {
        return null;
    }

    /**
     * The chunk generator of a world's shadow level, given its dimension's Vanilla generator:
     * that one, or a wrapper when a plugin generates the world (CraftBukkit's).
     */
    default net.minecraft.world.level.chunk.ChunkGenerator chunkGenerator(
            String dimension,
            net.minecraft.server.level.ServerLevel level,
            net.minecraft.world.level.chunk.ChunkGenerator vanilla) {
        return vanilla;
    }

    /** The folder of a world's dimension, which has its {@code data} folder. */
    java.nio.file.Path dimensionFolder(String dimension);

    /** A world's seed. */
    default long seed(String dimension) {
        return 0;
    }

    /**
     * Spawns an entity in a world as {@code /summon} does (type, position, SNBT data without
     * id, position or UUID); null when it failed. A spawn the server queues (in a callback that
     * may not add entities now) answers network id 0 and the asked position; {@code Nms.numbered}
     * gives the id once it is added.
     */
    default Entity spawnEntity(String dimension, String type, double x, double y, double z, String snbt) {
        return null;
    }

    /**
     * Puts an entity on a vehicle {@link #spawnEntity} just made for a plugin that seated it first
     * ({@code startRiding} before {@code addNewEntity}): the mount events fire now, as Paper fires
     * them while the plugin seats it; false when one is cancelled or it cannot ride it.
     */
    default boolean mount(UUID rider, Entity vehicle) {
        return false;
    }

    /** Removes an entity from its world and forgets its mirror only on success. */
    void removeEntity(UUID entity);

    /**
     * A plugin's Mojang entity became the mirror of the entity Soulshale spawned for it (it has the
     * new entity's UUID): as on Paper, the plugin's own Bukkit object of it ({@code getBukkitEntity()}
     * of its class) is the entity's object wherever the layer hands it out.
     */
    default void adopted(Object entity) {}

    /**
     * A plugin set the invisible flag of a mirror in Mojang's way ({@code Entity.setInvisible}):
     * Soulshale's entity gets the flag, as Paper's entity would (sit plugins hide a lying player).
     */
    default void setInvisible(Object entity, boolean invisible) {}

    /** A plugin set the glowing tag of a mirror in Mojang's way ({@code Entity.setGlowingTag}). */
    default void setGlowingTag(Object entity, boolean glowing) {}

    /** A plugin set the flying (or walking) speed of a player's mirror in Mojang's way: the player has it. */
    default void setSpeed(UUID player, boolean flying, float speed) {}

    /**
     * {@code ServerPlayer.setGameMode(mode)} (its id) of a player's mirror, with the event as on
     * Paper; whether the player has another mode than before.
     */
    default boolean setGameMode(UUID player, int mode) {
        return false;
    }

    /** The Bukkit player says the message in chat, from any thread. */
    default void say(Object player, String message) {}

    /**
     * {@link #placeFake} answered for a player its world places at its next phase boundary (a call in an
     * event in the middle of the world's step): its Bukkit player answers from this data until it
     * joins.
     */
    default void placing(
            UUID id, String name, String dimension, double x, double y, double z, float yaw, float pitch) {}

    /** A player {@link #placing} named never joined: its Bukkit player goes. */
    default void placingFailed(UUID id) {}

    /** Moves a player (a plugin teleported its mirror); the server tells the client. */
    default void teleport(UUID player, String dimension, double x, double y, double z, float yaw, float pitch) {}

    /**
     * Paper's {@code internalTeleport}: the server moves the player without a teleport event
     * (skin plugins after their own respawn packet); a profile a plugin set on the mirror first.
     */
    default void internalTeleport(
            UUID player, String dimension, double x, double y, double z, float yaw, float pitch) {}

    /** {@code resetSentInfo}: the player's client gets its state from the server again ({@code players.refresh}). */
    default void resendState(UUID player) {}

    /** The properties of an online player's profile as a JSON array of {@code {name, value, signature}}; null when unknown. */
    default String profileProperties(UUID player) {
        return null;
    }

    /**
     * Creates a world for Paper's {@code ServerLevel} constructor, as Bukkit's {@code createWorld}
     * with a creator of {@code key}: its environment, seed, structures, {@code WorldType} name and
     * the plugin's generator (null: the server's); {@code worldData} is Paper's
     * {@code LoadedWorldData} (its hardcore flag). The new world's dimension; fails for a key
     * whose world is loaded.
     */
    default String createWorld(
            String key,
            org.bukkit.World.Environment environment,
            long seed,
            boolean structures,
            String type,
            org.bukkit.generator.ChunkGenerator generator,
            org.bukkit.generator.BiomeProvider biomeProvider,
            Object worldData) {
        throw new UnsupportedOperationException("Open Bukkit Layer: this server creates no worlds for plugins");
    }

    /** The main world's folder ({@code MinecraftServer.storageSource}); null when unknown. */
    default java.nio.file.Path levelDirectory() {
        return null;
    }

    /**
     * A compound of the server's command storage ({@code /data ... storage}) as uncompressed
     * NBT with a named root, an empty one when the id has none; null when the host has no
     * access to it.
     */
    default byte[] commandStorage(String id) {
        return null;
    }

    /** Replaces a compound of the server's command storage (an empty one removes it); false when the host has no access. */
    default boolean setCommandStorage(String id, byte[] nbt) {
        return false;
    }

    /** The ids of the server's command storage; null when the host has no access to it. */
    default List<String> commandStorageKeys() {
        return null;
    }

    /** A setting of server.properties as the server started with it; {@code fallback} without it. */
    default String setting(String key, String fallback) {
        return fallback;
    }

    /** The server's average tick time in milliseconds over its last ticks. */
    default double averageTickMillis() {
        return 0;
    }

    /** The server's last 100 tick durations in nanoseconds, newest first (0 = not run); null when unknown. */
    default long[] tickTimes() {
        return null;
    }

    /** Whether this thread may wait for a world's owner; a network thread may not. */
    default boolean mayWaitForWorld() {
        return true;
    }

    /** Reads one view on the owner so its parts come from the same world state. */
    default <T> T readWorld(String dimension, java.util.function.Supplier<T> read) {
        return read.get();
    }

    /** The mirror of a present entity in this dimension, or null if absent. */
    Object entity(String dimension, UUID uuid);

    /** As above, by network id. */
    Object entity(String dimension, int id);

    /** All mirrors in the world, restricted to entities touching the box when given. */
    List<Object> entities(String dimension, double[] box);

    /**
     * The blocks of a loaded chunk as they are now, read at once: per section from the lowest its
     * palette of block state ids and each block's index into it ({@code (y * 16 + z) * 16 + x},
     * null for a section of one state).
     */
    record ChunkBlocks(int[][] palettes, short[][] indices) {}

    /** Whole sections of Soulshale's chunks for writable chunk views; null on a server without them. */
    default ChunkHost chunks() {
        return null;
    }

    /** The data, place and riding of Soulshale's entities for their mirrors; null on a server without it. */
    default EntityHost entityData() {
        return null;
    }

    /** Whether a chunk is loaded ({@code ServerChunkCache.hasChunk}, Paper's {@code isChunkLoaded}); from any thread. */
    default boolean chunkLoaded(String dimension, int chunkX, int chunkZ) {
        return false;
    }

    /** Loads a chunk, or generates it, and waits for it; false when it cannot be loaded. */
    default boolean loadChunk(String dimension, int chunkX, int chunkZ) {
        return chunkLoaded(dimension, chunkX, chunkZ);
    }

    /** How far a chunk is loaded, what ticks in it included; never loads it, from any thread. */
    default net.minecraft.server.level.FullChunkStatus chunkStatus(String dimension, int chunkX, int chunkZ) {
        return net.minecraft.server.level.FullChunkStatus.INACCESSIBLE;
    }

    /** Whether a loaded chunk's stored entities are in the world ({@code Chunk.isEntitiesLoaded}). */
    default boolean entitiesLoaded(String dimension, int chunkX, int chunkZ) {
        return false;
    }

    /** Sends a block as it is now to the players who see its chunk ({@code ServerChunkCache.blockChanged}). */
    default void resendBlock(String dimension, int x, int y, int z) {}

    /**
     * The blocks of a loaded chunk ({@code ServerChunkCache.getChunkNow}, Orebfuscator); null when
     * it is not loaded.
     */
    default ChunkBlocks chunkBlocks(String dimension, int chunkX, int chunkZ) {
        return null;
    }

    /**
     * Whether a chunk is loaded, with the positions {@code {x, y, z, ...}} of its block entities
     * ({@code ServerLevel.getChunkIfLoaded}); null when it is not loaded.
     */
    default int[] blockEntities(String dimension, int chunkX, int chunkZ) {
        return null;
    }

    /**
     * A plugin put an attribute the entity's type does not have into its mirror's attribute map
     * (MythicMobs): the entity gets it in Soulshale too ({@code Attributable.registerAttribute}).
     */
    default void registerAttribute(UUID entity, String attribute) {}

    /** The highest value of an attribute on the server; NaN when the server does not say it. */
    default double attributeMax(String attribute) {
        return Double.NaN;
    }

    /**
     * Sets the highest value of an attribute for the whole server ({@link AttributeMaxima}, any
     * thread); false when the server cannot or does not take it.
     */
    default boolean attributeMax(String attribute, double max) {
        return false;
    }

    /**
     * A recipe a plugin adds to Mojang's recipe manager ({@code RecipeManager.addRecipe},
     * Paper): true when Soulshale took it as a Bukkit recipe.
     */
    default boolean addRecipe(Object holder) {
        return false;
    }

    /**
     * A command (a {@code LiteralCommandNode} of Mojang's source) a plugin adds to Mojang's command
     * tree ({@code Commands.upstreamDispatcher}, Paper).
     */
    default void registerCommand(Object node) {}

    /**
     * The proxy in front of the server: which forwarding is on, whether the proxy checks the players'
     * accounts, and whether anybody does ({@code onlineMode}).
     */
    record ProxySetup(boolean bungeeCord, boolean velocity, boolean proxyChecksAccounts, boolean onlineMode) {}

    default ProxySetup proxySetup() {
        return new ProxySetup(false, false, true, true);
    }
}

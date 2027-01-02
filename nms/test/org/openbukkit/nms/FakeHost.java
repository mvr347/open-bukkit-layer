// SPDX-License-Identifier: Apache-2.0
package org.openbukkit.nms;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import net.minecraft.server.level.ClientInformation;
import net.minecraft.server.level.FullChunkStatus;
import net.minecraft.world.level.block.Block;

/** A host with three worlds and one player at (1.5, 70, 1.5); records sent packets. */
final class FakeHost implements LayerStartSelfTest.CommandHost {
    @Override
    public io.papermc.paper.mods.ModList connectionMods(long connection) {
        throw new UnsupportedOperationException();
    }

    /** The entities of the server for their mirrors; null for none. */
    EntityHost entityData;

    @Override
    public EntityHost entityData() {
        return entityData;
    }

    /** The player data plugins saved last. */
    byte[] savedPlayer;

    /** The keys that left the data with it. */
    java.util.List<String> goneKeys;

    /** What every player's data is; null for none. */
    byte[] storedPlayer;

    @Override
    public byte[] playerData(java.util.UUID player) {
        return storedPlayer;
    }

    @Override
    public boolean savePlayerData(java.util.UUID player, byte[] nbt, java.util.List<String> gone) {
        savedPlayer = nbt;
        goneKeys = gone;
        return true;
    }

    /** What Bukkit's part of a player is saved with. */
    net.minecraft.nbt.CompoundTag playerKeys = new net.minecraft.nbt.CompoundTag();

    @Override
    public net.minecraft.nbt.CompoundTag playerKeys(Object bukkit) {
        return playerKeys;
    }

    /** Entities a new attribute was registered on, and which one ({@code null minecraft:luck}). */
    final java.util.List<String> registered = new java.util.concurrent.CopyOnWriteArrayList<>();

    @Override
    public void registerAttribute(java.util.UUID entity, String attribute) {
        registered.add(entity + " " + attribute);
    }

    final SelfTestChunkViews.Host chunks = new SelfTestChunkViews.Host();

    @Override
    public ChunkHost chunks() {
        return chunks;
    }

    @Override
    public boolean chunkLoaded(String dimension, int chunkX, int chunkZ) {
        return chunks.running;
    }

    /** From chunk 0, 0 eastwards: entities tick, blocks tick, loaded, then nothing is loaded. */
    @Override
    public FullChunkStatus chunkStatus(String dimension, int chunkX, int chunkZ) {
        return chunkZ != 0
                ? FullChunkStatus.INACCESSIBLE
                : switch (chunkX) {
                    case 0 -> FullChunkStatus.ENTITY_TICKING;
                    case 1 -> FullChunkStatus.BLOCK_TICKING;
                    case 2 -> FullChunkStatus.FULL;
                    default -> FullChunkStatus.INACCESSIBLE;
                };
    }

    @Override
    public boolean entitiesLoaded(String dimension, int chunkX, int chunkZ) {
        return chunkStatus(dimension, chunkX, chunkZ) != FullChunkStatus.INACCESSIBLE;
    }

    private int nextId = 1_000_000;
    volatile UUID creative;

    @Override
    public void log(int level, String message) {
        System.out.println("[NMS] " + message);
    }

    private final Thread serverThread = Thread.currentThread();

    @Override
    public boolean isServerThread() {
        return Thread.currentThread() == serverThread;
    }

    /** Takes the tasks for the time between ticks; null: they are dropped. */
    java.util.Queue<Runnable> between;

    @Override
    public void betweenTicks(Runnable task) {
        java.util.Queue<Runnable> tasks = between;
        if (tasks != null) {
            tasks.add(task);
        }
    }

    /** Entities plugins added to a shadow level, by type. */
    final List<String> spawned = new CopyOnWriteArrayList<>();

    @Override
    public Entity spawnEntity(String dimension, String type, double x, double y, double z, String snbt) {
        spawned.add(type);
        return new Entity(UUID.randomUUID(), type, reserveEntityIds(1), dimension, x, y, z, 0, 0);
    }

    @Override
    public void removeEntity(UUID entity) {
        Mirrors.removed(entity);
    }

    @Override
    public synchronized int reserveEntityIds(int count) {
        int first = nextId;
        nextId += count;
        return first;
    }

    @Override
    public Path levelDirectory() {
        return Path.of("selftest-world");
    }

    @Override
    public int[] blockEntities(String dimension, int chunkX, int chunkZ) {
        return chunkX == 0 && chunkZ == 0 ? new int[0] : null;
    }

    /** The threads {@link #sendPacket} was called on, in the order of the packets. */
    final List<Thread> senders = new CopyOnWriteArrayList<>();

    @Override
    public void sendPacket(UUID player, byte[] body) {
        senders.add(Thread.currentThread());
        SelfTest.SENT.computeIfAbsent(player, k -> new CopyOnWriteArrayList<>()).add(body);
    }

    /** The players {@link #kick} was called for. */
    final List<UUID> kicked = new CopyOnWriteArrayList<>();

    @Override
    public void kick(UUID player, String reasonJson) {
        kicked.add(player);
    }

    @Override
    public boolean receiveConnection(long connection, byte[] body) {
        SelfTest.RECEIVED.add(body);
        return true;
    }

    @Override
    public boolean packetTap(boolean on) {
        return true;
    }

    java.nio.file.Path worldFolder;

    @Override
    public java.nio.file.Path dimensionFolder(String dimension) {
        return worldFolder.resolve(dimension.replace(':', '/'));
    }

    @Override
    public List<World> worlds() {
        return List.of(
                new World("minecraft:overworld", "minecraft:overworld"),
                new World("minecraft:the_nether", "minecraft:the_nether"));
    }

    @Override
    public Player player(UUID uuid) {
        Player placed = this.placed.get(uuid);
        if (placed != null) {
            return placed;
        }
        if (waiting.containsKey(uuid)) {
            return null;
        }
        return new Player(
                uuid,
                "Tester",
                42,
                "minecraft:overworld",
                1.5,
                70,
                1.5,
                0,
                0,
                uuid.equals(creative) ? 1 : 0,
                20,
                null,
                null,
                12,
                new ClientInformation(
                        "en_us",
                        12,
                        net.minecraft.world.entity.player.ChatVisiblity.FULL,
                        true,
                        0x7f,
                        net.minecraft.world.entity.HumanoidArm.LEFT,
                        false,
                        true,
                        net.minecraft.server.level.ParticleStatus.ALL),
                false,
                false);
    }

    /** The players a plugin placed itself ({@link #placeFake}), as Soulshale has them. */
    final Map<UUID, Player> placed = new ConcurrentHashMap<>();
    /** {@link #placeFake} as in an event inside the world's step: placed after the tick. */
    volatile boolean later;
    /** The players {@link #later} placed that Soulshale places after the tick. */
    final Map<UUID, Player> waiting = new ConcurrentHashMap<>();
    /** {@link #placing} and {@link #placingFailed} calls: {@code placing <uuid>}, {@code failed <uuid>}. */
    final List<String> placings = new CopyOnWriteArrayList<>();

    @Override
    public void placing(UUID id, String name, String dimension, double x, double y, double z, float yaw, float pitch) {
        placings.add("placing " + id);
    }

    @Override
    public void placingFailed(UUID id) {
        placings.add("failed " + id);
    }
    /** The serverbound bodies fed into players' connections ({@link #receivePacket}). */
    final List<byte[]> fed = new CopyOnWriteArrayList<>();

    @Override
    public int placeFake(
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
        Player at = at(player(UUID.randomUUID()), id, name, 77, dimension, x, y, z);
        (later ? waiting : placed).put(id, at);
        return 0;
    }

    /** {@code info} as the player {@code id} at a position. */
    static Player at(Player info, UUID id, String name, int entityId, String dimension, double x, double y, double z) {
        return new Player(
                id,
                name,
                entityId,
                dimension,
                x,
                y,
                z,
                0,
                0,
                info.gameMode(),
                info.ping(),
                null,
                null,
                info.viewDistance(),
                info.client(),
                false,
                false);
    }

    @Override
    public boolean removeFake(UUID id) {
        return placed.remove(id) != null;
    }

    @Override
    public boolean receivePacket(UUID player, byte[] body) {
        fed.add(body);
        return true;
    }

    /** The server's highest attribute values other than Vanilla's. */
    final Map<String, Double> maxima = new ConcurrentHashMap<>(Map.of("minecraft:attack_damage", 4000.0));

    @Override
    public double attributeMax(String attribute) {
        return maxima.getOrDefault(attribute, Double.NaN);
    }

    @Override
    public boolean attributeMax(String attribute, double max) {
        if (!Double.isFinite(max)) {
            return false;
        }
        maxima.put(attribute, max);
        return true;
    }

    /** The flags plugins set on mirrors in Mojang's way: {@code invisible <uuid> <value>}. */
    final List<String> flags = new CopyOnWriteArrayList<>();

    @Override
    public void setInvisible(Object entity, boolean invisible) {
        flags.add("invisible " + ((net.minecraft.world.entity.Entity) entity).getUUID() + " " + invisible);
    }

    @Override
    public void setGlowingTag(Object entity, boolean glowing) {
        flags.add("glowing " + ((net.minecraft.world.entity.Entity) entity).getUUID() + " " + glowing);
    }

    @Override
    public List<UUID> onlinePlayers() {
        return List.of();
    }

    @Override
    public boolean online(UUID uuid) {
        return false;
    }

    @Override
    public int blockState(String dimension, int x, int y, int z) {
        if (chunks.running) {
            return Block.getId(SelfTestChunkViews.Host.block(x, y, z));
        }
        return 1;
    }

    @Override
    public boolean setBlockState(String dimension, int x, int y, int z, int state) {
        return false;
    }

    @Override
    public Object entity(String dimension, UUID uuid) {
        return Mirrors.byUuid(uuid);
    }

    @Override
    public Object entity(String dimension, int id) {
        return Mirrors.byNetworkId(id);
    }

    @Override
    public List<Object> entities(String dimension, double[] box) {
        return new java.util.ArrayList<>(Mirrors.in(Nms.level(dimension)));
    }

    @Override
    public long[] time(String dimension) {
        return new long[] {0, 0};
    }

    @Override
    public int difficulty(String dimension) {
        return 2;
    }

    @Override
    public int opLevel(UUID player) {
        return 0;
    }

    @Override
    public int tickCount() {
        return 0;
    }

    @Override
    public int maxPlayers() {
        return 20;
    }

    @Override
    public List<String> registryEntries(String registry) {
        return null;
    }

    @Override
    public String blockStateName(int id) {
        return id < Block.BLOCK_STATE_REGISTRY.size()
                ? net.minecraft.commands.arguments.blocks.BlockStateParser.serialize(Block.stateById(id))
                : null;
    }

    @Override
    public int seaLevel(String dimension) {
        return 63;
    }

    @Override
    public java.util.List<java.util.UUID> viewers(String dimension, java.util.UUID entity) {
        return java.util.List.of();
    }

    /** The Bukkit player of every mirror while a test sets it. */
    volatile org.bukkit.entity.Player viewer;

    @Override
    public Object bukkitEntity(Object entity) {
        return viewer;
    }

    @Override
    public Object bukkitWorld(String dimension) {
        return null;
    }

    @Override
    public Object bukkitServer() {
        return null;
    }
}

// SPDX-License-Identifier: Apache-2.0
package org.openbukkit.nms;

import com.mojang.authlib.services.MinecraftServicesDiscoveryService;
import java.io.File;
import java.net.Proxy;
import java.util.Optional;
import net.minecraft.server.ServerScoreboard;
import net.minecraft.server.Services;
import net.minecraft.server.dedicated.DedicatedServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.TextFilter;
import net.minecraft.world.item.crafting.RecipeManager;
import net.minecraft.world.level.GameType;

/**
 * The one {@code MinecraftServer} plugins see ({@code MinecraftServer.getServer()},
 * {@code CraftServer.getServer()}): created without its constructor, with the registries, the
 * levels and the player list filled in. It runs no world and no tick; what it reports comes from
 * Soulshale.
 */
final class ShadowServer extends DedicatedServer {
    private volatile ServerScoreboard scoreboard;
    private volatile Services services;

    private ShadowServer() {
        super(null, null, null, null, Optional.empty(), null, null, null, null, null);
        throw new AssertionError("allocated, never constructed");
    }

    @Override
    public boolean isSameThread() {
        return Nms.host().isServerThread();
    }

    /**
     * Where Mojang's packet handlers check their thread ({@code PacketUtils.ensureRunningOnSameThread}).
     * While plugins placed players ({@link FakePlayers}), every handler asks {@code
     * scheduleIfPossible}: what a plugin feeds a placed player's listener (a bot's clicks) is its
     * client's input and goes to Soulshale, which handles it with the player's real inventory and
     * world; the rest runs at once as before.
     */
    private static final net.minecraft.network.PacketProcessor PROCESSOR =
            new net.minecraft.network.PacketProcessor(null) {
                @Override
                public boolean isSameThread() {
                    boolean server = Nms.host().isServerThread();
                    return server && (!FakePlayers.any() || DIRECT.get()[0]);
                }

                @Override
                public <T extends net.minecraft.network.PacketListener & net.minecraft.network.PacketProcessor.Handler>
                        void scheduleIfPossible(T listener, net.minecraft.network.protocol.Packet<? super T> packet) {
                    if (listener instanceof net.minecraft.server.network.ServerGamePacketListenerImpl game
                            && FakePlayers.input(game.player, packet)) {
                        return;
                    }
                    if (Nms.host().isServerThread()) {
                        handleNow(listener, packet);
                        return;
                    }
                    super.scheduleIfPossible(listener, packet);
                }
            };

    /** The server thread runs a packet handler at once ({@link #handleNow}). */
    private static final ThreadLocal<boolean[]> DIRECT = ThreadLocal.withInitial(() -> new boolean[1]);

    /** Runs Mojang's handler of a packet now, on the server thread ({@link ShadowMenus}). */
    static <T extends net.minecraft.network.PacketListener> void handleNow(
            T listener, net.minecraft.network.protocol.Packet<? super T> packet) {
        boolean[] direct = DIRECT.get();
        boolean was = direct[0];
        direct[0] = true;
        try {
            packet.handle(listener);
        } finally {
            direct[0] = was;
        }
    }

    @Override
    public net.minecraft.network.PacketProcessor packetProcessor() {
        return PROCESSOR;
    }

    /** Tasks other threads hand the server ({@code execute}, {@code submit}) run in the server's next tick. */
    @Override
    public void schedule(net.minecraft.server.TickTask task) {
        Nms.host().runOnServer(task);
    }

    private volatile net.minecraft.world.level.levelgen.WorldGenSettings worldGen;
    private volatile int worldGenLevels;

    /**
     * The overworld's seed (what {@code ServerLevel.getSeed} reads), structures on and no bonus
     * chest; the dimensions of the default world preset with the generators of the levels that
     * exist (Pl3xMap reads the seed, others the dimensions). Built again when levels come or go.
     */
    @Override
    public net.minecraft.world.level.levelgen.WorldGenSettings getWorldGenSettings() {
        net.minecraft.world.level.levelgen.WorldGenSettings w = worldGen;
        int count = levels().size();
        if (w == null || worldGenLevels != count) {
            var dimensions = new java.util.LinkedHashMap<
                    net.minecraft.resources.ResourceKey<net.minecraft.world.level.dimension.LevelStem>,
                    net.minecraft.world.level.dimension.LevelStem>(Nms.registries()
                    .lookupOrThrow(net.minecraft.core.registries.Registries.WORLD_PRESET)
                    .getOrThrow(net.minecraft.world.level.levelgen.presets.WorldPresets.NORMAL)
                    .value()
                    .createWorldDimensions()
                    .dimensions());
            for (net.minecraft.server.level.ServerLevel level : levels().values()) {
                dimensions.put(
                        net.minecraft.resources.ResourceKey.create(
                                net.minecraft.core.registries.Registries.LEVEL_STEM,
                                level.dimension().identifier()),
                        new net.minecraft.world.level.dimension.LevelStem(
                                level.dimensionTypeRegistration(),
                                level.getChunkSource().getGenerator()));
            }
            w = new net.minecraft.world.level.levelgen.WorldGenSettings(
                    new net.minecraft.world.level.levelgen.WorldOptions(
                            Nms.host().seed("minecraft:overworld"), true, false),
                    new net.minecraft.world.level.levelgen.WorldDimensions(dimensions));
            worldGen = w;
            worldGenLevels = count;
        }
        return w;
    }

    @SuppressWarnings("unchecked")
    private java.util.Map<
                    net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level>,
                    net.minecraft.server.level.ServerLevel>
            levels() {
        return (java.util.Map<
                        net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level>,
                        net.minecraft.server.level.ServerLevel>)
                Fields.get(this, net.minecraft.server.MinecraftServer.class, "levels");
    }

    @Override
    public net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplateManager
            getStructureTemplateManager() {
        return Nms.structureTemplates();
    }

    @Override
    public GameType getDefaultGameType() {
        return GameType.SURVIVAL;
    }

    @Override
    public GameType getForcedGameType() {
        return null;
    }

    @Override
    public TextFilter createTextFilterForPlayer(ServerPlayer player) {
        return TextFilter.DUMMY;
    }

    @Override
    public net.minecraft.server.packs.resources.ResourceManager getResourceManager() {
        return Nms.resourceManager();
    }

    private volatile net.minecraft.world.level.storage.SavedDataStorage dataStorage;

    /**
     * Saved data of plugins' own types in the world's {@code data} folder; it takes Mojang's data
     * fixer only when old data needs upgrading ({@link DataFixerLease}).
     */
    @Override
    public net.minecraft.world.level.storage.SavedDataStorage getDataStorage() {
        var d = dataStorage;
        if (d == null) {
            synchronized (this) {
                if (dataStorage == null) {
                    dataStorage = new PluginDataStorage(Nms.dataDir(), registryAccess());
                }
                d = dataStorage;
            }
        }
        return d;
    }

    /**
     * Mojang's saved data store for plugins' own types only: the game's ({@code minecraft:} map
     * ids, raids, world border) are Soulshale's files, which a second writer would overwrite.
     */
    private static final class PluginDataStorage extends net.minecraft.world.level.storage.SavedDataStorage {
        PluginDataStorage(java.nio.file.Path dir, net.minecraft.core.HolderGetter.Provider registries) {
            super(dir, LAZY_FIXER, registries);
        }

        private static void own(net.minecraft.world.level.saveddata.SavedDataType<?> type) {
            if ("minecraft".equals(type.id().getNamespace())) {
                throw new UnsupportedOperationException("the game's saved data " + type.id() + " is the server's own");
            }
        }

        @Override
        public <T extends net.minecraft.world.level.saveddata.SavedData> T computeIfAbsent(
                net.minecraft.world.level.saveddata.SavedDataType<T> type) {
            own(type);
            return super.computeIfAbsent(type);
        }

        @Override
        public <T extends net.minecraft.world.level.saveddata.SavedData> T get(
                net.minecraft.world.level.saveddata.SavedDataType<T> type) {
            own(type);
            return super.get(type);
        }

        @Override
        public <T extends net.minecraft.world.level.saveddata.SavedData> void set(
                net.minecraft.world.level.saveddata.SavedDataType<T> type, T data) {
            own(type);
            super.set(type, data);
        }
    }

    private volatile HostCommandStorage commandStorage;

    /** Soulshale's command storage ({@code /data ... storage}), the one copy of it. */
    @Override
    public net.minecraft.world.level.storage.CommandStorage getCommandStorage() {
        var c = commandStorage;
        if (c == null) {
            synchronized (this) {
                if (commandStorage == null) {
                    commandStorage = new HostCommandStorage();
                }
                c = commandStorage;
            }
        }
        return c;
    }

    /**
     * The command storage of the server: each {@code get} reads the compound from Soulshale, each
     * {@code set} replaces it there (Soulshale saves it with the world). Changes to a compound
     * count once it is {@code set}, as plugins do it on Paper. A host without the command
     * storage calls keeps the compounds in memory only.
     */
    private static final class HostCommandStorage extends net.minecraft.world.level.storage.CommandStorage {
        private final java.util.Map<net.minecraft.resources.Identifier, net.minecraft.nbt.CompoundTag> local =
                new java.util.concurrent.ConcurrentHashMap<>();

        HostCommandStorage() {
            super(null);
        }

        @Override
        public net.minecraft.nbt.CompoundTag get(net.minecraft.resources.Identifier id) {
            byte[] nbt = Nms.host().commandStorage(id.toString());
            if (nbt == null) {
                net.minecraft.nbt.CompoundTag tag = local.get(id);
                return tag != null ? tag : new net.minecraft.nbt.CompoundTag();
            }
            try {
                return net.minecraft.nbt.NbtIo.read(
                        new java.io.DataInputStream(new java.io.ByteArrayInputStream(nbt)),
                        net.minecraft.nbt.NbtAccounter.unlimitedHeap());
            } catch (java.io.IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
        }

        @Override
        public void set(net.minecraft.resources.Identifier id, net.minecraft.nbt.CompoundTag contents) {
            var out = new java.io.ByteArrayOutputStream();
            try {
                net.minecraft.nbt.NbtIo.write(contents, new java.io.DataOutputStream(out));
            } catch (java.io.IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
            if (Nms.host().setCommandStorage(id.toString(), out.toByteArray())) {
                return;
            }
            if (contents.isEmpty()) {
                local.remove(id);
            } else {
                local.put(id, contents);
            }
        }

        @Override
        public java.util.stream.Stream<net.minecraft.resources.Identifier> keys() {
            java.util.List<String> ids = Nms.host().commandStorageKeys();
            if (ids == null) {
                return java.util.List.copyOf(local.keySet()).stream();
            }
            return ids.stream()
                    .map(net.minecraft.resources.Identifier::tryParse)
                    .filter(java.util.Objects::nonNull);
        }
    }

    /** Mojang's data fixer (WorldEdit's schematics, Polar's chunks), taken on first use. */
    @Override
    public com.mojang.datafixers.DataFixer getFixerUpper() {
        return LAZY_FIXER;
    }

    /** Soulshale's average tick time ({@code /tps}, TAB's MSPT). */
    @Override
    public long getAverageTickTimeNanos() {
        return Math.round(Nms.host().averageTickMillis() * 1_000_000.0);
    }

    @Override
    public boolean usesAuthentication() {
        return ((org.bukkit.Server) Nms.host().bukkitServer()).getOnlineMode();
    }

    /**
     * {@code command-spam-threshold-seconds} of server.properties: Mojang's game listener reads it
     * when it is built (a plugin's listener of an NPC's connection, NpcPlugin).
     */
    @Override
    public int getCommandSpamThresholdSeconds() {
        return seconds("command-spam-threshold-seconds");
    }

    /** {@code chat-spam-threshold-seconds} of server.properties, as {@link #getCommandSpamThresholdSeconds}. */
    @Override
    public int getChatSpamThresholdSeconds() {
        return seconds("chat-spam-threshold-seconds");
    }

    /** A threshold of server.properties in seconds; Vanilla's default 10 without it or when it is no number. */
    private static int seconds(String key) {
        try {
            return Integer.parseInt(Nms.host().setting(key, "10").trim());
        } catch (NumberFormatException e) {
            return 10;
        }
    }

    /**
     * server.properties as the server started with it ({@link ShadowSettings}; BlockReports reads
     * {@code enforceSecureProfile}). Soulshale reads its settings itself: a value a plugin changes
     * here does not reach it.
     */
    @Override
    public net.minecraft.server.dedicated.DedicatedServerProperties getProperties() {
        return settings().getProperties();
    }

    /** {@code DedicatedServer.settings}, set when the server starts ({@link Nms}), else now. */
    private ShadowSettings settings() {
        Object settings = Fields.get(this, DedicatedServer.class, "settings");
        if (settings instanceof ShadowSettings s) {
            return s;
        }
        synchronized (this) {
            settings = Fields.get(this, DedicatedServer.class, "settings");
            if (settings instanceof ShadowSettings s) {
                return s;
            }
            ShadowSettings s = new ShadowSettings(java.nio.file.Path.of("server.properties"));
            Fields.set(this, DedicatedServer.class, "settings", s);
            return s;
        }
    }

    /** Vanilla's default of {@code sync-chunk-writes}: Soulshale writes its chunks itself. */
    @Override
    public boolean forceSynchronousWrites() {
        return true;
    }

    /** Mojang's data fixer, looked up on each use so the lease can release it. */
    private static final com.mojang.datafixers.DataFixer LAZY_FIXER = new com.mojang.datafixers.DataFixer() {
        @Override
        public <T> com.mojang.serialization.Dynamic<T> update(
                com.mojang.datafixers.DSL.TypeReference type,
                com.mojang.serialization.Dynamic<T> input,
                int version,
                int newVersion) {
            return net.minecraft.util.datafix.DataFixers.getDataFixer().update(type, input, version, newVersion);
        }

        @Override
        public com.mojang.datafixers.schemas.Schema getSchema(int key) {
            return net.minecraft.util.datafix.DataFixers.getDataFixer().getSchema(key);
        }
    };

    @Override
    public net.minecraft.server.ServerAdvancementManager getAdvancements() {
        return Nms.advancements();
    }

    private volatile net.minecraft.world.clock.ServerClockManager clocks;

    /**
     * The world clocks at Soulshale's day time of their dimension (the overworld's and the End's),
     * read on each call; the shadow server runs no clock of its own.
     */
    @Override
    public net.minecraft.world.clock.ServerClockManager clockManager() {
        var c = clocks;
        if (c == null) {
            synchronized (this) {
                if (clocks == null) {
                    var created = net.minecraft.world.clock.ServerClockManager.TYPE
                            .constructor()
                            .get();
                    created.init(this);
                    clocks = created;
                }
                c = clocks;
            }
        }
        for (var clock : registryAccess()
                .lookupOrThrow(net.minecraft.core.registries.Registries.WORLD_CLOCK)
                .listElements()
                .toList()) {
            String dimension = clock.key().identifier().toString();
            long[] time;
            try {
                time = Nms.host().time(dimension);
            } catch (IllegalArgumentException noWorld) {
                continue;
            }
            c.getInstance(clock).loadFrom(new net.minecraft.world.clock.ClockState(time[1], 0.0F, 1.0F, false));
        }
        return c;
    }

    @Override
    public RecipeManager getRecipeManager() {
        return Nms.recipes();
    }

    /** Mojang's own command dispatcher (BetterHud registers its commands there while it loads). */
    @Override
    public net.minecraft.commands.Commands getCommands() {
        return Nms.commands();
    }

    @Override
    public net.minecraft.server.ReloadableServerRegistries.Holder reloadableRegistries() {
        return Nms.fullRegistries();
    }

    @Override
    public int getTickCount() {
        return Nms.host().tickCount();
    }

    @Override
    public int getPlayerCount() {
        return getPlayerList().getPlayerCount();
    }

    @Override
    public ServerScoreboard getScoreboard() {
        ServerScoreboard s = scoreboard;
        if (s == null) {
            synchronized (this) {
                if (scoreboard == null) {
                    scoreboard = new ServerScoreboard(this);
                }
                s = scoreboard;
            }
        }
        return s;
    }

    @Override
    public boolean isSingleplayerOwner(net.minecraft.server.players.NameAndId nameAndId) {
        return false;
    }

    @Override
    public net.minecraft.server.permissions.LevelBasedPermissionSet getProfilePermissions(
            net.minecraft.server.players.NameAndId nameAndId) {
        int level = Math.clamp(Nms.host().opLevel(nameAndId.id()), 0, 4);
        return net.minecraft.server.permissions.LevelBasedPermissionSet.forLevel(
                net.minecraft.server.permissions.PermissionLevel.values()[level]);
    }

    /** Soulshale has chosen who sees what; the trackers of the shadow levels take the ranges as they are. */
    @Override
    public int getScaledTrackingDistance(int range) {
        return range;
    }

    /** There is no {@code WorldData}: the respawn dimension is the overworld ({@code createCommandSourceStack}). */
    @Override
    public net.minecraft.server.level.ServerLevel findRespawnDimension() {
        return overworld();
    }

    /** The overworld's rules: there is no server-wide copy ({@link ShadowGameRules}). */
    @Override
    public net.minecraft.world.level.gamerules.GameRules getGameRules() {
        return overworld().getGameRules();
    }

    @Override
    public net.minecraft.world.level.storage.LevelData.RespawnData getRespawnData() {
        return overworld().getLevelData().getRespawnData();
    }

    @Override
    public boolean isDedicatedServer() {
        return true;
    }

    @Override
    public boolean isRunning() {
        return true;
    }

    /**
     * Mojang's services as Vanilla's {@code Main} creates them (session service, profile
     * repository, name cache), on first use: Mojang's discovery falls back to offline itself, so
     * they work in online and offline mode. The name cache lives in the layer's folder.
     */
    @Override
    public Services services() {
        Services s = services;
        if (s == null) {
            synchronized (this) {
                if (services == null) {
                    File dir = new File(System.getProperty("openbukkit.jvm.dir", "."));
                    services = Services.create(
                            MinecraftServicesDiscoveryService.create(
                                    Proxy.NO_PROXY,
                                    net.minecraft.SharedConstants.getCurrentVersion()
                                            .id()),
                            dir);
                }
                s = services;
            }
        }
        return s;
    }
}

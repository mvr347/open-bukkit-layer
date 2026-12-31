// SPDX-License-Identifier: Apache-2.0
package org.openbukkit.nms;

import java.io.PrintStream;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import net.minecraft.SharedConstants;
import net.minecraft.commands.CommandBuildContext;
import net.minecraft.commands.Commands;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.LayeredRegistryAccess;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.component.DataComponentInitializers;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.ProtocolInfo;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.protocol.game.ClientGamePacketListener;
import net.minecraft.network.protocol.game.GameProtocols;
import net.minecraft.network.protocol.game.ServerGamePacketListener;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.RegistryDataLoader;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.RegistryLayer;
import net.minecraft.server.ReloadableServerRegistries;
import net.minecraft.server.ServerAdvancementManager;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.packs.PackResources;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.repository.PackRepository;
import net.minecraft.server.packs.repository.ServerPacksSource;
import net.minecraft.server.packs.resources.CloseableResourceManager;
import net.minecraft.server.packs.resources.MultiPackResourceManager;
import net.minecraft.server.players.PlayerList;
import net.minecraft.tags.TagLoader;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.flag.FeatureFlagSet;
import net.minecraft.world.item.crafting.RecipeManager;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.presets.WorldPresets;
import net.minecraft.world.level.storage.PlayerDataStorage;
import net.minecraft.world.level.validation.DirectoryValidator;

/**
 * NMS mode: Mojang's real classes on top of Soulshale, without a second simulation. Two steps:
 * {@link #bootstrap} (Mojang's built-in registries; no server needed, may run while Soulshale
 * starts) and {@link #start} (the data-driven registries and tags from the same data packs
 * Soulshale loaded, a consistency check against Soulshale's registries, the shadow
 * {@code MinecraftServer} with a {@code ServerLevel} per world). Players and entities are
 * {@link Mirrors}; effects go through {@link NmsHost}.
 */
public final class Nms {
    private Nms() {}

    private static volatile NmsHost host;
    private static volatile RegistryAccess.Frozen registries;
    private static volatile OnDemand<RecipeManager> recipes;
    private static volatile OnDemand<LootData> loot;
    private static Commands commands;
    private static volatile FeatureFlagSet features;
    private static volatile ShadowServer server;
    private static volatile PlayerDataStorage playerIo;
    /** The shadow server object before {@link #start} fills it in ({@link #allocate}). */
    private static volatile ShadowServer allocated;

    private static volatile ProtocolInfo<ClientGamePacketListener> clientbound;
    private static volatile ProtocolInfo<ServerGamePacketListener> serverbound;
    /** Counted down when {@link #start} ends, whether the shadow server started or not. */
    private static final CountDownLatch STARTED = new CountDownLatch(1);

    private static final Map<String, ShadowLevel> LEVELS = new ConcurrentHashMap<>();

    /** Mojang's static bootstrap (built-in registries, version). Once; any thread. */
    public static synchronized void bootstrap(NmsHost host) {
        if (Nms.host != null) {
            return;
        }
        Nms.host = host;
        PrintStream out = System.out;
        PrintStream err = System.err;
        try {
            SharedConstants.tryDetectVersion();
            // Mojang's development check that every entity and block entity type has a data
            // fixer schema: it builds the whole data fixer at bootstrap (tens of MiB and seconds)
            // and discards the result. A plugin that fixes old data builds it when it asks.
            SharedConstants.CHECK_DATA_FIXER_SCHEMA = false;
            Bootstrap.bootStrap();
            AttributeMaxima.start(host);
        } finally {
            // Mojang's bootstrap routes System.out/err to its logger; the layer keeps its own.
            System.setOut(out);
            System.setErr(err);
        }
    }

    /**
     * Loads the data-driven registries from the world's data packs, checks them against
     * Soulshale's and creates the shadow server and its levels.
     *
     * @param datapacks the world's {@code datapacks} folder
     * @param packs the selected pack ids in load order (as in {@code level.dat})
     * @return the differences to Soulshale's registries; empty when consistent (only then the
     *     shadow server exists)
     */
    public static synchronized List<String> start(Path datapacks, List<String> packs) throws Exception {
        try {
            return startShadow(datapacks, packs);
        } finally {
            STARTED.countDown();
        }
    }

    /**
     * Mojang's play codec of clientbound packets once {@link #start} ended; waits up to {@code
     * millis} for it (a client connects while the plugins load: on Paper the server listens only
     * once the registries are loaded). Null when the shadow server did not start.
     */
    static ProtocolInfo<ClientGamePacketListener> awaitClientbound(long millis) {
        try {
            if (!STARTED.await(millis, TimeUnit.MILLISECONDS)) {
                return null;
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        }
        return clientbound;
    }

    private static List<String> startShadow(Path datapacks, List<String> packs) throws Exception {
        Executor executor = ForkJoinPool.commonPool();
        PackRepository repository =
                ServerPacksSource.createPackRepository(datapacks, new DirectoryValidator(p -> true));
        repository.reload();
        List<String> unknown =
                packs.stream().filter(id -> repository.getPack(id) == null).toList();
        if (!unknown.isEmpty()) {
            return List.of("data packs Mojang's loader does not find: " + unknown);
        }
        repository.setSelected(packs);
        List<PackResources> opened = repository.openAllSelected();
        CloseableResourceManager resourceManager = new MultiPackResourceManager(PackType.SERVER_DATA, opened);
        Nms.resourceManager = resourceManager;
        dataDir = datapacks.getParent().resolve("data");
        LayeredRegistryAccess<RegistryLayer> initial = RegistryLayer.createRegistryAccess();
        List<Registry.PendingTags<?>> staticTags =
                TagLoader.loadTagsForExistingRegistries(resourceManager, initial.getLayer(RegistryLayer.STATIC));
        RegistryAccess.Frozen worldContext = initial.getAccessForLoading(RegistryLayer.WORLD);
        List<HolderLookup.RegistryLookup<?>> worldLookups = TagLoader.buildUpdatedLookups(worldContext, staticTags);
        RegistryAccess.Frozen world = RegistryDataLoader.load(
                        resourceManager, worldLookups, RegistryDataLoader.WORLD_REGISTRIES, executor)
                .join();
        List<HolderLookup.RegistryLookup<?>> dimensionLookups =
                Stream.concat(worldLookups.stream(), world.listRegistries()).toList();
        RegistryAccess.Frozen dimensions = RegistryDataLoader.load(
                        resourceManager, dimensionLookups, RegistryDataLoader.DIMENSION_REGISTRIES, executor)
                .join();
        // As a server's world loader: the dimensions layer holds the default world preset's
        // dimensions baked with the data packs' (Worlds looks the overworld's stem up in it).
        RegistryAccess.Frozen baked = world.lookupOrThrow(Registries.WORLD_PRESET)
                .getOrThrow(WorldPresets.NORMAL)
                .value()
                .createWorldDimensions()
                .bake(dimensions.lookupOrThrow(Registries.LEVEL_STEM))
                .dimensionsRegistryAccess();
        LayeredRegistryAccess<RegistryLayer> layers = initial.replaceFrom(RegistryLayer.WORLD, world, baked);
        features = repository.getRequestedFeatureFlags();
        // Item components and the tags of the static registries: what items, blocks and entities
        // need. Loot tables (with predicates and item modifiers), recipes, advancements and
        // Mojang's command tree only load when a plugin asks, each on its own: the asking thread
        // is mostly the server thread and waits for it (fullRegistries(), recipes(),
        // advancements(), commands()), unless prepareLoot() loaded them before.
        HolderLookup.Provider withTags = HolderLookup.Provider.create(
                TagLoader.buildUpdatedLookups(layers.getAccessForLoading(RegistryLayer.RELOADABLE), staticTags)
                        .stream());
        List<DataComponentInitializers.PendingComponents<?>> components =
                BuiltInRegistries.DATA_COMPONENT_INITIALIZERS.build(withTags);
        staticTags.forEach(Registry.PendingTags::apply);
        components.forEach(DataComponentInitializers.PendingComponents::apply);
        loot = new OnDemand<>(() -> new LootData(new ReloadableServerRegistries.Holder(
                ReloadableServerRegistries.reload(layers, staticTags, resourceManager, executor)
                        .join()
                        .lookupWithUpdatedTags())));
        recipes = new OnDemand<>(() -> {
            List<HolderLookup.RegistryLookup<?>> context =
                    TagLoader.buildUpdatedLookups(layers.getAccessForLoading(RegistryLayer.RELOADABLE), staticTags);
            RegistryAccess.Frozen loaded = RegistryDataLoader.load(
                            resourceManager,
                            context,
                            RegistryDataLoader.RELOADABLE_REGISTRIES.stream()
                                    .filter(data -> data.key().equals(Registries.RECIPE))
                                    .toList(),
                            executor)
                    .join();
            RecipeManager manager = new RecipeManager(
                    HolderLookup.Provider.create(Stream.concat(context.stream(), loaded.listRegistries())));
            Fields.set(manager, RecipeManager.class, "openbukkitFeatures", features);
            return manager;
        });
        registries = layers.compositeAccess();
        List<String> differences = check();
        if (!differences.isEmpty()) {
            return differences;
        }
        addRawChatType();
        clientbound = GameProtocols.CLIENTBOUND_TEMPLATE.bind(RegistryFriendlyByteBuf.decorator(registries));
        serverbound = bindServerbound(null);
        ShadowServer s = (ShadowServer) allocate();
        Fields.set(s, MinecraftServer.class, "registries", layers);
        // Plugins wait for the server thread (Iris's shutdown boundary); the layer starts on it.
        Fields.set(s, MinecraftServer.class, "serverThread", Thread.currentThread());
        templates = () -> ShadowTemplates.create(resourceManager, layers.compositeAccess());
        Fields.set(s, MinecraftServer.class, "levels", new LinkedHashMap<ResourceKey<Level>, ServerLevel>());
        ShadowPlayerList players = Fields.allocate(ShadowPlayerList.class);
        Fields.set(players, PlayerList.class, "server", s);
        Fields.set(players, PlayerList.class, "players", new CopyOnWriteArrayList<ServerPlayer>());
        Fields.set(players, PlayerList.class, "playersByUUID", new ConcurrentHashMap<UUID, ServerPlayer>());
        Fields.set(players, PlayerList.class, "registries", layers);
        Fields.set(s, MinecraftServer.class, "playerList", players);
        // Plugins list the saved players by the folder of PlayerList.playerIo (Paper's getPlayerDir())
        // and load and save offline players through it (Soulshale's files, ShadowPlayerIo).
        PlayerDataStorage io = Fields.allocate(ShadowPlayerIo.class);
        java.io.File playerDir = host.playerDataDir();
        if (playerDir != null) {
            Fields.set(io, PlayerDataStorage.class, "playerDir", playerDir);
        }
        Fields.set(players, PlayerList.class, "playerIo", io);
        playerIo = io;
        // Paper's MinecraftServer.server: the CraftServer.
        Fields.set(s, MinecraftServer.class, "server", host.bukkitServer());
        Fields.set(s, MinecraftServer.class, "options", options());
        ShadowServerData.install(s, packs, features);
        // DedicatedServer's getters read its settings (getMotd, viewDistance, ...).
        s.getProperties();
        // Read while a plugin's own player ticks (doTick); nobody subscribes to debug data here.
        Fields.set(
                s, MinecraftServer.class, "debugSubscribers", new net.minecraft.util.debug.ServerDebugSubscribers(s));
        // Paper's worldLoaderContext: the data packs' registries, from which plugins build the
        // dimensions of worlds they create (Worlds).
        Fields.set(
                s,
                MinecraftServer.class,
                "worldLoaderContext",
                new net.minecraft.server.WorldLoader.DataLoadContext(
                        resourceManager, s.getWorldData().getDataConfiguration(), world, dimensions));
        server = s;
        EntityIds.init();
        for (NmsHost.World w : host.worlds()) {
            level(w.dimension(), w.type());
        }
        return List.of();
    }

    /**
     * The shadow server object with its network ({@code MinecraftServer.SERVER}, {@code
     * getConnection()}), before its registries and levels exist: PacketEvents reads it while
     * plugins load. After {@link #bootstrap}.
     */
    public static synchronized MinecraftServer allocate() throws ReflectiveOperationException {
        if (allocated == null) {
            ShadowServer s = Fields.allocate(ShadowServer.class);
            Taps.init(s);
            MinecraftServer.class.getField("SERVER").set(null, s);
            allocated = s;
        }
        return allocated;
    }

    /**
     * Paper's {@code MinecraftServer.options}: the command line options, all at their defaults,
     * which name the configuration files in the server folder (Iris raises timeouts in
     * {@code spigot.yml} and {@code config/paper-global.yml}, which Paper always has: empty
     * ones are created when they are missing).
     */
    private static joptsimple.OptionSet options() {
        joptsimple.OptionParser parser = new joptsimple.OptionParser();
        parser.allowsUnrecognizedOptions();
        java.io.File paperConfig = new java.io.File("config");
        String[][] files = {
            {"config", "server.properties"},
            {"plugins", "plugins"},
            {"world-container", "."},
            {"bukkit-settings", "bukkit.yml"},
            {"commands-settings", "commands.yml"},
            {"spigot-settings", "spigot.yml"},
            {"paper-settings-directory", paperConfig.getPath()},
        };
        for (String[] f : files) {
            parser.accepts(f[0]).withRequiredArg().ofType(java.io.File.class).defaultsTo(new java.io.File(f[1]));
        }
        for (java.nio.file.Path file : new java.nio.file.Path[] {
            java.nio.file.Path.of("spigot.yml"), paperConfig.toPath().resolve("paper-global.yml")
        }) {
            try {
                if (!java.nio.file.Files.exists(file)) {
                    java.nio.file.Files.createDirectories(file.toAbsolutePath().getParent());
                    java.nio.file.Files.createFile(file);
                }
            } catch (java.io.IOException | RuntimeException e) {
                // a read-only server folder: plugins that write the file report it themselves
            }
        }
        return parser.parse();
    }

    /**
     * Paper's chat type {@code minecraft:raw} (the content alone), after the data packs' chat
     * types: Soulshale's {@code paper} profile sends plugin-formatted chat lines with it at that
     * network id, and plugins that read chat packets (InteractiveChat) decode them through these
     * registries. Without that profile no packet names it.
     */
    private static void addRawChatType() {
        var chatTypes = (net.minecraft.core.MappedRegistry<net.minecraft.network.chat.ChatType>)
                registries.lookupOrThrow(net.minecraft.core.registries.Registries.CHAT_TYPE);
        var key = net.minecraft.resources.ResourceKey.create(
                net.minecraft.core.registries.Registries.CHAT_TYPE,
                net.minecraft.resources.Identifier.withDefaultNamespace("raw"));
        if (chatTypes.containsKey(key)) {
            return;
        }
        var content = new net.minecraft.network.chat.ChatTypeDecoration(
                "%s",
                List.of(net.minecraft.network.chat.ChatTypeDecoration.Parameter.CONTENT),
                net.minecraft.network.chat.Style.EMPTY);
        var raw = new net.minecraft.network.chat.ChatType(content, content);
        // Registered after freezing, as freezing would (the value bound, no tags): the registry's tags are bound
        // already.
        Fields.set(chatTypes, net.minecraft.core.MappedRegistry.class, "frozen", Boolean.FALSE);
        var holder = chatTypes.register(key, raw, net.minecraft.core.RegistrationInfo.BUILT_IN);
        Fields.set(chatTypes, net.minecraft.core.MappedRegistry.class, "frozen", Boolean.TRUE);
        try {
            var bindValue = net.minecraft.core.Holder.Reference.class.getDeclaredMethod("bindValue", Object.class);
            bindValue.setAccessible(true);
            bindValue.invoke(holder, raw);
            var bindTags =
                    net.minecraft.core.Holder.Reference.class.getDeclaredMethod("bindTags", java.util.Collection.class);
            bindTags.setAccessible(true);
            bindTags.invoke(holder, java.util.Set.of());
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("cannot add the raw chat type", e);
        }
    }

    /** Differences between Mojang's registries and Soulshale's (network ids must be equal). */
    @SuppressWarnings("unchecked")
    private static List<String> check() {
        List<String> differences = new ArrayList<>();
        for (RegistryAccess.RegistryEntry<?> entry : registries.registries().toList()) {
            Registry<?> registry = entry.value();
            if (registry.key().equals(Registries.LEVEL_STEM)) {
                // the baked dimensions of the world preset; Soulshale lists the data packs' only
                continue;
            }
            String name = registry.key().identifier().toString();
            List<String> theirs = host.registryEntries(name);
            if (theirs == null) {
                continue;
            }
            List<String> ours = new ArrayList<>(registry.size());
            for (Object value : registry) {
                ours.add(((Registry<Object>) registry).getKey(value).toString());
            }
            if (!ours.equals(theirs)) {
                differences.add(name + ": Mojang " + ours.size() + " entries, server " + theirs.size()
                        + firstDifference(ours, theirs));
            }
        }
        int states = Block.BLOCK_STATE_REGISTRY.size();
        for (int id : new int[] {0, 1, states / 3, states / 2, states - 1}) {
            BlockState state = Block.stateById(id);
            String ours = net.minecraft.commands.arguments.blocks.BlockStateParser.serialize(state);
            String theirs = host.blockStateName(id);
            if (!ours.equals(theirs)) {
                differences.add("block state " + id + ": Mojang " + ours + ", server " + theirs);
            }
        }
        if (host.blockStateName(states) != null) {
            differences.add("block states: the server has more than Mojang's " + states);
        }
        return differences;
    }

    private static String firstDifference(List<String> a, List<String> b) {
        for (int i = 0; i < Math.min(a.size(), b.size()); i++) {
            if (!a.get(i).equals(b.get(i))) {
                return " (id " + i + ": " + a.get(i) + " / " + b.get(i) + ")";
            }
        }
        return "";
    }

    static NmsHost host() {
        return host;
    }

    /** {@link NmsHost#selection}: a selector's result as command libraries read it. */
    public static Object selection(Object resolver) {
        NmsHost h = host;
        return h == null ? resolver : h.selection(resolver);
    }

    /**
     * Writes the saved data of plugins ({@link PluginDataStorage}) in the world {@code dimension},
     * which is saved; the server's own with every world.
     */
    public static void saveData(String dimension) {
        ShadowLevel level = LEVELS.get(dimension);
        if (level != null) {
            save(((ShadowChunkCache) level.getChunkSource()).openedDataStorage(false), false);
        }
        if (server instanceof ShadowServer s) {
            save(s.openedDataStorage(), false);
        }
    }

    /** {@link #saveData} of a world that unloads, at once: a world of that name that loads later reads the files. */
    public static void closeData(String dimension) {
        ShadowLevel level = LEVELS.get(dimension);
        if (level != null) {
            save(((ShadowChunkCache) level.getChunkSource()).openedDataStorage(true), true);
        }
    }

    /** {@link #saveData} of all worlds and the server, at once: the layer stops. */
    public static void saveAllData() {
        for (ShadowLevel level : LEVELS.values()) {
            save(((ShadowChunkCache) level.getChunkSource()).openedDataStorage(false), true);
        }
        if (server instanceof ShadowServer s) {
            save(s.openedDataStorage(), true);
        }
    }

    private static void save(PluginDataStorage data, boolean wait) {
        if (data != null) {
            data.save(wait);
        }
    }

    /** The plugins are about to be disabled: their handlers see the end of the connections closed so far. */
    public static void awaitCloses() {
        Taps.awaitCloses();
    }

    /** Ends the threads of NMS mode (the layer is unloaded): the mirror channels' loop, Mojang's executors. */
    public static void shutdown() {
        MinecraftServer s = server;
        if (s != null) {
            try {
                // Paper's flag that the server has stopped completely (Iris's shutdown hook waits for it).
                MinecraftServer.class.getField("hasFullyShutdown").setBoolean(s, true);
            } catch (ReflectiveOperationException e) {
                // a server without NMS mode's additions
            }
        }
        if (!InlineLoop.shutdownThreads(1000)) {
            host.log(NmsHost.WARN, "A plugin's network handler still runs while the plugins unload");
        }
        VirtualChannel.shutdown();
        net.minecraft.util.Util.shutdownExecutors();
    }

    public static boolean running() {
        return server != null;
    }

    public static MinecraftServer server() {
        return server;
    }

    /** {@code PlayerList.playerIo}: player data files through Soulshale ({@link ShadowPlayerIo}). */
    public static PlayerDataStorage playerIo() {
        return playerIo;
    }

    public static RegistryAccess.Frozen registries() {
        return registries;
    }

    private static volatile java.util.function.Supplier<
                    net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplateManager>
            templates;
    private static volatile net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplateManager
            structureTemplates;

    /** Mojang's structure templates of the data packs (jigsaw pools, NBT structures); created on first use. */
    static net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplateManager structureTemplates() {
        var t = structureTemplates;
        if (t == null) {
            synchronized (Nms.class) {
                if (structureTemplates == null) {
                    structureTemplates = templates.get();
                }
                t = structureTemplates;
            }
        }
        return t;
    }

    private static volatile net.minecraft.server.packs.resources.ResourceManager resourceManager;
    private static volatile Path dataDir;

    /** The data packs' resources ({@code MinecraftServer.getResourceManager()}). */
    static net.minecraft.server.packs.resources.ResourceManager resourceManager() {
        return resourceManager;
    }

    /** The world's {@code data} folder (Mojang's server-wide saved data). */
    static Path dataDir() {
        return dataDir;
    }

    /** The data packs' recipes alone; loaded on first use. */
    static RecipeManager recipes() {
        return recipes.get();
    }

    /** The data packs' advancements, which refer to the other reloadable registries; loaded on first use. */
    static ServerAdvancementManager advancements() {
        return loot.get().advancements();
    }

    /** Mojang's command tree; built on first use. */
    static synchronized Commands commands() {
        if (commands == null) {
            commands = UpstreamCommands.create(CommandBuildContext.simple(features));
        }
        return commands;
    }

    /** Mojang's reloadable registries (loot tables, predicates, item modifiers); loaded on first use. */
    static ReloadableServerRegistries.Holder fullRegistries() {
        return loot.get().registries;
    }

    /** The reloadable registries and the tree of the advancements in them, built when it is asked for. */
    private static final class LootData {
        private final ReloadableServerRegistries.Holder registries;
        private ServerAdvancementManager advancements;

        LootData(ReloadableServerRegistries.Holder registries) {
            this.registries = registries;
        }

        synchronized ServerAdvancementManager advancements() {
            if (advancements == null) {
                advancements = new ServerAdvancementManager(registries.lookup());
            }
            return advancements;
        }
    }

    /**
     * Loads the loot tables and advancements in this thread, a background one, so that the server
     * thread does not wait for them when a plugin first asks. Any time once {@link #start} ran.
     */
    public static void prepareLoot() {
        // The tree of the advancements too: a plugin's bot asks for it.
        loot.prepare().advancements();
    }

    /** The data packs were reloaded: {@link #prepareLoot} loads again what no plugin asked for yet. */
    public static void lootReloaded() {
        loot.reloaded();
    }

    static FeatureFlagSet features() {
        return features;
    }

    static ProtocolInfo<ClientGamePacketListener> clientbound() {
        return clientbound;
    }

    static ProtocolInfo<ServerGamePacketListener> bindServerbound(TapChannel channel) {
        return GameProtocols.SERVERBOUND_TEMPLATE.bind(
                RegistryFriendlyByteBuf.decorator(registries), new GameProtocols.Context() {
                    @Override
                    public boolean hasInfiniteMaterials() {
                        UUID uuid = channel == null ? null : channel.player;
                        NmsHost.Player player = uuid == null ? null : host.player(uuid);
                        return player != null && player.gameMode() == GameType.CREATIVE.getId();
                    }

                    @Override
                    public boolean canUseCommandBlocks() {
                        return false;
                    }
                });
    }

    static ProtocolInfo<ServerGamePacketListener> serverbound() {
        return serverbound;
    }

    /**
     * The wire body (packet id and fields) of one of Mojang's play packets, as Soulshale's
     * protocol carries it ({@code PacketContainer.fromPacket}); null before the start or for a
     * packet the play protocol cannot encode.
     */
    @SuppressWarnings({"unchecked", "rawtypes"})
    public static byte[] encode(net.minecraft.network.protocol.Packet<?> packet) {
        ProtocolInfo info = packet.type().flow() == net.minecraft.network.protocol.PacketFlow.CLIENTBOUND
                ? clientbound
                : serverbound;
        if (info == null) {
            return null;
        }
        io.netty.buffer.ByteBuf buf = io.netty.buffer.Unpooled.buffer();
        try {
            info.codec().encode(buf, packet);
            byte[] out = new byte[buf.readableBytes()];
            buf.readBytes(out);
            return out;
        } catch (RuntimeException e) {
            return null;
        } finally {
            buf.release();
        }
    }

    /** One of Mojang's play packets from its wire body ({@link #encode}'s); null when it does not decode. */
    public static net.minecraft.network.protocol.Packet<?> decode(boolean toClient, byte[] body) {
        ProtocolInfo<?> info = toClient ? clientbound : serverbound;
        if (info == null) {
            return null;
        }
        io.netty.buffer.ByteBuf buf = io.netty.buffer.Unpooled.wrappedBuffer(body);
        try {
            return info.codec().decode(buf);
        } catch (RuntimeException e) {
            return null;
        } finally {
            buf.release();
        }
    }

    /**
     * Runs a large chunk edit of its own in memory, so that a plugin's first one does not load and
     * interpret Mojang's chunk code within a tick. Any thread, once {@link #start} ran.
     */
    public static void rehearseChunkEdits() {
        for (ShadowLevel level : LEVELS.values()) {
            if (level.edits() != null) {
                ChunkRehearsal.run(level);
                return;
            }
        }
    }

    static int maxPlayers() {
        return host.maxPlayers();
    }

    /** The shadow level of a dimension (created for a world Soulshale loaded later). */
    public static ShadowLevel level(String dimension) {
        ShadowLevel level = LEVELS.get(dimension);
        if (level != null) {
            return level;
        }
        for (NmsHost.World w : host.worlds()) {
            if (w.dimension().equals(dimension)) {
                return level(dimension, w.type());
            }
        }
        throw new IllegalArgumentException("no world " + dimension);
    }

    /**
     * Creates the shadow level outside any lock: its creation reads the world's settings from the server, which
     * waits for the world's thread, while that thread may ask for the same level (a command's permission check)
     * and would wait for the lock. Of two levels created at the same time the first one stays.
     */
    @SuppressWarnings("unchecked")
    private static ShadowLevel level(String dimension, String type) {
        ShadowLevel created = ShadowLevel.create(server, dimension, type);
        synchronized (Nms.class) {
            ShadowLevel level = LEVELS.putIfAbsent(dimension, created);
            if (level != null) {
                return level;
            }
            ((Map<ResourceKey<Level>, ServerLevel>) Fields.get(server, MinecraftServer.class, "levels"))
                    .put(created.dimension(), created);
            return created;
        }
    }

    /**
     * Forgets the shadow level of a world Soulshale unloaded ({@code MinecraftServer.removeLevel}):
     * a world created again later gets a new one.
     */
    @SuppressWarnings("unchecked")
    static synchronized void dropLevel(String dimension) {
        ShadowLevel level = LEVELS.remove(dimension);
        if (level != null) {
            ((Map<ResourceKey<Level>, ServerLevel>) Fields.get(server, MinecraftServer.class, "levels"))
                    .remove(level.dimension(), level);
        }
    }

    /** A loaded chunk of a world's shadow level ({@code CraftChunk.getHandle}); null when Soulshale has not loaded it. */
    public static net.minecraft.world.level.chunk.LevelChunk chunk(String dimension, int x, int z) {
        return ShadowChunk.of(level(dimension), x, z);
    }

    /** The profile of a player's mirror when a plugin changed it from the server's; null when unchanged. */
    public static com.mojang.authlib.GameProfile changedProfile(UUID uuid) {
        return Mirrors.changedProfile(uuid);
    }

    /** The mirror of an online player ({@code CraftPlayer.getHandle()}); null when offline. */
    public static ServerPlayer player(UUID uuid) {
        return Mirrors.player(uuid);
    }

    /** The mirror of a player a plugin placed itself ({@code placeNewPlayer}); null for any other. */
    public static ServerPlayer placedMirror(UUID uuid) {
        ServerPlayer p = FakePlayers.any() ? Mirrors.player(uuid) : null;
        return p != null && FakePlayers.placed(p) ? p : null;
    }

    /** Whether a kick of the player goes to the connection its plugin placed it with ({@link #kicked}). */
    public static boolean kickedByConnection(UUID uuid) {
        ServerPlayer p = placedMirror(uuid);
        return p != null && FakePlayers.connection(p) != null;
    }

    /** The kick of such a player went through. */
    public static void kicked(UUID uuid, String reasonJson) {
        ServerPlayer p = placedMirror(uuid);
        if (p != null) {
            FakePlayers.kicked(p, Values.text(reasonJson));
        }
    }

    /** Whether the player's class has a {@code hurtServer} of its own, which {@link #ownHurt} asks. */
    public static boolean hurtsItself(UUID uuid) {
        ServerPlayer p = placedMirror(uuid);
        return p != null && FakeActions.hurtsItself(p);
    }

    /**
     * What the player's own {@code hurtServer} makes of a hit the server deals: the damage it
     * passes on to Mojang's, NaN when it refuses the hit.
     */
    public static float ownHurt(UUID uuid, Object source, float amount) {
        return FakeActions.ownHurt(placedMirror(uuid), (net.minecraft.world.damagesource.DamageSource) source, amount);
    }

    /**
     * A listener set a placed player's motion on its mirror during its hurt, and the server's player
     * took it: the hurt's knockback goes on from it, and the mirror takes the result between ticks.
     */
    public static void motionSet(ServerPlayer mirror) {
        FakePlayers.hurt(mirror);
    }

    /** A player joined: the mirror, and the player's tapped connection is in play from now on. */
    public static ServerPlayer joined(UUID uuid) {
        Taps.joined(uuid);
        return Mirrors.player(uuid);
    }

    /** A player's join listeners ran ({@link Taps#afterJoin}). */
    public static void afterJoin(UUID uuid) {
        Taps.afterJoin(uuid);
    }

    /**
     * Lists the connection of a player's login that the network tap does not see in the shadow
     * server's connections, as on Paper; the remote address object it has (plugins compare it by
     * identity with their {@code PlayerConnection}'s).
     */
    public static java.net.InetSocketAddress listLogin(UUID uuid, java.net.InetSocketAddress address) {
        return LoginConnections.list(uuid, address);
    }

    /** A player left; {@code bukkit}: its Bukkit object, which plugins may still hold. Its mirror; null for none. */
    public static ServerPlayer quit(UUID uuid, Object bukkit) {
        Entity mirror = Mirrors.byUuid(uuid);
        ShadowMenus.quit(uuid);
        boolean used = ShadowInventories.quit(uuid);
        Taps.quit(uuid);
        Mirrors.quit(uuid);
        if (!(mirror instanceof ServerPlayer player)) return null;
        if (bukkit != null) LeftPlayers.left(player, bukkit, used);
        return player;
    }

    private static int ticks;
    private static boolean ticking;

    /** Ticks counted while {@link #tick} runs. */
    static int ticks() {
        return ticks;
    }

    /** Has the host call {@link #tick} (plugin menus, synced inventories or placed players exist). */
    static synchronized void ticking() {
        if (!ticking) {
            ticking = true;
            host.ticking(true);
        }
    }

    /**
     * The start of a tick on the layer's server thread while plugin menus, synced inventories or
     * placed players exist: the placed players' moves, the menus' packets, the inventories' sync,
     * the menus' changes to the clients.
     */
    public static void tick() {
        ticks++;
        FakePlayers.tick();
        ShadowMenus.handlePackets();
        ShadowInventories.tick();
        ShadowMenus.broadcast();
        synchronized (Nms.class) {
            if (!ShadowMenus.any() && ShadowInventories.idle() && !FakePlayers.any() && ticking) {
                ticking = false;
                host.ticking(false);
            }
        }
    }

    /**
     * A serverbound menu packet of a player ({@link NmsHost#listenMenus}, any thread): true when
     * it belongs to a menu a plugin runs; the server must then drop it.
     */
    public static boolean menuPacket(UUID player, byte[] body) {
        return ShadowMenus.received(player, body);
    }

    /** The menu a plugin runs that a player sees ({@code AbstractContainerMenu}); null for none. */
    public static Object pluginMenu(UUID player) {
        return ShadowMenus.menu(player);
    }

    /**
     * Closes the menu a plugin runs that a player sees, with its close event for a {@code
     * InventoryCloseEvent.Reason}; false when there is none.
     */
    public static boolean closePluginMenu(UUID player, String reason) {
        return ShadowMenus.close(player, reason);
    }

    /**
     * The server opens a menu of its own for a player, or the player leaves: a plugin's menu ends
     * (no packet), {@code quiet} without its close event.
     */
    public static void dropPluginMenu(UUID player, String reason, boolean quiet) {
        ShadowMenus.drop(player, reason, quiet);
    }

    /** The mirror of a non-player entity ({@code CraftEntity.getHandle()}); null when Mojang cannot create its type. */
    public static Entity entity(NmsHost.Entity info) {
        return Mirrors.entity(info);
    }

    private static final Map<String, Class<?>> ENTITY_CLASSES = new ConcurrentHashMap<>();

    /**
     * The class of Mojang's entities of a type ({@code minecraft:item}: {@code ItemEntity}); null when it cannot be created.
     * The probe entity never enters a level and skips the spawn checks: {@code canSpawn} reads the difficulty of a
     * world this thread may not own, and monsters get their class in peaceful worlds too.
     */
    public static Class<?> entityClass(String type) {
        return ENTITY_CLASSES.computeIfAbsent(type, t -> {
            net.minecraft.world.entity.EntityType<?> et = BuiltInRegistries.ENTITY_TYPE.getValue(Identifier.parse(t));
            Entity e = et.create(
                    level(host.worlds().getFirst().dimension()),
                    new net.minecraft.world.entity.EntitySpawnRequest(
                            net.minecraft.world.entity.EntitySpawnReason.LOAD, true));
            return e == null ? Entity.class : e.getClass();
        });
    }

    /** An entity a plugin's queued spawn added has its network id now ({@link NmsHost#spawnEntity} answered none). */
    public static void numbered(UUID uuid, int entityId) {
        Mirrors.numbered(uuid, entityId);
    }

    /** Mojang's {@code Entity.setLevel}, which is not public, of an entity in no world. */
    public static void setLevel(net.minecraft.world.entity.Entity e, net.minecraft.server.level.ServerLevel level) {
        Fields.set(e, net.minecraft.world.entity.Entity.class, "level", level);
    }

    /** The entities only sent as packets that ride an entity of the server ({@link PacketRiders}). */
    public static java.util.List<net.minecraft.world.entity.Entity> packetRiders(UUID uuid) {
        net.minecraft.world.entity.Entity vehicle = Mirrors.byUuid(uuid);
        EntityHost data = vehicle == null ? null : host.entityData();
        return data == null ? java.util.List.of() : PacketRiders.of(vehicle, data);
    }

    /** An entity was removed. */
    public static void removed(UUID uuid) {
        Mirrors.removed(uuid);
    }

    /** The server's average tick time in milliseconds (Paper's tick statistics, {@code TickData}). */
    public static double averageTickMillis() {
        return host.averageTickMillis();
    }

    /** The durations of the server's last 100 ticks in nanoseconds, newest first; null when unknown. */
    public static long[] tickTimes() {
        return host.tickTimes();
    }

    /** The {@code Identifier} of a key ({@code CraftNamespacedKey.toMinecraft}). */
    public static Identifier id(String namespace, String key) {
        return Identifier.fromNamespaceAndPath(namespace, key);
    }
}

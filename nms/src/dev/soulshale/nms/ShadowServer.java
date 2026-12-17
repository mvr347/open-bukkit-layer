// SPDX-License-Identifier: Apache-2.0
package dev.soulshale.nms;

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
    private volatile net.minecraft.server.dedicated.DedicatedServerProperties dedicatedProperties;

    private ShadowServer() {
        super(null, null, null, null, Optional.empty(), null, null, null, null, null);
        throw new AssertionError("allocated, never constructed");
    }

    @Override
    public net.minecraft.server.dedicated.DedicatedServerProperties getProperties() {
        net.minecraft.server.dedicated.DedicatedServerProperties p = dedicatedProperties;
        if (p == null) {
            p = net.minecraft.server.dedicated.DedicatedServerProperties.fromFile(
                    java.nio.file.Path.of("server.properties"));
            dedicatedProperties = p;
        }
        return p;
    }

    @Override
    public boolean isSameThread() {
        return Nms.host().isServerThread();
    }

    /** Where Mojang's packet handlers check their thread ({@code PacketUtils.ensureRunningOnSameThread}). */
    private static final net.minecraft.network.PacketProcessor PROCESSOR = new net.minecraft.network.PacketProcessor(null) {
        @Override
        public boolean isSameThread() {
            return Nms.host().isServerThread();
        }
    };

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
            var dimensions = new java.util.LinkedHashMap<net.minecraft.resources.ResourceKey<net.minecraft.world.level.dimension.LevelStem>,
                    net.minecraft.world.level.dimension.LevelStem>(Nms.registries()
                    .lookupOrThrow(net.minecraft.core.registries.Registries.WORLD_PRESET)
                    .getOrThrow(net.minecraft.world.level.levelgen.presets.WorldPresets.NORMAL).value()
                    .createWorldDimensions().dimensions());
            for (net.minecraft.server.level.ServerLevel level : levels().values()) {
                dimensions.put(net.minecraft.resources.ResourceKey.create(net.minecraft.core.registries.Registries.LEVEL_STEM,
                        level.dimension().identifier()), new net.minecraft.world.level.dimension.LevelStem(
                        level.dimensionTypeRegistration(), level.getChunkSource().getGenerator()));
            }
            w = new net.minecraft.world.level.levelgen.WorldGenSettings(
                    new net.minecraft.world.level.levelgen.WorldOptions(Nms.host().seed("minecraft:overworld"), true, false),
                    new net.minecraft.world.level.levelgen.WorldDimensions(dimensions));
            worldGen = w;
            worldGenLevels = count;
        }
        return w;
    }

    @SuppressWarnings("unchecked")
    private java.util.Map<net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level>, net.minecraft.server.level.ServerLevel> levels() {
        return (java.util.Map<net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level>, net.minecraft.server.level.ServerLevel>)
                Fields.get(this, net.minecraft.server.MinecraftServer.class, "levels");
    }

    @Override
    public net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplateManager getStructureTemplateManager() {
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
    public RecipeManager getRecipeManager() {
        return Nms.resources().getRecipeManager();
    }

    /** Mojang's command dispatcher of the full server resources (BetterHud registers its commands there while it loads). */
    @Override
    public net.minecraft.commands.Commands getCommands() {
        return Nms.resources().getCommands();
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
                    File dir = new File(System.getProperty("soulshale.jvm.dir", "."));
                    services = Services.create(MinecraftServicesDiscoveryService.create(Proxy.NO_PROXY), dir);
                }
                s = services;
            }
        }
        return s;
    }
}

// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import java.io.File;
import java.io.InputStream;
import java.util.UUID;
import java.util.jar.JarFile;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.plugin.PluginDescriptionFile;

/** Checks the layer without a server: every implementation class is generated and usable. */
public final class SelfTest {
    private SelfTest() {}

    private static void check(boolean ok, String what) {
        if (!ok) {
            throw new AssertionError(what);
        }
        System.out.println("ok: " + what);
    }

    /** Whether a call reaches the server's newer interface versions (here without a server: their check refuses). */
    static boolean wired(Runnable call) {
        try {
            call.run();
            return false;
        } catch (UnsupportedOperationException e) {
            return e.getMessage() != null && e.getMessage().contains("needs a newer server");
        }
    }

    static boolean refuses(Runnable call, Class<? extends RuntimeException> type) {
        try {
            call.run();
            return false;
        } catch (RuntimeException e) {
            return type.isInstance(e);
        }
    }

    /**
     * Paper's Brigadier commands (#529): the native tree keeps argument types, bounds, the nodes
     * that run, requirements and server suggestions; arguments without a native type and
     * redirects become a greedy rest; the new argument types and command senders.
     */
    static void paperCommands() throws Exception {
        Impl.of(io.papermc.paper.command.brigadier.argument.OpenBukkitArguments.class);
        var target = io.papermc.paper.command.brigadier.Commands.literal("x")
                .executes(c -> 1)
                .build();
        com.mojang.brigadier.arguments.ArgumentType<String> converted =
                new io.papermc.paper.command.brigadier.argument.CustomArgumentType.Converted<String, Integer>() {
                    @Override
                    public String convert(Integer value) {
                        return "#" + value;
                    }

                    @Override
                    public com.mojang.brigadier.arguments.ArgumentType<Integer> getNativeType() {
                        return com.mojang.brigadier.arguments.IntegerArgumentType.integer();
                    }
                };
        var root = io.papermc.paper.command.brigadier.Commands.literal("give2")
                .then(io.papermc.paper.command.brigadier.Commands.argument(
                                "target", io.papermc.paper.command.brigadier.argument.ArgumentTypes.player())
                        .then(io.papermc.paper.command.brigadier.Commands.argument(
                                        "count", com.mojang.brigadier.arguments.IntegerArgumentType.integer(1, 64))
                                .executes(c -> 1)
                                .then(io.papermc.paper.command.brigadier.Commands.argument(
                                                "pos",
                                                io.papermc.paper.command.brigadier.argument.ArgumentTypes
                                                        .columnBlockPosition())
                                        .executes(c -> 1)
                                        .then(io.papermc.paper.command.brigadier.Commands.literal("never")))))
                .then(io.papermc.paper.command.brigadier.Commands.literal("admin")
                        .requires(s -> s.getSender().isOp())
                        .then(io.papermc.paper.command.brigadier.Commands.argument(
                                        "key",
                                        io.papermc.paper.command.brigadier.argument.ArgumentTypes.resourceKey(
                                                io.papermc.paper.registry.RegistryKey.ENCHANTMENT))
                                .executes(c -> 1)))
                .then(io.papermc.paper.command.brigadier.Commands.literal("alias")
                        .redirect(target))
                .then(io.papermc.paper.command.brigadier.Commands.argument("conv", converted))
                .build();
        var nodes = CommandTrees.of("give2", root, "p");
        check(nodes != null && nodes.size() == 9, "Brigadier tree has 9 native nodes: " + nodes);
        check(
                nodes.get(0).kind() == org.openbukkit.abi.SoulCommands.NODE_LITERAL
                        && !nodes.get(0).executes()
                        && nodes.get(0).permission().equals("p"),
                "root literal with the command's permission");
        check(
                nodes.get(1).argType() == org.openbukkit.abi.SoulCommands.ARG_PLAYER
                        && nodes.get(1).suggests() == 0
                        && nodes.get(1).parent() == 0,
                "player argument is native, client suggests");
        check(
                nodes.get(2).argType() == org.openbukkit.abi.SoulCommands.ARG_INTEGER
                        && nodes.get(2).min() == 1
                        && nodes.get(2).max() == 64
                        && nodes.get(2).executes()
                        && nodes.get(2).parent() == 1,
                "integer bounds, runs");
        check(
                nodes.get(3).argType() == org.openbukkit.abi.SoulCommands.ARG_GREEDY_STRING
                        && nodes.get(3).executes()
                        && nodes.get(3).suggests() > Commands.PROVIDERS,
                "column position falls back to a greedy rest");
        check(
                nodes.get(4).name().equals("admin")
                        && nodes.get(4).permission().startsWith(CommandTrees.REQUIREMENT)
                        && nodes.get(1).permission().isEmpty(),
                "requirement as a permission node");
        check(
                nodes.get(5).argType() == org.openbukkit.abi.SoulCommands.ARG_IDENTIFIER
                        && nodes.get(5).suggests() > 0,
                "registry key: identifier with server suggestions");
        check(
                nodes.get(7).parent() == 6
                        && nodes.get(7).argType() == org.openbukkit.abi.SoulCommands.ARG_GREEDY_STRING,
                "redirect: greedy rest");
        check(
                nodes.get(8).argType() == org.openbukkit.abi.SoulCommands.ARG_INTEGER
                        && nodes.get(8).suggests() > 0
                        && !nodes.get(8).executes(),
                "custom argument: its native type, server suggestions");
        var message = io.papermc.paper.command.brigadier.argument.ArgumentTypes.signedMessage()
                .parse(new com.mojang.brigadier.StringReader("hello there"));
        check(
                message.content().equals("hello there")
                        && message.resolveSignedMessage("m", null)
                                .join()
                                .message()
                                .equals("hello there"),
                "signed message argument");
        check(
                io.papermc.paper.command.brigadier.argument.ArgumentTypes.objectiveCriteria()
                                .parse(new com.mojang.brigadier.StringReader("dummy rest"))
                        == org.bukkit.scoreboard.Criteria.DUMMY,
                "criteria argument");
        try {
            Layer.server.selectEntities(Layer.server.getConsoleSender(), "@q");
            check(false, "invalid selector is rejected");
        } catch (IllegalArgumentException e) {
            check(true, "invalid selector is rejected");
        }
        java.util.List<net.kyori.adventure.text.Component> got = new java.util.ArrayList<>();
        var sender = Layer.server.createCommandSender(got::add);
        sender.sendMessage("hi");
        check(got.size() == 1 && sender.hasPermission("any.node") && sender.isOp(), "feedback-forwarding sender");
        var blockSender = VSenders.block(null);
        check(blockSender.getName().equals("@") && blockSender.hasPermission("any.node"), "command block sender");
        var plain = new org.bukkit.command.Command("nullcompleter") {
            @Override
            public boolean execute(org.bukkit.command.CommandSender s, String label, String[] args) {
                return true;
            }
        };
        check(
                Layer.server.suggestPlayerNamesWhenNullTabCompletions()
                        && plain.tabComplete(Layer.server.getConsoleSender(), "nullcompleter", new String[] {"zz"})
                                .isEmpty(),
                "null tab completion suggests online player names (none match)");
        check(
                sender.getServer() == Layer.server
                        && blockSender.getServer() == Layer.server
                        && Layer.server
                                .getConsoleSender()
                                .name()
                                .equals(net.kyori.adventure.text.Component.text("CONSOLE")),
                "senders know their server, console's name");
    }

    /**
     * Bootstrap events (#529): registry event types exist (plugins' bootstrappers no longer fail
     * on RegistryEvents), composed enchantments become data pack JSON, tag events have their own
     * type per registry, pack metadata is read from a pack folder.
     */
    static void bootstrapEvents() throws Exception {
        var compose = io.papermc.paper.registry.event.RegistryEvents.ENCHANTMENT.compose();
        var entryAdd = io.papermc.paper.registry.event.RegistryEvents.ENCHANTMENT.entryAdd();
        check(
                compose.name().equals("registry_compose:minecraft:enchantment")
                        && entryAdd.newHandler(e -> {}).filter(k -> true).priority(1) != null,
                "registry event types");
        check(
                io.papermc.paper.plugin.lifecycle.event.types.LifecycleEvents.TAGS
                        .preFlatten(io.papermc.paper.registry.RegistryKey.BLOCK)
                        .name()
                        .equals("tags_pre_flatten:minecraft:block"),
                "tag event type per registry");
        var plugin = (org.bukkit.plugin.Plugin) java.lang.reflect.Proxy.newProxyInstance(
                SelfTest.class.getClassLoader(),
                new Class<?>[] {org.bukkit.plugin.Plugin.class},
                (proxy, m, a) -> m.getName().equals("getName") ? "Test" : null);
        BootstrapEvents.fire(plugin, compose.name(), event -> {
            @SuppressWarnings("unchecked")
            var e = (io.papermc.paper.registry.event.RegistryComposeEvent<
                            org.bukkit.enchantments.Enchantment,
                            io.papermc.paper.registry.data.EnchantmentRegistryEntry.Builder>)
                    event;
            e.registry()
                    .register(
                            io.papermc.paper.registry.TypedKey.create(
                                    io.papermc.paper.registry.RegistryKey.ENCHANTMENT, "test:zap"),
                            b -> b.description(net.kyori.adventure.text.Component.text("Zap"))
                                    .supportedItems(e.getOrCreateTag(io.papermc.paper.registry.tag.TagKey.create(
                                            io.papermc.paper.registry.RegistryKey.ITEM, "minecraft:enchantable/sword")))
                                    .weight(5)
                                    .maxLevel(3)
                                    .anvilCost(2)
                                    .minimumCost(
                                            io.papermc.paper.registry.data.EnchantmentRegistryEntry.EnchantmentCost.of(
                                                    1, 10))
                                    .maximumCost(
                                            io.papermc.paper.registry.data.EnchantmentRegistryEntry.EnchantmentCost.of(
                                                    21, 10))
                                    .activeSlots(org.bukkit.inventory.EquipmentSlotGroup.MAINHAND));
        });
        var json = PluginPacks.generated("Test", "data/test/enchantment/zap.json");
        check(
                json != null
                        && json.getAsJsonObject()
                                .get("supported_items")
                                .getAsString()
                                .equals("#minecraft:enchantable/sword")
                        && json.getAsJsonObject().get("max_level").getAsInt() == 3
                        && json.getAsJsonObject()
                                        .get("min_cost")
                                        .getAsJsonObject()
                                        .get("per_level_above_first")
                                        .getAsInt()
                                == 10
                        && json.getAsJsonObject()
                                .get("slots")
                                .getAsJsonArray()
                                .get(0)
                                .getAsString()
                                .equals("mainhand")
                        && json.getAsJsonObject().has("effects"),
                "composed enchantment as data pack JSON: " + json);
        check(
                PluginPacks.folderName("My Plugin", "Extra Pack").equals("plugin_my_plugin_extra_pack"),
                "plugin pack folder name");
        java.nio.file.Path pack = java.nio.file.Files.createTempDirectory("pack");
        java.nio.file.Files.writeString(
                pack.resolve("pack.mcmeta"), "{\"pack\":{\"description\":\"d\",\"pack_format\":48}}");
        check(
                VDatapacks.meta(pack).getAsJsonObject("pack").get("pack_format").getAsInt() == 48,
                "pack.mcmeta of a folder");
        java.nio.file.Files.delete(pack.resolve("pack.mcmeta"));
        java.nio.file.Files.delete(pack);
    }

    /** A player's client-side API (#529): experience as Vanilla counts it, the packets' methods reach players. */
    static void playerClient() throws NoSuchMethodException {
        boolean levels = true;
        for (int level = 0; level < 60; level++) {
            levels &= VPlayerClient.pointsBelow(level + 1) - VPlayerClient.pointsBelow(level)
                    == VPlayerClient.pointsForLevel(level);
        }
        check(levels && VPlayerClient.pointsBelow(30) == 1395, "experience levels");
        for (String name : new String[] {"showDemoScreen", "showWinScreen", "resetTitle", "hideTitle", "clearTitle"}) {
            check(
                    VPlayerClient.class.getDeclaredMethod(name).isDefault()
                            && VPlayerClient.class.isAssignableFrom(VPlayer.class),
                    "Player." + name + " is the client packet");
        }
        byte[] b = new ClientPackets.Buf().f64(1.5).out.toByteArray();
        check(b.length == 8 && b[0] == 0x3F && b[1] == (byte) 0xF8, "double field");
    }

    /** #708: a layer without plugins still knows who is online, so the plugin manager answers players. */
    static void bareLayer() {
        var bare = Layer.baseKinds(true);
        check(
                bare.contains(org.openbukkit.abi.SoulEvents.EVENT_PLAYER_JOIN)
                        && bare.contains(org.openbukkit.abi.SoulEvents.EVENT_PLAYER_LEAVE)
                        && !bare.contains(org.openbukkit.abi.SoulEvents.EVENT_PLAYER_COMMAND),
                "a layer without plugins tracks joins and quits only");
        check(
                Layer.baseKinds(false).containsAll(bare)
                        && Layer.baseKinds(false).contains(org.openbukkit.abi.SoulEvents.EVENT_PLAYER_COMMAND)
                        && Layer.baseKinds(false).contains(org.openbukkit.abi.SoulEvents.EVENT_SERVER_COMMAND),
                "a layer with plugins gets every player event");
        var reasons = new java.util.ArrayList<String>();
        for (int reason = 0; reason < 5; reason++) {
            reasons.add(PlayerEvents.quitReason(reason).name());
        }
        check(
                reasons.equals(
                        java.util.List.of("DISCONNECTED", "KICKED", "TIMED_OUT", "ERRONEOUS_STATE", "DISCONNECTED")),
                "the quit reason is the server's, an unknown one a disconnect");
    }

    /**
     * Every generated record (org.openbukkit.abi): its SIZE and field offsets are those of its
     * LAYOUT, the layout the host's records are checked against (#809).
     */
    static void abiLayouts() throws Exception {
        java.nio.file.Path where = java.nio.file.Path.of(org.openbukkit.abi.SoulCore.class
                .getProtectionDomain()
                .getCodeSource()
                .getLocation()
                .toURI());
        java.nio.file.FileSystem jar =
                java.nio.file.Files.isDirectory(where) ? null : java.nio.file.FileSystems.newFileSystem(where);
        java.nio.file.Path dir = (jar == null ? where : jar.getPath("/")).resolve("org/openbukkit/abi");
        java.util.List<String> names;
        try (var files = java.nio.file.Files.list(dir)) {
            names = files.map(f -> f.getFileName().toString())
                    .filter(n -> n.endsWith(".class"))
                    .map(n -> "org.openbukkit.abi." + n.substring(0, n.length() - ".class".length()))
                    .toList();
        }
        if (jar != null) {
            jar.close();
        }
        int records = 0;
        for (String name : names) {
            Class<?> c = Class.forName(name, false, SelfTest.class.getClassLoader());
            java.lang.reflect.Field layoutField;
            try {
                layoutField = c.getField("LAYOUT");
            } catch (NoSuchFieldException e) {
                continue;
            }
            if (!(layoutField.get(null) instanceof java.lang.foreign.StructLayout layout)) {
                continue;
            }
            records++;
            check0(c.getField("SIZE").getLong(null) == layout.byteSize(), name + ".SIZE is its LAYOUT's size");
            for (java.lang.reflect.Field f : c.getFields()) {
                if (f.getType() != long.class
                        || !Character.isLowerCase(f.getName().charAt(0))) {
                    continue;
                }
                String field = f.getName();
                if (layout.memberLayouts().stream()
                        .noneMatch(m -> m.name().equals(java.util.Optional.of(f.getName())))) {
                    field = field.substring(0, field.length() - 1); // a Java keyword: interface_
                }
                check0(
                        f.getLong(null)
                                == layout.byteOffset(java.lang.foreign.MemoryLayout.PathElement.groupElement(field)),
                        name + "." + f.getName() + " is its offset in LAYOUT");
            }
        }
        check(records > 100, "generated record layouts consistent (" + records + " records)");
    }

    static void check0(boolean ok, String what) {
        if (!ok) {
            throw new AssertionError(what);
        }
    }

    public static void main(String[] args) throws Throwable {
        // This thread stands for Paper's main thread; SelfTestRefusals calls from threads of their own.
        Ctx.loading(true);
        abiLayouts();
        bareLayer();
        versionAndGenerated(args);
        Layer.server = Impl.create(org.bukkit.craftbukkit.CraftServerBase.class);
        org.bukkit.Bukkit.setServer(Layer.server);
        Layer.server.init(new File("."));
        // #832: stacks, metas and players are serialized under CraftBukkit's aliases (BukkitObjectInputStream reads
        // them back)
        check(
                org.bukkit.configuration.serialization.ConfigurationSerialization.getAlias(VItemStack.class)
                                .equals("org.bukkit.inventory.ItemStack")
                        && org.bukkit.configuration.serialization.ConfigurationSerialization.getAlias(
                                        Impl.of(VItemMeta.class))
                                .equals("ItemMeta")
                        && org.bukkit.configuration.serialization.ConfigurationSerialization.getAlias(
                                        Impl.of(VPlayer.class))
                                .equals("Player")
                        && org.bukkit.configuration.serialization.ConfigurationSerialization.getClassByAlias(
                                        "org.openbukkit.VItemStack")
                                == org.bukkit.inventory.ItemStack.class,
                "configuration serialization aliases as on Paper");
        Class<?> serverClass = Layer.server.getClass();
        check(
                serverClass.getName().equals("org.bukkit.craftbukkit.CraftServer")
                        && serverClass.getDeclaredField("commandMap").get(Layer.server) == Layer.server.getCommandMap()
                        && serverClass.getDeclaredMethod("getCommandMap") != null
                        && serverClass.getDeclaredMethod("getMinecraftVersion") != null,
                "server class as on Paper (name, commandMap field, declared getCommandMap/getMinecraftVersion)");
        check(
                Layer.server.getPluginManager() instanceof org.bukkit.plugin.SimplePluginManager,
                "plugin manager is a SimplePluginManager");
        Api.publishWorlds(new long[] {0L});
        World world = (VWorld) VWorld.NEW.invokeExact(0L, "minecraft:overworld", "world");
        check(world.getName().equals("world") && world.getEnvironment() == World.Environment.NORMAL, "world name");
        Block block = world.getBlockAt(1, 2, 3);
        check(block.getRelative(org.bukkit.block.BlockFace.UP).getY() == 3, "block relative");
        Player player = VPlayer.create((VWorld) world, UUID.randomUUID(), "Alex");
        check(player.getName().equals("Alex"), "player name");
        // OldCombatMechanics reads the food rates and writes them back unchanged.
        player.setSaturatedRegenRate(player.getSaturatedRegenRate());
        check(
                player.getSaturatedRegenRate() == 10
                        && player.getUnsaturatedRegenRate() == 80
                        && player.getStarvationRate() == 80,
                "Vanilla food regeneration rates");
        check(
                refuses(player::saveData, IllegalStateException.class)
                        && refuses(player::loadData, IllegalStateException.class)
                        && !player.isOnline()
                        && player.getName().equals("Alex"),
                "saveData and loadData reject an inactive session and leave the player unchanged");
        withoutMojangClasses();
        SelfTestKinds.nmsDetection();
        SelfTestBootstrapReload.run();
        SelfTestKinds.apiGaps(world);
        // WorldEdit's and FAWE's click debouncer reads the tick in every PlayerInteractEvent: unimplemented,
        // it threw before the wand cancelled the left click, and the block broke.
        check(
                !java.lang.reflect.Modifier.isAbstract(
                        VServer.class.getDeclaredMethod("getCurrentTick").getModifiers()),
                "Server.getCurrentTick is implemented");
        check(Layer.server.getPluginCommand("none") == null, "no commands");
        SelfTestApi.scoreboards();
        SelfTestApi.blockFacts();
        SelfTestApi.standInTranslationKeys();
        SelfTestApi.menus();
        SelfTestApi.itemTexts();
        SelfTestApi.mapCanvases();
        SelfTestApi.menuViews();
        SelfTestApi.structures();
        SelfTestApi.serverCalls();
        SelfTestApi.apiPartD();
        SelfTestApi.apiGaps730();
        SelfTestApi.messagePaths();
        SelfTestApi.configFiles();
        SelfTestApi.menuTypes(player);
        SelfTestApi.registryBuilders();
        SelfTestApi.playerFeatures();
        SelfTestApi.blockStates();
        SelfTestApi.trialBlocks();
        SelfTestEvents.eventKinds();
        SelfTestEvents.restingEvents();
        SelfTestDamage.run();
        SelfTestEvents.shotForce();
        SelfTestEvents.scratchGrowth();
        SelfTestEvents.abi2Areas();
        SelfTestEvents.dialogs();
        SelfTestEvents.itemMetas();
        SelfTestEvents.itemMetasMore();
        SelfTestEvents.dataComponents();
        SelfTestEvents.useComponents();
        SelfTestEvents.worldEffects();
        playerClient();
        SelfTestKinds.entityKinds((VWorld) world);
        SelfTestFindings.run((VWorld) world);
        wardenAnger((VWorld) world);
        offThreadLocation((VWorld) world);
        SelfTestEvents.entityMore((VWorld) world);
        SelfTestEvents.unsupported683((VWorld) world);
        SelfTestEvents.unsupported692((VWorld) world);
        SelfTestApi.apiGaps736((VWorld) world);
        SelfTest739.run((VWorld) world);
        SelfTest746.run((VWorld) world);
        SelfTest748.run((VWorld) world);
        SelfTest750.run();
        SelfTest750.commandSuggestions((VWorld) world, (VPlayer) player);
        SelfTest752.run();
        SelfTestPermissions.run((VPlayer) player);
        SelfTest790.run((VWorld) world);
        SelfTest824.run();
        SelfTestLoginAddress.run();
        SelfTestTracking.run((VWorld) world);
        SelfTestInTurn.run();
        SelfTestServerState.run();
        SelfTestForeign.run();
        SelfTestForeign.nbt();
        SelfTestCommandOrder.run();
        SelfTest844.run();
        SelfTestWorldNames.run();
        SelfTest1030.run();
        SelfTestSpark.run();
        SelfTestPluginApis.run();
        SelfTestPluginLoaders.run();
        SelfTest1134.run((VWorld) world);
        SelfTestJoinHold.run();
        SelfTestFakeSpawn.run((VWorld) world);
        SelfTestRefusals.run((VWorld) world, (VPlayer) player);
        SelfTestWaitGuard.run((VWorld) world);
        SelfTestEnableOnce.run();
        SelfTestLoadOrder.run();
        SelfTestPluginHealth.run();
        SelfTestConfigUpdates.run();
        SelfTestKinds.worldParts();
        SelfTestKinds.worldServerAccess(world);
        legacyMaterials(args.length > 1 ? args[1] : null);
        oldApiNames();
        paperCommands();
        bootstrapEvents();
        SelfTestEvents.pluginRun595();
        layerClasses();
        SelfTestExit.run();
        org.bukkit.permissions.Permission node =
                new org.bukkit.permissions.Permission("test.node", org.bukkit.permissions.PermissionDefault.TRUE);
        Layer.server.getPluginManager().addPermission(node);
        check(
                Layer.server.getPluginManager().getPermission("TEST.node") == node
                        && Layer.server
                                .getPluginManager()
                                .getDefaultPermissions(false)
                                .contains(node),
                "permission registry");
        if (args.length > 0) {
            exampleDescriptions(args[0]);
        }
        System.out.println("self test passed");
    }

    /** The descriptions of the example plugins are read. */
    private static void exampleDescriptions(String directory) throws Exception {
        for (String name : new String[] {"HelloBukkit.jar", "VBench.jar"}) {
            try (JarFile jar = new JarFile(new File(directory, name));
                    InputStream in = jar.getInputStream(jar.getJarEntry("plugin.yml"))) {
                PluginDescriptionFile d = new PluginDescriptionFile(in);
                check(!d.getCommands().isEmpty(), "plugin.yml of " + d.getFullName());
            }
        }
    }

    /** The version string names the packaged layer version; every implementation class is generated. */
    private static void versionAndGenerated(String[] args) throws Throwable {
        String packaged =
                java.nio.file.Files.readAllLines(new File(args[0], "openbukkit/plugin.toml").toPath()).stream()
                        .filter(l -> l.startsWith("version = "))
                        .findFirst()
                        .orElseThrow()
                        .replace("version = ", "")
                        .replace("\"", "");
        check(
                new VBuildInfo()
                        .asString(io.papermc.paper.ServerBuildInfo.StringRepresentation.VERSION_FULL)
                        .equals(ServerGame.get().minecraft() + " (Open Bukkit Layer " + packaged + ")"),
                "version string names the layer version " + packaged);
        for (Class<?> c : new Class<?>[] {
            VServer.class,
            VWorld.class,
            VBlock.class,
            VEntity.class,
            VPlayer.class,
            VConsole.class,
            VPluginManager.class,
            VScheduler.class,
            VBridge.class,
            VOfflinePlayer.class,
            VProfile.class,
            VChunk.class,
            VWorldBorder.class,
            VUnsafe.class,
            VScoreboard.class,
            VScoreboard.VTeam.class,
            VPlayerInventory.class,
            org.openbukkit.registry.VBlockType.class,
            org.openbukkit.registry.VItemType.class,
            org.bukkit.craftbukkit.CraftServerBase.class
        }) {
            Class<?> impl = Impl.of(c);
            check(
                    c.isAssignableFrom(impl) && !java.lang.reflect.Modifier.isAbstract(impl.getModifiers()),
                    "generated " + impl.getName());
        }
    }

    /** Item and entity classes link and reflect without Mojang's classes; NMS-only members stay out. */
    private static void withoutMojangClasses() throws Throwable {
        // Item stacks without Mojang's classes (#383): linking the item classes (verifying their code, as
        // new ItemStack(type) does through VItemType) and loading CraftItemStack by name resolve no
        // Mojang type. Making a stack needs the server's registries, which this test has not.
        for (String name : new String[] {
            "org.openbukkit.VItemStack",
            "org.openbukkit.VItemMeta",
            "org.openbukkit.registry.VItemType",
            "org.bukkit.craftbukkit.inventory.CraftItemStack"
        }) {
            check(Class.forName(name).getSimpleName() != null, "item class links without Mojang's classes: " + name);
        }
        // LuckPerms reflects over CraftEntity's own members without NMS mode and replaces the
        // shared permissions of entities that are not players.
        java.lang.reflect.Method permBase =
                org.bukkit.craftbukkit.entity.CraftEntity.class.getDeclaredMethod("getPermissibleBase");
        permBase.setAccessible(true);
        java.lang.reflect.Field permField = org.bukkit.craftbukkit.entity.CraftEntity.class.getDeclaredField("perm");
        permField.setAccessible(true);
        check(
                permBase.invoke(null) == permField.get(null),
                "CraftEntity.getPermissibleBase and perm without Mojang's classes");
        // Multiverse-Inventories and others reflect over the entity classes' own members (#521).
        for (Class<?> c : new Class<?>[] {
            org.bukkit.craftbukkit.entity.CraftEntity.class,
            org.bukkit.craftbukkit.entity.CraftLivingEntity.class,
            org.bukkit.craftbukkit.entity.CraftHumanEntity.class,
            org.bukkit.craftbukkit.entity.CraftPlayer.class
        }) {
            check(
                    c.getDeclaredMethods() != null && c.getDeclaredFields() != null,
                    c.getSimpleName() + " members reflect without Mojang's classes");
        }
        // In NMS mode the CraftBukkit entity classes declare getHandle (ViaVersion's getDeclaredMethod).
        for (String name :
                new String[] {"org.bukkit.craftbukkit.entity.CraftEntity", "org.bukkit.craftbukkit.entity.CraftPlayer"
                }) {
            byte[] plain;
            try (InputStream in =
                    SelfTest.class.getClassLoader().getResourceAsStream(name.replace('.', '/') + ".class")) {
                plain = in.readAllBytes();
            }
            check(
                    java.lang.classfile.ClassFile.of()
                                    .parse(org.openbukkit.boot.LayerLoader.declareHandle(name, plain))
                                    .methods()
                                    .stream()
                                    .anyMatch(m -> m.methodName().equalsString("getHandle"))
                            && java.lang.classfile.ClassFile.of().parse(plain).methods().stream()
                                    .noneMatch(m -> m.methodName().equalsString("getHandle")),
                    name + " declares getHandle in NMS mode only");
        }
        // Without NMS mode the entity classes' superclasses keep no member naming Mojang's types:
        // WorldGuard's getMethod("getHandle") on CraftPlayer must fail with NoSuchMethodException.
        for (String name : new String[] {
            "org.bukkit.craftbukkit.entity.CraftEntityHandle",
            "org.bukkit.craftbukkit.entity.CraftPlayerHandle",
            "org.bukkit.craftbukkit.CraftWorld",
            "org.bukkit.craftbukkit.block.CraftBlock",
            "org.bukkit.craftbukkit.block.CraftBlockState",
            "org.bukkit.craftbukkit.block.CraftBlockEntityState"
        }) {
            byte[] plain;
            try (InputStream in =
                    SelfTest.class.getClassLoader().getResourceAsStream(name.replace('.', '/') + ".class")) {
                plain = in.readAllBytes();
            }
            var model = java.lang.classfile.ClassFile.of()
                    .parse(org.openbukkit.boot.LayerLoader.withoutMojangMembers(name, plain));
            check(
                    model.methods().stream()
                                    .noneMatch(m -> org.openbukkit.boot.LayerLoader.mojangTypes(
                                            m.methodType().stringValue()))
                            && model.methods().stream()
                                    .anyMatch(m -> m.methodName().equalsString("<init>")),
                    name + " has no Mojang-typed member without NMS mode");
        }
    }

    /**
     * Plugins without api-version (#544): legacy materials and data values convert with the table
     * of Minecraft's data fixers (from the jars on {@code minecraft}, a class path), and such a
     * plugin's classes see legacy materials.
     */
    @SuppressWarnings("deprecation")
    static void legacyMaterials(String minecraft) throws Exception {
        if (minecraft == null) {
            System.out.println("skipped: legacy materials (no Minecraft jars given)");
            return;
        }
        java.util.List<java.net.URL> urls = new java.util.ArrayList<>();
        for (String p : minecraft.split(File.pathSeparator)) {
            urls.add(new File(p).toURI().toURL());
        }
        long start = System.nanoTime();
        LegacyMaterials.useJars(urls.toArray(java.net.URL[]::new));
        check(
                true,
                "legacy material table from Minecraft's data fixers in " + (System.nanoTime() - start) / 1_000_000
                        + " ms");
        check(
                LegacyMaterials.modern(Material.LEGACY_WOOL, 14, true) == Material.RED_WOOL
                        && LegacyMaterials.modern(Material.LEGACY_LOG, 2, false) == Material.BIRCH_LOG
                        && LegacyMaterials.modern(Material.LEGACY_LOG, 6, false) == Material.BIRCH_LOG
                        && LegacyMaterials.modern(Material.LEGACY_STEP, 0, false) == Material.SMOOTH_STONE_SLAB
                        && LegacyMaterials.modern(Material.LEGACY_LONG_GRASS, 1, false) == Material.SHORT_GRASS
                        && LegacyMaterials.modern(Material.LEGACY_INK_SACK, 15, true) == Material.BONE_MEAL
                        && LegacyMaterials.modern(Material.LEGACY_MONSTER_EGG, 50, true) == Material.CREEPER_SPAWN_EGG
                        && LegacyMaterials.modern(Material.LEGACY_SIGN, 0, true) == Material.OAK_SIGN
                        && LegacyMaterials.modern(Material.LEGACY_SKULL_ITEM, 3, true) == Material.PLAYER_HEAD
                        && LegacyMaterials.modern(Material.LEGACY_DIAMOND_SWORD, 5, true) == Material.DIAMOND_SWORD,
                "legacy materials with data values to today's");
        check(
                LegacyMaterials.legacy(Material.RED_WOOL, false) == Material.LEGACY_WOOL
                        && LegacyMaterials.legacy(Material.OAK_SIGN, true) == Material.LEGACY_SIGN
                        && LegacyMaterials.legacy(Material.OAK_SIGN, false) == Material.LEGACY_SIGN_POST
                        && LegacyMaterials.legacy(Material.STONE, false) == Material.LEGACY_STONE
                        && LegacyMaterials.legacy(Material.NETHERITE_INGOT, true) == Material.LEGACY_AIR,
                "today's materials to legacy ones");
        var unsafe = org.bukkit.Bukkit.getUnsafe();
        check(
                unsafe.fromLegacy(new org.bukkit.material.MaterialData(Material.LEGACY_WOOL, (byte) 14), true)
                                == Material.RED_WOOL
                        && unsafe.toLegacy(Material.RED_WOOL) == Material.LEGACY_WOOL
                        && unsafe.fromLegacy(Material.LEGACY_STONE) == Material.STONE
                        && org.bukkit.UnsafeValues.isLegacyPlugin(plugin(null))
                        && !org.bukkit.UnsafeValues.isLegacyPlugin(plugin("1.16")),
                "UnsafeValues legacy conversion and legacy plugins");
        org.bukkit.material.MaterialData stairs = LegacyMaterials.data(blockData(
                Material.OAK_STAIRS, "minecraft:oak_stairs[facing=east,half=top,shape=straight,waterlogged=false]"));
        org.bukkit.material.MaterialData wool =
                LegacyMaterials.data(blockData(Material.RED_WOOL, "minecraft:red_wool"));
        check(
                stairs.getItemType() == Material.LEGACY_WOOD_STAIRS
                        && stairs.getData() == 4
                        && wool.getItemType() == Material.LEGACY_WOOL
                        && wool.getData() == 14,
                "block states to legacy data values: " + stairs + ", " + wool);
        // A plugin class rewritten as for a plugin without api-version.
        Material[] set = new Material[1];
        Block block = (Block) java.lang.reflect.Proxy.newProxyInstance(
                SelfTest.class.getClassLoader(),
                new Class<?>[] {Block.class},
                (proxy, method, a) -> switch (method.getName()) {
                    case "getType" -> Material.RED_WOOL;
                    case "setType" -> {
                        set[0] = (Material) a[0];
                        yield null;
                    }
                    default -> throw new UnsupportedOperationException(method.getName());
                });
        ClassLoader rewriting = new ClassLoader(SelfTest.class.getClassLoader()) {
            @Override
            protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
                if (!name.startsWith(LegacySample.class.getName())) {
                    return super.loadClass(name, resolve);
                }
                synchronized (getClassLoadingLock(name)) {
                    Class<?> c = findLoadedClass(name);
                    if (c == null) {
                        try (InputStream in = getParent().getResourceAsStream(name.replace('.', '/') + ".class")) {
                            byte[] b = LegacyMaterialCalls.rewrite(in.readAllBytes(), null);
                            c = defineClass(name, b, 0, b.length);
                        } catch (java.io.IOException e) {
                            throw new ClassNotFoundException(name, e);
                        }
                    }
                    return c;
                }
            }
        };
        String seen = (String) rewriting
                .loadClass(LegacySample.class.getName())
                .getMethod("run", Block.class)
                .invoke(null, block);
        int legacyCount = Material.values().length - LegacyMaterials.FIRST;
        check(
                seen.equals("LEGACY_WOOL 3 LEGACY_STONE " + legacyCount + " LEGACY_WOOL LEGACY_WOOL "
                                + (Material.LEGACY_DIRT.ordinal() - LegacyMaterials.FIRST))
                        && set[0] == Material.STONE,
                "plugin without api-version sees legacy materials: " + seen + ", set " + set[0]);
    }

    private static void layerClasses() throws Exception {
        SelfTestBridges.run();
        SelfTestNmsClasses.run();
    }

    /** API names older plugins use (#544): renamed constants and InventoryView, a class before 1.21. */
    static void oldApiNames() {
        check(
                "LEAPING".equals(LegacyNames.newName("org/bukkit/potion/PotionType", "JUMP"))
                        && "HIDE_ADDITIONAL_TOOLTIP"
                                .equals(LegacyNames.newName("org/bukkit/inventory/ItemFlag", "HIDE_POTION_EFFECTS"))
                        && "SWEEPING_EDGE"
                                .equals(LegacyNames.newName("org/bukkit/enchantments/Enchantment", "SWEEPING")),
                "old PotionType, ItemFlag and Enchantment names");
        java.lang.constant.ClassDesc view = java.lang.constant.ClassDesc.of("org.bukkit.inventory.InventoryView");
        byte[] old = java.lang.classfile.ClassFile.of()
                .build(
                        java.lang.constant.ClassDesc.of("old.Menu"),
                        cb -> cb.withMethodBody(
                                "title",
                                java.lang.constant.MethodTypeDesc.of(java.lang.constant.ConstantDescs.CD_String, view),
                                java.lang.classfile.ClassFile.ACC_PUBLIC | java.lang.classfile.ClassFile.ACC_STATIC,
                                b -> b.aload(0)
                                        .invokevirtual(
                                                view,
                                                "getTitle",
                                                java.lang.constant.MethodTypeDesc.of(
                                                        java.lang.constant.ConstantDescs.CD_String))
                                        .areturn()));
        boolean iface = java.lang.classfile.ClassFile.of()
                .parse(LegacyNames.rewrite(old, SelfTest.class.getClassLoader(), null))
                .methods()
                .stream()
                .flatMap(m -> m.code().orElseThrow().elementList().stream())
                .anyMatch(e -> e instanceof java.lang.classfile.instruction.InvokeInstruction ii
                        && ii.opcode() == java.lang.classfile.Opcode.INVOKEINTERFACE
                        && ii.name().equalsString("getTitle"));
        check(iface, "InventoryView class calls of older plugins become interface calls");
    }

    static org.bukkit.block.data.BlockData blockData(Material type, String text) {
        return (org.bukkit.block.data.BlockData) java.lang.reflect.Proxy.newProxyInstance(
                SelfTest.class.getClassLoader(),
                new Class<?>[] {org.bukkit.block.data.BlockData.class},
                (proxy, method, a) -> switch (method.getName()) {
                    case "getMaterial" -> type;
                    case "getAsString" -> text;
                    default -> throw new UnsupportedOperationException(method.getName());
                });
    }

    /** A plugin of an api-version (none: null), for {@code UnsafeValues.isLegacyPlugin}. */
    static org.bukkit.plugin.Plugin plugin(String apiVersion) throws Exception {
        PluginDescriptionFile d =
                new PluginDescriptionFile(new java.io.StringReader("name: Old\nversion: '1.0'\nmain: old.Main\n"
                        + (apiVersion != null ? "api-version: '" + apiVersion + "'\n" : "")));
        return (org.bukkit.plugin.Plugin) java.lang.reflect.Proxy.newProxyInstance(
                SelfTest.class.getClassLoader(),
                new Class<?>[] {org.bukkit.plugin.Plugin.class},
                (proxy, method, a) -> {
                    if (method.getName().equals("getDescription")) {
                        return d;
                    }
                    throw new UnsupportedOperationException(method.getName());
                });
    }

    /** A thread outside callbacks cannot use a cached location from an expired player session. */
    static void offThreadLocation(VWorld world) throws InterruptedException {
        VPlayer player = VPlayer.create(world, UUID.randomUUID(), "Steve");
        player.cacheLocation(new org.bukkit.Location(world, 0.5, 64, 0.5));
        var at = new org.bukkit.Location(world, 300.5, 150, 0.5, 90, 10);
        var draft = world.createEntity(at, org.bukkit.entity.Zombie.class);
        boolean[] rejected = new boolean[1];
        org.bukkit.Location[] seen = new org.bukkit.Location[1];
        Thread reader = new Thread(
                () -> {
                    try {
                        player.getLocation();
                    } catch (IllegalStateException expected) {
                        rejected[0] = true;
                    }
                    seen[0] = draft.getLocation();
                },
                "voice reader");
        reader.start();
        reader.join();
        check(rejected[0] && at.equals(seen[0]), "off-thread position requires a live session or detached data");
    }

    /** A warden's anger as AngerManagement keeps it (#587): per suspect, at most 150, the level by the highest. */
    static void wardenAnger(VWorld world) {
        UUID id = UUID.randomUUID();
        UUID other = UUID.randomUUID();
        VEntityKinds.DETACHED.put(id, new java.util.LinkedHashMap<>());
        VEntityKinds.DETACHED.put(other, new java.util.LinkedHashMap<>());
        var warden = (org.bukkit.entity.Warden) VEntity.create(world, id, org.bukkit.entity.EntityType.WARDEN);
        var suspect = VEntity.create(world, other, org.bukkit.entity.EntityType.PIG);
        warden.setAnger(suspect, 90);
        check(
                warden.getAnger(suspect) == 90
                        && warden.getHighestAnger() == 90
                        && warden.getAngerLevel() == org.bukkit.entity.Warden.AngerLevel.ANGRY,
                "Warden.setAnger");
        warden.increaseAnger(suspect, 100);
        check(warden.getAnger(suspect) == 150, "Warden.increaseAnger stops at 150");
        warden.clearAnger(suspect);
        check(
                warden.getAnger(suspect) == 0 && warden.getAngerLevel() == org.bukkit.entity.Warden.AngerLevel.CALM,
                "Warden.clearAnger");
        VEntityKinds.DETACHED.remove(id);
        VEntityKinds.DETACHED.remove(other);
    }
}

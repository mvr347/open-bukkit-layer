// SPDX-License-Identifier: Apache-2.0
package org.openbukkit.nms;

import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundAddEntityPacket;
import net.minecraft.network.protocol.game.ClientboundBundlePacket;
import net.minecraft.network.protocol.game.ClientboundPlayerInfoUpdatePacket;
import net.minecraft.network.protocol.game.ClientboundSetEntityDataPacket;
import net.minecraft.network.protocol.game.ServerboundSetCreativeModeSlotPacket;
import net.minecraft.server.level.ClientInformation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Display;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.Vec3;

/**
 * Offline test of NMS mode without a server: bootstrap, registries, a player mirror, packets
 * through Mojang's pipeline (what holograms and NPC plugins do), items as SNBT, Paper's
 * additions. Prints the memory and time it took. Run by {@code boot.TestLaunch}.
 */
public final class SelfTest {
    private SelfTest() {}

    static final Map<UUID, List<byte[]>> SENT = new ConcurrentHashMap<>();
    /** Serverbound bodies the tap gave Soulshale for a connection. */
    static final List<byte[]> RECEIVED = new CopyOnWriteArrayList<>();

    public static void main(String[] args) throws Throwable {
        long t0 = System.nanoTime();
        System.gc();
        long heap0 = used();
        FakeHost host = new FakeHost();
        Nms.bootstrap(host);
        long t1 = System.nanoTime();
        Path packs = Files.createTempDirectory("nms-selftest");
        List<String> diff = startWithEarlyHandshake(packs.resolve("datapacks"));
        check(diff.isEmpty(), "registries consistent: " + diff);
        long t2 = System.nanoTime();
        System.gc();
        long heap1 = used();
        System.out.printf(
                "bootstrap %d ms, data registries + shadow server %d ms, heap +%d MiB, classes %d%n",
                (t1 - t0) / 1_000_000,
                (t2 - t1) / 1_000_000,
                (heap1 - heap0) >> 20,
                ManagementFactory.getClassLoadingMXBean().getLoadedClassCount());

        attributeMaxima(host);
        UUID uuid = UUID.randomUUID();
        ServerPlayer player = Nms.player(uuid);
        check(player != null && player.getId() == 42, "player mirror with the server's id");
        check(player.level() instanceof ServerLevel && player.getX() == 1.5, "mirror position");
        check(Nms.server().getPlayerList().getPlayer(uuid) == player, "player list");

        for (var loop : List.of(VirtualChannel.loop(), VirtualChannel.timers())) {
            loop.execute(() -> {
                throw new IllegalStateException("a plugin's task fails (expected here)");
            });
            check(loop.submit(() -> true).syncUninterruptibly().getNow(), "the loop goes on after a task failed");
        }

        // What hologram plugins do: packet-only entities.
        ServerLevel level = player.level();
        Display.TextDisplay text = new Display.TextDisplay(EntityTypes.TEXT_DISPLAY, level);
        text.setPos(1, 70, 1);
        check(text.getId() >= 1_000_000, "reserved entity id " + text.getId());
        ArmorStand stand = new ArmorStand(EntityTypes.ARMOR_STAND, level);
        stand.setCustomName(Component.literal("Hologram"));
        stand.setCustomNameVisible(true);
        stand.setInvisible(true);
        var add = new ClientboundAddEntityPacket(
                stand.getId(), stand.getUUID(), 1, 70, 1, 0, 0, EntityTypes.ARMOR_STAND, 0, Vec3.ZERO, 0);
        var data = new ClientboundSetEntityDataPacket(
                stand.getId(), stand.getEntityData().packDirty());
        player.connection.send(new ClientboundBundlePacket(List.of(add, data)));
        // What NPC plugins do: a ServerPlayer that never joins.
        ServerPlayer npc = new ServerPlayer(
                Nms.server(),
                level,
                new com.mojang.authlib.GameProfile(UUID.randomUUID(), "NPC"),
                ClientInformation.createDefault());
        npc.setPos(3, 70, 3);
        // Paper's constructor (EnumSet, Entry), added in memory.
        ClientboundPlayerInfoUpdatePacket info = ClientboundPlayerInfoUpdatePacket.class
                .getConstructor(EnumSet.class, ClientboundPlayerInfoUpdatePacket.Entry.class)
                .newInstance(
                        EnumSet.of(ClientboundPlayerInfoUpdatePacket.Action.ADD_PLAYER),
                        new ClientboundPlayerInfoUpdatePacket.Entry(
                                npc.getUUID(),
                                npc.getGameProfile(),
                                true,
                                0,
                                net.minecraft.world.level.GameType.SURVIVAL,
                                null,
                                true,
                                0,
                                null));
        check(info.entries().size() == 1, "Paper's ClientboundPlayerInfoUpdatePacket(EnumSet, Entry)");
        poseFlags(host, player, npc);
        player.connection.send(info);
        for (int i = 0; i < 100 && SENT.getOrDefault(uuid, List.of()).size() < 5; i++) {
            Thread.sleep(10);
        }
        List<byte[]> sent = SENT.getOrDefault(uuid, List.of());
        List<Integer> ids = new ArrayList<>();
        for (byte[] b : sent) {
            ids.add(b[0] & 0x7f);
        }
        // bundle delimiter, add entity, entity data, delimiter, player info
        check(sent.size() == 5, "5 packets on the player's connection, got " + ids);
        check(ids.get(0).equals(ids.get(3)), "bundle delimiters " + ids);

        SelfTestChunkViews.run((ShadowLevel) level, host.chunks);
        SelfTestChunkViews.viewers(host, player);
        host.worldFolder = packs;
        SelfTestData.run(level);
        valuesAndPaperMembers();
        // Method handles: reflection would resolve every method's types, also getBukkitEntity()'s CraftBukkit ones.
        var lookup = java.lang.invoke.MethodHandles.publicLookup();
        var type = java.lang.invoke.MethodType.methodType(
                void.class, net.minecraft.world.InteractionHand.class, boolean.class);
        lookup.findVirtual(net.minecraft.world.entity.LivingEntity.class, "startUsingItem", type)
                .invoke(stand, net.minecraft.world.InteractionHand.MAIN_HAND, true);
        check(true, "Paper's LivingEntity.startUsingItem(hand, force)");
        var wolf = new net.minecraft.world.entity.animal.wolf.Wolf(EntityTypes.WOLF, level);
        lookup.findVirtual(
                        net.minecraft.world.entity.TamableAnimal.class,
                        "setInSittingPose",
                        java.lang.invoke.MethodType.methodType(void.class, boolean.class, boolean.class))
                .invoke(wolf, true, false);
        check(wolf.isInSittingPose(), "Paper's TamableAnimal.setInSittingPose(sitting, event)");
        Object tracker = net.minecraft.server.level.ServerEntity.class
                .getConstructor(
                        ServerLevel.class,
                        net.minecraft.world.entity.Entity.class,
                        net.minecraft.world.entity.UpdateInterval.class,
                        boolean.class,
                        net.minecraft.server.level.ServerEntity.Synchronizer.class,
                        java.util.Set.class)
                .newInstance(
                        level, text, net.minecraft.world.entity.UpdateInterval.NEVER, false, null, java.util.Set.of());
        check(tracker != null, "Paper's ServerEntity(..., Set)");
        npc.getClass().getField("listName").set(npc, Component.literal("npc"));
        check(true, "Paper's ServerPlayer.listName");
        ArmorStand seat = new ArmorStand(EntityTypes.ARMOR_STAND, level);
        check(
                player.startRiding(seat, true, true) && player.getVehicle() == seat,
                "player mounts a packet-only seat (sit plugins)");
        player.stopRiding();
        ArmorStand onHead = new ArmorStand(EntityTypes.ARMOR_STAND, level);
        check(
                !onHead.startRiding(player, false, true)
                        && onHead.startRiding(player, true, true)
                        && onHead.getVehicle() == player,
                "a forced ride mounts a player as Paper's does, an unforced one does not (sit plugins)");
        onHead.stopRiding();
        levelMembers(level, player);
        tickingChunks(level);
        worldMembers(level);
        paperChunks(level);
        lateTap(uuid, player);
        channelListeners();
        LoginSelfTest.loginWhileATimerWaits();
        objectHandlers();
        TapCloseSelfTest.run(host);
        fakePlayers(host, level);
        fakePlayersLater(host, level);
        lastWornItemTaken(host, npc);
        bukkitKeysSaved(host, npc);
        carriedItemSent(npc);
        System.gc();
        System.out.printf(
                "NMS self test passed; heap now +%d MiB, classes %d%n",
                (used() - heap0) >> 20,
                ManagementFactory.getClassLoadingMXBean().getLoadedClassCount());
        Nms.quit(uuid);
        System.exit(0);
    }

    /**
     * #1960, what bot plugins do (FakePlayerPlugin): their own {@code ServerPlayer}, placed with
     * {@code placeNewPlayer}, is online and the mirror at once; the position the plugin moves it to
     * goes to Soulshale as its client's move and stays while that is on its way, a teleport of
     * Soulshale reaches it, and {@code PlayerList.remove} lets it quit at once. The getters of
     * {@code DedicatedServer} read its settings.
     */
    private static void fakePlayers(FakeHost host, ServerLevel level) throws Throwable {
        var server = (net.minecraft.server.dedicated.DedicatedServer) Nms.server();
        check(server.viewDistance() > 0 && server.getMotd() != null, "DedicatedServer.settings");
        check(
                level.getGameRules().get(net.minecraft.world.level.gamerules.GameRules.NATURAL_HEALTH_REGENERATION)
                        && server.getGameRules() == level.getGameRules(),
                "the level's game rules");
        UUID id = UUID.randomUUID();
        ServerPlayer bot = new ServerPlayer(
                Nms.server(), level, new com.mojang.authlib.GameProfile(id, "Bot"), ClientInformation.createDefault());
        bot.setPos(10.5, 80, -3.5);
        // An attribute the plugin read before it places the player (VexBot): the entity has it.
        bot.getAttribute(net.minecraft.world.entity.ai.attributes.Attributes.MAX_HEALTH);
        host.registered.clear();
        Nms.server().getPlayerList().placeNewPlayer(null, bot, null);
        check(host.registered.isEmpty(), "attributes a placed player has are not registered again");
        NmsHost.Player info = host.placed.get(id);
        check(info != null && info.x() == 10.5 && info.z() == -3.5, "placeNewPlayer places the plugin's player");
        check(
                Nms.player(id) == bot && Nms.server().getPlayerList().getPlayer(id) == bot && bot.getId() == 77,
                "the plugin's player is the mirror at once");
        // The plugin's physics (doTick) moves it; its touches take nothing Soulshale's player takes.
        bot.doTick();
        check(
                ShadowLevel.reactsToTouch(net.minecraft.world.entity.item.ItemEntity.class)
                        && ShadowLevel.reactsToTouch(net.minecraft.world.entity.ExperienceOrb.class)
                        && ShadowLevel.reactsToTouch(net.minecraft.world.entity.projectile.arrow.Arrow.class)
                        && !ShadowLevel.reactsToTouch(ArmorStand.class)
                        && level.getEntities(bot, bot.getBoundingBox().inflate(100)).stream()
                                .noneMatch(e -> ShadowLevel.reactsToTouch(e.getClass())),
                "a placed player's touches find no item, orb or arrow");
        bot.setPos(11.5, 80, -3.5);
        Nms.tick();
        byte[] move = host.fed.size() < 2 ? null : host.fed.get(host.fed.size() - 2);
        byte[] tickEnd = host.fed.isEmpty() ? null : host.fed.get(host.fed.size() - 1);
        byte[] expected = Nms.encode(new net.minecraft.network.protocol.game.ServerboundMovePlayerPacket.PosRot(
                11.5, 80, -3.5, 0, 0, bot.onGround(), false));
        check(
                java.util.Arrays.equals(move, expected)
                        && java.util.Arrays.equals(
                                tickEnd,
                                Nms.encode(
                                        net.minecraft.network.protocol.game.ServerboundClientTickEndPacket.INSTANCE)),
                "its move goes to Soulshale as its client's, with the end of its tick");
        Thread.sleep(30);
        check(Nms.player(id) == bot && bot.getX() == 11.5, "the mirror keeps its move while it is on its way");
        // What a bot plugin feeds its listener (an attack) is its client's input.
        var attack = new net.minecraft.network.protocol.game.ServerboundAttackPacket(4242);
        try {
            attack.handle(bot.connection);
        } catch (net.minecraft.server.RunningOnDifferentThreadException handedOver) {
            // as Mojang's handlers off the server thread
        }
        check(
                java.util.Arrays.equals(host.fed.get(host.fed.size() - 1), Nms.encode(attack)),
                "a packet fed to its listener goes to Soulshale");
        host.placed.put(id, FakeHost.at(info, id, "Bot", 77, info.dimension(), 100.5, 64, 7.5));
        Thread.sleep(30);
        check(Nms.player(id) == bot && bot.getX() == 100.5 && bot.getZ() == 7.5, "a teleport of Soulshale reaches it");
        Nms.server().getPlayerList().remove(bot);
        check(!host.placed.containsKey(id), "PlayerList.remove lets it quit");
        Nms.quit(id);
        check(Nms.server().getPlayerList().getPlayer(id) == null, "out of the player list");
        for (int i = 0; i < 3; i++) {
            // The channel closes and tells its connection in tasks of its loop.
            VirtualChannel.loop().submit(() -> {}).syncUninterruptibly();
        }
        check(!host.kicked.contains(id), "its channel's end kicks nobody: the player may be back already");
    }

    /**
     * #1969: {@code placeNewPlayer} in an event inside its world's step, which Soulshale places
     * after the world's tick: the plugin's player stays the mirror (in the player list) until it
     * joins and is a placed player from then on, a removal meanwhile lets it quit once it joined,
     * and one that never joins stops being a mirror.
     */
    private static void fakePlayersLater(FakeHost host, ServerLevel level) {
        var list = Nms.server().getPlayerList();
        host.later = true;
        UUID id = UUID.randomUUID();
        ServerPlayer bot = new ServerPlayer(
                Nms.server(),
                level,
                new com.mojang.authlib.GameProfile(id, "Later"),
                ClientInformation.createDefault());
        bot.setPos(4.5, 80, 2.5);
        list.placeNewPlayer(null, bot, null);
        Nms.tick();
        check(
                list.getPlayer(id) == bot && host.placings.contains("placing " + id) && !host.placed.containsKey(id),
                "placeNewPlayer inside a world's step answers, the plugin's player stays its mirror");
        host.placed.put(id, host.waiting.remove(id));
        Nms.tick();
        check(Nms.player(id) == bot && list.getPlayer(id) == bot, "it is the placed player once it joined");
        list.remove(bot);
        check(!host.placed.containsKey(id), "PlayerList.remove lets it quit");
        Nms.quit(id);

        UUID gone = UUID.randomUUID();
        ServerPlayer removed = new ServerPlayer(
                Nms.server(),
                level,
                new com.mojang.authlib.GameProfile(gone, "Gone"),
                ClientInformation.createDefault());
        list.placeNewPlayer(null, removed, null);
        list.remove(removed);
        host.placed.put(gone, host.waiting.remove(gone));
        Nms.tick();
        check(!host.placed.containsKey(gone), "a player removed while it waited quits once it joined");
        Nms.quit(gone);

        UUID never = UUID.randomUUID();
        ServerPlayer lost = new ServerPlayer(
                Nms.server(),
                level,
                new com.mojang.authlib.GameProfile(never, "Never"),
                ClientInformation.createDefault());
        list.placeNewPlayer(null, lost, null);
        for (int i = 0; i < 25; i++) {
            Nms.tick();
        }
        check(
                list.getPlayer(never) == null && host.placings.contains("failed " + never),
                "a player that never joins is no mirror any more");
        host.waiting.clear();
        host.later = false;
    }

    /** Paper's {@code broadcastCarriedItem} (OpenInv's menu calls it) sends the stack on the cursor. */
    private static void carriedItemSent(ServerPlayer player) throws ReflectiveOperationException {
        var sent = new ArrayList<net.minecraft.world.item.ItemStack>();
        var menu = new net.minecraft.world.inventory.InventoryMenu(player.getInventory(), true, player);
        menu.setSynchronizer((net.minecraft.world.inventory.ContainerSynchronizer)
                java.lang.reflect.Proxy.newProxyInstance(
                        SelfTest.class.getClassLoader(),
                        new Class<?>[] {net.minecraft.world.inventory.ContainerSynchronizer.class},
                        (proxy, method, args) -> {
                            if (method.getName().equals("sendCarriedChange")) {
                                sent.add((net.minecraft.world.item.ItemStack) args[1]);
                            }
                            return method.getName().equals("createSlot")
                                    ? net.minecraft.world.inventory.RemoteSlot.PLACEHOLDER
                                    : null;
                        }));
        menu.setCarried(new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.DIAMOND));
        menu.getClass().getMethod("broadcastCarriedItem").invoke(menu);
        check(
                sent.size() == 1 && sent.getFirst().is(net.minecraft.world.item.Items.DIAMOND),
                "the stack on the cursor is sent: " + sent);
    }

    /** A plugin's own Bukkit object of an offline player: what Bukkit keeps of the player is saved with it. */
    private static void bukkitKeysSaved(FakeHost host, ServerPlayer offline) throws java.io.IOException {
        var values = new net.minecraft.nbt.CompoundTag();
        values.putString("plugin:key", "value");
        host.playerKeys.put("BukkitValues", values);
        host.playerKeys.putInt("Bukkit.MaxAirSupply", 450);
        Nms.playerIo().save(offline);
        var saved = net.minecraft.nbt.NbtIo.read(
                new java.io.DataInputStream(new java.io.ByteArrayInputStream(host.savedPlayer)),
                net.minecraft.nbt.NbtAccounter.unlimitedHeap());
        host.playerKeys = new net.minecraft.nbt.CompoundTag();
        check(
                values.equals(saved.get("BukkitValues")) && saved.getIntOr("Bukkit.MaxAirSupply", 0) == 450,
                "plugins' data of a saved offline player: " + saved.keySet());
    }

    /** A plugin that takes the last worn item of an offline player: the save names the worn items as none. */
    private static void lastWornItemTaken(FakeHost host, ServerPlayer offline) throws java.io.IOException {
        for (boolean worn : new boolean[] {true, false}) {
            offline.setItemSlot(
                    net.minecraft.world.entity.EquipmentSlot.HEAD,
                    worn
                            ? new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.DIAMOND_HELMET)
                            : net.minecraft.world.item.ItemStack.EMPTY);
            Nms.playerIo().save(offline);
            var saved = net.minecraft.nbt.NbtIo.read(
                    new java.io.DataInputStream(new java.io.ByteArrayInputStream(host.savedPlayer)),
                    net.minecraft.nbt.NbtAccounter.unlimitedHeap());
            check(
                    saved.contains("equipment")
                            && saved.getCompoundOrEmpty("equipment").contains("head") == worn,
                    "worn items of a saved offline player: " + saved.get("equipment"));
            check(
                    java.util.stream.Stream.of("ShoulderEntityLeft", "ShoulderEntityRight", "active_effects", "Tags")
                            .allMatch(saved::contains),
                    "what an offline player has none of is saved as none: " + saved.keySet());
        }
    }

    /**
     * What GSit does to show a player lying: the mirror's invisible flag and glowing tag reach the
     * server, an NPC's do not, and the mirror has the client's skin parts and main hand to copy.
     */
    private static void poseFlags(FakeHost host, ServerPlayer player, ServerPlayer npc) {
        player.setInvisible(true);
        player.setGlowingTag(false);
        npc.setInvisible(true);
        check(
                host.flags.equals(
                        List.of("invisible " + player.getUUID() + " true", "glowing " + player.getUUID() + " false")),
                "a mirror's setInvisible and setGlowingTag reach the server, an NPC's not: " + host.flags);
        check(player.isInvisible(), "the mirror is invisible itself");
        check(
                player.clientInformation().modelCustomisation() == 0x7f
                        && player.getMainArm() == net.minecraft.world.entity.HumanoidArm.LEFT,
                "the mirror has the client's skin parts and main hand");
        host.flags.clear();
    }

    /** Items and texts from their SNBT and JSON forms, and Paper's members of Mojang's classes. */
    private static void valuesAndPaperMembers() throws Throwable {
        ItemSelfTest.itemsAsMojangReadsThem();
        ItemStack sword = Values.item(
                "{id:\"minecraft:diamond_sword\",count:1,components:{\"minecraft:enchantments\":{\"minecraft:sharpness\":5}}}");
        check(sword.getCount() == 1 && sword.isEnchanted(), "item from SNBT");
        String snbt = Values.snbt(sword);
        check(snbt.contains("sharpness"), "item to SNBT " + snbt);
        Component c = Values.text("{\"text\":\"hi\",\"color\":\"red\"}");
        check(c.getString().equals("hi") && Values.toJson(c).contains("red"), "text JSON");

        check(
                java.lang.reflect.Modifier.isPublic(net.minecraft.world.entity.player.Player.class
                        .getDeclaredField("gameProfile")
                        .getModifiers()),
                "Paper's public Player.gameProfile");
        int maxValue = net.minecraft.world.entity.ai.attributes.RangedAttribute.class
                .getDeclaredField("maxValue")
                .getModifiers();
        check(
                java.lang.reflect.Modifier.isPublic(maxValue) && !java.lang.reflect.Modifier.isFinal(maxValue),
                "Paper's public, not final RangedAttribute.maxValue (EliteMobs)");
        check(
                net.minecraft.world.entity.Entity.class
                        .getDeclaredField("trackedEntity")
                        .getType()
                        .getName()
                        .equals("net.minecraft.server.level.ChunkMap$TrackedEntity"),
                "Paper's Entity.trackedEntity (ESU)");
        // Iris finds these by their exact modifiers (protected int, private final List, protected final Either).
        int height = net.minecraft.world.level.levelgen.structure.ScatteredFeaturePiece.class
                .getDeclaredField("heightPosition")
                .getModifiers();
        int children =
                net.minecraft.world.level.levelgen.structure.structures.OceanMonumentPieces.MonumentBuilding.class
                        .getDeclaredField("childPieces")
                        .getModifiers();
        int template = net.minecraft.world.level.levelgen.structure.pools.SinglePoolElement.class
                .getDeclaredField("template")
                .getModifiers();
        check(
                java.lang.reflect.Modifier.isProtected(height)
                        && !java.lang.reflect.Modifier.isFinal(height)
                        && java.lang.reflect.Modifier.isPrivate(children)
                        && java.lang.reflect.Modifier.isFinal(children)
                        && java.lang.reflect.Modifier.isProtected(template)
                        && java.lang.reflect.Modifier.isFinal(template),
                "structure piece fields keep Vanilla's access (Iris)");
        check(
                net.minecraft.server.MinecraftServer.class.getMethod("getServer") != null,
                "Paper's MinecraftServer.getServer()");
        var team = new net.minecraft.world.scores.PlayerTeam(new net.minecraft.world.scores.Scoreboard(), "t");
        Object teamPacket = net.minecraft.network.protocol.game.ClientboundSetPlayerTeamPacket.class
                .getMethod(
                        "createMultiplePlayerPacket",
                        net.minecraft.world.scores.PlayerTeam.class,
                        java.util.Collection.class,
                        net.minecraft.network.protocol.game.ClientboundSetPlayerTeamPacket.Action.class)
                .invoke(
                        null,
                        team,
                        List.of("a", "b"),
                        net.minecraft.network.protocol.game.ClientboundSetPlayerTeamPacket.Action.ADD);
        check(
                ((net.minecraft.network.protocol.game.ClientboundSetPlayerTeamPacket) teamPacket)
                                .getPlayers()
                                .size()
                        == 2,
                "Paper's ClientboundSetPlayerTeamPacket.createMultiplePlayerPacket");
        // Floodgate gives a Bedrock player's login its profile; the tap channel takes it from there.
        var login = Fields.allocate(net.minecraft.server.network.ServerLoginPacketListenerImpl.class);
        var profile = new com.mojang.authlib.GameProfile(UUID.randomUUID(), "bedrock");
        net.minecraft.server.network.ServerLoginPacketListenerImpl.class
                .getMethod("startClientVerification", com.mojang.authlib.GameProfile.class)
                .invoke(login, profile);
        check(
                TapChannel.givenProfile(login) == profile,
                "Paper's ServerLoginPacketListenerImpl.startClientVerification");
    }

    /** Mojang's neighbour updates of a level (WorldEdit) reach the server's world. */
    private static void neighbourUpdates(ServerLevel level) {
        var updates = ((FakeHost) Nms.host()).chunks.updates;
        updates.clear();
        var pos = new net.minecraft.core.BlockPos(1, 64, 2);
        var stone = net.minecraft.world.level.block.Blocks.STONE;
        var lamp = net.minecraft.world.level.block.Blocks.REDSTONE_LAMP.defaultBlockState();
        level.updateNeighborsAt(pos, stone);
        level.updateNeighborsAt(pos, stone, null);
        level.updateNeighborsAtExceptFromFacing(pos, stone, net.minecraft.core.Direction.EAST, null);
        level.neighborChanged(pos, stone, null);
        level.neighborChanged(lamp, pos, stone, null, true);
        check(
                updates.equals(java.util.List.of(
                        "around 1 64 2 stone -1",
                        "around 1 64 2 stone -1",
                        "around 1 64 2 stone 5",
                        "at 1 64 2 stone - false",
                        "at 1 64 2 stone redstone_lamp true")),
                "a level's neighbour updates go to the server: " + updates);
    }

    /** What plugins read of the shadow level and the server around it. */
    private static void levelMembers(ServerLevel level, ServerPlayer player) throws Throwable {
        check(
                !level.noCollision(new net.minecraft.world.phys.AABB(0.2, 64.2, 0.2, 0.8, 64.8, 0.8)),
                "collision checks read the server's blocks (sit plugins)");
        check(
                !level.setBlock(
                        new net.minecraft.core.BlockPos(0, 64, 0),
                        net.minecraft.world.level.block.Blocks.AIR.defaultBlockState(),
                        3),
                "A refused block write fails in the shadow level");
        neighbourUpdates(level);
        check(level.getWaypointManager() != null, "the shadow level has a waypoint manager (sit plugins)");
        check(
                ((net.minecraft.server.dedicated.DedicatedServer) Nms.server()).getProperties() != null,
                "DedicatedServer.getProperties() reads server.properties (BlockReports)");
        check(
                Nms.server().getWorldData().enabledFeatures().contains(net.minecraft.world.flag.FeatureFlags.VANILLA),
                "MinecraftServer.getWorldData() (Worlds)");
        check(
                ((net.minecraft.world.level.entity.LevelEntityGetter<?>) ServerLevel.class
                                        .getMethod("getEntities")
                                        .invoke(level))
                                .get(42)
                        == player,
                "ServerLevel.getEntities() finds the mirrors (InteractionVisualizer)");
        var dimensions = Nms.server().getWorldGenSettings().dimensions().dimensions();
        check(
                level.getSeed() == Nms.host().seed("minecraft:overworld")
                        && dimensions
                                        .get(net.minecraft.world.level.dimension.LevelStem.OVERWORLD)
                                        .generator()
                                == level.getChunkSource().getGenerator()
                        && dimensions.containsKey(net.minecraft.world.level.dimension.LevelStem.NETHER),
                "ServerLevel.getSeed and the dimensions of the world gen settings (Pl3xMap)");
        var border = level.getWorldBorder();
        check(border == level.getWorldBorder(), "one world border object per level (Pl3xMap reads it per block)");
        check(
                Nms.server()
                        .getWorldPath(net.minecraft.world.level.storage.LevelResource.ROOT)
                        .normalize()
                        .endsWith("selftest-world"),
                "MinecraftServer.getWorldPath (Voxy)");
        var chunks = ServerLevel.class.getMethod("getChunkIfLoaded", int.class, int.class);
        check(
                chunks.invoke(level, 0, 0) instanceof net.minecraft.world.level.chunk.LevelChunk chunk
                        && chunk.getBlockEntities().isEmpty()
                        && chunks.invoke(level, 5, 5) == null,
                "Paper's ServerLevel.getChunkIfLoaded (InteractionVisualizer)");
        Object relit = level.getChunkSource()
                .getLightEngine()
                .getClass()
                .getMethod(
                        "starlight$serverRelightChunks",
                        java.util.Collection.class,
                        java.util.function.Consumer.class,
                        java.util.function.IntConsumer.class)
                .invoke(level.getChunkSource().getLightEngine(), List.of(), null, null);
        check(Integer.valueOf(0).equals(relit), "Paper's starlight$serverRelightChunks (Axiom)");
        Object tickData = net.minecraft.server.MinecraftServer.class
                .getField("tickTimes5s")
                .get(Nms.server());
        check(
                tickData != null && Nms.server().tickRateManager().nanosecondsPerTick() > 0,
                "Paper's tick times (TabTPS)");
        Object ingredient = net.minecraft.world.item.crafting.Ingredient.class
                .getMethod("ofStacks", List.class)
                .invoke(null, List.of(new ItemStack(net.minecraft.world.item.Items.DIAMOND_SWORD)));
        check(
                ((net.minecraft.world.item.crafting.Ingredient) ingredient)
                                .test(new ItemStack(net.minecraft.world.item.Items.DIAMOND_SWORD))
                        && PaperBridge.stacks((net.minecraft.world.item.crafting.Ingredient) ingredient)
                                        .size()
                                == 1,
                "Paper's Ingredient.ofStacks (CustomCrafting)");
        LayerStartSelfTest.run((FakeHost) Nms.host());
        ArmorStand seat = new ArmorStand(EntityTypes.ARMOR_STAND, level);
        seat.setPos(2, 70, 2);
        var lookup = PaperMembers.entityLookup(level);
        check(
                lookup.addNewEntity(seat)
                        && ((FakeHost) Nms.host()).spawned.contains("minecraft:armor_stand")
                        && !lookup.addNewEntity(player, false),
                "Paper's EntityLookup.addNewEntity spawns in the server's world, never a player (FAWE, sit plugins)");
        var antiXray = PaperMembers.paperConfig(level).anticheat.antiXray;
        check(
                !antiXray.enabled && antiXray.maxBlockHeight == 64 && antiXray.hiddenBlocks.isEmpty(),
                "Paper's anti-xray settings are off (Voxy)");
        var attributes = (java.util.Map<?, ?>) Fields.get(
                player.getAttributes(), net.minecraft.world.entity.ai.attributes.AttributeMap.class, "attributes");
        check(
                attributes.getClass().getSimpleName().equals("WatchedAttributes"),
                "attribute map of a mirror is watched (MythicMobs)");
    }

    /** What ticks in a chunk, asked of the level and of its entity manager (EliteMobs, MythicMobs). */
    private static void tickingChunks(ServerLevel level) {
        var manager = level.getEntityManager();
        List<String> found = new ArrayList<>();
        for (int x = 0; x < 4; x++) {
            var chunk = new net.minecraft.world.level.ChunkPos(x, 0);
            var pos = new net.minecraft.core.BlockPos(x * 16 + 8, 64, 8);
            boolean entities = level.isPositionEntityTicking(pos);
            boolean blocks = level.shouldTickBlocksAt(chunk.pack());
            boolean loaded = level.areEntitiesLoaded(chunk.pack());
            check(
                    manager.canPositionTick(pos) == entities
                            && manager.canPositionTick(chunk) == entities
                            && manager.isTicking(chunk) == entities
                            && level.areEntitiesActuallyLoadedAndTicking(chunk) == entities
                            && level.canSpawnEntitiesInChunk(chunk) == entities
                            && level.isPositionTickingWithEntitiesLoaded(chunk.pack()) == blocks,
                    "one answer to what ticks in chunk " + x);
            found.add((entities ? "entities " : "") + (blocks ? "blocks " : "") + (loaded ? "loaded" : ""));
        }
        check(
                found.equals(List.of("entities blocks loaded", "blocks loaded", "loaded", "")),
                "a level tells what the server ticks: " + found);
        check(
                level.anyPlayerCloseEnoughForSpawning(net.minecraft.core.BlockPos.ZERO)
                        && !level.anyPlayerCloseEnoughForSpawning(new net.minecraft.core.BlockPos(200, 64, 0)),
                "players near a chunk are found");
        var here = new net.minecraft.world.level.ChunkPos(0, 0);
        var all = new ArrayList<net.minecraft.world.entity.Entity>();
        level.getAllEntities().forEach(all::add);
        all.removeIf(e -> !e.chunkPosition().equals(here));
        check(
                !all.isEmpty() && all.equals(PaperMembers.entities(manager, here)),
                "Paper's PersistentEntitySectionManager.getEntities(chunk) lists the chunk's mirrors (FAWE)");
        var stone = net.minecraft.world.level.block.Blocks.STONE.defaultBlockState();
        var air = net.minecraft.world.level.block.Blocks.AIR.defaultBlockState();
        level.sendBlockUpdated(new net.minecraft.core.BlockPos(1, 64, 1), air, stone, 3);
        check(true, "ServerLevel.sendBlockUpdated (WorldEdit, Nova)");
    }

    /**
     * Paper's members of worlds plugins create (Worlds; FAWE's regeneration) and of chat
     * messages (BlockReports): the offline host creates no worlds, so Paper's level constructor
     * reaches it and fails there.
     */
    private static void worldMembers(ServerLevel level) throws Throwable {
        var server = Nms.server();
        check(
                net.minecraft.server.MinecraftServer.class
                                        .getField("worldLoaderContext")
                                        .get(server)
                                instanceof net.minecraft.server.WorldLoader.DataLoadContext context
                        && context.datapackDimensions()
                                .lookup(net.minecraft.core.registries.Registries.LEVEL_STEM)
                                .isPresent()
                        && context.datapackWorldRegistries()
                                .lookup(net.minecraft.core.registries.Registries.WORLD_PRESET)
                                .isPresent()
                        && server.registryAccess()
                                .lookupOrThrow(net.minecraft.core.registries.Registries.LEVEL_STEM)
                                .containsKey(net.minecraft.world.level.dimension.LevelStem.OVERWORLD),
                "Paper's MinecraftServer.worldLoaderContext and the server's level stems (Worlds)");
        check(
                ServerLevel.class.getField("worldGenSettings").get(level)
                                instanceof net.minecraft.world.level.levelgen.WorldGenSettings settings
                        && settings.options().seed() == level.getSeed(),
                "Paper's ServerLevel.worldGenSettings (FAWE)");
        check(
                net.minecraft.world.level.Level.class.getMethod("paperConfig").invoke(level)
                                instanceof io.papermc.paper.configuration.WorldConfiguration config
                        && !config.misc.disableEndCredits,
                "Paper's Level.paperConfig() (Worlds)");
        Class<?> global = Class.forName("io.papermc.paper.configuration.GlobalConfiguration");
        Object proxies = global.getField("proxies").get(global.getMethod("get").invoke(null));
        Object velocity = proxies.getClass().getField("velocity").get(proxies);
        check(
                Boolean.FALSE.equals(velocity.getClass().getField("enabled").get(velocity))
                        && Boolean.TRUE.equals(proxies.getClass()
                                .getMethod("isProxyOnlineMode")
                                .invoke(proxies)),
                "Paper's GlobalConfiguration.proxies (floodgate, EssentialsX, XSeries)");
        Object read = net.minecraft.world.level.storage.LevelStorageSource.class
                .getMethod(
                        "readExistingSavedData",
                        net.minecraft.world.level.storage.LevelStorageSource.LevelStorageAccess.class,
                        net.minecraft.resources.ResourceKey.class,
                        net.minecraft.core.HolderGetter.Provider.class,
                        net.minecraft.world.level.saveddata.SavedDataType.class)
                .invoke(
                        null,
                        Fields.get(server, net.minecraft.server.MinecraftServer.class, "storageSource"),
                        net.minecraft.world.level.Level.OVERWORLD,
                        Nms.registries(),
                        net.minecraft.world.level.levelgen.WorldGenSettings.TYPE);
        check(
                read instanceof com.mojang.serialization.DataResult<?> result
                        && result.error().isPresent(),
                "Paper's LevelStorageSource.readExistingSavedData of a dimension that saved none");
        Object view = net.minecraft.network.chat.PlayerChatMessage.class
                .getMethod("adventureView")
                .invoke(net.minecraft.network.chat.PlayerChatMessage.system("hello"));
        check(
                view instanceof net.kyori.adventure.chat.SignedMessage message
                        && message.message().equals("hello")
                        && message.identity()
                                .uuid()
                                .equals(net.kyori.adventure.identity.Identity.nil()
                                        .uuid()),
                "Paper's PlayerChatMessage.adventureView() (BlockReports)");
        check(
                ca.spottedleaf.moonrise.patches.chunk_system.ticket.ChunkSystemTicketType.create(
                                "selftest", java.util.Comparator.<Long>naturalOrder())
                        .doesLoad(),
                "Paper's ChunkSystemTicketType.create(name, comparator) (FAWE)");
        Class<?> loaded;
        try {
            loaded = Class.forName(
                    "io.papermc.paper.world.PaperWorldLoader$LoadedWorldData", false, SelfTest.class.getClassLoader());
        } catch (ClassNotFoundException e) {
            System.out.println(
                    "skipped: Paper's ServerLevel constructor (the layer's classes are not on the class path)");
            return;
        }
        Class<?>[] types = {
            net.minecraft.server.MinecraftServer.class,
            java.util.concurrent.Executor.class,
            net.minecraft.world.level.storage.LevelStorageSource.LevelStorageAccess.class,
            net.minecraft.world.level.levelgen.WorldGenSettings.class,
            net.minecraft.resources.ResourceKey.class,
            net.minecraft.world.level.dimension.LevelStem.class,
            List.class,
            boolean.class,
            net.minecraft.resources.ResourceKey.class,
            org.bukkit.World.Environment.class,
            org.bukkit.generator.ChunkGenerator.class,
            org.bukkit.generator.BiomeProvider.class,
            net.minecraft.world.level.storage.SavedDataStorage.class,
            loaded
        };
        Throwable failure = null;
        try {
            ServerLevel.class
                    .getConstructor(types)
                    .newInstance(
                            server,
                            null,
                            null,
                            ServerLevel.class.getField("worldGenSettings").get(level),
                            net.minecraft.resources.ResourceKey.create(
                                    net.minecraft.core.registries.Registries.DIMENSION,
                                    net.minecraft.resources.Identifier.parse("selftest:new")),
                            null,
                            List.of(),
                            false,
                            null,
                            org.bukkit.World.Environment.NORMAL,
                            null,
                            null,
                            null,
                            null);
        } catch (java.lang.reflect.InvocationTargetException e) {
            failure = e.getCause();
        }
        check(
                failure instanceof UnsupportedOperationException,
                "Paper's ServerLevel constructor asks the host for the world: " + failure);
    }

    /**
     * Paper's chunk members that view distance extenders (BetterView, FartherViewDistance) write
     * chunk packets with: coordinates, Starlight light, anti-xray, writable biome codecs, the
     * section constructors and writers, chunk copies from chunk data and Moonrise's helpers.
     */
    @SuppressWarnings("unchecked")
    private static void paperChunks(ServerLevel level) throws Throwable {
        var factory = level.palettedContainerFactory();
        var section = net.minecraft.world.level.chunk.LevelChunkSection.class
                .getConstructor(
                        net.minecraft.world.level.chunk.PalettedContainer.class,
                        net.minecraft.world.level.chunk.PalettedContainer.class)
                .newInstance(factory.createForBlockStates(), factory.createForBiomes());
        section.setBlockState(1, 2, 3, net.minecraft.world.level.block.Blocks.STONE.defaultBlockState());
        io.netty.buffer.ByteBuf plain = io.netty.buffer.Unpooled.buffer();
        io.netty.buffer.ByteBuf paper = io.netty.buffer.Unpooled.buffer();
        section.write(new net.minecraft.network.FriendlyByteBuf(plain));
        Class<?> info = io.papermc.paper.antixray.ChunkPacketInfo.class;
        net.minecraft.world.level.chunk.LevelChunkSection.class
                .getMethod("write", net.minecraft.network.FriendlyByteBuf.class, info, int.class)
                .invoke(section, new net.minecraft.network.FriendlyByteBuf(paper), null, 0);
        check(
                plain.equals(paper) && plain.readableBytes() == section.getSerializedSize(),
                "Paper's LevelChunkSection(states, biomes) and write(buf, chunkPacketInfo, y)");
        io.netty.buffer.ByteBuf biomes = io.netty.buffer.Unpooled.buffer();
        net.minecraft.world.level.chunk.PalettedContainerRO.class
                .getMethod("write", net.minecraft.network.FriendlyByteBuf.class, info, int.class)
                .invoke(section.getBiomes(), new net.minecraft.network.FriendlyByteBuf(biomes), null, 0);
        check(biomes.readableBytes() > 0, "Paper's PalettedContainerRO.write(buf, chunkPacketInfo, y)");
        var empty = net.minecraft.world.level.chunk.LevelChunkSection.class
                .getConstructor(
                        net.minecraft.world.level.chunk.PalettedContainerFactory.class,
                                net.minecraft.world.level.Level.class,
                        net.minecraft.world.level.ChunkPos.class, int.class)
                .newInstance(factory, level, new net.minecraft.world.level.ChunkPos(0, 0), 0);
        check(empty.hasOnlyAir(), "Paper's LevelChunkSection(factory, level, pos, y)");
        var rw = (com.mojang.serialization.Codec<net.minecraft.world.level.chunk.PalettedContainer<?>>)
                factory.getClass().getMethod("biomeContainerRWCodec").invoke(factory);
        var encoded = factory.biomeContainerCodec()
                .encodeStart(net.minecraft.nbt.NbtOps.INSTANCE, section.getBiomes())
                .getOrThrow();
        check(
                rw.parse(net.minecraft.nbt.NbtOps.INSTANCE, encoded).getOrThrow()
                        instanceof net.minecraft.world.level.chunk.PalettedContainer<?>,
                "Paper's PalettedContainerFactory.biomeContainerRWCodec()");
        Object presets = net.minecraft.world.level.chunk.PalettedContainer.class
                .getMethod(
                        "codecRW",
                        com.mojang.serialization.Codec.class,
                        net.minecraft.world.level.chunk.Strategy.class,
                        Object.class,
                        Object[].class)
                .invoke(
                        null,
                        net.minecraft.world.level.block.state.BlockState.CODEC,
                        factory.blockStatesStrategy(),
                        factory.defaultBlockState(),
                        new Object[0]);
        check(
                presets instanceof com.mojang.serialization.Codec<?>,
                "Paper's PalettedContainer.codecRW(codec, strategy, default, presets)");
        Object controller = net.minecraft.world.level.Level.class
                .getField("chunkPacketBlockController")
                .get(level);
        check(
                controller == io.papermc.paper.antixray.ChunkPacketBlockController.NO_OPERATION_INSTANCE
                        && ((io.papermc.paper.antixray.ChunkPacketBlockController) controller)
                                        .getPresetBlockStates(level, new net.minecraft.world.level.ChunkPos(0, 0), 0)
                                == null,
                "Paper's Level.chunkPacketBlockController (no anti-xray)");

        // A chunk as BetterView builds its empty one, and one made from chunk data.
        var plains = level.registryAccess()
                .lookupOrThrow(net.minecraft.core.registries.Registries.BIOME)
                .getOrThrow(net.minecraft.world.level.biome.Biomes.PLAINS);
        var emptyChunk = new net.minecraft.world.level.chunk.EmptyLevelChunk(
                level, new net.minecraft.world.level.ChunkPos(3, -2), plains);
        var light = (ca.spottedleaf.moonrise.patches.starlight.light.SWMRNibbleArray[])
                net.minecraft.world.level.chunk.ChunkAccess.class
                        .getMethod("starlight$getBlockNibbles")
                        .invoke(emptyChunk);
        check(
                net.minecraft.world.level.chunk.ChunkAccess.class
                                        .getField("locX")
                                        .getInt(emptyChunk)
                                == 3
                        && net.minecraft.world.level.chunk.ChunkAccess.class
                                        .getField("locZ")
                                        .getInt(emptyChunk)
                                == -2
                        && light.length == ca.spottedleaf.moonrise.common.util.WorldUtil.getTotalLightSections(level)
                        && !light[1].isInitialisedVisible(),
                "Paper's ChunkAccess.locX/locZ and starlight$getBlockNibbles of a chunk without light");
        net.minecraft.nbt.CompoundTag tag = new net.minecraft.nbt.CompoundTag();
        tag.putString("status", "minecraft:full");
        tag.putInt("xPos", 5);
        tag.putInt("zPos", 6);
        tag.putBoolean("isLightOn", true);
        net.minecraft.nbt.CompoundTag sectionTag = new net.minecraft.nbt.CompoundTag();
        sectionTag.putByte("Y", (byte) 0);
        sectionTag.put(
                "block_states",
                factory.blockStatesContainerCodec()
                        .encodeStart(net.minecraft.nbt.NbtOps.INSTANCE, section.getStates())
                        .getOrThrow());
        byte[] lit = new byte[2048];
        java.util.Arrays.fill(lit, (byte) 0x77);
        sectionTag.putByteArray("BlockLight", lit);
        net.minecraft.nbt.ListTag sections = new net.minecraft.nbt.ListTag();
        sections.add(sectionTag);
        tag.put("sections", sections);
        net.minecraft.world.level.chunk.LevelChunk copy = PaperChunks.copy(level, tag);
        var copyLight = (ca.spottedleaf.moonrise.patches.starlight.light.SWMRNibbleArray[])
                net.minecraft.world.level.chunk.ChunkAccess.class
                        .getMethod("starlight$getBlockNibbles")
                        .invoke(copy);
        int lightIndex = -ca.spottedleaf.moonrise.common.util.WorldUtil.getMinLightSection(level);
        check(
                copy.getBlockState(new net.minecraft.core.BlockPos(81, 2, 99))
                                .is(net.minecraft.world.level.block.Blocks.STONE)
                        && copyLight[lightIndex].isInitialisedVisible()
                        && copyLight[lightIndex].toVanillaNibble().get(0, 0, 0) == 7
                        && net.minecraft.world.level.chunk.ChunkAccess.class
                                        .getField("locX")
                                        .getInt(copy)
                                == 5,
                "a chunk copy from chunk data, with its light (PlatformHooks.scheduleChunkLoad)");
        var data = net.minecraft.network.protocol.game.ClientboundLevelChunkPacketData.class
                .getConstructor(net.minecraft.world.level.chunk.LevelChunk.class, info)
                .newInstance(copy, null);
        check(data != null, "Paper's ClientboundLevelChunkPacketData(chunk, chunkPacketInfo)");
        var desert = level.registryAccess()
                .lookupOrThrow(net.minecraft.core.registries.Registries.BIOME)
                .getOrThrow(net.minecraft.world.level.biome.Biomes.DESERT);
        net.minecraft.world.level.chunk.ChunkAccess.class
                .getMethod("setBiome", int.class, int.class, int.class, net.minecraft.core.Holder.class)
                .invoke(copy, 5, 0, 9, desert);
        check(
                copy.getBiome(5, 0, 9).is(net.minecraft.world.level.biome.Biomes.DESERT)
                        && !copy.getBiome(4, 0, 9).is(net.minecraft.world.level.biome.Biomes.DESERT),
                "Paper's ChunkAccess.setBiome");
        var map = level.getChunkSource().chunkMap;
        check(
                map.getClass().getMethod("getVisibleChunkIfPresent", long.class).invoke(map, 0L) == null
                        && map.getClass()
                                        .getMethod("upgradeChunkTag", net.minecraft.nbt.CompoundTag.class)
                                        .invoke(map, net.minecraft.nbt.NbtUtils.addCurrentDataVersion(tag))
                                == tag,
                "the shadow chunk map has no chunk holders and keeps current chunk data (FartherViewDistance,"
                        + " BetterView)");
        check(
                ca.spottedleaf.moonrise.patches.chunk_system.scheduling.ChunkTaskScheduler.of(level)
                                .chunkHolderManager
                                .getChunkHolder(0L)
                        == null,
                "Paper's ChunkHolderManager.getChunkHolder(key): no holders");
    }

    /**
     * A plugin that adds its handlers to a player's channel in play (FartherViewDistance at join):
     * the connection is tapped from then on, the handlers see Soulshale's packets as objects and
     * drop them, and what the plugin sends passes them on its way to the client.
     */
    private static void lateTap(UUID uuid, ServerPlayer player) throws Throwable {
        List<String> seen = new CopyOnWriteArrayList<>();
        io.netty.channel.Channel own = channel(player);
        check(
                own instanceof VirtualChannel && !Mirrors.pluginChannels().contains(uuid),
                "a mirror's own channel with only Mojang's handlers is not tapped");
        own.pipeline().addAfter("packet_handler", "selftest-late-write", new io.netty.channel.ChannelDuplexHandler() {
            @Override
            public void write(
                    io.netty.channel.ChannelHandlerContext ctx, Object msg, io.netty.channel.ChannelPromise promise)
                    throws Exception {
                if (msg instanceof net.minecraft.network.protocol.game.ClientboundSetChunkCacheRadiusPacket p) {
                    seen.add("radius " + p.getRadius());
                    if (p.getRadius() != 32) {
                        promise.setSuccess();
                        return;
                    }
                }
                super.write(ctx, msg, promise);
            }
        });
        own.pipeline().addAfter("encoder", "selftest-late-read", new io.netty.channel.ChannelInboundHandlerAdapter() {
            @Override
            public void channelRead(io.netty.channel.ChannelHandlerContext ctx, Object msg) throws Exception {
                if (msg instanceof net.minecraft.network.protocol.common.ServerboundKeepAlivePacket p
                        && p.getId() == 77) {
                    seen.add("keepalive 77");
                    return;
                }
                super.channelRead(ctx, msg);
            }
        });
        Taps.check();
        Object old = Fields.get(
                player.connection, net.minecraft.server.network.ServerCommonPacketListenerImpl.class, "connection");
        SENT.remove(uuid);
        byte[] radius = Nms.encode(new net.minecraft.network.protocol.game.ClientboundSetChunkCacheRadiusPacket(10));
        byte[] passed = Taps.packet(Taps.CLIENTBOUND, Taps.PLAY, 30, uuid, null, radius, null);
        // TAB's thread took the connection right before the tap replaced it.
        ((net.minecraft.network.Connection) old)
                .send(new net.minecraft.network.protocol.game.ClientboundSetChunkCacheRadiusPacket(32));
        for (int i = 0; i < 100 && SENT.getOrDefault(uuid, List.of()).isEmpty(); i++) {
            Thread.sleep(10);
        }
        check(
                SENT.getOrDefault(uuid, List.of()).size() == 1,
                "a packet sent through the connection the tap just replaced still reaches the client");
        // TAB's thread adds its handler to the channel it took before the tap replaced it.
        own.pipeline().addBefore("packet_handler", "selftest-late-1", new io.netty.channel.ChannelDuplexHandler());
        own.pipeline().addBefore("packet_handler", "selftest-late-2", new io.netty.channel.ChannelDuplexHandler());
        List<String> names = List.of();
        for (int i = 0; i < 100 && !names.contains("selftest-late-2"); i++) {
            Thread.sleep(10);
            names = Taps.channel(uuid).pipeline().names();
        }
        check(
                names.contains("selftest-late-1")
                        && names.indexOf("selftest-late-1") < names.indexOf("selftest-late-2")
                        && names.indexOf("selftest-late-2") < names.indexOf("packet_handler"),
                "a handler added to the channel the tap just replaced moves to the tapped one " + names);
        check(
                passed == Taps.CANCEL
                        && seen.equals(List.of("radius 10"))
                        && Taps.channel(uuid) != null
                        && channel(player) == Taps.channel(uuid)
                        && Taps.channel(uuid).pipeline().get("selftest-late-write") != null
                        // The tap closes the mirror's own channel on its event loop, some seconds later.
                        && own.closeFuture().awaitUninterruptibly(8000)
                        && !own.isOpen()
                        && Taps.channel(uuid).pipeline().get(io.netty.handler.flow.FlowControlHandler.class) == null,
                "handlers added to a player's channel in play see the server's packets from then on " + seen);
        check(
                Taps.packet(
                                        Taps.SERVERBOUND,
                                        Taps.PLAY,
                                        30,
                                        uuid,
                                        null,
                                        Nms.encode(new net.minecraft.network.protocol.common.ServerboundKeepAlivePacket(
                                                77)),
                                        null)
                                == Taps.CANCEL
                        && seen.contains("keepalive 77"),
                "and the client's packets");
        SENT.remove(uuid);
        player.connection.send(new net.minecraft.network.protocol.game.ClientboundSetChunkCacheRadiusPacket(32));
        for (int i = 0; i < 100 && SENT.getOrDefault(uuid, List.of()).isEmpty(); i++) {
            Thread.sleep(10);
        }
        check(
                seen.contains("radius 32") && SENT.getOrDefault(uuid, List.of()).size() == 1,
                "a packet the plugin sends passes its handlers to the client " + seen);
        SENT.remove(uuid);
        Nms.afterJoin(uuid);
        for (int i = 0; i < 100 && SENT.getOrDefault(uuid, List.of()).isEmpty(); i++) {
            Thread.sleep(10);
        }
        check(
                SENT.getOrDefault(uuid, List.of()).size() == 1,
                "after the join listeners a tapped connection gets the chunk cache center once more (BetterView)");
    }

    private static io.netty.channel.Channel channel(ServerPlayer player) {
        Object connection = Fields.get(
                player.connection, net.minecraft.server.network.ServerCommonPacketListenerImpl.class, "connection");
        return (io.netty.channel.Channel) Fields.get(connection, net.minecraft.network.Connection.class, "channel");
    }

    /**
     * A plugin taps the listening channel while the plugins load (PacketEvents) and a client
     * connects before the shadow server's registries exist: its handshake waits for the start and
     * passes the plugin's handlers, the packet is kept.
     */
    private static List<String> startWithEarlyHandshake(Path datapacks) throws Exception {
        List<String> seen = new CopyOnWriteArrayList<>();
        net.kyori.adventure.key.Key key = net.kyori.adventure.key.Key.key("selftest", "early");
        Nms.allocate();
        io.papermc.paper.network.ChannelInitializeListenerHolder.addListener(
                key, channel -> seen.add(String.valueOf(channel.remoteAddress())));
        Taps.check();
        // id 0, protocol 128, address "", port 25565, intent status
        byte[] handshake = {0, (byte) 0x80, 0x01, 0, 0x63, (byte) 0xdd, 1};
        java.util.concurrent.CompletableFuture<byte[]> early = new java.util.concurrent.CompletableFuture<>();
        Thread client = new Thread(() -> {
            try {
                early.complete(
                        Taps.packet(Taps.SERVERBOUND, Taps.HANDSHAKE, 6, null, "127.0.0.1:4999", handshake, null));
            } catch (Throwable t) {
                early.completeExceptionally(t);
            }
        });
        client.start();
        for (int i = 0; i < 500 && client.getState() != Thread.State.TIMED_WAITING && !early.isDone(); i++) {
            Thread.sleep(10);
        }
        boolean waited = client.getState() == Thread.State.TIMED_WAITING;
        List<String> diff = Nms.start(datapacks, List.of("vanilla"));
        byte[] out = early.get(30, java.util.concurrent.TimeUnit.SECONDS);
        check(
                waited && out == null && seen.equals(List.of("/127.0.0.1:4999")),
                "a handshake before the shadow server's start waits for it and passes the plugin's handlers " + seen);
        io.papermc.paper.network.ChannelInitializeListenerHolder.removeListener(key);
        return diff;
    }

    /**
     * Paper's channel listeners (ViaVersion's way in): a registered one starts the tap, its
     * handlers get the connection's packets, and a handshake they give another protocol version
     * keeps the client's.
     */
    private static void channelListeners() {
        List<String> seen = new CopyOnWriteArrayList<>();
        net.kyori.adventure.key.Key key = net.kyori.adventure.key.Key.key("selftest", "injector");
        io.papermc.paper.network.ChannelInitializeListenerHolder.addListener(key, channel -> {
            if (((java.net.InetSocketAddress) channel.remoteAddress()).getPort() == 5002) {
                // translates as ViaVersion does: the fed buffer is released, a new one goes on
                channel.pipeline()
                        .addBefore(
                                "decoder",
                                "selftest-copy",
                                new io.netty.handler.codec.MessageToMessageDecoder<io.netty.buffer.ByteBuf>() {
                                    @Override
                                    protected void decode(
                                            io.netty.channel.ChannelHandlerContext ctx,
                                            io.netty.buffer.ByteBuf msg,
                                            List<Object> out) {
                                        out.add(io.netty.buffer.Unpooled.copiedBuffer(msg));
                                    }
                                });
            }
            channel.pipeline()
                    .addBefore("decoder", "selftest-decoder", new io.netty.channel.ChannelInboundHandlerAdapter() {
                        @Override
                        public void channelRead(io.netty.channel.ChannelHandlerContext ctx, Object msg) {
                            io.netty.buffer.ByteBuf buf = (io.netty.buffer.ByteBuf) msg;
                            seen.add(ctx.channel().remoteAddress() + " "
                                    + Taps.protocol(io.netty.buffer.ByteBufUtil.getBytes(buf)));
                            if (((java.net.InetSocketAddress) ctx.channel().remoteAddress()).getPort() == 5001) {
                                buf.setByte(buf.readerIndex() + 1, 5);
                            }
                            ctx.fireChannelRead(msg);
                        }
                    });
        });
        Taps.check();
        // id 0, protocol 128, address "", port 25565, intent login
        byte[] handshake = {0, (byte) 0x80, 0x01, 0, 0x63, (byte) 0xdd, 2};
        check(
                Taps.packet(Taps.SERVERBOUND, Taps.HANDSHAKE, 7, null, "127.0.0.1:5000", handshake, null) == null
                        && seen.equals(List.of("/127.0.0.1:5000 128")),
                "Paper's ChannelInitializeListener sees the handshake " + seen);
        check(
                Taps.packet(Taps.SERVERBOUND, Taps.HANDSHAKE, 8, null, "127.0.0.1:5001", handshake.clone(), null)
                                == null
                        && seen.size() == 2,
                "a handshake keeps the client's protocol version " + seen);
        check(
                Taps.packet(Taps.SERVERBOUND, Taps.HANDSHAKE, 9, null, "127.0.0.1:5002", handshake.clone(), null)
                                == null
                        && seen.size() == 3,
                "a handler that passes a new buffer on keeps the packet " + seen);
        io.papermc.paper.network.ChannelInitializeListenerHolder.removeListener(key);
    }

    /**
     * Handlers that work on Mojang's packet objects (ProtocolLib-style injectors, TAB, chat
     * rewriters) find the channel registered when Paper's listeners run, see the packets as
     * objects before {@code packet_handler}, and drop, keep or replace them.
     */
    private static void objectHandlers() {
        List<String> seen = new CopyOnWriteArrayList<>();
        net.kyori.adventure.key.Key key = net.kyori.adventure.key.Key.key("selftest", "objects");
        io.papermc.paper.network.ChannelInitializeListenerHolder.addListener(key, channel -> {
            seen.add("registered=" + channel.isRegistered() + " loop=" + (channel.eventLoop() != null));
            channel.pipeline()
                    .addBefore(
                            TapChannel.PACKET_HANDLER, "selftest-objects", new io.netty.channel.ChannelDuplexHandler() {
                                @Override
                                public void channelRead(io.netty.channel.ChannelHandlerContext ctx, Object msg) {
                                    seen.add("in " + msg.getClass().getSimpleName());
                                    if (msg
                                            instanceof
                                            net.minecraft.network.protocol.game.ServerboundChatCommandPacket p) {
                                        if (p.command().equals("drop")) {
                                            return;
                                        }
                                        if (p.command().equals("swap")) {
                                            msg = new net.minecraft.network.protocol.game.ServerboundChatCommandPacket(
                                                    "swapped");
                                        }
                                    }
                                    ctx.fireChannelRead(msg);
                                }

                                @Override
                                public void write(
                                        io.netty.channel.ChannelHandlerContext ctx,
                                        Object msg,
                                        io.netty.channel.ChannelPromise promise) {
                                    seen.add("out " + msg.getClass().getSimpleName());
                                    if (msg
                                            instanceof
                                            net.minecraft.network.protocol.game.ClientboundSystemChatPacket p) {
                                        if (p.content().getString().equals("drop")) {
                                            promise.setSuccess();
                                            return;
                                        }
                                        if (p.content().getString().equals("swap")) {
                                            msg = new net.minecraft.network.protocol.game.ClientboundSystemChatPacket(
                                                    Component.literal("swapped"), false);
                                        }
                                    }
                                    ctx.write(msg, promise);
                                }
                            });
            // After packet_handler, as FreedomChat's: the connection writes from the tail.
            channel.pipeline()
                    .addAfter(
                            TapChannel.PACKET_HANDLER,
                            "selftest-after",
                            new io.netty.channel.ChannelOutboundHandlerAdapter() {
                                @Override
                                public void write(
                                        io.netty.channel.ChannelHandlerContext ctx,
                                        Object msg,
                                        io.netty.channel.ChannelPromise promise) {
                                    seen.add("after " + msg.getClass().getSimpleName());
                                    ctx.write(msg, promise);
                                }
                            });
        });
        Taps.check();
        byte[] handshake = {0, (byte) 0x80, 0x01, 0, 0x63, (byte) 0xdd, 2};
        check(
                Taps.packet(Taps.SERVERBOUND, Taps.HANDSHAKE, 20, null, "127.0.0.1:5010", handshake, null) == null
                        && seen.get(0).equals("registered=true loop=true")
                        && seen.contains("in ClientIntentionPacket"),
                "Paper's listeners find the channel on its loop; handlers before packet_handler see the handshake "
                        + seen);
        byte[] keep = Nms.encode(new net.minecraft.network.protocol.game.ServerboundChatCommandPacket("keep"));
        check(
                Taps.packet(Taps.SERVERBOUND, Taps.PLAY, 20, null, null, keep, null) == null,
                "a serverbound packet object passed on unchanged");
        check(
                Taps.packet(
                                Taps.SERVERBOUND,
                                Taps.PLAY,
                                20,
                                null,
                                null,
                                Nms.encode(
                                        new net.minecraft.network.protocol.game.ServerboundChatCommandPacket("drop")),
                                null)
                        == Taps.CANCEL,
                "a serverbound packet object dropped");
        RECEIVED.clear();
        check(
                Taps.packet(
                                        Taps.SERVERBOUND,
                                        Taps.PLAY,
                                        20,
                                        null,
                                        null,
                                        Nms.encode(new net.minecraft.network.protocol.game.ServerboundChatCommandPacket(
                                                "swap")),
                                        null)
                                == Taps.CANCEL
                        && RECEIVED.size() == 1
                        && java.util.Arrays.equals(
                                RECEIVED.get(0),
                                Nms.encode(new net.minecraft.network.protocol.game.ServerboundChatCommandPacket(
                                        "swapped"))),
                "a serverbound packet object replaced");
        objectHandlersInPlay(seen, keep, handshake);
        io.papermc.paper.network.ChannelInitializeListenerHolder.removeListener(key);
    }

    /** The clientbound half of {@link #objectHandlers}: players in play, and the encoder after configuration. */
    private static void objectHandlersInPlay(List<String> seen, byte[] keep, byte[] handshake) {
        // A player in play: what plugins write while a packet passes goes around it.
        UUID tester = UUID.randomUUID();
        Taps.packet(Taps.SERVERBOUND, Taps.PLAY, 20, tester, null, keep, null);
        List<byte[]> around = new CopyOnWriteArrayList<>();
        Taps.Around a = (after, body) -> around.add(body);
        byte[] hello = Nms.encode(
                new net.minecraft.network.protocol.game.ClientboundSystemChatPacket(Component.literal("hello"), false));
        check(
                Taps.packet(Taps.CLIENTBOUND, Taps.PLAY, 20, tester, null, hello, a) == null
                        && seen.contains("out ClientboundSystemChatPacket")
                        && seen.contains("after ClientboundSystemChatPacket"),
                "handlers above the encoder see a clientbound packet object " + seen);
        check(
                Taps.packet(
                                        Taps.CLIENTBOUND,
                                        Taps.PLAY,
                                        20,
                                        tester,
                                        null,
                                        Nms.encode(new net.minecraft.network.protocol.game.ClientboundSystemChatPacket(
                                                Component.literal("drop"), false)),
                                        a)
                                == Taps.CANCEL
                        && around.isEmpty(),
                "a clientbound packet object dropped");
        check(
                Taps.packet(
                                        Taps.CLIENTBOUND,
                                        Taps.PLAY,
                                        20,
                                        tester,
                                        null,
                                        Nms.encode(new net.minecraft.network.protocol.game.ClientboundSystemChatPacket(
                                                Component.literal("swap"), false)),
                                        a)
                                == Taps.CANCEL
                        && around.size() == 1
                        && java.util.Arrays.equals(
                                around.get(0),
                                Nms.encode(new net.minecraft.network.protocol.game.ClientboundSystemChatPacket(
                                        Component.literal("swapped"), false))),
                "a clientbound packet object replaced in its place");
        // finish_configuration passes Mojang's encoder, which then waits for the next protocol.
        Taps.packet(Taps.SERVERBOUND, Taps.HANDSHAKE, 21, null, "127.0.0.1:5011", handshake.clone(), null);
        Taps.packet(
                Taps.CLIENTBOUND,
                Taps.CONFIGURATION,
                21,
                null,
                null,
                encodeConfiguration(
                        net.minecraft.network.protocol.configuration.ClientboundFinishConfigurationPacket.INSTANCE),
                null);
        UUID other = UUID.randomUUID();
        Taps.packet(Taps.SERVERBOUND, Taps.PLAY, 21, other, null, keep, null);
        check(
                Taps.packet(Taps.CLIENTBOUND, Taps.PLAY, 21, other, null, hello, a) == null
                        && Taps.channel(other).pipeline().get("encoder")
                                instanceof net.minecraft.network.PacketEncoder<?>
                        && Taps.channel(other).pipeline().get("unbundler") != null,
                "the encoder and bundle unpacker are back after finish_configuration");
        creativeSlot(seen, tester, other);
    }

    private static void creativeSlot(List<String> seen, UUID tester, UUID other) {
        FakeHost host = (FakeHost) Nms.host();
        host.creative = tester;
        var packet =
                new ServerboundSetCreativeModeSlotPacket(36, new ItemStack(net.minecraft.world.item.Items.STONE, 3));
        var buf = io.netty.buffer.Unpooled.buffer();
        Nms.bindServerbound(Taps.channel(tester)).codec().encode(buf, packet);
        byte[] body = io.netty.buffer.ByteBufUtil.getBytes(buf);
        buf.release();
        seen.clear();
        RECEIVED.clear();
        byte[] truncated = java.util.Arrays.copyOf(body, body.length - 1);
        check(
                Taps.packet(Taps.SERVERBOUND, Taps.PLAY, 21, other, null, body, null) == null
                        && Taps.packet(Taps.SERVERBOUND, Taps.PLAY, 20, tester, null, truncated, null) == null
                        && seen.isEmpty()
                        && Taps.packet(Taps.SERVERBOUND, Taps.PLAY, 20, tester, null, body, null) == null
                        && seen.equals(List.of("in ServerboundSetCreativeModeSlotPacket"))
                        && RECEIVED.isEmpty(),
                "only the creative player passes a slot object once, even after a malformed body");
        host.creative = null;
        seen.clear();
        check(
                Taps.packet(Taps.SERVERBOUND, Taps.PLAY, 20, tester, null, body, null) == null
                        && seen.isEmpty()
                        && RECEIVED.isEmpty(),
                "the same connection respects a change back to survival");
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static byte[] encodeConfiguration(net.minecraft.network.protocol.Packet<?> packet) {
        io.netty.buffer.ByteBuf buf = io.netty.buffer.Unpooled.buffer();
        ((net.minecraft.network.codec.StreamCodec)
                        net.minecraft.network.protocol.configuration.ConfigurationProtocols.CLIENTBOUND.codec())
                .encode(buf, packet);
        return io.netty.buffer.ByteBufUtil.getBytes(buf);
    }

    /** A plugin writes {@code RangedAttribute.maxValue} by reflection, as EliteMobs does. */
    private static void attributeMaxima(FakeHost host) throws ReflectiveOperationException {
        var health = net.minecraft.world.entity.ai.attributes.Attributes.MAX_HEALTH.value();
        var damage = net.minecraft.world.entity.ai.attributes.Attributes.ATTACK_DAMAGE.value();
        check(damage.sanitizeValue(1e9) == 4000, "attributes start with the server's highest values");
        var field = net.minecraft.world.entity.ai.attributes.RangedAttribute.class.getDeclaredField("maxValue");
        AttributeMaxima.sync();
        check(!host.maxima.containsKey("minecraft:max_health"), "an unchanged maximum is not sent");
        field.setDouble(health, 100_000);
        AttributeMaxima.sync();
        check(host.maxima.get("minecraft:max_health") == 100_000, "a plugin's highest health reaches the server");
        field.setDouble(health, Double.POSITIVE_INFINITY);
        AttributeMaxima.sync();
        check(host.maxima.get("minecraft:max_health") == Double.MAX_VALUE, "no limit is the highest number");
        field.setDouble(health, Double.NaN);
        AttributeMaxima.sync();
        check(host.maxima.get("minecraft:max_health") == Double.MAX_VALUE, "a value that is no maximum stays out");
        host.maxima.put("minecraft:max_health", 1024.0);
        for (int i = 0; i < 40; i++) {
            AttributeMaxima.tick();
        }
        check(health.sanitizeValue(5000) == 1024, "a maximum changed on the server reaches Java");
        // written in onLoad, before the bootstrap ended
        host.maxima.remove("minecraft:max_health");
        field.setDouble(health, 50_000);
        AttributeMaxima.start(host);
        check(
                health.sanitizeValue(1e9) == 50_000 && host.maxima.get("minecraft:max_health") == 50_000,
                "a highest value written during the bootstrap stays and reaches the server");
        check(damage.sanitizeValue(1e9) == 4000, "the others start with the server's");
    }

    private static long used() {
        Runtime r = Runtime.getRuntime();
        return r.totalMemory() - r.freeMemory();
    }

    static void check(boolean ok, String what) {
        if (!ok) {
            throw new AssertionError(what);
        }
        System.out.println("ok " + what);
    }
}

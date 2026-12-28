// SPDX-License-Identifier: Apache-2.0
package org.openbukkit.nms;

import com.mojang.brigadier.CommandDispatcher;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.protocol.game.ClientboundSetEntityDataPacket;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;

/** The layer's classes before and once NMS mode runs, as plugins meet them while the server starts (#2356). */
final class LayerStartSelfTest {
    private LayerStartSelfTest() {}

    /** The commands plugins added to Mojang's tree. */
    private static final List<Object> COMMANDS = new CopyOnWriteArrayList<>();

    /** The part of the test's host that takes them. */
    interface CommandHost extends NmsHost {
        @Override
        default void registerCommand(Object node) {
            COMMANDS.add(node);
        }
    }

    static void run(FakeHost host) throws Exception {
        upstreamCommands();
        Class<?> mode = Class.forName("org.openbukkit.NmsMode");
        var attached = mode.getDeclaredField("attached");
        var running = mode.getDeclaredField("running");
        attached.setAccessible(true);
        running.setAccessible(true);
        attached.set(null, true);
        try {
            Object values = Class.forName("org.openbukkit.VPersistentData")
                    .getConstructor()
                    .newInstance();
            SelfTest.check(
                    values != null,
                    "persistent data (an item's meta) in onLoad, before NMS mode runs (EasyArmorStands)");
            packetHandles();
            wrapperHandles();
            attributeMaximaInTime(host);
            running.set(null, true);
            Class<?> type = Class.forName("io.papermc.paper.command.brigadier.PaperCommands");
            Object commands = type.getField("INSTANCE").get(null);
            type.getMethod("setValid").invoke(commands);
            var context = type.getDeclaredField("buildContext");
            context.setAccessible(true);
            SelfTest.check(
                    context.get(commands) instanceof net.minecraft.commands.CommandBuildContext,
                    "PaperCommands.buildContext in the COMMANDS event (MonkeyLib538)");
        } finally {
            running.set(null, false);
            attached.set(null, false);
        }
    }

    /** Raises the highest health while it loads and again while it enables, as EliteMobs does. */
    static final class RaisesHealth extends org.bukkit.plugin.java.JavaPlugin {
        private final net.minecraft.world.entity.ai.attributes.Attribute health =
                net.minecraft.world.entity.ai.attributes.Attributes.MAX_HEALTH.value();

        @SuppressWarnings("deprecation")
        RaisesHealth(org.bukkit.Server server, org.bukkit.plugin.PluginDescriptionFile description) {
            super(
                    new org.bukkit.plugin.java.JavaPluginLoader(server),
                    description,
                    new java.io.File("raises-health"),
                    new java.io.File("raises-health.jar"));
        }

        private void raise(double max) {
            Fields.set(health, net.minecraft.world.entity.ai.attributes.RangedAttribute.class, "maxValue", max);
        }

        @Override
        public void onLoad() {
            raise(70_000);
        }

        @Override
        public void onEnable() {
            raise(80_000);
        }
    }

    /**
     * The highest values a plugin writes in {@code onLoad} and {@code onEnable} are at the server when
     * the plugin loaded or enabled, not a tick later: the worlds and players the server loads next would
     * lose the health above the old one.
     */
    private static void attributeMaximaInTime(FakeHost host) throws Exception {
        String name = "minecraft:max_health";
        double before = host.maxima.get(name);
        Class<?> layerType = Class.forName("org.openbukkit.Layer");
        for (String service : List.of("VBridge", "VPluginLoader")) { // as Layer.load does
            Class.forName("org.openbukkit.Impl")
                    .getMethod("of", Class.class)
                    .invoke(null, Class.forName("org.openbukkit." + service));
        }
        var server = layerType.getField("server");
        var bukkit = org.bukkit.Bukkit.class.getDeclaredField("server");
        bukkit.setAccessible(true);
        Object old = server.get(null);
        Object oldBukkit = bukkit.get(null);
        if (old == null) {
            Class<?> base = Class.forName("org.bukkit.craftbukkit.CraftServerBase");
            server.set(
                    null,
                    Class.forName("org.openbukkit.Impl")
                            .getMethod("create", Class.class)
                            .invoke(null, base));
        }
        try {
            var description = new org.bukkit.plugin.PluginDescriptionFile(new java.io.StringReader(
                    "name: RaisesHealth\nversion: '1'\nmain: " + RaisesHealth.class.getName() + "\n"));
            var plugin = new RaisesHealth((org.bukkit.Server) server.get(null), description);
            var candidate = made("org.openbukkit.Layer$Candidate", plugin.getDataFolder(), description, false);
            var onLoad = layerType.getDeclaredMethod("onLoad", Class.forName("org.openbukkit.Layer$Created"));
            onLoad.setAccessible(true);
            onLoad.invoke(made("org.openbukkit.Layer"), made("org.openbukkit.Layer$Created", candidate, plugin, null));
            SelfTest.check(host.maxima.get(name) == 70_000, "a highest health set in onLoad is at the server after it");
            var create = Class.forName("org.openbukkit.VPluginManager")
                    .getDeclaredMethod("create", org.bukkit.Server.class, org.bukkit.command.SimpleCommandMap.class);
            create.setAccessible(true);
            Object manager = create.invoke(
                    null,
                    server.get(null),
                    new org.bukkit.command.SimpleCommandMap(plugin.getServer(), new HashMap<>()));
            var managers = Class.forName("org.openbukkit.VServerWorlds").getDeclaredField("pluginManager");
            managers.setAccessible(true);
            managers.set(server.get(null), manager);
            bukkit.set(null, server.get(null));
            try {
                ((org.bukkit.plugin.PluginManager) manager).enablePlugin(plugin);
            } catch (RuntimeException e) {
                // There is no whole server: what comes after the maxima (its plugin list) fails.
            }
            SelfTest.check(host.maxima.get(name) == 80_000, "one set in onEnable is at the server after it");
            plugin.raise(before);
            AttributeMaxima.sync();
        } finally {
            server.set(null, old);
            bukkit.set(null, oldBukkit);
        }
    }

    /** An object of the layer by the constructor that takes that many arguments. */
    private static Object made(String type, Object... arguments) throws Exception {
        for (var c : Class.forName(type).getDeclaredConstructors()) {
            if (c.getParameterCount() == arguments.length) {
                c.setAccessible(true);
                return c.newInstance(arguments);
            }
        }
        throw new NoSuchMethodException(type);
    }

    /**
     * The handle of the layer's ProtocolLib packets is Mojang's packet object: plugins read it,
     * change its values in place and find changed fields in it (HoloMobHealth).
     */
    private static void packetHandles() throws Exception {
        Class<?> type = Class.forName("com.comphenix.protocol.events.PacketContainer");
        var named = new ClientboundSetEntityDataPacket(
                7, List.of(new SynchedEntityData.DataValue<>(3, EntityDataSerializers.BOOLEAN, true)));
        Object container = type.getMethod("fromPacket", Object.class).invoke(null, named);
        // The server gives a packet's id; there is none here.
        Object packetType = type.getMethod("getType").invoke(container);
        var id = packetType.getClass().getDeclaredField("id");
        id.setAccessible(true);
        id.set(packetType, (int) Nms.encode(named)[0]);

        var handle = type.getMethod("getHandle");
        boolean read = handle.invoke(container) instanceof ClientboundSetEntityDataPacket p
                && p.id() == 7
                && p.packedItems().equals(named.packedItems())
                && handle.invoke(container) == p
                && !(boolean) type.getMethod("isChanged").invoke(container);
        SelfTest.check(read, "PacketContainer.getHandle() is Mojang's packet (HoloMobHealth)");

        var changed = new SynchedEntityData.DataValue<>(3, EntityDataSerializers.BOOLEAN, false);
        ((ClientboundSetEntityDataPacket) handle.invoke(container))
                .packedItems()
                .set(0, changed);
        byte[] body = (byte[]) type.getMethod("encode").invoke(container);
        SelfTest.check(
                Arrays.equals(body, Nms.encode(new ClientboundSetEntityDataPacket(7, List.of(changed)))),
                "a value changed in the handle goes into the packet");

        Object integers = type.getMethod("getIntegers").invoke(container);
        integers.getClass().getMethod("write", int.class, Object.class).invoke(integers, 0, 8);
        SelfTest.check(
                handle.invoke(container) instanceof ClientboundSetEntityDataPacket p
                        && p.id() == 8
                        && p.packedItems().equals(List.of(changed)),
                "a changed field is in the handle");
    }

    private static Object call(Object on, String method, Class<?>[] types, Object... arguments) throws Exception {
        boolean isStatic = on instanceof Class<?>;
        Class<?> type = isStatic ? (Class<?>) on : on.getClass();
        return type.getMethod(method, types).invoke(isStatic ? null : on, arguments);
    }

    private static Object handle(Object wrapper) throws Exception {
        return call(wrapper, "getHandle", new Class<?>[0]);
    }

    /**
     * The wrappers of the layer's ProtocolLib take Mojang's objects and give them as handles, and
     * packets take them where they hold wrappers.
     */
    private static void wrapperHandles() throws Exception {
        String wrappers = "com.comphenix.protocol.wrappers.";
        Class<?>[] object = {Object.class};
        Class<?> text = Class.forName(wrappers + "WrappedChatComponent");
        var component = net.minecraft.network.chat.Component.literal("a").withStyle(net.minecraft.ChatFormatting.RED);
        Object made = call(text, "fromJson", new Class<?>[] {String.class}, "{\"text\":\"a\",\"color\":\"red\"}");
        SelfTest.check(handle(made).equals(component), "WrappedChatComponent.getHandle() is Mojang's component");
        Object taken = call(text, "fromHandle", object, component);
        component.append("b");
        SelfTest.check(
                handle(taken) == component
                        && call(taken, "getJson", new Class<?>[0]).toString().contains("\"b\""),
                "a component changed in the handle is in the wrapper");

        Class<?> data = Class.forName(wrappers + "WrappedBlockData");
        var stone = net.minecraft.world.level.block.Blocks.STONE.defaultBlockState();
        Object block = call(data, "fromHandle", object, stone);
        SelfTest.check(
                handle(block) == stone
                        && data.getMethod("getStateId").invoke(block).equals(1),
                "WrappedBlockData.getHandle() is Mojang's block state");

        var property = new com.mojang.authlib.properties.Property("textures", "value", "signature");
        var profile = new com.mojang.authlib.GameProfile(
                java.util.UUID.randomUUID(),
                "Somebody",
                new com.mojang.authlib.properties.PropertyMap(
                        com.google.common.collect.ImmutableMultimap.of("textures", property)));
        SelfTest.check(
                handle(call(Class.forName(wrappers + "WrappedGameProfile"), "fromHandle", object, profile))
                                .equals(profile)
                        && handle(call(
                                        Class.forName(wrappers + "WrappedSignedProperty"),
                                        "fromHandle",
                                        object,
                                        property))
                                .equals(property),
                "profiles and their properties go both ways");

        var name = new SynchedEntityData.DataValue<>(
                2, EntityDataSerializers.OPTIONAL_COMPONENT, java.util.Optional.of(component));
        var item = new SynchedEntityData.DataValue<>(
                8,
                EntityDataSerializers.ITEM_STACK,
                new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.STONE));
        var values = Class.forName(wrappers + "WrappedDataValue").getConstructor(Object.class);
        SelfTest.check(handle(values.newInstance(name)).equals(name), "a data value goes both ways");
        SelfTest.check(
                handle(values.newInstance(item)) instanceof SynchedEntityData.DataValue<?> v
                        && v.id() == 8
                        && v.value() instanceof net.minecraft.world.item.ItemStack s
                        && s.is(net.minecraft.world.item.Items.STONE),
                "a data value the layer does not decode goes both ways");
        Object serializer = call(
                Class.forName(wrappers + "WrappedDataWatcher$Registry"),
                "fromHandle",
                object,
                EntityDataSerializers.BOOLEAN);
        var accessor = new net.minecraft.network.syncher.EntityDataAccessor<>(4, EntityDataSerializers.BOOLEAN);
        Object watched = Class.forName(wrappers + "WrappedDataWatcher$WrappedDataWatcherObject")
                .getConstructor(Object.class)
                .newInstance(accessor);
        SelfTest.check(
                handle(serializer) == EntityDataSerializers.BOOLEAN
                        && handle(watched).equals(accessor),
                "serializers and accessors go both ways");

        Class<?> type = Class.forName("com.comphenix.protocol.events.PacketContainer");
        Object container = type.getMethod("fromPacket", Object.class)
                .invoke(null, new ClientboundSetEntityDataPacket(7, List.of()));
        Object modifier = call(container, "getDataValueCollectionModifier", new Class<?>[0]);
        call(modifier, "write", new Class<?>[] {int.class, Object.class}, 0, List.of(name, item));
        byte[] expected = Nms.encode(new ClientboundSetEntityDataPacket(7, List.of(name, item)));
        Object packetType = type.getMethod("getType").invoke(container);
        var id = packetType.getClass().getDeclaredField("id");
        id.setAccessible(true);
        id.set(packetType, (int) expected[0]);
        SelfTest.check(
                Arrays.equals((byte[]) type.getMethod("encode").invoke(container), expected),
                "a packet takes Mojang's data values");
    }

    /** A command in {@code Commands.upstreamDispatcher}, as CustomCrafting registers its own. */
    @SuppressWarnings("unchecked")
    private static void upstreamCommands() throws Exception {
        var dispatcher = (CommandDispatcher<CommandSourceStack>)
                Commands.class.getField("upstreamDispatcher").get(Nms.server().getCommands());
        boolean none = COMMANDS.isEmpty();
        var node = dispatcher.register(Commands.literal("customcrafting").executes(c -> 7));
        SelfTest.check(
                none
                        && COMMANDS.equals(List.of(node))
                        && dispatcher.getRoot().getChild("give") != null
                        && dispatcher.execute("customcrafting", Nms.server().createCommandSourceStack()) == 7,
                "Commands.upstreamDispatcher has Vanilla's commands and hands a plugin's on (CustomCrafting)");
    }
}

// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_BYTE;
import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;

import java.lang.foreign.MemorySegment;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import net.minecraft.world.item.ItemStack;
import org.bukkit.Location;
import org.bukkit.craftbukkit.inventory.CraftItemStack;
import org.openbukkit.abi.*;
import org.openbukkit.jvm.Native;
import org.openbukkit.nms.Items;
import org.openbukkit.nms.Nms;
import org.openbukkit.nms.NmsHost;

/**
 * The layer's side of NMS mode: Soulshale's state and effects for the shadow server, through the
 * layer's API objects and the plugin ABI. Loaded only in NMS mode (links Mojang's, NMS module's).
 */
final class NmsBridge implements NmsHost {
    private NmsBridge() {}

    private static final NmsBridge INSTANCE = new NmsBridge();
    /** The layer's serialized thread (Bukkit's main thread): the one running the callbacks. */
    static volatile Thread serverThread;

    static void bootstrap() {
        Nms.bootstrap(INSTANCE);
        org.openbukkit.nms.DataFixerLease.keep(NmsMode.dataFixerKeep);
        try {
            NmsEntities.listSchedulers(Nms.allocate());
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    static List<String> start() throws Exception {
        serverThread = Thread.currentThread();
        Native.scratch();
        String dir = Native.readString(buf -> SoulData.data_pack_dir(Native.plugin, buf));
        List<String> packs = Native.strings(sink -> SoulData.data_packs(Native.plugin, sink));
        if (dir == null || packs == null) {
            return List.of("the server does not list its data packs");
        }
        return Nms.start(Path.of(dir), packs);
    }

    static Object damageSource(org.bukkit.damage.DamageSource source) {
        @SuppressWarnings("unchecked")
        var type =
                (net.minecraft.core.Holder<net.minecraft.world.damagesource.DamageType>) NmsRegistries.registryHolder(
                        "damage_type", source.getDamageType().getKey());
        if (type == null) {
            throw new IllegalArgumentException(
                    "unknown damage type " + source.getDamageType().getKey());
        }
        var causing = mirror(source.getCausingEntity());
        var direct = mirror(source.getDirectEntity());
        if (causing != null || direct != null) {
            return new net.minecraft.world.damagesource.DamageSource(type, direct, causing);
        }
        Location at = source.getDamageLocation();
        if (at != null) {
            return new net.minecraft.world.damagesource.DamageSource(
                    type, new net.minecraft.world.phys.Vec3(at.getX(), at.getY(), at.getZ()));
        }
        return new net.minecraft.world.damagesource.DamageSource(type);
    }

    private static net.minecraft.world.entity.Entity mirror(org.bukkit.entity.Entity entity) {
        return entity instanceof VEntity v ? (net.minecraft.world.entity.Entity) handle(v) : null;
    }

    static Object handle(VEntity entity) {
        return EntityHandles.of(entity);
    }

    /** An entity a plugin removed: its mirror (and a plugin's own Bukkit object of it) is forgotten. */
    static void removed(UUID uuid) {
        EntityHandles.forget(uuid);
        Nms.removed(uuid);
    }

    static Object chunk(VWorld world, int x, int z) {
        return Nms.chunk(world.dimensionKey(), x, z);
    }

    static Object level(VWorld world) {
        return Nms.level(world.dimensionKey());
    }

    static Object server() {
        return Nms.server();
    }

    static NmsMode.WirePacket wire(Object packet) {
        if (!(packet instanceof net.minecraft.network.protocol.Packet<?> p)) {
            return null;
        }
        byte[] body = Nms.encode(p);
        return body == null
                ? null
                : new NmsMode.WirePacket(
                        p.type().id().getPath(),
                        p.type().flow() == net.minecraft.network.protocol.PacketFlow.CLIENTBOUND,
                        body);
    }

    static Object commandSource(org.bukkit.command.CommandSender sender) {
        if (sender instanceof VPlayer p) {
            return ((net.minecraft.server.level.ServerPlayer) handle(p)).createCommandSourceStack();
        }
        return Nms.server().createCommandSourceStack();
    }

    static io.papermc.paper.command.brigadier.CommandSourceStack paperSource(
            org.bukkit.command.CommandSender sender, org.bukkit.Location at, org.bukkit.entity.Entity executor) {
        return PaperSource.of(commandSource(sender), sender, at, executor);
    }

    static Object blockState(int id) {
        return net.minecraft.world.level.block.Block.BLOCK_STATE_REGISTRY.byId(id);
    }

    static Object toMojang(org.bukkit.inventory.ItemStack stack) {
        if (stack instanceof CraftItemStack c && c.handle != null) {
            return c.handle.copy();
        }
        if (stack == null || stack.isEmpty()) {
            return ItemStack.EMPTY;
        }
        return org.openbukkit.nms.Values.item(stack == null ? "" : VItemStack.snbt(stack));
    }

    static org.bukkit.inventory.ItemStack toBukkit(Object stack, boolean mirror) {
        ItemStack mojang = (ItemStack) stack;
        VItemStack v = VItemStack.empty();
        ((CraftItemStack) v).handle = mirror || mojang.isEmpty() ? mojang : mojang.copy();
        v.handleSeen = null;
        pull(v);
        return v;
    }

    static VItemStack craftStack(org.bukkit.Material type, int amount) {
        return new CraftItemStack(type, amount);
    }

    static Object newMojangStack(Object item) {
        return new ItemStack((net.minecraft.world.item.Item) item);
    }

    /** A server stack's Mojang stack, current with the Bukkit side; null without one. */
    static ItemStack handle(VItemStack v) {
        return v instanceof CraftItemStack c ? c.handle : null;
    }

    static void attach(VItemStack v) {
        if (v instanceof CraftItemStack c) {
            c.handle = mojang(c);
            v.handleSeen = Items.snapshot(c.handle);
        }
    }

    static void attachCopy(VItemStack copy, VItemStack original) {
        CraftItemStack c = (CraftItemStack) copy;
        ItemStack handle = ((CraftItemStack) original).handle;
        c.handle = handle.isEmpty() ? ItemStack.EMPTY : handle.copy();
        copy.handleSeen = Items.snapshot(c.handle);
    }

    static void pull(VItemStack v) {
        CraftItemStack c = (CraftItemStack) v;
        if (Items.changed(c.handle, v.handleSeen)) {
            v.load(org.openbukkit.nms.Values.snbt(c.handle));
            v.handleSeen = Items.snapshot(c.handle);
        }
    }

    static void push(VItemStack v) {
        CraftItemStack c = (CraftItemStack) v;
        ItemStack fresh = mojang(c);
        if (!Items.assign(c.handle, fresh)) {
            c.handle = fresh;
        }
        v.handleSeen = Items.snapshot(c.handle);
    }

    static void pushAmount(VItemStack v, int amount) {
        CraftItemStack c = (CraftItemStack) v;
        if (c.handle.isEmpty() || amount <= 0) {
            push(c);
            return;
        }
        c.handle.setCount(amount);
        v.handleSeen = Items.snapshot(c.handle);
    }

    /** Mojang's items by {@code Material} ordinal, looked up once each (the registry is frozen). */
    private static final net.minecraft.world.item.Item[] ITEMS =
            new net.minecraft.world.item.Item[org.bukkit.Material.values().length];

    /** Mojang's stack for a server stack's state (a plain one without SNBT). */
    private static ItemStack mojang(VItemStack v) {
        if (v.isEmpty()) {
            return ItemStack.EMPTY;
        }
        if (v.plain()) {
            org.bukkit.Material type = v.getType();
            net.minecraft.world.item.Item item = ITEMS[type.ordinal()];
            if (item == null) {
                org.bukkit.NamespacedKey key = type.getKey();
                item = net.minecraft.core.registries.BuiltInRegistries.ITEM.getValue(
                        Nms.id(key.getNamespace(), key.getKey()));
                ITEMS[type.ordinal()] = item;
            }
            return new ItemStack(item, v.getAmount());
        }
        return org.openbukkit.nms.Values.item(v.rawSnbt());
    }

    static void joined(UUID player) {
        Nms.joined(player);
    }

    static void afterJoin(UUID player) {
        Nms.afterJoin(player);
    }

    static void quit(UUID player) {
        Nms.quit(player);
        RESENT.remove(player);
    }

    @Override
    public void log(int level, String message) {
        Native.log(
                level == ERROR
                        ? SoulCore.log_level.ERROR
                        : level == WARN ? SoulCore.log_level.WARN : SoulCore.log_level.INFO,
                "[NMS] " + message);
    }

    @Override
    public boolean isServerThread() {
        return Thread.currentThread() == serverThread || !Ctx.current().equals(MemorySegment.NULL);
    }

    @Override
    public int reserveEntityIds(int count) {
        var s = Native.scratch();
        MemorySegment out = s.alloc(4);
        Ctx.check(SoulHosting.reserve_entity_ids(Native.plugin, count, out), "reserve_entity_ids");
        return out.get(JAVA_INT, 0);
    }

    @Override
    public void sendPacket(UUID player, byte[] body) {
        sendPacket(player, body, false);
    }

    @Override
    public void sendPacket(UUID player, byte[] body, boolean skipListeners) {
        var s = Native.scratch();
        SoulNetwork.send(
                Native.plugin,
                s.uuid(player),
                bytes(s, body),
                skipListeners ? SoulNetwork.packet_send.SKIP_LISTENERS : 0);
    }

    private static MemorySegment bytes(Native.Scratch s, byte[] body) {
        MemorySegment data = s.alloc(Math.max(body.length, 1));
        MemorySegment.copy(body, 0, data, JAVA_BYTE, 0, body.length);
        MemorySegment bytes = s.alloc(SoulCore.Bytes.SIZE);
        bytes.set(ADDRESS, SoulCore.Bytes.ptr, data);
        bytes.set(JAVA_LONG, SoulCore.Bytes.len, body.length);
        return bytes;
    }

    @Override
    public boolean connections() {
        return SoulNetwork.available();
    }

    @Override
    public boolean sendConnection(long connection, byte[] body) {
        return connections()
                && SoulNetwork.send_connection(Native.plugin, connection, bytes(Native.scratch(), body), 0)
                        == SoulCore.status.OK;
    }

    @Override
    public boolean receiveConnection(long connection, byte[] body) {
        return connections()
                && SoulNetwork.receive_connection(Native.plugin, connection, bytes(Native.scratch(), body), 0)
                        == SoulCore.status.OK;
    }

    @Override
    public boolean loginProfile(long connection, UUID id, String name, String properties) {
        var s = Native.scratch();
        return connections()
                && SoulNetwork.set_login_profile(Native.plugin, connection, s.uuid(id), s.str(name), s.str(properties))
                        == SoulCore.status.OK;
    }

    @Override
    public boolean holdConfiguration(long connection) {
        return connections() && SoulNetwork.hold_configuration(Native.plugin, connection) == SoulCore.status.OK;
    }

    @Override
    public void releaseConfiguration(long connection) {
        if (connections()) {
            SoulNetwork.release_configuration(Native.plugin, connection);
        }
    }

    @Override
    public boolean connectionOpen(long connection) {
        // Releasing a hold the layer does not have changes nothing; it tells a closed one.
        return !connections()
                || SoulNetwork.release_configuration(Native.plugin, connection) != SoulCore.status.NOT_FOUND;
    }

    @Override
    public boolean configuresConnections() {
        return io.papermc.paper.event.connection.configuration.PlayerConnectionInitialConfigureEvent.getHandlerList()
                        .getRegisteredListeners()
                        .length
                > 0;
    }

    @Override
    public void initialConfigure(Object connection) {
        Layer.server.pluginManager.callEvent(
                new io.papermc.paper.event.connection.configuration.PlayerConnectionInitialConfigureEvent(
                        (io.papermc.paper.connection.PlayerConfigurationConnection) connection));
    }

    @Override
    public boolean validatesConfiguration() {
        return io.papermc.paper.event.connection.PlayerConnectionValidateLoginEvent.getHandlerList()
                        .getRegisteredListeners()
                        .length
                > 0;
    }

    @Override
    public String validateConfiguration(Object connection) {
        var event = new io.papermc.paper.event.connection.PlayerConnectionValidateLoginEvent(
                (io.papermc.paper.connection.PlayerConnection) connection, null);
        Layer.server.pluginManager.callEvent(event);
        if (event.isAllowed()) {
            return null;
        }
        net.kyori.adventure.text.Component message = event.getKickMessage();
        return Texts.json(
                message == null
                        ? net.kyori.adventure.text.Component.translatable("multiplayer.disconnect.generic")
                        : message);
    }

    @Override
    public void configurationMessage(Object connection, String channel, byte[] data) {
        Layer.server
                .getMessenger()
                .dispatchIncomingMessage((io.papermc.paper.connection.PlayerConnection) connection, channel, data);
    }

    /** The states and directions of the network tap: every packet a connection has. */
    private static final int[][] TAPPED = {
        {SoulNetwork.packet_state.HANDSHAKE, SoulNetwork.packet_direction.SERVERBOUND},
        {SoulNetwork.packet_state.STATUS, SoulNetwork.packet_direction.SERVERBOUND},
        {SoulNetwork.packet_state.STATUS, SoulNetwork.packet_direction.CLIENTBOUND},
        {SoulNetwork.packet_state.LOGIN, SoulNetwork.packet_direction.SERVERBOUND},
        {SoulNetwork.packet_state.LOGIN, SoulNetwork.packet_direction.CLIENTBOUND},
        {SoulNetwork.packet_state.CONFIGURATION, SoulNetwork.packet_direction.SERVERBOUND},
        {SoulNetwork.packet_state.CONFIGURATION, SoulNetwork.packet_direction.CLIENTBOUND},
        {SoulNetwork.packet_state.PLAY, SoulNetwork.packet_direction.SERVERBOUND},
        {SoulNetwork.packet_state.PLAY, SoulNetwork.packet_direction.CLIENTBOUND},
    };
    /**
     * {@code packet_listen::CONCURRENT}: the tap runs outside the layer's lock, on
     * the network threads in parallel with the world threads, as Netty handlers do on Paper.
     * The tap is safe for that: each connection's pipeline has its own loop lock
     * ({@code InlineLoop}), it sets no {@link Ctx} and leaves {@link Native#epoch} alone.
     */
    private static final int CONCURRENT = SoulNetwork.packet_listen.CONCURRENT;

    private static final long[] tapHandles = new long[TAPPED.length];
    /** Whether the tap listens: it fires {@code PlayerConnectionInitialConfigureEvent} with the real connection. */
    static volatile boolean tapping;

    private static MemorySegment tapUpcall;

    @Override
    public synchronized boolean packetTap(boolean on) {
        if (!on) {
            for (int i = 0; i < tapHandles.length; i++) {
                if (tapHandles[i] != 0) {
                    SoulNetwork.unsubscribe(Native.plugin, tapHandles[i]);
                    tapHandles[i] = 0;
                }
            }
            tapping = false;
            return true;
        }
        if (tapUpcall == null) {
            tapUpcall = Native.upcall(NmsBridge.class, "tap", SoulNetwork.Fn.PacketFn);
        }
        var s = Native.scratch();
        MemorySegment spec = s.alloc(SoulNetwork.PacketSpec.SIZE);
        MemorySegment handle = s.alloc(8);
        for (int i = 0; i < TAPPED.length; i++) {
            spec.fill((byte) 0);
            spec.set(JAVA_INT, SoulNetwork.PacketSpec.size, (int) SoulNetwork.PacketSpec.SIZE);
            spec.set(JAVA_INT, SoulNetwork.PacketSpec.state, TAPPED[i][0]);
            spec.set(JAVA_INT, SoulNetwork.PacketSpec.direction, TAPPED[i][1]);
            spec.set(JAVA_INT, SoulNetwork.PacketSpec.id, SoulNetwork.packet_id.ANY);
            spec.set(JAVA_INT, SoulNetwork.PacketSpec.priority, SoulCore.priority.NORMAL);
            spec.set(JAVA_INT, SoulNetwork.PacketSpec.flags, SoulNetwork.packet_listen.IGNORE_CANCELLED | CONCURRENT);
            spec.set(ADDRESS, SoulNetwork.PacketSpec.run, tapUpcall);
            spec.set(ADDRESS, SoulNetwork.PacketSpec.drop, MemorySegment.NULL);
            spec.set(ADDRESS, SoulNetwork.PacketSpec.user, MemorySegment.NULL);
            int status = SoulNetwork.subscribe(Native.plugin, spec, handle);
            if (status != SoulCore.status.OK) {
                log(ERROR, "The network tap cannot listen to the server's packets (status " + status + ")");
                packetTap(false);
                return false;
            }
            tapHandles[i] = handle.get(JAVA_LONG, 0);
        }
        tapping = true;
        return true;
    }

    /**
     * The network tap's packet listener: the packet through its connection's Netty pipeline.
     * On a network thread outside the layer's lock (see {@link #CONCURRENT}): like a Netty
     * thread on Paper it is not the server thread and has no callback context.
     */
    @SuppressWarnings("unused")
    private static int tap(MemorySegment user, MemorySegment ctx, MemorySegment event) {
        MemorySegment ev = event.reinterpret(SoulNetwork.PacketEvent.SIZE);
        try {
            if (ev.get(JAVA_INT, SoulNetwork.PacketEvent.size) < SoulNetwork.PacketEvent.SIZE) {
                return SoulCore.status.OK;
            }
            long len = ev.get(JAVA_LONG, SoulNetwork.PacketEvent.body + SoulCore.Bytes.len);
            byte[] body = ev.get(ADDRESS, SoulNetwork.PacketEvent.body + SoulCore.Bytes.ptr)
                    .reinterpret(len)
                    .toArray(JAVA_BYTE);
            UUID player = Native.uuid(ev.asSlice(SoulNetwork.PacketEvent.player, SoulCore.Uuid.SIZE));
            if (player.getMostSignificantBits() == 0 && player.getLeastSignificantBits() == 0) {
                player = null;
            }
            int direction = ev.get(JAVA_INT, SoulNetwork.PacketEvent.direction);
            int state = ev.get(JAVA_INT, SoulNetwork.PacketEvent.state);
            org.openbukkit.nms.Taps.Around around =
                    direction == SoulNetwork.packet_direction.CLIENTBOUND && state == SoulNetwork.packet_state.PLAY
                            ? (after, b) -> ServerPackets.insert(ev, after, b)
                            : null;
            byte[] out = org.openbukkit.nms.Taps.packet(
                    direction,
                    state,
                    ev.get(JAVA_LONG, SoulNetwork.PacketEvent.connection),
                    player,
                    Native.string(ev.asSlice(SoulNetwork.PacketEvent.address, SoulCore.Str.SIZE)),
                    body,
                    around);
            if (out == org.openbukkit.nms.Taps.CANCEL) {
                ev.set(JAVA_INT, SoulNetwork.PacketEvent.cancelled, 1);
            } else if (out != null) {
                ServerPackets.replace(ev, out);
            }
        } catch (Throwable t) {
            // As on Paper, where an exception in the pipeline never lets the packet through.
            try {
                ev.set(JAVA_INT, SoulNetwork.PacketEvent.cancelled, 1);
            } catch (Throwable ignored) {
                // the event is unreadable: nothing to cancel
            }
            TAP_ERRORS.report(t);
        }
        return SoulCore.status.OK;
    }

    private static final TapErrors TAP_ERRORS = new TapErrors();

    /**
     * The network tap's error log: the stack trace of an error once a minute, the count of the
     * same errors in between (a failing handler fails for every packet).
     */
    static final class TapErrors {
        private static final long INTERVAL_NANOS = java.util.concurrent.TimeUnit.MINUTES.toNanos(1);
        private static final int MAX_KINDS = 64;
        private final java.util.concurrent.ConcurrentHashMap<String, long[]> seen =
                new java.util.concurrent.ConcurrentHashMap<>();

        void report(Throwable t) {
            StackTraceElement[] trace = t.getStackTrace();
            String key = t.getClass().getName() + (trace.length > 0 ? "@" + trace[0] : "");
            long now = System.nanoTime();
            if (seen.size() >= MAX_KINDS && !seen.containsKey(key)) {
                seen.clear();
            }
            // [time of the last logged trace, errors since]
            long[] state = seen.computeIfAbsent(key, k -> new long[] {now - INTERVAL_NANOS, 0});
            long suppressed;
            synchronized (state) {
                if (now - state[0] < INTERVAL_NANOS) {
                    state[1]++;
                    return;
                }
                suppressed = state[1];
                state[0] = now;
                state[1] = 0;
            }
            Native.log(
                    SoulCore.log_level.ERROR,
                    "A Netty handler of a plugin failed, the packet is dropped"
                            + (suppressed > 0 ? " (" + suppressed + " more like it since the last report)" : "") + ": "
                            + Native.trace(t));
        }
    }

    @Override
    public int difficulty(String dimension) {
        for (org.bukkit.World w : Layer.server.getWorlds()) {
            if (((VWorld) w).dimensionKey().equals(dimension)) {
                return w.getDifficulty().ordinal();
            }
        }
        return org.bukkit.Difficulty.NORMAL.ordinal();
    }

    @Override
    public int opLevel(UUID player) {
        return Layer.server.getOfflinePlayer(player).isOp() ? 4 : 0;
    }

    @Override
    public void kick(UUID player, String reasonJson) {
        var s = Native.scratch();
        SoulPlayers.kick(Native.plugin, s.uuid(player), s.text(reasonJson, SoulCore.text_format.JSON));
    }

    @Override
    public List<NmsHost.World> worlds() {
        List<NmsHost.World> out = new ArrayList<>();
        for (org.bukkit.World w : Layer.server.getWorlds()) {
            out.add(new NmsHost.World(((VWorld) w).dimensionKey(), ((VWorld) w).dimensionType()));
        }
        return out;
    }

    @Override
    public NmsHost.Player player(UUID uuid) {
        VPlayer p = Layer.server.players.get(uuid);
        if (p == null) {
            return null;
        }
        Location at;
        try {
            at = p.getLocation();
        } catch (RuntimeException e) {
            at = new Location(p.getWorld(), 0, 0, 0);
        }
        int mode;
        int ping;
        int view;
        try {
            mode = p.getGameMode().getValue();
            ping = p.getPing();
            view = p.getClientViewDistance();
        } catch (RuntimeException e) {
            mode = 0;
            ping = 0;
            view = 2;
        }
        return new NmsHost.Player(
                uuid,
                p.getName(),
                p.getEntityId(),
                ((VWorld) at.getWorld()).dimensionKey(),
                at.getX(),
                at.getY(),
                at.getZ(),
                at.getYaw(),
                at.getPitch(),
                mode,
                ping,
                null,
                null,
                view);
    }

    @Override
    public void heapReleased() {
        IdleGc.schedule(Layer.server);
    }

    @Override
    public List<UUID> onlinePlayers() {
        return List.copyOf(Layer.server.players.keySet());
    }

    private static VWorld world(String dimension) {
        for (org.bukkit.World w : Layer.server.getWorlds()) {
            if (((VWorld) w).dimensionKey().equals(dimension)) {
                return (VWorld) w;
            }
        }
        throw new IllegalArgumentException("no world " + dimension);
    }

    @Override
    public Object selection(Object resolver) {
        return new CloudSelection(resolver);
    }

    @Override
    public Object bukkitSender(Object stack) {
        if (stack instanceof PaperSource source) {
            return source.getSender();
        }
        var entity = ((net.minecraft.commands.CommandSourceStack) stack).getEntity();
        return entity != null ? bukkitEntity(entity) : Layer.server.getConsoleSender();
    }

    @Override
    public java.util.concurrent.CompletableFuture<byte[]> chunkNbt(String dimension, int x, int z) {
        VWorld w = world(dimension);
        var result = new java.util.concurrent.CompletableFuture<byte[]>();
        Runnable capture = () -> ChunkLoads.read(w, x, z, java.util.function.Function.identity(), result);
        if (Ctx.mine()) capture.run();
        else Layer.server.scheduler.onWorld(w.id, capture);
        return result;
    }

    @Override
    public void runOnServer(Runnable task) {
        Layer.server.scheduler.onWorld(VScheduler.GLOBAL, task);
    }

    @Override
    public double[] border(String dimension) {
        org.bukkit.WorldBorder b = world(dimension).getWorldBorder();
        org.bukkit.Location center = b.getCenter();
        return new double[] {center.getX(), center.getZ(), b.getSize()};
    }

    @Override
    public Path levelDirectory() {
        return Layer.server.getLevelDirectory();
    }

    /** {@code commands} 1.5 reads and writes the server's command storage. */
    private static final boolean COMMAND_STORAGE = SoulCommands.hostMinor() >= 5;

    @Override
    public byte[] commandStorage(String id) {
        if (!COMMAND_STORAGE) {
            return null;
        }
        var s = Native.scratch();
        Ctx.check(SoulCommands.storage(Native.plugin, s.str(id), Native.sink(s)), "storage");
        return Native.sunkBytes();
    }

    @Override
    public boolean setCommandStorage(String id, byte[] nbt) {
        if (!COMMAND_STORAGE) {
            return false;
        }
        var s = Native.scratch();
        MemorySegment data = s.alloc(Math.max(nbt.length, 1));
        MemorySegment.copy(nbt, 0, data, JAVA_BYTE, 0, nbt.length);
        MemorySegment bytes = s.alloc(SoulCore.Bytes.SIZE);
        bytes.set(ADDRESS, SoulCore.Bytes.ptr, data);
        bytes.set(JAVA_LONG, SoulCore.Bytes.len, nbt.length);
        Ctx.check(SoulCommands.set_storage(Native.plugin, s.str(id), bytes), "set_storage");
        return true;
    }

    @Override
    public List<String> commandStorageKeys() {
        if (!COMMAND_STORAGE) {
            return null;
        }
        Native.scratch();
        List<String> ids = Native.strings(sink -> SoulCommands.storage_keys(Native.plugin, sink));
        return ids == null ? List.of() : ids;
    }

    @Override
    public double averageTickMillis() {
        return Layer.server.getAverageTickTime();
    }

    @Override
    public String setting(String key, String fallback) {
        return Layer.server.setting(key, fallback);
    }

    @Override
    public long[] tickTimes() {
        long[] times = Layer.server.getTickTimes();
        int last = Layer.server.getCurrentTick();
        long[] newest = new long[times.length];
        for (int i = 0; i < times.length; i++) {
            newest[i] = times[Math.floorMod(last - i, times.length)];
        }
        return newest;
    }

    @Override
    public boolean mayWaitForWorld() {
        return isServerThread() || io.netty.util.internal.ThreadExecutorMap.currentExecutor() == null;
    }

    @Override
    public <T> T readWorld(String dimension, java.util.function.Supplier<T> read) {
        if (!mayWaitForWorld()) {
            throw new IllegalStateException("Cannot wait for a world on the network thread");
        }
        return Ctx.asyncTask() ? Layer.server.scheduler.onWorldAndWait(world(dimension).id, read) : read.get();
    }

    @Override
    public Object entity(String dimension, UUID uuid) {
        org.bukkit.entity.Entity entity = world(dimension).getEntity(uuid);
        return entity == null ? null : handle((VEntity) entity);
    }

    @Override
    public Object entity(String dimension, int id) {
        for (org.bukkit.entity.Entity entity : world(dimension).getEntities()) {
            if (entity.getEntityId() == id) {
                return handle((VEntity) entity);
            }
        }
        return null;
    }

    @Override
    public List<Object> entities(String dimension, double[] box) {
        VWorld w = world(dimension);
        java.util.Collection<org.bukkit.entity.Entity> all = box == null
                ? w.getEntities()
                : w.getNearbyEntities(new org.bukkit.util.BoundingBox(box[0], box[1], box[2], box[3], box[4], box[5]));
        List<Object> out = new ArrayList<>(all.size());
        for (org.bukkit.entity.Entity e : all) {
            out.add(handle((VEntity) e));
        }
        return out;
    }

    @Override
    public boolean chunkLoaded(String dimension, int chunkX, int chunkZ) {
        return readWorld(dimension, () -> world(dimension).isChunkLoaded(chunkX, chunkZ));
    }

    @Override
    public void resendBlock(String dimension, int x, int y, int z) {
        VWorld w = world(dimension);
        org.bukkit.block.data.BlockData data = w.getBlockAt(x, y, z).getBlockData();
        org.bukkit.Location at = new org.bukkit.Location(w, x, y, z);
        for (org.bukkit.entity.Player p : w.getPlayers()) {
            if (p.isChunkSent(org.bukkit.Chunk.getChunkKey(x >> 4, z >> 4))) {
                p.sendBlockChange(at, data);
            }
        }
    }

    @Override
    public ChunkBlocks chunkBlocks(String dimension, int chunkX, int chunkZ) {
        VWorld w = world(dimension);
        if (!w.isChunkLoaded(chunkX, chunkZ)) {
            return null;
        }
        VChunkSnapshot.Sections s = VChunkSnapshot.sections(w, chunkX, chunkZ, false);
        return new ChunkBlocks(s.palettes(), s.indices());
    }

    @Override
    public int[] blockEntities(String dimension, int chunkX, int chunkZ) {
        VWorld w = world(dimension);
        if (!w.isChunkLoaded(chunkX, chunkZ)) {
            return null;
        }
        org.bukkit.block.BlockState[] states = w.getChunkAt(chunkX, chunkZ).getTileEntities();
        int[] out = new int[states.length * 3];
        for (int i = 0; i < states.length; i++) {
            out[i * 3] = states[i].getX();
            out[i * 3 + 1] = states[i].getY();
            out[i * 3 + 2] = states[i].getZ();
        }
        return out;
    }

    @Override
    public void registerAttribute(UUID entity, String attribute) {
        org.bukkit.attribute.Attribute a =
                org.bukkit.Registry.ATTRIBUTE.get(org.bukkit.NamespacedKey.fromString(attribute));
        if (a != null && Layer.server.getEntity(entity) instanceof org.bukkit.entity.LivingEntity living) {
            living.registerAttribute(a);
        }
    }

    @Override
    public boolean addRecipe(Object holder) {
        var h = (net.minecraft.world.item.crafting.RecipeHolder<?>) holder;
        if (!(h.value() instanceof net.minecraft.world.item.crafting.SmithingTransformRecipe r)) {
            return false;
        }
        net.minecraft.world.item.ItemStackTemplate result;
        try {
            result = (net.minecraft.world.item.ItemStackTemplate)
                    net.minecraft.world.item.crafting.SmithingTransformRecipe.class
                            .getField("result")
                            .get(r);
        } catch (ReflectiveOperationException e) {
            return false;
        }
        org.bukkit.NamespacedKey key =
                org.bukkit.NamespacedKey.fromString(h.id().identifier().toString());
        Layer.server.removeRecipe(key);
        return Layer.server.addRecipe(new org.bukkit.inventory.SmithingTransformRecipe(
                key,
                toBukkit(result.create(), false),
                choice(r.templateIngredient()),
                choice(java.util.Optional.of(r.baseIngredient())),
                choice(r.additionIngredient())));
    }

    private static org.bukkit.inventory.RecipeChoice choice(
            java.util.Optional<net.minecraft.world.item.crafting.Ingredient> ingredient) {
        return org.bukkit.craftbukkit.inventory.CraftRecipe.toChoice(ingredient.orElse(null));
    }

    /** A world a Bukkit plugin generates: CraftBukkit's wrapper of the Vanilla generator, which plugins look for (Iris). */
    @Override
    public net.minecraft.world.level.chunk.ChunkGenerator chunkGenerator(
            String dimension,
            net.minecraft.server.level.ServerLevel level,
            net.minecraft.world.level.chunk.ChunkGenerator vanilla) {
        org.bukkit.generator.ChunkGenerator generator = world(dimension).getGenerator();
        return generator == null
                ? vanilla
                : new org.bukkit.craftbukkit.generator.CustomChunkGenerator(level, vanilla, generator);
    }

    @Override
    public long seed(String dimension) {
        return world(dimension).getSeed();
    }

    @Override
    public int[] spawn(String dimension) {
        org.bukkit.Location at = world(dimension).getSpawnLocation();
        return new int[] {at.getBlockX(), at.getBlockY(), at.getBlockZ()};
    }

    @Override
    public String blockEntity(String dimension, int x, int y, int z) {
        return NativeAccess.blockEntity(world(dimension), x, y, z);
    }

    @Override
    public boolean mergeBlockEntity(String dimension, int x, int y, int z, String snbt) {
        return NativeAccess.mergeBlockEntity(world(dimension), x, y, z, snbt);
    }

    @Override
    public int blockState(String dimension, int x, int y, int z) {
        return readWorld(dimension, () -> NativeAccess.state(world(dimension), x, y, z));
    }

    @Override
    public boolean setBlockState(String dimension, int x, int y, int z, int state) {
        VWorld w = world(dimension);
        if (!w.isChunkLoaded(x >> 4, z >> 4) && !NativeAccess.loadChunk(w.id, x >> 4, z >> 4)) {
            return false;
        }
        return NativeAccess.replaceState(w, x, y, z, state, true);
    }

    @Override
    public long[] time(String dimension) {
        VWorld w = world(dimension);
        return new long[] {w.getFullTime(), w.getFullTime()};
    }

    @Override
    public int tickCount() {
        return Layer.server.getCurrentTick();
    }

    @Override
    public int maxPlayers() {
        return Layer.server.getMaxPlayers();
    }

    @Override
    public List<String> registryEntries(String registry) {
        var s = Native.scratch();
        return Native.strings(sink -> SoulData.registry_entries(Native.plugin, s.str(registry), sink));
    }

    @Override
    public String blockStateName(int id) {
        Native.scratch();
        return Native.readString(buf -> SoulBlocks.state_text(Native.plugin, id, buf));
    }

    @Override
    public Object bukkitEntity(Object entity) {
        net.minecraft.world.entity.Entity e = (net.minecraft.world.entity.Entity) entity;
        UUID uuid = e.getUUID();
        VPlayer p = Layer.server.players.get(uuid);
        if (p != null) {
            return p;
        }
        // An entity a plugin created in a shadow level only (not in Soulshale's world) has none.
        return world(e.level().dimension().identifier().toString()).getEntity(uuid);
    }

    @Override
    public NmsHost.Entity spawnEntity(String dimension, String type, double x, double y, double z, String snbt) {
        org.bukkit.entity.Entity e = NativeAccess.spawn(world(dimension), type, x, y, z, snbt);
        if (e == null) {
            return null;
        }
        try {
            Location at = e.getLocation();
            int networkId = (int) Npcs.get(e, SoulEntities.prop.NETWORK_ID);
            if (networkId <= 0) {
                throw new IllegalStateException("Missing network id for " + e.getUniqueId());
            }
            return new NmsHost.Entity(
                    e.getUniqueId(),
                    type,
                    networkId,
                    dimension,
                    at.getX(),
                    at.getY(),
                    at.getZ(),
                    at.getYaw(),
                    at.getPitch());
        } catch (RuntimeException failure) {
            try {
                removeEntity(e.getUniqueId());
            } catch (RuntimeException rollback) {
                failure.addSuppressed(rollback);
            }
            throw failure;
        }
    }

    @Override
    public boolean mount(UUID rider, UUID vehicle) {
        var s = Native.scratch();
        return SoulEntities.mount(Ctx.current(), s.uuid(rider), s.uuid(vehicle)) == SoulCore.status.OK;
    }

    @Override
    public void removeEntity(UUID entity) {
        var s = Native.scratch();
        Ctx.check(SoulEntities.remove(Ctx.current(), s.uuid(entity)), "NMS entity removal " + entity);
        removed(entity);
    }

    @Override
    public void adopted(Object entity) {
        EntityHandles.adopted((net.minecraft.world.entity.Entity) entity);
    }

    @Override
    public void teleport(UUID player, String dimension, double x, double y, double z, float yaw, float pitch) {
        VPlayer p = Layer.server.players.get(player);
        if (p != null) {
            p.teleport(
                    new Location(world(dimension), x, y, z, yaw, pitch),
                    org.bukkit.event.player.PlayerTeleportEvent.TeleportCause.UNKNOWN);
        }
    }

    @Override
    public void internalTeleport(UUID player, String dimension, double x, double y, double z, float yaw, float pitch) {
        VPlayer p = Layer.server.players.get(player);
        if (p != null) {
            syncProfile(p);
            p.teleportSilently(new Location(world(dimension), x, y, z, yaw, pitch));
        }
    }

    /** The tick each player's state was last sent again ({@link #resendState}): once per tick is enough. */
    private static final java.util.Map<UUID, Integer> RESENT = new java.util.concurrent.ConcurrentHashMap<>();

    @Override
    public void resendState(UUID player) {
        VPlayer p = Layer.server.players.get(player);
        if (p == null) {
            RESENT.remove(player);
            return;
        }
        int tick = Layer.server.getCurrentTick();
        Integer last = RESENT.put(player, tick);
        if (last == null || last != tick) {
            syncProfile(p);
            p.refresh(false);
        }
    }

    @Override
    public String profileProperties(UUID player) {
        return VScoreboard.read((s, buf) -> SoulPlayers.profile_properties(Native.plugin, s.uuid(player), buf));
    }

    /**
     * The profile of the player's mirror, when a plugin changed it (skin plugins replace its
     * properties by reflection): the server takes it, everyone sees the player anew.
     */
    static void syncProfile(VPlayer player) {
        com.mojang.authlib.GameProfile changed = Nms.changedProfile(player.getUniqueId());
        if (changed == null) {
            return;
        }
        com.destroystokyo.paper.profile.PlayerProfile profile = VProfile.create(player.getUniqueId(), changed.name());
        for (com.mojang.authlib.properties.Property p : changed.properties().values()) {
            profile.setProperty(
                    new com.destroystokyo.paper.profile.ProfileProperty(p.name(), p.value(), p.signature()));
        }
        try {
            player.applyProfile(profile, false);
        } catch (IllegalStateException e) {
            Layer.server.scheduler.onWorld(player.worldId(), () -> {
                if (player.isOnline()) {
                    player.applyProfile(profile, false);
                }
            });
        }
    }

    @Override
    public List<UUID> viewers(String dimension, UUID entity) {
        return readWorld(dimension, () -> Npcs.viewers(entity));
    }

    @Override
    public int seaLevel(String dimension) {
        return world(dimension).getSeaLevel();
    }

    @Override
    public String createWorld(
            String key,
            org.bukkit.World.Environment environment,
            long seed,
            boolean structures,
            String type,
            org.bukkit.generator.ChunkGenerator generator,
            org.bukkit.generator.BiomeProvider biomeProvider,
            Object worldData) {
        for (org.bukkit.World w : Layer.server.getWorlds()) {
            if (((VWorld) w).dimensionKey().equals(key)) {
                throw new IllegalStateException("Open Bukkit Layer: the world " + key
                        + " is loaded already; a second level of it is not created");
            }
        }
        org.bukkit.WorldCreator creator = new org.bukkit.WorldCreator(org.bukkit.NamespacedKey.fromString(key))
                .environment(environment)
                .seed(seed)
                .generateStructures(structures)
                .type(org.bukkit.WorldType.valueOf(type))
                .generator(generator)
                .biomeProvider(biomeProvider);
        if (worldData instanceof io.papermc.paper.world.PaperWorldLoader.LoadedWorldData data
                && data.levelOverrides() != null) {
            creator.hardcore(data.levelOverrides().isHardcore());
        }
        return ((VWorld) Layer.server.createWorld(creator)).dimensionKey();
    }

    @Override
    public Object newPersistentData() {
        return new VPersistentData();
    }

    @Override
    public Object bukkitWorld(String dimension) {
        return world(dimension);
    }

    @Override
    public Object spigotConfig(String dimension) {
        return SpigotWorldConfigs.create(dimension);
    }

    @Override
    public Object bukkitServer() {
        return Layer.server;
    }

    @Override
    public java.io.File playerDataDir() {
        // NMS mode starts before the worlds load: the main world's folder is then level-name.
        return Layer.server.getLevelDirectory().resolve("players/data").toFile();
    }

    @Override
    public byte[] playerData(UUID player) {
        var s = Native.scratch();
        int status = SoulPlayers.saved_data(Native.plugin, s.uuid(player), Native.sink(s));
        if (status == SoulCore.status.NOT_FOUND) {
            return null;
        }
        Ctx.check(status, "saved_data");
        return Native.sunkBytes();
    }

    @Override
    public boolean savePlayerData(UUID player, byte[] nbt) {
        var s = Native.scratch();
        MemorySegment data = s.alloc(Math.max(nbt.length, 1));
        MemorySegment.copy(nbt, 0, data, JAVA_BYTE, 0, nbt.length);
        MemorySegment bytes = s.alloc(SoulCore.Bytes.SIZE);
        bytes.set(ADDRESS, SoulCore.Bytes.ptr, data);
        bytes.set(JAVA_LONG, SoulCore.Bytes.len, nbt.length);
        int status = SoulPlayers.save_data(Native.plugin, s.uuid(player), bytes);
        if (status == SoulCore.status.WRONG_PHASE) {
            return false;
        }
        Ctx.check(status, "save_data");
        return true;
    }

    // ----- Inventories and menus of plugins (#369)

    @Override
    public String item(UUID player, String slot) {
        VPlayer p = Layer.server.players.get(player);
        if (p == null || Ctx.current().equals(MemorySegment.NULL)) {
            return null;
        }
        var s = Native.scratch();
        MemorySegment out = s.alloc(8);
        if (SoulInventories.slot(Ctx.current(), s.uuid(player), s.str(slot), out) != SoulCore.status.OK) {
            return null;
        }
        return Api.take(out.get(JAVA_LONG, 0));
    }

    @Override
    public boolean setItem(UUID player, String slot, String snbt) {
        VPlayer p = Layer.server.players.get(player);
        if (p == null || Ctx.current().equals(MemorySegment.NULL)) {
            return false;
        }
        var s = Native.scratch();
        long stack = Api.stack(snbt);
        try {
            return SoulInventories.set_slot(Ctx.current(), s.uuid(player), s.str(slot), stack) == SoulCore.status.OK;
        } finally {
            Api.release(stack);
        }
    }

    private static VScheduler.Task tickTask;

    @Override
    public synchronized void ticking(boolean on) {
        if (on && tickTask == null) {
            tickTask = Layer.server.scheduler.sync(null, Nms::tick, 0, 1, VScheduler.GLOBAL);
        } else if (!on && tickTask != null) {
            tickTask.cancel();
            tickTask = null;
        }
    }

    /** The serverbound packets of menus ({@link Nms#menuPacket}). */
    private static final String[] MENU_PACKETS = {
        "container_click",
        "container_close",
        "container_button_click",
        "container_slot_state_changed",
        "place_recipe",
        "rename_item",
        "select_trade",
        "set_beacon",
        "bundle_item_selected"
    };

    @Override
    public synchronized boolean listenMenus() {
        MemorySegment upcall = Native.upcall(NmsBridge.class, "menuPacket", SoulNetwork.Fn.PacketFn);
        var s = Native.scratch();
        MemorySegment spec = s.alloc(SoulNetwork.PacketSpec.SIZE);
        MemorySegment id = s.alloc(4);
        MemorySegment handle = s.alloc(8);
        for (String name : MENU_PACKETS) {
            if (SoulNetwork.packet_id(
                            Native.plugin,
                            SoulNetwork.packet_state.PLAY,
                            SoulNetwork.packet_direction.SERVERBOUND,
                            s.str(name),
                            id)
                    != SoulCore.status.OK) {
                log(WARN, "The server has no packet " + name + " for plugin menus");
                continue;
            }
            spec.fill((byte) 0);
            spec.set(JAVA_INT, SoulNetwork.PacketSpec.size, (int) SoulNetwork.PacketSpec.SIZE);
            spec.set(JAVA_INT, SoulNetwork.PacketSpec.state, SoulNetwork.packet_state.PLAY);
            spec.set(JAVA_INT, SoulNetwork.PacketSpec.direction, SoulNetwork.packet_direction.SERVERBOUND);
            spec.set(JAVA_INT, SoulNetwork.PacketSpec.id, id.get(JAVA_INT, 0));
            spec.set(JAVA_INT, SoulNetwork.PacketSpec.priority, SoulCore.priority.HIGH);
            spec.set(JAVA_INT, SoulNetwork.PacketSpec.flags, SoulNetwork.packet_listen.IGNORE_CANCELLED);
            spec.set(ADDRESS, SoulNetwork.PacketSpec.run, upcall);
            spec.set(ADDRESS, SoulNetwork.PacketSpec.drop, MemorySegment.NULL);
            spec.set(ADDRESS, SoulNetwork.PacketSpec.user, MemorySegment.NULL);
            if (SoulNetwork.subscribe(Native.plugin, spec, handle) != SoulCore.status.OK) {
                return false;
            }
        }
        return true;
    }

    /** The listener of menu packets: a packet of a menu a plugin runs is the shadow server's, not the server's. */
    @SuppressWarnings("unused")
    private static int menuPacket(MemorySegment user, MemorySegment ctx, MemorySegment event) {
        try {
            MemorySegment ev = event.reinterpret(SoulNetwork.PacketEvent.SIZE);
            if (ev.get(JAVA_INT, SoulNetwork.PacketEvent.size) < SoulNetwork.PacketEvent.SIZE) {
                return SoulCore.status.OK;
            }
            UUID player = Native.uuid(ev.asSlice(SoulNetwork.PacketEvent.player, SoulCore.Uuid.SIZE));
            if (player.getMostSignificantBits() == 0 && player.getLeastSignificantBits() == 0) {
                return SoulCore.status.OK;
            }
            long len = ev.get(JAVA_LONG, SoulNetwork.PacketEvent.body + SoulCore.Bytes.len);
            byte[] body = ev.get(ADDRESS, SoulNetwork.PacketEvent.body + SoulCore.Bytes.ptr)
                    .reinterpret(len)
                    .toArray(JAVA_BYTE);
            if (Nms.menuPacket(player, body)) {
                ev.set(JAVA_INT, SoulNetwork.PacketEvent.cancelled, 1);
            }
        } catch (Throwable t) {
            RepeatedErrors.log(SoulCore.log_level.ERROR, "A packet of a plugin menu failed", t);
        }
        return SoulCore.status.OK;
    }

    @Override
    public void menuOpened(UUID player) {
        VPlayer p = Layer.server.players.get(player);
        if (p == null || Ctx.current().equals(MemorySegment.NULL)) {
            return;
        }
        // The server's own menu closes (its close event cannot reach the plugins inside this call).
        SoulInventories.close_menu(Ctx.current(), Native.scratch().uuid(player));
        p.menuClosed();
    }

    @Override
    public boolean menuClick(Object player, Object menu, int slot, int button, int input) {
        org.bukkit.inventory.InventoryView view = view(menu);
        if (view == null) {
            return true;
        }
        var m = (net.minecraft.world.inventory.AbstractContainerMenu) menu;
        org.bukkit.event.inventory.ClickType type = WorldEvents.clickType(input, button, slot);
        org.bukkit.inventory.ItemStack cursor = toBukkit(m.getCarried(), false);
        org.bukkit.inventory.ItemStack current =
                slot >= 0 && slot < m.slots.size() ? toBukkit(m.getSlot(slot).getItem(), false) : null;
        var action = WorldEvents.action(type, current, cursor, slot);
        var slotType = view.getSlotType(slot);
        var event = type == org.bukkit.event.inventory.ClickType.NUMBER_KEY
                ? new org.bukkit.event.inventory.InventoryClickEvent(view, slotType, slot, type, action, button)
                : new org.bukkit.event.inventory.InventoryClickEvent(view, slotType, slot, type, action);
        Layer.server.pluginManager.callEvent(event);
        return event.getResult() != org.bukkit.event.Event.Result.DENY;
    }

    @Override
    public void menuClose(Object player, Object menu) {
        org.bukkit.inventory.InventoryView view = view(menu);
        if (view != null) {
            Layer.server.pluginManager.callEvent(new org.bukkit.event.inventory.InventoryCloseEvent(view));
        }
    }

    /** Bukkit views of menus without their own, by menu (as CraftBukkit keeps one per menu). */
    private static final java.util.Map<Object, org.bukkit.inventory.InventoryView> VIEWS =
            java.util.Collections.synchronizedMap(new java.util.WeakHashMap<>());

    private static final java.lang.invoke.MethodHandle NEW_VIEW = Impl.constructor(
            org.bukkit.craftbukkit.inventory.CraftInventoryView.class,
            VPlayer.class,
            VInventory.class,
            net.kyori.adventure.text.Component.class,
            Object.class);

    private static final java.lang.invoke.MethodHandle NEW_ANVIL_VIEW = Impl.constructor(
            org.bukkit.craftbukkit.inventory.view.CraftAnvilView.class,
            VPlayer.class,
            VInventory.class,
            net.kyori.adventure.text.Component.class,
            Object.class);
    private static final java.lang.invoke.MethodHandle NEW_ANVIL_INVENTORY = Impl.constructor(
            org.bukkit.craftbukkit.inventory.CraftInventoryAnvil.class, net.minecraft.world.inventory.AnvilMenu.class);

    @Override
    public Object bukkitView(Object menu) {
        if (menu instanceof net.minecraft.world.inventory.InventoryMenu inventory) {
            VPlayer owner = Layer.server.players.get(((net.minecraft.world.entity.player.Player)
                            NmsPaperMembers.get(NmsPaperMembers.MENU_OWNER, inventory))
                    .getUUID());
            return owner == null ? null : owner.ownView();
        }
        org.bukkit.inventory.InventoryView known = VIEWS.get(menu);
        if (known != null) {
            return known;
        }
        VPlayer viewer = null;
        for (VPlayer p : Layer.server.players.values()) {
            if (Nms.pluginMenu(p.getUniqueId()) == menu) {
                viewer = p;
                break;
            }
        }
        if (viewer == null) {
            return null;
        }
        var m = (net.minecraft.world.inventory.AbstractContainerMenu) menu;
        try {
            // Paper's anvil menus have an anvil view (AnvilGUI casts to it).
            var view = m instanceof net.minecraft.world.inventory.AnvilMenu anvil
                    ? (org.bukkit.inventory.InventoryView) NEW_ANVIL_VIEW.invoke(
                            viewer,
                            (VInventory) NEW_ANVIL_INVENTORY.invoke(anvil),
                            net.kyori.adventure.text.Component.empty(),
                            menu)
                    : (org.bukkit.inventory.InventoryView) NEW_VIEW.invoke(
                            viewer,
                            (VInventory) new org.bukkit.craftbukkit.inventory.CraftInventory(
                                    m.slots.isEmpty()
                                            ? new net.minecraft.world.SimpleContainer(0)
                                            : m.getSlot(0).container),
                            net.kyori.adventure.text.Component.empty(),
                            menu);
            VIEWS.put(menu, view);
            return view;
        } catch (Throwable t) {
            throw Native.rethrow(t);
        }
    }

    /** A menu's Bukkit view: its own ({@code getBukkitView()}, which a plugin's menu may override). */
    private static org.bukkit.inventory.InventoryView view(Object menu) {
        return (org.bukkit.inventory.InventoryView) NmsPaperMembers.call(NmsPaperMembers.BUKKIT_VIEW, menu);
    }

    @Override
    public void transferViewers(Object from, Object to, Object player) {
        org.bukkit.inventory.InventoryView source = view(from);
        org.bukkit.inventory.InventoryView target = view(to);
        if (source != null) {
            for (org.bukkit.inventory.Inventory inv : List.of(source.getTopInventory(), source.getBottomInventory())) {
                if (inv instanceof org.bukkit.craftbukkit.inventory.CraftInventory c) {
                    NmsPaperMembers.call(NmsPaperMembers.ON_CLOSE, c.getInventory(), player);
                }
            }
        }
        if (target != null) {
            for (org.bukkit.inventory.Inventory inv : List.of(target.getTopInventory(), target.getBottomInventory())) {
                if (inv instanceof org.bukkit.craftbukkit.inventory.CraftInventory c) {
                    NmsPaperMembers.call(NmsPaperMembers.ON_OPEN, c.getInventory(), player);
                }
            }
        }
    }

    static org.bukkit.inventory.InventoryView pluginMenuView(UUID player) {
        Object menu = Nms.pluginMenu(player);
        return menu == null ? null : view(menu);
    }

    static boolean closePluginMenu(UUID player) {
        return Nms.closePluginMenu(player);
    }

    static void dropPluginMenu(UUID player) {
        Nms.dropPluginMenu(player);
    }

    static void retitle(org.bukkit.entity.HumanEntity player, String title) {
        net.minecraft.server.level.ServerPlayer p = Nms.player(player.getUniqueId());
        if (p == null || p.containerMenu == p.inventoryMenu) {
            return;
        }
        var menu = p.containerMenu;
        p.connection.send(new net.minecraft.network.protocol.game.ClientboundOpenScreenPacket(
                menu.containerId, menu.getType(), org.bukkit.craftbukkit.util.CraftChatMessage.fromString(title)[0]));
        menu.sendAllDataToRemote();
    }

    // Mojang's containers for CraftInventory (VMojangInventory).

    static VItemStack containerItem(Object container, int slot) {
        ItemStack stack = ((net.minecraft.world.Container) container).getItem(slot);
        return stack.isEmpty() ? null : (VItemStack) toBukkit(stack, true);
    }

    static void containerSet(Object container, int slot, VItemStack stack) {
        ((net.minecraft.world.Container) container)
                .setItem(slot, stack == null || stack.isEmpty() ? ItemStack.EMPTY : (ItemStack) toMojang(stack));
    }

    static int containerSize(Object container) {
        return ((net.minecraft.world.Container) container).getContainerSize();
    }

    static int containerMaxStack(Object container) {
        return ((net.minecraft.world.Container) container).getMaxStackSize();
    }

    static void containerSetMaxStack(Object container, int size) {
        NmsPaperMembers.call(NmsPaperMembers.SET_MAX_STACK, container, size);
    }

    @SuppressWarnings("unchecked")
    static List<org.bukkit.entity.HumanEntity> containerViewers(Object container) {
        return (List<org.bukkit.entity.HumanEntity>) NmsPaperMembers.call(NmsPaperMembers.VIEWERS, container);
    }

    static org.bukkit.inventory.InventoryHolder containerOwner(Object container) {
        return (org.bukkit.inventory.InventoryHolder) NmsPaperMembers.call(NmsPaperMembers.OWNER, container);
    }

    static Location containerLocation(Object container) {
        return (Location) NmsPaperMembers.call(NmsPaperMembers.LOCATION, container);
    }
}

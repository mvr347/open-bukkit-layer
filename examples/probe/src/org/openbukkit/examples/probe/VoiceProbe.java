// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit.examples.probe;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketTimeoutException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.atomic.AtomicInteger;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.permissions.Permission;

/**
 * Simple Voice Chat's UDP voice clients for players that asked for its secret (plugin message
 * {@code voicechat:request_secret}): each authenticates, checks its connection and talks (a
 * microphone packet each 20 ms, as the mod does) for some seconds, while it counts the sound
 * packets it hears from the others. The packets are built with the voice chat's own classes.
 * Also samples the voice chat's packet queue: past 32 packets it drops them ("Your Server might
 * be overloaded").
 */
final class VoiceProbe {
    private static final int TALK_MILLIS = 20;
    private static final int OVERLOADED = 32;

    private final Object server;
    private final BlockingQueue<?> queue;
    private final ClassLoader loader;
    private final int port;
    private final AtomicInteger backlog = new AtomicInteger();
    private final Map<String, Client> clients = new TreeMap<>();

    VoiceProbe(int seconds, String[] names) throws ReflectiveOperationException {
        loader = Bukkit.getPluginManager().getPlugin("voicechat").getClass().getClassLoader();
        Object events = loader.loadClass("de.maxhenkel.voicechat.Voicechat")
                .getField("SERVER")
                .get(null);
        server = events.getClass().getMethod("getServer").invoke(events);
        port = (int) server.getClass().getMethod("getPort").invoke(server);
        BlockingQueue<?> found = null;
        for (Field f : server.getClass().getDeclaredFields()) {
            if (BlockingQueue.class.isAssignableFrom(f.getType())) {
                f.setAccessible(true);
                found = (BlockingQueue<?>) f.get(server);
            }
        }
        queue = found;
        for (String name : names) {
            Player p = Bukkit.getPlayerExact(name);
            Client c = new Client(name, p.getUniqueId(), seconds * 1000L / TALK_MILLIS);
            clients.put(name, c);
        }
        for (Client c : clients.values()) {
            Thread t = new Thread(c::run, "probe voice " + c.name);
            t.setDaemon(true);
            t.start();
        }
    }

    /** Per player (once all are done): connected, talked to the end, heard most of the others' packets; whether the queue stayed below the drop limit. */
    Object result() {
        if (clients.values().stream().anyMatch(c -> !c.done)) {
            return "running";
        }
        Map<String, Object> out = new LinkedHashMap<>();
        for (Client c : clients.values()) {
            long others = clients.values().stream()
                    .filter(o -> o != c)
                    .mapToLong(o -> o.total)
                    .sum();
            out.put(
                    c.name,
                    c.error != null ? c.error : List.of(c.connected, c.sent == c.total, c.heard * 10 >= others * 8));
        }
        out.put("queue_below_limit", backlog.get() <= OVERLOADED);
        return out;
    }

    /** Per player (once all are done): whether it heard any sound packet (a plugin's audio channel too). */
    Object heard() {
        if (clients.values().stream().anyMatch(c -> !c.done)) {
            return "running";
        }
        Map<String, Object> out = new LinkedHashMap<>();
        for (Client c : clients.values()) {
            out.put(c.name, c.error != null ? c.error : c.connected && c.heard > 0);
        }
        return out;
    }

    private final class Client {
        final String name;
        final UUID uuid;
        final long total;
        volatile boolean connected;
        volatile long sent;
        volatile long heard;
        volatile String error;
        volatile boolean done;

        Client(String name, UUID uuid, long total) {
            this.name = name;
            this.uuid = uuid;
            this.total = total;
        }

        void run() {
            try (DatagramSocket socket = new DatagramSocket(0, InetAddress.getLoopbackAddress())) {
                socket.setSoTimeout(1);
                Object secret =
                        server.getClass().getMethod("getSecret", UUID.class).invoke(server, uuid);
                if (secret == null) {
                    error = "no secret";
                    return;
                }
                InetSocketAddress to = new InetSocketAddress(InetAddress.getLoopbackAddress(), port);
                Object auth =
                        packet("AuthenticatePacket", new Class<?>[] {UUID.class, secret.getClass()}, uuid, secret);
                if (!handshake(socket, to, secret, auth, 6)) {
                    error = "not authenticated";
                    return;
                }
                if (!handshake(socket, to, secret, packet("ConnectionCheckPacket", new Class<?>[0]), 10)) {
                    error = "connection not checked";
                    return;
                }
                connected = true;
                byte[] voice = new byte[60];
                long next = System.currentTimeMillis();
                while (sent < total) {
                    long now = System.currentTimeMillis();
                    if (now >= next) {
                        Object mic = packet(
                                "MicPacket",
                                new Class<?>[] {byte[].class, boolean.class, long.class},
                                voice,
                                false,
                                sent);
                        send(socket, to, secret, mic);
                        sent++;
                        next += TALK_MILLIS;
                    }
                    sample();
                    receive(socket, to, secret);
                }
                long end = System.currentTimeMillis() + 1000;
                while (System.currentTimeMillis() < end) {
                    sample();
                    receive(socket, to, secret);
                }
            } catch (Exception e) {
                error = String.valueOf(e);
            } finally {
                done = true;
            }
        }

        /** Sends the packet until the voice chat answers with the packet type expected. */
        private boolean handshake(DatagramSocket socket, InetSocketAddress to, Object secret, Object packet, int ack)
                throws Exception {
            long end = System.currentTimeMillis() + 10_000;
            while (System.currentTimeMillis() < end) {
                send(socket, to, secret, packet);
                long retry = System.currentTimeMillis() + 200;
                while (System.currentTimeMillis() < retry) {
                    if (receive(socket, to, secret) == ack) {
                        return true;
                    }
                }
            }
            return false;
        }

        /** One packet of the voice chat (or none within a millisecond): its type. */
        private int receive(DatagramSocket socket, InetSocketAddress to, Object secret) throws Exception {
            DatagramPacket in = new DatagramPacket(new byte[4096], 4096);
            try {
                socket.receive(in);
            } catch (SocketTimeoutException e) {
                return -1;
            }
            ByteBuffer b = ByteBuffer.wrap(in.getData(), 0, in.getLength());
            if (b.get() != -1) {
                return -1;
            }
            byte[] data = new byte[readVarInt(b)];
            b.get(data);
            byte[] plain = (byte[])
                    secret.getClass().getMethod("decrypt", byte[].class).invoke(secret, data);
            int type = plain[0];
            if (type == 2 || type == 3 || type == 4) {
                heard++;
            } else if (type == 8) {
                send(socket, to, secret, packet("KeepAlivePacket", new Class<?>[0]));
            }
            return type;
        }

        private void send(DatagramSocket socket, InetSocketAddress to, Object secret, Object packet) throws Exception {
            Class<?> type = loader.loadClass("de.maxhenkel.voicechat.voice.common.Packet");
            Class<?> message = loader.loadClass("de.maxhenkel.voicechat.voice.common.NetworkMessage");
            Object m = message.getConstructor(type).newInstance(packet);
            byte[] data = (byte[]) message.getMethod("write", secret.getClass()).invoke(m, secret);
            ByteBuffer out = ByteBuffer.allocate(data.length + 22);
            out.put((byte) -1).putLong(uuid.getMostSignificantBits()).putLong(uuid.getLeastSignificantBits());
            int n = data.length;
            while ((n & ~0x7F) != 0) {
                out.put((byte) ((n & 0x7F) | 0x80));
                n >>>= 7;
            }
            out.put((byte) n).put(data);
            socket.send(new DatagramPacket(out.array(), out.position(), to));
        }
    }

    private void sample() {
        if (queue != null) {
            backlog.accumulateAndGet(queue.size(), Math::max);
        }
    }

    private Object packet(String name, Class<?>[] types, Object... args) throws ReflectiveOperationException {
        Constructor<?> c =
                loader.loadClass("de.maxhenkel.voicechat.voice.common." + name).getConstructor(types);
        return c.newInstance(args);
    }

    private static int readVarInt(ByteBuffer b) {
        int value = 0;
        for (int shift = 0; ; shift += 7) {
            byte part = b.get();
            value |= (part & 0x7F) << shift;
            if ((part & 0x80) == 0) {
                return value;
            }
        }
    }

    /** What {@link #stalled} found; null until its reads are done. */
    static volatile Object stalledResult;

    /**
     * The reads the voice chat makes on its packet thread for every microphone packet (sender
     * lookup, permissions, game mode, world, feet and eyes of every online player), made on a
     * thread of its own while a listener holds the world's tick for {@code millis} (it spins in
     * the next PlayerToggleSneakEvent, as a slow listener or a full tick does): whether they all
     * answered before it ended (Paper's player object answers them at once), and the failures.
     */
    static Object stalled(org.bukkit.plugin.Plugin plugin, int millis) {
        stalledResult = null;
        java.util.concurrent.CountDownLatch holding = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.atomic.AtomicLong until = new java.util.concurrent.atomic.AtomicLong();
        Bukkit.getPluginManager()
                .registerEvents(
                        new org.bukkit.event.Listener() {
                            @org.bukkit.event.EventHandler
                            public void onSneak(org.bukkit.event.player.PlayerToggleSneakEvent event) {
                                org.bukkit.event.HandlerList.unregisterAll(this);
                                until.set(System.nanoTime() + millis * 1_000_000L);
                                holding.countDown();
                                while (System.nanoTime() < until.get()) {
                                    Thread.onSpinWait();
                                }
                            }
                        },
                        plugin);
        Permission speak = new Permission("voicechat.speak");
        Permission listen = new Permission("voicechat.listen");
        Thread reader = new Thread(
                () -> {
                    List<String> failures = new ArrayList<>();
                    boolean inTime = false;
                    try {
                        holding.await();
                        for (Player p : Bukkit.getOnlinePlayers()) {
                            Bukkit.getPlayer(p.getUniqueId());
                            p.hasPermission(speak);
                            p.getGameMode();
                            p.getEyeLocation();
                            World w = p.getWorld();
                            Location at = p.getLocation();
                            for (Player q : Bukkit.getOnlinePlayers()) {
                                if (q.getWorld().equals(w)) q.getLocation().distanceSquared(at);
                                q.hasPermission(listen);
                            }
                        }
                        inTime = System.nanoTime() < until.get();
                    } catch (RuntimeException e) {
                        failures.add(String.valueOf(e));
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                    stalledResult = List.of(inTime, failures);
                },
                "probe voice reads");
        reader.setDaemon(true);
        reader.start();
        return "started";
    }
}

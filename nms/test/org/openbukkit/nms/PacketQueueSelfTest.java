// SPDX-License-Identifier: Apache-2.0
package org.openbukkit.nms;

import static org.openbukkit.nms.SelfTest.check;

import java.io.File;
import java.lang.invoke.MethodHandles;
import java.util.ArrayList;
import java.util.List;
import java.util.Queue;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import net.minecraft.network.PacketProcessor;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.PacketType;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;

/** Packets other threads hand the server's packet processor (GrimAC), and the access by reflection to it. */
final class PacketQueueSelfTest {
    private PacketQueueSelfTest() {}

    static void run(FakeHost host, UUID online) throws Exception {
        access();
        Queue<Runnable> tasks = new ConcurrentLinkedQueue<>();
        host.between = tasks;
        try {
            queue(host, tasks, Nms.player(online));
            manyThreads(tasks, Nms.player(online));
        } finally {
            host.between = null;
        }
    }

    /** Classes plugins get by {@code getClass()} where Paper has Mojang's or Netty's public one. */
    private static void access() throws Exception {
        var server = Nms.server();
        // A public lookup may call what a plugin's reflection may (this test is in the classes' own package).
        var get = server.getClass().getMethod("packetProcessor");
        MethodHandles.publicLookup().unreflect(get);
        Object processor = get.invoke(server);
        var same = processor.getClass().getMethod("isSameThread");
        MethodHandles.publicLookup().unreflect(same);
        check((boolean) same.invoke(processor), "the packet processor by reflection");
        List<String> hidden = new ArrayList<>();
        File classes = new File(
                Nms.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        for (String file : new File(classes, "org/openbukkit/nms").list()) {
            if (!file.endsWith(".class")) {
                continue;
            }
            Class<?> c = Class.forName(
                    "org.openbukkit.nms." + file.substring(0, file.length() - 6), false, Nms.class.getClassLoader());
            if (c.isAnonymousClass() || !standsFor(c)) {
                continue;
            }
            for (Class<?> at = c; at != null; at = at.getEnclosingClass()) {
                if (!java.lang.reflect.Modifier.isPublic(at.getModifiers())) {
                    hidden.add(at.getName());
                }
            }
        }
        check(hidden.isEmpty(), "classes in place of Mojang's are public as those: " + hidden);
    }

    private static boolean standsFor(Class<?> c) {
        if (io.netty.channel.Channel.class.isAssignableFrom(c)
                || io.netty.channel.EventLoop.class.isAssignableFrom(c)) {
            return true;
        }
        List<Class<?>> parents = new ArrayList<>(List.of(c.getInterfaces()));
        if (c.getSuperclass() != null && c.getSuperclass() != Object.class) {
            parents = List.of(c.getSuperclass());
        }
        return parents.stream()
                .anyMatch(p ->
                        p.getName().startsWith("net.minecraft.") || p.getName().startsWith("com.mojang."));
    }

    private static void queue(FakeHost host, Queue<Runnable> tasks, ServerPlayer stays) throws Exception {
        ServerPlayer leaves = Nms.player(UUID.randomUUID());
        List<String> ran = new ArrayList<>();
        onAnotherThread(() -> {
            schedule(stays, () -> ran.add("first"));
            schedule(leaves, () -> ran.add("of the player that leaves"));
            schedule(stays, () -> {
                throw new AssertionError("no exception: the listener does not take it");
            });
            schedule(stays, () -> ran.add("last"));
        });
        check(ran.isEmpty() && tasks.size() == 1, "other threads' packets wait for one run between ticks");
        Nms.quit(leaves.getUUID(), null);
        try {
            tasks.remove().run();
            check(false, "an error of a handler reaches the server");
        } catch (AssertionError expected) {
            check(expected.getMessage().startsWith("no exception"), "the handler's own error: " + expected);
        }
        tasks.remove().run();
        check(ran.equals(List.of("first", "last")), "in order, none of a player that left: " + ran);
        check(tasks.isEmpty(), "an empty queue asks for nothing");
        onAnotherThread(() -> schedule(stays, () -> {
            throw new IllegalStateException("meant to fail");
        }));
        tasks.remove().run();
        check(host.kicked.remove(stays.getUUID()), "a player whose packet fails is disconnected, as on Paper");
        schedule(stays, () -> ran.add("now"));
        check(ran.size() == 3 && tasks.isEmpty(), "the server thread's packet runs at once");
    }

    /** Threads queue while the server thread runs the queue: every packet once, each thread's in order. */
    private static void manyThreads(Queue<Runnable> tasks, ServerPlayer player) throws Exception {
        int each = 5000;
        int[] next = new int[4];
        int[] wrong = new int[1];
        List<Thread> threads = new ArrayList<>();
        for (int t = 0; t < next.length; t++) {
            int thread = t;
            threads.add(Thread.ofPlatform().start(() -> {
                for (int i = 0; i < each; i++) {
                    int n = i;
                    schedule(player, () -> {
                        if (next[thread]++ != n || !Nms.host().isServerThread()) {
                            wrong[0]++;
                        }
                    });
                }
            }));
        }
        while (threads.stream().anyMatch(Thread::isAlive) || !tasks.isEmpty()) {
            Runnable task = tasks.poll();
            if (task != null) {
                task.run();
            }
        }
        check(
                wrong[0] == 0 && java.util.Arrays.stream(next).allMatch(n -> n == each),
                "every packet of many threads runs once and in order: " + java.util.Arrays.toString(next));
    }

    private static void onAnotherThread(Runnable r) throws InterruptedException {
        Thread t = Thread.ofPlatform().start(r);
        t.join();
    }

    private static void schedule(ServerPlayer player, Runnable handler) {
        PacketProcessor processor = Nms.server().packetProcessor();
        processor.scheduleIfPossible(player.connection, new Packet<ServerGamePacketListenerImpl>() {
            @Override
            public PacketType<? extends Packet<ServerGamePacketListenerImpl>> type() {
                return null;
            }

            @Override
            public void handle(ServerGamePacketListenerImpl listener) {
                handler.run();
            }
        });
    }
}

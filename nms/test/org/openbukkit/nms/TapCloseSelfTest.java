// SPDX-License-Identifier: Apache-2.0
package org.openbukkit.nms;

import static org.openbukkit.nms.SelfTest.check;

import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.papermc.paper.network.ChannelInitializeListenerHolder;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * What plugins' handlers see of a connection's end: never on the server thread, where Paper refuses
 * the asynchronous events they fire there (GrimAC's quit event).
 */
final class TapCloseSelfTest {
    private TapCloseSelfTest() {}

    private static final byte[] KEEP =
            Nms.encode(new net.minecraft.network.protocol.game.ServerboundChatCommandPacket("keep"));
    /** Each channel's end as its handlers saw it: "listener" or "inactive", and the server thread if it was that. */
    private static final List<String> SEEN = new CopyOnWriteArrayList<>();

    private static volatile CountDownLatch blocked = new CountDownLatch(0);

    static void run(FakeHost host) throws Exception {
        var key = net.kyori.adventure.key.Key.key("selftest", "close");
        ChannelInitializeListenerHolder.addListener(key, channel -> {
            channel.closeFuture().addListener(f -> {
                blocked.await();
                see("listener");
            });
            channel.pipeline().addBefore("decoder", "selftest-close", new ChannelInboundHandlerAdapter() {
                @Override
                public void channelInactive(ChannelHandlerContext ctx) {
                    see("inactive");
                    ctx.fireChannelInactive();
                }
            });
        });
        Taps.check();
        quitAndStop(host);
        kickedByAPlugin(host);
        rejoin();
        tasks();
        queuedWhileReceiving(host);
        sentBeforeTheLogin();
        heldInOrder();
        TapEncodeSelfTest.run();
        PlainTextsSelfTest.run();
        ChannelInitializeListenerHolder.removeListener(key);
        check(InlineLoop.shutdownThreads(1000), "the handlers' threads end");
    }

    private static void see(String what) {
        SEEN.add(Nms.host().isServerThread() ? what + " on the server thread" : what);
    }

    static TapChannel play(long connection, UUID player) {
        byte[] handshake = {0, (byte) 0x80, 0x01, 0, 0x63, (byte) 0xdd, 2};
        Taps.packet(
                Taps.SERVERBOUND,
                Taps.HANDSHAKE,
                connection,
                null,
                () -> "127.0.0.1:" + (5100 + connection),
                handshake,
                null);
        Taps.packet(Taps.SERVERBOUND, Taps.PLAY, connection, player, null, KEEP, null);
        return Taps.channel(player);
    }

    /** A quit does not wait for the handlers; the layer's stop does. */
    private static void quitAndStop(FakeHost host) {
        UUID player = UUID.randomUUID();
        TapChannel c = play(40, player);
        blocked = new CountDownLatch(1);
        Nms.quit(player, null);
        check(SEEN.isEmpty() && Taps.channel(player) == null, "a quit does not wait for a handler that blocks");
        CompletableFuture.delayedExecutor(100, TimeUnit.MILLISECONDS).execute(() -> blocked.countDown());
        Nms.awaitCloses();
        check(
                SEEN.equals(List.of("listener", "inactive")) && !c.isOpen() && !host.kicked.contains(player),
                "the stop waits until the handlers saw a quit, off the server thread " + SEEN);
        SEEN.clear();
    }

    /** A plugin closes the channel on the server thread: the player is kicked, then quits. */
    private static void kickedByAPlugin(FakeHost host) throws Exception {
        UUID player = UUID.randomUUID();
        TapChannel c = play(41, player);
        check(c.close().awaitUninterruptibly(5000), "a plugin's close on the server thread ends");
        for (int i = 0; i < 500 && !host.kicked.contains(player); i++) {
            Thread.sleep(10);
        }
        boolean kicked = host.kicked.contains(player);
        Nms.quit(player, null);
        Nms.awaitCloses();
        check(
                SEEN.equals(List.of("listener", "inactive")) && kicked,
                "the handlers see a kick off the server thread " + SEEN);
        SEEN.clear();
    }

    /** The same player is back while a handler still sees the old connection's end. */
    private static void rejoin() throws Exception {
        UUID player = UUID.randomUUID();
        TapChannel old = play(42, player);
        blocked = new CountDownLatch(1);
        Nms.quit(player, null);
        CompletableFuture<TapChannel> joined = new CompletableFuture<>();
        Thread network = new Thread(
                () -> {
                    try {
                        TapChannel c = play(43, player);
                        SEEN.add("back");
                        joined.complete(c);
                    } catch (Throwable t) {
                        joined.completeExceptionally(t);
                    }
                },
                "selftest-network");
        network.setDaemon(true);
        network.start();
        Thread.sleep(100);
        blocked.countDown();
        TapChannel c = joined.get(5, TimeUnit.SECONDS);
        Nms.awaitCloses();
        check(
                SEEN.equals(List.of("listener", "inactive", "back"))
                        && c != old
                        && !old.isOpen()
                        && c.isActive()
                        && c.pipeline().get("selftest-close") != null
                        && Taps.channel(player) == c,
                "a player who is back at once keeps the new connection, its handlers see the old one's end first "
                        + SEEN);
        SEEN.clear();
        // A handler that never returns does not keep the player out.
        blocked = new CountDownLatch(1);
        Nms.quit(player, null);
        TapChannel again = CompletableFuture.supplyAsync(() -> play(44, player)).get(5, TimeUnit.SECONDS);
        blocked.countDown();
        Nms.awaitCloses();
        check(
                again.isActive() && Taps.channel(player) == again && SEEN.equals(List.of("listener", "inactive")),
                "a handler that blocks does not keep a player from joining " + SEEN);
        Nms.quit(player, null);
        Nms.awaitCloses();
        SEEN.clear();
    }

    /** Plugins' tasks queued on the server thread run off it, in order with what follows them. */
    private static void tasks() throws Exception {
        UUID player = UUID.randomUUID();
        TapChannel c = play(45, player);
        CountDownLatch ran = new CountDownLatch(1);
        c.eventLoop().execute(task(() -> see("task")));
        c.eventLoop().execute(task(() -> {
            see("after");
            ran.countDown();
        }));
        check(
                ran.await(5, TimeUnit.SECONDS) && SEEN.equals(List.of("task", "after")),
                "a plugin's tasks of the server thread run off it, in order " + SEEN);
        check(
                c.eventLoop().submit(() -> Nms.host().isServerThread()).get(5, TimeUnit.SECONDS),
                "a submitted one, whose result the server thread may wait for, runs at once");
        Nms.quit(player, null);
        Nms.awaitCloses();
        SEEN.clear();
    }

    /**
     * A plugin's packets (TAB's teams) that wait while the network thread passes a packet of the client
     * are not sent by that thread, whose packets overtake the waiting ones, and keep their order; a
     * handler's answer to the packet is.
     */
    private static void queuedWhileReceiving(FakeHost host) throws Exception {
        UUID player = UUID.randomUUID();
        TapChannel c = play(46, player);
        CountDownLatch passing = new CountDownLatch(1);
        CountDownLatch queued = new CountDownLatch(1);
        c.pipeline().addBefore("decoder", "selftest-receiving", new ChannelInboundHandlerAdapter() {
            @Override
            public void channelRead(ChannelHandlerContext ctx, Object msg) throws Exception {
                c.connection.send(chat("answer"));
                passing.countDown();
                queued.await();
                ctx.fireChannelRead(msg);
            }
        });
        host.senders.clear();
        Thread network = new Thread(
                () -> Taps.packet(Taps.SERVERBOUND, Taps.PLAY, 46, player, null, KEEP, null), "selftest-receiving");
        network.setDaemon(true);
        network.start();
        check(passing.await(5, TimeUnit.SECONDS), "the client's packet reaches the handler");
        c.connection.send(chat("first"));
        c.connection.send(chat("second"));
        queued.countDown();
        network.join(5000);
        for (int i = 0; i < 500 && host.senders.size() < 3; i++) {
            Thread.sleep(10);
        }
        c.connection.send(chat("third"));
        List<String> sent = SelfTest.SENT.get(player).stream()
                .map(b -> new String(b, java.nio.charset.StandardCharsets.UTF_8).replaceAll("[^a-z]", ""))
                .toList();
        check(
                sent.equals(List.of("answer", "first", "second", "third"))
                        && host.senders.get(0) == network
                        && host.senders.lastIndexOf(network) == 0,
                "packets queued while a packet of the client passes keep their order " + sent + " " + host.senders);
        Nms.quit(player, null);
        Nms.awaitCloses();
        SEEN.clear();
    }

    /**
     * What a plugin sends from the join event while the login still waits for the network goes behind
     * it at once; only after the login may a packet be one a handler held, which goes before the next.
     */
    private static void sentBeforeTheLogin() {
        UUID player = UUID.randomUUID();
        TapChannel c = play(47, player);
        c.gate = true;
        c.connection.send(chat("team"));
        List<byte[]> sent = SelfTest.SENT.getOrDefault(player, List.of());
        check(sent.size() == 1, "a plugin's packet does not wait to go out ahead of the login");
        byte[] next = Nms.encode(chat("next"));
        Taps.packet(Taps.CLIENTBOUND, Taps.PLAY, 47, player, null, next, null);
        c.gate = true;
        c.connection.send(chat("held"));
        boolean waits = sent.size() == 1;
        Taps.packet(Taps.CLIENTBOUND, Taps.PLAY, 47, player, null, next, null);
        check(waits && sent.size() == 2, "a packet a handler held goes right before the next one");
        Nms.quit(player, null);
        Nms.awaitCloses();
        SEEN.clear();
    }

    /** What waited for the join's end runs before what another thread queues meanwhile. */
    private static void heldInOrder() throws Exception {
        InlineLoop loop = new InlineLoop();
        for (int round = 0; round < 300; round++) {
            List<Integer> ran = new CopyOnWriteArrayList<>();
            CountDownLatch some = new CountDownLatch(50);
            CountDownLatch all = new CountDownLatch(200);
            loop.hold();
            Thread plugin = new Thread(() -> {
                for (int i = 0; i < 200; i++) {
                    int n = i;
                    loop.execute(task(() -> {
                        ran.add(n);
                        all.countDown();
                    }));
                    some.countDown();
                }
            });
            plugin.start();
            some.await();
            loop.release();
            check(all.await(5, TimeUnit.SECONDS), "the tasks that waited for the join's end run");
            if (!ran.equals(java.util.stream.IntStream.range(0, 200).boxed().toList())) {
                check(false, "tasks that waited for the join's end keep their order, round " + round + " " + ran);
            }
        }
    }

    private static net.minecraft.network.protocol.Packet<?> chat(String text) {
        return new net.minecraft.network.protocol.game.ClientboundSystemChatPacket(
                net.minecraft.network.chat.Component.literal(text), false);
    }

    /** A task whose class is none of the layer's, whose own tasks may run on the server thread. */
    private static Runnable task(Runnable run) {
        return (Runnable) java.lang.reflect.Proxy.newProxyInstance(
                TapCloseSelfTest.class.getClassLoader(), new Class<?>[] {Runnable.class}, (proxy, method, args) -> {
                    run.run();
                    return null;
                });
    }
}

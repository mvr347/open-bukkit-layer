// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.*;

import io.papermc.paper.event.player.AsyncChatEvent;
import java.io.File;
import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.MemorySegment;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import net.kyori.adventure.chat.SignedMessage;
import net.kyori.adventure.text.Component;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.openbukkit.abi.SoulCore;
import org.openbukkit.abi.SoulEvents;
import org.openbukkit.abi.SoulPlayers;
import org.openbukkit.jvm.Native;

/** A player's chat message keeps its signature from the event to {@code deleteMessage}. */
final class SelfTestChat {
    private SelfTestChat() {}

    private static void check(boolean ok, String what) {
        if (!ok) throw new AssertionError(what);
    }

    private static final Arena ARENA = Arena.global();
    private static MemorySegment players;
    private static MemorySegment others;
    private static final List<String> deleted = new ArrayList<>();
    private static MemorySegment render = MemorySegment.NULL;
    private static MemorySegment renderUser;
    private static String text;

    @SuppressWarnings("unused")
    private static MemorySegment find(int plugin, MemorySegment name, short major, short minor, MemorySegment found) {
        String n = Native.string(name);
        MemorySegment t = n.equals(SoulPlayers.NAME) ? players : others;
        found.reinterpret(2).set(JAVA_SHORT, 0, (short) 110);
        return t;
    }

    @SuppressWarnings("unused")
    private static int lastError(MemorySegment out) {
        return SoulCore.STATUS_ERROR;
    }

    @SuppressWarnings("unused")
    private static void log(int plugin, int level, MemorySegment line) {
        System.out.println(Native.string(line));
    }

    @SuppressWarnings("unused")
    private static int deleteChat(int plugin, MemorySegment player, MemorySegment signature) {
        byte[] bytes = signature
                .get(ADDRESS, SoulCore.Bytes.ptr)
                .reinterpret(signature.get(JAVA_LONG, SoulCore.Bytes.len))
                .toArray(JAVA_BYTE);
        deleted.add(Native.uuid(player) + " " + bytes.length + " " + bytes[0]);
        return SoulCore.STATUS_OK;
    }

    @SuppressWarnings("unused")
    private static void setRenderer(MemorySegment state, MemorySegment ctx, MemorySegment fn, MemorySegment user) {
        render = fn;
        renderUser = user;
    }

    @SuppressWarnings("unused")
    private static void setText(MemorySegment state, MemorySegment to, int format) {
        text = Native.string(to);
    }

    /** Every other function of the host: done, with an empty answer. */
    @SuppressWarnings("unused")
    private static int nothing() {
        return SoulCore.STATUS_OK;
    }

    private static MemorySegment stub(String method, FunctionDescriptor type) {
        return Native.upcall(SelfTestChat.class, method, type);
    }

    private static MemorySegment table() {
        MemorySegment t = ARENA.allocate(2048, 8);
        t.set(JAVA_INT, 0, 2048);
        MemorySegment nothing = stub("nothing", FunctionDescriptor.of(JAVA_INT));
        // abi-literal: this test's host makes the table, every function of it does nothing
        for (long at = 8; at < 2048; at += 8) t.set(ADDRESS, at, nothing);
        return t;
    }

    private static void host() {
        others = table();
        players = table();
        // abi-literal: this test's host makes the table, the bindings have no constant for delete_chat
        players.set(
                ADDRESS,
                408,
                stub(
                        "deleteChat",
                        FunctionDescriptor.of(JAVA_INT, JAVA_INT, SoulCore.Uuid.LAYOUT, SoulCore.Bytes.LAYOUT)));
        MemorySegment root = ARENA.allocate(SoulCore.HostRoot.SIZE, 8);
        root.set(
                ADDRESS,
                SoulCore.HostRoot.interface_,
                stub(
                        "find",
                        FunctionDescriptor.of(
                                ADDRESS, JAVA_INT, SoulCore.Str.LAYOUT, JAVA_SHORT, JAVA_SHORT, ADDRESS)));
        root.set(
                ADDRESS,
                SoulCore.HostRoot.log,
                stub("log", FunctionDescriptor.ofVoid(JAVA_INT, JAVA_INT, SoulCore.Str.LAYOUT)));
        root.set(ADDRESS, SoulCore.HostRoot.last_error, stub("lastError", FunctionDescriptor.of(JAVA_INT, ADDRESS)));
        Native.host = root;
    }

    private static MemorySegment textOut() {
        MemorySegment out = ARENA.allocate(SoulCore.TextOut.SIZE, 8);
        out.set(ADDRESS, SoulCore.TextOut.set, stub("setText", SoulCore.Fn.TextSetFn));
        return out;
    }

    /** The server's record of {@code player} saying "hi" to {@code all}; {@code receives} says who sees it. */
    private static MemorySegment said(VPlayer player, List<VPlayer> all, MemorySegment receives, byte[] signature) {
        var s = Native.scratchKept();
        MemorySegment e = ARENA.allocate(SoulEvents.PlayerTextEvent.SIZE, 8);
        e.asSlice(SoulEvents.PlayerTextEvent.player, SoulCore.Uuid.SIZE).copyFrom(s.uuid(player.getUniqueId()));
        MemorySegment hi = ARENA.allocateFrom("hi");
        e.set(ADDRESS, SoulEvents.PlayerTextEvent.text + SoulCore.Str.ptr, hi);
        e.set(JAVA_LONG, SoulEvents.PlayerTextEvent.text + SoulCore.Str.len, 2);
        e.set(ADDRESS, SoulEvents.PlayerTextEvent.text_out, textOut());
        MemorySegment ids = ARENA.allocate(all.size() * SoulCore.Uuid.SIZE, 8);
        for (int i = 0; i < all.size(); i++) {
            ids.asSlice(i * SoulCore.Uuid.SIZE, SoulCore.Uuid.SIZE)
                    .copyFrom(s.uuid(all.get(i).getUniqueId()));
            receives.setAtIndex(JAVA_INT, i, 1);
        }
        e.set(ADDRESS, SoulEvents.PlayerTextEvent.recipients + SoulCore.Items.ptr, ids);
        e.set(JAVA_LONG, SoulEvents.PlayerTextEvent.recipients + SoulCore.Items.len, all.size());
        e.set(ADDRESS, SoulEvents.PlayerTextEvent.receives + SoulCore.Items.ptr, receives);
        e.set(JAVA_LONG, SoulEvents.PlayerTextEvent.receives + SoulCore.Items.len, all.size());
        MemorySegment out = ARENA.allocate(SoulEvents.ChatRendererOut.SIZE, 8);
        out.set(ADDRESS, SoulEvents.ChatRendererOut.set, stub("setRenderer", SoulEvents.Fn.ChatRendererSetFn));
        e.set(ADDRESS, SoulEvents.PlayerTextEvent.renderer_out, out);
        MemorySegment bytes = ARENA.allocate(256);
        bytes.asSlice(0, signature.length).copyFrom(MemorySegment.ofArray(signature));
        e.set(ADDRESS, SoulEvents.PlayerTextEvent.signature + SoulCore.Bytes.ptr, bytes);
        e.set(JAVA_LONG, SoulEvents.PlayerTextEvent.signature + SoulCore.Bytes.len, signature.length);
        e.set(JAVA_LONG, SoulEvents.PlayerTextEvent.timestamp, signature.length == 0 ? 0 : 5000);
        e.set(JAVA_LONG, SoulEvents.PlayerTextEvent.salt, signature.length == 0 ? 0 : -3);
        return e;
    }

    /** The line the server gets for a viewer. */
    private static String line(UUID viewer) throws Throwable {
        MemorySegment request = ARENA.allocate(SoulEvents.ChatRenderRequest.SIZE, 8);
        request.asSlice(SoulEvents.ChatRenderRequest.viewer, SoulCore.Uuid.SIZE)
                .copyFrom(Native.scratchKept().uuid(viewer));
        text = null;
        int status = (int) Native.LINKER
                .downcallHandle(render, SoulEvents.Fn.ChatRenderFn)
                .invokeExact(renderUser, MemorySegment.NULL, request, textOut());
        check(status == SoulCore.STATUS_OK, "a line is rendered");
        return text;
    }

    public static void main(String[] args) throws Throwable {
        // First: classes ask once what the server can do.
        host();
        Layer.server = Impl.create(org.bukkit.craftbukkit.CraftServerBase.class);
        org.bukkit.Bukkit.setServer(Layer.server);
        Layer.server.init(new File("."));
        Api.publishWorlds(new long[] {0L});
        VWorld world = (VWorld) VWorld.NEW.invokeExact(0L, "minecraft:overworld", "world");
        Layer.server.worlds = List.of(world);
        List<VPlayer> all = new ArrayList<>();
        for (String name : List.of("Writer", "Reader", "Muted")) {
            VPlayer p = VPlayer.create(world, new UUID(5, all.size() + 1), name);
            Layer.server.players.put(p.getUniqueId(), p);
            Layer.server.joinOrder.add(p);
            all.add(p);
        }
        Ctx.set(ARENA.allocate(8).address());

        AtomicReference<SignedMessage> kept = new AtomicReference<>();
        Listener listener = new Listener() {};
        var plugin = (org.bukkit.plugin.Plugin) java.lang.reflect.Proxy.newProxyInstance(
                SelfTestChat.class.getClassLoader(),
                new Class<?>[] {org.bukkit.plugin.Plugin.class},
                (proxy, m, a) -> switch (m.getName()) {
                    case "getName" -> "SelfTestChat";
                    case "isEnabled" -> true;
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == a[0];
                    default -> null;
                });
        // Another text, a line of its own for each viewer, and one viewer less.
        Layer.server.pluginManager.registerEvent(
                AsyncChatEvent.class,
                listener,
                EventPriority.NORMAL,
                (l, event) -> {
                    AsyncChatEvent e = (AsyncChatEvent) event;
                    kept.set(e.signedMessage());
                    e.message(Component.text("hello"));
                    e.viewers().remove(all.get(2));
                    e.renderer(
                            (source, name, message, viewer) -> Component.text(viewer == all.get(0) ? "you: " : "them: ")
                                    .append(message));
                },
                plugin);
        byte[] signature = new byte[256];
        Arrays.fill(signature, (byte) 7);
        MemorySegment receives = ARENA.allocate(12, 4);
        MemorySegment e = said(all.get(0), all, receives, signature);
        Events.Chat.of(e).allStages();
        check(e.get(JAVA_INT, SoulCore.EventHeader.cancelled) == 0, "the server sends the message itself, signed");
        check(Arrays.equals(receives.toArray(JAVA_INT), new int[] {1, 1, 0}), "the viewer taken out sees nothing");
        check(line(all.get(0).getUniqueId()).contains("you: "), "the writer's line");
        check(line(all.get(1).getUniqueId()).contains("them: "), "the reader's line");
        check(line(new UUID(0, 0)).contains("them: "), "the console's line");
        check(kept.get().canDelete() && kept.get().message().equals("hi"), "the message as the player signed it");
        check(
                kept.get().timestamp().toEpochMilli() == 5000 && kept.get().salt() == -3,
                "the time and salt the client signed");
        Thread later = new Thread(() -> org.bukkit.Bukkit.getServer().deleteMessage(kept.get()));
        later.start();
        later.join();
        check(
                deleted.size() == 3 && all.stream().allMatch(p -> deleted.contains(p.getUniqueId() + " 256 7")),
                "every player's client deletes the message: " + deleted);

        check(e.get(JAVA_INT, SoulEvents.PlayerTextEvent.unlogged) == 0, "the console is a viewer: logged");
        Listener quiet = new Listener() {};
        Layer.server.pluginManager.registerEvent(
                AsyncChatEvent.class,
                quiet,
                EventPriority.HIGH,
                (l, event) -> ((AsyncChatEvent) event).viewers().remove(Layer.server.console),
                plugin);
        MemorySegment unlogged = said(all.get(0), all, receives, signature);
        Events.Chat.of(unlogged).allStages();
        check(
                unlogged.get(JAVA_INT, SoulCore.EventHeader.cancelled) == 0
                        && unlogged.get(JAVA_INT, SoulEvents.PlayerTextEvent.unlogged) == 1,
                "without the console the server still sends the message signed, and does not log it");
        check(Arrays.equals(receives.toArray(JAVA_INT), new int[] {1, 1, 0}), "the players still see it");
        check(line(all.get(1).getUniqueId()).contains("them: "), "the reader's line of an unlogged message");
        HandlerList.unregisterAll(quiet);

        deleted.clear();
        Events.Chat.of(said(all.get(0), all, receives, new byte[0])).allStages();
        check(kept.get().signature() == null && !kept.get().canDelete(), "an unsigned message has no signature");
        check(
                kept.get().timestamp().toEpochMilli() > 5000 && kept.get().salt() == 0,
                "an unsigned message was written now");
        org.bukkit.Bukkit.getServer().deleteMessage(kept.get());
        check(deleted.isEmpty(), "an unsigned message cannot be deleted");
        HandlerList.unregisterAll(listener);
        besideTicks(all, plugin);
    }

    /** Calls the layer's chat handler as the server does, once per priority, on a chat thread. */
    private static Thread chatThread(MemorySegment e) {
        e.set(JAVA_INT, SoulCore.EventHeader.kind, SoulEvents.EVENT_PLAYER_CHAT);
        e.set(JAVA_INT, SoulEvents.PlayerTextEvent.beside, 1);
        var event = Native.LINKER.downcallHandle(
                Native.upcall(Events.class, "event", SoulEvents.Fn.EventFn), SoulEvents.Fn.EventFn);
        Thread thread = new Thread(() -> {
            try {
                for (EventPriority p : EventPriority.values()) {
                    int status = (int) event.invokeExact(MemorySegment.ofAddress(p.ordinal()), MemorySegment.NULL, e);
                    check(status == SoulCore.STATUS_OK, "a stage beside the ticks");
                }
            } catch (Throwable t) {
                throw new AssertionError(t);
            }
        });
        thread.start();
        return thread;
    }

    /**
     * Two messages beside the ticks at once, while this thread runs a callback of the layer: neither
     * waits for the other or for that callback, and none of them is on the main thread.
     */
    private static void besideTicks(List<VPlayer> all, org.bukkit.plugin.Plugin plugin) throws Exception {
        long callback = Ctx.callbackAddress();
        var second = new java.util.concurrent.CountDownLatch(1);
        List<String> seen = java.util.Collections.synchronizedList(new ArrayList<>());
        Listener listener = new Listener() {};
        Layer.server.pluginManager.registerEvent(
                AsyncChatEvent.class,
                listener,
                EventPriority.NORMAL,
                (l, event) -> {
                    AsyncChatEvent e = (AsyncChatEvent) event;
                    check(e.isAsynchronous() && !org.bukkit.Bukkit.isPrimaryThread(), "off the main thread");
                    if (e.getPlayer() == all.get(0)) {
                        try {
                            check(second.await(20, java.util.concurrent.TimeUnit.SECONDS), "the other message goes on");
                        } catch (InterruptedException ex) {
                            throw new AssertionError(ex);
                        }
                        e.setCancelled(true);
                    }
                    seen.add(e.getPlayer().getName());
                },
                plugin);
        MemorySegment receives = ARENA.allocate(12, 4);
        MemorySegment waits = said(all.get(0), all, receives, new byte[0]);
        MemorySegment goes = said(all.get(1), all, receives, new byte[0]);
        Thread first = chatThread(waits);
        chatThread(goes).join();
        second.countDown();
        first.join();
        check(seen.equals(List.of("Reader", "Writer")), "both were heard: " + seen);
        check(waits.get(JAVA_INT, SoulCore.EventHeader.cancelled) == 1, "the cancelled one");
        check(goes.get(JAVA_INT, SoulCore.EventHeader.cancelled) == 0, "the other one goes on");
        check(Ctx.callbackAddress() == callback, "this thread's callback is untouched");
        HandlerList.unregisterAll(listener);

        // Its player quit before the layer heard of it.
        MemorySegment late = said(all.get(1), all, receives, new byte[0]);
        Layer.server.players.remove(all.get(1).getUniqueId());
        chatThread(late).join();
        Layer.server.players.put(all.get(1).getUniqueId(), all.get(1));
        check(late.get(JAVA_INT, SoulCore.EventHeader.cancelled) == 1, "a message no listener saw is dropped");

        // The synchronous chat events wait for the main thread; when the server stops before, their
        // listeners cannot refuse the message, so nobody gets it.
        Layer.server.pluginManager.registerEvent(
                io.papermc.paper.event.player.ChatEvent.class,
                listener,
                EventPriority.NORMAL,
                (l, event) -> seen.add("ChatEvent"),
                plugin);
        MemorySegment stops = said(all.get(1), all, receives, new byte[0]);
        Thread waiting = chatThread(stops);
        waiting.join(200);
        check(waiting.isAlive(), "it waits for the main thread");
        Layer.server.stopping = true;
        waiting.join();
        Layer.server.stopping = false;
        check(stops.get(JAVA_INT, SoulCore.EventHeader.cancelled) == 1, "a message nobody could check is dropped");
        check(!seen.contains("ChatEvent"), "its listener did not run");
        HandlerList.unregisterAll(listener);
    }
}

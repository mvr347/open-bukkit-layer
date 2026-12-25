// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_DOUBLE;
import static java.lang.foreign.ValueLayout.JAVA_FLOAT;
import static java.lang.foreign.ValueLayout.JAVA_INT;

import com.destroystokyo.paper.event.player.PlayerHandshakeEvent;
import com.destroystokyo.paper.event.server.AsyncTabCompleteEvent;
import io.papermc.paper.event.player.AsyncChatCommandDecorateEvent;
import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import net.kyori.adventure.text.Component;
import org.bukkit.Location;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.server.TabCompleteEvent;
import org.bukkit.plugin.EventExecutor;
import org.openbukkit.abi.SoulCommands.Sender;
import org.openbukkit.abi.SoulCommands.SuggestRequest;
import org.openbukkit.abi.SoulCore;
import org.openbukkit.abi.SoulEvents;

/**
 * #750: Paper's {@code PlayerHandshakeEvent} of a login and {@code AsyncChatCommandDecorateEvent} of the
 * console's chat commands, as the layer fires them.
 */
final class SelfTest750 {
    private SelfTest750() {}

    private static void check(boolean ok, String what) {
        if (!ok) {
            throw new AssertionError(what);
        }
    }

    static void run() {
        handshake();
        decorate();
        commandMessage();
    }

    /** The message in the answer of {@link #commandMessage}. */
    private static String answered;

    private static void answer(MemorySegment state, MemorySegment text, int format) {
        answered = org.openbukkit.jvm.Native.string(text);
    }

    /** The message of a chat command, whoever runs it: a changed one is the answer, a cancelled change is none. */
    private static void commandMessage() {
        AtomicReference<Boolean> cancel = new AtomicReference<>(false);
        Listener listener = listen(AsyncChatCommandDecorateEvent.class, (l, ev) -> {
            AsyncChatCommandDecorateEvent d = (AsyncChatCommandDecorateEvent) ev;
            check(
                    d.player() == null && d.originalMessage().equals(Component.text("hi")),
                    "command message: no player, the message");
            d.result(Component.text("hello"));
            d.setCancelled(cancel.get());
        });
        try (Arena arena = Arena.ofConfined()) {
            var out = arena.allocate(SoulCore.TextOut.SIZE, 8);
            out.set(
                    ADDRESS,
                    SoulCore.TextOut.set,
                    org.openbukkit.jvm.Native.upcall(SelfTest750.class, "answer", SoulCore.Fn.TextSetFn));
            var e = arena.allocate(SoulEvents.CommandMessageEvent.SIZE, 8);
            byte[] json = "\"hi\"".getBytes(java.nio.charset.StandardCharsets.UTF_8);
            var text = arena.allocate(json.length);
            text.copyFrom(MemorySegment.ofArray(json));
            e.set(ADDRESS, SoulEvents.CommandMessageEvent.message + SoulCore.Str.ptr, text);
            e.set(
                    java.lang.foreign.ValueLayout.JAVA_LONG,
                    SoulEvents.CommandMessageEvent.message + SoulCore.Str.len,
                    json.length);
            e.set(ADDRESS, SoulEvents.CommandMessageEvent.message_out, out);
            ClientEvents.commandMessage(e).allStages();
            check(
                    answered != null && Events.fromJson(answered).equals(Component.text("hello")),
                    "command message: the changed one is the answer");
            answered = null;
            cancel.set(true);
            ClientEvents.commandMessage(e).allStages();
            check(answered == null, "command message: a cancelled change leaves it");
        } finally {
            HandlerList.unregisterAll(listener);
        }
    }

    private static org.bukkit.plugin.Plugin plugin() {
        return (org.bukkit.plugin.Plugin) java.lang.reflect.Proxy.newProxyInstance(
                SelfTest750.class.getClassLoader(),
                new Class<?>[] {org.bukkit.plugin.Plugin.class},
                (proxy, method, a) -> switch (method.getName()) {
                    case "isEnabled" -> true;
                    case "getName" -> "SelfTest750";
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == a[0];
                    default -> throw new UnsupportedOperationException(method.getName());
                });
    }

    private static Listener listen(Class<? extends Event> type, EventExecutor executor) {
        Listener listener = new Listener() {};
        Layer.server.pluginManager.registerEvent(type, listener, EventPriority.NORMAL, executor, plugin());
        return listener;
    }

    /** The handshake's host goes without its port; a failed handshake refuses the login with its message. */
    private static void handshake() {
        AtomicReference<PlayerHandshakeEvent> seen = new AtomicReference<>();
        Listener listener = listen(PlayerHandshakeEvent.class, (l, ev) -> {
            PlayerHandshakeEvent hs = (PlayerHandshakeEvent) ev;
            seen.set(hs);
            if (hs.getOriginalHandshake().startsWith("fail.")) {
                hs.setCancelled(false);
                hs.setFailed(true);
                hs.failMessage(Component.text("no"));
            }
        });
        try {
            check(PreLogin.handshake("127.0.0.1", "play.example:25565") == null, "handshake: a cancelled one goes on");
            PlayerHandshakeEvent hs = seen.get();
            check(hs != null && hs.getOriginalHandshake().equals("play.example"), "handshake: host without port");
            check("127.0.0.1".equals(hs.getOriginalSocketAddressHostname()), "handshake: the socket's address");
            check(hs.isCancelled(), "handshake: cancelled by default (the server's own handshake)");
            check(
                    Component.text("no").equals(PreLogin.handshake("127.0.0.1", "fail.example:25565")),
                    "handshake: a failed one refuses with its message");
        } finally {
            HandlerList.unregisterAll(listener);
        }
    }

    /** The console's say/msg get the decorated message; other commands and unchanged messages stay. */
    private static void decorate() {
        AtomicReference<AsyncChatCommandDecorateEvent> seen = new AtomicReference<>();
        Listener listener = listen(AsyncChatCommandDecorateEvent.class, (l, ev) -> {
            AsyncChatCommandDecorateEvent d = (AsyncChatCommandDecorateEvent) ev;
            seen.set(d);
            if (d.originalMessage().equals(Component.text("hi"))) {
                d.result(Component.text("hello"));
            }
        });
        try {
            check("say hello".equals(Events.decorateCommand(null, "say hi")), "decorate: console say");
            check(seen.get() != null && seen.get().player() == null, "decorate: the console has no player");
            check(
                    "msg Steve hello".equals(Events.decorateCommand(null, "msg Steve hi")),
                    "decorate: msg keeps its target");
            check(Events.decorateCommand(null, "say other") == null, "decorate: an unchanged message stays");
            seen.set(null);
            check(
                    Events.decorateCommand(null, "time set day") == null && seen.get() == null,
                    "decorate: only chat commands");
        } finally {
            HandlerList.unregisterAll(listener);
        }
    }

    /** Player suggestions must reach the completer even in a callback without world access. */
    static void commandSuggestions(VWorld world, VPlayer player) {
        var worlds = Layer.server.worlds;
        Layer.server.worlds = List.of(world);
        Layer.server.players.put(player.getUniqueId(), player);
        Layer.server.joinOrder.add(player);
        var commands = Layer.server.commandMap.getKnownCommands();
        commands.put("travel", new Command("travel") {
            @Override
            public boolean execute(CommandSender sender, String label, String[] args) {
                return true;
            }

            @Override
            public List<String> tabComplete(CommandSender sender, String label, String[] args, Location at) {
                if (at != null) at.setYaw(0);
                if (!List.of(args).equals(List.of("tp", "Al"))) return List.of();
                return Layer.server.getOnlinePlayers().stream()
                        .filter(Player::isOnline)
                        .map(Player::getName)
                        .filter(name -> name.startsWith(args[1]))
                        .toList();
            }
        });
        var async = new AtomicReference<AsyncTabCompleteEvent>();
        var sync = new AtomicReference<TabCompleteEvent>();
        var observed = new AtomicReference<Location>();
        Listener first = listen(AsyncTabCompleteEvent.class, (l, e) -> {
            async.set((AsyncTabCompleteEvent) e);
            if (Commands.origin(player) != null) observed.set(player.getLocation());
        });
        Listener second = listen(TabCompleteEvent.class, (l, e) -> sync.set((TabCompleteEvent) e));
        try (var arena = Arena.ofConfined()) {
            var sender = arena.allocate(Sender.LAYOUT);
            sender.set(JAVA_INT, Sender.size, (int) Sender.SIZE);
            sender.set(JAVA_INT, Sender.kind, org.openbukkit.abi.SoulCommands.SENDER_PLAYER);
            sender.set(JAVA_DOUBLE, Sender.pos + SoulCore.Vec3.x, 3.5);
            sender.set(JAVA_DOUBLE, Sender.pos + SoulCore.Vec3.y, 65);
            sender.set(JAVA_DOUBLE, Sender.pos + SoulCore.Vec3.z, -4.25);
            var req = arena.allocate(SuggestRequest.LAYOUT);
            req.set(ADDRESS, SuggestRequest.sender, sender);
            req.set(JAVA_INT, SuggestRequest.size, (int) SuggestRequest.SIZE);
            req.set(JAVA_INT, SuggestRequest.has_rotation, 1);
            req.set(JAVA_FLOAT, SuggestRequest.yaw, 90);
            req.set(JAVA_FLOAT, SuggestRequest.pitch, -15);
            var at = Commands.suggestionLocation(req);
            check(
                    Commands.complete(player, "travel tp Al", at).equals(List.of("Alex")),
                    "player name after subcommand");
            check(async.get().getLocation() == null, "async completion has no location");
            check(
                    at.equals(observed.get()) && Commands.origin(player) == null,
                    "sender location during async event only");
            var tree = io.papermc.paper.command.brigadier.Commands.literal("travel")
                    .then(io.papermc.paper.command.brigadier.Commands.literal("tp")
                            .requires(source -> at.equals(source.getLocation())
                                    && at.equals(((Player) source.getSender()).getLocation()))
                            .executes(c -> 1))
                    .build();
            String node = CommandTrees.of("travel", tree, "").get(1).permission();
            check(
                    Commands.permissionFor(player, node, at) == org.openbukkit.abi.SoulCommands.PERMISSION_ALLOW
                            && Commands.permissionFor(player, node, at.clone().add(1, 0, 0))
                                    == org.openbukkit.abi.SoulCommands.PERMISSION_DENY
                            && Commands.origin(player) == null,
                    "command requirement checks the current sender location");
            check(
                    new Location(world, 3.5, 65, -4.25, 90, -15)
                            .equals(sync.get().getLocation()),
                    "sync completion keeps the source location");
            var old = Commands.suggestionLocation(req.asSlice(0, SuggestRequest.has_rotation));
            check(
                    old == null
                            && Commands.complete(player, "travel tp Al", old).equals(List.of("Alex"))
                            && sync.get().getLocation() == null,
                    "old requests complete without a location");
        } finally {
            HandlerList.unregisterAll(first);
            HandlerList.unregisterAll(second);
            commands.remove("travel");
            Layer.server.joinOrder.remove(player);
            Layer.server.players.remove(player.getUniqueId(), player);
            Layer.server.worlds = worlds;
        }
    }
}

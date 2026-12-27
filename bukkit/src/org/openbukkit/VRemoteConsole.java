// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_BYTE;
import static java.lang.foreign.ValueLayout.JAVA_LONG;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.invoke.MethodHandle;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import net.kyori.adventure.text.Component;
import org.bukkit.command.CommandSender;
import org.bukkit.command.RemoteConsoleCommandSender;
import org.openbukkit.abi.SoulCommands;
import org.openbukkit.abi.SoulCore;
import org.openbukkit.jvm.Native;

/**
 * The sender of the commands of one RCON connection, as {@code RemoteServerCommandEvent} hands it
 * out: the console's permissions, named {@code Rcon} as in Vanilla, with the client's address. Its
 * messages are the client's answer (commands 1.9), each with a line break as on Paper; what comes
 * after the command ended is lost, as there. On an older server they go to the log.
 */
public abstract class VRemoteConsole extends VServerSender implements RemoteConsoleCommandSender {
    private static final MethodHandle NEW = Impl.constructor(VRemoteConsole.class, InetSocketAddress.class, long.class);
    /** The latest connections: a connection keeps its sender, as on Paper. */
    private static final int KEPT = 64;

    private static final Map<Long, VRemoteConsole> SENDERS = new LinkedHashMap<>(16, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<Long, VRemoteConsole> eldest) {
            return size() > KEPT;
        }
    };

    private final InetSocketAddress address;
    private final long answer;
    /** Commands of this sender that are queued or run. */
    private final AtomicInteger running = new AtomicInteger();

    protected VRemoteConsole(InetSocketAddress address, long answer) {
        this.address = address;
        this.answer = answer;
    }

    /** The sender of the connection {@code answer} (0: the server does not say). */
    static VRemoteConsole of(InetSocketAddress address, long answer) {
        if (answer == 0) {
            return create(address, 0);
        }
        synchronized (SENDERS) {
            return SENDERS.computeIfAbsent(answer, id -> create(address, id));
        }
    }

    private static VRemoteConsole create(InetSocketAddress address, long answer) {
        try {
            return (VRemoteConsole) NEW.invokeExact(address, answer);
        } catch (Throwable t) {
            throw Native.rethrow(t);
        }
    }

    /** The connection whose answer {@code sender}'s messages are; 0 for any other sender. */
    static long answerOf(CommandSender sender) {
        return sender instanceof VRemoteConsole r ? r.answer : 0;
    }

    /**
     * Lets the client's answer (a program's too) wait for a command of {@code sender} that runs
     * later; the returned action ends that.
     */
    static Runnable hold(CommandSender sender) {
        if (sender instanceof VProgram program) {
            return program.hold();
        }
        if (!(sender instanceof VRemoteConsole r) || r.answer == 0) {
            return () -> {};
        }
        long hold;
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment out = arena.allocate(JAVA_LONG);
            hold = SoulCommands.hold_answer(Native.plugin, r.answer, out) == SoulCore.STATUS_OK
                    ? out.get(JAVA_LONG, 0)
                    : 0;
        }
        r.running.incrementAndGet();
        return () -> {
            r.running.decrementAndGet();
            if (hold != 0) {
                SoulCommands.release_answer(Native.plugin, hold);
            }
        };
    }

    @Override
    public void sendMessage(String message) {
        if (answer == 0) {
            super.sendMessage(message);
            return;
        }
        append(message + "\n", message);
    }

    /** The server's own message for a command that failed: plain and without a line break, as on Paper. */
    void fail(Component message) {
        String text = Texts.console(message);
        if (answer == 0) {
            super.sendMessage(text);
        } else {
            append(org.bukkit.ChatColor.stripColor(text), text);
        }
    }

    private void append(String answered, String logged) {
        byte[] line = answered.getBytes(StandardCharsets.UTF_8);
        int status;
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment text = arena.allocate(SoulCore.Str.SIZE, 8);
            text.set(ADDRESS, SoulCore.Str.ptr, arena.allocateFrom(JAVA_BYTE, line));
            text.set(JAVA_LONG, SoulCore.Str.len, line.length);
            status = SoulCommands.answer(Native.plugin, answer, text);
        }
        if (status != SoulCore.STATUS_OK && running.get() > 0) {
            // The server waited too long for this command, or its answer is full.
            super.sendMessage(logged);
        }
    }

    @Override
    public void sendMessage(Component message) {
        if (message != null) {
            sendMessage(Texts.console(message));
        }
    }

    @Override
    void sendBungee(net.md_5.bungee.api.chat.BaseComponent... components) {
        sendMessage(net.md_5.bungee.api.chat.BaseComponent.toLegacyText(components));
    }

    @Override
    public String getName() {
        return "Rcon";
    }

    @Override
    public void setOp(boolean value) {
        throw new UnsupportedOperationException("Cannot change operator status of remote controller.");
    }

    @Override
    public InetSocketAddress getAddress() {
        return address;
    }
}

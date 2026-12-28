// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_BYTE;
import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.ToIntFunction;
import net.kyori.adventure.text.Component;
import org.bukkit.command.CommandSender;
import org.openbukkit.abi.SoulCommands;
import org.openbukkit.abi.SoulCore;
import org.openbukkit.jvm.Native;

/**
 * A program another plugin runs commands for (commands 1.16): an agent, a web panel, a chat bridge.
 * A plain {@link CommandSender} as Paper's {@code Bukkit.createCommandSender} gives, neither the
 * console nor a player, but with the program's own name and rights ({@link ProgramPermissions})
 * instead of the console's. Its messages are the program's output, from any thread; the server
 * drops what comes once the line has ended or the program is closed.
 */
public abstract class VProgram extends VSenders.Trusted {
    /** The latest programs: one keeps its sender. */
    private static final int KEPT = 64;

    private static final Map<Long, VProgram> SENDERS = new LinkedHashMap<>(16, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<Long, VProgram> eldest) {
            return size() > KEPT;
        }
    };

    /** How long the end of the line waits for the first message of a command that sent none itself. */
    private static final long SILENT_NANOS = TimeUnit.SECONDS.toNanos(2);
    /** After this long without another message such a command has said everything. */
    private static final long QUIET_NANOS = TimeUnit.MILLISECONDS.toNanos(250);

    private static final int CHECK_MILLIS = 50;

    private long id;
    private String name;
    private ProgramPermissions perm;
    /** Its messages so far, and when the last one came. */
    private int messages;

    private long lastMessage;
    /** Its commands that are queued or run, and what they hold; {@link #before}: the messages before the first. */
    private int queued;

    private List<Long> holds = new ArrayList<>();
    private int before;
    /** The line the command map may run now ({@link #allow}). */
    private String allowed;

    /** The sender of the program {@code id}; null when no line of it runs any more. */
    static VProgram of(long id) {
        if (id == 0) {
            return null;
        }
        synchronized (SENDERS) {
            VProgram known = SENDERS.get(id);
            if (known != null) {
                return known;
            }
        }
        // Asked without the lock, as every call of the server.
        String name = Native.readString(out -> SoulCommands.sender_name(Native.plugin, id, out));
        if (name == null) {
            return null;
        }
        VProgram made = Impl.create(VProgram.class);
        made.id = id;
        made.name = name;
        made.perm = new ProgramPermissions(id);
        synchronized (SENDERS) {
            VProgram other = SENDERS.putIfAbsent(id, made);
            return other != null ? other : made;
        }
    }

    long id() {
        return id;
    }

    /**
     * Lets the end of the program's line wait for a command that runs later; the returned action
     * ends that. The line waits for all of them, also for those the server has no hold left for (a
     * function with many commands): it would refuse them once the line has ended. When none has sent
     * anything until then, one probably answers from another thread (LuckPerms does all its work
     * there): the line waits a little for that. No tick or world waits, only the program's next line.
     */
    Runnable hold() {
        long hold = 0;
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment out = arena.allocate(JAVA_LONG);
            if (SoulCommands.hold_answer(Native.plugin, id, out) == SoulCore.STATUS_OK) {
                hold = out.get(JAVA_LONG, 0);
            }
        }
        synchronized (this) {
            if (queued++ == 0) {
                before = messages;
            }
            if (hold != 0) {
                holds.add(hold);
            }
        }
        return this::ended;
    }

    /** One of its commands ended; the last one ends the holds of all. */
    private void ended() {
        List<Long> held;
        int first;
        boolean silent;
        synchronized (this) {
            if (--queued > 0) {
                return;
            }
            held = holds;
            holds = new ArrayList<>();
            first = before;
            silent = messages == first;
        }
        if (silent && !held.isEmpty()) {
            releaseLater(held, first, System.nanoTime());
        } else {
            release(held);
        }
    }

    private static void release(List<Long> held) {
        for (long hold : held) {
            SoulCommands.release_answer(Native.plugin, hold);
        }
    }

    private void releaseLater(List<Long> held, int before, long since) {
        CompletableFuture.delayedExecutor(CHECK_MILLIS, TimeUnit.MILLISECONDS).execute(() -> {
            boolean over;
            synchronized (this) {
                over = messages == before
                        ? System.nanoTime() - since >= SILENT_NANOS
                        : System.nanoTime() - lastMessage >= QUIET_NANOS;
            }
            if (over) {
                release(held);
            } else {
                releaseLater(held, before, since);
            }
        });
    }

    /**
     * Runs a line that a plugin dispatches for the program, also one of a Bukkit command, through
     * the server: only that knows which commands the program was given.
     */
    boolean dispatch(String line) {
        return CommandOrder.run(() -> VanillaDispatch.run(this, "/" + line, false));
    }

    /** The command map may run {@code line} once: the server gave the program its command. */
    void allow(String line) {
        allowed = line;
    }

    /**
     * Whether a line of {@code sender} that reached the command map has to go through the server
     * first: a program's that a plugin hands to the map itself. Without that it would run commands
     * its plugin never gave it.
     */
    public static boolean unchecked(CommandSender sender, String line) {
        if (!(sender instanceof VProgram program)) {
            return false;
        }
        @SuppressWarnings("StringEquality")
        boolean checked = program.allowed == line;
        program.allowed = null;
        return !checked;
    }

    /** The program gets a message now, from here or from a command of the server. */
    synchronized void answered() {
        messages++;
        lastMessage = System.nanoTime();
    }

    /** One message, without colours: the server hands the program plain text. */
    @Override
    public void sendMessage(String message) {
        if (message == null) {
            return;
        }
        // The server takes one line break off the end.
        byte[] line = (org.bukkit.ChatColor.stripColor(message) + "\n").getBytes(StandardCharsets.UTF_8);
        withText(line, text -> SoulCommands.answer(Native.plugin, id, text));
        answered();
    }

    @Override
    public void sendMessage(Component message) {
        if (message != null) {
            sendMessage(Texts.console(message));
        }
    }

    static int withText(byte[] bytes, ToIntFunction<MemorySegment> call) {
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment text = arena.allocate(SoulCore.Str.SIZE, 8);
            text.set(ADDRESS, SoulCore.Str.ptr, arena.allocateFrom(JAVA_BYTE, bytes));
            text.set(JAVA_LONG, SoulCore.Str.len, bytes.length);
            return call.applyAsInt(text);
        }
    }

    /** What the server answers for a permission of the program {@code id}; false once its line has ended. */
    static boolean asks(long id, String node) {
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment out = arena.allocate(JAVA_INT);
            int status = withText(
                    node.getBytes(StandardCharsets.UTF_8),
                    text -> SoulCommands.sender_has_permission(Native.plugin, id, text, out));
            return status == SoulCore.STATUS_OK && out.get(JAVA_INT, 0) != 0;
        }
    }

    @Override
    org.bukkit.permissions.PermissibleBase perm() {
        return perm;
    }

    @Override
    public boolean isOp() {
        return perm.isOp();
    }

    @Override
    public String getName() {
        return name;
    }

    @Override
    public Component name() {
        return Component.text(name);
    }
}

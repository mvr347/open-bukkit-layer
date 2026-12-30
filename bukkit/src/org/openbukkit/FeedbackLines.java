// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_BYTE;
import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.gson.GsonComponentSerializer;
import org.openbukkit.abi.SoulCommands;
import org.openbukkit.abi.SoulCommands.ProgramOutput;
import org.openbukkit.abi.SoulCommands.ProgramSender;
import org.openbukkit.abi.SoulCore;
import org.openbukkit.jvm.Native;

/**
 * The server's commands for the senders of {@code Bukkit.createCommandSender}. Each line runs as a
 * program of the layer (commands 1.16) with the console's rights, whose output is the sender's
 * feedback. What the command says at once is there before {@code dispatchCommand} returns, as on
 * Paper; what it says in a later tick or from another thread ({@code /soulshale memory}) comes on
 * the main thread, whenever that is. The server tells the end of a line only within 5 seconds, so
 * the layer asks for that of a longer one; more than {@link #MAX_LATE} of those at once end the oldest.
 */
final class FeedbackLines {
    private FeedbackLines() {}

    /** A text of the layer itself that the server puts behind what the command said so far. */
    private static final String MARK = "openbukkit:said-so-far";
    /** The longest wait for the thread of the outputs, which has nothing else to do. */
    private static final long WAIT_SECONDS = 1;
    /** The most lines that still go on after the server's 5 seconds; it has room for 256 programs of a plugin. */
    static final int MAX_LATE = 128;
    /** How often the layer asks whether they ended; each time takes a little of a line's 1 MiB of messages. */
    static volatile long lateCheckMillis = 5_000;
    /** What ends the wait: the mark came, or the line ended. */
    private static final Object END = new Object();

    /** The lines that run, by the id of their program. */
    private static final Map<Long, Line> LINES = new ConcurrentHashMap<>();
    /** Those of them that still go on after the server's 5 seconds, the oldest first. */
    private static final LinkedHashSet<Long> LATE = new LinkedHashSet<>();
    /** A check of them is due or runs. */
    private static boolean checking;

    private static MemorySegment permission;
    private static MemorySegment output;
    /** Never runs a line: the server keeps its thread of the outputs as long as a program is open. */
    private static volatile long keeper;

    private static final class Line {
        final VSenders.Feedback sender;
        private final LinkedBlockingQueue<Object> early = new LinkedBlockingQueue<>();
        /** {@code dispatchCommand} returned. */
        private boolean returned;

        Line(VSenders.Feedback sender) {
            this.sender = sender;
        }

        synchronized void took(Object what) {
            if (!returned) {
                early.add(what);
            } else if (what instanceof Component message) {
                Layer.server.scheduler.onMain(() -> sender.sendMessage(message));
            }
        }

        /** Hands out what came until the end, waiting for that if {@code wait}. */
        void hand(boolean wait) {
            try {
                while (wait) {
                    Object next = early.poll(WAIT_SECONDS, TimeUnit.SECONDS);
                    if (next == null || next == END) {
                        break;
                    }
                    sender.sendMessage((Component) next);
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } finally {
                synchronized (this) {
                    returned = true;
                    for (Object rest : early) {
                        took(rest);
                    }
                }
            }
        }
    }

    /** The sender whose line the program {@code id} runs; null for any other program. */
    static VSenders.Feedback of(long id) {
        Line line = LINES.get(id);
        return line == null ? null : line.sender;
    }

    /** What runs a line as the program {@code id}. */
    interface Run {
        boolean as(long id);
    }

    /** Runs a line for {@code sender}; false when the server does not know the command. */
    static boolean run(VSenders.Feedback sender, Run line) {
        if (SoulCommands.hostMinor() < 16) {
            return false;
        }
        long id = open(sender);
        if (id == 0) {
            return false;
        }
        Line running = LINES.get(id);
        boolean ran = false;
        try {
            ran = line.as(id);
            return ran;
        } finally {
            // Behind the messages so far; refused once the line ended, whose end comes then.
            int marked = mark(id);
            running.hand(marked == SoulCore.STATUS_OK || marked == SoulCore.STATUS_NOT_FOUND);
        }
    }

    /** Puts the mark behind the messages of a line; refused once nothing works on the line any more. */
    private static int mark(long id) {
        return VProgram.withText(
                MARK.getBytes(StandardCharsets.UTF_8), text -> SoulCommands.answer(Native.plugin, id, text));
    }

    /** The server waits no longer for the line {@code id}, whose command may still answer. */
    private static void late(long id) {
        long oldest = 0;
        synchronized (LATE) {
            LATE.add(id);
            if (LATE.size() > MAX_LATE) {
                oldest = LATE.removeFirst();
            }
            if (!checking) {
                checking = true;
                checkLater();
            }
        }
        if (oldest != 0) {
            SoulCommands.close_sender(Native.plugin, oldest);
        }
    }

    private static void checkLater() {
        CompletableFuture.delayedExecutor(lateCheckMillis, TimeUnit.MILLISECONDS)
                .execute(FeedbackLines::closeEnded);
    }

    /** Closes the late lines that ended; what they said before that still comes. */
    private static void closeEnded() {
        List<Long> late;
        synchronized (LATE) {
            late = List.copyOf(LATE);
        }
        for (long id : late) {
            if (mark(id) != SoulCore.STATUS_OK) {
                SoulCommands.close_sender(Native.plugin, id);
                synchronized (LATE) {
                    LATE.remove(id);
                }
            }
        }
        synchronized (LATE) {
            checking = !LATE.isEmpty();
            if (checking) {
                checkLater();
            }
        }
    }

    private static synchronized long open(VSenders.Feedback sender) {
        if (output == null) {
            permission = Native.upcall(FeedbackLines.class, "allow", SoulCommands.Fn.ProgramPermissionFn);
            output = Native.upcall(FeedbackLines.class, "take", SoulCommands.Fn.ProgramOutputFn);
        }
        if (keeper == 0) {
            keeper = open();
        }
        long id = open();
        if (id != 0) {
            LINES.put(id, new Line(sender));
        }
        return id;
    }

    /** A program with the console's rights that nobody but its sender hears of; 0 when the server refuses it. */
    private static long open() {
        try (Arena arena = Arena.ofConfined()) {
            byte[] name = VSenders.Feedback.NAME.getBytes(StandardCharsets.UTF_8);
            MemorySegment spec = arena.allocate(ProgramSender.LAYOUT);
            spec.set(JAVA_INT, ProgramSender.size, (int) ProgramSender.SIZE);
            spec.set(JAVA_INT, ProgramSender.level, 4);
            spec.set(ADDRESS, ProgramSender.name + SoulCore.Str.ptr, arena.allocateFrom(JAVA_BYTE, name));
            spec.set(JAVA_LONG, ProgramSender.name + SoulCore.Str.len, name.length);
            spec.set(ADDRESS, ProgramSender.permission, permission);
            spec.set(ADDRESS, ProgramSender.output, output);
            // A server before 1.21 does not read them: it logs the line.
            spec.set(JAVA_INT, ProgramSender.flags, SoulCommands.PROGRAM_SENDER_FLAG_QUIET);
            MemorySegment out = arena.allocate(JAVA_LONG);
            int status = SoulCommands.open_sender(Native.plugin, spec, out);
            if (status != SoulCore.STATUS_OK) {
                Native.log(
                        SoulCore.LOG_LEVEL_WARN,
                        "A command of " + VSenders.Feedback.NAME + " did not run: " + Native.lastError());
                return 0;
            }
            return out.get(JAVA_LONG, 0);
        }
    }

    /** The console may do everything. */
    @SuppressWarnings("unused")
    private static int allow(MemorySegment user, MemorySegment node) {
        return SoulCommands.PERMISSION_ALLOW;
    }

    /** An output of the server, on its thread for them. */
    @SuppressWarnings("unused")
    private static void take(MemorySegment user, MemorySegment record) {
        MemorySegment out = record.reinterpret(ProgramOutput.SIZE);
        long id = out.get(JAVA_LONG, ProgramOutput.sender);
        int kind = out.get(JAVA_INT, ProgramOutput.kind);
        if (id == keeper) {
            if (kind == SoulCommands.PROGRAM_OUTPUT_CLOSED) {
                keeper = 0;
            }
            return;
        }
        Line line = LINES.get(id);
        if (line == null) {
            return;
        }
        if (kind == SoulCommands.PROGRAM_OUTPUT_MESSAGE) {
            MemorySegment message = out.asSlice(ProgramOutput.message, SoulCore.Text.SIZE);
            String text = Native.string(message.asSlice(SoulCore.Text.text, SoulCore.Str.SIZE));
            if (message.get(JAVA_INT, SoulCore.Text.format) == SoulCore.TEXT_FORMAT_JSON) {
                line.took(GsonComponentSerializer.gson().deserialize(text));
            } else {
                line.took(text.equals(MARK) ? END : Texts.legacy(text));
            }
        } else if (kind == SoulCommands.PROGRAM_OUTPUT_DONE) {
            line.took(END);
            int goesOn = SoulCommands.PROGRAM_FLAG_UNFINISHED | SoulCommands.PROGRAM_FLAG_NOT_RUN;
            if ((out.get(JAVA_INT, ProgramOutput.flags) & goesOn) != 0) {
                late(id);
            } else {
                SoulCommands.close_sender(Native.plugin, id);
            }
        } else if (kind == SoulCommands.PROGRAM_OUTPUT_CLOSED) {
            LINES.remove(id);
            line.took(END);
        }
    }
}

// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;
import org.openbukkit.abi.SoulCore;
import org.openbukkit.jvm.Native;

/**
 * Paper's order of commands that plugins run ({@code Commands.executeCommandInContext}): a command
 * dispatched while another one runs on this thread waits until that one returned, then runs before
 * the commands dispatched earlier by the outer ones. When a command throws, those that wait do not
 * run.
 */
final class CommandOrder {
    /** Vanilla's {@code max_command_sequence_length}: commands that dispatch each other end there. */
    private static final int LIMIT = 65_536;

    private static final ThreadLocal<CommandOrder> RUNNING = new ThreadLocal<>();

    private final ArrayDeque<BooleanSupplier> waiting = new ArrayDeque<>();
    /** What the running command dispatched. */
    private final List<BooleanSupplier> dispatched = new ArrayList<>();

    private CommandOrder() {}

    /** Runs {@code command} and what it dispatches, or lets it wait; its answer, true for one that waits. */
    static boolean run(BooleanSupplier command) {
        CommandOrder outer = RUNNING.get();
        if (outer != null) {
            outer.dispatched.add(command);
            return true;
        }
        CommandOrder order = new CommandOrder();
        RUNNING.set(order);
        try {
            boolean answer = command.getAsBoolean();
            order.rest();
            return answer;
        } finally {
            RUNNING.remove();
        }
    }

    private void rest() {
        for (int ran = 1; ; ran++) {
            for (BooleanSupplier next : dispatched.reversed()) {
                waiting.addFirst(next);
            }
            dispatched.clear();
            BooleanSupplier next = waiting.pollFirst();
            if (next == null) {
                return;
            }
            if (ran >= LIMIT) {
                Native.log(
                        SoulCore.LOG_LEVEL_INFO,
                        "Command execution stopped due to limit (executed " + ran + " commands)");
                return;
            }
            var _ = next.getAsBoolean();
        }
    }
}

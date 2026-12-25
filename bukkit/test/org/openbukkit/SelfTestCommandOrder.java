// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import java.util.ArrayList;
import java.util.List;

/** Commands that commands dispatch run in Paper's order, and not after a command that threw. */
final class SelfTestCommandOrder {
    private SelfTestCommandOrder() {}

    private static final List<String> RAN = new ArrayList<>();

    /** A command that logs its name around the dispatch of {@code nested}. */
    private static boolean command(String name, Runnable... nested) {
        return CommandOrder.run(() -> {
            RAN.add(name);
            for (Runnable n : nested) {
                n.run();
            }
            RAN.add("/" + name);
            return true;
        });
    }

    static void run() {
        command("a", () -> command("b", () -> command("c")), () -> command("d"));
        check("a /a b /b c /c d /d");
        try {
            command("e", () -> command("f"), () -> {
                throw new IllegalStateException();
            });
            throw new AssertionError("the exception reaches who ran the command");
        } catch (IllegalStateException e) {
            command("g");
        }
        check("e g /g");
    }

    private static void check(String expected) {
        String ran = String.join(" ", RAN);
        RAN.clear();
        if (!ran.equals(expected)) {
            throw new AssertionError("commands ran as " + ran + ", not " + expected);
        }
    }
}

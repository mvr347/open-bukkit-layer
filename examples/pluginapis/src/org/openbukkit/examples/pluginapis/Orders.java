// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit.examples.pluginapis;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import org.bukkit.plugin.Plugin;
import org.openbukkit.apis.Data;
import org.openbukkit.apis.PluginApi;
import org.openbukkit.apis.PluginCallException;

/**
 * Orders with a number, as in peer/src/lib.rs: who takes one writes its number to {@code ran.txt}, who
 * gives one writes how the call ended to {@code sent.txt}. So the test sees whether an order ran twice,
 * or ran although its caller was told that it did not.
 */
final class Orders {
    private final Plugin plugin;
    private final long start = System.nanoTime();
    private long last;

    Orders(Plugin plugin) {
        this.plugin = plugin;
    }

    private synchronized void write(String file, String line) {
        try {
            Path folder = plugin.getDataFolder().toPath();
            Files.createDirectories(folder);
            Files.writeString(folder.resolve(file), line + "\n", StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private synchronized String next() {
        return plugin.getName() + "-" + start + "-" + ++last;
    }

    /** Takes an order; {@code back} calls the plugin that gave it. */
    Data take(Data request, PluginApi back) {
        write("ran.txt", request.text("order"));
        switch (request.text("do")) {
            case "error" -> throw new IllegalStateException("the till is jammed");
            case "circle" -> give(back, "ok");
            default -> {}
        }
        return new Data().with("taken", true);
    }

    /** Gives an order at once. */
    void give(PluginApi to, String what) {
        String order = next();
        write("sent.txt", order + " " + code(to, new Data().with("order", order).with("do", what)) + " call");
    }

    /** Gives an order for which nobody waits. */
    void giveLater(PluginApi to, String what) {
        String order = next();
        to.callLater("order", new Data().with("order", order).with("do", what))
                .whenComplete((answer, failure) -> write(
                        "sent.txt",
                        order + " "
                                + (failure == null
                                        ? "OK"
                                        : failure instanceof PluginCallException e ? e.code() : failure)
                                + " call_later"));
    }

    private static Object code(PluginApi to, Data request) {
        try {
            to.call("order", request);
            return "OK";
        } catch (PluginCallException e) {
            return e.code();
        }
    }
}

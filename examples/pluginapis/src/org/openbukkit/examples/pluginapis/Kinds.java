// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit.examples.pluginapis;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.bukkit.Bukkit;
import org.bukkit.plugin.Plugin;
import org.openbukkit.apis.Data;
import org.openbukkit.apis.PluginApi;
import org.openbukkit.apis.PluginApis;
import org.openbukkit.apis.PluginCallException;

/**
 * Plugins of all three kinds together: ApisShop (Java), apis-rust (native) and apis-wasm (WebAssembly).
 * Each of them has the functions of the others, and {@code relay}, which calls another plugin and tells
 * how the call ended.
 */
final class Kinds {
    private static final List<String> ALL = List.of("apisshop", "apis-rust", "apis-wasm");
    private static final Data DIAMOND = new Data().with("item", "diamond");
    /** How many ticks the plugins give each other orders. */
    private static final int STORM_TICKS = 60;

    /** Where a check's result goes. */
    interface Checks {
        void check(boolean ok, String what);
    }

    private final Plugin plugin;
    private final PluginApis apis;
    private final Orders orders;
    private final Checks checks;
    /** What this plugin heard. */
    private final List<String> heard;

    Kinds(Plugin plugin, PluginApis apis, List<String> heard, Checks checks) {
        this.plugin = plugin;
        this.apis = apis;
        this.orders = new Orders(plugin);
        this.heard = heard;
        this.checks = checks;
    }

    private PluginApi api(String name) {
        return apis.find(name, 1);
    }

    private static Data relay(String api, String function, Data data) {
        return new Data().with("api", api).with("function", function).with("data", data);
    }

    /** How the call of {@code by} to {@code to} ended: its code in capitals and its answer or error. */
    private Data through(String by, String to, String function, Data data) {
        return api(by).call("relay", relay(to, function, data));
    }

    private static String code(Data outcome) {
        return outcome.text("code").replace("_", "").toUpperCase(java.util.Locale.ROOT);
    }

    private static String kind(String plugin) {
        return switch (plugin) {
            case "apis-rust" -> "NATIVE";
            case "apis-wasm" -> "SANDBOXED";
            default -> "HOSTED";
        };
    }

    /** Asks every plugin for a price, through every other one. */
    void prices(String when) {
        for (String by : ALL) {
            for (String to : ALL) {
                if (by.equals(to)) {
                    continue;
                }
                Data outcome = through(by, to, "price", DIAMOND);
                checks.check(
                        code(outcome).equals("OK")
                                && outcome.data("answer").number("price") == 12.5
                                && outcome.data("answer").text("caller").equals(by)
                                && outcome.data("answer").text("kind").equals(kind(by)),
                        by + " asks " + to + " for a price " + when + ": " + outcome);
            }
        }
    }

    /** Restricted functions; whether the owner of the server has allowed apis-wasm to call them. */
    void money(boolean granted) {
        for (String by : ALL) {
            for (String to : ALL) {
                if (by.equals(to)) {
                    continue;
                }
                String wanted = by.equals("apis-wasm") && !granted ? "DENIED" : "OK";
                for (int i = 0; i < 2; i++) {
                    Data outcome = through(by, to, "give_money", new Data().with("amount", 5));
                    checks.check(
                            code(outcome).equals(wanted),
                            by + " calls a restricted function of " + to + ": " + outcome);
                }
            }
        }
    }

    /** Errors, answers that come later, events and circles. */
    void run() {
        for (String by : ALL) {
            for (String to : ALL) {
                if (by.equals(to)) {
                    continue;
                }
                String way = by + " to " + to;
                Data order = new Data().with("order", way).with("do", "error");
                Data outcome = through(by, to, "order", order);
                checks.check(
                        List.of("OTHER", "FAILED").contains(code(outcome))
                                && outcome.text("error").equals("the till is jammed"),
                        "an error is no refusal, " + way + ": " + outcome);
                checks.check(
                        code(through(by, to, "slow", DIAMOND)).equals("BUSY"),
                        "nobody waits for a later answer, " + way);
                checks.check(
                        code(through(by, to, "nothing", DIAMOND)).equals("NOTFOUND"),
                        "a function that is missing, " + way);
                // The answer is in the log: plugin_apis_test.py waits for it.
                api(by).call("relay_later", relay(to, "slow", DIAMOND));
                // by calls to, which calls by: only a Java plugin takes a call in the middle of its own.
                Data circle = through(by, to, "relay", relay(by, "price", DIAMOND));
                String wanted = by.equals("apisshop") ? "OK" : "BUSY";
                checks.check(
                        code(circle).equals("OK") && code(circle.data("answer")).equals(wanted),
                        "a circle, " + way + ": " + circle);
            }
            events(by);
        }
        Data longer = through(
                "apisshop", "apis-rust", "relay", relay("apis-wasm", "relay", relay("apis-rust", "price", DIAMOND)));
        checks.check(
                code(longer.data("answer").data("answer")).equals("BUSY"), "a circle over three plugins: " + longer);
    }

    private void events(String by) {
        for (String item : List.of("diamond", "obsidian")) {
            for (String to : ALL) {
                api(to).call("heard", new Data());
            }
            heard.clear();
            boolean cancelled =
                    api(by).call("publish", new Data().with("item", item)).bool("cancelled");
            String event = by + ":sold " + item;
            List<String> missing = new ArrayList<>();
            for (String to : ALL) {
                List<?> got = api(to).call("heard", new Data()).list("events");
                if (!got.equals(to.equals(by) ? List.of() : List.of(event))) {
                    missing.add(to + " " + got);
                }
            }
            checks.check(
                    missing.isEmpty() && heard.equals(List.of(event)) && cancelled == item.equals("obsidian"),
                    "an event of " + by + " reaches the others, who can cancel it: " + event + " " + missing + heard);
        }
    }

    /** A function crashes in the middle: a native plugin runs on, a WebAssembly plugin is turned off. */
    void crash() {
        for (String by : List.of("apisshop", "apis-wasm", "apis-rust")) {
            String to = by.equals("apis-rust") ? "apis-wasm" : "apis-rust";
            Data crashed = through(
                    by, to, "order", new Data().with("order", by + " crash").with("do", "panic"));
            checks.check(code(crashed).equals("UNCLEAR"), to + " crashes in a call of " + by + ": " + crashed);
            String after = code(through(by, to, "price", DIAMOND));
            checks.check(
                    to.equals("apis-rust")
                            ? after.equals("OK")
                            : List.of("DISABLED", "NOTFOUND").contains(after),
                    to + " after its crash: " + after);
        }
        orders.giveLater(api("apis-rust"), "panic");
    }

    /** A plugin that is off. */
    void off(String plugin) {
        for (String by : ALL) {
            if (!by.equals(plugin)) {
                String code = code(through(by, plugin, "price", DIAMOND));
                checks.check(
                        List.of("DISABLED", "NOTFOUND").contains(code),
                        by + " calls " + plugin + ", which is off: " + code);
            }
        }
    }

    /** All of them give each other orders at the same time, on every thread they may. */
    void storm() {
        for (String name : List.of("apis-rust", "apis-wasm")) {
            try {
                api(name).call("storm", new Data().with("ticks", STORM_TICKS));
            } catch (PluginCallException e) {
                checks.check(false, name + " takes part: " + e);
            }
        }
        List<PluginApi> targets = List.of(api("apis-rust"), api("apis-wasm"), api("apisshop"));
        List<String> what = List.of("ok", "circle", "ok", "error", "ok");
        AtomicInteger tick = new AtomicInteger();
        Bukkit.getScheduler()
                .runTaskTimer(
                        plugin,
                        task -> {
                            if (tick.incrementAndGet() > STORM_TICKS) {
                                task.cancel();
                                return;
                            }
                            some(targets, what, tick.get());
                        },
                        1,
                        1);
        for (int i = 0; i < 2; i++) {
            int thread = i;
            Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> {
                for (int n = 0; n < STORM_TICKS * 5 && plugin.isEnabled(); n++) {
                    some(targets, what, n + thread);
                    java.util.concurrent.locks.LockSupport.parkNanos(5_000_000);
                }
                plugin.getLogger().info("a storm thread is done");
            });
        }
    }

    private void some(List<PluginApi> targets, List<String> what, int turn) {
        for (int i = 0; i < targets.size(); i++) {
            orders.give(targets.get(i), what.get((turn + i) % what.size()));
            orders.giveLater(targets.get(i), what.get((turn + i + 1) % what.size()));
        }
    }

    /** What one call costs, from every kind to every kind. */
    void bench() {
        List<String> from = List.of("apisclient", "apis-rust", "apis-wasm");
        List<String> to = List.of("apis-native", "apisshop", "apis-rust", "apis-wasm", SECOND_WASM);
        for (String by : from) {
            for (String target : to) {
                // Every kind calls every kind; the second WebAssembly plugin is for calls between two.
                if (by.equals(target) || (target.equals(SECOND_WASM) && !by.equals("apis-wasm"))) {
                    continue;
                }
                for (int bytes : new int[] {0, 1000, 8192}) {
                    Data data = bytes == 0 ? DIAMOND : new Data().with("bytes", new byte[bytes]);
                    long best = Long.MAX_VALUE;
                    List<Long> all = new ArrayList<>();
                    for (int round = 0; round < 60; round++) {
                        long nanos = by.equals("apisclient") ? own(api(target), data) : asked(by, target, data);
                        all.add(nanos);
                        best = Math.min(best, nanos);
                    }
                    all.sort(null);
                    plugin.getLogger()
                            .info(String.format(
                                    "cost %s -> %s, %d bytes: median %d ns, best %d ns",
                                    by, target, bytes, all.get(30), best));
                }
            }
        }
    }

    private static final int TIMES = 500;
    private static final String SECOND_WASM = "apis-wasm-2";

    private long own(PluginApi to, Data data) {
        long start = System.nanoTime();
        for (int i = 0; i < TIMES; i++) {
            to.call("echo", data);
        }
        return (System.nanoTime() - start) / TIMES;
    }

    private long asked(String by, String to, Data data) {
        return api(by).call("bench", relay(to, "echo", data).with("times", TIMES))
                .integer("nanos");
    }
}

// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit.examples.pluginapis;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.plugin.java.JavaPlugin;
import org.openbukkit.apis.Data;
import org.openbukkit.apis.PluginApi;
import org.openbukkit.apis.PluginApis;
import org.openbukkit.apis.PluginCallException;
import org.openbukkit.apis.PluginCallException.Code;

/** Calls the functions of ApisShop and of the native plugin (native/apis_native.c) and logs what came. */
public final class ClientPlugin extends JavaPlugin {
    private static final Data DIAMOND = new Data().with("item", "diamond");

    private PluginApis apis;
    private PluginApi shop;
    private PluginApi bridge;
    private Kinds kinds;
    private final List<String> heard = new ArrayList<>();
    /** The answer the shop still owes when it is disabled. */
    private CompletableFuture<Data> owed;
    /** How often the shop's {@code count} ran since it was loaded. */
    private int counts;

    private void check(boolean ok, String what) {
        if (ok) {
            getLogger().info("ok: " + what);
        } else {
            getLogger().severe("FAILED: " + what);
        }
    }

    private interface Attempt {
        void run() throws Exception;
    }

    /** The code a call fails with, null when it works. */
    private static Code code(Attempt attempt) {
        try {
            attempt.run();
            return null;
        } catch (PluginCallException e) {
            return e.code();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    @Override
    public void onLoad() {
        PluginApi early = PluginApis.of(this).find("apisshop", 1);
        Code code = code(() -> early.call("price", DIAMOND));
        check(code != null && code != Code.UNCLEAR && code != Code.FAILED, "a call in onLoad is refused: " + code);
    }

    @Override
    public void onEnable() {
        apis = PluginApis.of(this);
        shop = apis.find("apisshop", 1);
        bridge = apis.find("apis-native", 1);
        apis.offer("apisclient", 1, 0).openLater("never", (call, answer) -> {}).register();
        kinds = new Kinds(this, apis, heard, this::check);
        for (String event : List.of("apisshop:sold", "apis-native:sold", "apis-rust:sold", "apis-wasm:sold")) {
            apis.on(event, e -> {
                heard.add(e.name() + " " + e.data().text("item"));
                if (e.data().text("item").equals("bedrock")) {
                    e.setCancelled(true);
                }
            });
        }
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        String phase = args.length == 0 ? "run" : args[0];
        try {
            switch (phase) {
                case "gone" -> gone();
                case "back" -> prices("after it came back");
                case "nonative" ->
                    check(
                            !bridge.has("echo") && code(() -> bridge.call("echo", DIAMOND)) == Code.NOT_FOUND,
                            "a native plugin that went is not found");
                case "locked" -> {
                    kinds.prices("at first");
                    kinds.money(false);
                }
                case "kinds" -> {
                    kinds.money(true);
                    kinds.run();
                }
                case "crash" -> kinds.crash();
                case "all" -> kinds.prices("after a plugin came back");
                case "off" -> kinds.off(args[1]);
                case "storm" -> kinds.storm();
                case "bench" -> kinds.bench();
                default -> {
                    if (PluginApis.available()) {
                        run();
                        async();
                        return true;
                    }
                    none();
                    plainCircle();
                }
            }
        } catch (RuntimeException e) {
            getLogger().log(java.util.logging.Level.SEVERE, "FAILED: " + phase, e);
        }
        getLogger().info("done: " + phase);
        return true;
    }

    /** On Paper. */
    private void none() {
        check(!shop.has("price") && PluginApis.list().isEmpty(), "without the server's part nothing is found");
        check(code(() -> shop.call("price", DIAMOND)) == Code.NOT_AVAILABLE, "without it a call says so");
        check(!apis.publish("apisclient:sold", DIAMOND), "without it publishing does nothing");
    }

    /**
     * The same circle without this library: the main thread waits for a thread that waits for a task of
     * the main thread. The task cannot run before the main thread goes on, as on Paper.
     */
    private void plainCircle() {
        CompletableFuture<Boolean> task = CompletableFuture.supplyAsync(() -> {
            try {
                return Bukkit.getScheduler()
                        .callSyncMethod(this, Bukkit::isPrimaryThread)
                        .get(20, TimeUnit.SECONDS);
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        });
        boolean hangs = false;
        try {
            task.get(2, TimeUnit.SECONDS);
        } catch (TimeoutException e) {
            hangs = true;
        } catch (Exception e) {
            getLogger().warning("the circle of callSyncMethod: " + e);
        }
        check(hangs, "callSyncMethod does not run while the main thread waits for its caller");
        task.whenComplete((main, e) -> check(e == null && main, "callSyncMethod runs once the main thread goes on"));
    }

    private void prices(String when) {
        Data own = shop.call("price", DIAMOND);
        check(
                own.number("price") == 12.5
                        && own.text("caller").equals("apisclient")
                        && own.text("kind").equals("HOSTED"),
                "Java calls Java " + when + ": " + own);
        Data over = bridge.call("price", DIAMOND);
        check(
                over.number("price") == 12.5
                        && over.text("caller").equals("apis-native")
                        && over.text("kind").equals("NATIVE"),
                "Java calls native, which calls Java " + when + ": " + over);
    }

    private void run() {
        prices("on the main thread");
        check(
                PluginApis.list().stream()
                        .anyMatch(a -> a.name().equals("apisshop")
                                && a.minor() == 2
                                && a.functions().contains(new PluginApis.FunctionInfo("price", true))
                                && a.functions().contains(new PluginApis.FunctionInfo("give_money", false))),
                "the list tells what is open and restricted");
        Data large = new Data().with("bytes", new byte[900_000]);
        check(((byte[]) bridge.call("echo", large).get("bytes")).length == 900_000, "a large request and answer");
        check(
                code(() -> bridge.call("echo", new Data().with("bytes", new byte[1 << 20]))) == Code.LIMIT,
                "more than 1 MiB is refused");
        check(
                shop.call("give_money", new Data().with("amount", 5)).bool("given")
                        && bridge.call("give_money", new Data().with("amount", 5))
                                .bool("given"),
                "a restricted function takes native and Paper plugins");
        for (PluginApi api : List.of(shop, bridge)) {
            try {
                api.call("boom", DIAMOND);
                check(false, "an exception reaches the caller");
            } catch (PluginCallException e) {
                check(
                        e.code() == Code.FAILED && e.getMessage().equals("the till is jammed"),
                        "an exception reaches the caller: " + e.getMessage());
            }
        }
        Data world = shop.call("world", new Data());
        check(world.bool("bedrock") && world.bool("main"), "a function uses the world on the main thread");
        check(
                code(() -> shop.call("price", new Data())) == Code.FAILED
                        && code(() -> shop.call("nothing", DIAMOND)) == Code.NOT_FOUND
                        && code(() -> apis.find("apisshop", 2).call("price", DIAMOND)) == Code.NOT_FOUND
                        && code(() -> apis.find("apisshop", 1, 3).call("price", DIAMOND)) == Code.NOT_FOUND
                        && shop.has("price")
                        && !shop.has("nothing"),
                "missing fields, functions and versions");
        check(
                code(() -> shop.call("slow", DIAMOND)) == Code.BUSY,
                "a function that answers later refuses to be waited for");
        check(shop.call("stock", new Data()).bool("main"), "a function for every thread runs here on the main thread");
        check(
                code(() -> apis.offer("other", 1, 0).open("x", c -> c.request()).register()) == Code.INVALID_ARGUMENT
                        && code(() -> apis.publish("other:sold", DIAMOND)) == Code.DENIED,
                "nobody uses another plugin's name");

        heard.clear();
        boolean first = shop.call("sell", DIAMOND).bool("cancelled");
        boolean second = shop.call("sell", new Data().with("item", "bedrock")).bool("cancelled");
        boolean third = bridge.call("publish", DIAMOND).bool("cancelled");
        boolean fourth =
                bridge.call("publish", new Data().with("item", "bedrock")).bool("cancelled");
        check(
                !first
                        && second
                        && !third
                        && fourth
                        && heard.equals(List.of(
                                "apisshop:sold diamond",
                                "apisshop:sold bedrock",
                                "apis-native:sold diamond",
                                "apis-native:sold bedrock")),
                "events of Java and native plugins arrive and can be cancelled: " + heard);
        // Their results are in the native plugin's log lines.
        bridge.call("thread", DIAMOND);
        bridge.call("later", DIAMOND);
    }

    private void async() {
        // The main thread waits for a thread that calls: nothing of it may wait for the main thread.
        CompletableFuture<String> codes = CompletableFuture.supplyAsync(() -> code(() -> shop.call("price", DIAMOND))
                + " " + code(() -> apis.publish("apisclient:sold", DIAMOND))
                + " " + shop.call("stock", new Data()).bool("main")
                + " " + bridge.call("echo", DIAMOND).text("item")
                + " " + code(() -> bridge.call("count", DIAMOND))
                + " " + code(() -> bridge.call("publish", DIAMOND)));
        try {
            heard.clear();
            String got = codes.get(20, TimeUnit.SECONDS);
            check(
                    got.equals("BUSY BUSY false diamond BUSY BUSY") && heard.isEmpty(),
                    "a thread the main thread waits for: " + got + " " + heard);
        } catch (Exception e) {
            check(false, "a thread the main thread waits for: " + e);
        }
        check(bridge.call("count", DIAMOND).integer("count") == ++counts, "a refused call did not run");
        plainCircle();
        CompletableFuture<Data> slow = shop.callLater("slow", DIAMOND);
        try {
            slow.join();
            check(false, "the main thread cannot wait for an answer");
        } catch (IllegalStateException e) {
            check(true, "the main thread cannot wait for an answer");
        }
        CompletableFuture<Void> main = slow.thenAccept(answer -> check(
                answer.text("caller").equals("apisclient") && Bukkit.isPrimaryThread(),
                "an answer that takes time comes on the main thread: " + answer));
        CompletableFuture<Void> boom = shop.callLater("boom", DIAMOND).handle((answer, failure) -> {
            check(
                    failure instanceof PluginCallException e && e.code() == Code.FAILED,
                    "an exception ends a later call: " + failure);
            return null;
        });
        Bukkit.getScheduler().runTaskAsynchronously(this, () -> {
            for (PluginApi api : List.of(shop, bridge)) {
                try {
                    Data price = api.callLater("price", DIAMOND).get(20, TimeUnit.SECONDS);
                    check(price.number("price") == 12.5, "an async thread waits for a later answer: " + price);
                } catch (Exception e) {
                    check(false, "an async thread waits for a later answer: " + e);
                }
            }
            CompletableFuture.allOf(main, boom).orTimeout(20, TimeUnit.SECONDS).whenComplete((v, e) -> {
                check(e == null, "every later call ended");
                Bukkit.getScheduler().runTask(this, this::prepareGone);
            });
        });
    }

    private void prepareGone() {
        shop.call("hold", new Data());
        owed = shop.callLater("never", DIAMOND);
        // A tick later the function has begun: it owes the answer.
        Bukkit.getScheduler().runTaskLater(this, () -> getLogger().info("done: run"), 5);
    }

    /** ApisShop is disabled. */
    private void gone() {
        Code code = code(() -> shop.call("price", DIAMOND));
        check(code == Code.NOT_FOUND && !shop.has("price"), "a plugin that went is not found");
        owed.whenComplete((answer, failure) -> check(
                failure instanceof PluginCallException e && e.code() == Code.UNCLEAR,
                "an answer a disabled plugin owed is unclear: " + failure));
        check(owed.isDone(), "it came by now");
    }
}

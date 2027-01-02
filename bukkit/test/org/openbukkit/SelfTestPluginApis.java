// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import org.openbukkit.apis.ApiOffer;
import org.openbukkit.apis.Bound;
import org.openbukkit.apis.Data;
import org.openbukkit.apis.PluginApis;
import org.openbukkit.apis.PluginApis.PluginKind;
import org.openbukkit.apis.PluginCallException;
import org.openbukkit.apis.PluginCallException.Code;
import org.openbukkit.apis.Reply;
import org.openbukkit.apis.Tool;
import org.openbukkit.apis.ToolOffer;

/**
 * The library for functions between plugins ({@code plugin-apis/}): its data has the bytes of the
 * other SDKs, and on a server without {@code soulshale.interop} (here: none, as on Paper) it finds
 * nothing and refuses clearly. scripts/plugin-apis-test.sh checks the calls on a server.
 */
final class SelfTestPluginApis {
    private SelfTestPluginApis() {}

    private static void check(boolean ok, String what) {
        if (!ok) {
            throw new AssertionError(what);
        }
        System.out.println("ok: " + what);
    }

    private static Object call(String method, Class<?> type, Object target, Object argument) throws Exception {
        Method m = type == null ? Data.class.getDeclaredMethod(method) : Data.class.getDeclaredMethod(method, type);
        m.setAccessible(true);
        try {
            return type == null ? m.invoke(target) : m.invoke(target, argument);
        } catch (InvocationTargetException e) {
            throw (RuntimeException) e.getCause();
        }
    }

    private static String hex(Data data) throws Exception {
        return HexFormat.of().formatHex((byte[]) call("encode", null, data, null));
    }

    private static Data decode(String hex) throws Exception {
        return (Data) call("decode", byte[].class, null, HexFormat.of().parseHex(hex));
    }

    static void run() throws Exception {
        // The sample of the Rust SDK (soulshale-plugin, calls/cbor.rs).
        Data sample = new Data()
                .with("item", "diamond")
                .with("price", 12.5)
                .with("done", true)
                .with("none", null)
                .with("bin", new byte[] {0, 1, (byte) 255})
                .with("list", List.of(1, -64, 65536, new Data()))
                .with("min", Long.MIN_VALUE);
        String bytes = "a76362696e430001ff64646f6e65f5646974656d676469616d6f6e64646c6973748401383f1a00010000"
                + "a0636d696e3b7fffffffffffffff646e6f6e65f6657072696365fb4029000000000000";
        check(hex(sample).equals(bytes), "plugin apis: data has the bytes of the other SDKs");
        Data read = decode(bytes);
        check(
                hex(read).equals(bytes)
                        && read.text("item").equals("diamond")
                        && read.number("price") == 12.5
                        && read.bool("done")
                        && read.get("none") == null
                        && read.integer("min") == Long.MIN_VALUE
                        && read.list("list").subList(0, 3).equals(List.of(1L, -64L, 65536L)),
                "plugin apis: data survives the way as bytes");
        for (String broken : List.of("", "61", "a1617801ff", "a10101", "a2600160 02".replace(" ", ""), "bf", "c0a0")) {
            boolean refused = false;
            try {
                decode(broken);
            } catch (PluginCallException e) {
                refused = e.code() == Code.INVALID_ARGUMENT && !e.mayHaveRun();
            }
            check(refused, "plugin apis: refuses the bytes " + broken);
        }
        unreadableAnswers();
        UUID id = new UUID(1, 2);
        Data built = new Data().with("id", id).with("inner", java.util.Map.of("n", (short) 3));
        check(
                decode(hex(built)).uuid("id").equals(id)
                        && decode(hex(built)).data("inner").integer("n") == 3,
                "plugin apis: UUIDs and maps are sent");

        check(PluginCalls.id("My Shop-2_ä").equals("my_shop-2__"), "plugin apis: ids as the server makes them");
        check(!PluginApis.available() && PluginApis.list().isEmpty(), "plugin apis: nothing without a server");
        var plugin = (org.bukkit.plugin.Plugin) java.lang.reflect.Proxy.newProxyInstance(
                SelfTestPluginApis.class.getClassLoader(),
                new Class<?>[] {org.bukkit.plugin.Plugin.class},
                (proxy, method, a) -> method.getName().equals("getName") ? "My Shop" : null);
        PluginApis apis = PluginApis.of(plugin);
        check(apis.id().equals("my_shop"), "plugin apis: the id of a plugin");
        var shop = apis.find("shop", 1);
        boolean refused = false;
        try {
            shop.call("price", new Data());
        } catch (PluginCallException e) {
            refused = e.code() == Code.NOT_AVAILABLE;
        }
        check(
                refused
                        && !shop.has("price")
                        && shop.callLater("price", new Data()).isCompletedExceptionally()
                        && !apis.offer("shop", 1, 0)
                                .open("price", c -> c.request())
                                .register()
                        && !apis.publish("shop:sold", new Data()),
                "plugin apis: a plugin that uses them goes on without them");
        apis.on("shop:sold", e -> {}).remove();
        tools(apis);
    }

    private static Code failure(Runnable read) {
        try {
            read.run();
            return null;
        } catch (PluginCallException e) {
            check(e.mayHaveRun() == (e.code() != Code.INVALID_ARGUMENT), "plugin apis: " + e.getMessage());
            return e.code();
        }
    }

    /** Who cannot read an answer must not take it for a call that did not run, and pay again. */
    private static void unreadableAnswers() throws Exception {
        Data inner = new Data().with("n", "x");
        byte[] bytes =
                (byte[]) call("encode", null, new Data().with("in", inner).with("list", List.of(inner)), null);
        Data answer = (Data) call("decodeAnswer", byte[].class, null, bytes);
        Data request = (Data) call("decode", byte[].class, null, bytes);
        List<java.util.function.Consumer<Data>> reads = List.of(
                d -> d.text("none"),
                d -> d.integer("in"),
                d -> d.number("in"),
                d -> d.bool("in"),
                d -> d.uuid("in"),
                d -> d.data("in").uuid("n"),
                d -> d.list("in"),
                d -> d.data("none"),
                d -> d.data("in").integer("n"),
                d -> ((Data) d.list("list").get(0)).integer("n"));
        for (var read : reads) {
            check(
                    failure(() -> read.accept(answer)) == Code.UNCLEAR
                            && failure(() -> read.accept(request)) == Code.INVALID_ARGUMENT,
                    "plugin apis: a field that cannot be read is UNCLEAR in an answer only");
        }
        boolean unclear = false;
        try {
            call("decodeAnswer", byte[].class, null, new byte[] {0x61});
        } catch (PluginCallException e) {
            unclear = e.code() == Code.UNCLEAR;
        }
        check(unclear, "plugin apis: a broken answer is UNCLEAR");

        // The function read a bad field, maybe after it changed something: the caller gets no code that says
        // it did not run.
        Method run = hidden(ApiOffer.class, "failed", Throwable.class);
        Object[] failed = (Object[]) run.invoke(null, new PluginCallException(Code.INVALID_ARGUMENT, "no field"));
        check(failed[0].equals(1) && failed[1].equals("no field"), "plugin apis: a bad request ends as FAILED");
        failed = (Object[]) run.invoke(null, new PluginCallException(Code.UNCLEAR, "no answer"));
        check(failed[0].equals(14), "plugin apis: UNCLEAR stays UNCLEAR through a function");
    }

    private static Method hidden(Class<?> of, String name, Class<?>... types) throws Exception {
        Method method = of.getDeclaredMethod(name, types);
        method.setAccessible(true);
        return method;
    }

    /** The functions for AI agents: who may call them, broken descriptions and who asks. */
    private static void tools(PluginApis apis) throws Exception {
        Method open = hidden(Tool.class, "isOpen");
        check(
                (boolean) open.invoke(Tool.read("a", "A."))
                        && !(boolean) open.invoke(Tool.read("a", "A.").isPrivate())
                        && !(boolean) open.invoke(Tool.read("a", "A.").heeds(Bound.PLAYER))
                        && !(boolean) open.invoke(Tool.change("a", "A."))
                        && !(boolean) open.invoke(Tool.danger("a", "A.")),
                "plugin apis: only a tool that reads what is not private is open");

        Data coins = new Data()
                .with("type", "object")
                .with("properties", java.util.Map.of("coins", new Data().with("type", "decimal")));
        Data worlds = new Data()
                .with("type", "object")
                .with(
                        "properties",
                        java.util.Map.of(
                                "in",
                                new Data().with("type", "array").with("items", java.util.Map.of("format", "world"))));
        Data named = new Data()
                .with("type", "object")
                .with("properties", java.util.Map.of("for", new Data().with("type", "string")));
        for (var broken : java.util.Map.of(
                        Tool.read("happened", "A."), "the tool \"happened\", name: describe, order and happened",
                        Tool.change("fill", "A.").input(worlds),
                                "the tool \"fill\", input.properties.in: a world is a text at the top",
                        Tool.change("fill", "A.").heeds(Bound.PLAYER).input(named),
                                "the tool \"fill\", input.properties.for: for is taken",
                        Tool.read("Price", "A price."), "the tool \"Price\", name: ",
                        Tool.read("price", " "), "the tool \"price\", text: it is empty",
                        Tool.read("price", "A price.").input(coins),
                                "the tool \"price\", input.properties.coins.type: there is no such type",
                        Tool.read("price", "A price.").givesOrders(), "the tool \"price\", givesOrders: ")
                .entrySet()) {
            String why = "";
            try {
                apis.offerTools()
                        .tool(broken.getKey(), c -> Reply.done(new Data()))
                        .register();
            } catch (PluginCallException e) {
                why = e.getMessage();
            }
            check(why.startsWith(broken.getValue()), "plugin apis: a broken tool is refused: " + why);
        }
        Data good = new Data()
                .with("type", "object")
                .with("properties", java.util.Map.of("coins", new Data().with("type", "number")))
                .with("required", List.of("coins"));
        check(
                !apis.offerTools()
                        .guide("Ask first.")
                        .tool(Tool.change("set_price", "Sets it.").input(good), c -> Reply.done(new Data()))
                        .register(),
                "plugin apis: tools do nothing without a server");

        Data by = new Data().with("agent", "Claude").with("confirmed", true);
        Data request = new Data().with("coins", 3).with("_by", by);
        Method read = hidden(ToolOffer.Call.class, "read", ApiOffer.Call.class, boolean.class);
        for (PluginKind kind : PluginKind.values()) {
            for (boolean isOpen : new boolean[] {true, false}) {
                var call = (ToolOffer.Call) read.invoke(null, new ApiOffer.Call(request, "reader", kind), isOpen);
                boolean believed = !isOpen || kind != PluginKind.SANDBOXED;
                check(
                        call.confirmed() == believed
                                && (call.agent() != null) == believed
                                && !call.request().fields().containsKey("_by"),
                        "plugin apis: who asks, from " + kind + (isOpen ? ", open" : ", restricted"));
            }
        }
        limits();
    }

    /** A limit the tool does not heed, or does not know, is refused; earlier callers are served as before. */
    private static void limits() throws Exception {
        Method describe = hidden(Tool.class, "describe");
        check(
                ((Data) describe.invoke(Tool.change("a", "A."))).get("heeds") == null
                        && ((Data) describe.invoke(Tool.read("a", "A.")))
                                .get("heeds")
                                .equals(List.of("area", "blocks"))
                        && ((Data) describe.invoke(Tool.change("a", "A.").heeds(Bound.BLOCKS, Bound.PLAYER)))
                                .get("heeds")
                                .equals(List.of("player", "blocks")),
                "plugin apis: a tool says which limits it keeps to");

        UUID player = new UUID(0, 7);
        Data area = new Data()
                .with("world", "w")
                .with("from", new Data().with("x", 5).with("y", 0).with("z", -3))
                .with("to", new Data().with("x", -5).with("y", 9).with("z", 3));
        var limits = new java.util.LinkedHashMap<Bound, Data>();
        limits.put(Bound.PLAYER, new Data().with("player", player));
        limits.put(Bound.AREA, new Data().with("area", area));
        limits.put(Bound.BLOCKS, new Data().with("blocks", 64));
        for (var limit : limits.entrySet()) {
            Bound bound = limit.getKey();
            var others = java.util.EnumSet.complementOf(java.util.EnumSet.of(bound));
            check(
                    refused(limit.getValue(), java.util.Set.of(), false).equals("not-heeded")
                            && refused(limit.getValue(), others, false).equals("not-heeded")
                            && refused(limit.getValue(), java.util.Set.of(bound), false)
                                    .isEmpty(),
                    "plugin apis: a call is bound only where the tool heeds it: " + bound);
        }
        var all = java.util.EnumSet.allOf(Bound.class);
        for (String word : List.of("height", "blocks")) {
            check(
                    refused(new Data().with("bounds", new Data().with(word, 5)), all, false)
                            .equals("not-heeded"),
                    "plugin apis: a limit of a later version is refused: " + word);
        }
        check(
                refused(new Data().with("model", "x"), java.util.Set.of(), false)
                                .isEmpty()
                        && refused(new Data().with("bounds", new Data()), java.util.Set.of(), false)
                                .isEmpty()
                        && refused(new Data().with("area", null), java.util.Set.of(), false)
                                .isEmpty(),
                "plugin apis: every other field that is not known is information");
        boolean wrong = false;
        try {
            refused(new Data().with("bounds", 5), all, false);
        } catch (InvocationTargetException e) {
            wrong = e.getCause() instanceof PluginCallException why && why.code() == Code.INVALID_ARGUMENT;
        }
        check(wrong, "plugin apis: limits without fields are an error");
        check(
                refused(new Data().with("agent", "Claude").with("confirmed", true), java.util.Set.of(), false)
                                .isEmpty()
                        && refused(new Data().with("preview", true), all, false).equals("no-preview"),
                "plugin apis: callers of earlier versions are served as before");

        Method read = hidden(ToolOffer.Call.class, "read", ApiOffer.Call.class, boolean.class);
        Data by =
                new Data().with("player", player.toString()).with("area", area).with("blocks", 64);
        var call = (ToolOffer.Call) read.invoke(null, asked(by), false);
        check(
                call.player().equals(player)
                        && call.blocks() == 64
                        && call.area().contains("w", -5, 9, 0)
                        && !call.area().contains("w", 6, 0, 0)
                        && !call.area().contains("v", 0, 0, 0),
                "plugin apis: a tool gets the limits it heeds");
        for (Object broken : List.of(
                "Claude",
                new Data().with("blocks", -1),
                new Data().with("area", new Data().with("world", "w")),
                new Data().with("player", "Steve"))) {
            boolean refused = false;
            try {
                read.invoke(null, asked(broken), false);
            } catch (InvocationTargetException e) {
                refused = e.getCause() instanceof PluginCallException why && why.code() == Code.INVALID_ARGUMENT;
            }
            check(refused, "plugin apis: a limit that cannot be read is an error: " + broken);
        }
    }

    private static ApiOffer.Call asked(Object by) {
        return new ApiOffer.Call(new Data().with("_by", by), "reader", PluginKind.SANDBOXED);
    }

    /** The reason of the refusal; empty when the tool gets the call. */
    private static String refused(Data by, java.util.Set<Bound> heeds, boolean preview) throws Exception {
        Method refusal = hidden(ToolOffer.class, "refusal", ApiOffer.Call.class, java.util.Set.class, boolean.class);
        Object reply = refusal.invoke(null, asked(by), heeds, preview);
        return reply == null
                ? ""
                : ((Data) hidden(Reply.class, "data", boolean.class).invoke(reply, false)).text("refused");
    }
}

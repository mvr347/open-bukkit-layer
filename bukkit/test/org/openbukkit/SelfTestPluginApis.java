// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import org.openbukkit.apis.Data;
import org.openbukkit.apis.PluginApis;
import org.openbukkit.apis.PluginCallException;
import org.openbukkit.apis.PluginCallException.Code;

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
    }
}

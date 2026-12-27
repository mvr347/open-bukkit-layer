// SPDX-License-Identifier: Apache-2.0
package org.openbukkit.apis;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.List;
import java.util.UUID;
import java.util.function.BiPredicate;
import java.util.function.Consumer;
import java.util.function.Function;
import org.bukkit.World;
import org.bukkit.block.data.BlockData;
import org.bukkit.entity.EntityType;
import org.bukkit.plugin.Plugin;
import org.openbukkit.apis.PluginCallException.Code;

/**
 * The way to the server: the methods of a class of the Open Bukkit Layer, found by its name. Where
 * there is none (Paper), nothing is available. Each result is {@code {Integer status, Object
 * value}}, with status 0 for a success and else the reason as the value.
 */
final class Bridge {
    private Bridge() {}

    static final int OK = 0;
    static final int PENDING = 15;

    private static final Class<?> LAYER = layer();
    private static final MethodHandle OFFER = find(
            "offer",
            Plugin.class,
            String.class,
            int.class,
            int.class,
            String[].class,
            int[].class,
            int[].class,
            Function.class);
    private static final MethodHandle WITHDRAW = find("withdraw", Plugin.class, long.class);
    private static final MethodHandle ANSWER = find("answer", long.class, int.class, Object.class);
    private static final MethodHandle FIND =
            find("find", Plugin.class, String.class, int.class, int.class, String.class);
    private static final MethodHandle CALL = find("call", Plugin.class, long.class, byte[].class);
    private static final MethodHandle CALL_LATER =
            find("callLater", Plugin.class, long.class, byte[].class, Consumer.class);
    private static final MethodHandle PUBLISH = find("publish", Plugin.class, String.class, byte[].class);
    private static final MethodHandle LISTEN = find("listen", Plugin.class, String.class, BiPredicate.class);
    private static final MethodHandle UNLISTEN = find("unlisten", Plugin.class, long.class);
    private static final MethodHandle APIS = find("apis");
    // Newer than the ones above: a layer may lack them.
    private static final MethodHandle MAY = find(
            "may",
            Plugin.class,
            UUID.class,
            int.class,
            World.class,
            int.class,
            int.class,
            int.class,
            BlockData.class,
            EntityType.class,
            UUID.class);
    private static final MethodHandle MAY_AREA = find(
            "mayArea",
            Plugin.class,
            UUID.class,
            int.class,
            World.class,
            int.class,
            int.class,
            int.class,
            int.class,
            int.class,
            int.class);

    static final boolean AVAILABLE = LAYER != null && APIS != null;
    static final boolean PROTECTION = AVAILABLE && MAY != null && MAY_AREA != null && says("protection");

    /** The class, when it is there and the server connects plugins. */
    private static Class<?> layer() {
        try {
            Class<?> layer = Class.forName("org.openbukkit.PluginCalls", true, Bridge.class.getClassLoader());
            return (boolean) layer.getMethod("available").invoke(null) ? layer : null;
        } catch (ReflectiveOperationException | LinkageError e) {
            return null;
        }
    }

    /** What a method of the layer without parameters says; false when there is none. */
    private static boolean says(String name) {
        try {
            return (boolean) LAYER.getMethod(name).invoke(null);
        } catch (ReflectiveOperationException | LinkageError e) {
            return false;
        }
    }

    private static MethodHandle find(String name, Class<?>... parameters) {
        try {
            return LAYER == null
                    ? null
                    : MethodHandles.publicLookup()
                            .findStatic(LAYER, name, MethodType.methodType(Object[].class, parameters));
        } catch (ReflectiveOperationException e) {
            return null;
        }
    }

    private interface Call {
        Object[] run() throws Throwable;
    }

    /** The value of a call that worked. */
    private static Object value(Call call) {
        if (!AVAILABLE) {
            throw new PluginCallException(
                    Code.NOT_AVAILABLE,
                    "this server does not connect plugins of different kinds: it needs a Soulshale server with"
                            + " soulshale.interop and an Open Bukkit Layer that supports it");
        }
        Object[] result;
        try {
            result = call.run();
        } catch (RuntimeException | Error e) {
            throw e;
        } catch (Throwable e) {
            throw new IllegalStateException(e);
        }
        return value(result);
    }

    static Object value(Object[] result) {
        int status = (int) result[0];
        if (status != OK) {
            throw new PluginCallException(Code.of(status), String.valueOf(result[1]));
        }
        return result[1];
    }

    static long offer(
            Plugin plugin,
            String name,
            int major,
            int minor,
            String[] functions,
            int[] access,
            int[] flags,
            Function<Object[], Object[]> run) {
        return (long)
                value(() -> (Object[]) OFFER.invokeExact(plugin, name, major, minor, functions, access, flags, run));
    }

    static void withdraw(Plugin plugin, long offer) {
        value(() -> (Object[]) WITHDRAW.invokeExact(plugin, offer));
    }

    static boolean answer(long call, int status, Object answer) {
        return (boolean) value(() -> (Object[]) ANSWER.invokeExact(call, status, answer));
    }

    static long find(Plugin plugin, String api, int major, int minor, String function) {
        return (long) value(() -> (Object[]) FIND.invokeExact(plugin, api, major, minor, function));
    }

    static byte[] call(Plugin plugin, long function, byte[] request) {
        return (byte[]) value(() -> (Object[]) CALL.invokeExact(plugin, function, request));
    }

    static void callLater(Plugin plugin, long function, byte[] request, Consumer<Object[]> reply) {
        value(() -> (Object[]) CALL_LATER.invokeExact(plugin, function, request, reply));
    }

    static boolean publish(Plugin plugin, String event, byte[] data) {
        return (boolean) value(() -> (Object[]) PUBLISH.invokeExact(plugin, event, data));
    }

    static long listen(Plugin plugin, String event, BiPredicate<byte[], Boolean> handler) {
        return (long) value(() -> (Object[]) LISTEN.invokeExact(plugin, event, handler));
    }

    static void unlisten(Plugin plugin, long listener) {
        value(() -> (Object[]) UNLISTEN.invokeExact(plugin, listener));
    }

    private static void needsProtection() {
        if (!PROTECTION) {
            throw new PluginCallException(
                    Code.NOT_AVAILABLE,
                    "this server cannot ask its protection plugins: it needs a Soulshale server with"
                            + " soulshale.services 1.3 and an Open Bukkit Layer that supports it");
        }
    }

    static boolean may(
            Plugin plugin,
            UUID player,
            int action,
            World world,
            int x,
            int y,
            int z,
            BlockData block,
            EntityType type,
            UUID entity) {
        needsProtection();
        return (boolean)
                value(() -> (Object[]) MAY.invokeExact(plugin, player, action, world, x, y, z, block, type, entity));
    }

    static Object[] mayArea(Plugin plugin, UUID player, int action, World world, int[] min, int[] max) {
        needsProtection();
        return (Object[]) value(() -> (Object[])
                MAY_AREA.invokeExact(plugin, player, action, world, min[0], min[1], min[2], max[0], max[1], max[2]));
    }

    static List<?> apis() {
        return (List<?>) value(() -> (Object[]) APIS.invokeExact());
    }
}

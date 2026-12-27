// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_BYTE;
import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;
import static java.lang.foreign.ValueLayout.JAVA_SHORT;

import java.io.File;
import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.invoke.MethodHandle;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.entity.EntityType;
import org.bukkit.plugin.Plugin;
import org.openbukkit.abi.SoulCore;
import org.openbukkit.abi.SoulEvents;
import org.openbukkit.abi.SoulHosting;
import org.openbukkit.abi.SoulInterop;
import org.openbukkit.abi.SoulServices;
import org.openbukkit.apis.PluginApis;
import org.openbukkit.apis.PluginCallException;
import org.openbukkit.apis.PluginCallException.Code;
import org.openbukkit.apis.Protection;
import org.openbukkit.apis.Protection.Action;
import org.openbukkit.apis.Protection.AreaAction;
import org.openbukkit.jvm.Native;

/**
 * What Java plugins ask protection plugins, and events without fields, through the library ({@code
 * plugin-apis/}), the layer and the records of the plugin interface to a small host in this class: it asks
 * the layer's own provider as the server does. In a JVM of its own (scripts/self-test.sh), as the
 * interfaces are looked up once.
 */
public final class SelfTestProtection {
    private SelfTestProtection() {}

    private static final Arena ARENA = Arena.global();
    private static final UUID PLAYER = new UUID(1, 2);
    private static final UUID COW = new UUID(3, 4);
    private static final int COW_KEY = 42;
    private static final int CHEST_STATE = 4711;
    private static final int REFUSED = 3;
    private static final int FAILING = 5;
    private static final int NEEDS_WORLD = 7;

    private static MemorySegment services;
    private static MemorySegment interop;
    private static MemorySegment hosting;
    private static MemorySegment events;
    /** The layer's provider ({@code ProtectionFn}). */
    private static MethodHandle provider;

    private static boolean noWait;
    /** The last question's record. */
    private static MemorySegment asked;

    /** The block and the kind of entity the provider was told last. */
    private static Object toldBlock;

    private static Object toldType;

    private static int heardKind;

    private static void check(boolean ok, String what) {
        if (!ok) {
            throw new AssertionError(what);
        }
        System.out.println("ok: " + what);
    }

    // ----- The host

    private static MemorySegment stub(String method, FunctionDescriptor type) {
        return Native.upcall(SelfTestProtection.class, method, type);
    }

    private static MemorySegment table(long size) {
        MemorySegment t = ARENA.allocate(size, 8);
        t.set(JAVA_INT, 0, (int) size);
        return t;
    }

    @SuppressWarnings("unused")
    private static MemorySegment find(int plugin, MemorySegment name, short major, short minor, MemorySegment found) {
        String n = Native.string(name);
        MemorySegment t = n.equals(SoulServices.NAME)
                ? services
                : n.equals(SoulInterop.NAME)
                        ? interop
                        : n.equals(SoulHosting.NAME) ? hosting : n.equals(SoulEvents.NAME) ? events : null;
        if (t == null) {
            return MemorySegment.NULL;
        }
        found.reinterpret(2).set(JAVA_SHORT, 0, (short) 99);
        return t;
    }

    @SuppressWarnings("unused")
    private static int lastError(MemorySegment out) {
        return SoulCore.STATUS_ERROR;
    }

    @SuppressWarnings("unused")
    private static void log(int plugin, int level, MemorySegment text) {}

    @SuppressWarnings("unused")
    private static int register(int plugin, MemorySegment spec) {
        MemorySegment fn =
                spec.reinterpret(SoulServices.ProtectionSpec.SIZE).get(ADDRESS, SoulServices.ProtectionSpec.check);
        provider = Linker.nativeLinker().downcallHandle(fn, SoulServices.Fn.ProtectionFn);
        return SoulCore.STATUS_OK;
    }

    /** The provider's answer by the server's rule: a failure denies, {@code BUSY} is one in no_wait. */
    private static int answer(MemorySegment query) {
        MemorySegment out = ARENA.allocate(JAVA_INT);
        try {
            int status = (int) provider.invokeExact(MemorySegment.NULL, query, out);
            if (status == SoulInterop.INTEROP_STATUS_BUSY && noWait) {
                return -status;
            }
            return status == SoulCore.STATUS_OK && out.get(JAVA_INT, 0) != SoulServices.PROTECTION_ANSWER_DENY ? 1 : 0;
        } catch (Throwable t) {
            throw new AssertionError(t);
        }
    }

    @SuppressWarnings("unused")
    private static int may(int plugin, MemorySegment query, MemorySegment out) {
        asked = ARENA.allocate(SoulServices.ProtectionQuery.SIZE, 8)
                .copyFrom(query.reinterpret(SoulServices.ProtectionQuery.SIZE));
        int answer = answer(asked);
        if (answer < 0) {
            return -answer;
        }
        out.reinterpret(4).set(JAVA_INT, 0, answer);
        return SoulCore.STATUS_OK;
    }

    @SuppressWarnings("unused")
    private static int mayArea(int plugin, MemorySegment query, MemorySegment denied, MemorySegment out) {
        MemorySegment q = query.reinterpret(SoulServices.ProtectionAreaQuery.SIZE);
        long box = SoulServices.ProtectionAreaQuery.area;
        int[] c = new int[6];
        for (int i = 0; i < 6; i++) {
            c[i] = q.get(JAVA_INT, box + 4L * i);
        }
        int volume = (c[3] - c[0] + 1) * (c[4] - c[1] + 1) * (c[5] - c[2] + 1);
        if (volume > SoulServices.PROTECTION_LIMITS_MAX_MASK_VOLUME) {
            return SoulCore.STATUS_LIMIT;
        }
        long words = denied.get(JAVA_LONG, SoulCore.Items.len);
        if (words != (volume + 63) / 64) {
            return SoulCore.STATUS_INVALID_ARGUMENT;
        }
        MemorySegment mask = denied.get(ADDRESS, SoulCore.Items.ptr).reinterpret(words * 8);
        MemorySegment one = ARENA.allocate(SoulServices.ProtectionQuery.SIZE, 8);
        one.set(JAVA_INT, 0, (int) SoulServices.ProtectionQuery.SIZE);
        one.set(JAVA_INT, SoulServices.ProtectionQuery.action, SoulServices.PROTECTION_ACTION_BREAK);
        one.set(JAVA_INT, SoulServices.ProtectionQuery.state, SoulCore.BLOCK_STATE_NONE);
        int at = 0;
        int refused = 0;
        for (int y = c[1]; y <= c[4]; y++) {
            for (int z = c[2]; z <= c[5]; z++) {
                for (int x = c[0]; x <= c[3]; x++, at++) {
                    one.set(JAVA_INT, SoulServices.ProtectionQuery.pos + SoulCore.BlockPos.x, x);
                    one.set(JAVA_INT, SoulServices.ProtectionQuery.pos + SoulCore.BlockPos.y, y);
                    one.set(JAVA_INT, SoulServices.ProtectionQuery.pos + SoulCore.BlockPos.z, z);
                    if (answer(one) == 0) {
                        long word = at / 64 * 8L;
                        mask.set(JAVA_LONG, word, mask.get(JAVA_LONG, word) | 1L << at);
                        refused++;
                    }
                }
            }
        }
        out.reinterpret(4)
                .set(
                        JAVA_INT,
                        0,
                        refused == 0
                                ? SoulServices.PROTECTION_ANSWER_ALLOW
                                : refused == volume
                                        ? SoulServices.PROTECTION_ANSWER_DENY
                                        : SoulServices.PROTECTION_ANSWER_MIXED);
        return SoulCore.STATUS_OK;
    }

    @SuppressWarnings("unused")
    private static int noWait(int plugin, MemorySegment call) {
        MemorySegment c = call.reinterpret(SoulInterop.NoWaitCall.SIZE);
        noWait = true;
        try {
            Linker.nativeLinker()
                    .downcallHandle(c.get(ADDRESS, SoulInterop.NoWaitCall.run), SoulInterop.Fn.NoWaitFn)
                    .invokeExact(c.get(ADDRESS, SoulInterop.NoWaitCall.user));
        } catch (Throwable t) {
            throw new AssertionError(t);
        } finally {
            noWait = false;
        }
        return SoulCore.STATUS_OK;
    }

    @SuppressWarnings("unused")
    private static int mustNotWait(int plugin, MemorySegment out) {
        out.reinterpret(4).set(JAVA_INT, 0, noWait ? 1 : 0);
        return SoulCore.STATUS_OK;
    }

    @SuppressWarnings("unused")
    private static int kindOf(int plugin, MemorySegment name, MemorySegment out) {
        out.reinterpret(4).set(JAVA_INT, 0, 7);
        return SoulCore.STATUS_OK;
    }

    @SuppressWarnings("unused")
    private static int subscribe(int plugin, MemorySegment spec, MemorySegment out) {
        heardKind = spec.reinterpret(SoulEvents.SubscribeSpec.SIZE).get(JAVA_INT, SoulEvents.SubscribeSpec.kind);
        out.reinterpret(8).set(JAVA_LONG, 0, 1);
        return SoulCore.STATUS_OK;
    }

    /**
     * Puts a function into a table. The generated classes name no offsets of functions, they are in their
     * {@code Native.link} calls; a stale one here ends the test.
     */
    private static void put(MemorySegment table, long offset, MemorySegment function) {
        // abi-literal: this test's host makes the tables, the bindings have no constants for their functions
        table.set(ADDRESS, offset, function);
    }

    private static void host() {
        FunctionDescriptor two = FunctionDescriptor.of(JAVA_INT, JAVA_INT, ADDRESS);
        FunctionDescriptor three = FunctionDescriptor.of(JAVA_INT, JAVA_INT, ADDRESS, ADDRESS);
        services = table(200);
        put(services, 152, stub("register", two));
        put(services, 168, stub("may", three));
        put(
                services,
                192,
                stub("mayArea", FunctionDescriptor.of(JAVA_INT, JAVA_INT, ADDRESS, SoulCore.Items.LAYOUT, ADDRESS)));
        interop = table(80);
        put(interop, 64, stub("noWait", two));
        put(interop, 72, stub("mustNotWait", two));
        hosting = table(8);
        events = table(32);
        put(events, 8, stub("subscribe", three));
        put(events, 24, stub("kindOf", FunctionDescriptor.of(JAVA_INT, JAVA_INT, SoulCore.Str.LAYOUT, ADDRESS)));
        MemorySegment root = table(SoulCore.HostRoot.SIZE);
        root.set(
                ADDRESS,
                SoulCore.HostRoot.interface_,
                stub(
                        "find",
                        FunctionDescriptor.of(
                                ADDRESS, JAVA_INT, SoulCore.Str.LAYOUT, JAVA_SHORT, JAVA_SHORT, ADDRESS)));
        root.set(
                ADDRESS,
                SoulCore.HostRoot.log,
                stub("log", FunctionDescriptor.ofVoid(JAVA_INT, JAVA_INT, SoulCore.Str.LAYOUT)));
        root.set(ADDRESS, SoulCore.HostRoot.last_error, stub("lastError", FunctionDescriptor.of(JAVA_INT, ADDRESS)));
        Native.host = root;
    }

    // ----- The questions

    private static Code failure(Runnable ask) {
        try {
            ask.run();
            return null;
        } catch (PluginCallException e) {
            return e.code();
        }
    }

    private static Plugin plugin(String name) {
        return (Plugin) Proxy.newProxyInstance(
                SelfTestProtection.class.getClassLoader(),
                new Class<?>[] {Plugin.class},
                (proxy, method, a) -> method.getName().equals("getName")
                        ? name
                        : method.getReturnType() == boolean.class
                                ? (Object) method.getName().equals("isEnabled")
                                : null);
    }

    public static void main(String[] args) throws Throwable {
        Layer.server = Impl.create(org.bukkit.craftbukkit.CraftServerBase.class);
        org.bukkit.Bukkit.setServer(Layer.server);
        Layer.server.init(new File("."));
        Api.publishWorlds(new long[] {0L});
        VWorld world = (VWorld) VWorld.NEW.invokeExact(0L, "minecraft:overworld", "world");
        Layer.server.worlds = List.of(world);
        var keys = Api.class.getDeclaredField("KEYS");
        keys.setAccessible(true);
        @SuppressWarnings("unchecked")
        var known = (Map<String, Integer>) keys.get(null);
        known.put("minecraft:cow", COW_KEY);
        // The way back, for the provider: this host has no names of keys and block states.
        var remember = Api.class.getDeclaredMethod("remember", int.class, String.class);
        remember.setAccessible(true);
        remember.invoke(null, COW_KEY, "minecraft:cow");
        var states = Materials.class.getDeclaredField("BY_STATE");
        states.setAccessible(true);
        ((Material[]) states.get(null))[CHEST_STATE] = Material.CHEST;
        host();

        // By reflection: what a provider is told may grow.
        var provider = (NativeServices.Protection) Proxy.newProxyInstance(
                SelfTestProtection.class.getClassLoader(),
                new Class<?>[] {NativeServices.Protection.class},
                (proxy, method, a) -> {
                    int x = (int) a[3];
                    toldBlock = a[7];
                    toldType = a[8];
                    if (x == FAILING) {
                        throw new IllegalStateException("the regions are broken");
                    }
                    if (x == NEEDS_WORLD) {
                        NativeServices.entity(world, COW);
                    }
                    return x == REFUSED ? SoulServices.PROTECTION_ANSWER_DENY : SoulServices.PROTECTION_ANSWER_ABSTAIN;
                });
        check(NativeServices.provideProtection(provider, 2), "protection: a Java plugin protects");

        PluginApis apis = PluginApis.of(plugin("Cutter"));
        Protection protection = apis.protection();
        check(protection.available(), "protection: the server can ask");
        // A thread of the plugin's own; main threads run a callback.
        questions(protection, world, "another thread");
        check(
                failure(() -> protection.may(PLAYER, Action.BREAK, new Location(world, NEEDS_WORLD, 0, 0)))
                        == Code.BUSY,
                "protection: off the main thread no provider waits for a world, the question ends with BUSY");
        Ctx.loading(true);
        check(
                failure(() -> protection.may(PLAYER, Action.BREAK, new Location(world, 1, 0, 0))) == Code.WRONG_PHASE,
                "protection: refused while the plugins load");
        Ctx.loading(false);
        Ctx.set(ARENA.allocate(8));
        try {
            questions(protection, world, "the main thread");
        } finally {
            Ctx.set(MemorySegment.NULL);
        }
        events(apis);
    }

    private static void questions(Protection protection, VWorld world, String where) throws Throwable {
        check(
                protection.may(PLAYER, Action.BREAK, new Location(world, 1.7, 64, -1.5))
                        && asked.get(JAVA_INT, SoulServices.ProtectionQuery.action)
                                == SoulServices.PROTECTION_ACTION_BREAK
                        && asked.get(JAVA_LONG, SoulServices.ProtectionQuery.player) == 1
                        && asked.get(JAVA_INT, SoulServices.ProtectionQuery.pos) == 1
                        && asked.get(JAVA_INT, SoulServices.ProtectionQuery.pos + SoulCore.BlockPos.y) == 64
                        && asked.get(JAVA_INT, SoulServices.ProtectionQuery.pos + SoulCore.BlockPos.z) == -2
                        && asked.get(JAVA_INT, SoulServices.ProtectionQuery.state) == SoulCore.BLOCK_STATE_NONE
                        && asked.get(JAVA_INT, SoulServices.ProtectionQuery.entity_type) == 0,
                "protection: allowed, on " + where);
        check(
                !protection.may(PLAYER, Action.PLACE, new Location(world, REFUSED, 64, 0)),
                "protection: refused, on " + where);
        check(
                !protection.may(null, Action.ENTER, new Location(world, FAILING, 64, 0)),
                "protection: a provider that fails refuses, on " + where);

        VBlockData chest =
                (VBlockData) Impl.constructor(VBlockData.class, int.class).invoke(CHEST_STATE);
        check(
                protection.may(PLAYER, Action.INTERACT, new Location(world, 1, 64, 0), chest)
                        && asked.get(JAVA_INT, SoulServices.ProtectionQuery.state) == CHEST_STATE
                        && toldBlock == Material.CHEST
                        && toldType == null,
                "protection: the question names the block, on " + where);
        check(
                protection.may(PLAYER, Action.DAMAGE, new Location(world, 1, 64, 0), EntityType.COW, COW)
                        && asked.get(JAVA_INT, SoulServices.ProtectionQuery.entity_type) == COW_KEY
                        && asked.get(JAVA_LONG, SoulServices.ProtectionQuery.target) == 3
                        && toldBlock == null
                        && toldType == EntityType.COW,
                "protection: the question names the entity, on " + where);

        // Corners in any order: x 1 to 5, 60 blocks, 12 of them refused and 12 the provider fails at.
        Protection.Area area = protection.mayArea(
                PLAYER, AreaAction.EDIT, new Location(world, 5, 11, -3), new Location(world, 1, 9, 0));
        boolean same = area.size() == 60 && area.refusedCount() == 24 && !area.allowed();
        for (int y = 9; y <= 11; y++) {
            for (int z = -3; z <= 0; z++) {
                for (int x = 1; x <= 5; x++) {
                    same &= area.allows(x, y, z) == (x != REFUSED && x != FAILING);
                }
            }
        }
        check(
                same && !area.allows(0, 9, 0) && !area.allows(6, 9, 0),
                "protection: an area with some refused blocks, on " + where);
        check(
                protection
                        .mayArea(PLAYER, AreaAction.BREAK, new Location(world, 8, 0, 0), new Location(world, 9, 40, 0))
                        .allowed(),
                "protection: an allowed area, on " + where);
        Protection.Area none = protection.mayArea(
                PLAYER, AreaAction.BREAK, new Location(world, REFUSED, 0, 0), new Location(world, REFUSED, 69, 0));
        check(
                none.refusedCount() == 70 && !none.allows(REFUSED, 69, 0),
                "protection: an area that is refused, on " + where);
        check(
                failure(() -> protection.mayArea(
                                PLAYER,
                                AreaAction.EDIT,
                                new Location(world, 0, 0, 0),
                                new Location(world, 999, 99, 99)))
                        == Code.LIMIT,
                "protection: a box that is too large has no answer, on " + where);
    }

    // ----- Events without fields

    private static boolean publish(byte[] data) throws Exception {
        MemorySegment e = ARENA.allocate(SoulEvents.CustomEvent.SIZE, 8);
        MemorySegment source = ARENA.allocateFrom("shop");
        e.set(ADDRESS, SoulEvents.CustomEvent.source + SoulCore.Str.ptr, source);
        e.set(JAVA_LONG, SoulEvents.CustomEvent.source + SoulCore.Str.len, 4);
        e.set(ADDRESS, SoulEvents.CustomEvent.data + SoulCore.Bytes.ptr, ARENA.allocateFrom(JAVA_BYTE, data));
        e.set(JAVA_LONG, SoulEvents.CustomEvent.data + SoulCore.Bytes.len, data.length);
        var event = PluginCalls.class.getDeclaredMethod(
                "event", MemorySegment.class, MemorySegment.class, MemorySegment.class);
        event.setAccessible(true);
        event.invoke(null, MemorySegment.ofAddress(heardKind), MemorySegment.NULL, e);
        return e.get(JAVA_INT, SoulEvents.CustomEvent.header + SoulCore.EventHeader.cancelled) != 0;
    }

    private static void events(PluginApis apis) throws Exception {
        String[] heard = new String[2];
        apis.on("shop:sold", event -> {
            heard[0] = new String(event.bytes(), StandardCharsets.UTF_8);
            event.setCancelled(true);
            heard[1] = failure(event::data) == Code.INVALID_ARGUMENT
                    ? "no fields"
                    : event.data().text("item");
        });
        check(
                publish("sold!".getBytes(StandardCharsets.UTF_8))
                        && heard[0].equals("sold!")
                        && heard[1].equals("no fields"),
                "plugin events: a listener reads an event without fields as bytes");
        // {"item": "egg"}
        check(
                publish(java.util.HexFormat.of().parseHex("a1646974656d63656767")) && heard[1].equals("egg"),
                "plugin events: fields as before");
    }
}

// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.*;

import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.invoke.MethodHandle;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BiFunction;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Player;
import org.openbukkit.abi.SoulCore;
import org.openbukkit.abi.SoulEntities;
import org.openbukkit.abi.SoulInterop;
import org.openbukkit.abi.SoulServices;
import org.openbukkit.jvm.Native;

/**
 * The server's standard contracts between plugins ({@code soulshale.services}) for the layer's
 * adapters ({@code compat/vault}, {@code compat/placeholderapi}, {@code compat/worldguard}): the
 * layer provides what Paper plugins offer (Vault economies and groups, PlaceholderAPI expansions,
 * WorldGuard regions) to native plugins, and asks the native providers for Paper plugins. The
 * adapters see only Java types; the calls into the host and its upcalls are all here. Providers
 * are asked from any thread. Without {@code soulshale.services} on the server every provide call
 * does nothing and every query finds no provider.
 */
public final class NativeServices {
    private NativeServices() {}

    /** {@code protection_area_register}. */
    private static final int SERVICES_WITH_AREAS = 2;

    /** Whether the server has the standard contracts. */
    public static boolean available() {
        return SoulServices.available();
    }

    /**
     * Starts ({@code enable}) or stops the bridge of a plugin's adapter ({@link
     * VPluginClassLoader#bridge}): its static {@code enable(Plugin)} or {@code disable(Plugin)}.
     * Plugins without one, and servers without the standard contracts, have nothing to start.
     */
    static void bridge(org.bukkit.plugin.Plugin plugin, boolean enable) {
        if (!available() || !(plugin.getClass().getClassLoader() instanceof VPluginClassLoader loader)) {
            return;
        }
        String name = loader.bridge();
        if (name == null) {
            return;
        }
        try {
            Class.forName(name, true, loader)
                    .getMethod(enable ? "enable" : "disable", org.bukkit.plugin.Plugin.class)
                    .invoke(null, plugin);
        } catch (Throwable t) {
            Native.log(
                    SoulCore.LOG_LEVEL_WARN,
                    "The bridge of " + plugin.getName() + " to native plugins failed: " + Native.trace(t));
        }
    }

    /** Bukkit's {@code ServicePriority} ordinal (Lowest 0 to Highest 4) as the native priority: the same order. */
    public static int priority(int ordinal) {
        return Math.clamp(ordinal, SoulServices.SERVICE_PRIORITY_LOWEST, SoulServices.SERVICE_PRIORITY_HIGHEST);
    }

    /**
     * The priority of the first provider of {@code contract} ({@code SoulServices.contract}) that
     * is not the layer's own (of {@code namespace} for placeholders, null: any); -1 without one.
     */
    public static int foreignPriority(int contract, String namespace) {
        if (!available()) {
            return -1;
        }
        int[] found = {-1};
        Native.forEach(out -> SoulServices.providers(Native.plugin, contract, out), p -> {
            String plugin = Native.string(p.asSlice(SoulServices.ServiceProvider.plugin, SoulCore.Str.SIZE));
            String name = Native.string(p.asSlice(SoulServices.ServiceProvider.name, SoulCore.Str.SIZE));
            if (found[0] < 0 && !plugin.equals(Native.ID) && (namespace == null || name.equals(namespace))) {
                found[0] = p.get(JAVA_INT, SoulServices.ServiceProvider.priority);
            }
        });
        return found[0];
    }

    /** The placeholder namespaces native plugins provide (not the layer's own). */
    public static List<String> foreignNamespaces() {
        List<String> out = new ArrayList<>();
        if (!available()) {
            return out;
        }
        Native.forEach(out2 -> SoulServices.providers(Native.plugin, SoulServices.CONTRACT_PLACEHOLDERS, out2), p -> {
            String plugin = Native.string(p.asSlice(SoulServices.ServiceProvider.plugin, SoulCore.Str.SIZE));
            String name = Native.string(p.asSlice(SoulServices.ServiceProvider.name, SoulCore.Str.SIZE));
            if (!plugin.equals(Native.ID) && !out.contains(name)) {
                out.add(name);
            }
        });
        return out;
    }

    // ----- Writing results into the host's sinks

    private static final MethodHandle SINK_WRITE = Linker.nativeLinker().downcallHandle(SoulCore.BYTE_SINK_WRITE);
    private static final MethodHandle LIST_PUSH = Linker.nativeLinker().downcallHandle(SoulCore.ListSink.PUSH);

    /** Writes {@code text} into the host's {@code ByteSink} at {@code sink}. */
    private static void write(MemorySegment sink, String text) throws Throwable {
        write(sink, text.getBytes(StandardCharsets.UTF_8));
    }

    /** Writes {@code bytes} into the host's {@code ByteSink} at {@code sink}. */
    static void write(MemorySegment sink, byte[] bytes) throws Throwable {
        MemorySegment rec = sink.reinterpret(SoulCore.ByteSink.SIZE);
        var s = Native.scratchKept();
        MemorySegment data = s.alloc(Math.max(1, bytes.length));
        MemorySegment.copy(bytes, 0, data, JAVA_BYTE, 0, bytes.length);
        MemorySegment view = s.alloc(SoulCore.Bytes.SIZE);
        view.set(ADDRESS, SoulCore.Bytes.ptr, data);
        view.set(JAVA_LONG, SoulCore.Bytes.len, bytes.length);
        SINK_WRITE.invokeExact(
                rec.get(ADDRESS, SoulCore.ByteSink.write), rec.get(ADDRESS, SoulCore.ByteSink.state), view);
    }

    /** Pushes {@code names} into the host's {@code ListSink<Str>} at {@code sink}. */
    private static void push(MemorySegment sink, List<String> names) throws Throwable {
        MemorySegment rec = sink.reinterpret(SoulCore.ListSink.SIZE);
        MemorySegment fn = rec.get(ADDRESS, SoulCore.ListSink.push);
        MemorySegment state = rec.get(ADDRESS, SoulCore.ListSink.state);
        var s = Native.scratchKept();
        for (String name : names) {
            MemorySegment str = s.str(name == null ? "" : name);
            LIST_PUSH.invokeExact(fn, state, str);
        }
    }

    private static UUID optionalUuid(MemorySegment ptr) {
        return ptr.equals(MemorySegment.NULL) ? null : Native.uuid(ptr.reinterpret(SoulCore.Uuid.SIZE));
    }

    private static UUID nonZero(UUID id) {
        return id.getMostSignificantBits() == 0 && id.getLeastSignificantBits() == 0 ? null : id;
    }

    private static int failed(String what, Throwable t) {
        RepeatedErrors.log(SoulCore.LOG_LEVEL_WARN, what + " failed", t);
        return SoulCore.STATUS_ERROR;
    }

    // ----- Placeholders

    private static final Map<Long, String> NAMESPACES = new ConcurrentHashMap<>();
    private static final Map<String, BiFunction<UUID, String, String>> RESOLVERS = new ConcurrentHashMap<>();
    private static final AtomicLong NEXT = new AtomicLong(1);

    /**
     * Provides a placeholder namespace to native plugins: {@code resolve(player, params)} answers
     * the value, null for an unknown placeholder. Replaces the layer's earlier one of the name.
     */
    public static boolean provideNamespace(String namespace, int priority, BiFunction<UUID, String, String> resolve) {
        if (!available()) {
            return false;
        }
        String key = namespace.toLowerCase(java.util.Locale.ROOT);
        RESOLVERS.put(key, resolve);
        long id = NEXT.getAndIncrement();
        NAMESPACES.put(id, key);
        var s = Native.scratch();
        MemorySegment spec = s.alloc(SoulServices.PlaceholderSpec.SIZE);
        spec.set(JAVA_INT, SoulServices.PlaceholderSpec.size, (int) SoulServices.PlaceholderSpec.SIZE);
        spec.set(JAVA_INT, SoulServices.PlaceholderSpec.priority, priority);
        MemorySegment.copy(s.str(key), 0, spec, SoulServices.PlaceholderSpec.namespace, SoulCore.Str.SIZE);
        spec.set(ADDRESS, SoulServices.PlaceholderSpec.user, MemorySegment.ofAddress(id));
        spec.set(
                ADDRESS,
                SoulServices.PlaceholderSpec.drop,
                Native.upcall(NativeServices.class, "dropNamespace", SoulCore.Fn.DropFn));
        spec.set(
                ADDRESS,
                SoulServices.PlaceholderSpec.resolve,
                Native.upcall(NativeServices.class, "resolve", SoulServices.Fn.PlaceholderFn));
        int status = SoulServices.placeholder_register(Native.plugin, spec);
        if (status != SoulCore.STATUS_OK) {
            NAMESPACES.remove(id);
            RESOLVERS.remove(key, resolve);
        }
        return status == SoulCore.STATUS_OK;
    }

    /** Withdraws the layer's provider of a namespace. */
    public static void withdrawNamespace(String namespace) {
        if (available()) {
            String key = namespace.toLowerCase(java.util.Locale.ROOT);
            SoulServices.placeholder_unregister(Native.plugin, Native.scratch().str(key));
            RESOLVERS.remove(key);
        }
    }

    @SuppressWarnings("unused")
    private static void dropNamespace(MemorySegment user) {
        NAMESPACES.remove(user.address());
    }

    @SuppressWarnings("unused")
    private static int resolve(MemorySegment user, MemorySegment player, MemorySegment params, MemorySegment out) {
        try {
            String key = NAMESPACES.get(user.address());
            BiFunction<UUID, String, String> f = key == null ? null : RESOLVERS.get(key);
            String value = f == null ? null : f.apply(optionalUuid(player), Native.string(params));
            if (value == null) {
                return SoulCore.STATUS_NOT_FOUND;
            }
            write(out, value);
            return SoulCore.STATUS_OK;
        } catch (Throwable t) {
            return failed("A placeholder", t);
        }
    }

    /** The value native plugins give a placeholder; null when none resolves it. */
    public static String placeholder(String namespace, String params, UUID player) {
        if (!available()) {
            return null;
        }
        var s = Native.scratch();
        MemorySegment ns = s.str(namespace);
        MemorySegment ps = s.str(params);
        MemorySegment who = player == null ? MemorySegment.NULL : s.uuid(player);
        return Native.readString(buf -> SoulServices.placeholder_value(Native.plugin, ns, ps, who, buf));
    }

    // ----- Economy

    /** A balance change's outcome: one of {@code SoulServices.economy_reason}, the balance afterwards (NaN: unknown). */
    public record Outcome(int reason, double balance) {
        public boolean done() {
            return reason == SoulServices.ECONOMY_REASON_SUCCESS;
        }
    }

    /** An economy the layer provides to native plugins (the default currency only). */
    public interface Economy {
        String name();

        int fractionalDigits();

        String currencyName(boolean plural);

        String format(double amount);

        boolean hasAccount(UUID account);

        boolean createAccount(UUID account);

        /** NaN without an account. */
        double balance(UUID account);

        Outcome deposit(UUID account, double amount);

        Outcome withdraw(UUID account, double amount);
    }

    private static volatile Economy economy;

    /** Provides an economy to native plugins; replaces the layer's earlier one. */
    public static boolean provideEconomy(Economy e, int priority) {
        if (!available()) {
            return false;
        }
        economy = e;
        var s = Native.scratch();
        MemorySegment spec = s.alloc(SoulServices.EconomySpec.SIZE);
        spec.set(JAVA_INT, SoulServices.EconomySpec.size, (int) SoulServices.EconomySpec.SIZE);
        spec.set(JAVA_INT, SoulServices.EconomySpec.priority, priority);
        spec.set(JAVA_INT, SoulServices.EconomySpec.fractional_digits, e.fractionalDigits());
        spec.set(ADDRESS, SoulServices.EconomySpec.user, MemorySegment.NULL);
        spec.set(ADDRESS, SoulServices.EconomySpec.drop, MemorySegment.NULL);
        spec.set(
                ADDRESS,
                SoulServices.EconomySpec.has_account,
                Native.upcall(NativeServices.class, "hasAccount", SoulServices.Fn.EconomyHasFn));
        spec.set(
                ADDRESS,
                SoulServices.EconomySpec.create_account,
                Native.upcall(NativeServices.class, "createAccount", SoulServices.Fn.EconomyCreateFn));
        spec.set(
                ADDRESS,
                SoulServices.EconomySpec.balance,
                Native.upcall(NativeServices.class, "balance", SoulServices.Fn.EconomyBalanceFn));
        spec.set(
                ADDRESS,
                SoulServices.EconomySpec.change,
                Native.upcall(NativeServices.class, "change", SoulServices.Fn.EconomyChangeFn));
        spec.set(
                ADDRESS,
                SoulServices.EconomySpec.text,
                Native.upcall(NativeServices.class, "text", SoulServices.Fn.EconomyTextFn));
        return SoulServices.economy_register(Native.plugin, spec) == SoulCore.STATUS_OK;
    }

    /** Withdraws the layer's economy. */
    public static void withdrawEconomy() {
        if (available() && economy != null) {
            SoulServices.economy_unregister(Native.plugin);
            economy = null;
        }
    }

    @SuppressWarnings("unused")
    private static int hasAccount(MemorySegment user, MemorySegment account, MemorySegment out) {
        try {
            Economy e = economy;
            if (e == null) {
                return SoulCore.STATUS_NOT_FOUND;
            }
            out.reinterpret(4).set(JAVA_INT, 0, e.hasAccount(Native.uuid(account)) ? 1 : 0);
            return SoulCore.STATUS_OK;
        } catch (Throwable t) {
            return failed("An economy call", t);
        }
    }

    @SuppressWarnings("unused")
    private static int createAccount(MemorySegment user, MemorySegment account) {
        try {
            Economy e = economy;
            return e != null && e.createAccount(Native.uuid(account)) ? SoulCore.STATUS_OK : SoulCore.STATUS_ERROR;
        } catch (Throwable t) {
            return failed("An economy call", t);
        }
    }

    @SuppressWarnings("unused")
    private static int balance(MemorySegment user, MemorySegment account, MemorySegment currency, MemorySegment out) {
        try {
            Economy e = economy;
            if (e == null || !Native.string(currency).isEmpty()) {
                return SoulCore.STATUS_NOT_FOUND;
            }
            double b = e.balance(Native.uuid(account));
            if (Double.isNaN(b)) {
                return SoulCore.STATUS_NOT_FOUND;
            }
            out.reinterpret(8).set(JAVA_DOUBLE, 0, b);
            return SoulCore.STATUS_OK;
        } catch (Throwable t) {
            return failed("An economy call", t);
        }
    }

    @SuppressWarnings("unused")
    private static int change(
            MemorySegment user,
            int kind,
            MemorySegment account,
            MemorySegment other,
            MemorySegment currency,
            double amount,
            MemorySegment result) {
        try {
            Economy e = economy;
            if (e == null || !Native.string(currency).isEmpty()) {
                return SoulCore.STATUS_NOT_FOUND;
            }
            UUID id = Native.uuid(account);
            Outcome o;
            if (kind == SoulServices.ECONOMY_CHANGE_DEPOSIT) {
                o = e.deposit(id, amount);
            } else if (kind == SoulServices.ECONOMY_CHANGE_WITHDRAW) {
                o = e.withdraw(id, amount);
            } else {
                // Vault has no transfer: the host withdraws and deposits.
                return SoulCore.STATUS_UNSUPPORTED;
            }
            MemorySegment r = result.reinterpret(SoulServices.EconomyResult.SIZE);
            r.set(JAVA_INT, SoulServices.EconomyResult.size, (int) SoulServices.EconomyResult.SIZE);
            r.set(JAVA_INT, SoulServices.EconomyResult.reason, o.reason());
            r.set(JAVA_DOUBLE, SoulServices.EconomyResult.balance, o.balance());
            return SoulCore.STATUS_OK;
        } catch (Throwable t) {
            return failed("An economy call", t);
        }
    }

    @SuppressWarnings("unused")
    private static int text(MemorySegment user, int kind, MemorySegment currency, double amount, MemorySegment out) {
        try {
            Economy e = economy;
            if (e == null) {
                return SoulCore.STATUS_NOT_FOUND;
            }
            String text = switch (kind) {
                case SoulServices.ECONOMY_TEXT_NAME -> e.name();
                case SoulServices.ECONOMY_TEXT_CURRENCY_SINGULAR -> e.currencyName(false);
                case SoulServices.ECONOMY_TEXT_CURRENCY_PLURAL -> e.currencyName(true);
                case SoulServices.ECONOMY_TEXT_FORMAT -> e.format(amount);
                default -> null;
            };
            if (text == null) {
                return SoulCore.STATUS_UNSUPPORTED;
            }
            write(out, text);
            return SoulCore.STATUS_OK;
        } catch (Throwable t) {
            return failed("An economy call", t);
        }
    }

    /** A text of the native economy ({@code SoulServices.economy_text}); null without one. */
    public static String economyText(int kind, double amount) {
        if (!available()) {
            return null;
        }
        MemorySegment none = Native.scratch().str("");
        return Native.readString(buf -> SoulServices.economy_text(Native.plugin, kind, none, amount, buf));
    }

    /** Digits after the decimal point of the native economy; -1: any or none. */
    public static int economyDigits() {
        if (!available()) {
            return -1;
        }
        MemorySegment out = Native.scratch().alloc(4);
        return SoulServices.economy_digits(Native.plugin, out) == SoulCore.STATUS_OK ? out.get(JAVA_INT, 0) : -1;
    }

    /** Whether the native economy has an account of {@code account}. */
    public static boolean hasAccount(UUID account) {
        if (!available()) {
            return false;
        }
        var s = Native.scratch();
        MemorySegment out = s.alloc(4);
        return SoulServices.economy_has_account(Native.plugin, s.uuid(account), out) == SoulCore.STATUS_OK
                && out.get(JAVA_INT, 0) != 0;
    }

    /** Creates an account in the native economy. */
    public static boolean createAccount(UUID account) {
        return available()
                && SoulServices.economy_create_account(
                                Native.plugin, Native.scratch().uuid(account))
                        == SoulCore.STATUS_OK;
    }

    /** The native economy's balance of {@code account}; NaN without one. */
    public static double balance(UUID account) {
        if (!available()) {
            return Double.NaN;
        }
        var s = Native.scratch();
        MemorySegment out = s.alloc(8);
        return SoulServices.economy_balance(Native.plugin, s.uuid(account), s.str(""), out) == SoulCore.STATUS_OK
                ? out.get(JAVA_DOUBLE, 0)
                : Double.NaN;
    }

    /** A balance change in the native economy ({@code SoulServices.economy_change}); null when it failed. */
    public static Outcome change(int kind, UUID account, UUID other, double amount) {
        if (!available()) {
            return null;
        }
        var s = Native.scratch();
        MemorySegment out = s.alloc(SoulServices.EconomyResult.SIZE);
        int status = SoulServices.economy_change(
                Native.plugin, kind, s.uuid(account), s.uuid(other), s.str(""), amount, out);
        if (status != SoulCore.STATUS_OK) {
            return null;
        }
        return new Outcome(
                out.get(JAVA_INT, SoulServices.EconomyResult.reason),
                out.get(JAVA_DOUBLE, SoulServices.EconomyResult.balance));
    }

    // ----- Groups

    /** Groups the layer provides to native plugins. */
    public interface Groups {
        /** The groups of {@code player}, primary first; with null every group. */
        List<String> groups(UUID player, String world);

        /** A value ({@code SoulServices.group_value}) of a player, or of {@code group} when {@code player} is null; null: none. */
        String value(UUID player, String group, String world, int kind, String key);
    }

    private static volatile Groups groups;

    /** Provides groups to native plugins; replaces the layer's earlier provider. */
    public static boolean provideGroups(Groups g, int priority) {
        if (!available()) {
            return false;
        }
        groups = g;
        MemorySegment spec = Native.scratch().alloc(SoulServices.GroupsSpec.SIZE);
        spec.set(JAVA_INT, SoulServices.GroupsSpec.size, (int) SoulServices.GroupsSpec.SIZE);
        spec.set(JAVA_INT, SoulServices.GroupsSpec.priority, priority);
        spec.set(ADDRESS, SoulServices.GroupsSpec.user, MemorySegment.NULL);
        spec.set(ADDRESS, SoulServices.GroupsSpec.drop, MemorySegment.NULL);
        spec.set(
                ADDRESS,
                SoulServices.GroupsSpec.list,
                Native.upcall(NativeServices.class, "groupList", SoulServices.Fn.GroupsListFn));
        spec.set(
                ADDRESS,
                SoulServices.GroupsSpec.value,
                Native.upcall(NativeServices.class, "groupValue", SoulServices.Fn.GroupsValueFn));
        return SoulServices.groups_register(Native.plugin, spec) == SoulCore.STATUS_OK;
    }

    /** Withdraws the layer's groups. */
    public static void withdrawGroups() {
        if (available() && groups != null) {
            SoulServices.groups_unregister(Native.plugin);
            groups = null;
        }
    }

    @SuppressWarnings("unused")
    private static int groupList(MemorySegment user, MemorySegment player, MemorySegment world, MemorySegment out) {
        try {
            Groups g = groups;
            List<String> names = g == null ? null : g.groups(optionalUuid(player), Native.string(world));
            if (names == null) {
                return SoulCore.STATUS_NOT_FOUND;
            }
            push(out, names);
            return SoulCore.STATUS_OK;
        } catch (Throwable t) {
            return failed("A groups call", t);
        }
    }

    @SuppressWarnings("unused")
    private static int groupValue(
            MemorySegment user,
            MemorySegment player,
            MemorySegment group,
            MemorySegment world,
            int kind,
            MemorySegment key,
            MemorySegment out) {
        try {
            Groups g = groups;
            String value = g == null
                    ? null
                    : g.value(
                            optionalUuid(player), Native.string(group), Native.string(world), kind, Native.string(key));
            if (value == null) {
                return SoulCore.STATUS_NOT_FOUND;
            }
            write(out, value);
            return SoulCore.STATUS_OK;
        } catch (Throwable t) {
            return failed("A groups call", t);
        }
    }

    /** The native groups of {@code player} (null: every group) in {@code world}; null without a provider. */
    public static List<String> groupsOf(UUID player, String world) {
        if (!available()) {
            return null;
        }
        var s = Native.scratch();
        MemorySegment who = player == null ? MemorySegment.NULL : s.uuid(player);
        MemorySegment w = s.str(world == null ? "" : world);
        return Native.strings(out -> SoulServices.groups_list(Native.plugin, who, w, out));
    }

    /** A native groups value ({@code SoulServices.group_value}); null when there is none. */
    public static String groupValue(UUID player, String group, String world, int kind, String key) {
        if (!available()) {
            return null;
        }
        var s = Native.scratch();
        MemorySegment who = player == null ? MemorySegment.NULL : s.uuid(player);
        MemorySegment g = s.str(group == null ? "" : group);
        MemorySegment w = s.str(world == null ? "" : world);
        MemorySegment k = s.str(key == null ? "" : key);
        return Native.readString(buf -> SoulServices.groups_value(Native.plugin, who, g, w, kind, k, buf));
    }

    // ----- Protection

    /** Protection the layer provides to native plugins. */
    public interface Protection {
        /**
         * One of {@code SoulServices.protection_answer} for {@code player} (null: none) doing
         * {@code action} ({@code SoulServices.protection_action}) at a block; {@code target} is the
         * entity that is hit or used, {@code block} the block that is used, broken or placed and
         * {@code type} the kind of the entity ({@code UNKNOWN}: one the API does not have), each null
         * when the asking plugin does not name it.
         */
        int check(
                UUID player,
                int action,
                World world,
                int x,
                int y,
                int z,
                UUID target,
                Material block,
                EntityType type);
    }

    /** Answers about whole boxes of the layer's {@link Protection}, asked instead of it for native plugins' edits. */
    public interface AreaProtection {
        /**
         * What {@code player} (null: none) may do ({@code PLACE} or {@code BREAK}) in the box, both corners
         * inclusive: {@code PROTECTION_ANSWER_DENY} for nowhere in it, {@code ABSTAIN} for no
         * objection, or {@code MIXED}. For {@code MIXED} the refused blocks are the bits of {@code
         * denied}, the lowest of the first word first, x before z before y; it is null when the caller
         * wants none. Asked from any thread, several at once, and never more lenient than {@link
         * Protection#check} for each block. A failure refuses the whole box.
         */
        int check(
                UUID player,
                int action,
                World world,
                int minX,
                int minY,
                int minZ,
                int maxX,
                int maxY,
                int maxZ,
                long[] denied);
    }

    private static volatile Protection protection;
    private static volatile AreaProtection areaProtection;

    /** Adds answers about whole boxes to {@link #provideProtection}; false on a server that asks for none. */
    public static boolean provideAreaProtection(AreaProtection p) {
        if (!available() || SoulServices.hostMinor() < SERVICES_WITH_AREAS) {
            return false;
        }
        areaProtection = p;
        MemorySegment spec = Native.scratch().alloc(SoulServices.ProtectionAreaSpec.SIZE);
        spec.fill((byte) 0);
        spec.set(JAVA_INT, SoulServices.ProtectionAreaSpec.size, (int) SoulServices.ProtectionAreaSpec.SIZE);
        spec.set(
                ADDRESS,
                SoulServices.ProtectionAreaSpec.check,
                Native.upcall(NativeServices.class, "checkArea", SoulServices.Fn.ProtectionAreaFn));
        return SoulServices.protection_area_register(Native.plugin, spec) == SoulCore.STATUS_OK;
    }

    /** Provides protection answers to native plugins; replaces the layer's earlier provider. */
    public static boolean provideProtection(Protection p, int priority) {
        if (!available()) {
            return false;
        }
        protection = p;
        MemorySegment spec = Native.scratch().alloc(SoulServices.ProtectionSpec.SIZE);
        spec.set(JAVA_INT, SoulServices.ProtectionSpec.size, (int) SoulServices.ProtectionSpec.SIZE);
        spec.set(JAVA_INT, SoulServices.ProtectionSpec.priority, priority);
        spec.set(ADDRESS, SoulServices.ProtectionSpec.user, MemorySegment.NULL);
        spec.set(ADDRESS, SoulServices.ProtectionSpec.drop, MemorySegment.NULL);
        spec.set(
                ADDRESS,
                SoulServices.ProtectionSpec.check,
                Native.upcall(NativeServices.class, "check", SoulServices.Fn.ProtectionFn));
        return SoulServices.protection_register(Native.plugin, spec) == SoulCore.STATUS_OK;
    }

    /**
     * Where an online player is for a protection answer, as of the end of its world's last tick: the
     * question may come in the middle of another plugin's callback, where no entity can be read.
     */
    public static Location location(Player player) {
        Location at = new Location(null, 0, 0, 0);
        return player instanceof VPlayerProps p && p.lastPublishedLocation(at, false) ? at : player.getLocation();
    }

    /**
     * The entity a protection question is about, for its type and what plugins noted on it; null when
     * it is unknown or cannot be read now. The question may come in the middle of another plugin's
     * callback, whose context reads nothing meanwhile: this thread's own context asks the server then.
     * That may wait for the entity's world, so a question that must not wait ends here.
     */
    public static Entity entity(World world, UUID id) {
        Player player = Layer.server.players.get(id);
        if (player != null) {
            return player;
        }
        Entity npc = Npcs.facade(id);
        if (npc != null) {
            return npc;
        }
        if (!Ctx.mine() && PluginCalls.mustNotWait()) {
            throw new MustNotWait();
        }
        var s = Native.scratch();
        MemorySegment entity = s.uuid(id);
        MemorySegment kind = s.alloc(4);
        if (SoulEntities.kind(Ctx.current(), entity, kind) != SoulCore.STATUS_OK
                && SoulEntities.kind(Ctx.outside(), entity, kind) != SoulCore.STATUS_OK) {
            return null;
        }
        String name = Api.keyName(kind.get(JAVA_INT, 0));
        EntityType type = name == null ? null : VEntity.typeOf(name);
        return type == null ? null : VEntity.create((VWorld) world, id, type);
    }

    /** The answer needs a world this thread must not wait for. */
    private static final class MustNotWait extends RuntimeException {
        private static final long serialVersionUID = 1;

        MustNotWait() {
            super("the answer needs a world this thread must not wait for", null, false, false);
        }
    }

    /** Withdraws the layer's protection. */
    public static void withdrawProtection() {
        if (available() && protection != null) {
            SoulServices.protection_unregister(Native.plugin);
            protection = null;
            areaProtection = null;
        }
    }

    @SuppressWarnings("unused")
    private static int checkArea(MemorySegment user, MemorySegment query, MemorySegment answer) {
        try {
            AreaProtection p = areaProtection;
            MemorySegment q = query.reinterpret(SoulServices.ProtectionAreaQuery.SIZE);
            MemorySegment out = answer.reinterpret(SoulServices.ProtectionAreaAnswer.SIZE);
            World world = Layer.server.world(Native.index(Native.handle(q, SoulServices.ProtectionAreaQuery.world)));
            int said = SoulServices.PROTECTION_ANSWER_ABSTAIN;
            if (p != null && world != null) {
                long words = out.get(JAVA_LONG, SoulServices.ProtectionAreaAnswer.deny + SoulCore.Items.len);
                long[] denied = words == 0 ? null : new long[(int) words];
                long min = SoulServices.ProtectionAreaQuery.area + SoulCore.BlockBox.min;
                long max = SoulServices.ProtectionAreaQuery.area + SoulCore.BlockBox.max;
                said = p.check(
                        nonZero(Native.uuid(q.asSlice(SoulServices.ProtectionAreaQuery.player, SoulCore.Uuid.SIZE))),
                        q.get(JAVA_INT, SoulServices.ProtectionAreaQuery.action),
                        world,
                        q.get(JAVA_INT, min + SoulCore.BlockPos.x),
                        q.get(JAVA_INT, min + SoulCore.BlockPos.y),
                        q.get(JAVA_INT, min + SoulCore.BlockPos.z),
                        q.get(JAVA_INT, max + SoulCore.BlockPos.x),
                        q.get(JAVA_INT, max + SoulCore.BlockPos.y),
                        q.get(JAVA_INT, max + SoulCore.BlockPos.z),
                        denied);
                if (denied != null && said == SoulServices.PROTECTION_ANSWER_MIXED) {
                    MemorySegment.copy(
                            denied,
                            0,
                            out.get(ADDRESS, SoulServices.ProtectionAreaAnswer.deny + SoulCore.Items.ptr)
                                    .reinterpret(words * Long.BYTES),
                            JAVA_LONG,
                            0,
                            denied.length);
                }
            }
            out.set(JAVA_INT, SoulServices.ProtectionAreaAnswer.answer, said);
            return SoulCore.STATUS_OK;
        } catch (Throwable t) {
            return failed("A protection check of an area", t);
        }
    }

    @SuppressWarnings("unused")
    private static int check(MemorySegment user, MemorySegment query, MemorySegment out) {
        try {
            Protection p = protection;
            MemorySegment q = query.reinterpret(SoulServices.ProtectionQuery.SIZE);
            World world = Layer.server.world(Native.index(Native.handle(q, SoulServices.ProtectionQuery.world)));
            int answer = SoulServices.PROTECTION_ANSWER_ABSTAIN;
            if (p != null && world != null) {
                long pos = SoulServices.ProtectionQuery.pos;
                // a host before services 1.3 passes a shorter record
                boolean named = q.get(JAVA_INT, SoulServices.ProtectionQuery.size) >= SoulServices.ProtectionQuery.SIZE;
                int state = named ? q.get(JAVA_INT, SoulServices.ProtectionQuery.state) : SoulCore.BLOCK_STATE_NONE;
                int type = named ? q.get(JAVA_INT, SoulServices.ProtectionQuery.entity_type) : 0;
                answer = p.check(
                        nonZero(Native.uuid(q.asSlice(SoulServices.ProtectionQuery.player, SoulCore.Uuid.SIZE))),
                        q.get(JAVA_INT, SoulServices.ProtectionQuery.action),
                        world,
                        q.get(JAVA_INT, pos + SoulCore.BlockPos.x),
                        q.get(JAVA_INT, pos + SoulCore.BlockPos.y),
                        q.get(JAVA_INT, pos + SoulCore.BlockPos.z),
                        nonZero(Native.uuid(q.asSlice(SoulServices.ProtectionQuery.target, SoulCore.Uuid.SIZE))),
                        state == SoulCore.BLOCK_STATE_NONE ? null : Materials.of(state),
                        type == 0 ? null : VEntityBase.typeOfKind(type));
            }
            out.reinterpret(4).set(JAVA_INT, 0, answer);
            return SoulCore.STATUS_OK;
        } catch (MustNotWait e) {
            return SoulInterop.INTEROP_STATUS_BUSY;
        } catch (Throwable t) {
            return failed("A protection check", t);
        }
    }
}

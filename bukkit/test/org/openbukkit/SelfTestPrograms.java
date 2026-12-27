// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;
import static java.lang.foreign.ValueLayout.JAVA_SHORT;

import java.io.File;
import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.ConsoleCommandSender;
import org.bukkit.command.RemoteConsoleCommandSender;
import org.bukkit.entity.Player;
import org.bukkit.permissions.Permission;
import org.bukkit.permissions.PermissionDefault;
import org.bukkit.plugin.Plugin;
import org.openbukkit.abi.SoulCommands;
import org.openbukkit.abi.SoulCommands.Sender;
import org.openbukkit.abi.SoulCore;
import org.openbukkit.jvm.Native;

/**
 * The sender of a program ({@link VProgram}) against a small host in this class: its name, output
 * and rights, and that no way makes it the console. In a JVM of its own (scripts/self-test.sh), as
 * the interfaces are looked up once.
 */
public final class SelfTestPrograms {
    private SelfTestPrograms() {}

    private static final long ID = (1L << 62) + 5;
    private static final Arena ARENA = Arena.global();

    private static MemorySegment commands;
    /** What the program's plugin allows and denies; the rest is left to the defaults. */
    private static final Set<String> ALLOWED = Collections.synchronizedSet(new HashSet<>());

    private static final Set<String> DENIED = Collections.synchronizedSet(new HashSet<>());
    private static final Map<String, Integer> DEFAULTS = Collections.synchronizedMap(new HashMap<>());
    private static volatile boolean operator;
    private static volatile boolean closed;
    /** The line has no room for another hold. */
    private static volatile boolean full;

    private static final List<String> OUTPUT = Collections.synchronizedList(new ArrayList<>());
    private static final List<String> RUN = Collections.synchronizedList(new ArrayList<>());
    private static volatile int holds;

    private static void check(boolean ok, String what) {
        if (!ok) {
            throw new AssertionError(what);
        }
        System.out.println("ok: " + what);
    }

    // ----- The host

    @SuppressWarnings("unused")
    private static MemorySegment find(int plugin, MemorySegment name, short major, short minor, MemorySegment found) {
        if (!Native.string(name).equals(SoulCommands.NAME)) {
            return MemorySegment.NULL;
        }
        found.reinterpret(2).set(JAVA_SHORT, 0, (short) SoulCommands.MINOR);
        return commands;
    }

    @SuppressWarnings("unused")
    private static int lastError(MemorySegment out) {
        return SoulCore.STATUS_ERROR;
    }

    @SuppressWarnings("unused")
    private static void log(int plugin, int level, MemorySegment text) {}

    @SuppressWarnings("unused")
    private static int register(int plugin, MemorySegment node, int fallback) {
        DEFAULTS.put(Native.string(node), fallback);
        return SoulCore.STATUS_OK;
    }

    @SuppressWarnings("unused")
    private static int run(
            MemorySegment ctx, MemorySegment world, MemorySegment from, MemorySegment line, MemorySegment out) {
        MemorySegment s = from.reinterpret(Sender.SIZE);
        RUN.add(s.get(JAVA_INT, Sender.kind) + " " + s.get(JAVA_LONG, Sender.answer) + " " + Native.string(line));
        out.reinterpret(SoulCommands.CommandResult.SIZE).fill((byte) 0);
        return SoulCore.STATUS_OK;
    }

    @SuppressWarnings("unused")
    private static int answer(int plugin, long id, MemorySegment text) {
        if (closed || id != ID) {
            return SoulCore.STATUS_NOT_FOUND;
        }
        OUTPUT.add(Native.string(text));
        return SoulCore.STATUS_OK;
    }

    @SuppressWarnings("unused")
    private static int hold(int plugin, long id, MemorySegment out) {
        if (closed || full) {
            return closed ? SoulCore.STATUS_NOT_FOUND : SoulCore.STATUS_LIMIT;
        }
        holds++;
        out.reinterpret(8).set(JAVA_LONG, 0, 9);
        return SoulCore.STATUS_OK;
    }

    @SuppressWarnings("unused")
    private static int release(int plugin, long hold) {
        holds--;
        return SoulCore.STATUS_OK;
    }

    @SuppressWarnings("unused")
    private static int name(int plugin, long id, MemorySegment out) {
        if (closed || id != ID) {
            return SoulCore.STATUS_NOT_FOUND;
        }
        byte[] name = "Agent".getBytes(StandardCharsets.UTF_8);
        MemorySegment buf = out.reinterpret(SoulCore.StrBuf.SIZE);
        MemorySegment.copy(
                name,
                0,
                buf.get(ADDRESS, SoulCore.StrBuf.ptr).reinterpret(name.length),
                ValueLayout.JAVA_BYTE,
                0,
                name.length);
        buf.set(JAVA_LONG, SoulCore.StrBuf.len, name.length);
        return SoulCore.STATUS_OK;
    }

    /** The server's rule: the program's plugin first, then the default of the node. */
    @SuppressWarnings("unused")
    private static int has(int plugin, long id, MemorySegment node, MemorySegment out) {
        if (closed || id != ID) {
            return SoulCore.STATUS_NOT_FOUND;
        }
        String n = Native.string(node);
        int fallback = DEFAULTS.getOrDefault(n, SoulCommands.PERMISSION_DEFAULT_OP);
        boolean has = ALLOWED.contains(n)
                || !DENIED.contains(n)
                        && (fallback == SoulCommands.PERMISSION_DEFAULT_TRUE
                                || fallback == SoulCommands.PERMISSION_DEFAULT_OP && operator
                                || fallback == SoulCommands.PERMISSION_DEFAULT_NOT_OP && !operator);
        out.reinterpret(4).set(JAVA_INT, 0, has ? 1 : 0);
        return SoulCore.STATUS_OK;
    }

    private static void put(MemorySegment table, long offset, String method, FunctionDescriptor type) {
        // abi-literal: this test's host makes the tables, the bindings have no constants for their functions
        table.set(ADDRESS, offset, Native.upcall(SelfTestPrograms.class, method, type));
    }

    private static MemorySegment table(long size) {
        MemorySegment t = ARENA.allocate(size, 8);
        t.set(JAVA_INT, 0, (int) size);
        return t;
    }

    private static void host() {
        var str = SoulCore.Str.LAYOUT;
        commands = table(208);
        put(commands, 32, "register", FunctionDescriptor.of(JAVA_INT, JAVA_INT, str, JAVA_INT));
        put(
                commands,
                48,
                "run",
                FunctionDescriptor.of(JAVA_INT, ADDRESS, SoulCore.WorldHandle.LAYOUT, ADDRESS, str, ADDRESS));
        put(commands, 112, "answer", FunctionDescriptor.of(JAVA_INT, JAVA_INT, JAVA_LONG, str));
        put(commands, 120, "hold", FunctionDescriptor.of(JAVA_INT, JAVA_INT, JAVA_LONG, ADDRESS));
        put(commands, 128, "release", FunctionDescriptor.of(JAVA_INT, JAVA_INT, JAVA_LONG));
        put(commands, 192, "name", FunctionDescriptor.of(JAVA_INT, JAVA_INT, JAVA_LONG, ADDRESS));
        put(commands, 200, "has", FunctionDescriptor.of(JAVA_INT, JAVA_INT, JAVA_LONG, str, ADDRESS));
        MemorySegment root = table(SoulCore.HostRoot.SIZE);
        put(
                root,
                SoulCore.HostRoot.interface_,
                "find",
                FunctionDescriptor.of(ADDRESS, JAVA_INT, str, JAVA_SHORT, JAVA_SHORT, ADDRESS));
        put(root, SoulCore.HostRoot.log, "log", FunctionDescriptor.ofVoid(JAVA_INT, JAVA_INT, str));
        put(root, SoulCore.HostRoot.last_error, "lastError", FunctionDescriptor.of(JAVA_INT, ADDRESS));
        Native.host = root;
    }

    // ----- The checks

    private static CommandSender sender(long id) {
        MemorySegment rec = ARENA.allocate(Sender.LAYOUT);
        rec.set(JAVA_INT, Sender.size, (int) Sender.SIZE);
        rec.set(JAVA_INT, Sender.kind, SoulCommands.SENDER_PROGRAM);
        rec.set(JAVA_LONG, Sender.answer, id);
        return Commands.sender(rec);
    }

    public static void main(String[] args) throws Throwable {
        Layer.server = Impl.create(org.bukkit.craftbukkit.CraftServerBase.class);
        org.bukkit.Bukkit.setServer(Layer.server);
        Layer.server.init(new File("."));
        Api.publishWorlds(new long[] {0L});
        host();

        check(sender(0) == null && sender(ID + 1) == null, "an unknown program is refused, not the console");
        CommandSender agent = sender(ID);
        check(
                agent.getName().equals("Agent")
                        && agent.name().equals(Component.text("Agent"))
                        && !(agent instanceof ConsoleCommandSender)
                        && !(agent instanceof RemoteConsoleCommandSender)
                        && !(agent instanceof Player)
                        && sender(ID) == agent,
                "a program is a plain sender with its own name");
        var nobody = new java.util.UUID(0, 0);
        check(
                WorldSystemEvents.by(nobody, ID) == agent
                        && WorldSystemEvents.by(nobody, ID + 1) == null
                        && WorldSystemEvents.by(nobody, 0) instanceof ConsoleCommandSender,
                "an event of a program's command names the program, never the console");
        rights(agent);
        output(agent);
        commands(agent);
        closed = true;
        ALLOWED.add("own.node");
        OUTPUT.clear();
        agent.sendMessage("late");
        VRemoteConsole.hold(agent).run();
        check(
                OUTPUT.isEmpty() && !agent.hasPermission("own.node") && !agent.isOp(),
                "a closed program has no output and no rights");
        System.exit(0);
    }

    private static void rights(CommandSender agent) {
        var pm = Layer.server.getPluginManager();
        pm.addPermission(new Permission("p.all", PermissionDefault.TRUE, Map.of("p.child", true)));
        pm.addPermission(new Permission("p.none", PermissionDefault.FALSE));
        pm.addPermission(new Permission("p.noop", PermissionDefault.NOT_OP));
        check(
                !agent.isOp()
                        && !agent.hasPermission("unknown")
                        && agent.hasPermission("P.All")
                        && agent.hasPermission("p.child")
                        && !agent.hasPermission("p.none")
                        && agent.hasPermission("p.noop")
                        && !agent.isPermissionSet("unknown")
                        && agent.isPermissionSet("p.child"),
                "a program without a level has the defaults of everybody");
        ALLOWED.add("p.none");
        DENIED.add("p.all");
        check(
                agent.hasPermission("p.none")
                        && agent.isPermissionSet("p.none")
                        && !agent.hasPermission(pm.getPermission("p.all"))
                        && agent.getEffectivePermissions().stream()
                                .noneMatch(i -> i.getPermission().equals("p.all") && i.getValue()),
                "what its plugin says goes before the defaults");
        var plugin = (Plugin) Proxy.newProxyInstance(
                SelfTestPrograms.class.getClassLoader(),
                new Class<?>[] {Plugin.class},
                (proxy, method, a) -> method.getName().equals("isEnabled") ? (Object) true : null);
        var attachment = agent.addAttachment(plugin);
        attachment.setPermission("more", true);
        attachment.setPermission("p.none", false);
        check(
                !agent.hasPermission("more") && !agent.hasPermission("p.none"),
                "an attachment takes a permission away and gives none");
        attachment.remove();
        boolean refused = false;
        try {
            agent.setOp(true);
        } catch (UnsupportedOperationException e) {
            refused = true;
        }
        check(refused && !agent.isOp(), "nobody makes a program an operator");
        operator = true;
        check(
                !agent.isOp() && agent.hasPermission("unknown") && !agent.hasPermission("p.noop"),
                "a level gives a program the operators' defaults, but makes it no operator");
        pm.addPermission(new Permission(ProgramPermissions.OPERATOR, PermissionDefault.TRUE));
        check(
                !agent.hasPermission(ProgramPermissions.OPERATOR) && !agent.isOp(),
                "no Java plugin makes programs operators");
        operator = false;
        ALLOWED.add(ProgramPermissions.OPERATOR);
        check(agent.isOp(), "its plugin does");
        ALLOWED.clear();
        DENIED.clear();
    }

    private static void output(CommandSender agent) throws InterruptedException {
        agent.sendMessage("§aold");
        agent.sendMessage(Component.text("new", NamedTextColor.RED));
        agent.sendRichMessage("<green>rich");
        agent.sendPlainMessage("plain");
        agent.sendMessage(null, "with id");
        agent.spigot().sendMessage(new net.md_5.bungee.api.chat.TextComponent("bungee"));
        agent.spigot().sendMessage((java.util.UUID) null, new net.md_5.bungee.api.chat.TextComponent("bungee id"));
        Thread other = new Thread(() -> agent.sendMessage("other thread"));
        other.start();
        other.join();
        check(
                OUTPUT.equals(List.of(
                        "old\n",
                        "new\n",
                        "rich\n",
                        "plain\n",
                        "with id\n",
                        "bungee\n",
                        "bungee id\n",
                        "other thread\n")),
                "every message is the program's output: " + OUTPUT);

        Runnable done = VRemoteConsole.hold(agent);
        agent.sendMessage("answer");
        done.run();
        check(holds == 0, "the line ends with a command that answered");
        done = VRemoteConsole.hold(agent);
        done.run();
        check(holds == 1, "the line waits for a command that said nothing yet");
        agent.sendMessage("from a thread of the plugin");
        long until = System.nanoTime() + 1_900_000_000L;
        while (holds != 0 && System.nanoTime() < until) {
            Thread.sleep(10);
        }
        check(holds == 0, "and ends soon after its answer");

        Runnable first = VRemoteConsole.hold(agent);
        full = true;
        Runnable second = VRemoteConsole.hold(agent);
        full = false;
        agent.sendMessage("answer");
        first.run();
        check(holds == 1, "the line waits for a command the server has no hold left for");
        second.run();
        check(holds == 0, "and ends with the last command");
    }

    private static void commands(CommandSender agent) {
        var ran = new ArrayList<String>();
        var command = new Command("heal") {
            @Override
            public boolean execute(CommandSender sender, String label, String[] args) {
                ran.add(sender.getName());
                return true;
            }
        };
        command.setPermission("p.heal");
        Layer.server.commandMap.register("test", command);
        var program = (VProgram) agent;
        ALLOWED.add("p.heal");
        check(!Commands.mayRun(program, "heal"), "a command nobody gave the program");
        ALLOWED.add("soulshale.program.heal");
        check(
                Commands.mayRun(program, "heal") && !Commands.mayRun(program, "test:heal"),
                "a command the program was given, under that label only");
        ALLOWED.remove("p.heal");
        check(!Commands.mayRun(program, "heal"), "a command without its permission");
        ALLOWED.clear();
        // A plugin that dispatches a line for its sender: the server decides, as the program.
        MemorySegment previous = Ctx.callback();
        Ctx.set(ARENA.allocate(64, 8));
        try {
            Layer.server.dispatchCommand(agent, "heal me");
            Layer.server.dispatchCommand(agent, "/wand");
            Layer.server.getCommandMap().dispatch(agent, "heal map");
        } finally {
            Ctx.set(previous);
        }
        String as = SoulCommands.SENDER_PROGRAM + " " + ID + " ";
        check(
                ran.isEmpty() && RUN.equals(List.of(as + "heal me", as + "//wand", as + "heal map")),
                "a dispatched line runs through the server as the program: " + RUN);
        Commands.dispatch(agent, "heal me");
        check(ran.equals(List.of("Agent")), "and the command itself when the server runs it");
    }
}

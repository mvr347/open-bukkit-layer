// SPDX-License-Identifier: GPL-3.0-only
package dev.soulshale.bukkit;

import dev.soulshale.jvm.Native;
import dev.soulshale.jvm.abi.SsCore;
import java.io.File;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.craftbukkit.inventory.CraftMetaSkull;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

/**
 * Compatibility and runtime health checker for Soulshale's Bukkit layer.
 * Provides an extended color-coded {@code /compatcheck} command and an automatic startup report.
 */
final class CompatCheck {
    private CompatCheck() {}

    enum Status {
        OK("§a[OK]"),
        WARN("§e[WARN]"),
        FAIL("§c[FAIL]");

        final String tag;

        Status(String tag) {
            this.tag = tag;
        }
    }

    record Entry(Status status, String name, String detail) {}

    private static final class ErrorInfo {
        final AtomicInteger count = new AtomicInteger();
        volatile String lastContext = "";
        volatile String lastError = "";
        volatile String lastFrame = "";
    }

    private static final Map<String, ErrorInfo> ERRORS = new ConcurrentHashMap<>();
    private static final Set<String> CIRCULAR = ConcurrentHashMap.newKeySet();

    static void recordError(String plugin, String context, Throwable t) {
        if (plugin == null || t == null) {
            return;
        }
        ErrorInfo info = ERRORS.computeIfAbsent(plugin, k -> new ErrorInfo());
        info.count.incrementAndGet();
        info.lastContext = context == null ? "" : context;
        String msg = t.getMessage();
        info.lastError = t.getClass().getSimpleName() + (msg == null || msg.isBlank() ? "" : ": " + msg);
        info.lastFrame = topFrame(t);
    }

    static void recordCircular(String plugin) {
        if (plugin != null && !plugin.isBlank()) {
            CIRCULAR.add(plugin);
        }
    }

    static void resetErrors() {
        ERRORS.clear();
    }

    private static String topFrame(Throwable t) {
        for (StackTraceElement el : t.getStackTrace()) {
            String cls = el.getClassName();
            if (!cls.startsWith("dev.soulshale.bukkit.") && !cls.startsWith("org.bukkit.")
                    && !cls.startsWith("java.")) {
                return el.getClassName() + ":" + el.getLineNumber();
            }
        }
        StackTraceElement[] st = t.getStackTrace();
        return st.length > 0 ? st[0].getClassName() + ":" + st[0].getLineNumber() : "";
    }

    static List<Entry> runChecks(VServer server) {
        List<Entry> out = new ArrayList<>();
        Plugin[] plugins = server.pluginManager.getPlugins();
        for (Plugin p : plugins) {
            String name = p.getName();
            ErrorInfo err = ERRORS.get(name);
            int errCount = err == null ? 0 : err.count.get();
            if (!p.isEnabled()) {
                out.add(new Entry(Status.FAIL, name, "disabled (failed to enable)"));
            } else if (errCount > 0) {
                String frame = err.lastFrame.isEmpty() ? "" : " @ " + err.lastFrame;
                out.add(new Entry(Status.FAIL, name,
                        errCount + " error(s); last [" + err.lastContext + "]: " + err.lastError + frame));
            } else if (CIRCULAR.contains(name)) {
                out.add(new Entry(Status.WARN, name, "enabled, but flagged for circular dependency"));
            } else {
                out.add(new Entry(Status.OK, name, "enabled"));
            }
        }

        // Targeted deep probes for complex plugins
        checkItemsAdder(server, out);
        checkNativePackets(server, out);
        checkDeluxeCombat(server, out);
        checkDeluxeMenus(server, out);
        checkProtocolLib(server, out);
        checkLoveCore(server, out);
        checkLoveAuth(server, out);
        checkLoveEssential(server, out);

        if (!CIRCULAR.isEmpty()) {
            out.add(new Entry(Status.WARN, "CircularDeps",
                    String.join(", ", CIRCULAR.stream().sorted().toList())));
        }
        return out;
    }

    private static void checkItemsAdder(VServer server, List<Entry> out) {
        Plugin ia = server.pluginManager.getPlugin("ItemsAdder");
        if (ia == null) {
            return;
        }
        boolean hasLibField = false;
        try {
            VPluginClassLoader.class.getDeclaredField("libraryLoader");
            hasLibField = true;
        } catch (NoSuchFieldException ignored) {
        }
        File pack = new File(ia.getDataFolder(), "output/generated.zip");
        Plugin np = server.pluginManager.getPlugin("NativePackets");
        boolean npOk = np != null && np.isEnabled();
        int errs = errorCount("ItemsAdder");
        Status st = !ia.isEnabled() || errs > 0 || !hasLibField || !npOk ? Status.FAIL
                : (!pack.isFile() ? Status.WARN : Status.OK);
        out.add(new Entry(st, "Probe:ItemsAdder",
                "enabled=" + ia.isEnabled() + ", libraryLoader=" + hasLibField
                        + ", packZip=" + pack.isFile() + ", NativePackets=" + npOk + ", errors=" + errs));
    }

    private static void checkNativePackets(VServer server, List<Entry> out) {
        Plugin np = server.pluginManager.getPlugin("NativePackets");
        if (np == null) {
            return;
        }
        int errs = errorCount("NativePackets");
        if (!np.isEnabled()) {
            out.add(new Entry(Status.FAIL, "Probe:NativePackets", "disabled"));
            return;
        }
        Collection<? extends Player> players = server.getOnlinePlayers();
        if (players.isEmpty()) {
            out.add(new Entry(errs > 0 ? Status.FAIL : Status.OK, "Probe:NativePackets",
                    "enabled, 0 players online (join to test channel injection), errors=" + errs));
            return;
        }
        List<String> details = new ArrayList<>();
        boolean anyFail = errs > 0;
        try {
            Method connMethod = np.getClass().getMethod("connection", Player.class);
            for (Player p : players) {
                try {
                    Object handle = connMethod.invoke(np, p);
                    details.add(p.getName() + "=" + (handle != null ? "injected" : "null"));
                    if (handle == null) {
                        anyFail = true;
                    }
                } catch (Throwable t) {
                    Throwable cause = t.getCause() != null ? t.getCause() : t;
                    details.add(p.getName() + "=FAIL(" + cause.getClass().getSimpleName() + ": " + cause.getMessage() + ")");
                    anyFail = true;
                }
            }
        } catch (Throwable t) {
            details.add("probeError=" + t.getMessage());
            anyFail = true;
        }
        out.add(new Entry(anyFail ? Status.FAIL : Status.OK, "Probe:NativePackets",
                String.join(", ", details)));
    }

    private static void checkDeluxeCombat(VServer server, List<Entry> out) {
        Plugin dc = server.pluginManager.getPlugin("DeluxeCombat");
        if (dc == null) {
            return;
        }
        boolean hasResolvable = false;
        for (Method m : CraftMetaSkull.class.getMethods()) {
            if (m.getName().equals("setProfile") && m.getParameterCount() == 1
                    && m.getParameterTypes()[0].getSimpleName().equals("ResolvableProfile")) {
                hasResolvable = true;
                break;
            }
        }
        File addonsDir = new File(dc.getDataFolder(), "addons");
        File[] jars = addonsDir.isDirectory() ? addonsDir.listFiles((d, n) -> n.endsWith(".jar")) : null;
        int addonCount = jars == null ? 0 : jars.length;
        int errs = errorCount("DeluxeCombat");
        Status st = !dc.isEnabled() || errs > 0 || !hasResolvable ? Status.FAIL : Status.OK;
        out.add(new Entry(st, "Probe:DeluxeCombat",
                "enabled=" + dc.isEnabled() + ", skullResolvableProfile=" + hasResolvable
                        + ", addonsJars=" + addonCount + ", errors=" + errs));
    }

    private static void checkDeluxeMenus(VServer server, List<Entry> out) {
        Plugin dm = server.pluginManager.getPlugin("DeluxeMenus");
        if (dm == null) {
            return;
        }
        int errs = errorCount("DeluxeMenus");
        Status st = !dm.isEnabled() || errs > 0 ? Status.FAIL : Status.OK;
        out.add(new Entry(st, "Probe:DeluxeMenus", "enabled=" + dm.isEnabled() + ", errors=" + errs));
    }

    private static void checkProtocolLib(VServer server, List<Entry> out) {
        Plugin pl = server.pluginManager.getPlugin("ProtocolLib");
        if (pl == null) {
            return;
        }
        boolean hasDigType = false;
        try {
            Class.forName("com.comphenix.protocol.wrappers.EnumWrappers$PlayerDigType",
                    false, pl.getClass().getClassLoader());
            hasDigType = true;
        } catch (Throwable ignored) {
        }
        int errs = errorCount("ProtocolLib") + errorCount("SCore");
        Status st = !pl.isEnabled() || !hasDigType || errs > 0 ? Status.FAIL : Status.OK;
        out.add(new Entry(st, "Probe:ProtocolLib/SCore",
                "enabled=" + pl.isEnabled() + ", PlayerDigType=" + hasDigType + ", errors=" + errs));
    }

    private static void checkLoveCore(VServer server, List<Entry> out) {
        Plugin lc = server.pluginManager.getPlugin("LoveCore");
        if (lc == null) {
            return;
        }
        int services = 0;
        for (Class<?> svc : server.getServicesManager().getKnownServices()) {
            if (svc.getName().startsWith("dev.lovelace.lovecore.")) {
                services++;
            }
        }
        int errs = errorCount("LoveCore");
        Status st = !lc.isEnabled() || errs > 0 ? Status.FAIL : (services == 0 ? Status.WARN : Status.OK);
        out.add(new Entry(st, "Probe:LoveCore",
                "enabled=" + lc.isEnabled() + ", services=" + services + ", errors=" + errs));
    }

    private static void checkLoveAuth(VServer server, List<Entry> out) {
        Plugin la = server.pluginManager.getPlugin("LoveAuth");
        if (la == null) {
            return;
        }
        int errs = errorCount("LoveAuth");
        Collection<? extends Player> players = server.getOnlinePlayers();
        String playerInfo;
        if (players.isEmpty()) {
            playerInfo = "online=0";
        } else {
            List<String> uuids = new ArrayList<>();
            for (Player p : players) {
                uuids.add(p.getName() + "(v" + p.getUniqueId().version() + ")");
            }
            playerInfo = String.join(",", uuids);
        }
        Status st = !la.isEnabled() || errs > 0 ? Status.FAIL : Status.OK;
        out.add(new Entry(st, "Probe:LoveAuth",
                "enabled=" + la.isEnabled() + ", " + playerInfo + ", errors=" + errs));
    }

    private static void checkLoveEssential(VServer server, List<Entry> out) {
        Plugin le = server.pluginManager.getPlugin("LoveEssential");
        if (le == null) {
            return;
        }
        List<String> worlds = new ArrayList<>();
        boolean hasSpawn = false;
        for (World w : server.getWorlds()) {
            worlds.add(w.getName());
            if ("spawn".equalsIgnoreCase(w.getName())) {
                hasSpawn = true;
            }
        }
        int errs = errorCount("LoveEssential");
        Status st = !le.isEnabled() || errs > 0 ? Status.FAIL : (!hasSpawn ? Status.WARN : Status.OK);
        out.add(new Entry(st, "Probe:LoveEssential",
                "enabled=" + le.isEnabled() + ", worlds=[" + String.join(",", worlds) + "], errors=" + errs));
    }

    private static int errorCount(String plugin) {
        ErrorInfo info = ERRORS.get(plugin);
        return info == null ? 0 : info.count.get();
    }

    static void registerCommand(VServer server) {
        Command cmd = new Command("compatcheck",
                "Check plugin compatibility and runtime health on Soulshale",
                "/compatcheck [errors|reset]",
                List.of("ccheck", "plcheck")) {
            @Override
            public boolean execute(CommandSender sender, String label, String[] args) {
                if (args.length > 0 && args[0].equalsIgnoreCase("reset")) {
                    resetErrors();
                    sender.sendMessage("§a[CompatCheck] Runtime error counters reset.");
                    return true;
                }
                boolean onlyIssues = args.length > 0 && args[0].equalsIgnoreCase("errors");
                List<Entry> entries = runChecks(server);
                int ok = 0, warn = 0, fail = 0;
                for (Entry e : entries) {
                    switch (e.status) {
                        case OK -> ok++;
                        case WARN -> warn++;
                        case FAIL -> fail++;
                    }
                }
                sender.sendMessage("§6=== Soulshale CompatCheck ===");
                List<String> plTokens = new ArrayList<>();
                for (Entry e : entries) {
                    if (!e.name.startsWith("Probe:") && !e.name.equals("CircularDeps")) {
                        String color = switch (e.status) {
                            case OK -> "§a";
                            case WARN -> "§e";
                            case FAIL -> "§c";
                        };
                        plTokens.add(color + e.name);
                    }
                }
                if (!onlyIssues && !plTokens.isEmpty()) {
                    sender.sendMessage("§7Plugins (" + plTokens.size() + "): " + String.join("§7, ", plTokens));
                }
                for (Entry e : entries) {
                    boolean isProbe = e.name.startsWith("Probe:") || e.name.equals("CircularDeps");
                    if (onlyIssues && e.status == Status.OK) {
                        continue;
                    }
                    if (!onlyIssues && !isProbe && e.status == Status.OK) {
                        continue;
                    }
                    sender.sendMessage(e.status.tag + " §f" + e.name + " §7- " + e.detail);
                }
                sender.sendMessage("§7Summary: §aOK=" + ok + " §eWARN=" + warn + " §cFAIL=" + fail);
                return true;
            }
        };
        cmd.setPermission("soulshale.compatcheck");
        server.commandMap.register("soulshale", cmd);
    }

    static void scheduleStartupReport(VServer server) {
        CompletableFuture.delayedExecutor(6, TimeUnit.SECONDS).execute(() -> server.scheduler.onMain(() -> {
            List<Entry> entries = runChecks(server);
            int ok = 0, warn = 0, fail = 0;
            List<String> issues = new ArrayList<>();
            List<String> probes = new ArrayList<>();
            for (Entry e : entries) {
                switch (e.status) {
                    case OK -> ok++;
                    case WARN -> warn++;
                    case FAIL -> fail++;
                }
                String label = switch (e.status) {
                    case OK -> "OK";
                    case WARN -> "WARN";
                    case FAIL -> "FAIL";
                };
                if (e.name.startsWith("Probe:") || e.name.equals("CircularDeps")) {
                    probes.add("[" + label + "] " + e.name + " - " + e.detail);
                } else if (e.status != Status.OK) {
                    issues.add("[" + label + "] " + e.name + " - " + e.detail);
                }
            }
            Native.log(SsCore.log_level.INFO,
                    "[CompatCheck] Startup summary: OK=" + ok + ", WARN=" + warn + ", FAIL=" + fail
                            + " (run /compatcheck for full colored list)");
            for (String line : probes) {
                Native.log(SsCore.log_level.INFO, "[CompatCheck] " + line);
            }
            for (String line : issues) {
                Native.log(SsCore.log_level.WARN, "[CompatCheck] " + line);
            }
        }));
    }
}

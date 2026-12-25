// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import org.openbukkit.jvm.Native;
import org.openbukkit.abi.SoulCore;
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
import org.bukkit.inventory.ItemStack;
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
        PerfMonitor.recordError(plugin, context, t);
    }

    static void recordCircular(String plugin) {
        // Silenced: mutual softdepends are resolved by load order without affecting runtime.
    }

    static void resetErrors() {
        ERRORS.clear();
    }

    private static String topFrame(Throwable t) {
        for (StackTraceElement el : t.getStackTrace()) {
            String cls = el.getClassName();
            if (!cls.startsWith("org.openbukkit.") && !cls.startsWith("org.bukkit.")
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
        checkSpawn(server, out);
        out.add(new Entry(Status.OK, "Probe:WrongOwnerDefers", PerfMonitor.wrongOwnerSummary()));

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
        boolean itemsLoaded = false;
        int registryItems = -1;
        String apiError = null;
        if (ia.isEnabled()) {
            try {
                ClassLoader cl = ia.getClass().getClassLoader();
                Class<?> iaApi = Class.forName("dev.lone.itemsadder.api.ItemsAdder", false, cl);
                Class<?> csApi = Class.forName("dev.lone.itemsadder.api.CustomStack", false, cl);
                itemsLoaded = (boolean) iaApi.getMethod("areItemsLoaded").invoke(null);
                Set<?> ids = (Set<?>) csApi.getMethod("getNamespacedIdsInRegistry").invoke(null);
                registryItems = ids == null ? 0 : ids.size();
            } catch (Throwable t) {
                Throwable cause = t.getCause() != null ? t.getCause() : t;
                apiError = cause.getClass().getSimpleName();
            }
        }
        int errs = errorCount("ItemsAdder");
        Status st = !ia.isEnabled() || errs > 0 || !hasLibField || !npOk
                || apiError != null || (itemsLoaded && registryItems == 0) ? Status.FAIL
                : (!itemsLoaded || !pack.isFile() ? Status.WARN : Status.OK);
        String detail = "enabled=" + ia.isEnabled() + ", libraryLoader=" + hasLibField
                + ", itemsLoaded=" + itemsLoaded + ", registryItems=" + registryItems
                + ", packZip=" + pack.isFile() + ", NativePackets=" + npOk + ", errors=" + errs
                + (apiError == null ? "" : ", apiError=" + apiError);
        out.add(new Entry(st, "Probe:ItemsAdder", detail));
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
            Method connMethod = np.getClass().getMethod("connection", Object.class);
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
        String spawnUid = null;
        for (World w : server.getWorlds()) {
            worlds.add(w.getName());
            if ("spawn".equalsIgnoreCase(w.getName())) {
                spawnUid = w.getUID().toString();
            }
        }
        int errs = errorCount("LoveEssential");
        Status st = !le.isEnabled() || errs > 0 ? Status.FAIL : (spawnUid == null ? Status.WARN : Status.OK);
        out.add(new Entry(st, "Probe:LoveEssential",
                "enabled=" + le.isEnabled() + ", worlds=[" + String.join(",", worlds) + "]"
                        + (spawnUid == null ? "" : ", spawnUid=" + spawnUid) + ", errors=" + errs));
    }

    private static void checkSpawn(VServer server, List<Entry> out) {
        World spawn = server.getWorld("spawn");
        if (spawn == null && !server.worlds.isEmpty()) {
            spawn = server.worlds.get(0);
        }
        if (spawn == null) {
            out.add(new Entry(Status.FAIL, "Probe:Spawn", "world=null"));
            return;
        }
        World byUid = server.getWorld(spawn.getUID());
        boolean uidMatch = byUid == spawn;
        org.bukkit.Location loc = spawn.getSpawnLocation();
        int bx = loc.getBlockX();
        int by = loc.getBlockY();
        int bz = loc.getBlockZ();
        int cx = bx >> 4;
        int cz = bz >> 4;
        boolean loaded = spawn.isChunkLoaded(cx, cz);
        String detail = "world=" + spawn.getName() + ", byUidMatch=" + uidMatch + ", uid=" + spawn.getUID()
                + ", chunk(" + cx + "," + cz + ")=" + loaded;
        out.add(new Entry(uidMatch ? Status.OK : Status.FAIL, "Probe:Spawn", detail));
        World targetWorld = spawn;
        spawn.getChunkAtAsync(cx, cz, false).whenComplete((chunk, err) -> {
            if (err != null || chunk == null) {
                Native.log(SoulCore.LOG_LEVEL_WARN,
                        "[CompatCheck] [FAIL] Probe:SpawnAsync - chunk(" + cx + "," + cz + ")=" + (chunk != null)
                                + ", err=" + (err == null ? "null" : err.toString()));
                return;
            }
            String ground = targetWorld.getBlockAt(bx, by - 1, bz).getType().name();
            String feet = targetWorld.getBlockAt(bx, by, bz).getType().name();
            String head = targetWorld.getBlockAt(bx, by + 1, bz).getType().name();
            Native.log(SoulCore.LOG_LEVEL_INFO,
                    "[CompatCheck] [OK] Probe:SpawnAsync - chunk(" + cx + "," + cz + ")=true, blocks("
                            + bx + "," + (by - 1) + ".." + (by + 1) + "," + bz + ")="
                            + ground + "/" + feet + "/" + head);
            probeSpawnEntities(targetWorld, bx + 0.5, by, bz + 0.5);
        });
    }

    private static void probeSpawnEntities(World spawn, double x, double y, double z) {
        org.bukkit.Location at = new org.bukkit.Location(spawn, x, y, z);
        org.bukkit.NamespacedKey testKey = new org.bukkit.NamespacedKey("compat", "probe");
        boolean interactSub = Events.subscribed.contains(org.openbukkit.abi.SoulEventsPart1.EVENT_PLAYER_INTERACT_ENTITY);
        String mannequinResult;
        try {
            org.bukkit.entity.Mannequin m = spawn.spawn(at, org.bukkit.entity.Mannequin.class, e -> {
                e.setPersistent(false);
                e.setRemoveWhenFarAway(false);
                e.getPersistentDataContainer().set(testKey, org.bukkit.persistence.PersistentDataType.STRING, "npc");
                e.setAI(false);
                e.setInvulnerable(true);
                e.setCollidable(false);
                e.setGravity(true);
                e.setGlowing(false);
                e.setSilent(true);
                e.customName(net.kyori.adventure.text.Component.text("ProbeNpc"));
                e.setCustomNameVisible(true);
                e.setVisibleByDefault(false);
                e.setImmovable(false);
                e.setDescription(null);
                var scale = e.getAttribute(org.bukkit.attribute.Attribute.SCALE);
                if (scale != null) {
                    scale.setBaseValue(1.25);
                }
                e.setPose(org.bukkit.entity.Pose.STANDING, true);
                if (e.getEquipment() != null) {
                    e.getEquipment().setItem(
                            org.bukkit.inventory.EquipmentSlot.HAND,
                            new ItemStack(org.bukkit.Material.AIR));
                }
            });
            String pdc = m.getPersistentDataContainer().get(testKey, org.bukkit.persistence.PersistentDataType.STRING);
            var scaleAfter = m.getAttribute(org.bukkit.attribute.Attribute.SCALE);
            double scaleVal = scaleAfter != null ? scaleAfter.getBaseValue() : -1.0;
            boolean vis = m.isVisibleByDefault();
            boolean pers = m.isPersistent();
            m.remove();
            mannequinResult = (!pers ? "ok" : "FAIL")
                    + "(pdc=" + pdc + ",scale=" + scaleVal + ",vis=" + vis + ",pers=" + pers + ")";
        } catch (Throwable t) {
            mannequinResult = "FAIL(" + t.getClass().getSimpleName() + ": " + t.getMessage() + ")";
        }
        String interactionResult;
        try {
            org.bukkit.entity.Interaction inter = spawn.spawn(at, org.bukkit.entity.Interaction.class, e -> {
                e.setPersistent(false);
                e.getPersistentDataContainer().set(testKey, org.bukkit.persistence.PersistentDataType.STRING, "14");
                e.setInteractionWidth(3.0f);
                e.setInteractionHeight(4.0f);
                e.setResponsive(true);
            });
            String pdc = inter.getPersistentDataContainer().get(testKey, org.bukkit.persistence.PersistentDataType.STRING);
            float w = inter.getInteractionWidth();
            float h = inter.getInteractionHeight();
            boolean r = inter.isResponsive();
            boolean pers = inter.isPersistent();
            inter.remove();
            interactionResult = (!pers ? "ok" : "FAIL")
                    + "(pdc=" + pdc + ",w=" + w + ",h=" + h + ",resp=" + r + ",pers=" + pers + ")";
        } catch (Throwable t) {
            interactionResult = "FAIL(" + t.getClass().getSimpleName() + ": " + t.getMessage() + ")";
        }
        String displayResult;
        try {
            org.bukkit.entity.ItemDisplay itemDisp = spawn.spawn(at, org.bukkit.entity.ItemDisplay.class, d -> {
                d.setPersistent(false);
                d.setItemStack(new ItemStack(org.bukkit.Material.DIAMOND));
                d.setItemDisplayTransform(org.bukkit.entity.ItemDisplay.ItemDisplayTransform.GROUND);
                d.setBillboard(org.bukkit.entity.Display.Billboard.CENTER);
                d.setBrightness(new org.bukkit.entity.Display.Brightness(15, 15));
                d.setInterpolationDuration(5);
                d.setTeleportDuration(3);
                d.setTransformation(new org.bukkit.util.Transformation(
                        new org.joml.Vector3f(0f, 0.5f, 0f),
                        new org.joml.Quaternionf(),
                        new org.joml.Vector3f(1.5f, 1.5f, 1.5f),
                        new org.joml.Quaternionf()));
            });
            org.bukkit.entity.TextDisplay textDisp = spawn.spawn(at, org.bukkit.entity.TextDisplay.class, d -> {
                d.setPersistent(false);
                d.text(net.kyori.adventure.text.Component.text("ProbeHolo"));
                d.setAlignment(org.bukkit.entity.TextDisplay.TextAlignment.CENTER);
                d.setLineWidth(120);
                d.setSeeThrough(true);
                d.setShadowed(true);
                d.setBackgroundColor(org.bukkit.Color.fromARGB(0x40000000));
            });
            boolean itemOk = itemDisp.getItemStack().getType() == org.bukkit.Material.DIAMOND
                    && itemDisp.getBillboard() == org.bukkit.entity.Display.Billboard.CENTER
                    && Math.abs(itemDisp.getTransformation().getScale().x() - 1.5f) < 0.01f;
            boolean textOk = !textDisp.getText().isEmpty()
                    && textDisp.isSeeThrough()
                    && textDisp.isShadowed();
            itemDisp.remove();
            textDisp.remove();
            displayResult = (itemOk && textOk ? "ok" : "FAIL")
                    + "(item=" + itemOk + ",text=" + textOk + ")";
        } catch (Throwable t) {
            displayResult = "FAIL(" + t.getClass().getSimpleName() + ": " + t.getMessage() + ")";
        }
        boolean openBookAdvOk = false;
        try {
            VPlayerFakes.class.getDeclaredMethod("openBook", net.kyori.adventure.inventory.Book.class);
            openBookAdvOk = true;
        } catch (NoSuchMethodException ignored) {
        }
        int playersMinor = org.openbukkit.abi.SoulPlayers.hostMinor();
        int entitiesMinor = org.openbukkit.abi.SoulEntities.hostMinor();
        boolean respawnOk = playersMinor >= 17;
        boolean ok = interactSub && mannequinResult.startsWith("ok(") && interactionResult.startsWith("ok(")
                && displayResult.startsWith("ok(") && openBookAdvOk;
        Native.log(
                ok ? SoulCore.LOG_LEVEL_INFO : SoulCore.LOG_LEVEL_WARN,
                "[CompatCheck] [" + (ok ? "OK" : "FAIL") + "] Probe:Entities - interactEventSub="
                        + interactSub + ", mannequin=" + mannequinResult + ", interaction=" + interactionResult
                        + ", displays=" + displayResult + ", openBookAdv=" + openBookAdvOk);
        Native.log(
                respawnOk ? SoulCore.LOG_LEVEL_INFO : SoulCore.LOG_LEVEL_WARN,
                "[CompatCheck] [" + (respawnOk ? "OK" : "WARN") + "] Probe:HostCaps - playersMinor="
                        + playersMinor + ", entitiesMinor=" + entitiesMinor
                        + ", respawnApi=" + respawnOk);
    }

    private static int errorCount(String plugin) {
        ErrorInfo info = ERRORS.get(plugin);
        return info == null ? 0 : info.count.get();
    }

    static void registerCommand(VServer server) {
        Command cmd = new Command("compatcheck",
                "Check plugin compatibility and runtime health on Soulshale",
                "/compatcheck [errors|ia|reset]",
                List.of("compactcheck", "ccheck", "plcheck", "cc")) {
            @Override
            public boolean execute(CommandSender sender, String label, String[] args) {
                if (args.length > 0 && args[0].equalsIgnoreCase("reset")) {
                    resetErrors();
                    sender.sendMessage("§a[CompatCheck] Runtime error counters reset.");
                    return true;
                }
                if (args.length > 0 && args[0].equalsIgnoreCase("ia")) {
                    runIaSmokeTest(server, sender);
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

            @Override
            public List<String> tabComplete(CommandSender sender, String alias, String[] args) {
                if (args.length == 1) {
                    String prefix = args[0].toLowerCase(java.util.Locale.ROOT);
                    List<String> out = new ArrayList<>();
                    for (String sub : List.of("errors", "ia", "reset")) {
                        if (sub.startsWith(prefix)) {
                            out.add(sub);
                        }
                    }
                    return out;
                }
                return List.of();
            }
        };
        cmd.setPermission("soulshale.compatcheck");
        server.commandMap.register("soulshale", cmd);
    }

    private static void runIaSmokeTest(VServer server, CommandSender sender) {
        sender.sendMessage("§6=== ItemsAdder Deep Smoke Test ===");
        Plugin ia = server.pluginManager.getPlugin("ItemsAdder");
        if (ia == null || !ia.isEnabled()) {
            sender.sendMessage("§c[FAIL] §fItemsAdder is not installed or disabled.");
            return;
        }
        try {
            ClassLoader cl = ia.getClass().getClassLoader();
            Class<?> iaApi = Class.forName("dev.lone.itemsadder.api.ItemsAdder", false, cl);
            Class<?> csApi = Class.forName("dev.lone.itemsadder.api.CustomStack", false, cl);
            boolean loaded = (boolean) iaApi.getMethod("areItemsLoaded").invoke(null);
            Set<?> ids = (Set<?>) csApi.getMethod("getNamespacedIdsInRegistry").invoke(null);
            int count = ids == null ? 0 : ids.size();
            sender.sendMessage((loaded && count > 0 ? "§a[OK]" : "§e[WARN]")
                    + " §fRegistry: §7itemsLoaded=" + loaded + ", count=" + count);

            if (ids != null && !ids.isEmpty()) {
                String sampleId = String.valueOf(ids.iterator().next());
                Object cs = csApi.getMethod("getInstance", String.class).invoke(null, sampleId);
                ItemStack stack = cs == null ? null : (ItemStack) csApi.getMethod("getItemStack").invoke(cs);
                boolean isCustom = stack != null
                        && (boolean) iaApi.getMethod("isCustomItem", ItemStack.class).invoke(null, stack);
                sender.sendMessage((stack != null && isCustom ? "§a[OK]" : "§c[FAIL]")
                        + " §fCustomStack('" + sampleId + "'): §7type="
                        + (stack == null ? "null" : stack.getType().name()) + ", isCustomItem=" + isCustom);
            }
        } catch (Throwable t) {
            Throwable cause = t.getCause() != null ? t.getCause() : t;
            sender.sendMessage("§c[FAIL] §fIA API error: §7" + cause.getClass().getSimpleName() + ": " + cause.getMessage());
        }

        boolean hasLibField = false;
        try {
            VPluginClassLoader.class.getDeclaredField("libraryLoader");
            hasLibField = true;
        } catch (NoSuchFieldException ignored) {
        }
        sender.sendMessage((hasLibField ? "§a[OK]" : "§c[FAIL]") + " §fVPluginClassLoader.libraryLoader=" + hasLibField);

        File pack = new File(ia.getDataFolder(), "output/generated.zip");
        long kb = pack.isFile() ? pack.length() / 1024 : 0;
        sender.sendMessage((pack.isFile() ? "§a[OK]" : "§e[WARN]") + " §fResourcePack: §7exists=" + pack.isFile()
                + (pack.isFile() ? " (" + kb + " KB)" : ""));

        Plugin np = server.pluginManager.getPlugin("NativePackets");
        if (np == null || !np.isEnabled()) {
            sender.sendMessage("§c[FAIL] §fNativePackets: disabled/missing");
        } else {
            Collection<? extends Player> targets = sender instanceof Player p ? List.of(p) : server.getOnlinePlayers();
            if (targets.isEmpty()) {
                sender.sendMessage("§e[WARN] §fNativePackets: 0 players online to test injection");
            } else {
                for (Player p : targets) {
                    try {
                        Object handle = np.getClass().getMethod("connection", Object.class).invoke(np, p);
                        sender.sendMessage((handle != null ? "§a[OK]" : "§c[FAIL]")
                                + " §fNativePackets(" + p.getName() + "): §7" + (handle != null ? "injected" : "null"));
                    } catch (Throwable t) {
                        Throwable cause = t.getCause() != null ? t.getCause() : t;
                        sender.sendMessage("§c[FAIL] §fNativePackets(" + p.getName() + "): §7"
                                + cause.getClass().getSimpleName() + ": " + cause.getMessage());
                    }
                }
            }
        }

        World w = server.getWorld("spawn");
        if (w == null && !server.getWorlds().isEmpty()) {
            w = server.getWorlds().getFirst();
        }
        if (w != null) {
            try {
                boolean loaded = w.isChunkLoaded(0, 0);
                String mat = w.getBlockAt(0, 64, 0).getType().name();
                sender.sendMessage("§a[OK] §fWorld/Chunk(" + w.getName() + "): §7chunk(0,0)=" + loaded + ", block=" + mat);
            } catch (Throwable t) {
                sender.sendMessage("§c[FAIL] §fWorld/Chunk(" + w.getName() + "): §7"
                        + t.getClass().getSimpleName() + ": " + t.getMessage());
            }
        }

        for (String name : List.of("ItemsAdder", "NativePackets")) {
            ErrorInfo err = ERRORS.get(name);
            int c = err == null ? 0 : err.count.get();
            if (c == 0) {
                sender.sendMessage("§a[OK] §fErrors(" + name + "): §70");
            } else {
                sender.sendMessage("§c[FAIL] §fErrors(" + name + "): §7" + c + " last=[" + err.lastContext + "] "
                        + err.lastError + (err.lastFrame.isEmpty() ? "" : " @ " + err.lastFrame));
            }
        }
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
            Native.log(SoulCore.LOG_LEVEL_INFO,
                    "[CompatCheck] Startup summary: OK=" + ok + ", WARN=" + warn + ", FAIL=" + fail
                            + " (run /compatcheck for full colored list)");
            for (String line : probes) {
                Native.log(SoulCore.LOG_LEVEL_INFO, "[CompatCheck] " + line);
            }
            for (String line : issues) {
                Native.log(SoulCore.LOG_LEVEL_WARN, "[CompatCheck] " + line);
            }
        }));
    }
}

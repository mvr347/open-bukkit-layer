// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;

import com.destroystokyo.paper.entity.ai.GoalType;
import java.lang.foreign.Arena;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.player.PlayerKickEvent;
import org.bukkit.permissions.Permission;
import org.bukkit.permissions.PermissionDefault;
import org.openbukkit.abi.SoulCore;
import org.openbukkit.abi.SoulEvents;

/** Self test part: answers the plugin index's API findings asked to match Paper's. */
final class SelfTestFindings {
    private SelfTestFindings() {}

    private static void check(boolean ok, String what) {
        if (!ok) {
            throw new AssertionError(what);
        }
        System.out.println("ok: " + what);
    }

    private static boolean throwsOf(Runnable call, Class<? extends Throwable> type) {
        try {
            call.run();
            return false;
        } catch (Throwable t) {
            return type.isInstance(t);
        }
    }

    static void run(VWorld world) throws Exception {
        check(
                !com.destroystokyo.paper.entity.ai.VanillaGoal.class.isAssignableFrom(VMobGoals.VanillaGoalView.class),
                "a mob's Vanilla goals are plain goals, as Paper's wrapper");
        goalKeys();
        senders();
        boatAndTypes(world);
        playerAnswers(world);
        kicks(world);
        legacyTexts();
        oldItemTexts();
    }

    /** A plugin hears why the server kicks a player and keeps it by cancelling, as on Paper. */
    private static void kicks(VWorld world) {
        VPlayer player = VPlayer.create(world, UUID.randomUUID(), "Kicked");
        Layer.server.players.put(player.getUniqueId(), player);
        var listener = new org.bukkit.event.Listener() {};
        var plugin = (org.bukkit.plugin.Plugin) java.lang.reflect.Proxy.newProxyInstance(
                SelfTestFindings.class.getClassLoader(),
                new Class<?>[] {org.bukkit.plugin.Plugin.class},
                (proxy, m, a) -> switch (m.getName()) {
                    case "getName" -> "SelfTestFindings";
                    case "isEnabled" -> true;
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == a[0];
                    default -> null;
                });
        var heard = new java.util.ArrayList<PlayerKickEvent.Cause>();
        Layer.server.pluginManager.registerEvent(
                PlayerKickEvent.class,
                listener,
                EventPriority.NORMAL,
                (l, e) -> {
                    PlayerKickEvent kick = (PlayerKickEvent) e;
                    heard.add(kick.getCause());
                    kick.setCancelled(kick.getPlayer() == player);
                },
                plugin);
        try (Arena arena = Arena.ofConfined()) {
            var e = arena.allocate(SoulEvents.KickEvent.SIZE, 8);
            UUID id = player.getUniqueId();
            boolean kept = true;
            for (int cause = 10; cause <= 24; cause++) {
                e.fill((byte) 0);
                e.set(JAVA_LONG, SoulEvents.KickEvent.player + SoulCore.Uuid.hi, id.getMostSignificantBits());
                e.set(JAVA_LONG, SoulEvents.KickEvent.player + SoulCore.Uuid.lo, id.getLeastSignificantBits());
                e.set(JAVA_INT, SoulEvents.KickEvent.cause, cause);
                var state = PlayerEvents.kick(e, true);
                for (EventPriority p : EventPriority.values()) state.run(p);
                state.done();
                kept &= e.get(JAVA_INT, SoulCore.EventHeader.cancelled) != 0 && !player.kicked;
            }
            check(
                    kept
                            && heard.equals(List.of(
                                    PlayerKickEvent.Cause.TIMEOUT,
                                    PlayerKickEvent.Cause.RESOURCE_PACK_REJECTION,
                                    PlayerKickEvent.Cause.DUPLICATE_LOGIN,
                                    PlayerKickEvent.Cause.INVALID_PLAYER_MOVEMENT,
                                    PlayerKickEvent.Cause.INVALID_VEHICLE_MOVEMENT,
                                    PlayerKickEvent.Cause.ILLEGAL_ACTION,
                                    PlayerKickEvent.Cause.ILLEGAL_CHARACTERS,
                                    PlayerKickEvent.Cause.CHAT_VALIDATION_FAILED,
                                    PlayerKickEvent.Cause.EXPIRED_PROFILE_PUBLIC_KEY,
                                    PlayerKickEvent.Cause.INVALID_PUBLIC_KEY_SIGNATURE,
                                    PlayerKickEvent.Cause.INVALID_COOKIE,
                                    PlayerKickEvent.Cause.INVALID_PAYLOAD,
                                    PlayerKickEvent.Cause.TOO_MANY_PENDING_CHATS,
                                    PlayerKickEvent.Cause.SELF_INTERACTION,
                                    PlayerKickEvent.Cause.INVALID_ENTITY_ATTACKED)),
                    "a plugin hears the cause of the server's kicks and keeps the player: " + heard);
        } finally {
            HandlerList.unregisterAll(listener);
            Layer.server.players.remove(player.getUniqueId());
        }
    }

    /** What CraftBukkit's {@code CraftChatMessage} makes of legacy strings (measured on Paper 26.4.1). */
    private static void legacyTexts() {
        for (var line : Map.of(
                        "", List.of(""),
                        "a\n", List.of("a"),
                        "\na", List.of("", "a"),
                        "a\n\nb", List.of("a", "b"),
                        "§aOne\n§lTwo\nx", List.of("§aOne", "§a§lTwo", "§a§lx"),
                        "§a\n", List.of("§a", "§a"),
                        "§aOne\n§r\nTwo", List.of("§aOne", "§a§r", "§rTwo"))
                .entrySet()) {
            var lines = Texts.lines(line.getKey());
            check(lines.equals(line.getValue()), "the lines of " + line.getKey() + ": " + lines);
        }
        String[][] read = {
            {"§aGreen §lb", "§aGreen §a§lb"},
            {"Plain", "Plain"},
            {"§l§aMenu§r", "§aMenu"},
            {"§aA§r b", "§aA§r b"},
            {"§x§1§2§3§A§b§cHex§lb", "§x§1§2§3§A§B§CHex§x§1§2§3§A§B§C§lb"},
            {"§a", "§a"},
            {"§zodd §", "§zodd §"},
            {"see example.org, §bnow", "see example.org, §bnow"},
            {"§aexample.org", "§aexample.org§a"},
            {"§aa§lb§cc§od", "§aa§a§lb§cc§c§od"},
            {"two\nlines", "two\nlines"},
            {"", ""}
        };
        for (String[] r : read) {
            check(Texts.toLegacy(Texts.fromText(r[0])).equals(r[1]), "a text set as '" + r[0] + "' reads as Paper's");
        }
        check(
                com.google.gson.JsonParser.parseString(Texts.json(Texts.fromString("§aA§r see example.org\nmore")))
                        .equals(com.google.gson.JsonParser.parseString(
                                "{text:'',extra:[{text:'A',color:green,bold:false,italic:false,underlined:false,"
                                        + "strikethrough:false,obfuscated:false},{text:' see ',italic:false},"
                                        + "{text:'example.org',italic:false,"
                                        + "click_event:{action:open_url,url:'http://example.org'}}]}")),
                "a name is stored as Paper stores it: its first line, colours not italic, links to click");
        var green = net.kyori.adventure.text.Component.text("G ", net.kyori.adventure.text.format.NamedTextColor.GREEN);
        var nested = green.append(net.kyori.adventure.text.Component.text("b")
                .decorate(net.kyori.adventure.text.format.TextDecoration.BOLD));
        check(Texts.toLegacy(nested).equals("§aG §r§lb"), "a part without a colour of its own resets the string");
        var menu = VCustomInventory.create(org.bukkit.event.inventory.InventoryType.CHEST, 9, null, null)
                .titled("§l§aMenu§r");
        check(menu.legacy(menu.title).equals("§l§aMenu§r"), "a plugin menu's title string comes back unchanged");
    }

    private static VItemMeta stored(String components) {
        // a kind that asks no server
        return VItemMeta.fromComponents(org.bukkit.Material.ARMOR_STAND, Snbt.compound("{" + components + "}"));
    }

    private static VItemMeta named(String name, String... lore) {
        VItemMeta out = VItemMeta.create(org.bukkit.Material.ARMOR_STAND);
        out.setDisplayName(name);
        out.setLore(java.util.List.of(lore));
        return out;
    }

    private static boolean alike(VItemMeta a, VItemMeta b) {
        return a.equals(b) && b.equals(a) && a.hashCode() == b.hashCode();
    }

    /** Items named by layer 0.1.52, in the form it stored them, are the ones plugins make now. */
    private static void oldItemTexts() {
        String colors = "\"minecraft:custom_name\":{bold:true,color:\"gold\",text:\"Crate Key\"}";
        String lore = ",\"minecraft:lore\":[{color:\"gray\",text:\"Use at"
            + " \",extra:[{italic:true,text:\"spawn\"}]},\"\",\"plain\",{extra:[{color:\"red\",text:\"A\"},{color:\"#12AB3C\",text:\"B\"},\""
            + " c\"],text:\"\"},{color:\"aqua\",text:\"shop.example.org\"}]";
        VItemMeta old = stored(colors + lore);
        VItemMeta now =
                named("§6§lCrate Key", "§7Use at §ospawn", "", "plain", "§cA§x§1§2§a§b§3§cB§r c", "§bshop.example.org");
        check(alike(old, now), "an item named by an older layer is the same one named now");
        check(
                old.getLore().equals(now.getLore())
                        && old.getDisplayName().equals("§6§lCrate Key")
                        && old.toComponents().equals(Snbt.compound("{" + colors + lore + "}"))
                        && VItemMetaReading.configText(old.serialize().get("display-name"))
                                .equals(old.displayName()),
                "its name and lore read as the same strings; it is kept as stored, also through YAML");
        check(
                !old.exactly(now)
                        && old.exactly(old.clone())
                        && OldItemTexts.toFill(old, now) == now
                        && OldItemTexts.toFill(now, old) == now,
                "the server is told of the other form, and a filled stack takes today's");
        check(
                alike(stored("\"minecraft:custom_name\":\"Key\",\"minecraft:lore\":[\"x\"]"), named("Key", "x"))
                        && !stored("\"minecraft:custom_name\":\"Key\"").equals(named("Key")),
                "a plain name alone, as an anvil gives it, makes no plugin's item");
        String box = "\"minecraft:container\":[{slot:3,item:{id:\"minecraft:paper\",count:2,components:";
        String bundle = "\"minecraft:bundle_contents\":[{id:\"minecraft:paper\",count:1,components:";
        String today = Snbt.write(now.toComponents());
        String before = "{" + colors + lore + "}";
        check(
                alike(stored(box + before + "}}]"), stored(box + today + "}}]"))
                        && alike(stored(bundle + before + "}]"), stored(bundle + today + "}]"))
                        && !stored(box + "{" + colors + "}}}]").equals(stored(box + today + "}}]")),
                "items inside containers and bundles too");
        check(
                alike(
                        stored("\"minecraft:container\":[{slot:3,item:{id:\"minecraft:paper\",count:2,components:"
                                + "{\"minecraft:repair_cost\":1,\"minecraft:item_name\":{bold:true,text:\"x\"}}}}]"),
                        stored(
                                "\"minecraft:container\":[{item:{components:{\"minecraft:item_name\":{text:\"x\",bold:1b},"
                                    + "\"minecraft:repair_cost\":1},count:2,id:\"minecraft:paper\"},slot:3}]")),
                "the order of an inner item's data and bytes for booleans make no other item");
        check(
                !old.equals(named("§6§lCrate Kez", "§7Use at §ospawn"))
                        && !stored(colors).equals(named("§e§lCrate Key"))
                        && !stored(colors)
                                .equals(stored(
                                        "\"minecraft:custom_name\":{bold:true,color:\"gold\",italic:false,text:\"Crate"
                                                + " Key\"}")),
                "another text, colour or component stays another item");
    }

    /** Paper's keys and selectors of goals (measured on Paper 26.4.1). */
    private static void goalKeys() {
        var zombie = VMobGoals.vanillaKey("minecraft:zombie_attack");
        check(
                zombie.equals(com.destroystokyo.paper.entity.ai.VanillaGoal.ZOMBIE_ATTACK)
                        && zombie.getEntityClass() == org.bukkit.entity.Zombie.class
                        && VMobGoals.vanillaKey("minecraft:hurt_by").getEntityClass()
                                == org.bukkit.entity.Creature.class,
                "a Vanilla goal's key names the mob class of its VanillaGoal constant");
        var target = org.openbukkit.abi.SoulAi.GOAL_FLAG_TARGET;
        var jump = org.openbukkit.abi.SoulAi.GOAL_FLAG_JUMP;
        var both = new VMobGoals.Info(1, 0, target | jump, false, true, 0);
        var hidden = new VMobGoals.Info(1, 0, 0, false, true, 0);
        check(
                both.has(GoalType.TARGET)
                        && !both.has(GoalType.JUMP)
                        && !both.without(GoalType.JUMP)
                        && !hidden.visible()
                        && hidden.without(GoalType.MOVE)
                        && !hidden.without(GoalType.TARGET),
                "TARGET goals are found in the target selector, the others in the goal selector");
    }

    private static void senders() {
        var rcon =
                VRemoteConsole.of(new java.net.InetSocketAddress(java.net.InetAddress.getLoopbackAddress(), 25575), 0);
        check(
                !(rcon instanceof org.bukkit.command.ConsoleCommandSender)
                        && rcon instanceof org.bukkit.command.RemoteConsoleCommandSender
                        && Layer.server.getConsoleSender() instanceof org.bukkit.command.ConsoleCommandSender
                        && rcon.isOp()
                        && throwsOf(() -> rcon.setOp(false), UnsupportedOperationException.class),
                "the RCON sender is no console sender, as on Paper");
        var off = new Permission("openbukkit.selftest.off", PermissionDefault.FALSE);
        var notOp = new Permission("openbukkit.selftest.notop", PermissionDefault.NOT_OP);
        var pm = Layer.server.getPluginManager();
        pm.addPermission(off);
        pm.addPermission(notOp);
        try {
            var block = VSenders.block(null);
            var feedback = Layer.server.createCommandSender(c -> {});
            for (var sender : java.util.List.of(block, feedback)) {
                check(
                        !sender.hasPermission(off)
                                && !sender.hasPermission("openbukkit.selftest.notop")
                                && sender.hasPermission("openbukkit.selftest.unregistered")
                                && !sender.isPermissionSet("openbukkit.selftest.unregistered")
                                && sender.isOp()
                                && throwsOf(() -> sender.setOp(false), UnsupportedOperationException.class),
                        sender.getName() + ": an operator's permissions as Bukkit's PermissibleBase gives them");
            }
            check(
                    VSenders.block(null).getEffectivePermissions() != null
                            && !VSenders.block(null).hasPermission(off),
                    "command blocks share their permissions");
        } finally {
            pm.removePermission(off);
            pm.removePermission(notOp);
        }
    }

    private static void boatAndTypes(VWorld world) throws ReflectiveOperationException {
        UUID id = UUID.randomUUID();
        VEntityKinds.DETACHED.put(id, new java.util.LinkedHashMap<>());
        try {
            var boat = (org.bukkit.entity.Boat) VEntity.create(world, id, org.bukkit.entity.EntityType.OAK_BOAT);
            boolean defaults = !boat.getWorkOnLand()
                    && boat.getMaxSpeed() == 0.4
                    && boat.getOccupiedDeceleration() == 0.2
                    && boat.getUnoccupiedDeceleration() == -1.0;
            boat.setWorkOnLand(true);
            boat.setMaxSpeed(0.8);
            boat.setMaxSpeed(-1);
            boat.setOccupiedDeceleration(-1);
            boat.setUnoccupiedDeceleration(0.5);
            check(
                    defaults
                            && boat.getWorkOnLand()
                            && boat.getMaxSpeed() == 0.8
                            && boat.getOccupiedDeceleration() == 0.2
                            && boat.getUnoccupiedDeceleration() == 0.5,
                    "a boat keeps Paper's tuning fields (defaults, negatives ignored)");
        } finally {
            VEntityKinds.DETACHED.remove(id);
        }
        var item = bare(org.openbukkit.registry.VItemType.class);
        var block = bare(org.openbukkit.registry.VBlockType.class);
        check(
                item.isEnabledByFeature(world)
                        && block.isEnabledByFeature(world)
                        && throwsOf(() -> item.isEnabledByFeature(null), IllegalArgumentException.class)
                        && throwsOf(() -> block.isEnabledByFeature(null), NullPointerException.class),
                "item and block types are enabled in every world, null refused as by Paper");
    }

    /** A registry type without its server facts (no server here): enough for answers that need none. */
    private static <T> T bare(Class<T> type) throws ReflectiveOperationException {
        Class<?> info = Class.forName(type.getName() + "$Info");
        var make = Impl.of(type).getDeclaredConstructor(org.bukkit.NamespacedKey.class, info);
        make.setAccessible(true);
        return type.cast(make.newInstance(org.bukkit.NamespacedKey.minecraft("stone"), null));
    }

    private static void playerAnswers(VWorld world) {
        VPlayer player = VPlayer.create(world, UUID.randomUUID(), "Packs");
        check(
                throwsOf(player::copy, UnsupportedOperationException.class),
                "a player has no copy (Paper's UnsupportedOperationException)");
        UUID pack = UUID.randomUUID();
        java.util.List<net.kyori.adventure.resource.ResourcePackStatus> seen = new java.util.ArrayList<>();
        player.packCallbacks.put(pack, (id, status, audience) -> {
            if (id.equals(pack) && audience == player) seen.add(status);
        });
        PlayerEvents.packCallback(player, pack, org.bukkit.event.player.PlayerResourcePackStatusEvent.Status.ACCEPTED);
        boolean kept = player.packCallbacks.containsKey(pack);
        PlayerEvents.packCallback(
                player, pack, org.bukkit.event.player.PlayerResourcePackStatusEvent.Status.SUCCESSFULLY_LOADED);
        check(
                kept
                        && !player.packCallbacks.containsKey(pack)
                        && seen.equals(java.util.List.of(
                                net.kyori.adventure.resource.ResourcePackStatus.ACCEPTED,
                                net.kyori.adventure.resource.ResourcePackStatus.SUCCESSFULLY_LOADED)),
                "a resource pack callback hears every status until the final one");
        var request = net.kyori.adventure.resource.ResourcePackRequest.resourcePackRequest()
                .packs(net.kyori.adventure.resource.ResourcePackInfo.resourcePackInfo(
                        UUID.randomUUID(), java.net.URI.create("https://example.invalid/pack.zip"), ""))
                .callback((id, status, audience) -> {})
                .build();
        player.sendResourcePacks(request);
        player.clearResourcePacks();
        player.removeResourcePacks(UUID.randomUUID());
        check(player.packCallbacks.isEmpty(), "resource packs for a player who is not online send nothing, as Paper");
        var jukebox = (org.bukkit.block.Jukebox)
                VTileKinds.of(world, 0, 64, 0, 1, Snbt.compound("{id:\"minecraft:jukebox\"}"));
        check(
                player.openInventory(jukebox.getInventory()) == null,
                "an inventory whose type has no menu opens nothing (null, as Paper)");
    }
}

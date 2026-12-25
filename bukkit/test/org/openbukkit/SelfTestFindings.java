// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import java.util.UUID;
import org.bukkit.permissions.Permission;
import org.bukkit.permissions.PermissionDefault;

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
        senders();
        boatAndTypes(world);
        playerAnswers(world);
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

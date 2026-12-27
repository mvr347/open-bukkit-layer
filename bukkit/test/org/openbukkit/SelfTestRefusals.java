// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import java.util.function.Supplier;
import org.bukkit.Bukkit;
import org.bukkit.Location;

/**
 * Paper's refusals off its main thread ({@link PaperRefusals}): on a thread of its own a plugin's
 * call throws Paper's exception with Paper's message where Paper refuses, and the same call on
 * the main thread is not refused.
 */
final class SelfTestRefusals {
    private SelfTestRefusals() {}

    private static void check(boolean ok, String what) {
        if (!ok) {
            throw new AssertionError(what);
        }
        System.out.println("ok: " + what);
    }

    /** The message of the IllegalStateException a call throws, null when it throws none or another. */
    static String refusal(Runnable call) {
        try {
            call.run();
            return null;
        } catch (IllegalStateException e) {
            return e.getMessage();
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** Runs {@code body} on a new thread outside any callback, as an async task or a plugin's own thread. */
    static <T> T offMain(Supplier<T> body) throws InterruptedException {
        Object[] result = new Object[1];
        Thread t = new Thread(() -> result[0] = body.get(), "plugin-thread");
        t.start();
        t.join();
        @SuppressWarnings("unchecked")
        T out = (T) result[0];
        return out;
    }

    static void run(VWorld world, VPlayer player) throws InterruptedException {
        check(
                Ctx.primary() && refusal(() -> Bukkit.getScoreboardManager().getNewScoreboard()) == null,
                "on the main thread a new scoreboard is not refused");
        check(
                offMain(() -> !Bukkit.isPrimaryThread() && Ctx.offMain()),
                "a plugin's own thread is not the primary thread");
        check(
                "Asynchronous scoreboard creation!"
                        .equals(offMain(() ->
                                refusal(() -> Bukkit.getScoreboardManager().getNewScoreboard()))),
                "off the main thread a new scoreboard is refused with Paper's message");
        check(
                "Asynchronous world save!".equals(offMain(() -> refusal(world::save))),
                "World.save off the main thread refused as on Paper");
        check(
                "Asynchronous Chunk getEntities call!".equals(offMain(() -> refusal(world::getEntities))),
                "World.getEntities off the main thread refused as on Paper");
        check(
                "Asynchronous getNearbyEntities!"
                        .equals(offMain(
                                () -> refusal(() -> world.getNearbyEntities(new Location(world, 0, 64, 0), 1, 1, 1)))),
                "World.getNearbyEntities off the main thread refused as on Paper");
        check(
                "Asynchronous Command Dispatched Async: say hi!"
                        .equals(offMain(
                                () -> refusal(() -> Bukkit.dispatchCommand(Bukkit.getConsoleSender(), "say hi")))),
                "Server.dispatchCommand off the main thread refused with the command line");
        check(
                "Asynchronous openANVIL!".equals(offMain(() -> refusal(() -> player.openAnvil(null, true)))),
                "HumanEntity.openAnvil off the main thread refused with the menu's material");
        check(
                "PlayerCommandPreprocessEvent may only be triggered synchronously."
                        .equals(offMain(() -> refusal(() -> player.chat("/help")))),
                "Player.chat of a command off the main thread refused by its synchronous event");
        check(
                "Asynchronous chunk unload!".equals(offMain(() -> refusal(() -> world.unloadChunk(0, 0, true)))),
                "World.unloadChunk off the main thread refused as on Paper");
        check(
                PaperRefusals.placeChecked("minecraft:stone")
                        && PaperRefusals.placeChecked("minecraft:air")
                        && !PaperRefusals.placeChecked("minecraft:sand")
                        && !PaperRefusals.placeChecked(
                                "minecraft:redstone_wire[east=none,north=none,power=0,south=none,west=none]")
                        && !PaperRefusals.placeChecked(null),
                "setting stone or air with physics reaches Paper's onPlace check, sand and redstone wire do not");
        check(
                "Asynchronous block onPlace!".equals(offMain(() -> refusal(PaperRefusals.BLOCK_PLACE::check))),
                "a changed block with physics off the main thread refused with Paper's message");
        check(
                refusal(() -> PaperRefusals.blockPlace(1, () -> 0)) == null,
                "a block set with physics on the main thread is not refused");
        check(
                "Cannot move entity off-main".equals(offMain(() -> refusal(PaperRefusals.ENTITY_MOVE::check)))
                        && refusal(PaperRefusals.ENTITY_MOVE::check) == null,
                "an entity moved without an event off the main thread refused with Paper's reason");
        java.util.Map<String, Runnable> firing = new java.util.LinkedHashMap<>();
        firing.put("TimeSkipEvent", () -> world.setFullTime(1000));
        firing.put("PaperWorldGameRuleChangeEvent", () -> world.setPVP(true));
        firing.put("InventoryOpenEvent", () -> player.openInventory(Bukkit.createInventory(null, 9)));
        firing.put("InventoryCloseEvent", player::closeInventory);
        firing.put("WhitelistStateUpdateEvent", () -> player.setWhitelisted(true));
        firing.put("WhitelistToggleEvent", () -> Bukkit.setWhitelist(true));
        firing.put(
                "WorldSaveEvent",
                () -> Bukkit.getPluginManager().callEvent(new org.bukkit.event.world.WorldSaveEvent(world)));
        for (var e : firing.entrySet()) {
            check(
                    (e.getKey() + " may only be triggered synchronously.").equals(offMain(() -> refusal(e.getValue()))),
                    "a call that fires " + e.getKey() + " off the main thread refused as on Paper");
        }
        var async = new org.bukkit.event.player.AsyncPlayerPreLoginEvent(
                "Other", java.net.InetAddress.getLoopbackAddress(), java.util.UUID.randomUUID());
        check(
                "AsyncPlayerPreLoginEvent may only be triggered asynchronously."
                                .equals(refusal(() -> Bukkit.getPluginManager().callEvent(async)))
                        && offMain(() -> refusal(() -> Bukkit.getPluginManager().callEvent(async))) == null,
                "an asynchronous event called on the main thread refused as on Paper, off it not");
        var pig = net.kyori.adventure.key.Key.key("entity.pig.ambient");
        var unseeded = net.kyori.adventure.sound.Sound.sound(pig, net.kyori.adventure.sound.Sound.Source.MASTER, 1, 1);
        var seeded = net.kyori.adventure.sound.Sound.sound().type(pig).seed(7L).build();
        check(
                "Asynchronous play sound; cannot generate seed with world random!"
                        .equals(offMain(() -> refusal(() -> Bukkit.getServer().playSound(unseeded)))),
                "Server.playSound without a seed off the main thread refused as on Paper");
        check(
                "Asynchronous play sound; cannot use entity emitter!"
                        .equals(offMain(() -> refusal(() -> Bukkit.getServer().playSound(seeded, player)))),
                "Server.playSound from an entity off the main thread refused as on Paper");
        check(
                offMain(() -> refusal(() -> Bukkit.getServer().playSound(seeded))) == null,
                "Server.playSound of a seeded sound off the main thread is not refused");
        var other = VPlayer.create(world, java.util.UUID.randomUUID(), "Other");
        check(
                "PlayerHideEntityEvent may only be triggered synchronously."
                        .equals(offMain(() -> refusal(() -> PaperRefusals.visibility(player, other, true)))),
                "hiding an entity the player does not track off the main thread refused by its synchronous event");
        check(
                "Asynchronous player tracker update!"
                        .equals(offMain(() -> refusal(PaperRefusals.TRACKER_UPDATE::check))),
                "showing a tracked entity off the main thread refused with Paper's tracker message");
    }
}

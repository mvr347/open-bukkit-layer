// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.JAVA_INT;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.util.function.Consumer;
import org.bukkit.Location;
import org.bukkit.event.Event;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.entity.EntityPortalEvent;
import org.bukkit.event.player.PlayerPortalEvent;
import org.bukkit.event.player.PlayerTeleportEvent.TeleportCause;
import org.bukkit.plugin.RegisteredListener;
import org.openbukkit.abi.SoulCore;
import org.openbukkit.abi.SoulEvents;

/** The portal events of players and entities carry the server's search and creation values both ways. */
final class SelfTestPortals {
    private SelfTestPortals() {}

    private static void check(boolean ok, String what) {
        if (!ok) {
            throw new AssertionError(what);
        }
    }

    private static MemorySegment event() {
        MemorySegment e = Arena.ofAuto().allocate(SoulEvents.PortalEvent.SIZE, 8);
        e.set(JAVA_INT, SoulEvents.PortalEvent.search_radius, 16);
        e.set(JAVA_INT, SoulEvents.PortalEvent.creation_radius, 12);
        e.set(JAVA_INT, SoulEvents.PortalEvent.may_create, 1);
        return e;
    }

    private static void heard(HandlerList handlers, Consumer<Event> does, Runnable fires) {
        var plugin = (org.bukkit.plugin.Plugin) java.lang.reflect.Proxy.newProxyInstance(
                SelfTestPortals.class.getClassLoader(),
                new Class<?>[] {org.bukkit.plugin.Plugin.class},
                (proxy, m, a) -> switch (m.getName()) {
                    case "getName" -> "Test";
                    case "isEnabled" -> true;
                    default -> null;
                });
        var listener = new RegisteredListener(
                new org.bukkit.event.Listener() {}, (l, e) -> does.accept(e), EventPriority.NORMAL, plugin, false);
        handlers.register(listener);
        try {
            fires.run();
        } finally {
            handlers.unregister(listener);
        }
    }

    private static void left(MemorySegment e, String who) {
        check(
                e.get(JAVA_INT, SoulEvents.PortalEvent.search_radius) == 40,
                who + ": the search radius reaches the server");
        check(
                e.get(JAVA_INT, SoulEvents.PortalEvent.creation_radius) == 5,
                who + ": the creation radius reaches the server");
        check(
                e.get(JAVA_INT, SoulEvents.PortalEvent.may_create) == 0,
                who + ": the ban on building reaches the server");
        check(e.get(JAVA_INT, SoulCore.EventHeader.cancelled) == 0, who + ": not cancelled");
    }

    static void run(VWorld world) {
        Location at = new Location(world, 1, 64, 1);
        int nether = SoulEvents.PORTAL_KIND_NETHER;
        MemorySegment player = event();
        heard(
                PlayerPortalEvent.getHandlerList(),
                e -> {
                    var p = (PlayerPortalEvent) e;
                    check(
                            p.getSearchRadius() == 16 && p.getCreationRadius() == 12 && p.getCanCreatePortal(),
                            "a player's portal event starts with the server's values");
                    p.setSearchRadius(40);
                    p.setCreationRadius(5);
                    p.setCanCreatePortal(false);
                },
                () -> EntityEvents.playerPortal(player, null, nether, at, at.clone())
                        .allStages());
        left(player, "player");
        MemorySegment entity = event();
        heard(
                EntityPortalEvent.getHandlerList(),
                e -> {
                    var p = (EntityPortalEvent) e;
                    check(
                            p.getSearchRadius() == 16 && p.getCreationRadius() == 12 && p.getCanCreatePortal(),
                            "an entity's portal event starts with the server's values");
                    p.setSearchRadius(40);
                    p.setCreationRadius(5);
                    p.setCanCreatePortal(false);
                },
                () -> EntityEvents.entityPortal(entity, null, nether, at, at.clone())
                        .allStages());
        left(entity, "entity");
        MemorySegment nowhere = event();
        heard(
                EntityPortalEvent.getHandlerList(),
                e -> ((EntityPortalEvent) e).setTo(null),
                () -> EntityEvents.entityPortal(nowhere, null, nether, at, at.clone())
                        .allStages());
        check(
                nowhere.get(JAVA_INT, SoulCore.EventHeader.cancelled) == 1,
                "an entity without a destination stays where it is");
        leavesEnd();
        removedEffects(world);
    }

    /** Leaving the End is a respawn without a cause, but a rider's teleport has the one of its vehicle. */
    private static void leavesEnd() {
        VWorld end;
        try {
            end = (VWorld) VWorld.NEW.invokeExact(2L, "minecraft:the_end", "world_the_end");
        } catch (Throwable e) {
            throw new AssertionError(e);
        }
        var player = VPlayer.create(end, java.util.UUID.randomUUID(), "Leaver");
        Location exit = new Location(end, 0, 64, 0);
        player.leavesEnd = true;
        check(
                RespawnEvents.endPortal(player, exit) == TeleportCause.UNKNOWN,
                "a player that leaves the End alone respawns");
        // a server that does not ask for the place of a respawn cannot tell the two apart
        boolean told = RespawnEvents.KIND == SoulEvents.EVENT_PLAYER_RESPAWN_LOCATION;
        check(
                RespawnEvents.endPortal(player, exit) == (told ? TeleportCause.END_PORTAL : TeleportCause.UNKNOWN),
                "a player that rides out of the End goes through its portal");
    }

    /** A removed entity keeps its state, but its effects ended with the removal. */
    private static void removedEffects(VWorld world) {
        var zombie = (VEntity) VEntity.create(world, java.util.UUID.randomUUID(), org.bukkit.entity.EntityType.ZOMBIE);
        var nbt = new java.util.HashMap<String, Object>(java.util.Map.of(
                "Air",
                (short) 7,
                "active_effects",
                java.util.List.of(java.util.Map.of("id", "minecraft:speed", "duration", 600))));
        zombie.keepAtRemoval(new Object[] {nbt, 0.08, 0.0, 0.6, 1.95, -1.0, 20.0, 0.0, 0.0, null, 0.0});
        check(zombie.removedData.containsKey("Air"), "a removed mob keeps its data");
        check(!zombie.removedData.containsKey("active_effects"), "but not its effects");
    }
}

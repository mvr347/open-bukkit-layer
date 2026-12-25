// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import java.net.InetAddress;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import net.kyori.adventure.text.Component;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.player.AsyncPlayerPreLoginEvent;
import org.openbukkit.jvm.Native;

/**
 * #748: Paper's {@code AsyncPlayerPreLoginEvent} as the layer fires it, with the handshake's host and
 * the login's connection (a plugin's disconnect refuses the login like a disallow does).
 */
final class SelfTest748 {
    private SelfTest748() {}

    private static void check(boolean ok, String what) {
        if (!ok) {
            throw new AssertionError(what);
        }
    }

    /**
     * Whether the call gets an answer: false when it reaches a server without the native call (the
     * self test without a server), any other failure fails the test.
     */
    private static boolean serverAnswers(Runnable call) {
        try {
            call.run();
            return true;
        } catch (UnsupportedOperationException e) {
            String m = String.valueOf(e.getMessage());
            if (m.contains("does not support") || m.contains("needs a newer server")) {
                return false;
            }
            throw e;
        }
    }

    static void run(VWorld world) throws Exception {
        preLogin();
        explosionDecay(world);
        lightning(world);
        spawning(world);
    }

    /** An entity its own spawn event announces is not valid yet, but not removed: copies are made of it. */
    private static void spawning(VWorld world) {
        var at = new org.bukkit.Location(world, 0.5, 300, 0.5, 90, 10);
        var type = org.bukkit.entity.EntityType.ITEM;
        var item = (VEntity) VEntity.pending(world, UUID.randomUUID(), type, at);
        item.inSpawnEvent = true;
        Native.epoch++;
        check(
                !item.isValid() && !item.isInWorld() && !item.isDead(),
                "spawn event: its entity is neither valid nor dead in every stage");
        item.removedInSpawnEvent = true;
        check(
                !item.isValid() && item.isDead() && item.createSnapshot() == null,
                "spawn event: a removed entity is dead and has no snapshot");
        var made = VWorldGaps.Unspawned.create(world, type, at, new java.util.HashMap<>(java.util.Map.of("Age", 5)));
        check(!made.isValid() && !made.isDead() && made.createSnapshot() != null, "an entity in no world is not dead");
        made.remove();
        var copy = made.copy();
        check(
                made.isDead() && made.createSnapshot() == null && !copy.isDead() && copy.getYaw() == 90,
                "a removed entity has no snapshot, its copy is a new entity with its turn");
        VWorldGaps.Unspawned.release(made);
        VWorldGaps.Unspawned.release(copy);
    }

    /** A strike announced before the bolt enters the world has no name yet; a plugin's strike is a bolt. */
    private static void lightning(VWorld world) {
        var at = new org.bukkit.Location(world, 0.5, 300, 0.5);
        if (!serverAnswers(() -> Layer.server.getCurrentTick())) {
            check(!serverAnswers(() -> world.strikeLightning(at)), "lightning: a plugin's strike asks the server");
            return;
        }
        var pending =
                (VEntity) VEntity.pending(world, UUID.randomUUID(), org.bukkit.entity.EntityType.LIGHTNING_BOLT, at);
        check(pending.awaitsSpawn(), "lightning: an announced bolt awaits its spawn");
        check(pending.customName() == null, "lightning: an announced bolt has no name");
        var header = java.lang.foreign.Arena.ofAuto().allocate(org.openbukkit.abi.SoulCore.EventHeader.SIZE);
        var fire = pending.announcedBy(
                EventStates.Fire.of(
                        header,
                        new org.bukkit.event.weather.LightningStrikeEvent(
                                world,
                                (org.bukkit.entity.LightningStrike) pending,
                                org.bukkit.event.weather.LightningStrikeEvent.Cause.CUSTOM)),
                true);
        Native.epoch++;
        check(pending.awaitsSpawn(), "lightning: an announced bolt awaits its spawn in every stage of its event");
        check(pending.customName() == null, "lightning: an announced bolt has no name in a later stage of its event");
        check(
                pending.getFireTicks() == 0
                        && pending.getVelocity().isZero()
                        && pending.getTrackedBy().isEmpty()
                        && pending.getEntityId() == pending.getUniqueId().hashCode(),
                "lightning: an announced bolt has a fresh entity's values in a later stage of its event");
        pending.setFireTicks(pending.getFireTicks());
        pending.setVelocity(pending.getVelocity());
        fire.done();
        check(!pending.awaitsSpawn(), "lightning: the bolt no longer awaits its spawn once its event is over");
        var bolt = world.strikeLightning(at);
        check(
                bolt != null && bolt.getType() == org.bukkit.entity.EntityType.LIGHTNING_BOLT,
                "lightning: a plugin's strike");
    }

    /** The yield of an explosion's drops follows the decay game rule of its kind (TNT's is off by default). */
    private static void explosionDecay(VWorld world) {
        if (!serverAnswers(() -> world.getGameRuleValue(org.bukkit.GameRules.BLOCK_EXPLOSION_DROP_DECAY))) {
            check(
                    !serverAnswers(() -> ExplodeEvents.decays(world, null)),
                    "explosion decay: asks the server's game rule");
            return;
        }
        check(
                ExplodeEvents.decays(world, null)
                        == world.getGameRuleValue(org.bukkit.GameRules.BLOCK_EXPLOSION_DROP_DECAY),
                "explosion decay: blocks follow their game rule");
        Boolean before = world.getGameRuleValue(org.bukkit.GameRules.BLOCK_EXPLOSION_DROP_DECAY);
        world.setGameRule(org.bukkit.GameRules.BLOCK_EXPLOSION_DROP_DECAY, !before);
        try {
            check(ExplodeEvents.decays(world, null) == !before, "explosion decay: a changed game rule counts");
        } finally {
            world.setGameRule(org.bukkit.GameRules.BLOCK_EXPLOSION_DROP_DECAY, before);
        }
    }

    private static Component preLoginOffThread(String host) throws InterruptedException {
        AtomicReference<Component> result = new AtomicReference<>();
        AtomicReference<RuntimeException> failure = new AtomicReference<>();
        Thread t = new Thread(
                () -> {
                    try {
                        result.set(PreLogin.preLogin(
                                "Steve",
                                InetAddress.getLoopbackAddress(),
                                UUID.randomUUID(),
                                VProfile.create(UUID.randomUUID(), "Steve"),
                                host));
                    } catch (RuntimeException ex) {
                        failure.set(ex);
                    }
                },
                "pre login");
        t.start();
        t.join();
        if (failure.get() != null) {
            throw failure.get();
        }
        return result.get();
    }

    private static void preLogin() throws Exception {
        org.bukkit.plugin.Plugin plugin = (org.bukkit.plugin.Plugin) java.lang.reflect.Proxy.newProxyInstance(
                SelfTest748.class.getClassLoader(),
                new Class<?>[] {org.bukkit.plugin.Plugin.class},
                (proxy, method, a) -> switch (method.getName()) {
                    case "isEnabled" -> true;
                    case "getName" -> "SelfTest748";
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == a[0];
                    default -> throw new UnsupportedOperationException(method.getName());
                });
        Listener listener = new Listener() {};
        AtomicReference<AsyncPlayerPreLoginEvent> seen = new AtomicReference<>();
        Layer.server.pluginManager.registerEvent(
                AsyncPlayerPreLoginEvent.class,
                listener,
                EventPriority.NORMAL,
                (l, ev) -> {
                    AsyncPlayerPreLoginEvent pre = (AsyncPlayerPreLoginEvent) ev;
                    seen.set(pre);
                    if (pre.getHostname().startsWith("deny.")) {
                        pre.disallow(AsyncPlayerPreLoginEvent.Result.KICK_OTHER, Component.text("denied"));
                    } else if (pre.getHostname().startsWith("kick.")) {
                        pre.getConnection().disconnect(Component.text("kicked"));
                    }
                },
                plugin);
        try {
            check(preLoginOffThread("play.example:25565") == null, "pre login: allowed");
            AsyncPlayerPreLoginEvent pre = seen.get();
            check(pre != null && pre.getHostname().equals("play.example:25565"), "pre login: handshake host");
            var virtual = pre.getConnection().getVirtualHost();
            check(
                    virtual != null && virtual.getHostString().equals("play.example") && virtual.getPort() == 25565,
                    "pre login: virtual host of the login connection");
            check(
                    pre.getConnection() != null
                            && pre.getConnection()
                                    .getAuthenticatedProfile()
                                    .getName()
                                    .equals("Steve"),
                    "pre login: the login's connection");
            check(pre.getRawAddress() != null && pre.getRawAddress().isLoopbackAddress(), "pre login: raw address");
            check(
                    Component.text("denied").equals(preLoginOffThread("deny.example:25565")),
                    "pre login: disallow refuses");
            check(
                    Component.text("kicked").equals(preLoginOffThread("kick.example:25565")),
                    "pre login: disconnect refuses");
        } finally {
            HandlerList.unregisterAll(listener);
        }
    }
}

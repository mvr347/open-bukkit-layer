// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.JAVA_BYTE;
import static java.lang.foreign.ValueLayout.JAVA_INT;

import java.lang.foreign.Arena;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import org.bukkit.event.EventPriority;
import org.bukkit.permissions.Permission;
import org.bukkit.permissions.PermissionDefault;
import org.bukkit.plugin.RegisteredListener;
import org.openbukkit.abi.SoulCore;
import org.openbukkit.abi.SoulEvents;

/** What other plugins of the server decide between the layer's stages stays, and the permissions file. */
final class SelfTestForeign {
    private SelfTestForeign() {}

    private static void check(boolean ok, String what) {
        if (!ok) {
            throw new AssertionError(what);
        }
    }

    static void run() throws Exception {
        var plugin = (org.bukkit.plugin.Plugin) java.lang.reflect.Proxy.newProxyInstance(
                SelfTestForeign.class.getClassLoader(),
                new Class<?>[] {org.bukkit.plugin.Plugin.class},
                (proxy, m, a) -> switch (m.getName()) {
                    case "getName" -> "Test";
                    case "isEnabled" -> true;
                    default -> null;
                });
        List<Boolean> seen = new ArrayList<>();
        boolean[] allow = {false};
        var handlers = SelfTestInTurn.First.getHandlerList();
        var listener = new RegisteredListener(
                new org.bukkit.event.Listener() {},
                (l, e) -> {
                    var first = (SelfTestInTurn.First) e;
                    seen.add(first.isCancelled());
                    if (allow[0]) first.setCancelled(false);
                },
                EventPriority.MONITOR,
                plugin,
                false);
        handlers.register(listener);
        long at = SoulCore.EventHeader.cancelled;
        var header = Arena.ofAuto().allocate(SoulCore.EventHeader.SIZE);
        var fire = EventStates.Fire.of(header, new SelfTestInTurn.First());
        fire.run(EventPriority.LOWEST);
        // another plugin of the server cancels it between two stages
        header.set(JAVA_INT, at, 1);
        fire.run(EventPriority.HIGH);
        fire.run(EventPriority.HIGHEST);
        check(header.get(JAVA_INT, at) == 1, "a stage without a change keeps another plugin's cancelling");
        fire.run(EventPriority.MONITOR);
        check(seen.equals(List.of(true)), "listeners see it: " + seen);
        handlers.unregister(listener);
        // one that takes it back by its own call still does
        allow[0] = true;
        handlers.register(new RegisteredListener(
                new org.bukkit.event.Listener() {},
                (l, e) -> {
                    ((SelfTestInTurn.First) e).setCancelled(false);
                },
                EventPriority.HIGH,
                plugin,
                false));
        header.set(JAVA_INT, at, 0);
        fire = EventStates.Fire.of(header, new SelfTestInTurn.First());
        fire.run(EventPriority.LOWEST);
        header.set(JAVA_INT, at, 1);
        fire.run(EventPriority.HIGH);
        check(header.get(JAVA_INT, at) == 0, "a listener's own call decides after it");
        for (RegisteredListener l : handlers.getRegisteredListeners()) handlers.unregister(l);

        var flags = Arena.ofAuto().allocate(3);
        flags.fill((byte) 1);
        flags.asSlice(0, 1).fill((byte) 0);
        boolean[] cleared = new boolean[3];
        Followed.keep(flags, 0, true, cleared);
        Followed.keep(flags, 1, false, cleared);
        Followed.keep(flags, 2, false, cleared);
        Followed.keep(flags, 2, true, cleared);
        check(
                java.util.Arrays.equals(flags.toArray(JAVA_BYTE), new byte[] {0, 0, 1}),
                "a block another plugin keeps stays, one a listener took out and put back goes");

        check(
                !Followed.restored(flags, 2, cleared) && !Followed.restored(flags, 1, cleared),
                "a flag nobody set again stays as it is");
        flags.fill((byte) 1);
        check(Followed.restored(flags, 1, cleared), "another plugin gives a block back");
        Followed.keep(flags, 1, true, cleared);
        check(flags.toArray(JAVA_BYTE)[1] == 1, "and it stays given back");

        values(plugin);
        death(plugin);

        var file = Files.createTempFile("permissions", ".yml");
        var pm = Layer.server.pluginManager;
        try {
            Files.writeString(file, """
                selftest.use:
                  default: false
                  description: from the file
                  children:
                    selftest.use.more: true
                selftest.plain: {}
                """);
            CustomPermissions.load(file.toFile(), Layer.server.getLogger());
            Permission use = pm.getPermission("selftest.use");
            check(
                    use != null
                            && use.getDefault() == PermissionDefault.FALSE
                            && use.getChildren().get("selftest.use.more")
                            && pm.getPermission("selftest.plain").getDefault() == PermissionDefault.OP,
                    "the permissions file defines permissions: " + use);
            Files.writeString(file, "a: [");
            CustomPermissions.load(file.toFile(), Layer.server.getLogger());
            Files.writeString(file, "");
            CustomPermissions.load(file.toFile(), Layer.server.getLogger());
        } finally {
            Files.delete(file);
            pm.removePermission("selftest.use");
            pm.removePermission("selftest.plain");
        }
    }

    private static void on(
            org.bukkit.plugin.Plugin plugin,
            org.bukkit.event.HandlerList handlers,
            EventPriority priority,
            java.util.function.Consumer<org.bukkit.event.Event> run) {
        handlers.register(new RegisteredListener(
                new org.bukkit.event.Listener() {}, (l, e) -> run.accept(e), priority, plugin, false));
    }

    /** A number of the event another plugin sets between two stages, and one a listener changes after it. */
    private static void values(org.bukkit.plugin.Plugin plugin) {
        long cancelled = SoulCore.EventHeader.cancelled;
        long ticks = SoulEvents.FuelBurnEvent.burn_ticks;
        var header = Arena.ofAuto().allocate(SoulEvents.FuelBurnEvent.SIZE);
        header.set(JAVA_INT, ticks, 1600);
        var handlers = org.bukkit.event.inventory.FurnaceBurnEvent.getHandlerList();
        List<Integer> seen = new ArrayList<>();
        on(
                plugin,
                handlers,
                EventPriority.LOWEST,
                e -> ((org.bukkit.event.inventory.FurnaceBurnEvent) e).setBurning(false));
        on(plugin, handlers, EventPriority.HIGH, e -> {
            var burn = (org.bukkit.event.inventory.FurnaceBurnEvent) e;
            seen.add(burn.getBurnTime());
            burn.setBurnTime(burn.getBurnTime() * 2);
        });
        var fire = ContainerEvents.burning(
                header, new org.bukkit.event.inventory.FurnaceBurnEvent(null, null, header.get(JAVA_INT, ticks)));
        fire.run(EventPriority.LOWEST);
        check(header.get(JAVA_INT, cancelled) == 1, "a furnace that does not burn");
        header.set(JAVA_INT, cancelled, 0);
        header.set(JAVA_INT, ticks, 70);
        fire.run(EventPriority.NORMAL);
        check(
                header.get(JAVA_INT, cancelled) == 0 && header.get(JAVA_INT, ticks) == 70,
                "another plugin's burn time and its taking a cancelling back stay");
        fire.run(EventPriority.HIGH);
        check(seen.equals(List.of(70)) && header.get(JAVA_INT, ticks) == 140, "a listener changes it: " + seen);
        for (RegisteredListener l : handlers.getRegisteredListeners()) handlers.unregister(l);
    }

    /** A stack without the item types only a server has. */
    private static final class Stack extends org.bukkit.inventory.ItemStack {
        @Override
        public boolean isEmpty() {
            return false;
        }

        @Override
        public boolean containsEnchantment(org.bukkit.enchantments.Enchantment e) {
            return false;
        }

        @Override
        public org.bukkit.inventory.ItemStack clone() {
            return this;
        }

        @Override
        public boolean equals(Object o) {
            return this == o;
        }

        @Override
        public int hashCode() {
            return 1;
        }
    }

    /** Another plugin decides between two stages whether a dying player keeps its inventory: nothing twice, nothing lost. */
    private static void death(org.bukkit.plugin.Plugin plugin) {
        var stack = new Stack();
        var inventory = java.lang.reflect.Proxy.newProxyInstance(
                SelfTestForeign.class.getClassLoader(),
                new Class<?>[] {org.bukkit.inventory.PlayerInventory.class},
                (proxy, m, a) -> new org.bukkit.inventory.ItemStack[] {null, stack});
        var health = java.lang.reflect.Proxy.newProxyInstance(
                SelfTestForeign.class.getClassLoader(),
                new Class<?>[] {org.bukkit.attribute.AttributeInstance.class},
                (proxy, m, a) -> 20.0);
        // Its keep_inventory is off.
        var world = java.lang.reflect.Proxy.newProxyInstance(
                SelfTestForeign.class.getClassLoader(),
                new Class<?>[] {org.bukkit.World.class},
                (proxy, m, a) -> m.getName().equals("getGameRuleValue") ? false : null);
        var player = (org.bukkit.entity.Player) java.lang.reflect.Proxy.newProxyInstance(
                SelfTestForeign.class.getClassLoader(),
                new Class<?>[] {org.bukkit.entity.Player.class},
                (proxy, m, a) -> switch (m.getName()) {
                    case "getInventory" -> inventory;
                    case "getWorld" -> world;
                    case "getLevel" -> 3;
                    case "getAttribute" -> health;
                    case "getUniqueId" -> new java.util.UUID(1, 2);
                    default -> null;
                });
        long keep = SoulEvents.PlayerDeathEvent.keep_inventory;
        long exp = SoulEvents.PlayerDeathEvent.experience;
        long fate = SoulEvents.PlayerDeathEvent.level_fate;
        var header = Arena.ofAuto().allocate(SoulEvents.PlayerDeathEvent.SIZE);
        header.set(JAVA_INT, exp, 21);
        header.set(java.lang.foreign.ValueLayout.JAVA_DOUBLE, SoulEvents.PlayerDeathEvent.revive_health, 20);
        var handlers = org.bukkit.event.entity.EntityDeathEvent.getHandlerList();
        org.bukkit.event.entity.PlayerDeathEvent[] death = {null};
        on(plugin, handlers, EventPriority.LOWEST, e -> death[0] = (org.bukkit.event.entity.PlayerDeathEvent) e);
        var state = DyingEvents.player(header, player, null, new ArrayList<>(List.of(stack)));
        state.run(EventPriority.LOWEST);
        check(header.get(JAVA_INT, keep) == 0 && header.get(JAVA_INT, exp) == 21, "nobody decided yet");
        header.set(JAVA_INT, keep, 1);
        state.run(EventPriority.NORMAL);
        check(
                header.get(JAVA_INT, keep) == 1
                        && header.get(JAVA_INT, exp) == 0
                        && death[0].getKeepInventory()
                        && death[0].getKeepLevel()
                        && death[0].getDrops().isEmpty(),
                "a kept inventory does not drop as well");
        var added = new Stack();
        death[0].getDrops().add(added);
        header.set(JAVA_INT, keep, 0);
        state.run(EventPriority.HIGH);
        check(
                header.get(JAVA_INT, keep) == 0
                        && header.get(JAVA_INT, exp) == 21
                        && death[0].getDrops().equals(List.of(added, stack)),
                "an inventory that is not kept drops, with what a listener added");
        header.set(JAVA_INT, keep, 1);
        state.run(EventPriority.MONITOR);
        state.done();
        check(
                header.get(JAVA_INT, fate) == SoulEvents.LEVEL_FATE_KEEP && header.get(JAVA_INT, exp) == 0,
                "the level goes with the inventory");
        for (RegisteredListener l : handlers.getRegisteredListeners()) handlers.unregister(l);
    }

    /** Lengths, sizes and nesting of a client's NBT beyond Vanilla's limits are refused. */
    static void nbt() {
        byte[] huge = {7, 0x7f, (byte) 0xff, (byte) 0xff, (byte) 0xff};
        byte[] list = {9, 1, 0x7f, (byte) 0xff, (byte) 0xff, (byte) 0xff};
        byte[] typeless = {9, 0, 0, 0, 0, 1, 0};
        for (byte[] bad : List.of(huge, list, typeless)) {
            check(
                    SelfTest.refuses(() -> BinaryNbt.readNetwork(bad, 32768, 16), RuntimeException.class),
                    "NBT length refused");
        }
        Object nested = 1;
        for (int i = 0; i < 16; i++) nested = List.of(nested);
        byte[] deep = BinaryNbt.writeNetwork(nested);
        byte[] deeper = BinaryNbt.writeNetwork(List.of(nested));
        check(
                BinaryNbt.readNetwork(deep, 32768, 16) != null
                        && SelfTest.refuses(() -> BinaryNbt.readNetwork(deeper, 32768, 16), RuntimeException.class),
                "16 levels are read, 17 are not");
        byte[] fits = BinaryNbt.writeNetwork(new byte[32768 - 24]);
        byte[] big = BinaryNbt.writeNetwork(new byte[32768 - 23]);
        check(
                BinaryNbt.readNetwork(fits, 32768, 16) != null
                        && SelfTest.refuses(() -> BinaryNbt.readNetwork(big, 32768, 16), RuntimeException.class),
                "32768 bytes as Vanilla counts them");
    }
}

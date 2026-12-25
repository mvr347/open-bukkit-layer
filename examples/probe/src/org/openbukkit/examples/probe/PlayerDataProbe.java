// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit.examples.probe;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentSkipListMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Registry;
import org.bukkit.Statistic;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * A player's persistent data (values of several types set, and read back as text) with the state
 * data sync plugins carry besides it: level, effects, ender chest, maximum health.
 */
final class PlayerDataProbe {
    private static final NamespacedKey TEXT = new NamespacedKey("probe", "text");
    private static final NamespacedKey NUMBER = new NamespacedKey("probe", "number");
    private static final NamespacedKey LONGS = new NamespacedKey("probe", "longs");
    private static final NamespacedKey NESTED = new NamespacedKey("probe", "nested");
    private static final NamespacedKey NAMES = new NamespacedKey("probe", "names");

    private PlayerDataProbe() {}

    /**
     * {@code player_data_set <name>} sets the values, {@code player_data <name>} reads them. {@code
     * player_data_watch <name>} reads them on another thread whenever the player quits or changes
     * worlds from now on, as plugins that save players do; {@code player_data_seen <name>} answers
     * what those threads read.
     */
    static Object query(String kind, String[] a) {
        if (kind.equals("player_data_watch")) {
            Watch.of(a[0]);
            return "watching";
        }
        if (kind.equals("player_data_seen")) {
            return Watch.of(a[0]).seen();
        }
        Player player = Bukkit.getPlayerExact(a[0]);
        return kind.equals("player_data_set") ? set(player) : read(player);
    }

    private static Object set(Player player) {
        if (player == null) {
            return null;
        }
        PersistentDataContainer data = player.getPersistentDataContainer();
        data.set(TEXT, PersistentDataType.STRING, "kept \"quoted\" text");
        data.set(NUMBER, PersistentDataType.INTEGER, 42);
        data.set(LONGS, PersistentDataType.LONG_ARRAY, new long[] {1L, -2L, Long.MAX_VALUE});
        PersistentDataContainer nested = data.getAdapterContext().newPersistentDataContainer();
        nested.set(NUMBER, PersistentDataType.DOUBLE, 1.5);
        nested.set(TEXT, PersistentDataType.STRING, "inner");
        data.set(NESTED, PersistentDataType.TAG_CONTAINER, nested);
        data.set(NAMES, PersistentDataType.LIST.strings(), List.of("a", "b"));
        return read(player);
    }

    private static Object read(Player player) {
        if (player == null) {
            return null;
        }
        PersistentDataContainer data = player.getPersistentDataContainer();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put(
                "keys",
                data.getKeys().stream().map(NamespacedKey::toString).sorted().toList());
        out.put("text", data.get(TEXT, PersistentDataType.STRING));
        out.put("number", data.get(NUMBER, PersistentDataType.INTEGER));
        long[] longs = data.get(LONGS, PersistentDataType.LONG_ARRAY);
        out.put("longs", longs == null ? null : Arrays.toString(longs));
        PersistentDataContainer nested = data.get(NESTED, PersistentDataType.TAG_CONTAINER);
        out.put(
                "nested",
                nested == null
                        ? null
                        : nested.get(NUMBER, PersistentDataType.DOUBLE) + " "
                                + nested.get(TEXT, PersistentDataType.STRING));
        out.put("names", data.get(NAMES, PersistentDataType.LIST.strings()));
        out.put("level", player.getLevel());
        out.put(
                "effects",
                player.getActivePotionEffects().stream()
                        .map(e -> e.getType().getKey() + " " + e.getAmplifier())
                        .sorted()
                        .toList());
        ItemStack ender = player.getEnderChest().getItem(0);
        out.put("ender", ender == null ? null : ender.getType().getKey() + " " + ender.getAmount());
        AttributeInstance max = player.getAttribute(Attribute.MAX_HEALTH);
        out.put("max_health", max == null ? null : max.getBaseValue());
        return out;
    }

    /** Reads a player on other threads during and after its quits and world changes. */
    private static final class Watch implements Listener {
        private static final Map<String, Watch> ALL = new ConcurrentHashMap<>();
        private final String name;
        private final Map<String, Object> seen = new ConcurrentSkipListMap<>();
        private final AtomicInteger events = new AtomicInteger();
        private final List<Thread> readers = new CopyOnWriteArrayList<>();

        private Watch(String name) {
            this.name = name;
        }

        static Watch of(String name) {
            return ALL.computeIfAbsent(name, n -> {
                Watch watch = new Watch(n);
                Bukkit.getPluginManager().registerEvents(watch, JavaPlugin.getProvidingPlugin(Watch.class));
                return watch;
            });
        }

        Object seen() {
            for (Thread reader : readers) {
                try {
                    reader.join(5000);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            return new LinkedHashMap<>(seen);
        }

        @EventHandler
        public void onQuit(PlayerQuitEvent event) {
            read("quit", event.getPlayer());
        }

        @EventHandler
        public void onWorld(PlayerChangedWorldEvent event) {
            read("world", event.getPlayer());
        }

        /** One reader starts with the event, one a moment after the player is gone. */
        private void read(String what, Player player) {
            if (!player.getName().equals(name)) {
                return;
            }
            String event = events.incrementAndGet() + " " + what;
            for (int delay : new int[] {0, 400}) {
                Thread reader = new Thread(
                        () -> {
                            try {
                                Thread.sleep(delay);
                            } catch (InterruptedException e) {
                                return;
                            }
                            seen.put(event + (delay == 0 ? " during" : " later"), everything(player));
                        },
                        "player-data-reader");
                readers.add(reader);
                reader.start();
            }
        }

        private static Map<String, Object> everything(Player player) {
            Map<String, Object> out = new LinkedHashMap<>();
            read(out, "data", () -> PlayerDataProbe.read(player));
            read(out, "bytes", () -> player.getPersistentDataContainer().serializeToBytes().length);
            read(out, "inventory", () -> stacks(player.getInventory().getContents()));
            read(out, "ender_chest", () -> stacks(player.getEnderChest().getContents()));
            read(out, "slot", () -> player.getInventory().getHeldItemSlot());
            read(
                    out,
                    "attributes",
                    () -> Registry.ATTRIBUTE.stream()
                            .map(player::getAttribute)
                            .filter(Objects::nonNull)
                            .map(a -> a.getAttribute().getKey() + " " + a.getBaseValue() + " "
                                    + a.getModifiers().size())
                            .sorted()
                            .toList());
            read(
                    out,
                    "effects",
                    () -> player.getActivePotionEffects().stream()
                            .map(e -> e.getType().getKey() + " " + e.getAmplifier())
                            .sorted()
                            .toList());
            read(
                    out,
                    "statistics",
                    () -> player.getStatistic(Statistic.LEAVE_GAME) + " " + player.getStatistic(Statistic.DEATHS)
                            + " " + player.getStatistic(Statistic.MINE_BLOCK, Material.STONE)
                            + " " + player.getStatistic(Statistic.KILL_ENTITY, EntityType.PIG)
                            + " " + (player.getStatistic(Statistic.PLAY_ONE_MINUTE) > 0));
            read(
                    out,
                    "advancements",
                    () -> Stream.of("story/root", "story/mine_stone", "nether/all_effects")
                            .map(id -> {
                                var a = Bukkit.getAdvancement(NamespacedKey.minecraft(id));
                                var p = player.getAdvancementProgress(a);
                                return id + " " + p.isDone() + " "
                                        + p.getAwardedCriteria().stream()
                                                .sorted()
                                                .map(c -> c + "/" + (p.getDateAwarded(c) != null))
                                                .toList()
                                        + " " + p.getRemainingCriteria().size();
                            })
                            .toList());
            // It still grows after the maximum health of the steps.
            read(out, "health", () -> player.getHealth() > 20 && !player.isHealthScaled());
            read(out, "still", () -> player.getVelocity().getX() == 0);
            read(
                    out,
                    "hunger",
                    () -> player.getFoodLevel() > 0 && player.getSaturation() >= 0 && player.getExhaustion() >= 0);
            read(
                    out,
                    "experience",
                    () -> player.getLevel() + " " + player.getExp() + " " + player.getTotalExperience());
            read(out, "mode", () -> player.getGameMode() + " " + player.getAllowFlight() + " " + player.isFlying());
            read(
                    out,
                    "place",
                    () -> player.getLocation().getWorld().getName() + " "
                            + player.getWorld().getName());
            return out;
        }

        private static List<String> stacks(ItemStack[] all) {
            return Arrays.stream(all)
                    .filter(s -> s != null && !s.isEmpty())
                    .map(s -> s.getType().getKey() + " " + s.getAmount())
                    .toList();
        }

        private static void read(Map<String, Object> out, String what, Callable<Object> read) {
            try {
                out.put(what, read.call());
            } catch (Exception e) {
                out.put(what, "failed: " + e);
            }
        }
    }
}

// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.spawner.Spawner;

/** The timing, ranges and item of ordinary and minecart spawners, over their {@code BaseSpawner} data. */
public interface VSpawnerTimes extends VSpawnerData, Spawner {
    /** Where the spawner is: its block's corner or the minecart. */
    Location getLocation();

    private int number(String key, int fallback) {
        return spawnTag(key) instanceof Number n ? n.intValue() : fallback;
    }

    @Override
    default void setSpawnedItem(ItemStack item) {
        if (item == null || item.isEmpty()) {
            throw new IllegalArgumentException("Item cannot be empty");
        }
        Map<String, Object> entity = new LinkedHashMap<>();
        entity.put("id", "minecraft:item");
        entity.put("Item", VTileState.itemNbt(item));
        spawnTag("SpawnData", new LinkedHashMap<>(Map.of("entity", entity)));
        spawnTag("SpawnPotentials", List.of());
    }

    @Override
    default int getDelay() {
        return number("Delay", 20);
    }

    @Override
    default void setDelay(int delay) {
        spawnTag("Delay", (short) delay);
    }

    @Override
    default int getMinSpawnDelay() {
        return number("MinSpawnDelay", 200);
    }

    @Override
    default void setMinSpawnDelay(int delay) {
        if (delay > getMaxSpawnDelay()) {
            throw new IllegalArgumentException("Minimum Spawn Delay must be less than or equal to Maximum Spawn Delay");
        }
        spawnTag("MinSpawnDelay", (short) delay);
    }

    @Override
    default int getMaxSpawnDelay() {
        return number("MaxSpawnDelay", 800);
    }

    @Override
    default void setMaxSpawnDelay(int delay) {
        if (delay <= 0) {
            throw new IllegalArgumentException("Maximum Spawn Delay must be greater than 0.");
        }
        if (delay < getMinSpawnDelay()) {
            throw new IllegalArgumentException(
                    "Maximum Spawn Delay must be greater than or equal to Minimum Spawn Delay");
        }
        spawnTag("MaxSpawnDelay", (short) delay);
    }

    @Override
    default int getSpawnCount() {
        return number("SpawnCount", 4);
    }

    @Override
    default void setSpawnCount(int count) {
        if (count < 0) {
            throw new IllegalArgumentException("Spawn count must be greater than or equal to 0");
        }
        spawnTag("SpawnCount", (short) count);
    }

    @Override
    default int getMaxNearbyEntities() {
        return number("MaxNearbyEntities", 6);
    }

    @Override
    default void setMaxNearbyEntities(int max) {
        spawnTag("MaxNearbyEntities", (short) max);
    }

    @Override
    default int getRequiredPlayerRange() {
        return number("RequiredPlayerRange", 16);
    }

    @Override
    default void setRequiredPlayerRange(int range) {
        spawnTag("RequiredPlayerRange", (short) range);
    }

    @Override
    default int getSpawnRange() {
        return number("SpawnRange", 4);
    }

    @Override
    default void setSpawnRange(int range) {
        spawnTag("SpawnRange", (short) range);
    }

    @Override
    default boolean isActivated() {
        double r = getRequiredPlayerRange();
        Location center = getLocation().toCenterLocation();
        for (Player p : center.getWorld().getPlayers()) {
            if (!p.isDead()
                    && p.getGameMode() != org.bukkit.GameMode.SPECTATOR
                    && p.getLocation().distanceSquared(center) < r * r) {
                return true;
            }
        }
        return false;
    }

    @Override
    default void resetTimer() {
        int min = getMinSpawnDelay();
        int max = getMaxSpawnDelay();
        setDelay(
                max <= min
                        ? min
                        : min + java.util.concurrent.ThreadLocalRandom.current().nextInt(max - min));
    }
}

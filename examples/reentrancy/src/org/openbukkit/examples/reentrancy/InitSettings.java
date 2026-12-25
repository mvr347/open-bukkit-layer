// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit.examples.reentrancy;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import org.bukkit.Difficulty;
import org.bukkit.GameRules;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.SpawnCategory;

/**
 * The settings plugins make in {@code WorldInitEvent}, before the world has a chunk: each is
 * read, set and read again there, and read once more after the world was created.
 */
final class InitSettings {
    private final Map<String, Supplier<Object>> reads = new LinkedHashMap<>();
    private final Map<String, Runnable> writes = new LinkedHashMap<>();
    private final Map<String, List<String>> seen = new LinkedHashMap<>();

    @SuppressWarnings({"deprecation", "removal"})
    InitSettings(World w) {
        for (SpawnCategory c : SpawnCategory.values()) {
            if (c == SpawnCategory.MISC) {
                continue;
            }
            int n = c.ordinal();
            add("limit " + c, () -> w.getSpawnLimit(c), () -> w.setSpawnLimit(c, 20 + n));
            add("ticks " + c, () -> w.getTicksPerSpawns(c), () -> w.setTicksPerSpawns(c, 40 + n));
        }
        add("spawn flags", () -> w.getAllowMonsters() + "/" + w.getAllowAnimals(), () -> w.setSpawnFlags(false, false));
        add("difficulty", w::getDifficulty, () -> w.setDifficulty(Difficulty.HARD));
        add(
                "rule advance_time",
                () -> w.getGameRuleValue(GameRules.ADVANCE_TIME),
                () -> w.setGameRule(GameRules.ADVANCE_TIME, false));
        add(
                "rule advance_weather",
                () -> w.getGameRuleValue(GameRules.ADVANCE_WEATHER),
                () -> w.setGameRule(GameRules.ADVANCE_WEATHER, false));
        add(
                "rule random_tick_speed",
                () -> w.getGameRuleValue(GameRules.RANDOM_TICK_SPEED),
                () -> w.setGameRule(GameRules.RANDOM_TICK_SPEED, 7));
        add("pvp", w::getPVP, () -> w.setPVP(false));
        add("keep spawn", w::getKeepSpawnInMemory, () -> w.setKeepSpawnInMemory(false));
        add("auto save", w::isAutoSave, () -> w.setAutoSave(false));
        add("hardcore", w::isHardcore, () -> w.setHardcore(true));
        add("view distance", w::getViewDistance, () -> w.setViewDistance(5));
        add("simulation distance", w::getSimulationDistance, () -> w.setSimulationDistance(4));
        // The time runs on in a world that advances it: only whether it was taken counts.
        add("time", () -> w.getTime() / 1000, () -> w.setTime(6000));
        add("storm", w::hasStorm, () -> w.setStorm(true));
        add("thunder", w::isThundering, () -> w.setThundering(true));
        add("weather duration", () -> w.getWeatherDuration() / 1000, () -> w.setWeatherDuration(12_000));
        add(
                "border size",
                () -> w.getWorldBorder().getSize(),
                () -> w.getWorldBorder().setSize(300));
        add(
                "border center",
                () -> xz(w.getWorldBorder().getCenter()),
                () -> w.getWorldBorder().setCenter(8, -8));
        add(
                "border warning",
                () -> w.getWorldBorder().getWarningDistance(),
                () -> w.getWorldBorder().setWarningDistance(9));
        add("spawn", () -> xz(w.getSpawnLocation()), () -> w.setSpawnLocation(3, 70, 4));
        add("void damage", w::getVoidDamageAmount, () -> w.setVoidDamageAmount(8));
        add("players", () -> w.getPlayers().size(), () -> {});
        add("entities", () -> w.getEntities().size(), () -> {});
        add("loaded chunks", () -> w.getLoadedChunks().length, () -> {});
        add("force loaded", () -> w.getForceLoadedChunks().size(), () -> {});
    }

    private static String xz(Location l) {
        return l.getX() + " " + l.getZ();
    }

    private void add(String name, Supplier<Object> read, Runnable write) {
        reads.put(name, read);
        writes.put(name, write);
    }

    /** Inside the event: every setting read, set and read again. */
    void init() {
        for (String name : reads.keySet()) {
            List<String> values = new ArrayList<>();
            seen.put(name, values);
            values.add(read(name));
            try {
                writes.get(name).run();
                values.add("set");
            } catch (RuntimeException e) {
                values.add("set failed: " + e);
            }
            values.add(read(name));
        }
    }

    /** Whether each setting held: what it was, what it was after setting it and what it is now. */
    List<String> report() {
        List<String> lines = new ArrayList<>();
        seen.forEach((name, values) -> lines.add(name + ": " + String.join(", ", values) + ", now " + read(name)));
        return lines;
    }

    private String read(String name) {
        try {
            return String.valueOf(reads.get(name).get());
        } catch (RuntimeException e) {
            return "failed: " + e;
        }
    }
}

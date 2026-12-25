// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.JAVA_INT;

import java.lang.foreign.MemorySegment;
import org.bukkit.Location;
import org.openbukkit.abi.*;
import org.openbukkit.jvm.Native;

/** A world's weather, game rules and dimension type (its data pack entry). */
public abstract class VWorldRules extends org.bukkit.craftbukkit.CraftWorld {
    final int id;
    final long handle;
    final String key;

    protected VWorldRules(long handle, String key) {
        this.id = Native.index(handle);
        this.handle = handle;
        this.key = key;
    }

    final MemorySegment nativeWorld() {
        return Native.scratchKept().world(handle);
    }

    // ----- Weather and game rules

    /** The server's weather record (the same for every world, as in Vanilla). */
    private MemorySegment weather() {
        var s = Native.scratch();
        long size = NativeProps.hasWeatherFlags() ? SoulWorlds.WeatherInfo.SIZE : SoulWorlds.WeatherInfo.raining;
        MemorySegment out = s.alloc(size);
        out.set(JAVA_INT, SoulWorlds.WeatherInfo.size, (int) size);
        Ctx.check(SoulWorlds.weather(Native.plugin, nativeWorld(), out), "World weather");
        return out;
    }

    @Override
    public boolean hasStorm() {
        if (NativeProps.hasWeatherFlags()) {
            return weather().get(JAVA_INT, SoulWorlds.WeatherInfo.raining) != 0;
        }
        return weather().get(JAVA_INT, SoulWorlds.WeatherInfo.weather) != SoulWorlds.WEATHER_CLEAR;
    }

    /** The thunder flag, as on Paper also while it does not rain (worlds 1.12). */
    @Override
    public boolean isThundering() {
        if (NativeProps.hasWeatherFlags()) {
            return weather().get(JAVA_INT, SoulWorlds.WeatherInfo.thundering) != 0;
        }
        return weather().get(JAVA_INT, SoulWorlds.WeatherInfo.weather) == SoulWorlds.WEATHER_THUNDER;
    }

    /** {@code world_prop.RAINING} and {@code THUNDERING} of worlds 1.12. */
    private static final int RAINING = 8;

    private static final int THUNDERING = 9;

    @Override
    public boolean isClearWeather() {
        return !hasStorm() && !isThundering();
    }

    @Override
    public int getWeatherDuration() {
        return weather().get(JAVA_INT, SoulWorlds.WeatherInfo.rain_time);
    }

    @Override
    public int getThunderDuration() {
        return weather().get(JAVA_INT, SoulWorlds.WeatherInfo.thunder_time);
    }

    @Override
    public int getClearWeatherDuration() {
        return weather().get(JAVA_INT, SoulWorlds.WeatherInfo.clear_time);
    }

    @Override
    public void setClearWeatherDuration(int duration) {
        Ctx.check(setWeather(SoulWorlds.WEATHER_CLEAR, Math.max(duration, 0)), "World.setClearWeatherDuration");
    }

    @Override
    public void setStorm(boolean storm) {
        if (storm != hasStorm()) PaperRefusals.syncEvent("WeatherChangeEvent");
        boolean thunder = isThundering();
        if (storm != hasStorm()
                && Events.listens(org.bukkit.event.weather.WeatherChangeEvent.class)
                && !new org.bukkit.event.weather.WeatherChangeEvent(
                                this, storm, org.bukkit.event.weather.WeatherChangeEvent.Cause.PLUGIN)
                        .callEvent()) {
            return;
        }
        if (NativeProps.hasWeatherFlags()) {
            // As Paper: the thunder flag stays, the rain and clear durations start at 0.
            NativeProps.setWorld(this, RAINING, () -> NativeProps.flag(storm), "World.setStorm");
            return;
        }
        // The host knows clear, rain and thunder (thunder rains): rain keeps a thunderstorm. As
        // Paper, the durations start at 0 (Vanilla's weather cycle picks new ones).
        Ctx.check(
                setWeather(
                        !storm
                                ? SoulWorlds.WEATHER_CLEAR
                                : thunder ? SoulWorlds.WEATHER_THUNDER : SoulWorlds.WEATHER_RAIN,
                        0),
                "World.setStorm");
    }

    /** Thunder off leaves the rain, as on Paper; thunder on rains (the host's thunder is a thunderstorm). */
    @Override
    public void setThundering(boolean thundering) {
        if (thundering != isThundering()) PaperRefusals.syncEvent("ThunderChangeEvent");
        if (thundering != isThundering()
                && Events.listens(org.bukkit.event.weather.ThunderChangeEvent.class)
                && !new org.bukkit.event.weather.ThunderChangeEvent(
                                this, thundering, org.bukkit.event.weather.ThunderChangeEvent.Cause.PLUGIN)
                        .callEvent()) {
            return;
        }
        if (NativeProps.hasWeatherFlags()) {
            // As Paper: the rain flag stays, the thunder and clear durations start at 0.
            NativeProps.setWorld(this, THUNDERING, () -> NativeProps.flag(thundering), "World.setThundering");
            return;
        }
        Ctx.check(
                setWeather(
                        thundering
                                ? SoulWorlds.WEATHER_THUNDER
                                : hasStorm() ? SoulWorlds.WEATHER_RAIN : SoulWorlds.WEATHER_CLEAR,
                        0),
                "World.setThundering");
    }

    private int setWeather(int weather, int duration) {
        Native.scratch();
        return SoulWorlds.set_weather(Native.plugin, nativeWorld(), weather, duration);
    }

    private static String ruleName(org.bukkit.GameRule<?> rule) {
        return rule.getKey().getKey();
    }

    /** The rule's value as text, null when the world has no such rule. */
    String ruleText(String name) {
        var s = Native.scratch();
        MemorySegment world = nativeWorld();
        MemorySegment rule = s.str(name);
        MemorySegment out = s.strBuf(64);
        int status = SoulWorlds.game_rule(Native.plugin, world, rule, out);
        if (status == SoulCore.STATUS_NOT_FOUND) {
            WorldApi.info(id);
            return null;
        }
        Ctx.check(status, "World game rule " + name);
        String value = Native.string(out, true);
        if (value == null || value.isBlank()) throw new IllegalStateException("Missing game rule value");
        return value;
    }

    boolean booleanRule(String name) {
        String value = ruleText(name);
        if ("true".equals(value)) return true;
        if ("false".equals(value)) return false;
        throw new IllegalStateException("Missing or invalid world rule " + name);
    }

    @Override
    @SuppressWarnings("unchecked")
    public <T> T getGameRuleValue(org.bukkit.GameRule<T> rule) {
        if (rule instanceof LegacyGameRule<?, T> legacy) {
            return (T) legacy.toLegacy(getGameRuleValue(legacy.modern));
        }
        String text = ruleText(ruleName(rule));
        if (text == null) {
            return null;
        }
        text = text.strip();
        return (T)
                (text.equals("true") || text.equals("false")
                        ? (Object) Boolean.valueOf(text)
                        : (Object) Integer.valueOf(text));
    }

    @Override
    @SuppressWarnings("deprecation")
    public String getGameRuleValue(String rule) {
        if (rule == null) {
            return null;
        }
        String text = ruleText(rule);
        if (text == null) {
            // as Paper: a name that is no game rule is an error, not a missing value
            throw new IllegalArgumentException("Unknown game rule: " + rule);
        }
        return text;
    }

    @Override
    public <T> boolean setGameRule(org.bukkit.GameRule<T> rule, T value) {
        if (rule instanceof LegacyGameRule<?, T> legacy) {
            return setGameRuleValue(ruleName(legacy.modern), String.valueOf(legacy.toModern(value)));
        }
        PaperRefusals.syncEvent("PaperWorldGameRuleChangeEvent");
        return setRule(rule, ruleName(rule), String.valueOf(value));
    }

    /** As Paper: {@code WorldGameRuleChangeEvent} (no sender) before the rule changes, with its value. */
    private boolean setRule(org.bukkit.GameRule<?> rule, String name, String value) {
        String text = ApiEvents.gameRule(this, rule, value);
        if (text == null) {
            return false;
        }
        var s = Native.scratch();
        return SoulWorlds.set_game_rule(Native.plugin, nativeWorld(), s.str(name), s.str(text)) == SoulCore.STATUS_OK;
    }

    @Override
    @SuppressWarnings("deprecation")
    public boolean setGameRuleValue(String rule, String value) {
        if (rule == null || value == null) {
            return false;
        }
        org.bukkit.NamespacedKey key = org.bukkit.NamespacedKey.fromString(rule);
        return setRule(key == null ? null : org.bukkit.Registry.GAME_RULE.get(key), rule, value);
    }

    @Override
    @SuppressWarnings("deprecation")
    public boolean isGameRule(String rule) {
        return rule != null && ruleText(rule) != null;
    }

    // ----- The dimension type (its data pack entry)

    private volatile com.google.gson.JsonObject dimension;

    /** The border warning time a plugin set last in ticks (Paper keeps ticks, the server whole seconds); -1 for none. */
    volatile int borderWarningTicks = -1;
    /** An entry of a data-driven registry as its JSON; empty when the server does not have it. */
    static com.google.gson.JsonObject registryEntry(String registry, String key) {
        var s = Native.scratch();
        String json =
                Native.readString(buf -> SoulData.registry_entry(Native.plugin, s.str(registry), s.str(key), buf));
        if (json != null && com.google.gson.JsonParser.parseString(json) instanceof com.google.gson.JsonObject o) {
            return o;
        }
        return new com.google.gson.JsonObject();
    }

    private com.google.gson.JsonObject dimension() {
        com.google.gson.JsonObject d = dimension;
        if (d == null) {
            String type = WorldApi.info(id).dimensionType();
            d = registryEntry("minecraft:dimension_type", type);
            if (d.isEmpty()) throw new IllegalStateException("Unavailable dimension type " + type);
            dimension = d;
        }
        return d;
    }

    /** The clock of the dimension type ({@code default_clock}), null for none (the nether's). */
    @Override
    public io.papermc.paper.world.WorldClock getDefaultClock() {
        com.google.gson.JsonElement e = dimension().get("default_clock");
        org.bukkit.NamespacedKey k =
                e != null && e.isJsonPrimitive() ? org.bukkit.NamespacedKey.fromString(e.getAsString()) : null;
        if (k == null) {
            return null;
        }
        io.papermc.paper.world.WorldClock clock = io.papermc.paper.registry.RegistryAccess.registryAccess()
                .getRegistry(io.papermc.paper.registry.RegistryKey.WORLD_CLOCK)
                .get(k);
        return clock != null ? clock : new org.openbukkit.registry.KeyedClock(k);
    }

    private boolean dimensionFlag(String field, boolean fallback) {
        com.google.gson.JsonElement e = dimension().get(field);
        return e != null && e.isJsonPrimitive() ? e.getAsBoolean() : fallback;
    }

    /** An environment attribute of the dimension type ({@code minecraft:gameplay/...}). */
    private com.google.gson.JsonElement attribute(String name) {
        return dimension().get("attributes") instanceof com.google.gson.JsonObject a ? a.get(name) : null;
    }

    private boolean attributeFlag(String name, boolean fallback) {
        com.google.gson.JsonElement e = attribute(name);
        return e != null && e.isJsonPrimitive() ? e.getAsBoolean() : fallback;
    }

    /** Piglins and hoglins turn into zombies here (the {@code piglins_zombify} attribute). */
    boolean piglinsZombify() {
        return attributeFlag("minecraft:gameplay/piglins_zombify", true);
    }

    @Override
    public boolean hasSkyLight() {
        return dimensionFlag("has_skylight", true);
    }

    @Override
    public boolean hasCeiling() {
        return dimensionFlag("has_ceiling", false);
    }

    @Override
    public boolean isFixedTime() {
        return dimensionFlag("has_fixed_time", false);
    }

    /** Water evaporates (the {@code water_evaporates} attribute). */
    @Override
    public boolean isUltraWarm() {
        return attributeFlag("minecraft:gameplay/water_evaporates", false);
    }

    /** Nether portals spawn zombified piglins (the {@code nether_portal_spawns_piglin} attribute). */
    @Override
    public boolean isNatural() {
        return attributeFlag("minecraft:gameplay/nether_portal_spawns_piglin", false);
    }

    /** Players can sleep in beds at some time (the {@code bed_rule} attribute). */
    @Override
    public boolean isBedWorks() {
        return !(attribute("minecraft:gameplay/bed_rule") instanceof com.google.gson.JsonObject rule
                && rule.get("can_sleep") != null
                && "never".equals(rule.get("can_sleep").getAsString()));
    }

    /** Piglins do not turn into zombified piglins (the {@code piglins_zombify} attribute). */
    @Override
    public boolean isPiglinSafe() {
        return !attributeFlag("minecraft:gameplay/piglins_zombify", true);
    }

    @Override
    public boolean isRespawnAnchorWorks() {
        return attributeFlag("minecraft:gameplay/respawn_anchor_works", false);
    }

    @Override
    public boolean hasRaids() {
        return attributeFlag("minecraft:gameplay/can_start_raid", true);
    }

    @Override
    public java.util.List<org.bukkit.Raid> getRaids() {
        return VRaid.list((VWorld) this);
    }

    @Override
    public org.bukkit.Raid getRaid(int id) {
        return VRaid.byId((VWorld) this, id);
    }

    @Override
    public org.bukkit.Raid locateNearestRaid(Location location, int radius) {
        return VRaid.nearest((VWorld) this, location, radius);
    }

    /** The blocks fire burns on forever (the block tag the dimension type names). */
    @Override
    public java.util.Set<org.bukkit.Material> getInfiniburn() {
        com.google.gson.JsonElement e = dimension().get("infiniburn");
        java.util.Set<org.bukkit.Material> out = java.util.EnumSet.noneOf(org.bukkit.Material.class);
        if (e != null && e.isJsonPrimitive()) {
            for (String id : org.openbukkit.registry.VTag.members(
                    "minecraft:block", e.getAsString().replace("#", ""))) {
                org.bukkit.Material m = org.bukkit.Material.matchMaterial(id);
                if (m != null) {
                    out.add(m);
                }
            }
        }
        return out;
    }

    /** The base temperature of the biome at a position (its data pack entry), without height effects. */
    @Override
    public double getTemperature(int x, int y, int z) {
        com.google.gson.JsonElement e = registryEntry(
                        "minecraft:worldgen/biome", getBiome(x, y, z).getKey().toString())
                .get("temperature");
        if (e == null || !e.isJsonPrimitive()) throw new IllegalStateException("Unavailable biome temperature");
        return e.getAsDouble();
    }

    /** The downfall of the biome at a position (its data pack entry). */
    @Override
    public double getHumidity(int x, int y, int z) {
        com.google.gson.JsonElement e = registryEntry(
                        "minecraft:worldgen/biome", getBiome(x, y, z).getKey().toString())
                .get("downfall");
        if (e == null || !e.isJsonPrimitive()) throw new IllegalStateException("Unavailable biome downfall");
        return e.getAsDouble();
    }
}

// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.JAVA_INT;

import java.lang.foreign.MemorySegment;
import java.util.UUID;
import org.bukkit.entity.Player;
import org.openbukkit.abi.*;
import org.openbukkit.jvm.Native;

/** A player's properties as the server keeps them (read and written), its statistics, food, experience and hands. */
public abstract class VPlayerProps extends org.bukkit.craftbukkit.entity.CraftPlayer implements Player {
    protected VPlayerProps(VWorld world, UUID uuid) {
        super(world, uuid);
    }

    volatile String name;
    volatile int heldSlot = -1;
    final java.util.Map<Integer, Double> cachedProps = new java.util.concurrent.ConcurrentHashMap<>();
    final java.util.Map<String, Integer> cachedStatistics = new java.util.concurrent.ConcurrentHashMap<>();

    /** Re-declared with Player's return type: {@link VPlayer} implements it. */
    @Override
    public abstract org.bukkit.entity.Player.Spigot spigot();

    /** Global roster data for this session. Keep any scratch arguments of the caller. */
    MemorySegment info() {
        requireSession();
        var s = Native.scratchKept();
        MemorySegment info = s.alloc(SoulPlayers.PlayerInfo.SIZE);
        info.set(JAVA_INT, SoulPlayers.PlayerInfo.size, (int) SoulPlayers.PlayerInfo.SIZE);
        Ctx.check(SoulPlayers.info(Native.plugin, s.uuid(uuid), info), "Player info");
        requireSession();
        return info;
    }

    void requireSession() {
        if (!isValid()) {
            throw new IllegalStateException("Player session is no longer active");
        }
    }

    /** Keep a read-modify-write operation together on the owner, including the session check. */
    <T> T live(java.util.function.Supplier<T> action) {
        requireSession();
        if (Ctx.asyncTask()) {
            int id = worldId();
            return Layer.server.scheduler.onWorldAndWait(id, () -> {
                if (worldId() != id) {
                    throw new IllegalStateException("Player changed worlds");
                }
                requireSession();
                return action.get();
            });
        }
        return action.get();
    }

    void change(Runnable action) {
        live(() -> {
            action.run();
            return null;
        });
    }

    /** A client request may run later, but only for its original session and world. */
    void request(java.util.function.IntSupplier call, String what) {
        requireSession();
        if (Ctx.mine()) {
            int status = call.getAsInt();
            if (status != SoulCore.status.WRONG_OWNER) {
                Ctx.check(status, what);
                return;
            }
        }
        int id = worldId();
        Layer.server.scheduler.onWorld(id, () -> {
            if (!leaving && isOnline() && worldId() == id) {
                Ctx.check(call.getAsInt(), what);
            }
        });
    }

    /** What the client last reported in {@code client_information}; null before it said. */
    volatile ClientEvents.Options clientOptions;

    ClientEvents.Options options() {
        ClientEvents.Options o = clientOptions;
        return o == null ? ClientEvents.Options.DEFAULT : o;
    }

    // Food regeneration and starvation rates (soulshale.entities 1.3); a server without them runs
    // Vanilla's fixed 10, 80 and 80 ticks.

    /**
     * Whether the server keeps per-player food rates (asked once the first rate is used), and
     * their properties (soulshale.entities 1.3, newer than the generated bindings).
     */
    private static final class FoodRates {
        static final boolean ON =
                !Native.table(SoulEntities.NAME, SoulEntities.MAJOR, 3).equals(MemorySegment.NULL);
        static final int SATURATED = 80;
        static final int UNSATURATED = 81;
        static final int STARVATION = 82;
    }

    @Override
    public int getSaturatedRegenRate() {
        return foodRate(FoodRates.SATURATED, 10);
    }

    @Override
    public void setSaturatedRegenRate(int ticks) {
        setFoodRate(FoodRates.SATURATED, ticks, 10, "HumanEntity.setSaturatedRegenRate");
    }

    @Override
    public int getUnsaturatedRegenRate() {
        return foodRate(FoodRates.UNSATURATED, 80);
    }

    @Override
    public void setUnsaturatedRegenRate(int ticks) {
        setFoodRate(FoodRates.UNSATURATED, ticks, 80, "HumanEntity.setUnsaturatedRegenRate");
    }

    @Override
    public int getStarvationRate() {
        return foodRate(FoodRates.STARVATION, 80);
    }

    @Override
    public void setStarvationRate(int ticks) {
        setFoodRate(FoodRates.STARVATION, ticks, 80, "HumanEntity.setStarvationRate");
    }

    private int foodRate(int prop, int vanilla) {
        return FoodRates.ON ? (int) get(prop) : vanilla;
    }

    private void setFoodRate(int prop, int ticks, int vanilla, String what) {
        if (FoodRates.ON) {
            set(prop, Math.max(ticks, 0));
        } else if (ticks != vanilla) {
            throw new UnsupportedOperationException(
                    "Open Bukkit Layer: " + what + " is not implemented yet (only Vanilla's " + vanilla + " ticks)");
        }
    }

    @Override
    public void resetPlayerTime() {
        setPlayerTime(0, true);
    }

    @Override
    public void resetPlayerWeather() {
        change(() -> {
            if (getPlayerWeather() != null) {
                set(SoulEntities.prop.PLAYER_WEATHER, 0);
            }
        });
    }

    /** The connection has ended, but the world keeps the player until the quit handlers return. */
    volatile boolean leaving;

    double get(int prop) {
        return live(() -> {
            Native.scratch();
            int[] status = new int[1];
            double value = Api.prop(uuid, prop, status);
            if (status[0] == SoulCore.status.NOT_FOUND) {
                return 0d;
            }
            if (status[0] == SoulCore.status.WRONG_OWNER && Events.depth > 0) {
                Double cached = cachedProps.get(prop);
                return cached != null ? cached : (prop == SoulEntities.prop.PLAYER_FOOD ? 20d : 0d);
            }
            Ctx.check(status[0], "Player property " + prop);
            cachedProps.put(prop, value);
            return value;
        });
    }

    void set(int prop, double value) {
        set(prop, value, false);
    }

    void set(int prop, double value, boolean refusable) {
        change(() -> {
            Native.scratch();
            int status = Api.setProp(uuid, prop, value);
            if (status == SoulCore.status.WRONG_OWNER && Events.depth > 0) {
                int id = worldId();
                cachedProps.put(prop, value);
                Layer.server.scheduler.onWorld(id, () -> {
                    if (!leaving && isOnline() && worldId() == id) {
                        set(prop, value, refusable);
                    }
                });
                return;
            }
            if (!refusable || status != SoulCore.status.ERROR) {
                Ctx.check(status, "Player property " + prop);
                if (status == SoulCore.status.OK) {
                    cachedProps.put(prop, value);
                }
            }
        });
    }

    /** The base entity of a lent player can lack its survival data, including the mandatory XP level. */
    java.util.Map<String, Object> savedPlayer() {
        return live(() -> {
            String snbt = NativeAccess.entityData(this);
            if (snbt == null
                    || !(Snbt.parse(snbt) instanceof java.util.Map<?, ?> data)
                    || !data.containsKey("XpLevel")) {
                throw new IllegalStateException("Player data is unavailable");
            }
            @SuppressWarnings("unchecked")
            var result = (java.util.Map<String, Object>) data;
            return result;
        });
    }

    // ----- Statistics

    private int statistic(String criteria) {
        return live(() -> {
            var s = Native.scratch();
            MemorySegment out = s.alloc(4);
            int status = SoulPlayers.statistic(Ctx.current(), s.uuid(uuid), s.str(criteria), out);
            if ((status == SoulCore.status.WRONG_OWNER && Events.depth > 0)
                    || status == SoulCore.status.NOT_FOUND) {
                return cachedStatistics.getOrDefault(criteria, 0);
            }
            Ctx.check(status, "Player statistic " + criteria);
            int value = out.get(JAVA_INT, 0);
            cachedStatistics.put(criteria, value);
            return value;
        });
    }

    private void statistic(String criteria, int value) {
        if (value < 0) {
            throw new IllegalArgumentException("Value must be greater than or equal to 0");
        }
        change(() -> {
            var s = Native.scratch();
            Ctx.check(
                    SoulPlayers.set_statistic(Ctx.current(), s.uuid(uuid), s.str(criteria), value),
                    "Player statistic " + criteria);
            cachedStatistics.put(criteria, value);
        });
    }

    private void add(String criteria, int amount) {
        if (amount <= 0) {
            throw new IllegalArgumentException("Amount must be greater than 0");
        }
        change(() -> statistic(criteria, (int) Math.min(Integer.MAX_VALUE, (long) statistic(criteria) + amount)));
    }

    private void subtract(String criteria, int amount) {
        if (amount <= 0) {
            throw new IllegalArgumentException("Amount must be greater than 0");
        }
        change(() -> statistic(criteria, statistic(criteria) - amount));
    }

    @Override
    public int getStatistic(org.bukkit.Statistic statistic) {
        return statistic(VStatistics.criteria(statistic));
    }

    @Override
    public int getStatistic(org.bukkit.Statistic statistic, org.bukkit.Material material) {
        return statistic(VStatistics.criteria(statistic, material));
    }

    @Override
    public int getStatistic(org.bukkit.Statistic statistic, org.bukkit.entity.EntityType entityType) {
        return statistic(VStatistics.criteria(statistic, entityType));
    }

    @Override
    public void setStatistic(org.bukkit.Statistic statistic, int newValue) {
        statistic(VStatistics.criteria(statistic), newValue);
    }

    @Override
    public void setStatistic(org.bukkit.Statistic statistic, org.bukkit.Material material, int newValue) {
        statistic(VStatistics.criteria(statistic, material), newValue);
    }

    @Override
    public void setStatistic(org.bukkit.Statistic statistic, org.bukkit.entity.EntityType entityType, int newValue) {
        statistic(VStatistics.criteria(statistic, entityType), newValue);
    }

    @Override
    public void incrementStatistic(org.bukkit.Statistic statistic) {
        add(VStatistics.criteria(statistic), 1);
    }

    @Override
    public void incrementStatistic(org.bukkit.Statistic statistic, int amount) {
        add(VStatistics.criteria(statistic), amount);
    }

    @Override
    public void incrementStatistic(org.bukkit.Statistic statistic, org.bukkit.Material material) {
        add(VStatistics.criteria(statistic, material), 1);
    }

    @Override
    public void incrementStatistic(org.bukkit.Statistic statistic, org.bukkit.Material material, int amount) {
        add(VStatistics.criteria(statistic, material), amount);
    }

    @Override
    public void incrementStatistic(org.bukkit.Statistic statistic, org.bukkit.entity.EntityType entityType) {
        add(VStatistics.criteria(statistic, entityType), 1);
    }

    @Override
    public void incrementStatistic(
            org.bukkit.Statistic statistic, org.bukkit.entity.EntityType entityType, int amount) {
        add(VStatistics.criteria(statistic, entityType), amount);
    }

    @Override
    public void decrementStatistic(org.bukkit.Statistic statistic) {
        subtract(VStatistics.criteria(statistic), 1);
    }

    @Override
    public void decrementStatistic(org.bukkit.Statistic statistic, int amount) {
        subtract(VStatistics.criteria(statistic), amount);
    }

    @Override
    public void decrementStatistic(org.bukkit.Statistic statistic, org.bukkit.Material material) {
        subtract(VStatistics.criteria(statistic, material), 1);
    }

    @Override
    public void decrementStatistic(org.bukkit.Statistic statistic, org.bukkit.Material material, int amount) {
        subtract(VStatistics.criteria(statistic, material), amount);
    }

    @Override
    public void decrementStatistic(org.bukkit.Statistic statistic, org.bukkit.entity.EntityType entityType) {
        subtract(VStatistics.criteria(statistic, entityType), 1);
    }

    @Override
    public void decrementStatistic(
            org.bukkit.Statistic statistic, org.bukkit.entity.EntityType entityType, int amount) {
        subtract(VStatistics.criteria(statistic, entityType), amount);
    }

    // ----- Food, experience, hands

    @Override
    public float getSaturation() {
        return (float) get(SoulEntities.prop.PLAYER_SATURATION);
    }

    @Override
    public void setSaturation(float value) {
        change(() -> set(SoulEntities.prop.PLAYER_SATURATION, Math.max(0, Math.min(value, getFoodLevel()))));
    }

    @Override
    public float getExhaustion() {
        return (float) get(SoulEntities.prop.PLAYER_EXHAUSTION);
    }

    @Override
    public void setExhaustion(float value) {
        set(SoulEntities.prop.PLAYER_EXHAUSTION, Math.max(0, Math.min(value, 40)));
    }

    @Override
    public void setLevel(int level) {
        set(SoulEntities.prop.PLAYER_XP_LEVEL, Math.max(0, level));
    }

    @Override
    public void setExp(float exp) {
        if (exp < 0 || exp > 1) {
            throw new IllegalArgumentException("Experience progress must be between 0.0 and 1.0 (" + exp + ")");
        }
        set(SoulEntities.prop.PLAYER_XP_PROGRESS, exp);
    }

    /** Points from a level to the next (Vanilla's getXpNeededForNextLevel). */
    private static int xpNeeded(int level) {
        return level >= 30 ? 112 + (level - 30) * 9 : level >= 15 ? 37 + (level - 15) * 5 : 7 + level * 2;
    }

    @Override
    public int getExpToLevel() {
        return xpNeeded(getLevel());
    }

    /** Vanilla's giveExperiencePoints: level and progress, and the death screen score grows by the points. */
    @Override
    public void giveExp(int amount, boolean applyMending) {
        change(() -> givePoints(amount));
    }

    private void givePoints(int amount) {
        int score = getDeathScreenScore();
        int total = Math.clamp((long) getTotalExperience() + amount, 0, Integer.MAX_VALUE);
        int level = getLevel();
        float progress = getExp() + (float) amount / xpNeeded(level);
        while (progress < 0) {
            float points = progress * xpNeeded(level);
            if (level > 0) {
                level--;
                progress = 1 + points / xpNeeded(level);
            } else {
                progress = 0;
                total = 0;
            }
        }
        while (progress >= 1) {
            progress = (progress - 1) * xpNeeded(level);
            level++;
            progress /= xpNeeded(level);
        }
        setDeathScreenScore(score + amount);
        setTotalExperience(total);
        setLevel(level);
        set(SoulEntities.prop.PLAYER_XP_PROGRESS, progress);
    }

    @Override
    public void giveExpLevels(int amount) {
        change(() -> addLevels(amount));
    }

    private void addLevels(int amount) {
        int level = (int) Math.min((long) getLevel() + amount, Integer.MAX_VALUE);
        if (level < 0) {
            setLevel(0);
            setTotalExperience(0);
            set(SoulEntities.prop.PLAYER_XP_PROGRESS, 0);
        } else {
            setLevel(level);
        }
    }

    @Override
    @SuppressWarnings("deprecation")
    public org.bukkit.inventory.ItemStack getItemInHand() {
        return getInventory().getItemInMainHand();
    }

    @Override
    @SuppressWarnings("deprecation")
    public void setItemInHand(org.bukkit.inventory.ItemStack item) {
        getInventory().setItemInMainHand(item);
    }

    @Override
    public org.bukkit.inventory.MainHand getMainHand() {
        return options().mainHand();
    }

    @Override
    public String getScoreboardEntryName() {
        return name;
    }

    @Override
    public void remove() {
        throw new UnsupportedOperationException("Calling Entity#remove on players produces undefined (bad) behavior");
    }

    /** CraftBukkit's {@code getPlayerTime}: the world's time plus the offset, or its day start plus it. */
    @Override
    public long getPlayerTime() {
        long time = getWorld().getFullTime();
        long offset = getPlayerTimeOffset();
        return isPlayerTimeRelative() ? time + offset : time - Math.floorMod(time, 24000L) + offset;
    }

    @Override
    public int getPing() {
        Native.scratch();
        return info().get(JAVA_INT, SoulPlayers.PlayerInfo.ping);
    }

    @Override
    public int getProtocolVersion() {
        var s = Native.scratch();
        MemorySegment out = s.alloc(4);
        Ctx.check(SoulNetwork.protocol_version(Native.plugin, out), "Player.getProtocolVersion");
        return out.get(JAVA_INT, 0);
    }
}

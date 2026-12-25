// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import java.util.Map;

/** Paper's looting and refill records of a lootable container, a block's or an entity's. */
public interface VLootRecords extends com.destroystokyo.paper.loottable.LootableInventory {
    /** A value of the container's data, null without it. */
    Object lootTag(String key);

    void lootTag(String key, Object value);

    /**
     * What the server keeps of the loot besides the data: the seed and Paper's records, which stay
     * after the table was rolled or removed.
     */
    enum Kept {
        SEED(0, "LootTableSeed", "Lootable.getSeed"),
        LAST_FILLED(-1, "lastFill", "LootableInventory.getLastFilled"),
        NEXT_REFILL(-1, "nextRefill", "LootableInventory.getNextRefill");

        final long none;
        /** Its key in the data, a record's below {@link #RECORDS}. */
        final String key;

        final String what;

        Kept(long none, String key, String what) {
            this.none = none;
            this.key = key;
            this.what = what;
        }
    }

    /** What Paper saves its records under, next to a loot table. */
    String RECORDS = "Paper.LootableData";

    /** The value the server keeps, null where only the data has it (a copy, an older server). */
    Long kept(Kept value);

    /** Sets a value the server keeps; false where only the data has it. */
    boolean keep(Kept value, long to);

    @SuppressWarnings("unchecked")
    private Map<String, Object> records() {
        return lootTag(RECORDS) instanceof Map<?, ?> m
                ? new java.util.LinkedHashMap<>((Map<String, Object>) m)
                : new java.util.LinkedHashMap<>();
    }

    private long record(Kept value) {
        Long kept = kept(value);
        return kept != null ? kept : records().get(value.key) instanceof Number n ? n.longValue() : value.none;
    }

    @Override
    default long getSeed() {
        Long kept = kept(Kept.SEED);
        return kept != null ? kept : lootTag(Kept.SEED.key) instanceof Number n ? n.longValue() : 0;
    }

    @Override
    default void setSeed(long seed) {
        if (!keep(Kept.SEED, seed)) {
            lootTag(Kept.SEED.key, seed);
        }
    }

    @Override
    default void setLootTable(org.bukkit.loot.LootTable table, long seed) {
        setLootTable(table);
        setSeed(seed);
    }

    /** Soulshale refills no lootable container (Paper's replenishable lootables are off). */
    @Override
    default boolean isRefillEnabled() {
        return false;
    }

    @Override
    default boolean hasBeenFilled() {
        return getLastFilled() != -1;
    }

    /** The plugins' looting records, kept with the container (under a {@code Bukkit.} key). */
    String LOOTABLE = "Bukkit.OpenBukkitLootable";

    @SuppressWarnings("unchecked")
    private Map<String, Object> lootable() {
        return lootTag(LOOTABLE) instanceof Map<?, ?> m
                ? new java.util.LinkedHashMap<>((Map<String, Object>) m)
                : new java.util.LinkedHashMap<>();
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> looted() {
        return lootable().get("looted") instanceof Map<?, ?> m
                ? new java.util.LinkedHashMap<>((Map<String, Object>) m)
                : new java.util.LinkedHashMap<>();
    }

    @Override
    default boolean hasPlayerLooted(java.util.UUID player) {
        return getLastLooted(player) != null;
    }

    /** Paper's default {@code restrict-player-reloot}: a player loots a container once. */
    @Override
    default boolean canPlayerLoot(java.util.UUID player) {
        return getLastLooted(player) == null;
    }

    @Override
    default Long getLastLooted(java.util.UUID player) {
        return looted().get(String.valueOf(player)) instanceof Number n ? n.longValue() : null;
    }

    @Override
    default boolean setHasPlayerLooted(java.util.UUID player, boolean looted) {
        Map<String, Object> players = looted();
        String id = String.valueOf(player);
        boolean before = players.containsKey(id);
        if (looted) {
            players.put(id, System.currentTimeMillis());
        } else {
            players.remove(id);
        }
        Map<String, Object> data = lootable();
        data.put("looted", players);
        lootTag(LOOTABLE, data);
        return before;
    }

    @Override
    default boolean hasPendingRefill() {
        long next = getNextRefill();
        return next != -1 && next > getLastFilled();
    }

    @Override
    default long getLastFilled() {
        return record(Kept.LAST_FILLED);
    }

    @Override
    default long getNextRefill() {
        return record(Kept.NEXT_REFILL);
    }

    @Override
    default long setNextRefill(long refillAt) {
        long before = getNextRefill();
        long at = Math.max(-1, refillAt);
        if (!keep(Kept.NEXT_REFILL, at)) {
            Map<String, Object> data = records();
            data.put(Kept.NEXT_REFILL.key, at);
            lootTag(RECORDS, data);
        }
        return before;
    }
}

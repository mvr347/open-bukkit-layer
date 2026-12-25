// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.JAVA_DOUBLE;
import static java.lang.foreign.ValueLayout.JAVA_FLOAT;
import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;

import io.papermc.paper.loot.LootContextKey;
import io.papermc.paper.loot.LootContextKeys;
import io.papermc.paper.math.Position;
import java.lang.foreign.MemorySegment;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Entity;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.loot.LootContext;
import org.openbukkit.abi.SoulCore;
import org.openbukkit.abi.SoulLoot;
import org.openbukkit.jvm.Native;

/**
 * A loot table of the loaded data packs ({@code Server.getLootTable}): rolls go to the host
 * ({@code soulshale.loot}). Unknown tables (and looted entities outside the context's world)
 * roll nothing, like Vanilla's empty table.
 */
public final class VLootTable extends org.bukkit.craftbukkit.CraftLootTable {
    private final NamespacedKey key;

    VLootTable(NamespacedKey key) {
        this.key = key;
    }

    /**
     * Whether the loaded data packs have the table, as Paper answers {@code getLootTable} with
     * null for an unknown one: asked of the host where the caller may (a roll that fails on its
     * origin before it rolls), else from Vanilla's tables for the minecraft namespace.
     */
    static boolean exists(NamespacedKey key) {
        if (SoulLoot.available()
                && Ctx.mine()
                && org.bukkit.Bukkit.getWorlds().stream().findFirst().orElse(null) instanceof VWorld world) {
            var s = Native.scratch();
            MemorySegment params = s.alloc(SoulLoot.LootParams.SIZE);
            params.fill((byte) 0);
            params.set(JAVA_INT, SoulLoot.LootParams.size, (int) SoulLoot.LootParams.SIZE);
            params.set(JAVA_DOUBLE, SoulLoot.LootParams.origin + SoulCore.Vec3.x, Double.NaN);
            int status = Native.forEach(
                    sink -> SoulLoot.roll(Ctx.current(), Api.world(world.id()), Api.key(key.toString()), params, sink),
                    item -> Api.take(item.get(JAVA_LONG, 0)));
            if (status == SoulCore.STATUS_NOT_FOUND || status == SoulCore.STATUS_INVALID_ARGUMENT) {
                return status == SoulCore.STATUS_INVALID_ARGUMENT;
            }
        }
        if (!NamespacedKey.MINECRAFT.equals(key.getNamespace())) {
            return true;
        }
        for (org.bukkit.loot.LootTables t : org.bukkit.loot.LootTables.values()) {
            if (t.getKey().equals(key)) {
                return true;
            }
        }
        return false;
    }

    @Override
    public NamespacedKey getKey() {
        return key;
    }

    @Override
    public java.util.Set<LootContextKey> requiredContextKeys() {
        return LootParamSets.of(key).required();
    }

    @Override
    public java.util.Set<LootContextKey> allowedContextKeys() {
        return LootParamSets.of(key).allowed();
    }

    @Override
    public boolean isValidContext(LootContext context) {
        LootParamSets.ParamSet set = LootParamSets.of(key);
        return !set.internal() && context.keySet().containsAll(set.required());
    }

    /**
     * Rolls the table where the context's origin (else its entity) is, with its entity, its
     * attacking entity (else the last damaging player), luck and random; the host's loot rolls take
     * no other parameters.
     */
    @Override
    public Collection<ItemStack> populateLoot(LootContext context) {
        if (context == null || !(context.getWorld() instanceof VWorld world)) {
            throw new IllegalArgumentException("LootContext needs a loaded world");
        }
        if (!isValidContext(context)) {
            throw new IllegalArgumentException("LootContext does not have the keys loot table " + key + " requires");
        }
        Random random = context.getRandom();
        if (!SoulLoot.available()) {
            throw new UnsupportedOperationException("the server does not offer loot tables (soulshale.loot)");
        }
        Position origin = context.get(LootContextKeys.ORIGIN);
        Entity self = context.get(LootContextKeys.THIS_ENTITY);
        Position at = origin != null ? origin : self != null ? self.getLocation() : Position.FINE_ZERO;
        var s = Native.scratch();
        MemorySegment params = s.alloc(SoulLoot.LootParams.SIZE);
        params.fill((byte) 0);
        params.set(JAVA_INT, SoulLoot.LootParams.size, (int) SoulLoot.LootParams.SIZE);
        int flags = 0;
        params.set(JAVA_DOUBLE, SoulLoot.LootParams.origin + SoulCore.Vec3.x, at.x());
        params.set(JAVA_DOUBLE, SoulLoot.LootParams.origin + SoulCore.Vec3.y, at.y());
        params.set(JAVA_DOUBLE, SoulLoot.LootParams.origin + SoulCore.Vec3.z, at.z());
        if (self != null) {
            flags |= SoulLoot.LOOT_FLAG_ENTITY;
            MemorySegment.copy(s.uuid(self.getUniqueId()), 0, params, SoulLoot.LootParams.entity, SoulCore.Uuid.SIZE);
        }
        Entity killer = context.has(LootContextKeys.ATTACKING_ENTITY)
                ? context.get(LootContextKeys.ATTACKING_ENTITY)
                : context.get(LootContextKeys.LAST_DAMAGE_PLAYER);
        if (killer != null) {
            flags |= SoulLoot.LOOT_FLAG_KILLER;
            MemorySegment.copy(s.uuid(killer.getUniqueId()), 0, params, SoulLoot.LootParams.killer, SoulCore.Uuid.SIZE);
        }
        if (random != null) {
            flags |= SoulLoot.LOOT_FLAG_SEED;
            params.set(JAVA_LONG, SoulLoot.LootParams.seed, random.nextLong());
        }
        params.set(JAVA_INT, SoulLoot.LootParams.flags, flags);
        params.set(JAVA_FLOAT, SoulLoot.LootParams.luck, context.getLuck());
        List<Long> handles = new ArrayList<>();
        int status = Native.forEach(
                sink -> SoulLoot.roll(Ctx.current(), Api.world(world.id()), Api.key(key.toString()), params, sink),
                item -> handles.add(item.get(JAVA_LONG, 0)));
        List<ItemStack> out = new ArrayList<>(handles.size());
        for (long handle : handles) {
            String snbt = Api.take(handle);
            if (!snbt.isEmpty()) {
                out.add(VItemStack.fromSnbt(snbt));
            }
        }
        if (status != SoulCore.STATUS_OK && status != SoulCore.STATUS_NOT_FOUND) {
            Ctx.check(status, "LootTable.populateLoot");
        }
        return out;
    }

    /**
     * Vanilla's {@code LootTable.fill}: the rolled stacks are split up while there are more free
     * slots than stacks, then go into random empty slots; what does not fit is dropped.
     */
    @Override
    public void fillInventory(Inventory inventory, LootContext context) {
        Random r = context == null || context.getRandom() == null ? new Random() : context.getRandom();
        List<ItemStack> items = new ArrayList<>(populateLoot(context));
        List<Integer> slots = new ArrayList<>();
        for (int i = 0; i < inventory.getSize(); i++) {
            ItemStack at = inventory.getItem(i);
            if (at == null || at.isEmpty()) {
                slots.add(i);
            }
        }
        Collections.shuffle(slots, r);
        shuffleAndSplit(items, slots.size(), r);
        for (ItemStack item : items) {
            if (slots.isEmpty()) {
                Layer.server.getLogger().warning("Tried to over-fill a container with loot table " + key);
                return;
            }
            inventory.setItem(slots.remove(slots.size() - 1), item.isEmpty() ? null : item);
        }
    }

    private static void shuffleAndSplit(List<ItemStack> items, int slots, Random r) {
        List<ItemStack> splittable = new ArrayList<>();
        var it = items.iterator();
        while (it.hasNext()) {
            ItemStack item = it.next();
            if (item.isEmpty()) {
                it.remove();
            } else if (item.getAmount() > 1) {
                splittable.add(item);
                it.remove();
            }
        }
        while (slots - items.size() - splittable.size() > 0 && !splittable.isEmpty()) {
            ItemStack item = splittable.remove(r.nextInt(splittable.size()));
            int half = item.getAmount() / 2;
            int take = 1 + r.nextInt(half);
            ItemStack part = item.clone();
            part.setAmount(take);
            item.setAmount(item.getAmount() - take);
            (item.getAmount() > 1 && r.nextBoolean() ? splittable : items).add(item);
            (part.getAmount() > 1 && r.nextBoolean() ? splittable : items).add(part);
        }
        items.addAll(splittable);
        Collections.shuffle(items, r);
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof VLootTable t && t.key.equals(key);
    }

    @Override
    public int hashCode() {
        return key.hashCode();
    }

    @Override
    public String toString() {
        return "LootTable{" + key + "}";
    }
}

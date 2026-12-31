// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_BYTE;
import static java.lang.foreign.ValueLayout.JAVA_DOUBLE;
import static java.lang.foreign.ValueLayout.JAVA_FLOAT;
import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;

import java.lang.foreign.MemorySegment;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.bukkit.World;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.MerchantRecipe;
import org.openbukkit.abi.SoulBlocks;
import org.openbukkit.abi.SoulCore;
import org.openbukkit.abi.SoulEntities;
import org.openbukkit.abi.SoulInventories;
import org.openbukkit.abi.SoulPlayers;
import org.openbukkit.abi.SoulWorlds;
import org.openbukkit.jvm.Native;

/**
 * The host calls that read or write many values at once: the slots and offers of any holder
 * (inventories 1.6, plain stacks without handles since 1.8), a chunk's height map and block entity data as binary NBT (blocks 1.10),
 * particles and sounds for a world's players (worlds 1.17) and the players the server knows
 * (players 1.15). Each answers null, false or a failed status when the server lacks the call or
 * refuses it, so that the caller takes its older path.
 */
final class NativeBatch {
    private NativeBatch() {}

    /** Which of the interface versions the server has (asked once). */
    private static final class Has {
        static final boolean HOLDERS = on(SoulInventories.NAME, SoulInventories.MAJOR, 6);
        static final boolean MAX_STACK = on(SoulInventories.NAME, SoulInventories.MAJOR, 7);
        static final boolean CONTENTS = on(SoulInventories.NAME, SoulInventories.MAJOR, 8);
        static final boolean ROLLED = on(SoulInventories.NAME, SoulInventories.MAJOR, 10);
        static final boolean OWN_MENU = on(SoulInventories.NAME, SoulInventories.MAJOR, 14);
        static final boolean WHOLE_PLAYER = on(SoulInventories.NAME, SoulInventories.MAJOR, 16);
        static final boolean BLOCKS = on(SoulBlocks.NAME, SoulBlocks.MAJOR, 10);
        static final boolean WORLDS = on(SoulWorlds.NAME, SoulWorlds.MAJOR, 17);
        static final boolean PLAYERS = on(SoulPlayers.NAME, SoulPlayers.MAJOR, 15);
        static final boolean ENTITIES = on(SoulEntities.NAME, SoulEntities.MAJOR, 21);

        private static boolean on(String name, int major, int minor) {
            return !Native.table(name, major, minor).equals(MemorySegment.NULL);
        }
    }

    /** Whether {@link Holder#ownMenu} names a player's own menu (inventories 1.14). */
    static boolean ownMenus() {
        return Has.OWN_MENU;
    }

    /** Whether entity queries can write into a buffer ({@code entities 1.21}). */
    static boolean entityQueries() {
        return Has.ENTITIES;
    }

    /** The status of a call the server does not have. */
    static final int MISSING = SoulCore.STATUS_UNSUPPORTED;

    // ----- Holders

    /** Which slots a holder record names. */
    record Holder(int kind, UUID entity, World world, int x, int y, int z) {
        /** The slots of the block entity at a position alone (one half of a double chest). */
        static Holder blockEntity(World world, int x, int y, int z) {
            return new Holder(SoulInventories.HOLDER_BLOCK_ENTITY, null, world, x, y, z);
        }

        /** An entity's slots or offers (a player's inventory, a minecart's items, a villager's offers). */
        static Holder entity(UUID entity) {
            return new Holder(SoulInventories.HOLDER_ENTITY, entity, null, 0, 0, 0);
        }

        /** The menu a player has open. */
        static Holder menu(UUID player) {
            return new Holder(SoulInventories.HOLDER_MENU, player, null, 0, 0, 0);
        }

        /** The player's own inventory menu, also under another one. */
        static Holder ownMenu(UUID player) {
            return new Holder(SoulInventories.HOLDER_OWN_MENU, player, null, 0, 0, 0);
        }

        MemorySegment record(Native.Scratch s) {
            MemorySegment rec = s.alloc(SoulInventories.Holder.SIZE);
            rec.fill((byte) 0);
            rec.set(JAVA_INT, SoulInventories.Holder.size, (int) SoulInventories.Holder.SIZE);
            rec.set(JAVA_INT, SoulInventories.Holder.kind, kind);
            if (entity != null) {
                rec.asSlice(SoulInventories.Holder.entity, SoulCore.Uuid.SIZE).copyFrom(s.uuid(entity));
            }
            if (world != null) {
                long pos = SoulInventories.Holder.pos;
                rec.set(JAVA_INT, pos + SoulCore.BlockPos.x, x);
                rec.set(JAVA_INT, pos + SoulCore.BlockPos.y, y);
                rec.set(JAVA_INT, pos + SoulCore.BlockPos.z, z);
                long handle = Api.handle(((VWorld) world).id);
                rec.set(JAVA_INT, SoulInventories.Holder.world + SoulCore.WorldHandle.index, (int) handle);
                rec.set(JAVA_INT, SoulInventories.Holder.world + SoulCore.WorldHandle.generation, (int)
                        (handle >>> 32));
            }
            return rec;
        }
    }

    /** The SNBT of slots {@code 0..count} of a holder ({@code ""} for an empty slot); null when the server refused. */
    static String[] slots(Holder holder, int count) {
        return slots(holder, 0, count);
    }

    static String[] slots(Holder holder, int first, int count) {
        if (!Has.HOLDERS) {
            return null;
        }
        var s = Native.scratch();
        MemorySegment data = s.alloc(8L * Math.max(count, 1));
        data.fill((byte) 0);
        int status = SoulInventories.slots(Ctx.current(), holder.record(s), first, s.items(data, count));
        if (status != SoulCore.STATUS_OK) {
            return null;
        }
        // The scratch memory is reused by the next call: the handles first.
        long[] handles = data.asSlice(0, 8L * count).toArray(JAVA_LONG);
        String[] out = new String[count];
        for (int i = 0; i < count; i++) {
            out[i] = Api.take(handles[i]);
        }
        return out;
    }

    /**
     * The stacks of slots {@code first..first + count} of a holder (null for an empty slot), new
     * copies; null when the server refused. A stack without components comes without SNBT.
     */
    static VItemStack[] stacks(Holder holder, int first, int count) {
        return stacks(holder, first, count, false);
    }

    /**
     * {@link #stacks} as {@code Container.getItem} reads them: a loot table the container still has is
     * rolled first. It stays in an event that lends its world read-only.
     */
    static VItemStack[] rolledStacks(Holder holder, int first, int count) {
        return stacks(holder, first, count, Has.ROLLED);
    }

    /** The slots of a player's ender chest behind its inventory, cursor and crafting grid ({@code HOLDER_PLAYER}). */
    private static final int ENDER_CHEST = 46;

    /** The stacks of a player's ender chest, as {@link #stacks}; null when the server has no such call. */
    static VItemStack[] enderChest(UUID player, int count) {
        return Has.WHOLE_PLAYER
                ? stacks(new Holder(SoulInventories.HOLDER_PLAYER, player, null, 0, 0, 0), ENDER_CHEST, count)
                : null;
    }

    private static void rollLoot(Holder holder, int first, int count) {
        var s = Native.scratch();
        SoulInventories.roll_loot(Ctx.current(), holder.record(s), first, count, s.alloc(1));
    }

    private static VItemStack[] stacks(Holder holder, int first, int count, boolean rolled) {
        if (!Has.CONTENTS) {
            String[] snbt = slots(holder, first, count);
            if (snbt == null) {
                return null;
            }
            VItemStack[] out = new VItemStack[count];
            for (int i = 0; i < count; i++) {
                out[i] = snbt[i].isEmpty() ? null : VItemStack.fromSnbt(snbt[i]);
            }
            return out;
        }
        var s = Native.scratch();
        long size = SoulInventories.SlotContent.SIZE;
        MemorySegment data = s.alloc(size * Math.max(count, 1));
        data.fill((byte) 0);
        int status = rolled
                ? SoulInventories.rolled_slot_contents(Ctx.current(), holder.record(s), first, s.items(data, count))
                : SoulInventories.slot_contents(Ctx.current(), holder.record(s), first, s.items(data, count));
        if (rolled && status == SoulCore.STATUS_WRONG_PHASE) {
            rollLoot(holder, first, count);
            return stacks(holder, first, count, false);
        }
        if (status != SoulCore.STATUS_OK) {
            return null;
        }
        // The scratch memory is reused by the next call: the records first, in one copy each.
        MemorySegment records = data.asSlice(0, size * count);
        int[] ints = records.toArray(JAVA_INT);
        long[] longs = records.toArray(JAVA_LONG);
        int intsPer = (int) (size / 4);
        int longsPer = (int) (size / 8);
        int item = (int) (SoulInventories.SlotContent.item / 4);
        int amount = (int) (SoulInventories.SlotContent.count / 4);
        int stack = (int) (SoulInventories.SlotContent.stack / 8);
        String[] snbt = new String[count];
        for (int i = 0; i < count; i++) {
            long handle = longs[i * longsPer + stack];
            if (handle != SoulCore.ITEM_STACK_EMPTY) snbt[i] = Api.take(handle);
        }
        VItemStack[] out = new VItemStack[count];
        for (int i = 0; i < count; i++) {
            int id = ints[i * intsPer + item];
            int n = ints[i * intsPer + amount];
            if (snbt[i] != null) {
                out[i] = snbt[i].isEmpty() ? null : VItemStack.fromSnbt(snbt[i]);
            } else if (id != 0 && n > 0) {
                out[i] = VItemStack.ofItemId(id, n);
            }
        }
        return out;
    }

    /**
     * Writes slots {@code first..} of a holder as hoppers do (the block's comparator output and
     * its saving follow); the server's status, {@link #MISSING} without the call.
     */
    static int setSlots(Holder holder, int first, ItemStack[] stacks) {
        if (!Has.HOLDERS) {
            return MISSING;
        }
        if (Has.CONTENTS) {
            return setContents(holder, first, stacks);
        }
        try (StackHandles made = new StackHandles(stacks.length, Api::stack)) {
            long[] handles = new long[stacks.length];
            for (int i = 0; i < stacks.length; i++) {
                handles[i] = stacks[i] == null ? SoulCore.ITEM_STACK_EMPTY : made.of(VItemStack.view(stacks[i]));
            }
            var s = Native.scratch();
            MemorySegment data = s.alloc(8L * Math.max(handles.length, 1));
            MemorySegment.copy(handles, 0, data, JAVA_LONG, 0, handles.length);
            return SoulInventories.set_slots(Ctx.current(), holder.record(s), first, s.items(data, handles.length));
        }
    }

    /** What giving {@code stacks} to a player would do ({@code GIVE_EFFECT} bits); nothing is given. */
    static int giveOutcome(java.util.UUID player, ItemStack[] stacks) {
        try (StackHandles made = new StackHandles(stacks.length, Api::stack)) {
            long[] handles = new long[stacks.length];
            for (int i = 0; i < stacks.length; i++) handles[i] = made.of(VItemStack.view(stacks[i]));
            var s = Native.scratch();
            MemorySegment data = s.alloc(8L * handles.length);
            MemorySegment.copy(handles, 0, data, JAVA_LONG, 0, handles.length);
            MemorySegment out = s.alloc(JAVA_INT.byteSize());
            int status =
                    SoulInventories.give_outcome(Ctx.current(), s.uuid(player), s.items(data, handles.length), out);
            Ctx.check(status, "Player.give");
            return out.get(JAVA_INT, 0);
        }
    }

    /** {@link #setSlots} with a stack without components as its item and count, without SNBT. */
    private static int setContents(Holder holder, int first, ItemStack[] stacks) {
        int n = stacks.length;
        try (StackHandles made = new StackHandles(n, Api::stack)) {
            // Handles first: making one may use the scratch memory.
            long[] handles = handles(stacks, made);
            long size = SoulInventories.SlotContent.SIZE;
            var s = Native.scratch();
            // The records straight into the scratch memory.
            MemorySegment data = s.alloc(size * Math.max(n, 1));
            for (int i = 0; i < n; i++) {
                ItemStack stack = stacks[i];
                long handle = handles == null ? SoulCore.ITEM_STACK_EMPTY : handles[i];
                int id = 0;
                int count = 0;
                if (handle == SoulCore.ITEM_STACK_EMPTY && stack != null && !stack.isEmpty()) {
                    VItemStack v = VItemStack.view(stack);
                    id = Math.max(v.plainItemId(), 0);
                    count = id > 0 ? v.getAmount() : 0;
                }
                long at = i * size;
                data.set(JAVA_INT, at + SoulInventories.SlotContent.item, id);
                data.set(JAVA_INT, at + SoulInventories.SlotContent.count, count);
                data.set(JAVA_LONG, at + SoulInventories.SlotContent.stack, handle);
            }
            return SoulInventories.set_slot_contents(Ctx.current(), holder.record(s), first, s.items(data, n));
        }
    }

    /**
     * Fails for stacks the server refuses, before an inventory that is written slot by slot takes
     * the first of them.
     */
    static void checkStacks(ItemStack[] stacks) {
        try (StackHandles made = new StackHandles(stacks.length, Api::stack)) {
            handles(stacks, made);
        }
    }

    /** The handles of the stacks with components (0 for the others) out of {@code made}; null without any. */
    private static long[] handles(ItemStack[] stacks, StackHandles made) {
        long[] handles = null;
        for (int i = 0; i < stacks.length; i++) {
            ItemStack stack = stacks[i];
            if (stack != null && !stack.isEmpty()) {
                VItemStack v = VItemStack.view(stack);
                if (v.plainItemId() <= 0) {
                    if (handles == null) handles = new long[stacks.length];
                    handles[i] = made.of(v);
                }
            }
        }
        return handles;
    }

    /**
     * The most items of one slot of a container block as the server keeps it ({@code
     * Inventory.getMaxStackSize}); -1 when the server has no such call or the block keeps none.
     */
    static int maxStack(Holder holder) {
        if (!Has.MAX_STACK) {
            return -1;
        }
        var s = Native.scratch();
        MemorySegment out = s.alloc(4);
        int status = SoulInventories.holder_max_stack(Ctx.current(), holder.record(s), out);
        return status == SoulCore.STATUS_OK ? out.get(JAVA_INT, 0) : -1;
    }

    /** Sets it ({@code Inventory.setMaxStackSize}); the server's status, {@link #MISSING} without the call. */
    static int setMaxStack(Holder holder, int max) {
        if (!Has.MAX_STACK) {
            return MISSING;
        }
        return SoulInventories.set_holder_max_stack(Ctx.current(), holder.record(Native.scratch()), max);
    }

    /** An offer as the host pushes it: the stack handles are the layer's until it releases them. */
    private record Offer(
            long buy,
            long buyB,
            long sell,
            int uses,
            int maxUses,
            int xp,
            float priceMultiplier,
            int demand,
            int specialPrice,
            boolean rewardExp) {}

    static boolean hasOffers() {
        return Has.HOLDERS;
    }

    private static List<Offer> offerRecords(Holder holder) {
        if (!Has.HOLDERS) {
            return null;
        }
        List<Offer> out = new ArrayList<>();
        // The holder before the list sink, which comes after it in the scratch memory.
        MemorySegment rec = holder.record(Native.scratch());
        int status = Native.forEach(
                sink -> SoulInventories.offers(Ctx.current(), rec, sink),
                o -> out.add(new Offer(
                        o.get(JAVA_LONG, SoulInventories.MerchantOffer.buy),
                        o.get(JAVA_LONG, SoulInventories.MerchantOffer.buy_b),
                        o.get(JAVA_LONG, SoulInventories.MerchantOffer.sell),
                        o.get(JAVA_INT, SoulInventories.MerchantOffer.uses),
                        o.get(JAVA_INT, SoulInventories.MerchantOffer.max_uses),
                        o.get(JAVA_INT, SoulInventories.MerchantOffer.xp),
                        o.get(JAVA_FLOAT, SoulInventories.MerchantOffer.price_multiplier),
                        o.get(JAVA_INT, SoulInventories.MerchantOffer.demand),
                        o.get(JAVA_INT, SoulInventories.MerchantOffer.special_price),
                        o.get(JAVA_INT, SoulInventories.MerchantOffer.reward_exp) != 0)));
        if (status != SoulCore.STATUS_OK) {
            out.forEach(NativeBatch::release);
            Ctx.check(status, "Merchant.getRecipes");
        }
        return out;
    }

    private static void release(Offer o) {
        Api.release(o.buy);
        Api.release(o.buyB);
        Api.release(o.sell);
    }

    /** The offers of a merchant (a villager, a wandering trader, an open merchant menu); null on older servers. */
    static List<MerchantRecipe> offers(Holder holder) {
        List<Offer> records = offerRecords(holder);
        if (records == null) {
            return null;
        }
        List<MerchantRecipe> out = new ArrayList<>(records.size());
        try {
            for (Offer o : records) {
                MerchantRecipe r = new MerchantRecipe(
                        VItemStack.fromSnbt(offerStack(o.sell)),
                        o.uses,
                        o.maxUses,
                        o.rewardExp,
                        o.xp,
                        o.priceMultiplier,
                        o.demand,
                        o.specialPrice);
                List<ItemStack> ingredients = new ArrayList<>(2);
                ingredients.add(VItemStack.fromSnbt(offerStack(o.buy)));
                String second = offerStack(o.buyB);
                if (!second.isEmpty()) {
                    ingredients.add(VItemStack.fromSnbt(second));
                }
                r.setIngredients(ingredients);
                out.add(r);
            }
            return out;
        } finally {
            records.forEach(NativeBatch::release);
        }
    }

    private static String offerStack(long handle) {
        String text = Api.snbt(handle);
        if (handle != SoulCore.ITEM_STACK_EMPTY && text.isEmpty())
            throw new IllegalStateException("Unreadable merchant item");
        return text;
    }

    /** The uses of each offer of a merchant; null on older servers. */
    static int[] offerUses(Holder holder) {
        List<Offer> records = offerRecords(holder);
        if (records == null) {
            return null;
        }
        int[] out = new int[records.size()];
        for (int i = 0; i < out.length; i++) {
            out[i] = records.get(i).uses;
            release(records.get(i));
        }
        return out;
    }

    /**
     * Replaces a merchant's offers (a trading player's menu shows the new ones at once, its
     * result slot empties); the server's status, {@link #MISSING} without the call.
     */
    static int setOffers(Holder holder, List<MerchantRecipe> recipes) {
        if (!Has.HOLDERS) {
            return MISSING;
        }
        long[] handles = new long[recipes.size() * 3];
        try {
            int[][] values = new int[recipes.size()][];
            for (int i = 0; i < recipes.size(); i++) {
                MerchantRecipe r = recipes.get(i);
                List<ItemStack> ingredients = r.getIngredients();
                if (ingredients.isEmpty()
                        || ingredients.getFirst() == null
                        || ingredients.getFirst().isEmpty()) {
                    throw new IllegalArgumentException("A merchant recipe needs an ingredient");
                }
                handles[3 * i] = Api.inventoryStack(VItemStack.snbt(ingredients.getFirst()));
                handles[3 * i + 1] = ingredients.size() > 1
                        ? Api.inventoryStack(VItemStack.snbt(ingredients.get(1)))
                        : SoulCore.ITEM_STACK_EMPTY;
                handles[3 * i + 2] = Api.inventoryStack(VItemStack.snbt(r.getResult()));
                values[i] = new int[] {
                    r.getUses(), r.getMaxUses(), r.getVillagerExperience(), r.getDemand(), r.getSpecialPrice()
                };
            }
            var s = Native.scratch();
            long size = SoulInventories.MerchantOffer.SIZE;
            MemorySegment data = s.alloc(size * Math.max(recipes.size(), 1));
            data.fill((byte) 0);
            for (int i = 0; i < recipes.size(); i++) {
                MemorySegment o = data.asSlice(size * i, size);
                o.set(JAVA_INT, SoulInventories.MerchantOffer.size, (int) size);
                o.set(JAVA_LONG, SoulInventories.MerchantOffer.buy, handles[3 * i]);
                o.set(JAVA_LONG, SoulInventories.MerchantOffer.buy_b, handles[3 * i + 1]);
                o.set(JAVA_LONG, SoulInventories.MerchantOffer.sell, handles[3 * i + 2]);
                o.set(JAVA_INT, SoulInventories.MerchantOffer.uses, values[i][0]);
                o.set(JAVA_INT, SoulInventories.MerchantOffer.max_uses, values[i][1]);
                o.set(JAVA_INT, SoulInventories.MerchantOffer.xp, values[i][2]);
                o.set(
                        JAVA_FLOAT,
                        SoulInventories.MerchantOffer.price_multiplier,
                        recipes.get(i).getPriceMultiplier());
                o.set(JAVA_INT, SoulInventories.MerchantOffer.demand, values[i][3]);
                o.set(JAVA_INT, SoulInventories.MerchantOffer.special_price, values[i][4]);
                o.set(
                        JAVA_INT,
                        SoulInventories.MerchantOffer.reward_exp,
                        recipes.get(i).hasExperienceReward() ? 1 : 0);
            }
            return SoulInventories.set_offers(Ctx.current(), holder.record(s), s.items(data, recipes.size()));
        } finally {
            for (long h : handles) {
                Api.release(h);
            }
        }
    }

    // ----- Blocks

    /** Which height map {@code heights} reads. */
    static final int MOTION_BLOCKING = SoulBlocks.HEIGHTMAP_MOTION_BLOCKING;

    /**
     * The height map {@code map} of the chunk holding column x/z at that column: the Y above its
     * highest block, loading the chunk as block reads do; {@link Integer#MIN_VALUE} when the
     * server has no such call.
     */
    static int height(World world, int x, int z, int map) {
        if (!Has.BLOCKS) {
            return Integer.MIN_VALUE;
        }
        int cached = BlockCache.height((VWorld) world, x, z, map);
        if (cached != Integer.MIN_VALUE) {
            return cached;
        }
        int[] out = new int[1];
        int status = heights(world, x, z, map, out);
        if (status == SoulCore.STATUS_NOT_LOADED && NativeAccess.loadChunk(((VWorld) world).id, x >> 4, z >> 4)) {
            status = heights(world, x, z, map, out);
        }
        Ctx.check(status, "Block height");
        return out[0];
    }

    private static int heights(World world, int x, int z, int map, int[] out) {
        var s = Native.scratch();
        MemorySegment data = s.alloc(4 * 256);
        int status = SoulBlocks.heights(
                Ctx.current(), s.world(Api.handle(((VWorld) world).id)), x >> 4, z >> 4, map, s.items(data, 256));
        out[0] = data.getAtIndex(JAVA_INT, (x & 15) + (z & 15) * 16);
        return status;
    }

    /** The block entity's data at a position from binary NBT, empty without one; null when the server has no such call. */
    static Map<String, Object> blockEntity(World world, int x, int y, int z) {
        if (!Has.BLOCKS) {
            return null;
        }
        var s = Native.scratch();
        MemorySegment sink = Native.sink(s);
        int status = SoulBlocks.entity_nbt_bytes(
                Ctx.current(), s.world(Api.handle(((VWorld) world).id)), s.pos(x, y, z), sink);
        if (!Ctx.found(status, "Block entity NBT")) {
            return new java.util.LinkedHashMap<>();
        }
        return BinaryNbt.read(Native.sunkBytes());
    }

    /**
     * Merges data into the block entity at a position as binary NBT; the server's status,
     * {@link #MISSING} without the call or for a value binary NBT has no form for.
     */
    static int mergeBlockEntity(World world, int x, int y, int z, Map<String, Object> data) {
        if (!Has.BLOCKS) {
            return MISSING;
        }
        byte[] bytes;
        try {
            bytes = BinaryNbt.write(data);
        } catch (IllegalArgumentException e) {
            return MISSING;
        }
        var s = Native.scratch();
        MemorySegment raw = s.alloc(Math.max(1, bytes.length));
        MemorySegment.copy(bytes, 0, raw, JAVA_BYTE, 0, bytes.length);
        MemorySegment rec = s.alloc(SoulCore.Bytes.SIZE);
        rec.set(ADDRESS, SoulCore.Bytes.ptr, raw);
        rec.set(JAVA_LONG, SoulCore.Bytes.len, bytes.length);
        return SoulBlocks.merge_entity_nbt_bytes(
                Ctx.current(), s.world(Api.handle(((VWorld) world).id)), s.pos(x, y, z), rec);
    }

    static boolean breakBlock(VWorld world, int x, int y, int z, UUID player) {
        if (SoulBlocks.hostMinor() < 12 || Layer.server.world(world.id) != world) return false;
        long handle = world.handle;
        var s = Native.scratch();
        MemorySegment spec = s.alloc(SoulBlocks.BlockActionSpec.SIZE).fill((byte) 0);
        spec.set(JAVA_INT, SoulBlocks.BlockActionSpec.size, (int) SoulBlocks.BlockActionSpec.SIZE);
        spec.set(JAVA_INT, SoulBlocks.BlockActionSpec.action, SoulBlocks.BLOCK_ACTION_BREAK_AS_PLAYER);
        MemorySegment.copy(s.uuid(player), 0, spec, SoulBlocks.BlockActionSpec.target, SoulCore.Uuid.SIZE);
        MemorySegment out = s.alloc(SoulCore.Value.SIZE);
        int status = SoulBlocks.act(Ctx.current(), s.world(handle), s.pos(x, y, z), spec, out);
        return status == SoulCore.STATUS_OK && out.get(JAVA_LONG, SoulCore.Value.i) != 0;
    }

    static boolean updateState(
            VBlockState block,
            boolean force,
            boolean physics,
            VirtualStorage.Block bound,
            Map<String, Object> fields,
            java.util.Set<String> remove) {
        if (!Ctx.mine() || Layer.server.world(block.world.id) != block.world) return false;
        long handle = block.world.handle;
        if (bound != null && bound.world() != handle) return false;
        var s = Native.scratch();
        MemorySegment spec = s.alloc(SoulBlocks.BlockUpdate.SIZE).fill((byte) 0);
        spec.set(JAVA_INT, SoulBlocks.BlockUpdate.size, (int) SoulBlocks.BlockUpdate.SIZE);
        spec.set(JAVA_INT, SoulBlocks.BlockUpdate.state, block.state);
        spec.set(
                JAVA_INT,
                SoulBlocks.BlockUpdate.mode,
                physics ? SoulBlocks.SET_MODE_UPDATE : SoulBlocks.SET_MODE_NO_PHYSICS);
        spec.set(JAVA_INT, SoulBlocks.BlockUpdate.force, force ? 1 : 0);
        if (bound != null) spec.set(JAVA_INT, SoulBlocks.BlockUpdate.identity, bound.identity());
        if (!fields.isEmpty()) {
            byte[] bytes;
            try {
                bytes = BinaryNbt.write(fields);
            } catch (IllegalArgumentException ex) {
                return false;
            }
            MemorySegment raw = s.alloc(bytes.length);
            MemorySegment.copy(bytes, 0, raw, JAVA_BYTE, 0, bytes.length);
            spec.set(ADDRESS, SoulBlocks.BlockUpdate.nbt + SoulCore.Bytes.ptr, raw);
            spec.set(JAVA_LONG, SoulBlocks.BlockUpdate.nbt + SoulCore.Bytes.len, bytes.length);
        }
        if (!remove.isEmpty()) {
            MemorySegment keys = s.alloc(SoulCore.Str.SIZE * remove.size());
            long at = 0;
            for (String key : remove) {
                MemorySegment.copy(s.str(key), 0, keys, at, SoulCore.Str.SIZE);
                at += SoulCore.Str.SIZE;
            }
            MemorySegment.copy(
                    s.items(keys, remove.size()), 0, spec, SoulBlocks.BlockUpdate.remove, SoulCore.Items.SIZE);
        }
        MemorySegment out = s.alloc(JAVA_INT.byteSize());
        int status =
                SoulBlocks.update_state(Ctx.current(), s.world(handle), s.pos(block.x, block.y, block.z), spec, out);
        return status == SoulCore.STATUS_OK && out.get(JAVA_INT, 0) != 0;
    }

    // ----- Worlds

    private static MemorySegment broadcast(Native.Scratch s) {
        MemorySegment to = s.alloc(SoulWorlds.Broadcast.SIZE);
        to.fill((byte) 0);
        to.set(JAVA_INT, SoulWorlds.Broadcast.size, (int) SoulWorlds.Broadcast.SIZE);
        // range 0: Vanilla's; except nil: nobody left out
        to.set(JAVA_DOUBLE, SoulWorlds.Broadcast.range, 0);
        return to;
    }

    /** Shows particles ({@code SoulPlayers.ParticleSpec}) to a world's players in Vanilla's range; false without the call. */
    static boolean particles(World world, MemorySegment spec) {
        if (!Has.WORLDS) {
            return false;
        }
        // after the spec in the scratch memory
        var s = Native.scratchKept();
        return SoulWorlds.particles(Native.plugin, s.world(Api.handle(((VWorld) world).id)), spec, broadcast(s))
                == SoulCore.STATUS_OK;
    }

    /** Plays a sound ({@code SoulPlayers.SoundSpec}) to a world's players in Vanilla's range; false without the call. */
    static boolean sound(World world, MemorySegment spec) {
        if (!Has.WORLDS) {
            return false;
        }
        var s = Native.scratchKept();
        return SoulWorlds.play_sound(Native.plugin, s.world(Api.handle(((VWorld) world).id)), spec, broadcast(s))
                == SoulCore.STATUS_OK;
    }

    /** {@link #sound} that moves along with the entity with the network id {@code entity}. */
    static boolean entitySound(World world, int entity, MemorySegment spec) {
        var s = Native.scratchKept();
        return SoulWorlds.play_entity_sound(
                        Native.plugin, s.world(Api.handle(((VWorld) world).id)), entity, spec, broadcast(s))
                == SoulCore.STATUS_OK;
    }

    // ----- Players

    /** Every player the server knows (who played here), with the last known name or null. */
    static Map<UUID, String> known() {
        if (!Has.PLAYERS) {
            throw new UnsupportedOperationException("Player directory unavailable");
        }
        Map<UUID, String> out = new LinkedHashMap<>();
        int status = Native.forEach(sink -> SoulPlayers.known(Native.plugin, sink), p -> {
            String name = Native.string(p.asSlice(SoulPlayers.KnownPlayer.name, SoulCore.Str.SIZE));
            out.put(
                    Native.uuid(p.asSlice(SoulPlayers.KnownPlayer.player, SoulCore.Uuid.SIZE)),
                    name.isEmpty() ? null : name);
        });
        Ctx.check(status, "list known players");
        return out;
    }
}

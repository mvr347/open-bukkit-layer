// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.JAVA_DOUBLE;
import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;

import java.lang.foreign.MemorySegment;
import java.util.UUID;
import org.bukkit.Location;
import org.bukkit.block.Block;
import org.bukkit.block.TileState;
import org.bukkit.entity.Creaking;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.openbukkit.abi.SoulBlocks;
import org.openbukkit.abi.SoulCore;
import org.openbukkit.jvm.Native;

/**
 * The block states of {@code soulshale.blocks} 1.7 (#739): Paper's furnace cook speed, campfire
 * slots that do not cook, brewing time and sculk sensor range (stored under Paper's keys in snapshots), ender chests that are blocked, the
 * creaking heart's creaking, shelves' inventories and the block actions: jukeboxes, decorated pot
 * wobbles, sculk blooms and shrieks, creaking spawns and resin. A server without blocks 1.7
 * answers the server-backed ones with an {@link UnsupportedOperationException}.
 */
final class VBlockRound3 {
    private VBlockRound3() {}

    static final int FURNACE_COOK_SPEED = 5;
    static final int CAMPFIRE_STOPPED = 6;
    static final int BREWING_RECIPE_TIME = 7;
    static final int SCULK_LISTENER_RANGE = 8;
    static final int CREAKING_HEART_CREAKING = 9;
    static final int ENDER_CHEST_BLOCKED = 10;

    static final int JUKEBOX_START = 1;
    static final int JUKEBOX_EJECT = 2;
    static final int POT_WOBBLE = 3;
    static final int CATALYST_BLOOM = 4;
    static final int SHRIEKER_SHRIEK = 5;
    static final int CREAKING_HEART_SPAWN = 6;
    static final int CREAKING_HEART_SPREAD = 7;

    /** Whether the server has blocks 1.7 (asked once). */
    private static final class On {
        static final boolean ON =
                !Native.table(SoulBlocks.NAME, SoulBlocks.MAJOR, 7).equals(MemorySegment.NULL);
    }

    static void need(String what) {
        if (!On.ON) {
            throw new UnsupportedOperationException(
                    "Open Bukkit Layer: " + what + " needs a newer server (blocks 1.7)");
        }
    }

    static void placed(TileState s) {
        if (!s.isPlaced()) {
            throw new IllegalStateException("The block state is not placed");
        }
    }

    /** A property of a live state, else its snapshot's value under {@code key}. */
    static double number(VTileState s, int prop, String key, double fallback, String what) {
        if (s.isSnapshot()) {
            return s.get(key) instanceof Number n ? n.doubleValue() : fallback;
        }
        need(what);
        return NativeProps.blockNumber(s, prop, what);
    }

    /** Sets a property of a live state, else its snapshot's value under {@code key}. */
    static void set(VTileState s, int prop, String key, Object snapshotValue, double value, String what) {
        if (s.isSnapshot()) {
            s.put(key, snapshotValue);
            return;
        }
        need(what);
        NativeProps.setBlock(
                s,
                prop,
                () -> value == Math.rint(value) && prop != FURNACE_COOK_SPEED
                        ? NativeProps.integer((long) value)
                        : NativeProps.real(value),
                what);
    }

    /** Runs a block action on a placed state; the {@code Value} it wrote. */
    static MemorySegment act(TileState s, int action, long arg, UUID target, int[] at, String what) {
        placed(s);
        need(what);
        var n = Native.scratch();
        MemorySegment spec = n.alloc(SoulBlocks.BlockActionSpec.SIZE);
        spec.fill((byte) 0);
        spec.set(JAVA_INT, SoulBlocks.BlockActionSpec.size, (int) SoulBlocks.BlockActionSpec.SIZE);
        spec.set(JAVA_INT, SoulBlocks.BlockActionSpec.action, action);
        spec.set(JAVA_LONG, SoulBlocks.BlockActionSpec.arg, arg);
        if (target != null) {
            MemorySegment.copy(n.uuid(target), 0, spec, SoulBlocks.BlockActionSpec.target, SoulCore.Uuid.SIZE);
        }
        if (at != null) {
            MemorySegment.copy(
                    n.pos(at[0], at[1], at[2]), 0, spec, SoulBlocks.BlockActionSpec.at, SoulCore.BlockPos.SIZE);
        }
        MemorySegment out = n.alloc(SoulCore.Value.SIZE);
        int status = SoulBlocks.act(
                Ctx.current(),
                n.world(Api.handle(((VWorld) s.getWorld()).id)),
                n.pos(s.getX(), s.getY(), s.getZ()),
                spec,
                out);
        if (status == SoulCore.STATUS_INVALID_ARGUMENT) {
            throw new IllegalStateException(what + ": the block is not of this kind any more");
        }
        Ctx.check(status, what);
        return out;
    }

    static boolean actFlag(TileState s, int action, long arg, UUID target, int[] at, String what) {
        return act(s, action, arg, target, at, what).get(JAVA_LONG, SoulCore.Value.i) != 0;
    }

    // ----- Paper's block entity settings

    public interface KFurnaceSpeed extends org.bukkit.block.Furnace {
        @Override
        default double getCookSpeedMultiplier() {
            return number(
                    (VTileState) this,
                    FURNACE_COOK_SPEED,
                    "Paper.CookSpeedMultiplier",
                    1.0,
                    "Furnace.getCookSpeedMultiplier");
        }

        @Override
        default void setCookSpeedMultiplier(double multiplier) {
            if (!(multiplier >= 0) || multiplier > 200) {
                throw new IllegalArgumentException("The multiplier must be between 0 and 200");
            }
            set(
                    (VTileState) this,
                    FURNACE_COOK_SPEED,
                    "Paper.CookSpeedMultiplier",
                    multiplier,
                    multiplier,
                    "Furnace.setCookSpeedMultiplier");
        }
    }

    public interface KBrewTime extends org.bukkit.block.BrewingStand {
        @Override
        default int getRecipeBrewTime() {
            return (int) number(
                    (VTileState) this,
                    BREWING_RECIPE_TIME,
                    "Paper.RecipeBrewTime",
                    400,
                    "BrewingStand.getRecipeBrewTime");
        }

        @Override
        default void setRecipeBrewTime(int time) {
            if (time <= 0) {
                throw new IllegalArgumentException("The recipe brew time must be positive");
            }
            set(
                    (VTileState) this,
                    BREWING_RECIPE_TIME,
                    "Paper.RecipeBrewTime",
                    time,
                    time,
                    "BrewingStand.setRecipeBrewTime");
        }
    }

    public interface KSculkRange extends org.bukkit.block.SculkSensor {
        @Override
        default int getListenerRange() {
            return (int) number(
                    (VTileState) this, SCULK_LISTENER_RANGE, "Paper.ListenerRange", 8, "SculkSensor.getListenerRange");
        }

        @Override
        default void setListenerRange(int range) {
            if (range <= 0) {
                throw new IllegalArgumentException("The range must be positive");
            }
            set(
                    (VTileState) this,
                    SCULK_LISTENER_RANGE,
                    "Paper.ListenerRange",
                    range,
                    range,
                    "SculkSensor.setListenerRange");
        }
    }

    public interface KCampfireSlots extends org.bukkit.block.Campfire {
        private int stopped() {
            if (isSnapshot() && ((VTileState) this).get("Paper.StopCooking") instanceof byte[] flags) {
                int mask = 0;
                for (int i = 0; i < Math.min(4, flags.length); i++) if (flags[i] != 0) mask |= bit(i);
                return mask;
            }
            return (int)
                    number((VTileState) this, CAMPFIRE_STOPPED, "Paper.StopCooking", 0, "Campfire.isCookingDisabled");
        }

        private void stopped(int mask, String what) {
            byte[] flags = new byte[4];
            for (int i = 0; i < 4; i++) flags[i] = (byte) ((mask >> i) & 1);
            set((VTileState) this, CAMPFIRE_STOPPED, "Paper.StopCooking", flags, mask, what);
        }

        private static int bit(int index) {
            if (index < 0 || index > 3) {
                throw new IllegalArgumentException("The slot index must be between 0 and 3");
            }
            return 1 << index;
        }

        @Override
        default boolean isCookingDisabled(int index) {
            return (stopped() & bit(index)) != 0;
        }

        @Override
        default void startCooking() {
            stopped(0, "Campfire.startCooking");
        }

        @Override
        default void stopCooking() {
            stopped(0xF, "Campfire.stopCooking");
        }

        /** Whether the slot could not cook before. */
        @Override
        default boolean startCooking(int index) {
            int mask = stopped();
            stopped(mask & ~bit(index), "Campfire.startCooking");
            return (mask & bit(index)) != 0;
        }

        /** Whether the slot could cook before. */
        @Override
        default boolean stopCooking(int index) {
            int mask = stopped();
            stopped(mask | bit(index), "Campfire.stopCooking");
            return (mask & bit(index)) == 0;
        }
    }

    public interface KEnderChestBlocked extends org.bukkit.block.EnderChest {
        @Override
        default boolean isBlocked() {
            placed(this);
            need("EnderChest.isBlocked");
            return NativeProps.blockNumber(this, ENDER_CHEST_BLOCKED, "EnderChest.isBlocked") != 0;
        }
    }

    // ----- Block actions

    public interface KJukeboxPlay extends org.bukkit.block.Jukebox {
        @Override
        default boolean startPlaying() {
            return actFlag(this, JUKEBOX_START, 0, null, null, "Jukebox.startPlaying");
        }

        @Override
        default boolean eject() {
            return actFlag(this, JUKEBOX_EJECT, 0, null, null, "Jukebox.eject");
        }
    }

    public interface KPotWobble extends org.bukkit.block.DecoratedPot {
        @Override
        default void startWobble(WobbleStyle style) {
            VEntityKinds.notNull(style, "Wobble style");
            act(this, POT_WOBBLE, style == WobbleStyle.POSITIVE ? 0 : 1, null, null, "DecoratedPot.startWobble");
        }
    }

    public interface KCatalystBloom extends org.bukkit.block.SculkCatalyst {
        @Override
        default void bloom(Block block, int charges) {
            VEntityKinds.notNull(block, "Block");
            act(
                    this,
                    CATALYST_BLOOM,
                    charges,
                    null,
                    new int[] {block.getX(), block.getY(), block.getZ()},
                    "SculkCatalyst.bloom");
        }

        @Override
        default void bloom(io.papermc.paper.math.Position position, int charges) {
            VEntityKinds.notNull(position, "Position");
            act(
                    this,
                    CATALYST_BLOOM,
                    charges,
                    null,
                    new int[] {position.blockX(), position.blockY(), position.blockZ()},
                    "SculkCatalyst.bloom");
        }
    }

    public interface KShriek extends org.bukkit.block.SculkShrieker {
        @Override
        default void tryShriek(Player player) {
            act(
                    this,
                    SHRIEKER_SHRIEK,
                    0,
                    player == null ? null : player.getUniqueId(),
                    null,
                    "SculkShrieker.tryShriek");
        }
    }

    public interface KCreakingHeart extends org.bukkit.block.CreakingHeart {
        @Override
        default Creaking getCreaking() {
            if (!isPlaced()) {
                return null;
            }
            need("CreakingHeart.getCreaking");
            UUID id = NativeProps.blockUuid(this, CREAKING_HEART_CREAKING, "CreakingHeart.getCreaking");
            return id == null || !(VEntityKinds.entity(id) instanceof Creaking c) ? null : c;
        }

        @Override
        default void setCreaking(Creaking creaking) {
            placed(this);
            if (creaking != null && !getWorld().equals(creaking.getWorld())) {
                throw new IllegalArgumentException("The creaking is in another world");
            }
            need("CreakingHeart.setCreaking");
            NativeProps.setBlock(
                    this,
                    CREAKING_HEART_CREAKING,
                    () -> NativeProps.uuid(creaking == null ? null : creaking.getUniqueId()),
                    "CreakingHeart.setCreaking");
        }

        @Override
        default Creaking spawnCreaking() {
            MemorySegment v = act(this, CREAKING_HEART_SPAWN, 0, null, null, "CreakingHeart.spawnCreaking");
            if (v.get(JAVA_INT, SoulCore.Value.tag) != SoulCore.VALUE_TAG_UUID) {
                return null;
            }
            UUID id = NativeProps.uuidOf(v);
            Entity e = id == null ? null : VEntityKinds.entity(id);
            return e instanceof Creaking c ? c : null;
        }

        @Override
        default Location spreadResin() {
            MemorySegment v = act(this, CREAKING_HEART_SPREAD, 0, null, null, "CreakingHeart.spreadResin");
            if (v.get(JAVA_INT, SoulCore.Value.tag) != SoulCore.VALUE_TAG_VEC3) {
                return null;
            }
            return new Location(
                    getWorld(),
                    v.get(JAVA_DOUBLE, SoulCore.Value.v + SoulCore.Vec3.x),
                    v.get(JAVA_DOUBLE, SoulCore.Value.v + SoulCore.Vec3.y),
                    v.get(JAVA_DOUBLE, SoulCore.Value.v + SoulCore.Vec3.z));
        }
    }

    // ----- Shelves

    public interface KShelf extends org.bukkit.block.Shelf {
        @Override
        default org.bukkit.inventory.ShelfInventory getInventory() {
            return (org.bukkit.inventory.ShelfInventory)
                    VBlockInventory.create((VTileState) this, "minecraft:shelf", isPlaced());
        }

        @Override
        default org.bukkit.inventory.ShelfInventory getSnapshotInventory() {
            return (org.bukkit.inventory.ShelfInventory)
                    VBlockInventory.create((VTileState) this, "minecraft:shelf", false);
        }
    }
}

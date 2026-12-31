// SPDX-License-Identifier: Apache-2.0
package org.openbukkit.nms;

import static org.openbukkit.nms.SelfTest.check;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.util.List;
import java.util.TreeSet;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.StringTag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.storage.TagValueInput;
import net.minecraft.world.level.storage.ValueInput;

/** Plugins that change an offline player and save it: what they removed is gone, what nobody knows stays. */
final class OfflineSaveSelfTest {
    private OfflineSaveSelfTest() {}

    static void run(FakeHost host, ServerPlayer offline) throws Exception {
        offline.setCustomName(Component.literal("Name"));
        offline.setGlowingTag(true);
        offline.setItemSlot(EquipmentSlot.HEAD, new ItemStack(Items.DIAMOND_HELMET));
        CompoundTag full = saved(host, offline, new CompoundTag());
        check(
                full.contains("CustomName")
                        && full.contains("Glowing")
                        && full.getCompoundOrEmpty("equipment").contains("head"),
                "what an offline player has is saved: " + full.keySet());

        // Every key Mojang's classes read of a player, and keys that must outlive a save.
        TreeSet<String> read = keysRead(offline, full);
        CompoundTag before = full.copy();
        for (String key : read) if (!before.contains(key)) before.put(key, StringTag.valueOf("old"));
        CompoundTag kept = new CompoundTag();
        for (String key :
                List.of("RootVehicle", "ender_pearls", "Paper", "Bukkit.MaxAirSupply", "BukkitValues", "own")) {
            kept.put(key, StringTag.valueOf(key));
        }
        before.merge(kept);

        offline.setCustomName(null);
        offline.setGlowingTag(false);
        offline.setItemSlot(EquipmentSlot.HEAD, ItemStack.EMPTY);
        CompoundTag after = saved(host, offline, before);
        CompoundTag expected = read(host.savedPlayer);
        check(
                !expected.contains("CustomName") && !expected.contains("equipment") && !expected.contains("respawn"),
                "Mojang leaves out what a player has none of: " + expected.keySet());
        expected.merge(kept);
        TreeSet<String> stale = new TreeSet<>(after.keySet());
        stale.removeAll(expected.keySet());
        check(stale.isEmpty(), "nothing a plugin removed stays in the data: " + stale);
        check(after.equals(expected), "the whole data after a save, unknown keys included: " + after.keySet());

        // OpenInv for a player whose world is gone.
        host.chunks.running = true;
        try {
            BlockPos spawn = offline.adjustSpawnLocation(offline.level(), new BlockPos(0, 70, 0));
            check(
                    Math.abs(spawn.getX()) <= 10
                            && Math.abs(spawn.getZ()) <= 10
                            && offline.level().getBlockState(spawn).isAir()
                            && !offline.level().getBlockState(spawn.below()).isAir(),
                    "a spawn place for a player whose world is gone: " + spawn);
        } finally {
            host.chunks.running = false;
        }
    }

    /** {@code before} after the server made the save of the player in it. */
    private static CompoundTag saved(FakeHost host, ServerPlayer offline, CompoundTag before) throws Exception {
        Nms.playerIo().save(offline);
        CompoundTag after = before.copy();
        host.goneKeys.forEach(after::remove);
        read(host.savedPlayer).forEach(after::put);
        return after;
    }

    private static CompoundTag read(byte[] nbt) throws Exception {
        return NbtIo.read(new DataInputStream(new ByteArrayInputStream(nbt)), NbtAccounter.unlimitedHeap());
    }

    private static TreeSet<String> keysRead(ServerPlayer player, CompoundTag data) {
        TreeSet<String> keys = new TreeSet<>();
        ValueInput input = TagValueInput.create(ProblemReporter.DISCARDING, player.registryAccess(), data);
        player.load((ValueInput) Proxy.newProxyInstance(
                OfflineSaveSelfTest.class.getClassLoader(), new Class<?>[] {ValueInput.class}, (self, method, args) -> {
                    if (args != null && args[0] instanceof String key) keys.add(key);
                    try {
                        return method.invoke(input, args);
                    } catch (InvocationTargetException e) {
                        throw e.getCause();
                    }
                }));
        return keys;
    }
}

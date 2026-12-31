// SPDX-License-Identifier: Apache-2.0
package org.openbukkit.nms;

import static org.openbukkit.nms.SelfTest.check;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.util.UUID;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

/** A plugin that shows the inventory of a player who leaves meanwhile, takes from it and then saves the player. */
final class LeftPlayerSelfTest {
    private LeftPlayerSelfTest() {}

    /** {@code offline}: a player whose state is what the server saves of the one that leaves. */
    static void run(FakeHost host, ServerPlayer offline) throws Exception {
        offline.getInventory().setItem(9, new ItemStack(Items.DIAMOND));
        offline.setItemSlot(EquipmentSlot.HEAD, new ItemStack(Items.DIAMOND_HELMET));
        offline.getEnderChestInventory().setItem(0, new ItemStack(Items.EMERALD));
        offline.experienceLevel = 7;
        Nms.playerIo().save(offline);
        host.storedPlayer = host.savedPlayer;
        for (boolean used : new boolean[] {true, false}) {
            ServerPlayer left = Nms.player(UUID.randomUUID());
            var items = left.getInventory().getNonEquipmentItems();
            if (!used) ShadowInventories.quit(left.getUUID());
            Object bukkit = LayerStartSelfTest.packetOnly(left.level());
            Nms.quit(left.getUUID(), bukkit);
            check(PaperBridge.bukkitEntity(left) == bukkit, "a player who left keeps its Bukkit object");
            check(
                    items.get(9).is(Items.DIAMOND)
                            && left.getItemBySlot(EquipmentSlot.HEAD).is(Items.DIAMOND_HELMET)
                            && left.getEnderChestInventory().getItem(0).is(Items.EMERALD)
                            && left.experienceLevel == 7,
                    "a player who left has what it is saved with");
            items.set(9, ItemStack.EMPTY);
            Nms.playerIo().save(left);
            var saved = NbtIo.read(
                    new DataInputStream(new ByteArrayInputStream(host.savedPlayer)), NbtAccounter.unlimitedHeap());
            check(
                    saved.getListOrEmpty("Inventory").isEmpty()
                            && saved.getListOrEmpty("EnderItems").size() == 1
                            && saved.getCompoundOrEmpty("equipment").contains("head")
                            && saved.getIntOr("XpLevel", 0) == 7,
                    "what a plugin takes from a player who left is gone from its data, and only that");
        }
        host.storedPlayer = null;
    }
}

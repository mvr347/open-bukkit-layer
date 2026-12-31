// SPDX-License-Identifier: Apache-2.0
package org.openbukkit.nms;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.attributes.AttributeMap;
import net.minecraft.world.entity.player.Abilities;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractCraftingMenu;
import net.minecraft.world.inventory.ResultContainer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.storage.TagValueInput;

/**
 * The mirrors of players who left. On Paper the player object stays whole after the quit: a plugin
 * that still shows its inventory (OpenInv) changes it there and saves the object as the player's data.
 * A mirror holds only what Soulshale keeps equal in it, so it takes the data the player is saved with:
 * at the quit when plugins use its inventory, else when a plugin first asks it for something.
 */
final class LeftPlayers {
    private LeftPlayers() {}

    /** The field {@code MojangLoader} adds: the player's Bukkit object until the mirror has the data. */
    private static final VarHandle LEFT;

    static {
        try {
            LEFT = MethodHandles.publicLookup().findVarHandle(ServerPlayer.class, "openbukkitLeft", Object.class);
        } catch (ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    /** The player left, and its mirror is none any more; {@code used}: plugins use its inventory now. */
    static void left(ServerPlayer player, Object bukkit, boolean used) {
        PaperBridge.keepBukkitEntity(player, bukkit);
        LEFT.setVolatile(player, bukkit);
        if (used) use(player);
    }

    /** Before a plugin uses a player that is no mirror: one that left has its data from now on. */
    static void use(ServerPlayer player) {
        if (LEFT.getVolatile(player) == null) return;
        synchronized (player) {
            if (LEFT.getVolatile(player) == null) return;
            LEFT.setVolatile(player, null);
            fill(player);
        }
    }

    private static void fill(ServerPlayer player) {
        // What a mirror hands to Soulshale's player: that one may be back in a new session.
        Abilities abilities = new Abilities();
        abilities.apply(player.getAbilities().pack());
        Fields.set(player, Player.class, "abilities", abilities);
        Fields.set(
                player,
                LivingEntity.class,
                "attributes",
                new AttributeMap(net.minecraft.world.entity.ai.attributes.DefaultAttributes.getSupplier(
                        net.minecraft.world.entity.EntityTypes.PLAYER)));
        // The server gave these back into the inventory, or dropped them, before it took the data.
        player.containerMenu.setCarried(ItemStack.EMPTY);
        player.containerMenu = player.inventoryMenu;
        player.inventoryMenu.setCarried(ItemStack.EMPTY);
        player.inventoryMenu.getCraftSlots().clearContent();
        ((ResultContainer) Fields.get(player.inventoryMenu, AbstractCraftingMenu.class, "resultSlots")).clearContent();
        Nms.playerIo()
                .load(player.nameAndId())
                .ifPresent(data ->
                        player.load(TagValueInput.create(ProblemReporter.DISCARDING, player.registryAccess(), data)));
    }
}

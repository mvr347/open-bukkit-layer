// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.JAVA_INT;

import io.papermc.paper.event.block.BlockLockCheckEvent;
import java.lang.foreign.MemorySegment;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.sound.Sound;
import net.kyori.adventure.text.Component;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.event.Event;
import org.openbukkit.abi.SoulCore;
import org.openbukkit.abi.SoulEvents;
import org.openbukkit.abi.SoulMenuTargets;
import org.openbukkit.jvm.Native;

/**
 * Paper's {@code BlockLockCheckEvent}: before the menu of a lockable block opens, by a click or a plugin,
 * once for each half of a chest. A block that stays shut sends the event's locked message and sound.
 */
final class MenuLocks {
    private MenuLocks() {}

    /** The server's event behind it: an older server only has the opening of its unlocked menus. */
    static int kind() {
        return NativeProps.hasEvents43() ? SoulEvents.EVENT_MENU_LOCK : SoulEvents.EVENT_INVENTORY_OPEN;
    }

    /** The server asks for a block whose menu is about to open; the answer goes back with the event. */
    static Events.State asked(MemorySegment e) {
        VPlayer player = Layer.server.players.get(Events.uuid(e, SoulEvents.MenuLockEvent.player));
        if (player == null || !Events.listens(BlockLockCheckEvent.class)) {
            return null;
        }
        VInventoryView opening = player.openingMenu ? player.pendingView : null;
        if (opening != null) {
            // The layer asked its listeners before the menu's open event.
            if (opening.unlocked) e.set(JAVA_INT, SoulEvents.MenuLockEvent.allowed, 1);
            return null;
        }
        Block block = WorldEvents.block((VWorld) player.getWorld(), WorldEvents.pos(e, SoulEvents.MenuLockEvent.pos));
        BlockLockCheckEvent event = event(player, block);
        if (event == null) {
            return null;
        }
        return EventStates.Fire.of(e, event).then(() -> {
            // the answer as another plugin of the server left it
            boolean opens = opens(event, e.get(JAVA_INT, SoulEvents.MenuLockEvent.allowed) != 0);
            e.set(JAVA_INT, SoulEvents.MenuLockEvent.allowed, opens ? 1 : 0);
            e.set(JAVA_INT, SoulEvents.MenuLockEvent.notify, 0);
            if (!opens) tell(event);
        });
    }

    /** For a view that opens where the server cannot ask yet: false when a listener keeps the block shut. */
    static boolean opens(VInventoryView view, Location at) {
        BlockLockCheckEvent event =
                Events.listens(BlockLockCheckEvent.class) ? event(view.player, at.getBlock()) : null;
        if (event == null) return true;
        Layer.server.pluginManager.fire(event);
        view.unlocked = event.getResult() == Event.Result.ALLOW;
        if (event.getResult() != Event.Result.DENY) return true;
        tell(event);
        return false;
    }

    /** For a server that asks only for the menus its own lock check let through. */
    static boolean opens(VPlayer player, Block block) {
        BlockLockCheckEvent event = Events.listens(BlockLockCheckEvent.class) ? event(player, block) : null;
        if (event == null) return true;
        Layer.server.pluginManager.fire(event);
        if (event.getResult() != Event.Result.DENY) return true;
        tell(event);
        return false;
    }

    private static BlockLockCheckEvent event(VPlayer player, Block block) {
        if (!(block.getState(false) instanceof io.papermc.paper.block.LockableTileState state)) {
            return null;
        }
        Component name = state.customName() != null ? state.customName() : containerName(block.getType());
        return new BlockLockCheckEvent(
                block,
                player,
                Component.translatable("container.isLocked", name),
                Sound.sound(Key.key("block.chest.locked"), Sound.Source.BLOCK, 1, 1));
    }

    /** What the listeners decided: their result, else the key's, which they may have replaced. */
    private static boolean opens(BlockLockCheckEvent event, boolean allowed) {
        if (event.getResult() != Event.Result.DEFAULT) {
            return event.getResult() == Event.Result.ALLOW;
        }
        if (!event.isUsingCustomKeyItemStack() || event.getPlayer().getGameMode() == GameMode.SPECTATOR) {
            return allowed;
        }
        Block block = event.getBlock();
        long key = Api.inventoryStack(VItemStack.snbt(event.getKeyItem()));
        try {
            var s = Native.scratch();
            var out = s.alloc(4);
            int status = SoulMenuTargets.unlocks(
                    Ctx.current(),
                    s.world(Api.handle(((VWorld) block.getWorld()).id)),
                    s.pos(block.getX(), block.getY(), block.getZ()),
                    key,
                    out);
            Ctx.check(status, "BlockLockCheckEvent key");
            return status == SoulCore.STATUS_OK && out.get(JAVA_INT, 0) != 0;
        } finally {
            Api.release(key);
        }
    }

    private static void tell(BlockLockCheckEvent event) {
        VPlayer player = (VPlayer) event.getPlayer();
        Block block = event.getBlock();
        // as Vanilla: a container that can have a loot table tells a spectator nothing about its lock
        if (player.getGameMode() == GameMode.SPECTATOR && block.getState(false) instanceof org.bukkit.loot.Lootable) {
            return;
        }
        if (event.getLockedMessage() != null) {
            player.sendActionBar(event.getLockedMessage());
        }
        if (event.getLockedSound() != null) {
            player.playSound(event.getLockedSound(), block.getX() + 0.5, block.getY() + 0.5, block.getZ() + 0.5);
        }
    }

    /** A lockable block entity's default name ({@code getDefaultName}): its container's, not the block's. */
    static Component containerName(org.bukkit.event.inventory.InventoryType type) {
        return containerName(Material.valueOf(
                type == org.bukkit.event.inventory.InventoryType.BREWING ? "BREWING_STAND" : type.name()));
    }

    static Component containerName(Material type) {
        String key = switch (type) {
            case CHEST, TRAPPED_CHEST -> "container.chest";
            case BARREL -> "container.barrel";
            case FURNACE -> "container.furnace";
            case BLAST_FURNACE -> "container.blast_furnace";
            case SMOKER -> "container.smoker";
            case HOPPER -> "container.hopper";
            case DISPENSER -> "container.dispenser";
            case DROPPER -> "container.dropper";
            case BREWING_STAND -> "container.brewing";
            case BEACON -> "container.beacon";
            case CRAFTER -> "container.crafter";
            case LECTERN -> "container.lectern";
            default -> type.name().endsWith("SHULKER_BOX") ? "container.shulkerBox" : type.translationKey();
        };
        return Component.translatable(key);
    }
}

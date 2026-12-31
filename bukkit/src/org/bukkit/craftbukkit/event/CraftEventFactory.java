// SPDX-License-Identifier: GPL-3.0-only
package org.bukkit.craftbukkit.event;

import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.inventory.AbstractContainerMenu;
import org.bukkit.event.inventory.InventoryOpenEvent;

/**
 * The CraftBukkit event calls that plugins in NMS mode use around Mojang's code (OpenInv opens
 * its menus through {@link #callInventoryOpenEventWithTitle}; plugins that place blocks, aim mobs or move
 * entities themselves ask their listeners first: Axiom, LagFixer, TARDIS; eco fires the mend event). Only in NMS mode: it
 * names Mojang's types. Each call fires the Bukkit event and returns it; acting on its outcome is
 * the caller's.
 */
public final class CraftEventFactory {
    private CraftEventFactory() {}

    /** Paper's {@code AbstractContainerMenu.getBukkitView()} (added when NMS mode loads the class, or the plugin's own). */
    private static final java.lang.invoke.MethodHandle VIEW;

    static {
        try {
            VIEW = java.lang.invoke.MethodHandles.publicLookup()
                    .findVirtual(
                            AbstractContainerMenu.class,
                            "getBukkitView",
                            java.lang.invoke.MethodType.methodType(org.bukkit.inventory.InventoryView.class));
        } catch (ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    private static org.bukkit.inventory.InventoryView view(AbstractContainerMenu menu) {
        try {
            return (org.bukkit.inventory.InventoryView) VIEW.invokeExact(menu);
        } catch (Throwable t) {
            throw new IllegalStateException("getBukkitView", t);
        }
    }

    /** Bukkit's open event for a menu a plugin opens itself: the menu, null when a listener cancelled it. */
    public static AbstractContainerMenu callInventoryOpenEvent(ServerPlayer player, AbstractContainerMenu menu) {
        return callInventoryOpenEvent(player, menu, false);
    }

    /** As {@link #callInventoryOpenEvent(ServerPlayer, AbstractContainerMenu)}; {@code cancelled}: the event starts cancelled. */
    public static AbstractContainerMenu callInventoryOpenEvent(
            ServerPlayer player, AbstractContainerMenu menu, boolean cancelled) {
        return callInventoryOpenEventWithTitle(player, menu, cancelled).getSecond();
    }

    /**
     * Bukkit's open event for a menu a plugin opens itself, with the title a listener chose:
     * the title override (null for none) and the menu; both null when a listener cancelled it.
     */
    public static com.mojang.datafixers.util.Pair<net.kyori.adventure.text.Component, AbstractContainerMenu>
            callInventoryOpenEventWithTitle(ServerPlayer player, AbstractContainerMenu menu) {
        return callInventoryOpenEventWithTitle(player, menu, false);
    }

    /** As {@link #callInventoryOpenEventWithTitle(ServerPlayer, AbstractContainerMenu)}; the event may start cancelled. */
    public static com.mojang.datafixers.util.Pair<net.kyori.adventure.text.Component, AbstractContainerMenu>
            callInventoryOpenEventWithTitle(ServerPlayer player, AbstractContainerMenu menu, boolean cancelled) {
        if (player.containerMenu != player.inventoryMenu) {
            org.openbukkit.nms.Nms.dropPluginMenu(player.getUUID(), "OPEN_NEW", false);
            if (player.containerMenu != player.inventoryMenu) player.closeContainer();
        }
        Object viewer = org.openbukkit.nms.PaperBridge.bukkitEntity(player);
        // Containers know who looks at them: OpenInv keeps a player it shows until nobody does.
        AbstractContainerMenu before = player.containerMenu;
        org.openbukkit.nms.PaperBridge.transferTo(before, menu, viewer);
        InventoryOpenEvent event = new InventoryOpenEvent(view(menu));
        event.setCancelled(cancelled);
        org.bukkit.Bukkit.getPluginManager().callEvent(event);
        if (event.isCancelled()) {
            org.openbukkit.nms.PaperBridge.transferTo(menu, before, viewer);
            return com.mojang.datafixers.util.Pair.of(null, null);
        }
        return com.mojang.datafixers.util.Pair.of(event.titleOverride(), menu);
    }

    /**
     * Bukkit's prepare event of the result of a menu a plugin runs (anvil, smithing table,
     * grindstone, else Paper's general one): the result slot of the view's top inventory then holds
     * the event's result.
     */
    public static void callPrepareResultEvent(AbstractContainerMenu menu, int resultSlot) {
        org.bukkit.inventory.InventoryView view = view(menu);
        org.bukkit.inventory.ItemStack result = view.getTopInventory().getItem(resultSlot);
        com.destroystokyo.paper.event.inventory.PrepareResultEvent event;
        if (view instanceof org.bukkit.inventory.view.AnvilView anvil) {
            event = new org.bukkit.event.inventory.PrepareAnvilEvent(anvil, result);
        } else if (view.getTopInventory() instanceof org.bukkit.inventory.SmithingInventory) {
            event = new org.bukkit.event.inventory.PrepareSmithingEvent(view, result);
        } else if (view.getTopInventory() instanceof org.bukkit.inventory.GrindstoneInventory) {
            event = new org.bukkit.event.inventory.PrepareGrindstoneEvent(view, result);
        } else {
            event = new com.destroystokyo.paper.event.inventory.PrepareResultEvent(view, result);
        }
        org.bukkit.Bukkit.getPluginManager().callEvent(event);
        event.getInventory().setItem(resultSlot, event.getResult());
    }

    /** Bukkit's entity of a Mojang entity (its mirror's), null for one only a plugin's level has. */
    private static org.bukkit.entity.Entity bukkit(net.minecraft.world.entity.Entity entity) {
        return entity == null ? null : org.openbukkit.NativeAccess.entity(entity.getUUID());
    }

    private static org.bukkit.World world(net.minecraft.world.level.Level level) {
        org.bukkit.NamespacedKey key = org.bukkit.NamespacedKey.fromString(
                level.dimension().identifier().toString());
        org.bukkit.World world = key == null ? null : org.bukkit.Bukkit.getWorld(key);
        if (world == null) {
            throw new IllegalArgumentException("no Bukkit world for " + key);
        }
        return world;
    }

    private static org.bukkit.inventory.EquipmentSlot slot(net.minecraft.world.InteractionHand hand) {
        return hand == net.minecraft.world.InteractionHand.OFF_HAND
                ? org.bukkit.inventory.EquipmentSlot.OFF_HAND
                : org.bukkit.inventory.EquipmentSlot.HAND;
    }

    /**
     * Whether a player may build at a column, as the server's spawn protection decides: anywhere
     * outside the main world's protected square around its spawn, while nobody is an operator, or
     * as an operator.
     */
    private static boolean canBuild(org.bukkit.World world, org.bukkit.entity.Player player, int x, int z) {
        int radius = org.bukkit.Bukkit.getSpawnRadius();
        if (radius <= 0
                || !world.equals(org.bukkit.Bukkit.getWorlds().getFirst())
                || org.bukkit.Bukkit.getOperators().isEmpty()
                || player.isOp()) {
            return true;
        }
        org.bukkit.Location spawn = world.getSpawnLocation();
        return Math.max(Math.abs(x - spawn.getBlockX()), Math.abs(z - spawn.getBlockZ())) > radius;
    }

    private static org.bukkit.entity.Player player(net.minecraft.world.entity.player.Player who) {
        if (bukkit(who) instanceof org.bukkit.entity.Player p) {
            return p;
        }
        throw new IllegalArgumentException("no Bukkit player for " + who.getUUID());
    }

    /**
     * Bukkit's place event of a block {@code who} placed with the item in {@code hand}:
     * {@code replaced} is the block's state before (its location is the placed block), {@code
     * clicked} the block placed against.
     */
    public static org.bukkit.event.block.BlockPlaceEvent callBlockPlaceEvent(
            net.minecraft.server.level.ServerLevel level,
            net.minecraft.world.entity.player.Player who,
            net.minecraft.world.InteractionHand hand,
            org.bukkit.block.BlockState replaced,
            net.minecraft.core.BlockPos clicked) {
        org.bukkit.World world = world(level);
        org.bukkit.entity.Player player = player(who);
        org.bukkit.inventory.EquipmentSlot slot = slot(hand);
        org.bukkit.block.Block placed = replaced.getBlock();
        var event = new org.bukkit.event.block.BlockPlaceEvent(
                placed,
                replaced,
                world.getBlockAt(clicked.getX(), clicked.getY(), clicked.getZ()),
                player.getInventory().getItem(slot),
                player,
                canBuild(world, player, placed.getX(), placed.getZ()),
                slot);
        org.bukkit.Bukkit.getPluginManager().callEvent(event);
        return event;
    }

    /** As {@link #callBlockPlaceEvent} for a placement of several blocks ({@code replaced}: their states before). */
    public static org.bukkit.event.block.BlockMultiPlaceEvent callBlockMultiPlaceEvent(
            net.minecraft.server.level.ServerLevel level,
            net.minecraft.world.entity.player.Player who,
            net.minecraft.world.InteractionHand hand,
            java.util.List<org.bukkit.block.BlockState> replaced,
            net.minecraft.core.BlockPos clicked) {
        org.bukkit.World world = world(level);
        org.bukkit.entity.Player player = player(who);
        org.bukkit.inventory.EquipmentSlot slot = slot(hand);
        boolean canBuild = true;
        for (org.bukkit.block.BlockState state : replaced) {
            canBuild &= canBuild(world, player, state.getX(), state.getZ());
        }
        var event = new org.bukkit.event.block.BlockMultiPlaceEvent(
                replaced,
                world.getBlockAt(clicked.getX(), clicked.getY(), clicked.getZ()),
                player.getInventory().getItem(slot),
                player,
                canBuild,
                slot);
        org.bukkit.Bukkit.getPluginManager().callEvent(event);
        return event;
    }

    /** Bukkit's target event of {@code entity} choosing {@code target} (null: losing its target). */
    public static org.bukkit.event.entity.EntityTargetLivingEntityEvent callEntityTargetLivingEvent(
            net.minecraft.world.entity.Entity entity,
            net.minecraft.world.entity.LivingEntity target,
            org.bukkit.event.entity.EntityTargetEvent.TargetReason reason) {
        org.bukkit.entity.Entity self = bukkit(entity);
        if (self == null) {
            throw new IllegalArgumentException("no Bukkit entity for " + entity.getUUID());
        }
        var event = new org.bukkit.event.entity.EntityTargetLivingEntityEvent(
                self, bukkit(target) instanceof org.bukkit.entity.LivingEntity l ? l : null, reason);
        org.bukkit.Bukkit.getPluginManager().callEvent(event);
        return event;
    }

    /** Bukkit's teleport event of {@code entity} moving to x, y, z of its world (keeping where it looks). */
    public static org.bukkit.event.entity.EntityTeleportEvent callEntityTeleportEvent(
            net.minecraft.world.entity.Entity entity, double x, double y, double z) {
        org.bukkit.entity.Entity self = bukkit(entity);
        if (self == null) {
            throw new IllegalArgumentException("no Bukkit entity for " + entity.getUUID());
        }
        org.bukkit.Location from = self.getLocation();
        org.bukkit.Location to = new org.bukkit.Location(from.getWorld(), x, y, z, from.getYaw(), from.getPitch());
        var event = new org.bukkit.event.entity.EntityTeleportEvent(self, from, to);
        org.bukkit.Bukkit.getPluginManager().callEvent(event);
        return event;
    }

    /**
     * Bukkit's mend event of {@code orb} repairing {@code item} (the stack itself, as a mirror) in
     * {@code slot} of {@code who} by {@code repairAmount} durability for {@code consumedExperience}.
     */
    public static org.bukkit.event.player.PlayerItemMendEvent callPlayerItemMendEvent(
            net.minecraft.world.entity.player.Player who,
            net.minecraft.world.entity.ExperienceOrb orb,
            net.minecraft.world.item.ItemStack item,
            net.minecraft.world.entity.EquipmentSlot slot,
            int repairAmount,
            int consumedExperience) {
        var event = new org.bukkit.event.player.PlayerItemMendEvent(
                player(who),
                org.bukkit.craftbukkit.inventory.CraftItemStack.asCraftMirror(item),
                org.bukkit.craftbukkit.CraftEquipmentSlot.getSlot(slot),
                bukkit(orb) instanceof org.bukkit.entity.ExperienceOrb o ? o : null,
                repairAmount,
                consumedExperience);
        org.bukkit.Bukkit.getPluginManager().callEvent(event);
        return event;
    }
}

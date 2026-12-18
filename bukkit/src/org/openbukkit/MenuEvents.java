// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.JAVA_INT;
import static org.openbukkit.Events.str;
import static org.openbukkit.Events.uuid;

import com.destroystokyo.paper.event.block.AnvilDamagedEvent;
import com.destroystokyo.paper.event.inventory.PrepareResultEvent;
import io.papermc.paper.event.player.CartographyItemEvent;
import java.lang.foreign.MemorySegment;
import java.lang.invoke.MethodHandle;
import java.util.LinkedHashMap;
import java.util.Map;
import net.kyori.adventure.text.Component;
import org.bukkit.NamespacedKey;
import org.bukkit.Registry;
import org.bukkit.block.Block;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.enchantments.EnchantmentOffer;
import org.bukkit.event.Event;
import org.bukkit.event.enchantment.EnchantItemEvent;
import org.bukkit.event.enchantment.PrepareItemEnchantEvent;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryAction;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCreativeEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.event.inventory.PrepareGrindstoneEvent;
import org.bukkit.event.inventory.PrepareInventoryResultEvent;
import org.bukkit.event.inventory.PrepareItemCraftEvent;
import org.bukkit.event.inventory.PrepareSmithingEvent;
import org.bukkit.event.inventory.SmithItemEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.Recipe;
import org.openbukkit.abi.SoulCore;
import org.openbukkit.abi.SoulEvents;
import org.openbukkit.jvm.Native;

/**
 * Native menu events → Bukkit events: results of crafting grids, anvils, smithing tables,
 * grindstones, stonecutters, looms and cartography tables being prepared, enchanting offers and
 * enchanting, creative inventory slots, anvils getting damaged, and the special click events of
 * result slots.
 */
final class MenuEvents {
    private MenuEvents() {}

    static void kinds(Map<Class<? extends Event>, Integer> m) {
        // One handler list (PrepareInventoryResultEvent's): EventStates.implied adds the anvil.
        m.put(PrepareInventoryResultEvent.class, SoulEvents.event.PREPARE_RESULT);
        m.put(PrepareResultEvent.class, SoulEvents.event.PREPARE_RESULT);
        m.put(PrepareSmithingEvent.class, SoulEvents.event.PREPARE_RESULT);
        m.put(PrepareGrindstoneEvent.class, SoulEvents.event.PREPARE_RESULT);
        m.put(com.destroystokyo.paper.event.inventory.PrepareGrindstoneEvent.class, SoulEvents.event.PREPARE_RESULT);
        m.put(PrepareItemCraftEvent.class, SoulEvents.event.CRAFT_PREPARE);
        m.put(EnchantItemEvent.class, SoulEvents.event.ENCHANT_ITEM);
        m.put(PrepareItemEnchantEvent.class, SoulEvents.event.ENCHANT_PREPARE);
        m.put(InventoryCreativeEvent.class, SoulEvents.event.INVENTORY_CREATIVE);
        m.put(SmithItemEvent.class, SoulEvents.event.INVENTORY_CLICK);
        m.put(CartographyItemEvent.class, SoulEvents.event.INVENTORY_CLICK);
        m.put(AnvilDamagedEvent.class, SoulEvents.event.ANVIL_DAMAGE);
    }

    static Events.State create(int kind, MemorySegment h) {
        return switch (kind) {
            case SoulEvents.event.PREPARE_RESULT -> prepare(h.reinterpret(SoulEvents.ResultPrepareEvent.SIZE));
            case SoulEvents.event.CRAFT_PREPARE -> craft(h.reinterpret(SoulEvents.CraftPrepareEvent.SIZE));
            case SoulEvents.event.ENCHANT_PREPARE -> offers(h.reinterpret(SoulEvents.EnchantPrepareEvent.SIZE));
            case SoulEvents.event.ENCHANT_ITEM -> enchant(h.reinterpret(SoulEvents.EnchantEvent.SIZE));
            case SoulEvents.event.INVENTORY_CREATIVE -> creative(h.reinterpret(SoulEvents.CreativeSlotEvent.SIZE));
            case SoulEvents.event.ANVIL_DAMAGE -> anvilDamage(h.reinterpret(SoulEvents.AnvilDamageEvent.SIZE));
            default -> null;
        };
    }

    // ----- Views

    /** The player's open menu of a type (a view of the server's menu when the layer has none). */
    static VInventoryView view(VPlayer p, String menuType) {
        if (menuType.equals("minecraft:inventory")) {
            return p.ownView();
        }
        VMenuInventory top = VMenuInventory.create(p, menuType);
        VInventoryView open = p.openView;
        Class<? extends VInventoryView> typed = VMenuViews.viewClass(menuType);
        if (open != null && open.top.getType() == top.getType() && (typed == null || typed.isInstance(open))) {
            return open;
        }
        return VInventoryView.create(p, top, Component.empty());
    }

    // ----- Clicks

    /** Whether a click takes the stack of its slot (the core's craft events for result slots). */
    private static boolean takes(ClickType type) {
        return switch (type) {
            case LEFT, RIGHT, SHIFT_LEFT, SHIFT_RIGHT, NUMBER_KEY, SWAP_OFFHAND, DROP, CONTROL_DROP -> true;
            default -> false;
        };
    }

    /**
     * The click event of a menu slot: {@code SmithItemEvent} on a smithing table's result, Paper's
     * {@code CartographyItemEvent} on a cartography table's, else a plain one; null on a crafting
     * result the click takes while craft events are delivered ({@code CraftItemEvent} comes in its
     * place, as on Paper).
     */
    static InventoryClickEvent click(
            VInventoryView view,
            InventoryType.SlotType slotType,
            int slot,
            ClickType type,
            InventoryAction action,
            int button,
            ItemStack current) {
        InventoryType t = view.top.getType();
        boolean server = !(view.top instanceof VCustomInventory);
        boolean key = type == ClickType.NUMBER_KEY;
        if (server
                && slot == 0
                && (t == InventoryType.CRAFTING || t == InventoryType.WORKBENCH)
                && takes(type)
                && current != null
                && !current.isEmpty()
                && Events.subscribed.contains(SoulEvents.event.CRAFT_ITEM)) {
            return null;
        }
        if (server && t == InventoryType.SMITHING && slot == VMenuViews.resultSlot(t)) {
            return key
                    ? new SmithItemEvent(view, slotType, slot, type, action, button)
                    : new SmithItemEvent(view, slotType, slot, type, action);
        }
        if (server && t == InventoryType.CARTOGRAPHY && slot == VMenuViews.resultSlot(t)) {
            return key
                    ? new CartographyItemEvent(view, slotType, slot, type, action, button)
                    : new CartographyItemEvent(view, slotType, slot, type, action);
        }
        return key
                ? new InventoryClickEvent(view, slotType, slot, type, action, button)
                : new InventoryClickEvent(view, slotType, slot, type, action);
    }

    // ----- Results

    /** Smithing tables, grindstones (Bukkit's event), stonecutters, looms and cartography tables (Paper's). */
    private static Events.State prepare(MemorySegment e) {
        VPlayer p = Layer.server.players.get(uuid(e, SoulEvents.ResultPrepareEvent.player));
        if (p == null || !Events.listens(PrepareInventoryResultEvent.class)) {
            return null;
        }
        String type = str(e, SoulEvents.ResultPrepareEvent.menu_type);
        VInventoryView view = view(p, type);
        ItemStack result = WorldEvents.stack(e, SoulEvents.ResultPrepareEvent.result);
        PrepareResultEvent event = switch (type) {
            case "minecraft:smithing" -> new PrepareSmithingEvent(view, result);
            case "minecraft:grindstone" -> new PrepareGrindstoneEvent(view, result);
            default -> new PrepareResultEvent(view, result);
        };
        return EventStates.Fire.of(
                e, event, ContainerEvents.stackBack(e, SoulEvents.ResultPrepareEvent.result, event::getResult, result));
    }

    /** The constructor of the generated crafting grid, made on first use. */
    private static final class Prepared {
        static final MethodHandle NEW =
                Impl.constructor(VMenuViews.PreparedCrafting.class, VPlayer.class, String.class);
    }

    /** The grid's result through the event's crafting inventory ({@code getInventory().setResult}). */
    private static Events.State craft(MemorySegment e) {
        VPlayer p = Layer.server.players.get(uuid(e, SoulEvents.CraftPrepareEvent.player));
        boolean listens = Events.listens(PrepareItemCraftEvent.class);
        if (p == null || (!listens && VRecipes.EXACT_RECIPES.isEmpty())) {
            return null;
        }
        VInventoryView open = p.openView;
        boolean table = open != null
                && open.top.getType() == InventoryType.WORKBENCH
                && !(open.top instanceof VCustomInventory);
        VMenuViews.PreparedCrafting grid;
        // A String variable: invokeExact takes the static type of its arguments.
        String menu = table ? "minecraft:crafting" : "minecraft:inventory";
        try {
            grid = (VMenuViews.PreparedCrafting) Prepared.NEW.invokeExact(p, menu);
        } catch (Throwable t) {
            throw Native.rethrow(t);
        }
        String id = str(e, SoulEvents.CraftPrepareEvent.recipe);
        NamespacedKey key = id.isEmpty() ? null : NamespacedKey.fromString(id);
        grid.recipe = key == null ? null : Layer.server.getRecipe(key);
        ItemStack result = WorldEvents.stack(e, SoulEvents.CraftPrepareEvent.result);
        grid.result = result.clone();
        Recipe exact = VRecipes.EXACT_RECIPES.get(id);
        if (exact != null && !VRecipes.matchesExact(exact, grid.getMatrix())) {
            grid.result = null;
        }
        if (!listens) {
            if (grid.result == null && !result.isEmpty()) {
                ContainerEvents.stackBack(e, SoulEvents.CraftPrepareEvent.result, () -> null, result).run();
            }
            return null;
        }
        VInventoryView view =
                VInventoryView.create(p, grid, table ? open.title : Component.translatable("container.crafting"));
        PrepareItemCraftEvent event = new PrepareItemCraftEvent(grid, view, id.equals("minecraft:repair_item"));
        return EventStates.Fire.of(
                e, event, ContainerEvents.stackBack(e, SoulEvents.CraftPrepareEvent.result, () -> grid.result, result));
    }

    // ----- Enchanting

    static Enchantment enchantment(String key) {
        NamespacedKey k = key == null || key.isEmpty() ? null : NamespacedKey.fromString(key);
        try {
            return k == null ? null : Registry.ENCHANTMENT.get(k);
        } catch (RuntimeException ex) {
            return null;
        }
    }

    /** The three offers, changed in place in the native array; cancelling shows none. */
    private static Events.State offers(MemorySegment e) {
        VPlayer p = Layer.server.players.get(uuid(e, SoulEvents.EnchantPrepareEvent.player));
        if (p == null || !(p.getWorld() instanceof VWorld w) || !Events.listens(PrepareItemEnchantEvent.class)) {
            return null;
        }
        int n = Math.min(3, WorldEvents.count(e, SoulEvents.EnchantPrepareEvent.offers));
        MemorySegment list = WorldEvents.items(e, SoulEvents.EnchantPrepareEvent.offers, SoulEvents.EnchantOffer.SIZE);
        EnchantmentOffer[] offers = new EnchantmentOffer[3];
        for (int i = 0; i < n; i++) {
            long at = i * SoulEvents.EnchantOffer.SIZE;
            Enchantment ench = enchantment(Api.keyName(list.get(JAVA_INT, at + SoulEvents.EnchantOffer.enchantment)));
            int cost = list.get(JAVA_INT, at + SoulEvents.EnchantOffer.cost);
            if (ench != null && cost > 0) {
                offers[i] = new EnchantmentOffer(ench, list.get(JAVA_INT, at + SoulEvents.EnchantOffer.level), cost);
            }
        }
        if (!(view(p, "minecraft:enchantment") instanceof VMenuViews.Enchanting view)) {
            return null;
        }
        // The view keeps them: the enchanting event's hint and button.
        view.shown = offers;
        Block table = WorldEvents.block(w, WorldEvents.pos(e, SoulEvents.EnchantPrepareEvent.pos));
        PrepareItemEnchantEvent event = new PrepareItemEnchantEvent(
                p,
                view,
                table,
                WorldEvents.stack(e, SoulEvents.EnchantPrepareEvent.item),
                offers,
                e.get(JAVA_INT, SoulEvents.EnchantPrepareEvent.bonus));
        return EventStates.Fire.of(e, event, () -> {
                    for (int i = 0; i < n; i++) {
                        long at = i * SoulEvents.EnchantOffer.SIZE;
                        EnchantmentOffer o = offers[i];
                        list.set(
                                JAVA_INT,
                                at + SoulEvents.EnchantOffer.enchantment,
                                o == null
                                        ? SoulCore.key.NONE
                                        : Api.key(o.getEnchantment().getKey().toString()));
                        list.set(JAVA_INT, at + SoulEvents.EnchantOffer.level, o == null ? 0 : o.getEnchantmentLevel());
                        list.set(JAVA_INT, at + SoulEvents.EnchantOffer.cost, o == null ? 0 : o.getCost());
                    }
                })
                .then(() -> {
                    if (event.isCancelled()) {
                        java.util.Arrays.fill(offers, null);
                    }
                });
    }

    /** The enchantments of an {@code ItemEnchantments} SNBT (its {@code levels}, or the map itself). */
    static Map<Enchantment, Integer> enchantments(String snbt) {
        Map<String, Object> m = Snbt.compound(snbt);
        Object levels = m.get("levels") instanceof Map<?, ?> l ? l : m;
        Map<Enchantment, Integer> out = new LinkedHashMap<>();
        if (levels instanceof Map<?, ?> map) {
            map.forEach((k, v) -> {
                Enchantment ench = enchantment(String.valueOf(k));
                if (ench != null && v instanceof Number level) {
                    out.put(ench, level.intValue());
                }
            });
        }
        return out;
    }

    /**
     * The item and the level cost can be changed; the enchantments are the server's (the record
     * takes none back). The button and the hint are those of the shown offer of this cost.
     */
    private static Events.State enchant(MemorySegment e) {
        VPlayer p = Layer.server.players.get(uuid(e, SoulEvents.EnchantEvent.player));
        if (p == null || !(p.getWorld() instanceof VWorld w) || !Events.listens(EnchantItemEvent.class)) {
            return null;
        }
        int cost = e.get(JAVA_INT, SoulEvents.EnchantEvent.cost);
        Map<Enchantment, Integer> enchants = enchantments(str(e, SoulEvents.EnchantEvent.enchantments));
        VInventoryView view = view(p, "minecraft:enchantment");
        EnchantmentOffer[] shown = view instanceof VMenuViews.Enchanting en ? en.shown : new EnchantmentOffer[3];
        int button = 0;
        Enchantment hint =
                enchants.isEmpty() ? null : enchants.keySet().iterator().next();
        int hintLevel = hint == null ? 0 : enchants.get(hint);
        for (int i = 0; i < shown.length; i++) {
            if (shown[i] != null && shown[i].getCost() == cost) {
                button = i;
                hint = shown[i].getEnchantment();
                hintLevel = shown[i].getEnchantmentLevel();
                break;
            }
        }
        Block table = WorldEvents.block(w, WorldEvents.pos(e, SoulEvents.EnchantEvent.pos));
        ItemStack item = WorldEvents.stack(e, SoulEvents.EnchantEvent.item);
        EnchantItemEvent event = new EnchantItemEvent(p, view, table, item, cost, enchants, hint, hintLevel, button);
        Runnable back = ContainerEvents.stackBack(e, SoulEvents.EnchantEvent.item, event::getItem, item);
        return EventStates.Fire.of(e, event, () -> {
            back.run();
            e.set(JAVA_INT, SoulEvents.EnchantEvent.cost, event.getExpLevelCost());
        });
    }

    // ----- Creative slots and anvils

    /** A creative player's slot of its inventory menu: the stack (the event's cursor) can be changed. */
    private static Events.State creative(MemorySegment e) {
        VPlayer p = Layer.server.players.get(uuid(e, SoulEvents.CreativeSlotEvent.player));
        if (p == null || !Events.listens(InventoryCreativeEvent.class)) {
            return null;
        }
        int slot = e.get(JAVA_INT, SoulEvents.CreativeSlotEvent.slot);
        boolean drop = slot < 0;
        InventoryType.SlotType type = drop
                ? InventoryType.SlotType.OUTSIDE
                : slot >= 36
                        ? InventoryType.SlotType.QUICKBAR
                        : slot >= 5 && slot < 9 ? InventoryType.SlotType.ARMOR : InventoryType.SlotType.CONTAINER;
        ItemStack item = WorldEvents.stack(e, SoulEvents.CreativeSlotEvent.item);
        InventoryCreativeEvent event = new InventoryCreativeEvent(p.ownView(), type, drop ? -999 : slot, item.clone());
        return EventStates.Fire.of(
                e, event, ContainerEvents.stackBack(e, SoulEvents.CreativeSlotEvent.item, event::getCursor, item));
    }

    /** The damage is the anvil's next state: 1 chipped, 2 damaged, 3 broken (0 keeps it). */
    private static Events.State anvilDamage(MemorySegment e) {
        VPlayer p = Layer.server.players.get(uuid(e, SoulEvents.AnvilDamageEvent.player));
        if (p == null || !(p.getWorld() instanceof VWorld w) || !Events.listens(AnvilDamagedEvent.class)) {
            return null;
        }
        int[] pos = WorldEvents.pos(e, SoulEvents.AnvilDamageEvent.pos);
        int state = Math.max(0, e.get(JAVA_INT, SoulEvents.AnvilDamageEvent.state));
        AnvilDamagedEvent event = new AnvilDamagedEvent(
                VMenuViews.anvilView(p),
                VBlock.withState(w, pos[0], pos[1], pos[2], state).getBlockData());
        AnvilDamagedEvent.DamageState[] states = AnvilDamagedEvent.DamageState.values();
        event.setDamageState(
                states[Math.clamp(e.get(JAVA_INT, SoulEvents.AnvilDamageEvent.damage), 0, states.length - 1)]);
        return EventStates.Fire.of(
                e,
                event,
                () -> e.set(
                        JAVA_INT,
                        SoulEvents.AnvilDamageEvent.damage,
                        event.getDamageState().ordinal()));
    }
}

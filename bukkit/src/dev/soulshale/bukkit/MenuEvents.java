// SPDX-License-Identifier: GPL-3.0-only
package dev.soulshale.bukkit;

import com.destroystokyo.paper.event.block.AnvilDamagedEvent;
import com.destroystokyo.paper.event.inventory.PrepareResultEvent;
import dev.soulshale.jvm.Native;
import dev.soulshale.jvm.abi.SsCore;
import dev.soulshale.jvm.abi.SsEvents;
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

import static dev.soulshale.bukkit.Events.str;
import static dev.soulshale.bukkit.Events.uuid;
import static java.lang.foreign.ValueLayout.JAVA_INT;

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
        m.put(PrepareInventoryResultEvent.class, SsEvents.event.PREPARE_RESULT);
        m.put(PrepareResultEvent.class, SsEvents.event.PREPARE_RESULT);
        m.put(PrepareSmithingEvent.class, SsEvents.event.PREPARE_RESULT);
        m.put(PrepareGrindstoneEvent.class, SsEvents.event.PREPARE_RESULT);
        m.put(com.destroystokyo.paper.event.inventory.PrepareGrindstoneEvent.class, SsEvents.event.PREPARE_RESULT);
        m.put(PrepareItemCraftEvent.class, SsEvents.event.CRAFT_PREPARE);
        m.put(EnchantItemEvent.class, SsEvents.event.ENCHANT_ITEM);
        m.put(PrepareItemEnchantEvent.class, SsEvents.event.ENCHANT_PREPARE);
        m.put(InventoryCreativeEvent.class, SsEvents.event.INVENTORY_CREATIVE);
        m.put(SmithItemEvent.class, SsEvents.event.INVENTORY_CLICK);
        m.put(CartographyItemEvent.class, SsEvents.event.INVENTORY_CLICK);
        m.put(AnvilDamagedEvent.class, SsEvents.event.ANVIL_DAMAGE);
    }

    static Events.State create(int kind, MemorySegment h) {
        return switch (kind) {
            case SsEvents.event.PREPARE_RESULT -> prepare(h.reinterpret(SsEvents.ResultPrepareEvent.SIZE));
            case SsEvents.event.CRAFT_PREPARE -> craft(h.reinterpret(SsEvents.CraftPrepareEvent.SIZE));
            case SsEvents.event.ENCHANT_PREPARE -> offers(h.reinterpret(SsEvents.EnchantPrepareEvent.SIZE));
            case SsEvents.event.ENCHANT_ITEM -> enchant(h.reinterpret(SsEvents.EnchantEvent.SIZE));
            case SsEvents.event.INVENTORY_CREATIVE -> creative(h.reinterpret(SsEvents.CreativeSlotEvent.SIZE));
            case SsEvents.event.ANVIL_DAMAGE -> anvilDamage(h.reinterpret(SsEvents.AnvilDamageEvent.SIZE));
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
    static InventoryClickEvent click(VInventoryView view, InventoryType.SlotType slotType, int slot, ClickType type,
            InventoryAction action, int button, ItemStack current) {
        InventoryType t = view.top.getType();
        boolean server = !(view.top instanceof VCustomInventory);
        boolean key = type == ClickType.NUMBER_KEY;
        if (server && slot == 0 && (t == InventoryType.CRAFTING || t == InventoryType.WORKBENCH) && takes(type)
                && current != null && !current.isEmpty() && Events.subscribed.contains(SsEvents.event.CRAFT_ITEM)) {
            return null;
        }
        if (server && t == InventoryType.SMITHING && slot == VMenuViews.resultSlot(t)) {
            return key ? new SmithItemEvent(view, slotType, slot, type, action, button) : new SmithItemEvent(view, slotType, slot, type, action);
        }
        if (server && t == InventoryType.CARTOGRAPHY && slot == VMenuViews.resultSlot(t)) {
            return key ? new CartographyItemEvent(view, slotType, slot, type, action, button)
                    : new CartographyItemEvent(view, slotType, slot, type, action);
        }
        return key ? new InventoryClickEvent(view, slotType, slot, type, action, button) : new InventoryClickEvent(view, slotType, slot, type, action);
    }

    // ----- Results

    /** Smithing tables, grindstones (Bukkit's event), stonecutters, looms and cartography tables (Paper's). */
    private static Events.State prepare(MemorySegment e) {
        VPlayer p = Layer.server.players.get(uuid(e, SsEvents.ResultPrepareEvent.player));
        if (p == null || !Events.listens(PrepareInventoryResultEvent.class)) {
            return null;
        }
        String type = str(e, SsEvents.ResultPrepareEvent.menu_type);
        VInventoryView view = view(p, type);
        ItemStack result = WorldEvents.stack(e, SsEvents.ResultPrepareEvent.result);
        PrepareResultEvent event = switch (type) {
            case "minecraft:smithing" -> new PrepareSmithingEvent(view, result);
            case "minecraft:grindstone" -> new PrepareGrindstoneEvent(view, result);
            default -> new PrepareResultEvent(view, result);
        };
        return EventStates.Fire.of(e, event, ContainerEvents.stackBack(e, SsEvents.ResultPrepareEvent.result, event::getResult, result));
    }

    /** The constructor of the generated crafting grid, made on first use. */
    private static final class Prepared {
        static final MethodHandle NEW = Impl.constructor(VMenuViews.PreparedCrafting.class, VPlayer.class, String.class);
    }

    /** The grid's result through the event's crafting inventory ({@code getInventory().setResult}). */
    private static Events.State craft(MemorySegment e) {
        VPlayer p = Layer.server.players.get(uuid(e, SsEvents.CraftPrepareEvent.player));
        boolean listens = Events.listens(PrepareItemCraftEvent.class);
        if (p == null || (!listens && !VRecipes.hasExactChoiceRecipes)) {
            return null;
        }
        VInventoryView open = p.openView;
        boolean table = open != null && open.top.getType() == InventoryType.WORKBENCH && !(open.top instanceof VCustomInventory);
        VMenuViews.PreparedCrafting grid;
        // A String variable: invokeExact takes the static type of its arguments.
        String menu = table ? "minecraft:crafting" : "minecraft:inventory";
        try {
            grid = (VMenuViews.PreparedCrafting) Prepared.NEW.invokeExact(p, menu);
        } catch (Throwable t) {
            throw Native.rethrow(t);
        }
        String id = str(e, SsEvents.CraftPrepareEvent.recipe);
        NamespacedKey key = id.isEmpty() ? null : NamespacedKey.fromString(id);
        grid.recipe = key == null ? null : Layer.server.getRecipe(key);
        ItemStack result = WorldEvents.stack(e, SsEvents.CraftPrepareEvent.result);
        grid.result = (grid.recipe != null && !VRecipes.matchesExactChoices(grid.recipe, grid.getMatrix()))
                ? ItemStack.empty()
                : result.clone();
        VInventoryView view = VInventoryView.create(p, grid, table ? open.title : Component.translatable("container.crafting"));
        PrepareItemCraftEvent event = new PrepareItemCraftEvent(grid, view, id.equals("minecraft:repair_item"));
        return EventStates.Fire.of(e, event, ContainerEvents.stackBack(e, SsEvents.CraftPrepareEvent.result, () -> grid.result, result));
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
        VPlayer p = Layer.server.players.get(uuid(e, SsEvents.EnchantPrepareEvent.player));
        if (p == null || !(p.getWorld() instanceof VWorld w) || !Events.listens(PrepareItemEnchantEvent.class)) {
            return null;
        }
        int n = Math.min(3, WorldEvents.count(e, SsEvents.EnchantPrepareEvent.offers));
        MemorySegment list = WorldEvents.items(e, SsEvents.EnchantPrepareEvent.offers, SsEvents.EnchantOffer.SIZE);
        EnchantmentOffer[] offers = new EnchantmentOffer[3];
        for (int i = 0; i < n; i++) {
            long at = i * SsEvents.EnchantOffer.SIZE;
            Enchantment ench = enchantment(Api.keyName(list.get(JAVA_INT, at + SsEvents.EnchantOffer.enchantment)));
            int cost = list.get(JAVA_INT, at + SsEvents.EnchantOffer.cost);
            if (ench != null && cost > 0) {
                offers[i] = new EnchantmentOffer(ench, list.get(JAVA_INT, at + SsEvents.EnchantOffer.level), cost);
            }
        }
        if (!(view(p, "minecraft:enchantment") instanceof VMenuViews.Enchanting view)) {
            return null;
        }
        // The view keeps them: the enchanting event's hint and button.
        view.shown = offers;
        Block table = WorldEvents.block(w, WorldEvents.pos(e, SsEvents.EnchantPrepareEvent.pos));
        PrepareItemEnchantEvent event = new PrepareItemEnchantEvent(p, view, table, WorldEvents.stack(e, SsEvents.EnchantPrepareEvent.item),
                offers, e.get(JAVA_INT, SsEvents.EnchantPrepareEvent.bonus));
        return EventStates.Fire.of(e, event, () -> {
            for (int i = 0; i < n; i++) {
                long at = i * SsEvents.EnchantOffer.SIZE;
                EnchantmentOffer o = offers[i];
                list.set(JAVA_INT, at + SsEvents.EnchantOffer.enchantment, o == null ? SsCore.key.NONE : Api.key(o.getEnchantment().getKey().toString()));
                list.set(JAVA_INT, at + SsEvents.EnchantOffer.level, o == null ? 0 : o.getEnchantmentLevel());
                list.set(JAVA_INT, at + SsEvents.EnchantOffer.cost, o == null ? 0 : o.getCost());
            }
        }).then(() -> {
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
        VPlayer p = Layer.server.players.get(uuid(e, SsEvents.EnchantEvent.player));
        if (p == null || !(p.getWorld() instanceof VWorld w) || !Events.listens(EnchantItemEvent.class)) {
            return null;
        }
        int cost = e.get(JAVA_INT, SsEvents.EnchantEvent.cost);
        Map<Enchantment, Integer> enchants = enchantments(str(e, SsEvents.EnchantEvent.enchantments));
        VInventoryView view = view(p, "minecraft:enchantment");
        EnchantmentOffer[] shown = view instanceof VMenuViews.Enchanting en ? en.shown : new EnchantmentOffer[3];
        int button = 0;
        Enchantment hint = enchants.isEmpty() ? null : enchants.keySet().iterator().next();
        int hintLevel = hint == null ? 0 : enchants.get(hint);
        for (int i = 0; i < shown.length; i++) {
            if (shown[i] != null && shown[i].getCost() == cost) {
                button = i;
                hint = shown[i].getEnchantment();
                hintLevel = shown[i].getEnchantmentLevel();
                break;
            }
        }
        Block table = WorldEvents.block(w, WorldEvents.pos(e, SsEvents.EnchantEvent.pos));
        ItemStack item = WorldEvents.stack(e, SsEvents.EnchantEvent.item);
        EnchantItemEvent event = new EnchantItemEvent(p, view, table, item, cost, enchants, hint, hintLevel,
                button);
        Runnable back = ContainerEvents.stackBack(e, SsEvents.EnchantEvent.item, event::getItem, item);
        return EventStates.Fire.of(e, event, () -> {
            back.run();
            e.set(JAVA_INT, SsEvents.EnchantEvent.cost, event.getExpLevelCost());
        });
    }

    // ----- Creative slots and anvils

    /** A creative player's slot of its inventory menu: the stack (the event's cursor) can be changed. */
    private static Events.State creative(MemorySegment e) {
        VPlayer p = Layer.server.players.get(uuid(e, SsEvents.CreativeSlotEvent.player));
        if (p == null || !Events.listens(InventoryCreativeEvent.class)) {
            return null;
        }
        int slot = e.get(JAVA_INT, SsEvents.CreativeSlotEvent.slot);
        boolean drop = slot < 0;
        InventoryType.SlotType type = drop ? InventoryType.SlotType.OUTSIDE
                : slot >= 36 ? InventoryType.SlotType.QUICKBAR
                : slot >= 5 && slot < 9 ? InventoryType.SlotType.ARMOR : InventoryType.SlotType.CONTAINER;
        ItemStack item = WorldEvents.stack(e, SsEvents.CreativeSlotEvent.item);
        InventoryCreativeEvent event = new InventoryCreativeEvent(p.ownView(), type, drop ? -999 : slot, item.clone());
        return EventStates.Fire.of(e, event, ContainerEvents.stackBack(e, SsEvents.CreativeSlotEvent.item, event::getCursor, item));
    }

    /** The damage is the anvil's next state: 1 chipped, 2 damaged, 3 broken (0 keeps it). */
    private static Events.State anvilDamage(MemorySegment e) {
        VPlayer p = Layer.server.players.get(uuid(e, SsEvents.AnvilDamageEvent.player));
        if (p == null || !(p.getWorld() instanceof VWorld w) || !Events.listens(AnvilDamagedEvent.class)) {
            return null;
        }
        int[] pos = WorldEvents.pos(e, SsEvents.AnvilDamageEvent.pos);
        int state = Math.max(0, e.get(JAVA_INT, SsEvents.AnvilDamageEvent.state));
        AnvilDamagedEvent event = new AnvilDamagedEvent(VMenuViews.anvilView(p), VBlock.withState(w, pos[0], pos[1], pos[2], state).getBlockData());
        AnvilDamagedEvent.DamageState[] states = AnvilDamagedEvent.DamageState.values();
        event.setDamageState(states[Math.clamp(e.get(JAVA_INT, SsEvents.AnvilDamageEvent.damage), 0, states.length - 1)]);
        return EventStates.Fire.of(e, event, () -> e.set(JAVA_INT, SsEvents.AnvilDamageEvent.damage, event.getDamageState().ordinal()));
    }
}

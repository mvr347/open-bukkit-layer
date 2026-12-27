// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;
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
        m.put(PrepareInventoryResultEvent.class, SoulEvents.EVENT_PREPARE_RESULT);
        m.put(PrepareResultEvent.class, SoulEvents.EVENT_PREPARE_RESULT);
        m.put(PrepareSmithingEvent.class, SoulEvents.EVENT_PREPARE_RESULT);
        m.put(PrepareGrindstoneEvent.class, SoulEvents.EVENT_PREPARE_RESULT);
        m.put(com.destroystokyo.paper.event.inventory.PrepareGrindstoneEvent.class, SoulEvents.EVENT_PREPARE_RESULT);
        m.put(PrepareItemCraftEvent.class, SoulEvents.EVENT_CRAFT_PREPARE);
        m.put(EnchantItemEvent.class, SoulEvents.EVENT_ENCHANT_ITEM);
        m.put(PrepareItemEnchantEvent.class, SoulEvents.EVENT_ENCHANT_PREPARE);
        m.put(InventoryCreativeEvent.class, SoulEvents.EVENT_INVENTORY_CREATIVE);
        m.put(SmithItemEvent.class, SoulEvents.EVENT_INVENTORY_CLICK);
        m.put(CartographyItemEvent.class, SoulEvents.EVENT_INVENTORY_CLICK);
        m.put(AnvilDamagedEvent.class, SoulEvents.EVENT_ANVIL_DAMAGE);
        m.put(io.papermc.paper.event.inventory.TradeResultUpdateEvent.class, SoulEvents.EVENT_TRADE_RESULT_UPDATE);
    }

    static Events.State create(int kind, MemorySegment h) {
        return switch (kind) {
            case SoulEvents.EVENT_PREPARE_RESULT -> prepare(h.reinterpret(SoulEvents.ResultPrepareEvent.SIZE));
            case SoulEvents.EVENT_TRADE_RESULT_UPDATE -> tradeResult(h.reinterpret(SoulEvents.ResultPrepareEvent.SIZE));
            case SoulEvents.EVENT_CRAFT_PREPARE ->
                craft(h.reinterpret(
                        NativeProps.hasEvents43()
                                ? SoulEvents.CraftPrepareEvent.SIZE
                                : SoulEvents.CraftPrepareEvent.flags));
            case SoulEvents.EVENT_ENCHANT_PREPARE -> offers(h.reinterpret(SoulEvents.EnchantPrepareEvent.SIZE));
            case SoulEvents.EVENT_ENCHANT_ITEM -> enchant(h.reinterpret(SoulEvents.EnchantEvent.SIZE));
            case SoulEvents.EVENT_INVENTORY_CREATIVE -> creative(h.reinterpret(SoulEvents.CreativeSlotEvent.SIZE));
            case SoulEvents.EVENT_ANVIL_DAMAGE -> anvilDamage(h.reinterpret(SoulEvents.AnvilDamageEvent.SIZE));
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
        VInventoryView opening = MenuStates.opening(p);
        VInventoryView open = opening != null ? opening : p.openView;
        if (open != null && open.top instanceof VCustomInventory custom && custom.placeless()) {
            // The results are those of the menu's own slots, not of the plugin's inventory.
            return unseen(p, top);
        }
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
     * {@code CartographyItemEvent} on a cartography table's, else (also on an empty one) a plain one; null on a crafting
     * result the click takes while craft events are delivered ({@code CraftItemEvent} comes in its
     * place, as on Paper, which fires it for the clicks that take nothing too).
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
        boolean filled = current != null && !current.isEmpty();
        if (server && slot == 0 && filled && (t == InventoryType.CRAFTING || t == InventoryType.WORKBENCH)) {
            if (takes(type)) {
                if (Events.subscribed.contains(SoulEvents.EVENT_CRAFT_ITEM)) return null;
            } else if (view.top instanceof org.bukkit.inventory.CraftingInventory grid && grid.getRecipe() != null) {
                return new org.bukkit.event.inventory.CraftItemEvent(
                        grid.getRecipe(), view, slotType, slot, type, action);
            }
        }
        if (server && filled && t == InventoryType.SMITHING && slot == VMenuViews.resultSlot(t)) {
            return key
                    ? new SmithItemEvent(view, slotType, slot, type, action, button)
                    : new SmithItemEvent(view, slotType, slot, type, action);
        }
        if (server && filled && t == InventoryType.CARTOGRAPHY && slot == VMenuViews.resultSlot(t)) {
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
        if (p == null || p.closesQuietly || !Events.listens(PrepareInventoryResultEvent.class)) {
            return null;
        }
        String type = str(e, SoulEvents.ResultPrepareEvent.menu_type);
        VInventoryView view = view(p, type);
        ItemStack result = ContainerEvents.result(WorldEvents.stack(e, SoulEvents.ResultPrepareEvent.result));
        PrepareResultEvent event = switch (type) {
            case "minecraft:smithing" -> new PrepareSmithingEvent(view, result);
            case "minecraft:grindstone" -> new PrepareGrindstoneEvent(view, result);
            default -> new PrepareResultEvent(view, result);
        };
        return EventStates.Fire.of(e, event)
                .shares(Shared.stack(
                        e,
                        SoulEvents.ResultPrepareEvent.result,
                        event::getResult,
                        s -> event.setResult(ContainerEvents.result(s)),
                        result));
    }

    /**
     * Paper's {@code TradeResultUpdateEvent} (events 1.39): the merchant menu computed its
     * result, which the listeners only read; the recipe is the menu's selected one.
     */
    private static Events.State tradeResult(MemorySegment e) {
        VPlayer p = Layer.server.players.get(uuid(e, SoulEvents.ResultPrepareEvent.player));
        if (p == null
                || p.closesQuietly
                || !Events.listens(io.papermc.paper.event.inventory.TradeResultUpdateEvent.class)
                || !(view(p, "minecraft:merchant") instanceof org.bukkit.inventory.view.MerchantView view)) {
            return null;
        }
        ItemStack result = ContainerEvents.result(WorldEvents.stack(e, SoulEvents.ResultPrepareEvent.result));
        return EventStates.Fire.of(
                e,
                new io.papermc.paper.event.inventory.TradeResultUpdateEvent(
                        view, view.getTopInventory().getSelectedRecipe(), result));
    }

    /**
     * Paper's prepare event of a plugin's workstation or merchant menu that a listener writes
     * into in its own {@code InventoryOpenEvent} ({@code Container.setItem}, {@code
     * slotsChanged}), which the layer fires before the server has the menu: fired here, while
     * every input is empty (the result is then empty, as Paper computes it). The server fires
     * the events of later writes itself.
     */
    static void stagedWrite(VInventoryView view, VMenuInventory top, int index) {
        if (!top.stagedEmpty()) {
            return;
        }
        Event[] events = switch (top.menuType) {
            case "minecraft:anvil" ->
                index < 2 && view instanceof VMenuViews.Anvil anvil
                        ? new Event[] {new org.bukkit.event.inventory.PrepareAnvilEvent(anvil, null)}
                        : null;
            case "minecraft:smithing" ->
                index < 3
                        // ItemCombinerMenu's and SmithingMenu's slotsChanged: two
                        ? new Event[] {new PrepareSmithingEvent(view, null), new PrepareSmithingEvent(view, null)}
                        : null;
            case "minecraft:grindstone" -> index < 2 ? new Event[] {new PrepareGrindstoneEvent(view, null)} : null;
            case "minecraft:cartography_table" -> index < 2 ? new Event[] {new PrepareResultEvent(view, null)} : null;
            case "minecraft:stonecutter" -> index < 1 ? new Event[] {new PrepareResultEvent(view, null)} : null;
            case "minecraft:merchant" ->
                index < 2 && view instanceof org.bukkit.inventory.view.MerchantView merchant
                        ? new Event[] {new io.papermc.paper.event.inventory.TradeResultUpdateEvent(merchant, null, null)
                        }
                        : null;
            default -> null;
        };
        if (events == null) {
            return;
        }
        for (Event event : events) {
            if (Events.listens(event.getClass())) {
                Layer.server.pluginManager.fire(event);
            }
        }
    }

    /** The constructor of the generated crafting grid, made on first use. */
    private static final class Prepared {
        static final MethodHandle NEW =
                Impl.constructor(VMenuViews.PreparedCrafting.class, VPlayer.class, String.class);
    }

    /** The player's crafter menu; while it is built, one without a title or viewers, as on Paper. */
    private static VInventoryView crafterView(VPlayer p, boolean building) {
        if (!building) return view(p, "minecraft:crafter_3x3");
        return unseen(p, VMenuInventory.create(p, "minecraft:crafter_3x3"));
    }

    /** A view without a title of a menu nobody views, as Paper names one the player does not have open itself. */
    private static VInventoryView unseen(VPlayer p, VMenuInventory top) {
        top.building = true;
        return VInventoryView.create(p, top, Component.empty());
    }

    /** The crafting inventory of a prepare event with its menu's grid. */
    private static VMenuViews.PreparedCrafting prepared(
            VPlayer p, String menu, NamespacedKey recipe, ItemStack result) {
        VMenuViews.PreparedCrafting grid;
        try {
            grid = (VMenuViews.PreparedCrafting) Prepared.NEW.invokeExact(p, menu);
        } catch (Throwable t) {
            throw Native.rethrow(t);
        }
        grid.recipe = recipe == null ? null : Layer.server.getRecipe(recipe);
        grid.result = result.clone();
        return grid;
    }

    private static final String REPAIR = "minecraft:repair_item";

    /**
     * The prepare events of a plugin's crafter menu as Paper builds it, ahead of its open event: one for
     * the menu, then one for each filled slot. The server's own ones as it opens the menu are left out
     * ({@link #craft}).
     */
    static void buildCrafter(VInventoryView view) {
        if (!(view.top instanceof VCustomInventory || view.top instanceof VBlockInventory b && b.backing() != null)
                || view.top.getType() != InventoryType.CRAFTER) {
            return;
        }
        if (!Events.listens(PrepareItemCraftEvent.class)) return;
        VPlayer p = view.player;
        CrafterResult menu = view.top.crafterResult();
        if (menu == null) {
            // Paper's menu of an inventory with a holder has an empty grid of its own: it asks once and never again.
            askBuilding(
                    p,
                    VCustomInventory.create(InventoryType.CRAFTER, VInventoryView.CRAFTER_GRID, null, null)
                            .shownTo(p));
            return;
        }
        if (menu.built) return;
        menu.built = true;
        askBuilding(p, view.top);
        for (int slot = 0; slot <= VInventoryView.CRAFTER_RESULT; slot++) {
            ItemStack item = view.getItem(slot);
            if (item != null && !item.isEmpty()) askBuilding(p, view.top);
        }
    }

    /** One prepare event of the crafter menu being built with the inventory {@code top}, whose result it sets. */
    private static void askBuilding(VPlayer p, VInventory top) {
        CrafterResult menu = top.crafterResult();
        ItemStack[] matrix = top.getContents();
        NamespacedKey recipe = null;
        ItemStack result = VItemStack.empty();
        if (!top.isEmpty() && Layer.server.getCraftingRecipe(matrix, p.getWorld()) instanceof org.bukkit.Keyed keyed) {
            recipe = keyed.getKey();
            result = Layer.server.craftItemResult(matrix, p.getWorld()).getResult();
        }
        VMenuViews.PreparedCrafting grid = prepared(p, "minecraft:crafter_3x3", recipe, result);
        grid.built = top;
        menu.stage(top, result);
        Layer.server.pluginManager.fire(new PrepareItemCraftEvent(
                grid,
                VInventoryView.create(p, top, Component.empty()),
                recipe != null && recipe.toString().equals(REPAIR)));
        menu.stage(top, grid.result);
    }

    /** The grid's result through the event's crafting inventory ({@code getInventory().setResult}). */
    private static Events.State craft(MemorySegment e) {
        VPlayer p = Layer.server.players.get(uuid(e, SoulEvents.CraftPrepareEvent.player));
        if (p == null || !Events.listens(PrepareItemCraftEvent.class)) {
            return null;
        }
        int flags = NativeProps.hasEvents43() ? e.get(JAVA_INT, SoulEvents.CraftPrepareEvent.flags) : 0;
        boolean crafter = (flags & SoulEvents.CRAFT_PREPARE_CRAFTER) != 0;
        ItemStack result = WorldEvents.stack(e, SoulEvents.CraftPrepareEvent.result);
        VInventoryView open = p.openingMenu ? p.pendingView : p.openView;
        if (crafter && open != null && open.backing != null) {
            CrafterResult shown = open.top.crafterResult();
            if (p.openingMenu && shown != null) {
                // Asked as the menu was built.
                Shared.stack(
                                e,
                                SoulEvents.CraftPrepareEvent.result,
                                () -> shown.opening(open.top, result),
                                s -> {},
                                result)
                        .write();
            }
            if (p.openingMenu || shown == null) return null;
        }
        boolean table = !crafter
                && open != null
                && open.top.getType() == InventoryType.WORKBENCH
                && !(open.top instanceof VCustomInventory);
        String menu = crafter ? "minecraft:crafter_3x3" : table ? "minecraft:crafting" : "minecraft:inventory";
        String id = str(e, SoulEvents.CraftPrepareEvent.recipe);
        VMenuViews.PreparedCrafting grid =
                prepared(p, menu, id.isEmpty() ? null : NamespacedKey.fromString(id), result);
        VInventoryView view = crafter
                ? crafterView(p, (flags & SoulEvents.CRAFT_PREPARE_OPENING) != 0)
                : VInventoryView.create(p, grid, table ? open.title : Component.translatable("container.crafting"));
        PrepareItemCraftEvent event = new PrepareItemCraftEvent(grid, view, id.equals(REPAIR));
        return EventStates.Fire.of(e, event)
                .shares(Shared.stack(
                        e, SoulEvents.CraftPrepareEvent.result, () -> grid.result, s -> grid.result = s, result));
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
                                        ? SoulCore.KEY_NONE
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
     * The item, the level cost and the enchantments can be changed. The hint is that of the shown
     * offer of the button (hosts before events 1.53 name no button: the offer of this cost).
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
        boolean changeable = NativeProps.hasEvents53();
        int button = changeable ? e.get(JAVA_INT, SoulEvents.EnchantEvent.button) : 0;
        Enchantment hint =
                enchants.isEmpty() ? null : enchants.keySet().iterator().next();
        int hintLevel = hint == null ? 0 : enchants.get(hint);
        for (int i = 0; i < shown.length; i++) {
            if (shown[i] != null && (changeable ? i == button : shown[i].getCost() == cost)) {
                button = i;
                hint = shown[i].getEnchantment();
                hintLevel = shown[i].getEnchantmentLevel();
                break;
            }
        }
        Block table = WorldEvents.block(w, WorldEvents.pos(e, SoulEvents.EnchantEvent.pos));
        ItemStack item = WorldEvents.stack(e, SoulEvents.EnchantEvent.item);
        EnchantItemEvent event = new EnchantItemEvent(p, view, table, item, cost, enchants, hint, hintLevel, button);
        // As on Paper: changes to the item in the table stay in any case, another item replaces it
        // only when the enchantment goes through.
        ItemStack[] own = {item};
        Shared<ItemStack> back = Shared.stack(
                e,
                SoulEvents.EnchantEvent.item,
                () -> !changeable || goesThrough(p, event) ? event.getItem() : own[0],
                s -> {
                    own[0] = s;
                    event.setItem(s);
                },
                item);
        Map<Enchantment, Integer> written = new LinkedHashMap<>(enchants);
        return EventStates.Fire.of(e, event, () -> {
                    e.set(JAVA_INT, SoulEvents.EnchantEvent.cost, event.getExpLevelCost());
                    Map<Enchantment, Integer> now = event.getEnchantsToAdd();
                    if (changeable && !now.equals(written)) {
                        written.clear();
                        written.putAll(now);
                        Map<String, Object> levels = new LinkedHashMap<>();
                        now.forEach((k, v) -> levels.put(k.getKey().toString(), v));
                        Events.setText(
                                e.get(ADDRESS, SoulEvents.EnchantEvent.enchantments_out),
                                Snbt.write(levels),
                                SoulCore.TEXT_FORMAT_PLAIN);
                    }
                })
                .follows(JAVA_INT, SoulEvents.EnchantEvent.cost, v -> event.setExpLevelCost((int) v))
                .follows(JAVA_LONG, SoulEvents.EnchantEvent.enchantments, start -> {
                    // Another plugin of the server set the enchantments.
                    Map<Enchantment, Integer> now = enchantments(str(e, SoulEvents.EnchantEvent.enchantments));
                    if (!now.equals(written)) {
                        written.clear();
                        written.putAll(now);
                        event.getEnchantsToAdd().clear();
                        event.getEnchantsToAdd().putAll(now);
                    }
                })
                .shares(back);
    }

    private static boolean goesThrough(VPlayer p, EnchantItemEvent event) {
        return !event.isCancelled()
                && !event.getEnchantsToAdd().isEmpty()
                && (event.getExpLevelCost() <= p.getLevel() || p.getGameMode() == org.bukkit.GameMode.CREATIVE);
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
        return EventStates.Fire.of(e, event)
                .shares(Shared.stack(e, SoulEvents.CreativeSlotEvent.item, event::getCursor, event::setCursor, item));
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

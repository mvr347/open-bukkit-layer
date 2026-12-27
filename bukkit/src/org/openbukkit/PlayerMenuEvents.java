// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.JAVA_INT;
import static org.openbukkit.Events.str;
import static org.openbukkit.Events.uuid;

import com.destroystokyo.paper.event.player.PlayerArmorChangeEvent;
import io.papermc.paper.event.inventory.PlayerBundleItemSelectEvent;
import io.papermc.paper.event.player.PlayerChangeBeaconEffectEvent;
import io.papermc.paper.event.player.PlayerInsertLecternBookEvent;
import io.papermc.paper.event.player.PlayerInventorySlotChangeEvent;
import io.papermc.paper.event.player.PlayerLecternPageChangeEvent;
import io.papermc.paper.event.player.PlayerLoomPatternSelectEvent;
import io.papermc.paper.event.player.PlayerStonecutterRecipeSelectEvent;
import java.lang.foreign.MemorySegment;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.bukkit.NamespacedKey;
import org.bukkit.Registry;
import org.bukkit.block.Block;
import org.bukkit.block.Lectern;
import org.bukkit.block.banner.PatternType;
import org.bukkit.event.Event;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.event.player.PlayerRecipeBookClickEvent;
import org.bukkit.event.player.PlayerRecipeDiscoverEvent;
import org.bukkit.event.player.PlayerTakeLecternBookEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.LecternInventory;
import org.bukkit.inventory.LoomInventory;
import org.bukkit.inventory.Recipe;
import org.bukkit.inventory.StonecutterInventory;
import org.bukkit.inventory.StonecuttingRecipe;
import org.bukkit.inventory.meta.BundleMeta;
import org.bukkit.potion.PotionEffectType;
import org.openbukkit.abi.SoulCore;
import org.openbukkit.abi.SoulEvents;

/**
 * Native player menu events → Bukkit events: the recipe book (clicks, settings, recipes
 * unlocked), inventory and armour slots changing, stonecutter recipes and loom patterns
 * selected, beacon effects, bundle selections and lecterns.
 */
final class PlayerMenuEvents {
    private PlayerMenuEvents() {}

    static void kinds(Map<Class<? extends Event>, Integer> m) {
        m.put(PlayerRecipeBookClickEvent.class, SoulEvents.EVENT_PLAYER_RECIPE_BOOK_CLICK);
        m.put(
                com.destroystokyo.paper.event.player.PlayerRecipeBookClickEvent.class,
                SoulEvents.EVENT_PLAYER_RECIPE_BOOK_CLICK);
        m.put(PlayerRecipeDiscoverEvent.class, SoulEvents.EVENT_RECIPE_DISCOVER);
        m.put(PlayerInventorySlotChangeEvent.class, SoulEvents.EVENT_INVENTORY_SLOT_CHANGE);
        m.put(PlayerArmorChangeEvent.class, SoulEvents.EVENT_ARMOR_CHANGE);
        m.put(PlayerStonecutterRecipeSelectEvent.class, SoulEvents.EVENT_MENU_SELECT);
        m.put(PlayerLoomPatternSelectEvent.class, SoulEvents.EVENT_MENU_SELECT);
        m.put(PlayerChangeBeaconEffectEvent.class, SoulEvents.EVENT_BEACON_EFFECT);
        m.put(PlayerBundleItemSelectEvent.class, SoulEvents.EVENT_BUNDLE_SELECT);
        m.put(PlayerTakeLecternBookEvent.class, SoulEvents.EVENT_LECTERN_TAKE);
        m.put(PlayerInsertLecternBookEvent.class, SoulEvents.EVENT_LECTERN_INSERT);
        m.put(PlayerLecternPageChangeEvent.class, SoulEvents.EVENT_LECTERN_PAGE);
    }

    static Events.State create(int kind, MemorySegment h) {
        return switch (kind) {
            case SoulEvents.EVENT_PLAYER_RECIPE_BOOK_CLICK ->
                bookClick(h.reinterpret(SoulEvents.RecipeBookClickEvent.SIZE));
            case SoulEvents.EVENT_RECIPE_DISCOVER -> discover(h.reinterpret(SoulEvents.RecipeDiscoverEvent.SIZE));
            case SoulEvents.EVENT_INVENTORY_SLOT_CHANGE, SoulEvents.EVENT_ARMOR_CHANGE ->
                slot(kind, h.reinterpret(SoulEvents.SlotChangeEvent.SIZE));
            case SoulEvents.EVENT_MENU_SELECT -> select(h.reinterpret(SoulEvents.MenuSelectEvent.SIZE));
            case SoulEvents.EVENT_BEACON_EFFECT -> beacon(h.reinterpret(SoulEvents.BeaconEffectEvent.SIZE));
            case SoulEvents.EVENT_BUNDLE_SELECT -> bundle(h.reinterpret(SoulEvents.BundleSelectEvent.SIZE));
            case SoulEvents.EVENT_LECTERN_TAKE, SoulEvents.EVENT_LECTERN_INSERT, SoulEvents.EVENT_LECTERN_PAGE ->
                lectern(kind, h.reinterpret(SoulEvents.LecternEvent.SIZE));
            default -> null;
        };
    }

    private static VPlayer player(MemorySegment e, long offset) {
        return Layer.server.players.get(uuid(e, offset));
    }

    private static Recipe recipe(String id) {
        NamespacedKey key = id.isEmpty() ? null : NamespacedKey.fromString(id);
        return key == null ? null : Layer.server.getRecipe(key);
    }

    /** A {@code Bool} field. */
    private static boolean on(MemorySegment e, long offset) {
        return e.get(JAVA_INT, offset) != 0;
    }

    // ----- Recipe book

    /**
     * Paper's event (cancellable) then Bukkit's, at each priority; either may change whether as
     * many as possible are placed. Another recipe cannot be placed instead.
     */
    private static Events.State bookClick(MemorySegment e) {
        VPlayer p = player(e, SoulEvents.RecipeBookClickEvent.player);
        boolean paper = Events.listens(com.destroystokyo.paper.event.player.PlayerRecipeBookClickEvent.class);
        boolean bukkit = Events.listens(PlayerRecipeBookClickEvent.class);
        String id = str(e, SoulEvents.RecipeBookClickEvent.recipe);
        NamespacedKey key = NamespacedKey.fromString(id);
        if (p == null || key == null || !paper && !bukkit) {
            return null;
        }
        boolean makeAll = on(e, SoulEvents.RecipeBookClickEvent.make_all);
        List<Event> events = new ArrayList<>();
        var first = paper ? new com.destroystokyo.paper.event.player.PlayerRecipeBookClickEvent(p, key, makeAll) : null;
        Recipe recipe = bukkit ? recipe(id) : null;
        var second = recipe != null ? new PlayerRecipeBookClickEvent(p, recipe, makeAll) : null;
        if (first != null) {
            events.add(first);
        }
        if (second != null) {
            events.add(second);
        }
        if (events.isEmpty()) {
            return null;
        }
        boolean[] now = {makeAll};
        return new EventStates.Fire(e, events, () -> {
                    if (second != null && second.isShiftClick() != now[0]) {
                        now[0] = second.isShiftClick();
                    } else if (first != null && first.isMakeAll() != now[0]) {
                        now[0] = first.isMakeAll();
                    }
                    if (first != null) {
                        first.setMakeAll(now[0]);
                    }
                    if (second != null) {
                        second.setShiftClick(now[0]);
                    }
                    e.set(JAVA_INT, SoulEvents.RecipeBookClickEvent.make_all, now[0] ? 1 : 0);
                })
                .followsFlag(SoulEvents.RecipeBookClickEvent.make_all, v -> {
                    now[0] = v;
                    if (first != null) {
                        first.setMakeAll(v);
                    }
                    if (second != null) {
                        second.setShiftClick(v);
                    }
                });
    }

    private static Events.State discover(MemorySegment e) {
        VPlayer p = player(e, SoulEvents.RecipeDiscoverEvent.player);
        NamespacedKey key = NamespacedKey.fromString(str(e, SoulEvents.RecipeDiscoverEvent.recipe));
        if (p == null || key == null || !Events.listens(PlayerRecipeDiscoverEvent.class)) {
            return null;
        }
        PlayerRecipeDiscoverEvent event =
                new PlayerRecipeDiscoverEvent(p, key, on(e, SoulEvents.RecipeDiscoverEvent.notify));
        return EventStates.Fire.of(
                e,
                event,
                () -> e.set(JAVA_INT, SoulEvents.RecipeDiscoverEvent.notify, event.shouldShowNotification() ? 1 : 0));
    }

    // ----- Slots

    /**
     * A slot change as the menu {@code view} numbers it. Its {@code getSlot} is that view's index of the raw
     * slot, as on Paper also for armour and the off hand, which keep the inventory menu's raw number.
     */
    private static final class SlotChange extends PlayerInventorySlotChangeEvent {
        private final int index;

        SlotChange(VPlayer player, VInventoryView view, int rawSlot, ItemStack before, ItemStack now) {
            super(player, rawSlot, before, now);
            index = view.convertSlot(rawSlot);
        }

        @Override
        public int getSlot() {
            return index;
        }
    }

    /** The main slots of a player's inventory, the ones a menu shows below its own. */
    private static final int MAIN_SLOTS = 36;

    /**
     * The slot events of a menu a listener opened inside a world step, which shows right after the step: as on
     * Paper they come with its open event. What the server reports of them later is left out ({@link
     * VPlayerMenus#toldSlots}).
     */
    static void tellSlots(VPlayer player, VInventoryView view) {
        if (!Events.listens(PlayerInventorySlotChangeEvent.class) || view.top.getType() == InventoryType.LECTERN) {
            return;
        }
        ItemStack[] told = new ItemStack[MAIN_SLOTS];
        for (int i = 0; i < told.length; i++) {
            ItemStack stack = player.getInventory().getItem(i);
            told[i] = stack == null ? VItemStack.empty() : stack.clone();
        }
        player.toldSlots = told;
        if (broadcastsWhenBuilt(view.top)) {
            return;
        }
        for (int n = 0; n < told.length; n++) {
            int raw = view.topSlots() + n;
            ItemStack stack = told[(n + 9) % MAIN_SLOTS];
            if (!stack.isEmpty()) {
                Layer.server.pluginManager.fire(new SlotChange(player, view, raw, VItemStack.empty(), stack.clone()));
            }
        }
    }

    /** The menus whose slots the server never reports as they open (they broadcast before anyone listens). */
    private static boolean broadcastsWhenBuilt(VInventory top) {
        return (!(top instanceof VCustomInventory) || top.crafterResult() != null)
                && switch (top.getType()) {
                    case ANVIL, STONECUTTER, SMITHING, GRINDSTONE, CARTOGRAPHY, CRAFTER -> true;
                    default -> false;
                };
    }

    private static Events.State slot(int kind, MemorySegment e) {
        VPlayer p = player(e, SoulEvents.SlotChangeEvent.player);
        boolean armor = kind == SoulEvents.EVENT_ARMOR_CHANGE;
        if (p == null || !Events.listens(armor ? PlayerArmorChangeEvent.class : PlayerInventorySlotChangeEvent.class)) {
            return null;
        }
        int slot = e.get(JAVA_INT, SoulEvents.SlotChangeEvent.slot);
        ItemStack before = WorldEvents.stack(e, SoulEvents.SlotChangeEvent.old_item);
        ItemStack now = WorldEvents.stack(e, SoulEvents.SlotChangeEvent.new_item);
        if (armor) {
            PlayerArmorChangeEvent.SlotType type = switch (slot) {
                case 5 -> PlayerArmorChangeEvent.SlotType.HEAD;
                case 6 -> PlayerArmorChangeEvent.SlotType.CHEST;
                case 7 -> PlayerArmorChangeEvent.SlotType.LEGS;
                case 8 -> PlayerArmorChangeEvent.SlotType.FEET;
                default -> null;
            };
            return type == null ? null : EventStates.Fire.of(e, new PlayerArmorChangeEvent(p, type, before, now));
        }
        VInventoryView view = p.shownView();
        boolean main = slot >= 9 && slot < 9 + MAIN_SLOTS;
        if (main && p.toldSlots != null) {
            int index = slot % MAIN_SLOTS;
            before = p.toldSlots[index];
            if (VItemStack.unchanged(now, before)) {
                return null;
            }
            p.toldSlots[index] = now.clone();
        }
        // The inventory menu's slot as the open menu numbers it: its own, 27 of storage, the hotbar.
        int raw = main && !view.own() ? view.topSlots() + slot - 9 : slot;
        SlotChange event = new SlotChange(p, view, raw, before, now);
        event.setShouldTriggerAdvancements(on(e, SoulEvents.SlotChangeEvent.advancements));
        return EventStates.Fire.of(
                e,
                event,
                () -> e.set(
                        JAVA_INT, SoulEvents.SlotChangeEvent.advancements, event.shouldTriggerAdvancements() ? 1 : 0));
    }

    // ----- Stonecutters, looms, beacons and bundles

    /** A changed recipe or pattern goes back by its id (the menu's list must hold it). */
    private static Events.State select(MemorySegment e) {
        VPlayer p = player(e, SoulEvents.MenuSelectEvent.player);
        if (p == null) {
            return null;
        }
        String type = str(e, SoulEvents.MenuSelectEvent.menu_type);
        String id = str(e, SoulEvents.MenuSelectEvent.key);
        if (type.equals("minecraft:stonecutter")) {
            if (!Events.listens(PlayerStonecutterRecipeSelectEvent.class)
                    || !(recipe(id) instanceof StonecuttingRecipe recipe)
                    || !(MenuEvents.view(p, type).getTopInventory() instanceof StonecutterInventory inv)) {
                return null;
            }
            var event = new PlayerStonecutterRecipeSelectEvent(p, inv, recipe);
            return EventStates.Fire.of(e, event)
                    .shares(selected(
                            e,
                            () -> event.getStonecuttingRecipe().getKey().toString(),
                            now -> {
                                if (recipe(now) instanceof StonecuttingRecipe r) event.setStonecuttingRecipe(r);
                            },
                            id));
        }
        NamespacedKey key = NamespacedKey.fromString(id);
        PatternType pattern = key == null ? null : Registry.BANNER_PATTERN.get(key);
        if (!type.equals("minecraft:loom")
                || pattern == null
                || !Events.listens(PlayerLoomPatternSelectEvent.class)
                || !(MenuEvents.view(p, type).getTopInventory() instanceof LoomInventory inv)) {
            return null;
        }
        var event = new PlayerLoomPatternSelectEvent(p, inv, pattern);
        return EventStates.Fire.of(e, event)
                .shares(selected(
                        e,
                        () -> event.getPatternType().getKey().toString(),
                        now -> {
                            NamespacedKey k = NamespacedKey.fromString(now);
                            PatternType other = k == null ? null : Registry.BANNER_PATTERN.get(k);
                            if (other != null) event.setPatternType(other);
                        },
                        id));
    }

    /** The id of the selected recipe or pattern. */
    private static Shared<String> selected(
            MemorySegment e,
            java.util.function.Supplier<String> ours,
            java.util.function.Consumer<String> set,
            String first) {
        return Shared.text(e, SoulEvents.MenuSelectEvent.key, SoulEvents.MenuSelectEvent.key_out, ours, set, first);
    }

    private static PotionEffectType effect(int key) {
        String name = Api.keyName(key);
        NamespacedKey k = name == null || name.isEmpty() ? null : NamespacedKey.fromString(name);
        return k == null ? null : Registry.EFFECT.get(k);
    }

    private static int effectKey(PotionEffectType type) {
        return type == null ? SoulCore.KEY_NONE : Api.key(type.getKey().toString());
    }

    private static Events.State beacon(MemorySegment e) {
        VPlayer p = player(e, SoulEvents.BeaconEffectEvent.player);
        if (p == null || !(p.getWorld() instanceof VWorld w) || !Events.listens(PlayerChangeBeaconEffectEvent.class)) {
            return null;
        }
        PotionEffectType primary = effect(e.get(JAVA_INT, SoulEvents.BeaconEffectEvent.primary));
        PotionEffectType secondary = effect(e.get(JAVA_INT, SoulEvents.BeaconEffectEvent.secondary));
        Block beacon = WorldEvents.block(w, WorldEvents.pos(e, SoulEvents.BeaconEffectEvent.pos));
        var event = new PlayerChangeBeaconEffectEvent(p, primary, secondary, beacon);
        event.setConsumeItem(on(e, SoulEvents.BeaconEffectEvent.consume));
        return EventStates.Fire.of(e, event, () -> {
                    if (!Objects.equals(event.getPrimary(), primary)
                            || !Objects.equals(event.getSecondary(), secondary)) {
                        e.set(JAVA_INT, SoulEvents.BeaconEffectEvent.primary, effectKey(event.getPrimary()));
                        e.set(JAVA_INT, SoulEvents.BeaconEffectEvent.secondary, effectKey(event.getSecondary()));
                    }
                    e.set(JAVA_INT, SoulEvents.BeaconEffectEvent.consume, event.willConsumeItem() ? 1 : 0);
                })
                .followsFlag(SoulEvents.BeaconEffectEvent.consume, event::setConsumeItem);
    }

    /** Not changeable (Paper's event has no setter). */
    private static Events.State bundle(MemorySegment e) {
        VPlayer p = player(e, SoulEvents.BundleSelectEvent.player);
        if (p == null || !Events.listens(PlayerBundleItemSelectEvent.class)) {
            return null;
        }
        ItemStack bundle = WorldEvents.stack(e, SoulEvents.BundleSelectEvent.bundle);
        List<ItemStack> items = bundle.getItemMeta() instanceof BundleMeta meta ? meta.getItems() : List.of();
        int previous = e.get(JAVA_INT, SoulEvents.BundleSelectEvent.previous);
        int selected = e.get(JAVA_INT, SoulEvents.BundleSelectEvent.selected);
        var direction = selected < 0 || previous < 0
                ? PlayerBundleItemSelectEvent.Direction.UNKNOWN
                : selected == (previous + 1) % Math.max(1, items.size())
                        ? PlayerBundleItemSelectEvent.Direction.FORWARD
                        : previous == (selected + 1) % Math.max(1, items.size())
                                ? PlayerBundleItemSelectEvent.Direction.BACKWARD
                                : PlayerBundleItemSelectEvent.Direction.UNKNOWN;
        return EventStates.Fire.of(
                e,
                new PlayerBundleItemSelectEvent(
                        p.getOpenInventory(),
                        bundle,
                        e.get(JAVA_INT, SoulEvents.BundleSelectEvent.slot),
                        item(items, previous),
                        item(items, selected),
                        previous,
                        selected,
                        direction));
    }

    private static ItemStack item(List<ItemStack> items, int index) {
        return index >= 0 && index < items.size() ? items.get(index) : ItemStack.empty();
    }

    // ----- Lecterns

    private static Events.State lectern(int kind, MemorySegment e) {
        VPlayer p = player(e, SoulEvents.LecternEvent.player);
        if (p == null || !(p.getWorld() instanceof VWorld w)) {
            return null;
        }
        Block block = WorldEvents.block(w, WorldEvents.pos(e, SoulEvents.LecternEvent.pos));
        ItemStack book = WorldEvents.stack(e, SoulEvents.LecternEvent.book);
        if (kind == SoulEvents.EVENT_LECTERN_INSERT) {
            if (!Events.listens(PlayerInsertLecternBookEvent.class)) {
                return null;
            }
            var event = new PlayerInsertLecternBookEvent(p, block, book);
            return EventStates.Fire.of(e, event)
                    .shares(Shared.stack(e, SoulEvents.LecternEvent.book, event::getBook, event::setBook, book));
        }
        boolean take = kind == SoulEvents.EVENT_LECTERN_TAKE;
        VInventoryView view = p.openView;
        if (view != null && view.top instanceof VCustomInventory) {
            // The buttons of a created inventory's menu do nothing on Paper.
            e.set(JAVA_INT, SoulCore.EventHeader.cancelled, 1);
            return null;
        }
        if (!Events.listens(take ? PlayerTakeLecternBookEvent.class : PlayerLecternPageChangeEvent.class)) {
            return null;
        }
        Lectern lectern;
        LecternInventory inv;
        if (view != null && view.backing != null && view.top instanceof LecternInventory own) {
            inv = own;
            // As Paper: none for a menu without a block.
            lectern = own instanceof VBlockInventory its && its.world == null ? null : own.getHolder();
        } else if (block.getState() instanceof Lectern at && at.getInventory() instanceof LecternInventory its) {
            inv = its;
            lectern = at;
        } else {
            return null;
        }
        if (take) {
            return EventStates.Fire.of(e, new PlayerTakeLecternBookEvent(p, inv, lectern));
        }
        int page = e.get(JAVA_INT, SoulEvents.LecternEvent.page);
        int next = e.get(JAVA_INT, SoulEvents.LecternEvent.new_page);
        var event = new PlayerLecternPageChangeEvent(
                p,
                inv,
                lectern,
                book,
                next < page
                        ? PlayerLecternPageChangeEvent.PageChangeDirection.LEFT
                        : PlayerLecternPageChangeEvent.PageChangeDirection.RIGHT,
                page,
                next);
        return EventStates.Fire.of(
                        e, event, () -> e.set(JAVA_INT, SoulEvents.LecternEvent.new_page, event.getNewPage()))
                .follows(JAVA_INT, SoulEvents.LecternEvent.new_page, v -> event.setNewPage((int) v));
    }
}

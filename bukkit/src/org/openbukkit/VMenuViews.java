// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.JAVA_INT;

import java.lang.foreign.MemorySegment;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import net.kyori.adventure.text.Component;
import org.bukkit.NamespacedKey;
import org.bukkit.Registry;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.enchantments.EnchantmentOffer;
import org.bukkit.inventory.AnvilInventory;
import org.bukkit.inventory.BeaconInventory;
import org.bukkit.inventory.BrewerInventory;
import org.bukkit.inventory.CrafterInventory;
import org.bukkit.inventory.EnchantingInventory;
import org.bukkit.inventory.FurnaceInventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.LecternInventory;
import org.bukkit.inventory.LoomInventory;
import org.bukkit.inventory.Merchant;
import org.bukkit.inventory.MerchantInventory;
import org.bukkit.inventory.Recipe;
import org.bukkit.inventory.StonecutterInventory;
import org.bukkit.inventory.view.AnvilView;
import org.bukkit.inventory.view.BeaconView;
import org.bukkit.inventory.view.BrewingStandView;
import org.bukkit.inventory.view.CrafterView;
import org.bukkit.inventory.view.EnchantmentView;
import org.bukkit.inventory.view.FurnaceView;
import org.bukkit.inventory.view.LecternView;
import org.bukkit.inventory.view.LoomView;
import org.bukkit.inventory.view.MerchantView;
import org.bukkit.inventory.view.StonecutterView;
import org.bukkit.potion.PotionEffectType;
import org.openbukkit.abi.SoulCore;
import org.openbukkit.abi.SoulData;
import org.openbukkit.abi.SoulEvents;
import org.openbukkit.abi.SoulInventories;
import org.openbukkit.jvm.Native;

/**
 * The typed views of the server's menus ({@code AnvilView}, {@code FurnaceView}, ...): their
 * values are the menu's data slots ({@code ContainerData}) the server keeps for the open menu,
 * read and changed through {@code inventories.menu_data}; the anvil's own fields through
 * {@code inventories.anvil}. A merchant's view names the merchant its trade events tell.
 */
final class VMenuViews {
    private VMenuViews() {}

    /** The view class of a menu type; null for one without a typed view. */
    static Class<? extends VInventoryView> viewClass(String menuType) {
        return switch (menuType.substring(menuType.indexOf(':') + 1)) {
            case "anvil" -> Anvil.class;
            case "beacon" -> Beacon.class;
            case "brewing_stand" -> Brewing.class;
            case "crafter_3x3" -> Crafter.class;
            case "enchantment" -> Enchanting.class;
            case "furnace", "blast_furnace", "smoker" -> Furnace.class;
            case "lectern" -> Lectern.class;
            case "loom" -> Loom.class;
            case "merchant" -> Merchants.class;
            case "stonecutter" -> Stonecutter.class;
            default -> null;
        };
    }

    /** The menus whose slots Bukkit types {@code SlotType.CRAFTING}, but for the result and the fuel. */
    static boolean craftingSlots(org.bukkit.event.inventory.InventoryType type) {
        return switch (type) {
            case CRAFTING,
                    WORKBENCH,
                    FURNACE,
                    SMOKER,
                    BLAST_FURNACE,
                    BREWING,
                    ENCHANTING,
                    BEACON,
                    ANVIL,
                    CARTOGRAPHY,
                    GRINDSTONE,
                    MERCHANT,
                    STONECUTTER,
                    LOOM,
                    SMITHING -> true;
            default -> false;
        };
    }

    /** The raw slot Bukkit types {@code SlotType.FUEL}; -1 for none. */
    static int fuelSlot(org.bukkit.event.inventory.InventoryType type) {
        return switch (type) {
            case FURNACE, SMOKER, BLAST_FURNACE -> 1;
            case BREWING -> 3;
            default -> -1;
        };
    }

    /** The raw slot of a menu's result (Bukkit's {@code SlotType.RESULT}); -1 for none. */
    static int resultSlot(org.bukkit.event.inventory.InventoryType type) {
        return switch (type) {
            case CRAFTING, WORKBENCH -> 0;
            case STONECUTTER -> 1;
            case FURNACE, SMOKER, BLAST_FURNACE, ANVIL, GRINDSTONE, CARTOGRAPHY, MERCHANT -> 2;
            case SMITHING, LOOM -> 3;
            default -> -1;
        };
    }

    // ----- Data slots of the open menu

    /** A data slot of the player's open menu. */
    static int data(VPlayer p, int index) {
        var s = Native.scratch();
        MemorySegment out = s.alloc(4);
        Ctx.check(SoulInventories.menu_data(Ctx.current(), s.uuid(p.getUniqueId()), index, out), "InventoryView data");
        return out.get(JAVA_INT, 0);
    }

    /** Changes a data slot of the player's open menu (inside a menu event: right after it). */
    static void setData(VPlayer p, int index, int value) {
        Runnable send = () -> {
            var s = Native.scratch();
            Ctx.check(
                    SoulInventories.set_menu_data(Ctx.current(), s.uuid(p.getUniqueId()), index, value),
                    "InventoryView data");
        };
        if (Events.inMenuEvent) {
            VInventoryView view = p.openView;
            long session = view == null ? 0 : view.session;
            Layer.server.scheduler.onWorld(p.worldId(), () -> {
                if (p.openView == view && (view == null || view.session == session)) send.run();
            });
        } else {
            send.run();
        }
    }

    static final Map<String, List<String>> REGISTRY_IDS = new ConcurrentHashMap<>();

    /** The entries of a registry in id order (the numeric ids menus show). */
    static List<String> registryIds(String registry) {
        return REGISTRY_IDS.computeIfAbsent(registry, r -> {
            var s = Native.scratch();
            List<String> l = Native.strings(sink -> SoulData.registry_entries(Native.plugin, s.str(r), sink));
            return l == null ? List.of() : List.copyOf(l);
        });
    }

    /** The registry id of an entry, -1 for none. */
    static int registryId(String registry, NamespacedKey key) {
        return key == null ? -1 : registryIds(registry).indexOf(key.toString());
    }

    /** The entry key of a registry id, null for none. */
    static NamespacedKey registryKey(String registry, int id) {
        List<String> ids = registryIds(registry);
        return id < 0 || id >= ids.size() ? null : NamespacedKey.fromString(ids.get(id));
    }

    /** {@code BeaconMenu.encodeEffect}: registry id + 1, 0 for none. */
    static int encodeEffect(PotionEffectType type) {
        return type == null ? 0 : registryId("minecraft:mob_effect", type.getKey()) + 1;
    }

    /** {@code BeaconMenu.decodeEffect}. */
    static PotionEffectType decodeEffect(int value) {
        NamespacedKey key = registryKey("minecraft:mob_effect", value - 1);
        return key == null ? null : Registry.EFFECT.get(key);
    }

    // ----- Views

    /** A view whose top inventory is a server menu's. */
    abstract static class Typed extends VInventoryView {
        private final int[] machine;

        protected Typed(VPlayer player, VInventory top, Component title) {
            super(player, top, title);
            machine = top instanceof VBlockInventory b
                    ? b.machineData()
                    : top.getType() == org.bukkit.event.inventory.InventoryType.BEACON && top instanceof VMenuInventory
                            ? new int[3]
                            : null;
        }

        void syncMachine(boolean opening) {
            if (machine == null || top instanceof VMenuInventory m && m.bound != null) return;
            for (int i = 0; i < machine.length; i++) {
                if (opening) VMenuViews.setData(player, i, machine[i]);
                else {
                    var s = Native.scratch();
                    var out = s.alloc(4);
                    if (SoulInventories.menu_data(Ctx.current(), s.uuid(player.getUniqueId()), i, out)
                            == SoulCore.STATUS_OK) machine[i] = out.get(JAVA_INT, 0);
                }
            }
        }

        int data(int index) {
            if (machine != null && player.openView != this) return machine[index];
            return VMenuViews.data(player, index);
        }

        void setData(int index, int value) {
            if (machine != null) {
                machine[index] = value;
                if (player.openView != this) return;
            }
            VMenuViews.setData(player, index, value);
        }
    }

    /**
     * The anvil: its level cost is data slot 0; the typed name and its other fields are the
     * menu's. While {@code PrepareAnvilEvent} runs, the cost and name are the event's.
     */
    public abstract static class Anvil extends Typed implements AnvilView {
        /** The running {@code AnvilPrepareEvent} record, null outside it. */
        MemorySegment event;
        /** The fields as last read or set (the menu cannot be read inside the event). */
        private int itemCountCost;

        private int maximumCost = 40;
        private boolean bypass;

        protected Anvil(VPlayer player, VInventory top, Component title) {
            super(player, top, title);
        }

        @Override
        public AnvilInventory getTopInventory() {
            return (AnvilInventory) top;
        }

        @Override
        public String getRenameText() {
            if (event != null) {
                String name = Events.str(event, SoulEvents.AnvilPrepareEvent.name);
                return name.isEmpty() ? null : name;
            }
            var s = Native.scratch();
            int[] status = new int[1];
            String text = Native.readString(
                    buf -> status[0] = SoulInventories.anvil_text(Ctx.current(), s.uuid(player.getUniqueId()), buf));
            Ctx.check(status[0], "AnvilView.getRenameText");
            return text == null || text.isEmpty() ? null : text;
        }

        @Override
        public int getRepairCost() {
            return event != null ? event.get(JAVA_INT, SoulEvents.AnvilPrepareEvent.cost) : data(0);
        }

        @Override
        public void setRepairCost(int cost) {
            if (event != null) {
                event.set(JAVA_INT, SoulEvents.AnvilPrepareEvent.cost, cost);
            } else {
                setData(0, cost);
            }
        }

        /** Reads the anvil fields (unless inside the event, where the last known stay). */
        private void read() {
            if (event != null || Events.inMenuEvent) {
                return;
            }
            var s = Native.scratch();
            MemorySegment out = s.alloc(SoulInventories.AnvilState.SIZE);
            Ctx.check(SoulInventories.anvil(Ctx.current(), s.uuid(player.getUniqueId()), out), "AnvilView");
            itemCountCost = out.get(JAVA_INT, SoulInventories.AnvilState.repair_item_count_cost);
            maximumCost = out.get(JAVA_INT, SoulInventories.AnvilState.maximum_repair_cost);
            bypass = out.get(JAVA_INT, SoulInventories.AnvilState.bypass_enchantment_level_restriction) != 0;
        }

        private void write() {
            int count = itemCountCost;
            int max = maximumCost;
            boolean b = bypass;
            Runnable send = () -> {
                var s = Native.scratch();
                MemorySegment rec = s.alloc(SoulInventories.AnvilState.SIZE);
                rec.set(JAVA_INT, SoulInventories.AnvilState.size, (int) SoulInventories.AnvilState.SIZE);
                rec.set(JAVA_INT, SoulInventories.AnvilState.repair_item_count_cost, count);
                rec.set(JAVA_INT, SoulInventories.AnvilState.maximum_repair_cost, max);
                rec.set(JAVA_INT, SoulInventories.AnvilState.bypass_enchantment_level_restriction, b ? 1 : 0);
                Ctx.check(SoulInventories.set_anvil(Ctx.current(), s.uuid(player.getUniqueId()), rec), "AnvilView");
            };
            if (event != null || Events.inMenuEvent) {
                Layer.server.scheduler.onWorld(player.worldId(), send);
            } else {
                send.run();
            }
        }

        @Override
        public int getRepairItemCountCost() {
            read();
            return itemCountCost;
        }

        @Override
        public void setRepairItemCountCost(int amount) {
            read();
            itemCountCost = amount;
            write();
        }

        @Override
        public int getMaximumRepairCost() {
            read();
            return maximumCost;
        }

        @Override
        public void setMaximumRepairCost(int cost) {
            if (cost < 0) {
                throw new IllegalArgumentException("Maximum repair cost must be positive (or 0)");
            }
            read();
            maximumCost = cost;
            write();
        }

        @Override
        public boolean bypassesEnchantmentLevelRestriction() {
            read();
            return bypass;
        }

        @Override
        public void bypassEnchantmentLevelRestriction(boolean bypass) {
            read();
            this.bypass = bypass;
            write();
        }
    }

    /** The beacon: levels, primary and secondary power (data slots 0–2). */
    public abstract static class Beacon extends Typed implements BeaconView {
        protected Beacon(VPlayer player, VInventory top, Component title) {
            super(player, top, title);
        }

        @Override
        public BeaconInventory getTopInventory() {
            return (BeaconInventory) top;
        }

        @Override
        public int getTier() {
            return data(0);
        }

        @Override
        public PotionEffectType getPrimaryEffect() {
            return decodeEffect(data(1));
        }

        @Override
        public PotionEffectType getSecondaryEffect() {
            return decodeEffect(data(2));
        }

        @Override
        public void setPrimaryEffect(PotionEffectType effect) {
            setData(1, encodeEffect(effect));
        }

        @Override
        public void setSecondaryEffect(PotionEffectType effect) {
            setData(2, encodeEffect(effect));
        }
    }

    /** The brewing stand: brew time, fuel and the recipe's brew time (data slots 0–2). */
    public abstract static class Brewing extends Typed implements BrewingStandView {
        protected Brewing(VPlayer player, VInventory top, Component title) {
            super(player, top, title);
        }

        @Override
        public BrewerInventory getTopInventory() {
            return (BrewerInventory) top;
        }

        @Override
        public int getFuelLevel() {
            return data(1);
        }

        @Override
        public int getBrewingTicks() {
            return data(0);
        }

        @Override
        public void setFuelLevel(int level) {
            if (level < 0) {
                throw new IllegalArgumentException("The given fuel level must be greater than or equal to 0");
            }
            setData(1, level);
        }

        @Override
        public void setBrewingTicks(int ticks) {
            if (ticks < 0) {
                throw new IllegalArgumentException("The given brewing ticks must be greater than or equal to 0");
            }
            setData(0, ticks);
        }

        @Override
        public int getRecipeBrewTime() {
            return data(2);
        }

        @Override
        public void setRecipeBrewTime(int time) {
            if (time <= 0) {
                throw new IllegalArgumentException("The given recipe brew time must be greater than 0");
            }
            setData(2, time);
        }
    }

    /** The crafter: disabled slots (data slots 0–8) and whether it is powered (9). */
    public abstract static class Crafter extends Typed implements CrafterView {
        protected Crafter(VPlayer player, VInventory top, Component title) {
            super(player, top, title);
        }

        @Override
        public CrafterInventory getTopInventory() {
            return (CrafterInventory) top;
        }

        private static void slot(int slot) {
            if (slot < 0 || slot > 8) {
                throw new IllegalArgumentException("Invalid crafter slot " + slot);
            }
        }

        @Override
        public boolean isSlotDisabled(int slot) {
            slot(slot);
            return data(slot) == 1;
        }

        @Override
        public boolean isPowered() {
            return data(9) == 1;
        }

        @Override
        public void setSlotDisabled(int slot, boolean disabled) {
            slot(slot);
            setData(slot, disabled ? 1 : 0);
        }
    }

    /**
     * The enchanting table: costs (data slots 0–2), the seed (3), the enchantment ids shown
     * (4–6, -1 for none) and their levels (7–9).
     */
    public abstract static class Enchanting extends Typed implements EnchantmentView {
        private static final String ENCHANTMENTS = "minecraft:enchantment";
        /** The offers of the last {@code PrepareItemEnchantEvent} (the enchanting event's hint and button). */
        EnchantmentOffer[] shown = new EnchantmentOffer[3];

        protected Enchanting(VPlayer player, VInventory top, Component title) {
            super(player, top, title);
        }

        @Override
        public EnchantingInventory getTopInventory() {
            return (EnchantingInventory) top;
        }

        @Override
        public int getEnchantmentSeed() {
            return data(3);
        }

        @Override
        public void setEnchantmentSeed(int seed) {
            setData(3, seed);
        }

        @Override
        public EnchantmentOffer[] getOffers() {
            EnchantmentOffer[] offers = new EnchantmentOffer[3];
            for (int i = 0; i < 3; i++) {
                NamespacedKey key = registryKey(ENCHANTMENTS, data(4 + i));
                Enchantment e = key == null ? null : Registry.ENCHANTMENT.get(key);
                offers[i] = e == null ? null : new EnchantmentOffer(e, data(7 + i), data(i));
            }
            return offers;
        }

        @Override
        public void setOffers(EnchantmentOffer[] offers) {
            if (offers == null || offers.length != 3) {
                throw new IllegalArgumentException("There must be 3 offers");
            }
            for (int i = 0; i < 3; i++) {
                EnchantmentOffer o = offers[i];
                if (o == null) {
                    setData(i, 0);
                    setData(4 + i, -1);
                    setData(7 + i, -1);
                } else {
                    setData(i, o.getCost());
                    setData(4 + i, registryId(ENCHANTMENTS, o.getEnchantment().getKey()));
                    setData(7 + i, o.getEnchantmentLevel());
                }
            }
        }
    }

    /**
     * The furnace: remaining and total burn time (data slots 0–1), cooking progress and total
     * cooking time (2–3).
     */
    public abstract static class Furnace extends Typed implements FurnaceView {
        protected Furnace(VPlayer player, VInventory top, Component title) {
            super(player, top, title);
        }

        @Override
        public FurnaceInventory getTopInventory() {
            return (FurnaceInventory) top;
        }

        /** {@code AbstractFurnaceMenu.getBurnProgress}. */
        @Override
        public float getCookTime() {
            int progress = data(2);
            int total = data(3);
            return total != 0 && progress != 0 ? Math.clamp((float) progress / total, 0.0F, 1.0F) : 0.0F;
        }

        /** {@code AbstractFurnaceMenu.getLitProgress}. */
        @Override
        public float getBurnTime() {
            int total = data(1);
            if (total == 0) {
                total = 200;
            }
            return Math.clamp((float) data(0) / total, 0.0F, 1.0F);
        }

        @Override
        public boolean isBurning() {
            return data(0) > 0;
        }

        @Override
        public void setCookTime(int cookProgress, int cookDuration) {
            setData(2, cookProgress);
            setData(3, cookDuration);
        }

        @Override
        public void setBurnTime(int burnProgress, int burnDuration) {
            setData(0, burnProgress);
            setData(1, burnDuration);
        }
    }

    /** The lectern: the page (data slot 0). */
    public abstract static class Lectern extends Typed implements LecternView {
        protected Lectern(VPlayer player, VInventory top, Component title) {
            super(player, top, title);
        }

        @Override
        public LecternInventory getTopInventory() {
            return (LecternInventory) top;
        }

        @Override
        public int getPage() {
            return data(0);
        }

        @Override
        public void setPage(int page) {
            setData(0, page);
        }
    }

    /** The loom: the selected pattern (data slot 0). */
    public abstract static class Loom extends Typed implements LoomView {
        protected Loom(VPlayer player, VInventory top, Component title) {
            super(player, top, title);
        }

        @Override
        public LoomInventory getTopInventory() {
            return (LoomInventory) top;
        }

        @Override
        public int getSelectedPatternIndex() {
            return data(0);
        }

        /**
         * Vanilla's {@code LoomMenu.getSelectablePatterns}: with a banner and a dye in, the patterns of
         * {@code #no_item_required} without a pattern item, else of the tag the pattern item provides
         * ({@code provides_banner_patterns}); none while the banner or the dye is missing.
         */
        @Override
        public java.util.List<org.bukkit.block.banner.PatternType> getSelectablePatterns() {
            org.bukkit.inventory.Inventory inv = getTopInventory();
            ItemStack banner = inv.getItem(0);
            ItemStack dye = inv.getItem(1);
            ItemStack pattern = inv.getItem(2);
            if (banner == null || banner.isEmpty() || dye == null || dye.isEmpty()) {
                return java.util.List.of();
            }
            var registry = io.papermc.paper.registry.RegistryAccess.registryAccess()
                    .getRegistry(io.papermc.paper.registry.RegistryKey.BANNER_PATTERN);
            io.papermc.paper.registry.set.RegistryKeySet<org.bukkit.block.banner.PatternType> set;
            if (pattern == null || pattern.isEmpty()) {
                var tag = io.papermc.paper.registry.tag.TagKey.create(
                        io.papermc.paper.registry.RegistryKey.BANNER_PATTERN,
                        net.kyori.adventure.key.Key.key("minecraft", "no_item_required"));
                set = registry.hasTag(tag) ? registry.getTag(tag) : null;
            } else {
                var type = io.papermc.paper.datacomponent.DataComponentTypes.PROVIDES_BANNER_PATTERNS;
                set = pattern.getData(type);
                if (set == null && !pattern.isDataOverridden(type)) {
                    set = pattern.getType().asItemType().getDefaultData(type);
                }
            }
            if (set == null) {
                return java.util.List.of();
            }
            java.util.List<org.bukkit.block.banner.PatternType> out = new java.util.ArrayList<>();
            for (var key : set.values()) {
                org.bukkit.block.banner.PatternType t = registry.get(key);
                if (t != null) {
                    out.add(t);
                }
            }
            return java.util.Collections.unmodifiableList(out);
        }
    }

    /** The stonecutter: the selected recipe (data slot 0). */
    public abstract static class Stonecutter extends Typed implements StonecutterView {
        protected Stonecutter(VPlayer player, VInventory top, Component title) {
            super(player, top, title);
        }

        @Override
        public StonecutterInventory getTopInventory() {
            return (StonecutterInventory) top;
        }

        @Override
        public int getSelectedRecipeIndex() {
            return data(0);
        }

        /** The stonecutting recipes for the input item in the menu's order: by id, path before namespace ({@code Identifier.compareTo}). */
        @Override
        public java.util.List<org.bukkit.inventory.StonecuttingRecipe> getRecipes() {
            ItemStack input = getTopInventory().getInputItem();
            if (input == null || input.isEmpty()) {
                return java.util.List.of();
            }
            java.util.List<org.bukkit.inventory.StonecuttingRecipe> out = new java.util.ArrayList<>();
            for (java.util.Iterator<org.bukkit.inventory.Recipe> it = org.bukkit.Bukkit.recipeIterator();
                    it.hasNext(); ) {
                if (it.next() instanceof org.bukkit.inventory.StonecuttingRecipe r
                        && r.getInputChoice().test(input)) {
                    out.add(r);
                }
            }
            out.sort(java.util.Comparator.comparing((org.bukkit.inventory.StonecuttingRecipe r) ->
                            r.getKey().getKey())
                    .thenComparing(r -> r.getKey().getNamespace()));
            return java.util.Collections.unmodifiableList(out);
        }

        @Override
        public int getRecipeAmount() {
            return getRecipes().size();
        }
    }

    /** A merchant: the villager (or the plugin's merchant) its trade events name. */
    public abstract static class Merchants extends Typed implements MerchantView {
        Merchant merchant;

        protected Merchants(VPlayer player, VInventory top, Component title) {
            super(player, top, title);
        }

        @Override
        public MerchantInventory getTopInventory() {
            return (MerchantInventory) top;
        }

        @Override
        public Merchant getMerchant() {
            return merchant;
        }

        /** Sends the merchant's recipes as they are now to the open menu; nothing once it is closed. */
        @Override
        public void updateRecipes() {
            if (player.openView != this || merchant == null) {
                return;
            }
            List<org.bukkit.inventory.MerchantRecipe> recipes =
                    merchant instanceof VMerchant m ? m.current() : merchant.getRecipes();
            Ctx.check(
                    NativeBatch.setOffers(NativeBatch.Holder.menu(player.getUniqueId()), recipes),
                    "MerchantView.updateRecipes");
        }
    }

    /**
     * The crafting grid of a {@code PrepareItemCraftEvent}: the result is the event's (the menu's
     * result slot is about to be computed), the recipe the one the grid makes; the grid reads the
     * menu.
     */
    public abstract static class PreparedCrafting extends VMenuInventory implements InventorySlots.Crafting {
        Recipe recipe;
        ItemStack result;
        /** The top of the menu while it is built, which has the grid until the server has the menu; else null. */
        VInventory built;

        protected PreparedCrafting(VPlayer player, String menuType) {
            super(player, menuType);
        }

        @Override
        VItemStack slot(int index) {
            if (index == 0) {
                return result == null || result.isEmpty() ? null : VItemStack.of(result);
            }
            return built != null ? built.slot(gridSlot(index)) : super.slot(gridSlot(index));
        }

        @Override
        void put(int index, VItemStack stack) {
            if (index == 0) {
                result = stack;
            } else if (built != null) {
                built.put(gridSlot(index), stack);
            } else {
                super.put(gridSlot(index), stack);
            }
        }

        /** A crafter's menu starts with its grid. */
        private int gridSlot(int index) {
            return getType() == org.bukkit.event.inventory.InventoryType.CRAFTER ? index - 1 : index;
        }

        @Override
        int contentsSize() {
            return getSize();
        }

        @Override
        public Recipe getRecipe() {
            return recipe;
        }
    }

    // ----- The anvil's inventory

    /** The anvil view of a player's open anvil: its open view, else a new one. */
    static Anvil anvilView(VPlayer p) {
        if (MenuStates.opening(p) instanceof Anvil a) {
            return a;
        }
        if (p.openView instanceof Anvil a) {
            return a;
        }
        return (Anvil) VInventoryView.create(
                p, VMenuInventory.create(p, "minecraft:anvil"), Component.translatable("container.repair"));
    }

    /** Ties an anvil's slots to its view (which holds the running event). */
    static void bind(VInventoryView view) {
        if (view instanceof Anvil a && view.top instanceof AnvilSlots slots) {
            slots.view = a;
        }
    }

    /** An anvil's slots: the deprecated cost accessors are its view's. */
    public abstract static class AnvilSlots extends VMenuInventory implements AnvilInventory {
        Anvil view;

        protected AnvilSlots(VPlayer player, String menuType) {
            super(player, menuType);
        }

        private Anvil view() {
            return view != null ? view : anvilView(player);
        }

        @Override
        public String getRenameText() {
            return view().getRenameText();
        }

        @Override
        public int getRepairCostAmount() {
            return view().getRepairItemCountCost();
        }

        @Override
        public void setRepairCostAmount(int amount) {
            view().setRepairItemCountCost(amount);
        }

        @Override
        public int getRepairCost() {
            return view().getRepairCost();
        }

        @Override
        public void setRepairCost(int cost) {
            view().setRepairCost(cost);
        }

        @Override
        public int getMaximumRepairCost() {
            return view().getMaximumRepairCost();
        }

        @Override
        public void setMaximumRepairCost(int cost) {
            view().setMaximumRepairCost(cost);
        }
    }
}

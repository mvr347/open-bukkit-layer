// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.function.UnaryOperator;
import net.kyori.adventure.text.Component;
import org.bukkit.entity.HumanEntity;
import org.bukkit.inventory.InventoryView;
import org.bukkit.inventory.Merchant;
import org.bukkit.inventory.MerchantRecipe;
import org.openbukkit.abi.SoulInventories;
import org.openbukkit.jvm.Native;

/**
 * A plugin's merchant ({@code Server.createMerchant}): its offers live here; while a player
 * trades with it, the server's merchant menu runs the trades over a copy and counts their uses,
 * which flow back into these offers when they are read. Any thread may use it: no lock is held
 * while the server is asked ({@link ServerState}).
 */
final class VMerchant implements Merchant {
    final Component title;
    /** The player trading now, null for none. */
    volatile VPlayer trader;

    /** The offers; {@code unavailable} when the uses of a trade that ended were never read. */
    private record Offers(List<MerchantRecipe> recipes, boolean unavailable) {
        Offers used(int[] counted) {
            if (counted.length != recipes.size()) throw new IllegalStateException("Merchant offers changed");
            for (int i = 0; i < counted.length; i++) recipes.get(i).setUses(counted[i]);
            return new Offers(recipes, false);
        }
    }

    private final ServerState<Offers> offers =
            new ServerState<>(new Offers(List.of(), false), new ServerState.Server<>() {
                @Override
                public UnaryOperator<Offers> read(Offers known) {
                    int[] counted = whileTrading(VMerchant::counted);
                    if (counted != null) return o -> o.used(counted);
                    if (known.unavailable) throw new IllegalStateException("Final merchant uses unavailable");
                    return null;
                }

                @Override
                public void write(Offers o) {
                    whileTrading(p -> {
                        Ctx.check(
                                NativeBatch.setOffers(NativeBatch.Holder.menu(p.getUniqueId()), o.recipes),
                                "Merchant.setRecipes");
                        return null;
                    });
                }
            });

    VMerchant(Component title) {
        this.title = title;
    }

    /** Build the view without taking the merchant's current trading session. */
    static InventoryView view(VPlayer player, Merchant merchant, Component title) {
        if (merchant instanceof org.bukkit.entity.AbstractVillager villager) {
            VMenuInventory inventory = VMenuInventory.create(player, "minecraft:merchant");
            inventory.trader = villager;
            VInventoryView view = VInventoryView.create(player, inventory, title == null ? villager.name() : title);
            if (view instanceof VMenuViews.Merchants m) m.merchant = villager;
            return view;
        }
        if (merchant != null && !(merchant instanceof VMerchant)) {
            throw new UnsupportedOperationException(
                    "Open Bukkit Layer: opening the trades of a villager or wandering trader for a player");
        }
        VMerchant m = merchant != null ? (VMerchant) merchant : new VMerchant(title);
        VMenuInventory inv = VMenuInventory.create(player, "minecraft:merchant");
        inv.merchant = m;
        // Without a title, a plugin's merchant is named as a villager (as on Paper).
        Component t =
                title != null ? title : m.title != null ? m.title : Component.translatable("entity.minecraft.villager");
        InventoryView view = VInventoryView.create(player, inv, t);
        if (view instanceof VMenuViews.Merchants v) {
            v.merchant = m;
        }
        return view;
    }

    /** The offers as the server's merchant menu takes them. */
    String offersSnbt() {
        StringBuilder b = new StringBuilder("[");
        for (MerchantRecipe r : offers.read().recipes) {
            String one = TradeEvents.snbt(r);
            if (one.isEmpty()) throw new IllegalArgumentException("Invalid merchant recipe");
            if (b.length() > 1) b.append(',');
            b.append(one);
        }
        return b.append(']').toString();
    }

    private VPlayer activeTrader() {
        VPlayer p = trader;
        if (p != null
                && (!p.isOnline()
                        || p.openView == null
                        || !(p.openView.top instanceof VMenuInventory m)
                        || m.merchant != this)) throw new IllegalStateException("Merchant session unavailable");
        return p;
    }

    /** Asks the menu of the player trading now, null without one: also when the trade ended before the server answered. */
    private <T> T whileTrading(Function<VPlayer, T> call) {
        while (true) {
            VPlayer before = trader;
            try {
                VPlayer p = activeTrader();
                return p == null ? null : call.apply(p);
            } catch (IllegalStateException | UnsupportedOperationException e) {
                if (trader == before) throw e;
            }
        }
    }

    /** The uses the server's menu counted. */
    private static int[] counted(VPlayer p) {
        int[] counted = NativeBatch.offerUses(NativeBatch.Holder.menu(p.getUniqueId()));
        if (counted != null) return counted;
        var s = Native.scratch();
        int[] status = new int[1];
        String text = Native.readString(
                buf -> status[0] = SoulInventories.menu_offers(Ctx.current(), s.uuid(p.getUniqueId()), buf));
        Ctx.check(status[0], "Merchant.getRecipes");
        if (!(Snbt.parse(text) instanceof List<?> offers)) throw new IllegalStateException("Missing merchant offers");
        counted = new int[offers.size()];
        for (int i = 0; i < offers.size(); i++) {
            if (!(offers.get(i) instanceof Map<?, ?> o) || !(o.get("uses") instanceof Number uses)) {
                throw new IllegalStateException("Missing merchant uses");
            }
            counted[i] = uses.intValue();
        }
        return counted;
    }

    void refresh() {
        offers.read();
    }

    /** The trade ended; {@code refreshed}: its uses were read already. */
    void closed(boolean refreshed) {
        boolean read = refreshed;
        try {
            if (!refreshed) refresh();
            read = true;
        } catch (IllegalStateException | UnsupportedOperationException e) {
            // the final uses are lost
        }
        trader = null;
        boolean lost = !read;
        // Also turns away a read that asked before the end.
        offers.changeHere(o -> true, o -> new Offers(o.recipes, o.unavailable || lost));
    }

    /** The recipes as the plugin last set or changed them, without reading the menu's uses back. */
    List<MerchantRecipe> current() {
        return offers.known().recipes;
    }

    @Override
    public List<MerchantRecipe> getRecipes() {
        return offers.read().recipes;
    }

    @Override
    public void setRecipes(List<MerchantRecipe> recipes) {
        var copy = List.copyOf(recipes);
        offers.change(o -> new Offers(copy, false), false);
    }

    @Override
    public MerchantRecipe getRecipe(int i) {
        List<MerchantRecipe> recipes = getRecipes();
        return recipes.get(Objects.checkIndex(i, recipes.size()));
    }

    @Override
    public void setRecipe(int i, MerchantRecipe recipe) {
        offers.change(
                o -> {
                    List<MerchantRecipe> copy = new ArrayList<>(o.recipes);
                    copy.set(i, recipe);
                    return new Offers(List.copyOf(copy), false);
                },
                true);
    }

    @Override
    public int getRecipeCount() {
        return getRecipes().size();
    }

    @Override
    public boolean isTrading() {
        return getTrader() != null;
    }

    @Override
    public HumanEntity getTrader() {
        VPlayer p = trader;
        return p != null
                        && p.isOnline()
                        && p.openView != null
                        && p.openView.top instanceof VMenuInventory m
                        && m.merchant == this
                ? p
                : null;
    }
}

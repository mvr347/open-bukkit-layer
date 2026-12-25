// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit.compat.vault;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import net.milkbowl.vault.chat.Chat;
import net.milkbowl.vault.economy.Economy;
import net.milkbowl.vault.economy.EconomyResponse;
import net.milkbowl.vault.permission.Permission;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.server.ServiceRegisterEvent;
import org.bukkit.event.server.ServiceUnregisterEvent;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.bukkit.plugin.ServicePriority;
import org.openbukkit.NativeServices;
import org.openbukkit.abi.SoulServices;

/**
 * Connects Vault with the server's standard contracts in both directions, started by the layer
 * when Vault is enabled. The economy and groups native plugins provide become Vault's {@link
 * Economy}, {@link Permission} groups and {@link Chat} at the native provider's priority; the
 * Vault economy, permission groups and chat Paper plugins register become native providers. A
 * bridge never wraps the other direction's bridge, and nothing is registered without a provider
 * on the other side, so Paper plugins see exactly what they would without native plugins.
 */
public final class VaultBridge implements Listener {
    private VaultBridge() {}

    /** Vault is enabled: offers the native providers to Paper plugins and follows Vault's registrations. */
    public static void enable(Plugin vault) {
        var services = Bukkit.getServicesManager();
        int economy = NativeServices.foreignPriority(SoulServices.CONTRACT_ECONOMY, null);
        if (economy >= 0) {
            services.register(Economy.class, new NativeEconomy(), vault, ServicePriority.values()[economy]);
        }
        int groups = NativeServices.foreignPriority(SoulServices.CONTRACT_GROUPS, null);
        if (groups >= 0) {
            NativePermission permission = new NativePermission();
            services.register(Permission.class, permission, vault, ServicePriority.values()[groups]);
            services.register(Chat.class, new NativeChat(permission), vault, ServicePriority.values()[groups]);
        }
        Bukkit.getPluginManager().registerEvents(new VaultBridge(), vault);
        sync();
    }

    /** Vault is disabled: its providers no longer answer native plugins. */
    public static void disable(Plugin vault) {
        NativeServices.withdrawEconomy();
        NativeServices.withdrawGroups();
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void registered(ServiceRegisterEvent e) {
        if (relevant(e.getProvider().getService())) {
            sync();
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void unregistered(ServiceUnregisterEvent e) {
        if (relevant(e.getProvider().getService())) {
            sync();
        }
    }

    private static boolean relevant(Class<?> service) {
        return service == Economy.class || service == Permission.class || service == Chat.class;
    }

    /** The first registration of {@code service} that is not the bridge of native providers. */
    private static <T> RegisteredServiceProvider<T> paper(Class<T> service, Class<?> bridge) {
        for (RegisteredServiceProvider<T> r : Bukkit.getServicesManager().getRegistrations(service)) {
            if (!bridge.isInstance(r.getProvider())) {
                return r;
            }
        }
        return null;
    }

    /** Offers the first Vault economy and groups of Paper plugins to native plugins, or withdraws them. */
    private static void sync() {
        RegisteredServiceProvider<Economy> economy = paper(Economy.class, NativeEconomy.class);
        if (economy != null) {
            NativeServices.provideEconomy(
                    new VaultEconomy(economy.getProvider()),
                    NativeServices.priority(economy.getPriority().ordinal()));
        } else {
            NativeServices.withdrawEconomy();
        }
        RegisteredServiceProvider<Permission> permission = paper(Permission.class, NativePermission.class);
        if (permission != null && !permission.getProvider().hasGroupSupport()) {
            permission = null;
        }
        RegisteredServiceProvider<Chat> chat = paper(Chat.class, NativeChat.class);
        if (permission != null || chat != null) {
            int priority = Math.max(
                    permission == null ? 0 : permission.getPriority().ordinal(),
                    chat == null ? 0 : chat.getPriority().ordinal());
            NativeServices.provideGroups(
                    new VaultGroups(
                            permission == null ? null : permission.getProvider(),
                            chat == null ? null : chat.getProvider()),
                    NativeServices.priority(priority));
        } else {
            NativeServices.withdrawGroups();
        }
    }

    private static OfflinePlayer offline(UUID id) {
        return Bukkit.getOfflinePlayer(id);
    }

    private static String world(String world) {
        return world == null || world.isEmpty() ? null : world;
    }

    /** A Vault economy of a Paper plugin as a native provider (the default currency). */
    private record VaultEconomy(Economy vault) implements NativeServices.Economy {
        @Override
        public String name() {
            return vault.getName();
        }

        @Override
        public int fractionalDigits() {
            return vault.fractionalDigits();
        }

        @Override
        public String currencyName(boolean plural) {
            return plural ? vault.currencyNamePlural() : vault.currencyNameSingular();
        }

        @Override
        public String format(double amount) {
            return vault.format(amount);
        }

        @Override
        public boolean hasAccount(UUID account) {
            return vault.hasAccount(offline(account));
        }

        @Override
        public boolean createAccount(UUID account) {
            OfflinePlayer p = offline(account);
            return vault.hasAccount(p) || vault.createPlayerAccount(p);
        }

        @Override
        public double balance(UUID account) {
            OfflinePlayer p = offline(account);
            return vault.hasAccount(p) ? vault.getBalance(p) : Double.NaN;
        }

        @Override
        public NativeServices.Outcome deposit(UUID account, double amount) {
            return outcome(account, vault.depositPlayer(offline(account), amount), amount);
        }

        @Override
        public NativeServices.Outcome withdraw(UUID account, double amount) {
            return outcome(account, vault.withdrawPlayer(offline(account), amount), amount);
        }

        private NativeServices.Outcome outcome(UUID account, EconomyResponse r, double amount) {
            if (r != null && r.transactionSuccess()) {
                return new NativeServices.Outcome(SoulServices.ECONOMY_REASON_SUCCESS, r.balance);
            }
            OfflinePlayer p = offline(account);
            int reason;
            if (!vault.hasAccount(p)) {
                reason = SoulServices.ECONOMY_REASON_NO_ACCOUNT;
            } else if (r != null && r.type == EconomyResponse.ResponseType.FAILURE && !vault.has(p, amount)) {
                reason = SoulServices.ECONOMY_REASON_INSUFFICIENT_FUNDS;
            } else {
                reason = SoulServices.ECONOMY_REASON_FAILED;
            }
            return new NativeServices.Outcome(reason, r == null ? Double.NaN : r.balance);
        }
    }

    /** Vault groups (a permission plugin's) and chat values of Paper plugins as a native provider. */
    private record VaultGroups(Permission permission, Chat chat) implements NativeServices.Groups {
        @Override
        public List<String> groups(UUID player, String world) {
            if (permission == null) {
                return null;
            }
            if (player == null) {
                return List.of(permission.getGroups());
            }
            OfflinePlayer p = offline(player);
            List<String> out = new ArrayList<>();
            String primary = permission.getPrimaryGroup(world(world), p);
            if (primary != null) {
                out.add(primary);
            }
            for (String g : permission.getPlayerGroups(world(world), p)) {
                if (!g.equals(primary)) {
                    out.add(g);
                }
            }
            return out;
        }

        @Override
        public String value(UUID player, String group, String world, int kind, String key) {
            String w = world(world);
            OfflinePlayer p = player == null ? null : offline(player);
            String v;
            if (kind == SoulServices.GROUP_VALUE_PRIMARY_GROUP) {
                v = permission == null || p == null ? null : permission.getPrimaryGroup(w, p);
            } else if (chat == null) {
                v = null;
            } else if (kind == SoulServices.GROUP_VALUE_PREFIX) {
                v = p != null ? chat.getPlayerPrefix(w, p) : chat.getGroupPrefix(w, group);
            } else if (kind == SoulServices.GROUP_VALUE_SUFFIX) {
                v = p != null ? chat.getPlayerSuffix(w, p) : chat.getGroupSuffix(w, group);
            } else {
                v = p != null
                        ? chat.getPlayerInfoString(w, p, key, null)
                        : chat.getGroupInfoString(w, group, key, null);
            }
            return v == null || v.isEmpty() ? null : v;
        }
    }
}

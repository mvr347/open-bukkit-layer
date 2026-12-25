// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit.compat.vault;

import java.util.List;
import java.util.UUID;
import net.milkbowl.vault.economy.Economy;
import net.milkbowl.vault.economy.EconomyResponse;
import net.milkbowl.vault.economy.EconomyResponse.ResponseType;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.openbukkit.NativeServices;
import org.openbukkit.abi.SoulServices;

/**
 * The economy native plugins provide, as Vault's {@link Economy} for Paper plugins: accounts by
 * player UUID in the default currency, no banks. Worlds are ignored, as most economies do.
 */
final class NativeEconomy implements Economy {
    /** The player of a name: online, else known to the server; null when unknown. */
    static OfflinePlayer player(String name) {
        if (name == null) {
            return null;
        }
        OfflinePlayer online = Bukkit.getPlayerExact(name);
        return online != null ? online : Bukkit.getOfflinePlayerIfCached(name);
    }

    private static UUID id(OfflinePlayer p) {
        return p == null ? null : p.getUniqueId();
    }

    private static String reason(int reason) {
        return switch (reason) {
            case SoulServices.ECONOMY_REASON_INSUFFICIENT_FUNDS -> "Insufficient funds";
            case SoulServices.ECONOMY_REASON_NO_ACCOUNT -> "The account does not exist";
            case SoulServices.ECONOMY_REASON_INVALID_AMOUNT -> "Cannot use a negative amount";
            case SoulServices.ECONOMY_REASON_LIMIT -> "The balance would pass the limit";
            default -> "The economy refused the transaction";
        };
    }

    private EconomyResponse change(OfflinePlayer p, double amount, int kind) {
        UUID id = id(p);
        NativeServices.Outcome o = id == null ? null : NativeServices.change(kind, id, id, amount);
        if (o == null) {
            return new EconomyResponse(amount, 0, ResponseType.FAILURE, "No economy");
        }
        double balance = Double.isNaN(o.balance()) ? getBalance(p) : o.balance();
        return o.done()
                ? new EconomyResponse(amount, balance, ResponseType.SUCCESS, null)
                : new EconomyResponse(amount, balance, ResponseType.FAILURE, reason(o.reason()));
    }

    private static EconomyResponse noBanks() {
        return new EconomyResponse(0, 0, ResponseType.NOT_IMPLEMENTED, "The economy has no banks");
    }

    @Override
    public boolean isEnabled() {
        return NativeServices.foreignPriority(SoulServices.CONTRACT_ECONOMY, null) >= 0;
    }

    @Override
    public String getName() {
        String name = NativeServices.economyText(SoulServices.ECONOMY_TEXT_NAME, 0);
        return name == null ? "Soulshale" : name;
    }

    @Override
    public boolean hasBankSupport() {
        return false;
    }

    @Override
    public int fractionalDigits() {
        return NativeServices.economyDigits();
    }

    @Override
    public String format(double amount) {
        String text = NativeServices.economyText(SoulServices.ECONOMY_TEXT_FORMAT, amount);
        return text == null ? String.valueOf(amount) : text;
    }

    @Override
    public String currencyNamePlural() {
        String text = NativeServices.economyText(SoulServices.ECONOMY_TEXT_CURRENCY_PLURAL, 0);
        return text == null ? "" : text;
    }

    @Override
    public String currencyNameSingular() {
        String text = NativeServices.economyText(SoulServices.ECONOMY_TEXT_CURRENCY_SINGULAR, 0);
        return text == null ? "" : text;
    }

    @Override
    @SuppressWarnings("deprecation")
    public boolean hasAccount(String name) {
        return hasAccount(player(name));
    }

    @Override
    public boolean hasAccount(OfflinePlayer p) {
        UUID id = id(p);
        return id != null && NativeServices.hasAccount(id);
    }

    @Override
    @SuppressWarnings("deprecation")
    public boolean hasAccount(String name, String world) {
        return hasAccount(player(name));
    }

    @Override
    public boolean hasAccount(OfflinePlayer p, String world) {
        return hasAccount(p);
    }

    @Override
    @SuppressWarnings("deprecation")
    public double getBalance(String name) {
        return getBalance(player(name));
    }

    @Override
    public double getBalance(OfflinePlayer p) {
        UUID id = id(p);
        double b = id == null ? Double.NaN : NativeServices.balance(id);
        return Double.isNaN(b) ? 0 : b;
    }

    @Override
    @SuppressWarnings("deprecation")
    public double getBalance(String name, String world) {
        return getBalance(player(name));
    }

    @Override
    public double getBalance(OfflinePlayer p, String world) {
        return getBalance(p);
    }

    @Override
    @SuppressWarnings("deprecation")
    public boolean has(String name, double amount) {
        return has(player(name), amount);
    }

    @Override
    public boolean has(OfflinePlayer p, double amount) {
        return getBalance(p) >= amount;
    }

    @Override
    @SuppressWarnings("deprecation")
    public boolean has(String name, String world, double amount) {
        return has(player(name), amount);
    }

    @Override
    public boolean has(OfflinePlayer p, String world, double amount) {
        return has(p, amount);
    }

    @Override
    @SuppressWarnings("deprecation")
    public EconomyResponse withdrawPlayer(String name, double amount) {
        return withdrawPlayer(player(name), amount);
    }

    @Override
    public EconomyResponse withdrawPlayer(OfflinePlayer p, double amount) {
        return change(p, amount, SoulServices.ECONOMY_CHANGE_WITHDRAW);
    }

    @Override
    @SuppressWarnings("deprecation")
    public EconomyResponse withdrawPlayer(String name, String world, double amount) {
        return withdrawPlayer(player(name), amount);
    }

    @Override
    public EconomyResponse withdrawPlayer(OfflinePlayer p, String world, double amount) {
        return withdrawPlayer(p, amount);
    }

    @Override
    @SuppressWarnings("deprecation")
    public EconomyResponse depositPlayer(String name, double amount) {
        return depositPlayer(player(name), amount);
    }

    @Override
    public EconomyResponse depositPlayer(OfflinePlayer p, double amount) {
        return change(p, amount, SoulServices.ECONOMY_CHANGE_DEPOSIT);
    }

    @Override
    @SuppressWarnings("deprecation")
    public EconomyResponse depositPlayer(String name, String world, double amount) {
        return depositPlayer(player(name), amount);
    }

    @Override
    public EconomyResponse depositPlayer(OfflinePlayer p, String world, double amount) {
        return depositPlayer(p, amount);
    }

    @Override
    @SuppressWarnings("deprecation")
    public EconomyResponse createBank(String name, String player) {
        return noBanks();
    }

    @Override
    public EconomyResponse createBank(String name, OfflinePlayer player) {
        return noBanks();
    }

    @Override
    public EconomyResponse deleteBank(String name) {
        return noBanks();
    }

    @Override
    public EconomyResponse bankBalance(String name) {
        return noBanks();
    }

    @Override
    public EconomyResponse bankHas(String name, double amount) {
        return noBanks();
    }

    @Override
    public EconomyResponse bankWithdraw(String name, double amount) {
        return noBanks();
    }

    @Override
    public EconomyResponse bankDeposit(String name, double amount) {
        return noBanks();
    }

    @Override
    @SuppressWarnings("deprecation")
    public EconomyResponse isBankOwner(String name, String player) {
        return noBanks();
    }

    @Override
    public EconomyResponse isBankOwner(String name, OfflinePlayer player) {
        return noBanks();
    }

    @Override
    @SuppressWarnings("deprecation")
    public EconomyResponse isBankMember(String name, String player) {
        return noBanks();
    }

    @Override
    public EconomyResponse isBankMember(String name, OfflinePlayer player) {
        return noBanks();
    }

    @Override
    public List<String> getBanks() {
        return List.of();
    }

    @Override
    @SuppressWarnings("deprecation")
    public boolean createPlayerAccount(String name) {
        return createPlayerAccount(player(name));
    }

    @Override
    public boolean createPlayerAccount(OfflinePlayer p) {
        UUID id = id(p);
        return id != null && NativeServices.createAccount(id);
    }

    @Override
    @SuppressWarnings("deprecation")
    public boolean createPlayerAccount(String name, String world) {
        return createPlayerAccount(player(name));
    }

    @Override
    public boolean createPlayerAccount(OfflinePlayer p, String world) {
        return createPlayerAccount(p);
    }
}

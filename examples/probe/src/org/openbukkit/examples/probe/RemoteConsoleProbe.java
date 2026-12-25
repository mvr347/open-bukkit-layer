// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit.examples.probe;

import java.util.Arrays;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextColor;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.ConsoleCommandSender;
import org.bukkit.command.ProxiedCommandSender;
import org.bukkit.command.RemoteConsoleCommandSender;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.command.UnknownCommandEvent;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * What a command answers a remote console (the scenario "Remote console"): {@code ssrcon texts}
 * (every way to send a message), {@code who} (the sender, and whether it is the connection's last
 * one), {@code pass <line>} (dispatched on), {@code late <word>} (more after the command, from the
 * main thread and from another one), {@code slow <word>} (a command that holds the main thread),
 * {@code throw}, {@code around <line>} (dispatched on between two messages), {@code listen} and
 * {@code unknown} (who ran the last unknown command since).
 */
final class RemoteConsoleProbe implements CommandExecutor, Listener {
    private final JavaPlugin plugin;
    private CommandSender last;
    private String unknown;

    RemoteConsoleProbe(JavaPlugin plugin) {
        this.plugin = plugin;
    }

    @Override
    @SuppressWarnings("deprecation") // the older ways to send are the point
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        switch (args.length == 0 ? "" : args[0]) {
            case "texts" -> {
                sender.sendMessage("§aplain §lstring");
                sender.sendMessage("two", "strings");
                sender.sendMessage((UUID) null, "with a sender");
                sender.sendMessage("");
                sender.sendMessage(Component.text("red ", NamedTextColor.RED).append(Component.text("ünï")));
                sender.sendMessage(Component.text("hex", TextColor.color(0x12ab34)));
                sender.sendMessage(Component.translatable("block.minecraft.stone"));
                sender.sendRichMessage("<gold>rich</gold>");
                sender.sendPlainMessage("plain message");
                sender.spigot().sendMessage(new net.md_5.bungee.api.chat.TextComponent("chat component"));
            }
            case "who" -> {
                CommandSender caller = sender instanceof ProxiedCommandSender p ? p.getCaller() : sender;
                sender.sendMessage(sender.getName() + " remote=" + (caller instanceof RemoteConsoleCommandSender)
                        + " console=" + (caller instanceof ConsoleCommandSender) + " op=" + sender.isOp() + " address="
                        + (caller instanceof RemoteConsoleCommandSender r && r.getAddress() != null) + " same="
                        + (caller == last));
                last = caller;
            }
            case "pass" -> Bukkit.dispatchCommand(sender, String.join(" ", Arrays.copyOfRange(args, 1, args.length)));
            case "late" -> {
                sender.sendMessage("now " + args[1]);
                Bukkit.getScheduler().runTaskLater(plugin, () -> sender.sendMessage("later " + args[1]), 5);
                Bukkit.getScheduler()
                        .runTaskLaterAsynchronously(plugin, () -> sender.sendMessage("async " + args[1]), 5);
            }
            case "slow" -> {
                sender.sendMessage("start " + args[1]);
                try {
                    Thread.sleep(1500);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                sender.sendMessage("end " + args[1]);
            }
            case "around" -> {
                sender.sendMessage("before " + args[1]);
                boolean known =
                        Bukkit.dispatchCommand(sender, String.join(" ", Arrays.copyOfRange(args, 1, args.length)));
                sender.sendMessage("after " + args[1] + " " + known);
            }
            case "listen" -> Bukkit.getPluginManager().registerEvents(this, plugin);
            case "unknown" -> sender.sendMessage(unknown);
            case "throw" -> throw new IllegalStateException("ssrcon");
            default -> {
                return false;
            }
        }
        return true;
    }

    @EventHandler
    public void onUnknown(UnknownCommandEvent event) {
        CommandSender sender = event.getSender();
        unknown = event.getCommandLine() + " by " + sender.getName() + " remote="
                + (sender instanceof RemoteConsoleCommandSender) + " same=" + (sender == last);
    }
}

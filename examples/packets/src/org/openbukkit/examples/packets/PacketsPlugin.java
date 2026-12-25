// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit.examples.packets;

import com.comphenix.protocol.PacketType;
import com.comphenix.protocol.ProtocolLibrary;
import com.comphenix.protocol.ProtocolManager;
import com.comphenix.protocol.events.ListenerPriority;
import com.comphenix.protocol.events.PacketAdapter;
import com.comphenix.protocol.events.PacketContainer;
import com.comphenix.protocol.events.PacketEvent;
import com.comphenix.protocol.wrappers.WrappedChatComponent;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.bukkit.Material;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * ProtocolLib as plugins use it: a listener on incoming chat that drops messages with "secret"
 * and tells the sender, a listener on outgoing system messages that drops those with "hidden",
 * {@code /plsend} that sends a title packet it built itself and {@code /pltypes} that names the
 * packet types ProtocolLib knows but cannot find on this server. {@code /plinv} sends the player's
 * inventory again and, as AuthMe hides it, reads the inventory packet, cancels it and sends one
 * with only empty slots instead. {@code /plstall <ms>} holds the server thread and tells whether the
 * player's tick end packets reached ProtocolLib's listener meanwhile (on Paper they arrive on the
 * network threads).
 */
public final class PacketsPlugin extends JavaPlugin {
    private ProtocolManager packets;
    private final Set<UUID> hiding = ConcurrentHashMap.newKeySet();
    /** When each player's last tick end packets reached the listener (newest last). */
    private final java.util.Map<UUID, java.util.concurrent.ConcurrentLinkedDeque<Long>> tickEnds =
            new ConcurrentHashMap<>();

    @Override
    public void onEnable() {
        packets = ProtocolLibrary.getProtocolManager();
        packets.addPacketListener(new PacketAdapter(this, ListenerPriority.NORMAL, PacketType.Play.Client.CHAT) {
            @Override
            public void onPacketReceiving(PacketEvent event) {
                String message = event.getPacket().getStrings().read(0);
                if (message.contains("secret")) {
                    event.setCancelled(true);
                    event.getPlayer().sendMessage("ProtocolLib dropped your message: " + message);
                }
            }
        });
        packets.addPacketListener(
                new PacketAdapter(this, ListenerPriority.NORMAL, PacketType.Play.Server.WINDOW_ITEMS) {
                    @Override
                    public void onPacketSending(PacketEvent event) {
                        Player player = event.getPlayer();
                        if (hiding.remove(player.getUniqueId())) {
                            hideInventory(event, player);
                        }
                    }
                });
        packets.addPacketListener(
                new PacketAdapter(this, ListenerPriority.MONITOR, PacketType.Play.Client.CLIENT_TICK_END) {
                    @Override
                    public void onPacketReceiving(PacketEvent event) {
                        var times = tickEnds.computeIfAbsent(
                                event.getPlayer().getUniqueId(),
                                id -> new java.util.concurrent.ConcurrentLinkedDeque<>());
                        times.addLast(System.nanoTime());
                        while (times.size() > 400) {
                            times.pollFirst();
                        }
                    }
                });
        packets.addPacketListener(new PacketAdapter(this, ListenerPriority.NORMAL, PacketType.Play.Server.SYSTEM_CHAT) {
            @Override
            public void onPacketSending(PacketEvent event) {
                WrappedChatComponent text =
                        event.getPacket().getChatComponents().readSafely(0);
                if (text != null && text.getJson().contains("hidden")) {
                    event.setCancelled(true);
                }
            }
        });
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (command.getName().equals("pltypes")) {
            java.util.List<String> unresolved = new java.util.ArrayList<>();
            for (PacketType type : PacketType.values()) {
                if (!type.isSupported()) {
                    unresolved.add(
                            type.getProtocol().name() + "/" + type.getSender().name() + "/" + type.name());
                }
            }
            java.util.Collections.sort(unresolved);
            sender.sendMessage("unresolved packet types (" + unresolved.size() + "): " + String.join(", ", unresolved));
            return true;
        }
        if (!(sender instanceof Player player)) {
            return false;
        }
        if (command.getName().equals("plstall") && args.length == 1) {
            stall(player, Long.parseLong(args[0]));
            return true;
        }
        if (command.getName().equals("plinv")) {
            hiding.add(player.getUniqueId());
            player.updateInventory();
            return true;
        }
        PacketContainer title = packets.createPacket(PacketType.Play.Server.SET_TITLE_TEXT);
        title.getChatComponents().write(0, WrappedChatComponent.fromText("Title from ProtocolLib"));
        packets.sendServerPacket(player, title);
        return true;
    }

    private void stall(Player player, long millis) {
        long start = System.nanoTime();
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        long end = System.nanoTime();
        var times = tickEnds.getOrDefault(player.getUniqueId(), new java.util.concurrent.ConcurrentLinkedDeque<>());
        long during = times.stream().filter(t -> t > start && t < end).count();
        // A client sends one per tick: at least half of them while the server thread waited.
        boolean arrived = during * 50 * 2 >= millis;
        player.sendMessage("tick ends during the stall: " + (arrived ? "arrived" : "held back"));
    }

    private void hideInventory(PacketEvent event, Player player) {
        PacketContainer packet = event.getPacket();
        int container = packet.getIntegers().read(0);
        List<ItemStack> items = packet.getItemListModifier().read(0);
        StringBuilder held = new StringBuilder();
        for (int i = 0; i < items.size(); i++) {
            ItemStack item = items.get(i);
            if (!item.getType().isAir()) {
                held.append(' ')
                        .append(i)
                        .append('=')
                        .append(item.getType())
                        .append('x')
                        .append(item.getAmount());
            }
        }
        event.setCancelled(true);
        PacketContainer empty = packets.createPacket(PacketType.Play.Server.WINDOW_ITEMS);
        empty.getIntegers().write(0, container);
        empty.getItemListModifier().write(0, Collections.nCopies(items.size(), new ItemStack(Material.AIR)));
        // Without it, ProtocolLib's new packet on Paper has a carried stack that cannot be encoded.
        empty.getItemModifier().write(0, new ItemStack(Material.AIR));
        packets.sendServerPacket(player, empty, false);
        String text = "inventory packet of container " + container + ": " + items.size() + " slots," + held
                + "; sent with empty slots";
        getServer().getScheduler().runTask(this, () -> player.sendMessage(text));
    }
}

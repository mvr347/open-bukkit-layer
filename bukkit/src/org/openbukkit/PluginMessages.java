// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_LONG;
import static org.openbukkit.Events.str;
import static org.openbukkit.Events.uuid;

import java.lang.foreign.MemorySegment;
import org.bukkit.entity.Player;
import org.bukkit.event.EventPriority;
import org.openbukkit.abi.SoulCore;
import org.openbukkit.abi.SoulEvents;

/** A plugin message from a client: to the plugins registered for its channel (Bukkit's {@code Messenger}). */
final class PluginMessages extends Events.State {
    private final Player player;
    private final String channel;
    private final byte[] data;

    private PluginMessages(MemorySegment e, Player player, String channel, byte[] data) {
        super(e);
        this.player = player;
        this.channel = channel;
        this.data = data;
    }

    static PluginMessages of(MemorySegment e) {
        Player player = Layer.server.getPlayer(uuid(e, SoulEvents.PluginMessageEvent.player));
        if (player == null) {
            return null;
        }
        MemorySegment bytes = e.asSlice(SoulEvents.PluginMessageEvent.data, SoulCore.Bytes.SIZE);
        long len = bytes.get(JAVA_LONG, SoulCore.Bytes.len);
        byte[] data = bytes.get(ADDRESS, SoulCore.Bytes.ptr)
                .reinterpret(len)
                .toArray(java.lang.foreign.ValueLayout.JAVA_BYTE);
        return new PluginMessages(e, player, str(e, SoulEvents.PluginMessageEvent.channel), data);
    }

    @Override
    void stage(EventPriority p) {
        if (p != EventPriority.LOWEST) {
            return;
        }
        boolean register = channel.equals("minecraft:register");
        if (register || channel.equals("minecraft:unregister")) {
            // As CraftBukkit: the client names the channels it listens on, NUL-separated; a
            // name that is no channel or one past the limit ends the connection.
            if (!(player instanceof org.bukkit.craftbukkit.entity.CraftPlayer cp)) {
                return;
            }
            for (String c : new String(data, java.nio.charset.StandardCharsets.UTF_8).split("\0")) {
                if (c.isEmpty()) {
                    continue;
                }
                try {
                    if (register) {
                        cp.addChannel(c);
                    } else {
                        cp.removeChannel(c);
                    }
                } catch (RuntimeException ex) {
                    String what = register ? "REGISTER" : "UNREGISTER";
                    Layer.server
                            .getLogger()
                            .warning("Couldn't " + what.toLowerCase(java.util.Locale.ROOT) + " a plugin channel of "
                                    + player.getName() + ": " + ex.getMessage());
                    player.kick(net.kyori.adventure.text.Component.text("Invalid payload " + what + "!"));
                    return;
                }
            }
            return;
        }
        Layer.server.getMessenger().dispatchIncomingMessage(player, channel, data);
    }
}

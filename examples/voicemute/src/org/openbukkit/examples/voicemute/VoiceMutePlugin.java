// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit.examples.voicemute;

import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;

import de.maxhenkel.voicechat.api.BukkitVoicechatService;
import de.maxhenkel.voicechat.api.VoicechatPlugin;
import de.maxhenkel.voicechat.api.events.EntitySoundPacketEvent;
import de.maxhenkel.voicechat.api.events.EventRegistration;
import de.maxhenkel.voicechat.api.events.MicrophonePacketEvent;
import de.maxhenkel.voicechat.api.events.PlayerConnectedEvent;
import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;
import org.openbukkit.abi.SoulCore;
import org.openbukkit.abi.SoulEvents;
import org.openbukkit.jvm.Native;

/** Mutes the player pt00001 as a moderation add-on of Simple Voice Chat does. */
public final class VoiceMutePlugin extends JavaPlugin implements VoicechatPlugin {
    private final List<String> connected = new CopyOnWriteArrayList<>();

    @Override
    public void onEnable() {
        getServer().getServicesManager().load(BukkitVoicechatService.class).registerPlugin(this);
    }

    @Override
    public String getPluginId() {
        return "voicemute";
    }

    @Override
    public void registerEvents(EventRegistration events) {
        events.registerEvent(MicrophonePacketEvent.class, e -> {
            if (name(e.getSenderConnection().getPlayer().getPlayer()).equals("pt00001")
                    && !e.getPacket().isWhispering()) {
                e.cancel();
            }
        });
        events.registerEvent(
                PlayerConnectedEvent.class,
                e -> connected.add(name(e.getConnection().getPlayer().getPlayer())));
        // the server's voice chat has no such event: the console says so
        events.registerEvent(EntitySoundPacketEvent.class, e -> e.cancel());
    }

    private static String name(Object player) {
        return ((Player) player).getName();
    }

    /** Whether a frame the player speaks is dropped. */
    private static boolean fire(int kind, Player player, boolean whispering) {
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment id = arena.allocate(SoulCore.Uuid.LAYOUT);
            id.set(JAVA_LONG, SoulCore.Uuid.hi, player.getUniqueId().getMostSignificantBits());
            id.set(JAVA_LONG, SoulCore.Uuid.lo, player.getUniqueId().getLeastSignificantBits());
            MemorySegment out = arena.allocate(JAVA_INT);
            int status = SoulEvents.fire_voice(Native.plugin, kind, id, whispering ? 1 : 0, out);
            if (status != SoulCore.STATUS_OK) throw new IllegalStateException("fire_voice: " + status);
            return out.get(JAVA_INT, 0) != 0;
        }
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        Player a = Bukkit.getPlayer("pt00000");
        Player b = Bukkit.getPlayer("pt00001");
        // as the voice chat: from a thread of its own
        getServer().getScheduler().runTaskAsynchronously(this, () -> {
            fire(SoulEvents.EVENT_VOICE_CONNECTED, a, false);
            sender.sendMessage("dropped: a " + fire(SoulEvents.EVENT_VOICE_SPEAK, a, false) + ", b "
                    + fire(SoulEvents.EVENT_VOICE_SPEAK, b, false) + ", b whispering "
                    + fire(SoulEvents.EVENT_VOICE_SPEAK, b, true) + "; connected " + connected);
        });
        return true;
    }
}

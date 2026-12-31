// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_BYTE;
import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;

import java.lang.foreign.MemorySegment;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TranslatableComponent;
import net.kyori.adventure.text.serializer.gson.GsonComponentSerializer;
import net.kyori.adventure.translation.GlobalTranslator;
import net.kyori.adventure.util.TriState;
import org.openbukkit.abi.SoulCore;
import org.openbukkit.abi.SoulNetwork;
import org.openbukkit.jvm.Native;

/**
 * Translations plugins registered with Adventure's global translator, rendered into the texts of
 * the packets a player gets (menu titles, dialogs, boss bars, scoreboards, the tab list, chat,
 * kicks, advancements, map markers and entity names) for the player's locale, as Paper renders the
 * texts it encodes. Like Paper it leaves the texts of item stacks (names, lore) as they are. The
 * packet listener is only installed once a plugin registered translations, and only a body that holds
 * a translatable text is decoded. Servers from {@code soulshale.network} 1.6 call it only for such bodies (a listener byte
 * filter); entity data and maps, which are hot, are only listened to there.
 */
final class PacketTranslations {
    private PacketTranslations() {}

    /** Clientbound play packets with texts a client shows. */
    private static final List<String> PACKETS = List.of(
            "minecraft:open_screen",
            "minecraft:boss_event",
            "minecraft:set_objective",
            "minecraft:set_score",
            "minecraft:set_player_team",
            "minecraft:tab_list",
            "minecraft:player_info_update",
            "minecraft:system_chat",
            "minecraft:player_chat",
            "minecraft:disguised_chat",
            "minecraft:set_action_bar_text",
            "minecraft:set_title_text",
            "minecraft:set_subtitle_text",
            "minecraft:player_combat_kill",
            "minecraft:disconnect",
            "minecraft:show_dialog",
            "minecraft:server_data",
            "minecraft:server_links",
            "minecraft:resource_pack_push",
            "minecraft:update_advancements",
            "minecraft:command_suggestions",
            "minecraft:test_instance_block_status");

    /** Hot clientbound play packets with texts: only with the server's byte filter. */
    private static final List<String> FILTERED_PACKETS =
            List.of("minecraft:set_entity_data", "minecraft:map_item_data");

    /** What stays as it is in a compound with an id: an item's components, a click action's data. */
    private static final Set<String> KEPT = Set.of("components", "payload", "additions");

    /** A string tag named {@code translate} in binary NBT: what every translatable text holds. */
    private static final MemorySegment NEEDLE = MemorySegment.ofArray(needle());

    private static volatile boolean installed;

    /** Whether a plugin registered translations (Paper's test before it renders a vanilla text). */
    static boolean any() {
        for (var source : GlobalTranslator.translator().sources()) {
            if (source.hasAnyTranslations() != TriState.FALSE) {
                return true;
            }
        }
        return false;
    }

    /** Whether a component holds a key that is no Vanilla one while plugins registered translations. */
    static boolean keys(Component c) {
        return any() && pluginKey(c);
    }

    private static boolean pluginKey(Component c) {
        if (c instanceof TranslatableComponent t) {
            if (Translations.text(t.key()) == null) {
                return true;
            }
            for (var arg : t.arguments()) {
                if (pluginKey(arg.asComponent())) {
                    return true;
                }
            }
        }
        for (Component child : c.children()) {
            if (pluginKey(child)) {
                return true;
            }
        }
        return false;
    }

    /** Installs the packet listener once a plugin registered translations. */
    static void check() {
        if (installed || !any()) {
            return;
        }
        synchronized (PacketTranslations.class) {
            if (installed) {
                return;
            }
            installed = true;
            for (String name : PACKETS) {
                subscribe(name);
            }
            if (SoulNetwork.hostMinor() >= 6) {
                for (String name : FILTERED_PACKETS) {
                    subscribe(name);
                }
            }
        }
    }

    private static void subscribe(String name) {
        var s = Native.scratch();
        MemorySegment idOut = s.alloc(4);
        if (SoulNetwork.packet_id(
                        Native.plugin,
                        SoulNetwork.PACKET_STATE_PLAY,
                        SoulNetwork.PACKET_DIRECTION_CLIENTBOUND,
                        s.str(name),
                        idOut)
                != SoulCore.STATUS_OK) {
            return;
        }
        MemorySegment spec = s.alloc(SoulNetwork.PacketSpec.SIZE);
        spec.fill((byte) 0);
        spec.set(JAVA_INT, SoulNetwork.PacketSpec.size, (int) SoulNetwork.PacketSpec.SIZE);
        spec.set(JAVA_INT, SoulNetwork.PacketSpec.direction, SoulNetwork.PACKET_DIRECTION_CLIENTBOUND);
        spec.set(JAVA_INT, SoulNetwork.PacketSpec.state, SoulNetwork.PACKET_STATE_PLAY);
        spec.set(JAVA_INT, SoulNetwork.PacketSpec.id, idOut.get(JAVA_INT, 0));
        // After the plugins' listeners, as Paper renders while it encodes.
        spec.set(JAVA_INT, SoulNetwork.PacketSpec.priority, SoulCore.PRIORITY_MONITOR - 1);
        spec.set(JAVA_INT, SoulNetwork.PacketSpec.flags, SoulNetwork.PACKET_LISTEN_CONCURRENT);
        spec.set(
                ADDRESS,
                SoulNetwork.PacketSpec.run,
                Native.upcall(PacketTranslations.class, "run", SoulNetwork.Fn.PacketFn));
        spec.set(ADDRESS, SoulNetwork.PacketSpec.drop, MemorySegment.NULL);
        spec.set(ADDRESS, SoulNetwork.PacketSpec.user, MemorySegment.NULL);
        // Copied by the server; older servers ignore it and `run` tests the body itself.
        MemorySegment filter = s.alloc(NEEDLE.byteSize());
        filter.copyFrom(NEEDLE);
        spec.set(ADDRESS, SoulNetwork.PacketSpec.filter + SoulCore.Bytes.ptr, filter);
        spec.set(JAVA_LONG, SoulNetwork.PacketSpec.filter + SoulCore.Bytes.len, NEEDLE.byteSize());
        int status = SoulNetwork.subscribe(Native.plugin, spec, s.alloc(8));
        if (status != SoulCore.STATUS_OK) {
            Native.log(
                    SoulCore.LOG_LEVEL_WARN,
                    "Plugin translations are not rendered into " + name + " (status " + status + ")");
        }
    }

    /** A packet on its way to a player (network threads, without the layer's lock). */
    @SuppressWarnings("unused")
    private static int run(MemorySegment user, MemorySegment ctx, MemorySegment event) {
        try {
            MemorySegment ev = event.reinterpret(SoulNetwork.PacketEvent.SIZE);
            if (ev.get(JAVA_INT, SoulNetwork.PacketEvent.cancelled) != 0) {
                return SoulCore.STATUS_OK;
            }
            long len = ev.get(JAVA_LONG, SoulNetwork.PacketEvent.body + SoulCore.Bytes.len);
            MemorySegment body = ev.get(ADDRESS, SoulNetwork.PacketEvent.body + SoulCore.Bytes.ptr)
                    .reinterpret(len);
            if (!contains(body)) {
                return SoulCore.STATUS_OK;
            }
            UUID id = Native.uuid(ev.asSlice(SoulNetwork.PacketEvent.player, SoulCore.Uuid.SIZE));
            VPlayer player = Layer.server == null ? null : Layer.server.players.get(id);
            if (player == null) {
                return SoulCore.STATUS_OK;
            }
            byte[] out = render(ev.get(JAVA_INT, SoulNetwork.PacketEvent.id), body, player.locale());
            if (out != null) {
                ServerPackets.replace(ev, out);
            }
        } catch (Throwable t) {
            RepeatedErrors.log(SoulCore.LOG_LEVEL_ERROR, "Rendering plugin translations into a packet failed", t);
        }
        return SoulCore.STATUS_OK;
    }

    /** The body with the plugins' translations rendered for a locale, null when nothing changes. */
    private static byte[] render(int id, MemorySegment body, Locale locale) {
        var s = Native.scratch();
        MemorySegment in = s.alloc(SoulCore.Bytes.SIZE);
        in.set(ADDRESS, SoulCore.Bytes.ptr, body);
        in.set(JAVA_LONG, SoulCore.Bytes.len, body.byteSize());
        if (SoulNetwork.decode(
                        Native.plugin,
                        SoulNetwork.PACKET_STATE_PLAY,
                        SoulNetwork.PACKET_DIRECTION_CLIENTBOUND,
                        in,
                        0,
                        Native.sink(s))
                != SoulCore.STATUS_OK) {
            return null;
        }
        Map<String, Object> value = BinaryNbt.read(Native.sunkBytes());
        if (!translate(value, locale)) {
            return null;
        }
        byte[] nbt = BinaryNbt.write(value);
        MemorySegment data = s.alloc(Math.max(nbt.length, 1));
        MemorySegment.copy(nbt, 0, data, JAVA_BYTE, 0, nbt.length);
        MemorySegment bytes = s.alloc(SoulCore.Bytes.SIZE);
        bytes.set(ADDRESS, SoulCore.Bytes.ptr, data);
        bytes.set(JAVA_LONG, SoulCore.Bytes.len, nbt.length);
        if (SoulNetwork.encode(
                        Native.plugin,
                        SoulNetwork.PACKET_STATE_PLAY,
                        SoulNetwork.PACKET_DIRECTION_CLIENTBOUND,
                        id,
                        bytes,
                        0,
                        Native.sink(s))
                != SoulCore.STATUS_OK) {
            return null;
        }
        return Native.sunkBytes();
    }

    /**
     * Replaces, in a decoded value, every translatable text whose key a plugin translates for the
     * locale by its rendered text; whether one was. The components of item stacks ({@code {id,
     * count, components}}) stay as they are: Paper does not render translations into items. So does
     * the data a custom click action sends back to the plugin.
     */
    @SuppressWarnings("unchecked")
    private static boolean translate(Object node, Locale locale) {
        boolean changed = false;
        if (node instanceof Map<?, ?> map) {
            boolean named = map.get("id") instanceof String;
            for (var e : ((Map<String, Object>) map).entrySet()) {
                if (named && KEPT.contains(e.getKey())) {
                    continue;
                }
                Object v = e.getValue();
                Object rendered = rendered(v, locale);
                if (rendered != null) {
                    e.setValue(rendered);
                    changed = true;
                } else {
                    changed |= translate(v, locale);
                }
            }
        } else if (node instanceof List<?> list) {
            var l = (List<Object>) list;
            for (int i = 0; i < l.size(); i++) {
                Object rendered = rendered(l.get(i), locale);
                if (rendered != null) {
                    l.set(i, rendered);
                    changed = true;
                } else {
                    changed |= translate(l.get(i), locale);
                }
            }
        }
        return changed;
    }

    /** A translatable text a plugin translates, rendered for the locale; null for anything else. */
    private static Object rendered(Object v, Locale locale) {
        if (!(v instanceof Map<?, ?> m)
                || !(m.get("translate") instanceof String key)
                || !GlobalTranslator.translator().canTranslate(key, locale)) {
            return null;
        }
        Component c = GsonComponentSerializer.gson().deserializeFromTree(Snbt.json(m));
        return Snbt.fromJson(GsonComponentSerializer.gson().serializeToTree(GlobalTranslator.render(c, locale)));
    }

    private static boolean contains(MemorySegment body) {
        long n = NEEDLE.byteSize();
        for (long i = 0; i + n <= body.byteSize(); i++) {
            if (body.get(JAVA_BYTE, i) == 8 && MemorySegment.mismatch(body, i, i + n, NEEDLE, 0, n) < 0) {
                return true;
            }
        }
        return false;
    }

    private static byte[] needle() {
        byte[] name = "translate".getBytes(StandardCharsets.US_ASCII);
        byte[] n = new byte[name.length + 3];
        n[0] = 8;
        n[2] = (byte) name.length;
        System.arraycopy(name, 0, n, 3, name.length);
        return n;
    }
}

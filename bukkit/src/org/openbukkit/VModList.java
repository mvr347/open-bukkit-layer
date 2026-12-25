// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_LONG;

import io.papermc.paper.mods.ClientMod;
import io.papermc.paper.mods.ModList;
import io.papermc.paper.mods.ModProperty;
import java.lang.foreign.MemorySegment;
import java.util.Collection;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import net.kyori.adventure.key.Key;
import org.openbukkit.abi.SoulCore;
import org.openbukkit.abi.SoulNetwork;
import org.openbukkit.abi.SoulPlayers;
import org.openbukkit.jvm.Native;

/**
 * The mods a client says it has (Vanilla's {@code minecraft:mod_list}). Paper keeps the properties
 * alone, so a mod without any is not in its list; a client that sent nothing has an empty one.
 */
final class VModList implements ModList {
    static final VModList EMPTY = new VModList(Map.of());

    private final Map<Key, ClientMod> mods;

    private VModList(Map<Key, ClientMod> mods) {
        this.mods = Map.copyOf(mods);
    }

    /** The mods of an online player's client. */
    static VModList ofPlayer(UUID player) {
        if (SoulPlayers.hostMinor() < 28) {
            return EMPTY;
        }
        var id = Native.scratch().uuid(player);
        return read(sink -> SoulPlayers.client_mods(Native.plugin, id, sink), "Player.getModList");
    }

    /** The mods of a connection's client, already in configuration; none for the number 0. */
    static VModList ofConnection(long connection) {
        if (connection == 0 || SoulNetwork.hostMinor() < 7) {
            return EMPTY;
        }
        return read(
                sink -> SoulNetwork.connection_mods(Native.plugin, connection, sink),
                "PlayerCommonConnection.getModList");
    }

    private static VModList read(Function<MemorySegment, Integer> call, String what) {
        Map<Key, ClientMod> mods = new HashMap<>();
        int status = Native.forEach(call, mod -> {
            Map<Key, ModProperty> properties = properties(mod);
            if (!properties.isEmpty()) {
                Key key = Key.key(text(mod, SoulPlayers.ClientMod.name));
                mods.put(key, new Mod(key, properties));
            }
        });
        // Not found: the client sent no list, or it is gone.
        if (status == SoulCore.STATUS_NOT_FOUND) {
            return EMPTY;
        }
        Ctx.check(status, what);
        return new VModList(mods);
    }

    private static Map<Key, ModProperty> properties(MemorySegment mod) {
        long count = mod.get(JAVA_LONG, SoulPlayers.ClientMod.properties + SoulCore.Items.len);
        MemorySegment items = mod.get(ADDRESS, SoulPlayers.ClientMod.properties + SoulCore.Items.ptr)
                .reinterpret(count * SoulPlayers.ModProperty.SIZE);
        Map<Key, ModProperty> out = new HashMap<>();
        for (long i = 0; i < count; i++) {
            MemorySegment item = items.asSlice(i * SoulPlayers.ModProperty.SIZE, SoulPlayers.ModProperty.SIZE);
            Key key = Key.key(text(item, SoulPlayers.ModProperty.key));
            out.put(key, new Property(key, text(item, SoulPlayers.ModProperty.value)));
        }
        return out;
    }

    private static String text(MemorySegment record, long offset) {
        return Native.string(record.asSlice(offset, SoulCore.Str.SIZE));
    }

    @Override
    public Collection<? extends ClientMod> mods() {
        return mods.values();
    }

    @Override
    public ClientMod mod(Key key) {
        return mods.get(key);
    }

    private static final class Mod implements ClientMod {
        private final Key key;
        private final Map<Key, ModProperty> properties;

        Mod(Key key, Map<Key, ModProperty> properties) {
            this.key = key;
            this.properties = Map.copyOf(properties);
        }

        @Override
        public Key key() {
            return key;
        }

        @Override
        public Collection<? extends ModProperty> properties() {
            return properties.values();
        }

        @Override
        public ModProperty property(Key name) {
            return properties.get(name);
        }
    }

    private record Property(Key key, String value) implements ModProperty {}
}

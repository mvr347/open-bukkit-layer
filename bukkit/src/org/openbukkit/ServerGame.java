// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.JAVA_INT;

import org.openbukkit.abi.SoulCore;
import org.openbukkit.abi.SoulData;
import org.openbukkit.jvm.Native;

/**
 * What the server is ({@code data.game}, data 1.8): the Minecraft version, data and protocol version, and the
 * server software's name and version. Read once; a server without it, or a value it leaves empty, gets
 * Soulshale's.
 */
record ServerGame(String minecraft, int dataVersion, int protocol, String brand, String version) {
    private static final ServerGame SOULSHALE = new ServerGame("26.4.1", 5141, 779, "Soulshale", "");

    /** The server's answer, read on first use. */
    static ServerGame get() {
        return Holder.GAME;
    }

    private static final class Holder {
        static final ServerGame GAME = read();
    }

    private static ServerGame read() {
        ServerGame[] found = {null};
        try {
            Native.scratch();
            int status = Native.forEach(
                    sink -> SoulData.game(Native.plugin, sink),
                    item -> found[0] = new ServerGame(
                            Native.string(item.asSlice(SoulData.GameInfo.minecraft, SoulCore.Str.SIZE)),
                            item.get(JAVA_INT, SoulData.GameInfo.data_version),
                            item.get(JAVA_INT, SoulData.GameInfo.protocol),
                            Native.string(item.asSlice(SoulData.GameInfo.brand, SoulCore.Str.SIZE)),
                            Native.string(item.asSlice(SoulData.GameInfo.version, SoulCore.Str.SIZE))));
            if (status != SoulCore.STATUS_OK || found[0] == null) {
                return SOULSHALE;
            }
        } catch (UnsupportedOperationException e) {
            // A server before data 1.8, or no server (the self test).
            return SOULSHALE;
        }
        ServerGame g = found[0];
        return new ServerGame(
                g.minecraft.isEmpty() ? SOULSHALE.minecraft : g.minecraft,
                g.dataVersion > 0 ? g.dataVersion : SOULSHALE.dataVersion,
                g.protocol > 0 ? g.protocol : SOULSHALE.protocol,
                g.brand.isEmpty() ? SOULSHALE.brand : g.brand,
                g.version);
    }
}

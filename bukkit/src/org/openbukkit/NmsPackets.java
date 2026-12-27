// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import org.openbukkit.nms.Nms;

/** Mojang's play packets as wire bytes and back ({@link NmsMode#wire}, {@link NmsMode#packet}). */
final class NmsPackets {
    private NmsPackets() {}

    static NmsMode.WirePacket wire(Object packet) {
        if (!(packet instanceof net.minecraft.network.protocol.Packet<?> p)) {
            return null;
        }
        byte[] body = Nms.encode(p);
        return body == null
                ? null
                : new NmsMode.WirePacket(
                        p.type().id().getPath(),
                        p.type().flow() == net.minecraft.network.protocol.PacketFlow.CLIENTBOUND,
                        body);
    }

    static Object packet(boolean clientbound, byte[] body) {
        return Nms.decode(clientbound, body);
    }
}

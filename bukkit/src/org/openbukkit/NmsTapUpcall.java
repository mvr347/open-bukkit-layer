// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.JAVA_BYTE;
import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;

import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.MemorySegment;
import java.util.function.Supplier;
import org.openbukkit.abi.*;
import org.openbukkit.jvm.Native;
import org.openbukkit.nms.Taps;

/** Where the server's packets enter the network tap of NMS mode ({@link NmsBridge#packetTap}). */
final class NmsTapUpcall {
    private NmsTapUpcall() {}

    /** {@link SoulNetwork.Fn#PacketFn} with bare addresses, which cost no segment object each. */
    static final FunctionDescriptor TAP = FunctionDescriptor.of(JAVA_INT, JAVA_LONG, JAVA_LONG, JAVA_LONG);

    /** What the tap may ask of the packet at {@code at} while it passes; few packets need it. */
    private record Passing(long at) implements Taps.Around, Supplier<String> {
        @Override
        public boolean insert(boolean after, byte[] body) {
            return ServerPackets.insert(packetEvent(at), after, body);
        }

        /** The connection's address. */
        @Override
        public String get() {
            return Native.string(packetEvent(at).asSlice(SoulNetwork.PacketEvent.address, SoulCore.Str.SIZE));
        }
    }

    /**
     * The network tap's packet listener: the packet through its connection's Netty pipeline.
     * On a network thread outside the layer's lock (see {@code packet_listen::CONCURRENT}): like a Netty
     * thread on Paper it is not the server thread and has no callback context.
     */
    @SuppressWarnings("unused")
    private static int tap(long user, long ctx, long at) {
        // Every packet of every connection comes by here: its fields are read without a segment of its own.
        MemorySegment all = Events.ALL;
        try {
            if (all.get(JAVA_INT, at + SoulNetwork.PacketEvent.size) < SoulNetwork.PacketEvent.SIZE) {
                return SoulCore.STATUS_OK;
            }
            byte[] body = new byte
                    [Math.toIntExact(all.get(JAVA_LONG, at + SoulNetwork.PacketEvent.body + SoulCore.Bytes.len))];
            long from = all.get(JAVA_LONG, at + SoulNetwork.PacketEvent.body + SoulCore.Bytes.ptr);
            MemorySegment.copy(all, JAVA_BYTE, from, body, 0, body.length);
            long hi = all.get(JAVA_LONG, at + SoulNetwork.PacketEvent.player + SoulCore.Uuid.hi);
            long lo = all.get(JAVA_LONG, at + SoulNetwork.PacketEvent.player + SoulCore.Uuid.lo);
            int direction = all.get(JAVA_INT, at + SoulNetwork.PacketEvent.direction);
            int state = all.get(JAVA_INT, at + SoulNetwork.PacketEvent.state);
            Passing passing = new Passing(at);
            byte[] out = Taps.packet(
                    direction,
                    state,
                    all.get(JAVA_LONG, at + SoulNetwork.PacketEvent.connection),
                    hi,
                    lo,
                    passing,
                    body,
                    direction == SoulNetwork.PACKET_DIRECTION_CLIENTBOUND && state == SoulNetwork.PACKET_STATE_PLAY
                            ? passing
                            : null);
            if (out == Taps.CANCEL) {
                all.set(JAVA_INT, at + SoulNetwork.PacketEvent.cancelled, 1);
            } else if (out != null) {
                ServerPackets.replace(packetEvent(at), out);
            }
        } catch (Throwable t) {
            // As on Paper, where an exception in the pipeline never lets the packet through.
            try {
                all.set(JAVA_INT, at + SoulNetwork.PacketEvent.cancelled, 1);
            } catch (Throwable ignored) {
                // the event is unreadable: nothing to cancel
            }
            NmsBridge.TAP_ERRORS.report(t);
        }
        return SoulCore.STATUS_OK;
    }

    private static MemorySegment packetEvent(long at) {
        return MemorySegment.ofAddress(at).reinterpret(SoulNetwork.PacketEvent.SIZE);
    }
}

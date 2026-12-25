// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_BYTE;
import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;

import java.lang.foreign.MemorySegment;
import org.openbukkit.abi.SoulCore;
import org.openbukkit.abi.SoulNetwork;
import org.openbukkit.jvm.Native;
import org.openbukkit.nms.NmsHost;

/** NMS mode's HTTP on the game port: the layer's handler of soulshale.network 1.5's HTTP events. */
final class HttpPort {
    private HttpPort() {}

    /** The handle of the HTTP handler while plugins may answer HTTP on the game port; 0 without. */
    private static long httpHandle;

    private static MemorySegment httpUpcall;

    static synchronized boolean tap(boolean on) {
        if (!on) {
            if (httpHandle != 0) {
                SoulNetwork.unsubscribe_http(Native.plugin, httpHandle);
                httpHandle = 0;
            }
            return true;
        }
        if (httpHandle != 0) {
            return true;
        }
        // HTTP on the game port came with soulshale.network 1.5.
        if (!SoulNetwork.available() || SoulNetwork.hostMinor() < 5) {
            return false;
        }
        if (httpUpcall == null) {
            httpUpcall = Native.upcall(HttpPort.class, "http", SoulNetwork.Fn.HttpFn);
        }
        var s = Native.scratch();
        MemorySegment spec = s.alloc(SoulNetwork.HttpSpec.SIZE);
        spec.fill((byte) 0);
        spec.set(JAVA_INT, SoulNetwork.HttpSpec.size, (int) SoulNetwork.HttpSpec.SIZE);
        spec.set(ADDRESS, SoulNetwork.HttpSpec.run, httpUpcall);
        spec.set(ADDRESS, SoulNetwork.HttpSpec.drop, MemorySegment.NULL);
        spec.set(ADDRESS, SoulNetwork.HttpSpec.user, MemorySegment.NULL);
        MemorySegment handle = s.alloc(8);
        int status = SoulNetwork.subscribe_http(Native.plugin, spec, handle);
        if (status != SoulCore.STATUS_OK) {
            Native.log(SoulCore.LOG_LEVEL_ERROR, "Plugins cannot answer HTTP on the game port (status " + status + ")");
            return false;
        }
        httpHandle = handle.get(JAVA_LONG, 0);
        return true;
    }

    static int write(long connection, byte[] data) {
        int status = SoulNetwork.http_write(Native.plugin, connection, ServerPackets.bytes(Native.scratch(), data));
        if (status == SoulCore.STATUS_OK) {
            return NmsHost.HTTP_OK;
        }
        return status == SoulCore.STATUS_LIMIT ? NmsHost.HTTP_FULL : NmsHost.HTTP_CLOSED;
    }

    static void close(long connection) {
        SoulNetwork.http_close(Native.plugin, connection);
    }

    /**
     * The HTTP handler of the game port: the event through the connection's Netty pipeline, on a
     * network thread outside the layer's lock (as a Netty thread on Paper). A request a plugin's
     * handler takes answers OK; an error declines it, as Paper's pipeline would end it.
     */
    @SuppressWarnings("unused")
    private static int http(MemorySegment user, MemorySegment ctx, MemorySegment event) {
        try {
            MemorySegment ev = event.reinterpret(SoulNetwork.HttpEvent.SIZE);
            if (ev.get(JAVA_INT, SoulNetwork.HttpEvent.size) < SoulNetwork.HttpEvent.SIZE) {
                return SoulCore.STATUS_INVALID_ARGUMENT;
            }
            long len = ev.get(JAVA_LONG, SoulNetwork.HttpEvent.data + SoulCore.Bytes.len);
            byte[] data = len == 0
                    ? new byte[0]
                    : ev.get(ADDRESS, SoulNetwork.HttpEvent.data + SoulCore.Bytes.ptr)
                            .reinterpret(len)
                            .toArray(JAVA_BYTE);
            boolean taken = org.openbukkit.nms.HttpChannel.event(
                    ev.get(JAVA_INT, SoulNetwork.HttpEvent.kind),
                    ev.get(JAVA_LONG, SoulNetwork.HttpEvent.connection),
                    Native.string(ev.asSlice(SoulNetwork.HttpEvent.address, SoulCore.Str.SIZE)),
                    data);
            return taken ? SoulCore.STATUS_OK : SoulCore.STATUS_NOT_FOUND;
        } catch (Throwable t) {
            NmsBridge.TAP_ERRORS.report(t);
            return SoulCore.STATUS_ERROR;
        }
    }
}

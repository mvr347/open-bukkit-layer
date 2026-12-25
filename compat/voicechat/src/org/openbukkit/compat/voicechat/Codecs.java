// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit.compat.voicechat;

import de.maxhenkel.voicechat.api.opus.OpusDecoder;
import de.maxhenkel.voicechat.api.opus.OpusEncoder;
import org.openbukkit.NativeAudio;

/** The voice chat's Opus codecs (48 kHz mono, 960 samples a frame). */
final class Codecs {
    private Codecs() {}

    /** Samples of one frame. */
    static final int FRAME = 960;

    /** A native codec handle, opened again by {@link #resetState}. */
    abstract static class Codec {
        private final boolean encoder;
        private final int mode;
        private long handle;
        private boolean closed;

        Codec(boolean encoder, int mode) {
            this.encoder = encoder;
            this.mode = mode;
            this.handle = NativeAudio.codecOpen(encoder, mode);
        }

        synchronized byte[] run(byte[] data) {
            if (closed) {
                throw new IllegalStateException((encoder ? "Encoder" : "Decoder") + " is closed");
            }
            byte[] out = handle != 0 ? NativeAudio.codec(handle, data) : null;
            return out != null ? out : new byte[0];
        }

        public synchronized void resetState() {
            if (!closed) {
                NativeAudio.close(handle);
                handle = NativeAudio.codecOpen(encoder, mode);
            }
        }

        public synchronized boolean isClosed() {
            return closed;
        }

        public synchronized void close() {
            if (!closed) {
                closed = true;
                NativeAudio.close(handle);
                handle = 0;
            }
        }
    }

    static final class Encoder extends Codec implements OpusEncoder {
        Encoder(int mode) {
            super(true, mode);
        }

        @Override
        public byte[] encode(short[] samples) {
            short[] frame = samples.length == FRAME ? samples : java.util.Arrays.copyOf(samples, FRAME);
            return run(Values.CONVERTER.shortsToBytes(frame));
        }
    }

    static final class Decoder extends Codec implements OpusDecoder {
        Decoder() {
            super(false, 0);
        }

        @Override
        public short[] decode(byte[] opus) {
            return Values.CONVERTER.bytesToShorts(run(opus == null ? new byte[0] : opus));
        }

        /** The frames lost before {@code opus} (concealed), then {@code opus}. */
        @Override
        public short[][] decode(byte[] opus, int frames) {
            if (frames <= 0) {
                throw new IllegalArgumentException("Frames must be greater than 0");
            }
            if (opus == null || opus.length == 0) {
                throw new IllegalArgumentException("Data must not be null or empty");
            }
            short[][] out = new short[frames][];
            for (int i = 0; i < frames - 1; i++) {
                out[i] = decode(new byte[0]);
            }
            out[frames - 1] = decode(opus);
            return out;
        }
    }
}

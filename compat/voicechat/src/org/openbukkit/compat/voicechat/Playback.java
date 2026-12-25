// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit.compat.voicechat;

import de.maxhenkel.voicechat.api.audiochannel.AudioPlayer;
import de.maxhenkel.voicechat.api.opus.OpusEncoder;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import java.util.logging.Level;
import org.bukkit.Bukkit;
import org.openbukkit.abi.SoulCore;

/**
 * Plays PCM from a supplier on a channel. One shared thread wakes every 100 ms while anything
 * plays and keeps each player's frames up to 200 ms ahead in the voice chat's queue, which sends
 * one every 20 ms: encoding never runs on the server's tick.
 */
final class Playback implements AudioPlayer {
    private static final long FRAME_NANOS = 20_000_000L;
    /** Frames queued ahead of what has played. */
    private static final int AHEAD = 10;

    private static final ScheduledExecutorService THREAD = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "Voicechat audio player");
        t.setDaemon(true);
        return t;
    });

    private final Channels.Channel channel;
    private final OpusEncoder encoder;
    private final Supplier<short[]> audio;
    private ScheduledFuture<?> task;
    private long start, sent;
    /** The supplier ended: the player stops once the queued frames played. */
    private boolean drained;

    private boolean started, stopped;
    private Runnable onStopped;

    Playback(Channels.Channel channel, OpusEncoder encoder, Supplier<short[]> audio) {
        this.channel = channel;
        this.encoder = encoder;
        this.audio = audio;
    }

    /** Plays {@code samples} once, frame by frame (the last one filled with silence). */
    static Supplier<short[]> of(short[] samples) {
        int[] at = {0};
        return () -> {
            if (at[0] >= samples.length) {
                return null;
            }
            short[] frame = java.util.Arrays.copyOfRange(samples, at[0], at[0] + Codecs.FRAME);
            at[0] += Codecs.FRAME;
            return frame;
        };
    }

    @Override
    public synchronized void startPlaying() {
        if (started) {
            return;
        }
        started = true;
        start = System.nanoTime();
        task = THREAD.scheduleAtFixedRate(this::tick, 0, 100, TimeUnit.MILLISECONDS);
    }

    private void tick() {
        try {
            long played;
            synchronized (this) {
                if (stopped) {
                    return;
                }
                played = (System.nanoTime() - start) / FRAME_NANOS;
            }
            if (drained) {
                if (played >= sent) {
                    channel.flush();
                    finish(false);
                }
                return;
            }
            while (sent < played + AHEAD) {
                short[] frame = audio.get();
                if (frame == null) {
                    drained = true;
                    return;
                }
                int status = send(frame);
                if (status == SoulCore.STATUS_LIMIT) {
                    // A minute queued already: the rest at the next tick.
                    return;
                }
                if (status != SoulCore.STATUS_OK) {
                    finish(true);
                    return;
                }
                sent++;
            }
        } catch (Throwable t) {
            Bukkit.getLogger().log(Level.WARNING, "[voicechat] An audio player failed", t);
            finish(true);
        }
    }

    /** Encodes and queues one frame: the voice chat's status. */
    private int send(short[] frame) {
        short[] full = frame.length == Codecs.FRAME ? frame : java.util.Arrays.copyOf(frame, Codecs.FRAME);
        return encoder == null
                ? channel.frame(Values.CONVERTER.shortsToBytes(full), true, true)
                : channel.frame(encoder.encode(full), false, true);
    }

    private void finish(boolean cut) {
        Runnable callback;
        synchronized (this) {
            if (stopped) {
                return;
            }
            stopped = true;
            if (task != null) {
                task.cancel(false);
            }
            callback = onStopped;
        }
        if (cut) {
            channel.stop();
        }
        if (callback != null) {
            callback.run();
        }
    }

    @Override
    public void stopPlaying() {
        finish(true);
    }

    @Override
    public synchronized boolean isStarted() {
        return started;
    }

    @Override
    public synchronized boolean isPlaying() {
        return started && !stopped;
    }

    @Override
    public synchronized boolean isStopped() {
        return stopped;
    }

    @Override
    public synchronized void setOnStopped(Runnable onStopped) {
        this.onStopped = onStopped;
    }
}

// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit.compat.voicechat;

import de.maxhenkel.voicechat.api.Entity;
import de.maxhenkel.voicechat.api.Position;
import de.maxhenkel.voicechat.api.ServerPlayer;
import de.maxhenkel.voicechat.api.VoicechatConnection;
import de.maxhenkel.voicechat.api.audiochannel.AudioChannel;
import de.maxhenkel.voicechat.api.audiochannel.EntityAudioChannel;
import de.maxhenkel.voicechat.api.audiochannel.LocationalAudioChannel;
import de.maxhenkel.voicechat.api.audiochannel.StaticAudioChannel;
import de.maxhenkel.voicechat.api.packets.MicrophonePacket;
import java.lang.ref.Cleaner;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.openbukkit.NativeAudio;
import org.openbukkit.abi.SoulAudio;
import org.openbukkit.abi.SoulCore;

/**
 * The API's audio channels on the voice chat's: a native channel is opened with the first frame
 * and closed when the API's channel is no longer reachable (the API has no close), so channels a
 * plugin made and forgot do not count against the layer's limit.
 */
final class Channels {
    private Channels() {}

    private static final Cleaner CLEANER = Cleaner.create();

    /** The native channel of an API channel; closed by the cleaner. */
    private static final class Handle implements Runnable {
        volatile long id;

        @Override
        public void run() {
            long h = id;
            id = 0;
            if (h != 0) {
                NativeAudio.close(h);
            }
        }
    }

    abstract static class Channel implements AudioChannel {
        private final UUID id;
        private final Handle handle = new Handle();
        private String category;
        private volatile boolean closed;

        Channel(UUID id) {
            this.id = id;
            CLEANER.register(this, handle);
        }

        /** Where the channel is heard now. */
        abstract NativeAudio.Spec spec();

        /** Called before every frame: a moving source updates its place. */
        void beforeFrame() {}

        /** Opens the native channel when it is not open; its handle, 0 when refused. */
        final synchronized long open() {
            if (handle.id == 0 && !closed) {
                handle.id = NativeAudio.open(spec());
                opened(handle.id);
            }
            return handle.id;
        }

        /** The native channel was opened (static channels add their targets). */
        void opened(long handle) {}

        /** The place, distance or category changed: tells the open native channel. */
        final synchronized void changed() {
            if (handle.id != 0) {
                NativeAudio.update(handle.id, spec());
            }
        }

        /** The open native channel, 0 when none. */
        final long handle() {
            return handle.id;
        }

        /** Sends a frame (Opus, or PCM); the status. */
        final int frame(byte[] data, boolean pcm, boolean queue) {
            long h = open();
            if (h == 0) {
                return SoulCore.STATUS_NOT_FOUND;
            }
            beforeFrame();
            return NativeAudio.frame(h, data, pcm, queue);
        }

        /** Stops what was queued: the native channel closes and opens again with the next frame. */
        final synchronized void stop() {
            handle.run();
        }

        /** The voice chat stopped: no more frames. */
        final void close() {
            closed = true;
            stop();
        }

        @Override
        public void send(byte[] opus) {
            if (opus != null) {
                frame(opus, false, false);
            }
        }

        @Override
        public void send(MicrophonePacket packet) {
            send(packet.getOpusEncodedData());
        }

        @Override
        public void setFilter(Predicate<ServerPlayer> filter) {
            Unsupported.once("AudioChannel.setFilter");
        }

        @Override
        public void flush() {
            if (handle.id != 0) {
                NativeAudio.frame(handle.id, new byte[0], false, false);
            }
        }

        @Override
        public boolean isClosed() {
            return closed;
        }

        @Override
        public UUID getId() {
            return id;
        }

        @Override
        public synchronized String getCategory() {
            return category;
        }

        @Override
        public synchronized void setCategory(String category) {
            this.category = category;
            changed();
        }

        NativeAudio.Spec spec(
                int kind, World world, double x, double y, double z, UUID entity, float distance, boolean whisper) {
            return new NativeAudio.Spec(kind, id, world, x, y, z, entity, distance, whisper, getCategory());
        }
    }

    static final class Locational extends Channel implements LocationalAudioChannel {
        private final World world;
        private Position pos;
        private float distance;

        Locational(UUID id, World world, Position pos, float distance) {
            super(id);
            this.world = world;
            this.pos = pos;
            this.distance = distance;
        }

        @Override
        synchronized NativeAudio.Spec spec() {
            return spec(
                    SoulAudio.AUDIO_CHANNEL_LOCATIONAL,
                    world,
                    pos.getX(),
                    pos.getY(),
                    pos.getZ(),
                    null,
                    distance,
                    false);
        }

        @Override
        public synchronized void updateLocation(Position pos) {
            this.pos = pos;
            changed();
        }

        @Override
        public synchronized Position getLocation() {
            return pos;
        }

        @Override
        public synchronized float getDistance() {
            return distance;
        }

        @Override
        public synchronized void setDistance(float distance) {
            this.distance = distance;
            changed();
        }
    }

    static final class OfEntity extends Channel implements EntityAudioChannel {
        private Entity entity;
        private boolean whispering;
        private float distance;
        /** Where a non-player entity was told to be, and the frames since it was checked. */
        private double x, y, z;

        private int frames;

        OfEntity(UUID id, Entity entity, float distance) {
            super(id);
            this.entity = entity;
            this.distance = distance;
            place();
        }

        private org.bukkit.entity.Entity bukkit() {
            return (org.bukkit.entity.Entity) entity.getEntity();
        }

        private void place() {
            var l = bukkit().getLocation();
            x = l.getX();
            y = l.getY();
            z = l.getZ();
        }

        @Override
        synchronized NativeAudio.Spec spec() {
            return spec(
                    SoulAudio.AUDIO_CHANNEL_ENTITY,
                    bukkit().getWorld(),
                    x,
                    y,
                    z,
                    entity.getUuid(),
                    distance,
                    whispering);
        }

        /** Players are followed by the voice chat; other entities are moved here every 100 ms. */
        @Override
        synchronized void beforeFrame() {
            if (bukkit() instanceof Player || ++frames < 5) {
                return;
            }
            frames = 0;
            var l = bukkit().getLocation();
            double dx = l.getX() - x, dy = l.getY() - y, dz = l.getZ() - z;
            if (dx * dx + dy * dy + dz * dz > 0.0625) {
                place();
                changed();
            }
        }

        @Override
        public synchronized boolean isWhispering() {
            return whispering;
        }

        @Override
        public synchronized void setWhispering(boolean whispering) {
            this.whispering = whispering;
            changed();
        }

        @Override
        public synchronized void updateEntity(Entity entity) {
            this.entity = entity;
            place();
            changed();
        }

        @Override
        public synchronized Entity getEntity() {
            return entity;
        }

        @Override
        public synchronized float getDistance() {
            return distance;
        }

        @Override
        public synchronized void setDistance(float distance) {
            this.distance = distance;
            changed();
        }
    }

    static final class Static extends Channel implements StaticAudioChannel {
        private final Set<UUID> targets = new HashSet<>();
        private boolean bypass;

        Static(UUID id) {
            super(id);
        }

        @Override
        NativeAudio.Spec spec() {
            return spec(SoulAudio.AUDIO_CHANNEL_STATIC, null, 0, 0, 0, null, 0, false);
        }

        @Override
        synchronized void opened(long handle) {
            for (UUID t : targets) {
                NativeAudio.target(handle, t, true);
            }
        }

        private synchronized void target(VoicechatConnection connection, boolean add) {
            if (connection == null) {
                return;
            }
            UUID player = connection.getPlayer().getUuid();
            if (add ? targets.add(player) : targets.remove(player)) {
                long h = handle();
                if (h != 0) {
                    NativeAudio.target(h, player, add);
                }
            }
        }

        @Override
        public void setBypassGroupIsolation(boolean bypass) {
            this.bypass = bypass;
        }

        @Override
        public boolean bypassesGroupIsolation() {
            return bypass;
        }

        @Override
        public void addTarget(VoicechatConnection connection) {
            target(connection, true);
        }

        @Override
        public void removeTarget(VoicechatConnection connection) {
            target(connection, false);
        }

        @Override
        public synchronized void clearTargets() {
            long h = handle();
            for (UUID t : targets) {
                if (h != 0) {
                    NativeAudio.target(h, t, false);
                }
            }
            targets.clear();
        }
    }
}

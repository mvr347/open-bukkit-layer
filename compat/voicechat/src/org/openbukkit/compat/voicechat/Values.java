// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit.compat.voicechat;

import de.maxhenkel.voicechat.api.Group;
import de.maxhenkel.voicechat.api.Position;
import de.maxhenkel.voicechat.api.ServerLevel;
import de.maxhenkel.voicechat.api.ServerPlayer;
import de.maxhenkel.voicechat.api.VoicechatConnection;
import de.maxhenkel.voicechat.api.audio.AudioConverter;
import de.maxhenkel.voicechat.api.config.ConfigAccessor;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.openbukkit.NativeAudio;
import org.openbukkit.abi.SoulAudio;

/** The API's small value types on Bukkit's worlds, entities and players. */
final class Values {
    private Values() {}

    record Pos(double getX, double getY, double getZ) implements Position {}

    record Level(World getServerLevel) implements ServerLevel {}

    /** An entity of the API: a Bukkit entity. */
    static class Ent implements de.maxhenkel.voicechat.api.Entity {
        final Entity entity;

        Ent(Entity entity) {
            this.entity = entity;
        }

        @Override
        public UUID getUuid() {
            return entity.getUniqueId();
        }

        @Override
        public Object getEntity() {
            return entity;
        }

        @Override
        public Position getPosition() {
            var l = entity.getLocation();
            return new Pos(l.getX(), l.getY(), l.getZ());
        }
    }

    /** A player of the API: a Bukkit player. */
    static final class Ply extends Ent implements ServerPlayer {
        Ply(Player player) {
            super(player);
        }

        @Override
        public Object getPlayer() {
            return entity;
        }

        @Override
        public ServerLevel getServerLevel() {
            return new Level(entity.getWorld());
        }
    }

    static Ent entity(Entity e) {
        return e instanceof Player p ? new Ply(p) : new Ent(e);
    }

    /**
     * A player's voice connection as the server's voice chat knows it; groups and changes are the
     * voice chat's own (its commands and the mod's menus).
     */
    record Connection(Player player) implements VoicechatConnection {
        private NativeAudio.State state() {
            return NativeAudio.state(player.getUniqueId());
        }

        private boolean has(int flag) {
            NativeAudio.State s = state();
            return s != null && (s.flags() & flag) != 0;
        }

        @Override
        public Group getGroup() {
            return null;
        }

        @Override
        public boolean isInGroup() {
            NativeAudio.State s = state();
            return s != null && s.group() != null;
        }

        @Override
        public void setGroup(Group group) {
            Unsupported.once("VoicechatConnection.setGroup");
        }

        @Override
        public boolean isConnected() {
            return has(SoulAudio.AUDIO_STATE_CONNECTED);
        }

        @Override
        public void setConnected(boolean connected) {
            Unsupported.once("VoicechatConnection.setConnected");
        }

        @Override
        public boolean isDisabled() {
            return has(SoulAudio.AUDIO_STATE_DISABLED);
        }

        @Override
        public void setDisabled(boolean disabled) {
            Unsupported.once("VoicechatConnection.setDisabled");
        }

        @Override
        public boolean isInstalled() {
            return has(SoulAudio.AUDIO_STATE_HAS_MOD);
        }

        @Override
        public ServerPlayer getPlayer() {
            return new Ply(player);
        }
    }

    /** The connection of an online player, null for others. */
    static Connection connection(UUID player) {
        Player p = Bukkit.getPlayer(player);
        return p != null ? new Connection(p) : null;
    }

    /** The voice chat's settings are its own (soulshale-voice's config): none are read here. */
    static final ConfigAccessor CONFIG = new ConfigAccessor() {
        @Override
        public boolean hasKey(String key) {
            return false;
        }

        @Override
        public String getValue(String key) {
            return null;
        }
    };

    /** 16-bit little-endian PCM; floats hold the samples' values, not scaled. */
    static final AudioConverter CONVERTER = new AudioConverter() {
        @Override
        public short[] bytesToShorts(byte[] bytes) {
            if (bytes.length % 2 != 0) {
                throw new IllegalArgumentException("Input bytes need to be divisible by 2");
            }
            short[] out = new short[bytes.length / 2];
            ByteBuffer.wrap(bytes)
                    .order(ByteOrder.LITTLE_ENDIAN)
                    .asShortBuffer()
                    .get(out);
            return out;
        }

        @Override
        public byte[] shortsToBytes(short[] shorts) {
            ByteBuffer out = ByteBuffer.allocate(shorts.length * 2).order(ByteOrder.LITTLE_ENDIAN);
            for (short s : shorts) {
                out.putShort(s);
            }
            return out.array();
        }

        @Override
        public short[] floatsToShorts(float[] floats) {
            short[] out = new short[floats.length];
            for (int i = 0; i < floats.length; i++) {
                out[i] = (short) Math.max(Math.min(floats[i], 32767f), -32768f);
            }
            return out;
        }

        @Override
        public float[] shortsToFloats(short[] shorts) {
            float[] out = new float[shorts.length];
            for (int i = 0; i < shorts.length; i++) {
                out[i] = shorts[i];
            }
            return out;
        }

        @Override
        public byte[] floatsToBytes(float[] floats) {
            return shortsToBytes(floatsToShorts(floats));
        }

        @Override
        public float[] bytesToFloats(byte[] bytes) {
            return shortsToFloats(bytesToShorts(bytes));
        }
    };
}

// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit.compat.voicechat;

import de.maxhenkel.voicechat.api.Position;
import de.maxhenkel.voicechat.api.packets.EntitySoundPacket;
import de.maxhenkel.voicechat.api.packets.LocationalSoundPacket;
import de.maxhenkel.voicechat.api.packets.MicrophonePacket;
import de.maxhenkel.voicechat.api.packets.StaticSoundPacket;
import java.util.UUID;

/**
 * A frame a player speaks. The server's voice chat tells who speaks and whether it is a whisper,
 * not what is said: reading or changing the audio warns once, and there is none.
 */
record Frame(boolean isWhispering) implements MicrophonePacket {
    @Override
    public byte[] getOpusEncodedData() {
        Unsupported.once("MicrophonePacket.getOpusEncodedData");
        return new byte[0];
    }

    @Override
    public void setOpusEncodedData(byte[] data) {
        Unsupported.once("MicrophonePacket.setOpusEncodedData");
    }

    @Override
    public EntitySoundPacket.Builder<?> entitySoundPacketBuilder() {
        return converted();
    }

    @Override
    public LocationalSoundPacket.Builder<?> locationalSoundPacketBuilder() {
        return converted();
    }

    @Override
    public StaticSoundPacket.Builder<?> staticSoundPacketBuilder() {
        return converted();
    }

    @Override
    public EntitySoundPacket toEntitySoundPacket(UUID entity, boolean whispering) {
        return converted();
    }

    @Override
    public LocationalSoundPacket toLocationalSoundPacket(Position position) {
        return converted();
    }

    @Override
    public StaticSoundPacket toStaticSoundPacket() {
        return converted();
    }

    private static <T> T converted() {
        Unsupported.once("MicrophonePacket's sound packets");
        return null;
    }
}

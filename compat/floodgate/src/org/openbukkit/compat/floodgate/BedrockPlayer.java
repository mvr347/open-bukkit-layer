// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit.compat.floodgate;

import static java.lang.foreign.ValueLayout.JAVA_INT;

import java.lang.foreign.MemorySegment;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.geysermc.floodgate.api.player.FloodgatePlayer;
import org.geysermc.floodgate.api.player.PropertyKey;
import org.geysermc.floodgate.util.DeviceOs;
import org.geysermc.floodgate.util.InputMode;
import org.geysermc.floodgate.util.LinkedPlayer;
import org.geysermc.floodgate.util.UiProfile;
import org.openbukkit.abi.*;
import org.openbukkit.jvm.Native;

/** A player of Soulshale's Bedrock frontend, from what the frontend learnt at the login. */
public final class BedrockPlayer implements FloodgatePlayer {
    private final UUID uuid;
    private final String javaName;
    private final String username;
    private final String xuid;
    private final String version;
    private final String language;
    private final DeviceOs deviceOs;
    private final UiProfile uiProfile;
    private final InputMode inputMode;
    private final Map<String, Object> properties = new ConcurrentHashMap<>();

    private BedrockPlayer(UUID uuid, MemorySegment facts) {
        this.uuid = uuid;
        javaName = text(facts, SoulBedrock.BedrockPlayer.java_name);
        username = text(facts, SoulBedrock.BedrockPlayer.username);
        xuid = text(facts, SoulBedrock.BedrockPlayer.xuid);
        version = text(facts, SoulBedrock.BedrockPlayer.version);
        language = text(facts, SoulBedrock.BedrockPlayer.language);
        deviceOs = DeviceOs.fromId(facts.get(JAVA_INT, SoulBedrock.BedrockPlayer.device_os));
        uiProfile = UiProfile.fromId(facts.get(JAVA_INT, SoulBedrock.BedrockPlayer.ui_profile));
        inputMode = InputMode.fromId(facts.get(JAVA_INT, SoulBedrock.BedrockPlayer.input_mode));
    }

    /** The frontend's facts about a player; null for a Java player or one not online. */
    static BedrockPlayer lookup(UUID uuid) {
        var s = Native.scratch();
        BedrockPlayer[] out = new BedrockPlayer[1];
        int status = Native.forEach(
                sink -> SoulBedrock.player(Native.plugin, s.uuid(uuid), sink),
                facts -> out[0] = new BedrockPlayer(uuid, facts));
        return status == SoulCore.STATUS_OK ? out[0] : null;
    }

    private static String text(MemorySegment rec, long offset) {
        return Native.string(rec.asSlice(offset, SoulCore.Str.SIZE));
    }

    @Override
    public String getJavaUsername() {
        return javaName;
    }

    @Override
    public UUID getJavaUniqueId() {
        return uuid;
    }

    @Override
    public UUID getCorrectUniqueId() {
        return uuid;
    }

    @Override
    public String getCorrectUsername() {
        return javaName;
    }

    @Override
    public String getVersion() {
        return version;
    }

    @Override
    public String getUsername() {
        return username;
    }

    @Override
    public String getXuid() {
        return xuid;
    }

    @Override
    public DeviceOs getDeviceOs() {
        return deviceOs;
    }

    @Override
    public String getLanguageCode() {
        return language;
    }

    @Override
    public UiProfile getUiProfile() {
        return uiProfile;
    }

    @Override
    public InputMode getInputMode() {
        return inputMode;
    }

    @Override
    public boolean isFromProxy() {
        return false;
    }

    @Override
    public LinkedPlayer getLinkedPlayer() {
        return null;
    }

    @Override
    public boolean isLinked() {
        return false;
    }

    @Override
    public boolean hasProperty(PropertyKey key) {
        return properties.containsKey(key.getKey());
    }

    @Override
    public boolean hasProperty(String key) {
        return properties.containsKey(key);
    }

    @Override
    @SuppressWarnings("unchecked")
    public <T> T getProperty(PropertyKey key) {
        return (T) properties.get(key.getKey());
    }

    @Override
    @SuppressWarnings("unchecked")
    public <T> T getProperty(String key) {
        return (T) properties.get(key);
    }

    @Override
    @SuppressWarnings("unchecked")
    public <T> T removeProperty(PropertyKey key) {
        return key.isRemovable() ? (T) properties.remove(key.getKey()) : null;
    }

    @Override
    @SuppressWarnings("unchecked")
    public <T> T removeProperty(String key) {
        return (T) properties.remove(key);
    }

    @Override
    @SuppressWarnings("unchecked")
    public <T> T addProperty(PropertyKey key, Object value) {
        if (properties.containsKey(key.getKey()) && !key.isChangeable()) {
            return null;
        }
        return (T) properties.put(key.getKey(), value);
    }

    @Override
    @SuppressWarnings("unchecked")
    public <T> T addProperty(String key, Object value) {
        return (T) properties.put(key, value);
    }

    @Override
    public String toString() {
        return "FloodgatePlayer[" + username + " as " + javaName + ", " + deviceOs + "]";
    }
}

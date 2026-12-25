// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit.compat.voicechat;

import de.maxhenkel.voicechat.api.Entity;
import de.maxhenkel.voicechat.api.Group;
import de.maxhenkel.voicechat.api.Position;
import de.maxhenkel.voicechat.api.ServerLevel;
import de.maxhenkel.voicechat.api.ServerPlayer;
import de.maxhenkel.voicechat.api.VoicechatConnection;
import de.maxhenkel.voicechat.api.VoicechatPlugin;
import de.maxhenkel.voicechat.api.VoicechatServerApi;
import de.maxhenkel.voicechat.api.VolumeCategory;
import de.maxhenkel.voicechat.api.audio.AudioConverter;
import de.maxhenkel.voicechat.api.audiochannel.AudioChannel;
import de.maxhenkel.voicechat.api.audiochannel.AudioPlayer;
import de.maxhenkel.voicechat.api.audiochannel.EntityAudioChannel;
import de.maxhenkel.voicechat.api.audiochannel.LocationalAudioChannel;
import de.maxhenkel.voicechat.api.audiochannel.StaticAudioChannel;
import de.maxhenkel.voicechat.api.audiolistener.AudioListener;
import de.maxhenkel.voicechat.api.audiolistener.PlayerAudioListener;
import de.maxhenkel.voicechat.api.audiosender.AudioSender;
import de.maxhenkel.voicechat.api.config.ConfigAccessor;
import de.maxhenkel.voicechat.api.mp3.Mp3Decoder;
import de.maxhenkel.voicechat.api.mp3.Mp3Encoder;
import de.maxhenkel.voicechat.api.opus.OpusDecoder;
import de.maxhenkel.voicechat.api.opus.OpusEncoder;
import de.maxhenkel.voicechat.api.opus.OpusEncoderMode;
import de.maxhenkel.voicechat.api.packets.ConvertablePacket;
import de.maxhenkel.voicechat.api.packets.EntitySoundPacket;
import de.maxhenkel.voicechat.api.packets.LocationalSoundPacket;
import de.maxhenkel.voicechat.api.packets.StaticSoundPacket;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.logging.Level;
import javax.sound.sampled.AudioFormat;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.openbukkit.NativeAudio;
import org.openbukkit.abi.SoulCore;

/**
 * Simple Voice Chat's server API on the server's voice chat: channels, audio players, Opus codecs
 * and volume categories go to {@code soulshale.audio}, who connects and speaks comes from its
 * events; players and worlds are Bukkit's. Groups,
 * audio senders and listeners, single sound packets and MP3 have no form there: they warn once
 * and do nothing ({@code null}, {@code false} or empty).
 */
final class Api implements VoicechatServerApi {
    /** The voice chat's distance when it tells none. */
    private static final double DISTANCE = 48;

    private final Events events = new Events(this);
    private final List<VoicechatPlugin> plugins = new ArrayList<>();
    private final Map<String, Category> categories = new ConcurrentHashMap<>();
    /** Open channels, to stop them when the plugin is disabled. */
    private final Map<Channels.Channel, Boolean> channels =
            java.util.Collections.synchronizedMap(new java.util.WeakHashMap<>());

    private boolean started;

    /** Registers an API plugin; once the voice chat runs, it is initialized at once. */
    void register(VoicechatPlugin plugin) {
        boolean now;
        synchronized (this) {
            plugins.add(plugin);
            now = started;
        }
        if (now) {
            initialize(plugin);
            events.fire(new Events.Starting(this), plugin.getPluginId());
            events.fire(new Events.Started(this), plugin.getPluginId());
        }
    }

    private void initialize(VoicechatPlugin plugin) {
        try {
            plugin.initialize(this);
            plugin.registerEvents(events.registration(plugin.getPluginId()));
        } catch (Throwable t) {
            Bukkit.getLogger().log(Level.WARNING, "[voicechat] Plugin " + plugin.getPluginId() + " failed", t);
        }
    }

    /** The server ticks: every plugin registered so far is initialized and the voice chat starts. */
    void start() {
        List<VoicechatPlugin> now;
        synchronized (this) {
            started = true;
            now = List.copyOf(plugins);
        }
        now.forEach(this::initialize);
        events.fire(new Events.Starting(this), null);
        events.fire(new Events.Started(this), null);
    }

    /** The plugin is disabled: channels stop, categories go. */
    void stop() {
        events.fire(new Events.Stopped(this), null);
        synchronized (channels) {
            channels.keySet().forEach(Channels.Channel::close);
            channels.clear();
        }
        categories.keySet().forEach(NativeAudio::removeCategory);
        categories.clear();
    }

    private <T extends Channels.Channel> T track(T channel) {
        channels.put(channel, Boolean.TRUE);
        return channel;
    }

    @Override
    public OpusEncoder createEncoder() {
        return createEncoder(OpusEncoderMode.VOIP);
    }

    @Override
    public OpusEncoder createEncoder(OpusEncoderMode mode) {
        return new Codecs.Encoder(mode == null ? 0 : mode.ordinal());
    }

    @Override
    public OpusDecoder createDecoder() {
        return new Codecs.Decoder();
    }

    @Override
    public Mp3Encoder createMp3Encoder(AudioFormat format, int bitrate, int quality, OutputStream out) {
        Unsupported.once("createMp3Encoder");
        return null;
    }

    @Override
    public Mp3Decoder createMp3Decoder(InputStream in) {
        Unsupported.once("createMp3Decoder");
        return null;
    }

    @Override
    public AudioConverter getAudioConverter() {
        return Values.CONVERTER;
    }

    @Override
    public Entity fromEntity(Object entity) {
        return entity instanceof org.bukkit.entity.Entity e ? Values.entity(e) : null;
    }

    @Override
    public ServerLevel fromServerLevel(Object level) {
        return level instanceof World w ? new Values.Level(w) : null;
    }

    @Override
    public ServerPlayer fromServerPlayer(Object player) {
        return player instanceof Player p ? new Values.Ply(p) : null;
    }

    @Override
    public Position createPosition(double x, double y, double z) {
        return new Values.Pos(x, y, z);
    }

    @Override
    public VolumeCategory.Builder volumeCategoryBuilder() {
        return new Category.Builder();
    }

    @Override
    public double getVoiceChatDistance() {
        return NativeAudio.distance(DISTANCE);
    }

    @Override
    public void sendEntitySoundPacketTo(VoicechatConnection connection, EntitySoundPacket packet) {
        Unsupported.once("sendEntitySoundPacketTo");
    }

    @Override
    public void sendLocationalSoundPacketTo(VoicechatConnection connection, LocationalSoundPacket packet) {
        Unsupported.once("sendLocationalSoundPacketTo");
    }

    @Override
    public void sendStaticSoundPacketTo(VoicechatConnection connection, StaticSoundPacket packet) {
        Unsupported.once("sendStaticSoundPacketTo");
    }

    @Override
    public ConvertablePacket createPacket() {
        Unsupported.once("createPacket");
        return null;
    }

    @Override
    public EntityAudioChannel createEntityAudioChannel(UUID id, Entity entity) {
        if (entity == null || !(entity.getEntity() instanceof org.bukkit.entity.Entity)) {
            return null;
        }
        return track(new Channels.OfEntity(id, entity, (float) getVoiceChatDistance()));
    }

    @Override
    public LocationalAudioChannel createLocationalAudioChannel(UUID id, ServerLevel level, Position pos) {
        if (level == null || !(level.getServerLevel() instanceof World world) || pos == null) {
            return null;
        }
        return track(new Channels.Locational(id, world, pos, (float) getVoiceChatDistance()));
    }

    @Override
    public StaticAudioChannel createStaticAudioChannel(UUID id, ServerLevel level, VoicechatConnection connection) {
        StaticAudioChannel channel = createStaticAudioChannel(id);
        channel.addTarget(connection);
        return channel;
    }

    @Override
    public StaticAudioChannel createStaticAudioChannel(UUID id) {
        return track(new Channels.Static(id));
    }

    @Override
    public AudioPlayer createAudioPlayer(AudioChannel channel, OpusEncoder encoder, Supplier<short[]> audio) {
        if (!(channel instanceof Channels.Channel own)) {
            throw new IllegalArgumentException("Not a channel of this voice chat");
        }
        return new Playback(own, encoder, audio);
    }

    @Override
    public AudioPlayer createAudioPlayer(AudioChannel channel, OpusEncoder encoder, short[] audio) {
        return createAudioPlayer(channel, encoder, Playback.of(audio));
    }

    @Override
    public AudioSender createAudioSender(VoicechatConnection connection) {
        Unsupported.once("createAudioSender");
        return null;
    }

    @Override
    public boolean registerAudioSender(AudioSender sender) {
        Unsupported.once("registerAudioSender");
        return false;
    }

    @Override
    public boolean unregisterAudioSender(AudioSender sender) {
        return false;
    }

    @Override
    public PlayerAudioListener.Builder playerAudioListenerBuilder() {
        Unsupported.once("playerAudioListenerBuilder");
        return null;
    }

    @Override
    public boolean registerAudioListener(AudioListener listener) {
        Unsupported.once("registerAudioListener");
        return false;
    }

    @Override
    public boolean unregisterAudioListener(AudioListener listener) {
        return false;
    }

    @Override
    public boolean unregisterAudioListener(UUID id) {
        return false;
    }

    @Override
    public VoicechatConnection getConnectionOf(UUID player) {
        return Values.connection(player);
    }

    @Override
    public Group createGroup(String name, String password) {
        return createGroup(name, password, false);
    }

    @Override
    public Group createGroup(String name, String password, boolean persistent) {
        Unsupported.once("createGroup");
        return null;
    }

    @Override
    public Group.Builder groupBuilder() {
        Unsupported.once("groupBuilder");
        return null;
    }

    @Override
    public boolean removeGroup(UUID id) {
        return false;
    }

    @Override
    public Group getGroup(UUID id) {
        return null;
    }

    @Override
    public Collection<Group> getGroups() {
        return List.of();
    }

    @Override
    public UUID getSecret(UUID player) {
        return null;
    }

    @Override
    public Collection<ServerPlayer> getPlayersInRange(
            ServerLevel level, Position pos, double range, Predicate<ServerPlayer> filter) {
        if (level == null || !(level.getServerLevel() instanceof World world) || pos == null) {
            return List.of();
        }
        List<ServerPlayer> out = new ArrayList<>();
        for (Player p : world.getPlayers()) {
            var l = p.getLocation();
            double dx = l.getX() - pos.getX(), dy = l.getY() - pos.getY(), dz = l.getZ() - pos.getZ();
            if (dx * dx + dy * dy + dz * dz <= range * range) {
                ServerPlayer player = new Values.Ply(p);
                if (filter == null || filter.test(player)) {
                    out.add(player);
                }
            }
        }
        return out;
    }

    @Override
    public double getBroadcastRange() {
        return -1;
    }

    @Override
    public void registerVolumeCategory(VolumeCategory category) {
        Category own = category instanceof Category c
                ? c
                : new Category(
                        category.getId(),
                        category.getName(),
                        category.getNameTranslationKey(),
                        category.getDescription(),
                        category.getDescriptionTranslationKey(),
                        category.getIcon());
        int status = NativeAudio.category(own.getId(), own.getName(), own.getDescription(), own.pixels());
        if (status == SoulCore.STATUS_OK) {
            categories.put(own.getId(), own);
        } else {
            Bukkit.getLogger()
                    .warning("[voicechat] Volume category " + own.getId() + " refused (status " + status
                            + "): ids are 1 to 16 of a-z and _");
        }
    }

    @Override
    public void unregisterVolumeCategory(String id) {
        if (categories.remove(id) != null) {
            NativeAudio.removeCategory(id);
        }
    }

    @Override
    public Collection<VolumeCategory> getVolumeCategories() {
        return List.copyOf(categories.values());
    }

    @Override
    public ConfigAccessor getServerConfig() {
        return Values.CONFIG;
    }
}

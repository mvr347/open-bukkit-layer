// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit.compat.voicechat;

import de.maxhenkel.voicechat.api.VoicechatConnection;
import de.maxhenkel.voicechat.api.VoicechatServerApi;
import de.maxhenkel.voicechat.api.VoicechatSocket;
import de.maxhenkel.voicechat.api.events.Event;
import de.maxhenkel.voicechat.api.events.EventRegistration;
import de.maxhenkel.voicechat.api.events.MicrophonePacketEvent;
import de.maxhenkel.voicechat.api.events.PlayerConnectedEvent;
import de.maxhenkel.voicechat.api.events.PlayerDisconnectedEvent;
import de.maxhenkel.voicechat.api.events.VoicechatServerStartedEvent;
import de.maxhenkel.voicechat.api.events.VoicechatServerStartingEvent;
import de.maxhenkel.voicechat.api.events.VoicechatServerStoppedEvent;
import de.maxhenkel.voicechat.api.packets.MicrophonePacket;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.logging.Level;
import org.bukkit.Bukkit;
import org.openbukkit.NativeAudio;
import org.openbukkit.abi.SoulEvents;

/**
 * The events of the API's plugins: the voice chat starting, started and stopped, players who
 * connect, disconnect and speak (cancelling {@code MicrophonePacketEvent} mutes them). Handlers
 * run by priority, highest first; registering for any other event warns that it does not come.
 */
final class Events {
    private record Handler(String plugin, Class<?> type, Consumer<Event> consumer, int priority) {}

    private final List<Handler> handlers = new ArrayList<>();
    private final VoicechatServerApi api;

    Events(VoicechatServerApi api) {
        this.api = api;
    }

    /** The registration of one API plugin. */
    EventRegistration registration(String plugin) {
        return new EventRegistration() {
            @Override
            @SuppressWarnings("unchecked")
            public <T extends Event> void registerEvent(Class<T> type, Consumer<T> consumer, int priority) {
                synchronized (Events.this) {
                    handlers.add(new Handler(plugin, type, (Consumer<Event>) consumer, priority));
                }
                if (!delivers(type)) {
                    Unsupported.once("The event " + type.getSimpleName() + " (plugin " + plugin + ")");
                }
            }
        };
    }

    /** Whether handlers of {@code type} get events; listens to the server's voice chat for them. */
    private boolean delivers(Class<?> type) {
        boolean any = type.isAssignableFrom(Starting.class)
                || type.isAssignableFrom(Started.class)
                || type.isAssignableFrom(Stopped.class);
        if (type.isAssignableFrom(Microphone.class)) {
            any |= NativeAudio.onVoice(SoulEvents.EVENT_VOICE_SPEAK, (player, whispering) -> {
                VoicechatConnection sender = Values.connection(player);
                return sender != null && fire(new Microphone(api, sender, whispering), null);
            });
        }
        if (type.isAssignableFrom(Connected.class)) {
            any |= NativeAudio.onVoice(SoulEvents.EVENT_VOICE_CONNECTED, (player, whispering) -> {
                VoicechatConnection connection = Values.connection(player);
                return connection != null && fire(new Connected(api, connection), null);
            });
        }
        if (type.isAssignableFrom(Disconnected.class)) {
            any |= NativeAudio.onVoice(
                    SoulEvents.EVENT_VOICE_DISCONNECTED,
                    (player, whispering) -> fire(new Disconnected(api, player), null));
        }
        return any;
    }

    /** Fires {@code event} to the handlers of {@code plugin} (null: all); true when it was cancelled. */
    boolean fire(Event event, String plugin) {
        List<Handler> matching;
        synchronized (this) {
            matching = handlers.stream()
                    .filter(h -> (plugin == null || h.plugin.equals(plugin)) && h.type.isInstance(event))
                    .sorted(Comparator.comparingInt(Handler::priority).reversed())
                    .toList();
        }
        for (Handler h : matching) {
            try {
                h.consumer.accept(event);
            } catch (Throwable t) {
                Bukkit.getLogger()
                        .log(Level.WARNING, "[voicechat] Event " + event + " of plugin " + h.plugin + " failed", t);
            }
        }
        return event.isCancelled();
    }

    /** An event that cannot be cancelled. */
    private abstract static class Plain implements Event {
        private final VoicechatServerApi api;

        Plain(VoicechatServerApi api) {
            this.api = api;
        }

        public VoicechatServerApi getVoicechat() {
            return api;
        }

        @Override
        public boolean isCancellable() {
            return false;
        }

        @Override
        public boolean cancel() {
            return false;
        }

        @Override
        public boolean isCancelled() {
            return false;
        }
    }

    static final class Starting extends Plain implements VoicechatServerStartingEvent {
        Starting(VoicechatServerApi api) {
            super(api);
        }

        @Override
        public void setSocketImplementation(VoicechatSocket socket) {
            Unsupported.once("VoicechatServerStartingEvent.setSocketImplementation");
        }

        @Override
        public VoicechatSocket getSocketImplementation() {
            return null;
        }
    }

    static final class Started extends Plain implements VoicechatServerStartedEvent {
        Started(VoicechatServerApi api) {
            super(api);
        }
    }

    static final class Connected extends Plain implements PlayerConnectedEvent {
        private final VoicechatConnection connection;

        Connected(VoicechatServerApi api, VoicechatConnection connection) {
            super(api);
            this.connection = connection;
        }

        @Override
        public VoicechatConnection getConnection() {
            return connection;
        }
    }

    static final class Disconnected extends Plain implements PlayerDisconnectedEvent {
        private final UUID player;

        Disconnected(VoicechatServerApi api, UUID player) {
            super(api);
            this.player = player;
        }

        @Override
        public UUID getPlayerUuid() {
            return player;
        }
    }

    /** A frame a player speaks; cancelled, nobody hears it. */
    static final class Microphone extends Plain implements MicrophonePacketEvent {
        private final VoicechatConnection sender;
        private final MicrophonePacket packet;
        private boolean cancelled;

        Microphone(VoicechatServerApi api, VoicechatConnection sender, boolean whispering) {
            super(api);
            this.sender = sender;
            this.packet = new Frame(whispering);
        }

        @Override
        public MicrophonePacket getPacket() {
            return packet;
        }

        @Override
        public VoicechatConnection getSenderConnection() {
            return sender;
        }

        /** None: the frame has not been sent to anyone yet. */
        @Override
        public VoicechatConnection getReceiverConnection() {
            return null;
        }

        @Override
        public boolean isCancellable() {
            return true;
        }

        @Override
        public boolean cancel() {
            cancelled = true;
            return true;
        }

        @Override
        public boolean isCancelled() {
            return cancelled;
        }
    }

    static final class Stopped extends Plain implements VoicechatServerStoppedEvent {
        Stopped(VoicechatServerApi api) {
            super(api);
        }
    }
}

// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import net.kyori.adventure.bossbar.BossBar;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.boss.BarColor;
import org.bukkit.boss.BarFlag;
import org.bukkit.boss.BarStyle;
import org.bukkit.entity.Player;

/**
 * Boss bars the server does not know: Adventure's boss bars shown to players ({@code
 * Audience.showBossBar}) and Bukkit's boss bars without a key ({@code Server.createBossBar(title,
 * ...)}). With {@code soulshale.client} the host keeps each bar per viewer (also over a
 * reconfiguration); otherwise each is sent to its viewers as Vanilla's boss event packets. Changes
 * reach the viewers as they happen.
 */
final class VBossBars {
    private VBossBars() {}

    /** Vanilla's boss event operations. */
    static final int ADD = 0;

    static final int REMOVE = 1;
    static final int PROGRESS = 2;
    static final int NAME = 3;
    static final int STYLE = 4;
    static final int PROPERTIES = 5;

    /** What a boss bar shows: Adventure's and Bukkit's bars are both written as this. */
    record Look(Component name, float progress, int color, int overlay, int flags) {}

    static ClientPackets.Packet packet(UUID id, int op, Look look) {
        return ClientPackets.of("minecraft:boss_event", fields(id, op, look));
    }

    /** The fields of a boss event packet. */
    static ClientPackets.Buf fields(UUID id, int op, Look look) {
        ClientPackets.Buf b = new ClientPackets.Buf().uuid(id).varInt(op);
        switch (op) {
            case ADD ->
                b.component(look.name)
                        .f32(look.progress)
                        .varInt(look.color)
                        .varInt(look.overlay)
                        .u8(look.flags);
            case PROGRESS -> b.f32(look.progress);
            case NAME -> b.component(look.name);
            case STYLE -> b.varInt(look.color).varInt(look.overlay);
            case PROPERTIES -> b.u8(look.flags);
            default -> {
                // REMOVE has no fields.
            }
        }
        return b;
    }

    // ----- Adventure's boss bars

    /** A bar shown to players: its id on the clients and who sees it. */
    private static final class Shown implements BossBar.Listener {
        final UUID id = UUID.randomUUID();
        final Set<UUID> viewers = ConcurrentHashMap.newKeySet();
        final BossBar bar;
        /** The host's bar ({@code soulshale.client}), 0 without it. */
        final long handle;

        Shown(BossBar bar) {
            this.bar = bar;
            this.handle = ClientApi.on() ? ClientApi.barCreate(this, look()) : 0;
        }

        Look look() {
            int flags = 0;
            for (BossBar.Flag f : bar.flags()) {
                flags |= switch (f) {
                    case DARKEN_SCREEN -> 1;
                    case PLAY_BOSS_MUSIC -> 2;
                    case CREATE_WORLD_FOG -> 4;
                };
            }
            return new Look(
                    bar.name(),
                    bar.progress(),
                    bar.color().ordinal(),
                    bar.overlay().ordinal(),
                    flags);
        }

        void send(int op) {
            if (handle != 0) {
                ClientApi.barSet(handle, look());
                return;
            }
            if (viewers.isEmpty()) {
                return;
            }
            ClientPackets.Packet p = packet(id, op, look());
            for (UUID v : viewers) {
                if (!ClientPackets.send(v, p)) {
                    viewers.remove(v);
                }
            }
        }

        @Override
        public void bossBarNameChanged(BossBar bar, Component oldName, Component newName) {
            send(NAME);
        }

        @Override
        public void bossBarProgressChanged(BossBar bar, float oldProgress, float newProgress) {
            send(PROGRESS);
        }

        @Override
        public void bossBarColorChanged(BossBar bar, BossBar.Color oldColor, BossBar.Color newColor) {
            send(STYLE);
        }

        @Override
        public void bossBarOverlayChanged(BossBar bar, BossBar.Overlay oldOverlay, BossBar.Overlay newOverlay) {
            send(STYLE);
        }

        @Override
        public void bossBarFlagsChanged(BossBar bar, Set<BossBar.Flag> flagsAdded, Set<BossBar.Flag> flagsRemoved) {
            send(PROPERTIES);
        }
    }

    private static final Map<BossBar, Shown> SHOWN = new ConcurrentHashMap<>();

    /** Shows a bar to a player ({@code Audience.showBossBar}); nothing when the player sees it already. */
    static void show(UUID player, BossBar bar) {
        Shown s = SHOWN.computeIfAbsent(bar, b -> {
            Shown n = new Shown(b);
            b.addListener(n);
            return n;
        });
        if (s.viewers.add(player)) {
            if (s.handle != 0) {
                ClientApi.barShow(s.handle, List.of(player), true);
            } else {
                ClientPackets.send(player, packet(s.id, ADD, s.look()));
            }
        }
    }

    /** Hides a bar from a player ({@code Audience.hideBossBar}). */
    static void hide(UUID player, BossBar bar) {
        Shown s = SHOWN.get(bar);
        if (s == null || !s.viewers.remove(player)) {
            return;
        }
        if (s.handle != 0) {
            ClientApi.barShow(s.handle, List.of(player), false);
        } else {
            ClientPackets.send(player, packet(s.id, REMOVE, null));
        }
        if (s.viewers.isEmpty()) {
            SHOWN.remove(bar, s);
            bar.removeListener(s);
        }
    }

    /**
     * Forgets a player who left: their next connection sees no bar, so the next {@code
     * showBossBar} or {@code addPlayer} has to send it again.
     */
    static void left(UUID player) {
        for (Shown s : SHOWN.values()) {
            if (s.viewers.remove(player) && s.viewers.isEmpty()) {
                SHOWN.remove(s.bar, s);
                s.bar.removeListener(s);
            }
        }
        synchronized (PLUGIN_BARS) {
            for (PluginBar bar : PLUGIN_BARS) {
                bar.players.remove(player);
            }
        }
    }

    /** The bars a player sees ({@code BossBarViewer.activeBossBars}). */
    static List<BossBar> shownTo(UUID player) {
        List<BossBar> out = new ArrayList<>();
        for (Shown s : SHOWN.values()) {
            if (s.viewers.contains(player)) {
                out.add(s.bar);
            }
        }
        return out;
    }

    // ----- Bukkit's boss bars without a key

    /** The plugins' bars still in use, to drop players who leave. */
    private static final Set<PluginBar> PLUGIN_BARS =
            Collections.synchronizedSet(Collections.newSetFromMap(new java.util.WeakHashMap<>()));

    /** A boss bar a plugin made and shows to the players it adds ({@code Server.createBossBar}). */
    static final class PluginBar implements org.bukkit.boss.BossBar {
        private final UUID id = UUID.randomUUID();
        private final Set<UUID> players = Collections.synchronizedSet(new LinkedHashSet<>());
        private final Set<BarFlag> flags = Collections.synchronizedSet(EnumSet.noneOf(BarFlag.class));
        private volatile String title;
        private volatile BarColor color;
        private volatile BarStyle style;
        private volatile double progress = 1;
        private volatile boolean visible = true;
        /** The host's bar ({@code soulshale.client}), 0 without it. */
        private final long handle;

        PluginBar(String title, BarColor color, BarStyle style, BarFlag... flags) {
            this.title = title == null ? "" : title;
            this.color = java.util.Objects.requireNonNull(color, "color");
            this.style = VEntityKinds.notNull(style, "Style");
            this.flags.addAll(List.of(flags));
            this.handle = ClientApi.on() ? ClientApi.barCreate(this, look()) : 0;
            PLUGIN_BARS.add(this);
        }

        /** Shows the bar to players or takes it from them. */
        private void show(java.util.Collection<UUID> to, boolean shown) {
            if (handle != 0) {
                ClientApi.barShow(handle, to, shown);
                return;
            }
            ClientPackets.Packet p = packet(id, shown ? ADD : REMOVE, look());
            for (UUID v : to) {
                ClientPackets.send(v, p);
            }
        }

        Look look() {
            int f = 0;
            synchronized (flags) {
                for (BarFlag flag : flags) {
                    f |= switch (flag) {
                        case DARKEN_SKY -> 1;
                        case PLAY_BOSS_MUSIC -> 2;
                        case CREATE_FOG -> 4;
                    };
                }
            }
            return new Look(Texts.legacy(title), (float) progress, color.ordinal(), style.ordinal(), f);
        }

        private void send(int op) {
            if (handle != 0) {
                ClientApi.barSet(handle, look());
                return;
            }
            if (!visible || players.isEmpty()) {
                return;
            }
            ClientPackets.Packet p = packet(id, op, look());
            for (UUID v : List.copyOf(players)) {
                ClientPackets.send(v, p);
            }
        }

        @Override
        public String getTitle() {
            return title;
        }

        @Override
        public void setTitle(String title) {
            this.title = title == null ? "" : title;
            send(NAME);
        }

        @Override
        public BarColor getColor() {
            return color;
        }

        @Override
        public void setColor(BarColor color) {
            this.color = VEntityKinds.notNull(color, "Color");
            send(STYLE);
        }

        @Override
        public BarStyle getStyle() {
            return style;
        }

        @Override
        public void setStyle(BarStyle style) {
            this.style = VEntityKinds.notNull(style, "Style");
            send(STYLE);
        }

        @Override
        public void removeFlag(BarFlag flag) {
            if (flags.remove(flag)) {
                send(PROPERTIES);
            }
        }

        @Override
        public void addFlag(BarFlag flag) {
            if (flag != null && flags.add(flag)) {
                send(PROPERTIES);
            }
        }

        @Override
        public boolean hasFlag(BarFlag flag) {
            return flags.contains(flag);
        }

        @Override
        public void setProgress(double progress) {
            if (!(progress >= 0 && progress <= 1)) {
                throw new IllegalArgumentException("Progress must be between 0.0 and 1.0 (" + progress + ")");
            }
            this.progress = progress;
            send(PROGRESS);
        }

        @Override
        public double getProgress() {
            return progress;
        }

        @Override
        public void addPlayer(Player player) {
            VEntityKinds.notNull(player, "Player");
            if (players.add(player.getUniqueId()) && visible) {
                show(List.of(player.getUniqueId()), true);
            }
        }

        @Override
        public void removePlayer(Player player) {
            VEntityKinds.notNull(player, "Player");
            if (players.remove(player.getUniqueId()) && visible) {
                show(List.of(player.getUniqueId()), false);
            }
        }

        @Override
        public void removeAll() {
            List<UUID> all = List.copyOf(players);
            players.removeAll(all);
            if (visible) {
                show(all, false);
            }
        }

        /** The players it is shown to that are online. */
        @Override
        public List<Player> getPlayers() {
            List<Player> out = new ArrayList<>();
            for (UUID v : List.copyOf(players)) {
                Player p = Bukkit.getPlayer(v);
                if (p != null) {
                    out.add(p);
                }
            }
            return out;
        }

        @Override
        public void setVisible(boolean visible) {
            if (this.visible == visible) {
                return;
            }
            this.visible = visible;
            show(List.copyOf(players), visible);
        }

        @Override
        public boolean isVisible() {
            return visible;
        }

        @Override
        @Deprecated
        public void show() {
            setVisible(true);
        }

        @Override
        @Deprecated
        public void hide() {
            setVisible(false);
        }
    }
}

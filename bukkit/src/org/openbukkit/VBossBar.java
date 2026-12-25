// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;

import java.lang.foreign.MemorySegment;
import java.lang.invoke.MethodHandle;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import net.kyori.adventure.text.serializer.gson.GsonComponentSerializer;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.NamespacedKey;
import org.bukkit.boss.BarColor;
import org.bukkit.boss.BarFlag;
import org.bukkit.boss.BarStyle;
import org.bukkit.boss.KeyedBossBar;
import org.bukkit.entity.Player;
import org.openbukkit.abi.*;
import org.openbukkit.jvm.Native;

/**
 * A custom boss bar of the server ({@code /bossbar}) by key: a live view of Soulshale's boss bar,
 * as CraftBukkit's keyed boss bars are. The progress is the value over the maximum. Flags are kept
 * here only (Vanilla's custom boss bars have none) and do not reach the clients.
 */
public abstract class VBossBar implements KeyedBossBar {
    private static final MethodHandle NEW = Impl.constructor(VBossBar.class, NamespacedKey.class);
    private static final Map<NamespacedKey, Set<BarFlag>> FLAGS = new ConcurrentHashMap<>();
    private final NamespacedKey key;

    protected VBossBar(NamespacedKey key) {
        this.key = key;
    }

    private static KeyedBossBar create(NamespacedKey key) {
        try {
            return (VBossBar) NEW.invokeExact(key);
        } catch (Throwable t) {
            throw Native.rethrow(t);
        }
    }

    /** The boss bars of the server ({@code Server.getBossBars}). */
    static Iterator<KeyedBossBar> all() {
        Native.scratch();
        List<String> keys = Ctx.strings(sink -> SoulBossBars.list(Native.plugin, sink), "list boss bars");
        List<KeyedBossBar> bars = new ArrayList<>();
        for (String name : keys) {
            NamespacedKey k = NamespacedKey.fromString(name);
            if (k != null) {
                bars.add(create(k));
            }
        }
        return bars.iterator();
    }

    /** A boss bar by key; null when there is none ({@code Server.getBossBar}). */
    static KeyedBossBar get(NamespacedKey key) {
        return info(key) == null ? null : create(key);
    }

    /** Creates a boss bar ({@code Server.createBossBar}). */
    static KeyedBossBar create(NamespacedKey key, String title, BarColor color, BarStyle style, BarFlag... flags) {
        var s = Native.scratch();
        int st = SoulBossBars.create(
                Native.plugin,
                s.str(key.toString()),
                s.text(Texts.legacyJson(title == null ? "" : title), SoulCore.TEXT_FORMAT_JSON));
        if (st == SoulCore.STATUS_INVALID_ARGUMENT) {
            throw new IllegalArgumentException("Boss bar " + key + " already exists");
        }
        Ctx.check(st, "create boss bar");
        Set<BarFlag> set = java.util.Collections.synchronizedSet(EnumSet.noneOf(BarFlag.class));
        set.addAll(List.of(flags));
        FLAGS.put(key, set);
        VBossBar bar = (VBossBar) create(key);
        bar.setColor(color);
        bar.setStyle(style);
        return bar;
    }

    /** Removes a boss bar ({@code Server.removeBossBar}); false when there is none. */
    static boolean remove(NamespacedKey key) {
        var s = Native.scratch();
        boolean removed = Ctx.found(SoulBossBars.remove(Native.plugin, s.str(key.toString())), "remove boss bar");
        FLAGS.remove(key);
        return removed;
    }

    /** A boss bar's name (JSON text), state and players, as the server reports them. */
    private record Info(String name, int value, int max, int color, int style, boolean visible, List<UUID> players) {}

    private static Info info(NamespacedKey key) {
        var s = Native.scratch();
        Info[] out = new Info[1];
        int status = Native.forEach(sink -> SoulBossBars.info(Native.plugin, s.str(key.toString()), sink), rec -> {
            long state = SoulBossBars.BossBarInfo.state;
            MemorySegment items = rec.asSlice(SoulBossBars.BossBarInfo.players, SoulCore.Items.SIZE);
            long n = items.get(JAVA_LONG, SoulCore.Items.len);
            MemorySegment data = n == 0
                    ? MemorySegment.NULL
                    : items.get(ADDRESS, SoulCore.Items.ptr).reinterpret(n * SoulCore.Uuid.SIZE);
            List<UUID> players = new ArrayList<>((int) n);
            for (long i = 0; i < n; i++) {
                players.add(Native.uuid(data.asSlice(i * SoulCore.Uuid.SIZE, SoulCore.Uuid.SIZE)));
            }
            out[0] = new Info(
                    Native.string(rec.asSlice(SoulBossBars.BossBarInfo.name, SoulCore.Str.SIZE)),
                    rec.get(JAVA_INT, state + SoulBossBars.BossBarState.value),
                    rec.get(JAVA_INT, state + SoulBossBars.BossBarState.max),
                    rec.get(JAVA_INT, state + SoulBossBars.BossBarState.color),
                    rec.get(JAVA_INT, state + SoulBossBars.BossBarState.style),
                    rec.get(JAVA_INT, state + SoulBossBars.BossBarState.visible) != 0,
                    players);
        });
        return Ctx.found(status, "boss bar lookup") ? out[0] : null;
    }

    private Info info() {
        Info o = info(key);
        if (o == null) {
            throw new IllegalStateException("Boss bar " + key + " was removed");
        }
        return o;
    }

    /** Changes the state: {@code change} gets the current {@code BossBarState} record to edit. */
    private void set(java.util.function.Consumer<MemorySegment> change) {
        var s = Native.scratch();
        MemorySegment state = s.alloc(SoulBossBars.BossBarState.SIZE);
        state.set(JAVA_INT, SoulBossBars.BossBarState.size, (int) SoulBossBars.BossBarState.SIZE);
        Ctx.check(SoulBossBars.get(Native.plugin, s.str(key.toString()), state), "boss bar state");
        change.accept(state);
        Ctx.check(SoulBossBars.set(Native.plugin, s.str(key.toString()), state), "boss bar set");
    }

    private void player(UUID player, boolean show) {
        var s = Native.scratch();
        Ctx.check(
                SoulBossBars.show(Native.plugin, s.str(key.toString()), s.uuid(player), show ? 1 : 0), "boss bar show");
    }

    @Override
    public NamespacedKey getKey() {
        return key;
    }

    @Override
    public String getTitle() {
        return LegacyComponentSerializer.legacySection()
                .serialize(GsonComponentSerializer.gson().deserialize(info().name()));
    }

    @Override
    public void setTitle(String title) {
        var s = Native.scratch();
        Ctx.check(
                SoulBossBars.set_name(
                        Native.plugin,
                        s.str(key.toString()),
                        s.text(Texts.legacyJson(title == null ? "" : title), SoulCore.TEXT_FORMAT_JSON)),
                "boss bar set_name");
    }

    @Override
    public BarColor getColor() {
        return BarColor.values()[info().color()];
    }

    @Override
    public void setColor(BarColor color) {
        set(state -> state.set(JAVA_INT, SoulBossBars.BossBarState.color, color.ordinal()));
    }

    @Override
    public BarStyle getStyle() {
        return BarStyle.values()[info().style()];
    }

    @Override
    public void setStyle(BarStyle style) {
        set(state -> state.set(JAVA_INT, SoulBossBars.BossBarState.style, style.ordinal()));
    }

    private Set<BarFlag> flags() {
        return FLAGS.computeIfAbsent(key, k -> java.util.Collections.synchronizedSet(EnumSet.noneOf(BarFlag.class)));
    }

    @Override
    public void addFlag(BarFlag flag) {
        flags().add(flag);
    }

    @Override
    public void removeFlag(BarFlag flag) {
        flags().remove(flag);
    }

    @Override
    public boolean hasFlag(BarFlag flag) {
        return flags().contains(flag);
    }

    @Override
    public double getProgress() {
        Info o = info();
        return (double) o.value() / Math.max(1, o.max());
    }

    @Override
    public void setProgress(double progress) {
        if (progress < 0.0 || progress > 1.0) {
            throw new IllegalArgumentException("Progress must be between 0.0 and 1.0 (" + progress + ")");
        }
        set(state -> state.set(JAVA_INT, SoulBossBars.BossBarState.value, (int)
                Math.round(progress * Math.max(1, state.get(JAVA_INT, SoulBossBars.BossBarState.max)))));
    }

    @Override
    public void addPlayer(Player player) {
        player(player.getUniqueId(), true);
    }

    @Override
    public void removePlayer(Player player) {
        player(player.getUniqueId(), false);
    }

    private List<UUID> shown() {
        return info().players();
    }

    @Override
    public void removeAll() {
        for (UUID id : shown()) {
            player(id, false);
        }
    }

    @Override
    public List<Player> getPlayers() {
        List<Player> out = new ArrayList<>();
        for (UUID id : shown()) {
            Player p = Bukkit.getPlayer(id);
            if (p != null) {
                out.add(p);
            }
        }
        return out;
    }

    @Override
    public boolean isVisible() {
        return info().visible();
    }

    @Override
    public void setVisible(boolean visible) {
        set(state -> state.set(JAVA_INT, SoulBossBars.BossBarState.visible, visible ? 1 : 0));
    }

    @Override
    @SuppressWarnings("deprecation")
    public void show() {
        setVisible(true);
    }

    @Override
    @SuppressWarnings("deprecation")
    public void hide() {
        setVisible(false);
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof VBossBar b && b.key.equals(key);
    }

    @Override
    public int hashCode() {
        return key.hashCode();
    }
}

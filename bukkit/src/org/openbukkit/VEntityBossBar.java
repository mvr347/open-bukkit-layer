// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_FLOAT;
import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;

import java.lang.foreign.MemorySegment;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import net.kyori.adventure.text.serializer.gson.GsonComponentSerializer;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.boss.BarColor;
import org.bukkit.boss.BarFlag;
import org.bukkit.boss.BarStyle;
import org.bukkit.boss.BossBar;
import org.bukkit.entity.Player;
import org.openbukkit.abi.SoulBossBars;
import org.openbukkit.abi.SoulCore;
import org.openbukkit.jvm.Native;

/**
 * The boss bar of an entity ({@code Boss.getBossBar}): a wither's, or the ender dragon's fight's,
 * read and changed on the server through {@code soulshale.bossbars} 1.1. The game keeps changing
 * it as Vanilla does: the progress follows the boss's health, the players those near it.
 */
final class VEntityBossBar implements BossBar {
    private final UUID entity;

    private VEntityBossBar(UUID entity) {
        this.entity = entity;
    }

    /** The entity's boss bar; null when it has none (an ender dragon outside a fight). */
    static BossBar of(UUID entity) {
        return info(entity) == null ? null : new VEntityBossBar(entity);
    }

    private record Info(
            String name, float progress, int color, int style, int flags, boolean visible, List<UUID> players) {}

    private static Info info(UUID entity) {
        var s = Native.scratch();
        Info[] out = new Info[1];
        int status = Native.forEach(sink -> SoulBossBars.entity_bar(Ctx.current(), s.uuid(entity), sink), rec -> {
            long state = SoulBossBars.EntityBarInfo.state;
            MemorySegment items = rec.asSlice(SoulBossBars.EntityBarInfo.players, SoulCore.Items.SIZE);
            long n = items.get(JAVA_LONG, SoulCore.Items.len);
            MemorySegment data = n == 0
                    ? MemorySegment.NULL
                    : items.get(ADDRESS, SoulCore.Items.ptr).reinterpret(n * SoulCore.Uuid.SIZE);
            List<UUID> players = new ArrayList<>((int) n);
            for (long i = 0; i < n; i++) {
                players.add(Native.uuid(data.asSlice(i * SoulCore.Uuid.SIZE, SoulCore.Uuid.SIZE)));
            }
            out[0] = new Info(
                    Native.string(rec.asSlice(SoulBossBars.EntityBarInfo.name, SoulCore.Str.SIZE)),
                    rec.get(JAVA_FLOAT, state + SoulBossBars.EntityBarState.progress),
                    rec.get(JAVA_INT, state + SoulBossBars.EntityBarState.color),
                    rec.get(JAVA_INT, state + SoulBossBars.EntityBarState.style),
                    rec.get(JAVA_INT, state + SoulBossBars.EntityBarState.flags),
                    rec.get(JAVA_INT, state + SoulBossBars.EntityBarState.visible) != 0,
                    players);
        });
        if (status == SoulCore.STATUS_NOT_FOUND) {
            return null;
        }
        Ctx.check(status, "Boss.getBossBar");
        return out[0];
    }

    private Info info() {
        Info o = info(entity);
        if (o == null) {
            throw new IllegalStateException("The boss bar's entity is gone");
        }
        return o;
    }

    /** Changes the state: {@code change} gets the current {@code EntityBarState} record to edit. */
    private void set(java.util.function.Consumer<MemorySegment> change) {
        Info o = info();
        var s = Native.scratch();
        MemorySegment state = s.alloc(SoulBossBars.EntityBarState.SIZE);
        state.set(JAVA_INT, SoulBossBars.EntityBarState.size, (int) SoulBossBars.EntityBarState.SIZE);
        state.set(JAVA_FLOAT, SoulBossBars.EntityBarState.progress, o.progress());
        state.set(JAVA_INT, SoulBossBars.EntityBarState.color, o.color());
        state.set(JAVA_INT, SoulBossBars.EntityBarState.style, o.style());
        state.set(JAVA_INT, SoulBossBars.EntityBarState.flags, o.flags());
        state.set(JAVA_INT, SoulBossBars.EntityBarState.visible, o.visible() ? 1 : 0);
        change.accept(state);
        Ctx.check(SoulBossBars.set_entity_bar(Ctx.current(), s.uuid(entity), state), "BossBar");
    }

    private static int bit(BarFlag flag) {
        return switch (flag) {
            case DARKEN_SKY -> SoulBossBars.BOSSBAR_FLAG_DARKEN_SCREEN;
            case PLAY_BOSS_MUSIC -> SoulBossBars.BOSSBAR_FLAG_PLAY_MUSIC;
            case CREATE_FOG -> SoulBossBars.BOSSBAR_FLAG_CREATE_FOG;
        };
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
                SoulBossBars.set_entity_bar_name(
                        Ctx.current(),
                        s.uuid(entity),
                        s.text(Texts.legacyJson(title == null ? "" : title), SoulCore.TEXT_FORMAT_JSON)),
                "BossBar.setTitle");
    }

    @Override
    public BarColor getColor() {
        return BarColor.values()[info().color()];
    }

    @Override
    public void setColor(BarColor color) {
        set(state -> state.set(JAVA_INT, SoulBossBars.EntityBarState.color, color.ordinal()));
    }

    @Override
    public BarStyle getStyle() {
        return BarStyle.values()[info().style()];
    }

    @Override
    public void setStyle(BarStyle style) {
        set(state -> state.set(JAVA_INT, SoulBossBars.EntityBarState.style, style.ordinal()));
    }

    @Override
    public void addFlag(BarFlag flag) {
        set(state -> state.set(
                JAVA_INT,
                SoulBossBars.EntityBarState.flags,
                state.get(JAVA_INT, SoulBossBars.EntityBarState.flags) | bit(flag)));
    }

    @Override
    public void removeFlag(BarFlag flag) {
        set(state -> state.set(
                JAVA_INT,
                SoulBossBars.EntityBarState.flags,
                state.get(JAVA_INT, SoulBossBars.EntityBarState.flags) & ~bit(flag)));
    }

    @Override
    public boolean hasFlag(BarFlag flag) {
        return (info().flags() & bit(flag)) != 0;
    }

    @Override
    public double getProgress() {
        return info().progress();
    }

    @Override
    public void setProgress(double progress) {
        if (progress < 0.0 || progress > 1.0) {
            throw new IllegalArgumentException("Progress must be between 0.0 and 1.0 (" + progress + ")");
        }
        set(state -> state.set(JAVA_FLOAT, SoulBossBars.EntityBarState.progress, (float) progress));
    }

    private void player(UUID player, boolean show) {
        var s = Native.scratch();
        Ctx.check(
                SoulBossBars.show_entity_bar(Ctx.current(), s.uuid(entity), s.uuid(player), show ? 1 : 0),
                "BossBar player");
    }

    @Override
    public void addPlayer(Player player) {
        player(player.getUniqueId(), true);
    }

    @Override
    public void removePlayer(Player player) {
        player(player.getUniqueId(), false);
    }

    @Override
    public void removeAll() {
        for (UUID id : info().players()) {
            player(id, false);
        }
    }

    @Override
    public List<Player> getPlayers() {
        List<Player> out = new ArrayList<>();
        for (UUID id : info().players()) {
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
        set(state -> state.set(JAVA_INT, SoulBossBars.EntityBarState.visible, visible ? 1 : 0));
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
        return o instanceof VEntityBossBar b && b.entity.equals(entity);
    }

    @Override
    public int hashCode() {
        return entity.hashCode();
    }
}

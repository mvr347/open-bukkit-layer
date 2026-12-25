// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;

import io.papermc.paper.scoreboard.numbers.FixedFormat;
import io.papermc.paper.scoreboard.numbers.NumberFormat;
import io.papermc.paper.scoreboard.numbers.StyledFormat;
import java.lang.foreign.MemorySegment;
import java.lang.invoke.MethodHandle;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.gson.GsonComponentSerializer;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Entity;
import org.bukkit.scoreboard.Criteria;
import org.bukkit.scoreboard.DisplaySlot;
import org.bukkit.scoreboard.Objective;
import org.bukkit.scoreboard.RenderType;
import org.bukkit.scoreboard.Score;
import org.bukkit.scoreboard.Scoreboard;
import org.openbukkit.abi.SoulCore;
import org.openbukkit.abi.SoulScoreboard;
import org.openbukkit.jvm.Native;

/**
 * The objectives and scores of the server's main scoreboard ({@code soulshale.scoreboard} 1.1):
 * objectives and scores are live views by name, as CraftBukkit's are, so commands and plugins
 * see the same values.
 */
final class VMainObjectives {
    private VMainObjectives() {}

    private static final LegacyComponentSerializer LEGACY = LegacyComponentSerializer.legacySection();

    /** An objective as the server reports it. */
    record Info(
            String name, String criterion, Component display, int render, NumberFormat format, List<Integer> slots) {}

    /** A score as the server reports it. */
    record ScoreInfo(String holder, int value, boolean locked, Component display, NumberFormat format) {}

    static boolean available() {
        return SoulScoreboard.hostMinor() >= 1;
    }

    private static String str(MemorySegment rec, long offset) {
        return Native.string(rec.asSlice(offset, SoulCore.Str.SIZE));
    }

    private static Component text(String json) {
        return json == null || json.isEmpty()
                ? null
                : GsonComponentSerializer.gson().deserialize(json);
    }

    static MemorySegment json(Component c) {
        return Api.text(c == null ? "" : GsonComponentSerializer.gson().serialize(c), true);
    }

    /** A number format of its kind and value (JSON text). */
    static NumberFormat format(int kind, String value) {
        Component c = text(value);
        return switch (kind) {
            case SoulScoreboard.NUMBER_FORMAT_BLANK -> NumberFormat.blank();
            case SoulScoreboard.NUMBER_FORMAT_STYLED ->
                NumberFormat.styled(c == null ? net.kyori.adventure.text.format.Style.empty() : c.style());
            case SoulScoreboard.NUMBER_FORMAT_FIXED -> NumberFormat.fixed(c == null ? Component.empty() : c);
            default -> null;
        };
    }

    static int formatKind(NumberFormat f) {
        if (f == null) {
            return SoulScoreboard.NUMBER_FORMAT_NONE;
        }
        if (f instanceof StyledFormat) {
            return SoulScoreboard.NUMBER_FORMAT_STYLED;
        }
        return f instanceof FixedFormat ? SoulScoreboard.NUMBER_FORMAT_FIXED : SoulScoreboard.NUMBER_FORMAT_BLANK;
    }

    static Component formatValue(NumberFormat f) {
        if (f instanceof StyledFormat s) {
            return Component.empty().style(s.style());
        }
        return f instanceof FixedFormat x ? x.component() : null;
    }

    /** Every objective of the main scoreboard. */
    static List<Info> objectives() {
        List<Info> out = new ArrayList<>();
        int status = Native.forEach(sink -> SoulScoreboard.objectives(Native.plugin, sink), rec -> {
            List<Integer> slots = new ArrayList<>();
            MemorySegment items = rec.asSlice(SoulScoreboard.ObjectiveInfo.slots, SoulCore.Items.SIZE);
            long n = items.get(JAVA_LONG, SoulCore.Items.len);
            if (n > 0) {
                MemorySegment data = items.get(ADDRESS, SoulCore.Items.ptr).reinterpret(n * JAVA_INT.byteSize());
                for (long i = 0; i < n; i++) {
                    slots.add(data.getAtIndex(JAVA_INT, i));
                }
            }
            out.add(new Info(
                    str(rec, SoulScoreboard.ObjectiveInfo.name),
                    str(rec, SoulScoreboard.ObjectiveInfo.criterion),
                    text(str(rec, SoulScoreboard.ObjectiveInfo.display)),
                    rec.get(JAVA_INT, SoulScoreboard.ObjectiveInfo.render_type),
                    format(
                            rec.get(JAVA_INT, SoulScoreboard.ObjectiveInfo.number_format),
                            str(rec, SoulScoreboard.ObjectiveInfo.format_value)),
                    slots));
        });
        Ctx.check(status, "list objectives");
        return out;
    }

    /** An objective by name; null when there is none. */
    static Info objective(String name) {
        for (Info i : objectives()) {
            if (i.name().equals(name)) {
                return i;
            }
        }
        return null;
    }

    /** The scores of an objective. */
    static List<ScoreInfo> scores(String objective) {
        List<ScoreInfo> out = new ArrayList<>();
        var s = Native.scratch();
        int status = Native.forEach(
                sink -> SoulScoreboard.scores(Native.plugin, s.str(objective), sink),
                rec -> out.add(new ScoreInfo(
                        str(rec, SoulScoreboard.ScoreInfo.holder),
                        rec.get(JAVA_INT, SoulScoreboard.ScoreInfo.value),
                        rec.get(JAVA_INT, SoulScoreboard.ScoreInfo.locked) != 0,
                        text(str(rec, SoulScoreboard.ScoreInfo.display)),
                        format(
                                rec.get(JAVA_INT, SoulScoreboard.ScoreInfo.number_format),
                                str(rec, SoulScoreboard.ScoreInfo.format_value)))));
        Ctx.check(status, "list scores");
        return out;
    }

    /** Every holder with a score. */
    static List<String> holders() {
        return Ctx.strings(sink -> SoulScoreboard.holders(Native.plugin, sink), "list score holders");
    }

    /** The display slot of a slot id; null for an unknown one. */
    static DisplaySlot slot(int id) {
        for (DisplaySlot d : DisplaySlot.values()) {
            if (VPluginScoreboard.slotId(d) == id) {
                return d;
            }
        }
        return null;
    }

    static void check(int status, String what) {
        if (status == SoulCore.STATUS_NOT_FOUND) {
            throw new IllegalStateException("Unregistered scoreboard component");
        }
        if (status != SoulCore.STATUS_OK) {
            throw new IllegalArgumentException(what + " failed with status " + status);
        }
    }

    /** Adds an objective. */
    static Objective register(String name, Criteria criteria, Component display, RenderType render) {
        if (name == null) {
            throw new IllegalArgumentException("Objective name cannot be null");
        }
        Objects.requireNonNull(criteria, "Criteria cannot be null");
        if (objective(name) != null) {
            throw new IllegalArgumentException("An objective of name '" + name + "' already exists");
        }
        var s = Native.scratch();
        check(
                SoulScoreboard.objective_add(
                        Native.plugin,
                        s.str(name),
                        s.str(criteria.getName()),
                        json(display == null ? Component.text(name) : display)),
                "Objective " + name);
        VObjective o = VObjective.create(name);
        if (render != null && render != criteria.getDefaultRenderType()) {
            o.setRenderType(render);
        }
        return o;
    }

    /** An objective of the main scoreboard by name. */
    public abstract static class VObjective implements Objective {
        private static final MethodHandle NEW = Impl.constructor(VObjective.class, String.class);
        final String name;

        protected VObjective(String name) {
            this.name = name;
        }

        static VObjective create(String name) {
            try {
                return (VObjective) NEW.invokeExact(name);
            } catch (Throwable t) {
                throw Native.rethrow(t);
            }
        }

        Info info() {
            Info i = objective(name);
            if (i == null) {
                throw new IllegalStateException("Unregistered scoreboard component");
            }
            return i;
        }

        private void set(Component display, RenderType render) {
            var s = Native.scratch();
            check(
                    SoulScoreboard.objective_set(
                            Native.plugin,
                            s.str(name),
                            json(display),
                            render == RenderType.HEARTS
                                    ? SoulScoreboard.RENDER_TYPE_HEARTS
                                    : SoulScoreboard.RENDER_TYPE_INTEGER),
                    "Objective " + name);
        }

        @Override
        public String getName() {
            info();
            return name;
        }

        @Override
        public Component displayName() {
            Component c = info().display();
            return c == null ? Component.empty() : c;
        }

        @Override
        public void displayName(Component c) {
            set(c == null ? Component.empty() : c, getRenderType());
        }

        @Override
        public String getDisplayName() {
            return LEGACY.serialize(displayName());
        }

        @Override
        public void setDisplayName(String s) {
            displayName(Texts.legacy(s == null ? "" : s));
        }

        @Override
        public String getCriteria() {
            return info().criterion();
        }

        @Override
        public Criteria getTrackedCriteria() {
            return VCriteria.of(info().criterion());
        }

        @Override
        public boolean isModifiable() {
            return !getTrackedCriteria().isReadOnly();
        }

        @Override
        public Scoreboard getScoreboard() {
            info();
            return VScoreboard.MAIN;
        }

        @Override
        public void unregister() {
            var s = Native.scratch();
            check(SoulScoreboard.objective_remove(Native.plugin, s.str(name)), "Objective " + name);
        }

        @Override
        public void setDisplaySlot(DisplaySlot slot) {
            var s = Native.scratch();
            if (slot == null) {
                for (int id : info().slots()) {
                    check(SoulScoreboard.objective_display(Native.plugin, id, s.str("")), "Display slot");
                }
                return;
            }
            info();
            check(
                    SoulScoreboard.objective_display(Native.plugin, VPluginScoreboard.slotId(slot), s.str(name)),
                    "Display slot");
        }

        @Override
        public DisplaySlot getDisplaySlot() {
            List<Integer> slots = info().slots();
            return slots.isEmpty() ? null : slot(slots.get(0));
        }

        @Override
        public void setRenderType(RenderType type) {
            Objects.requireNonNull(type, "RenderType cannot be null");
            set(displayName(), type);
        }

        @Override
        public RenderType getRenderType() {
            return info().render() == SoulScoreboard.RENDER_TYPE_HEARTS ? RenderType.HEARTS : RenderType.INTEGER;
        }

        @Override
        public Score getScore(OfflinePlayer player) {
            return getScore(Objects.requireNonNull(player.getName(), "player name"));
        }

        @Override
        public Score getScore(String entry) {
            if (entry == null) {
                throw new IllegalArgumentException("Entry cannot be null");
            }
            info();
            return new VScore(this, entry);
        }

        @Override
        public Score getScoreFor(Entity entity) {
            return getScore(VScoreboard.entry(entity));
        }

        /** The server's objectives never update their display name from the criterion. */
        @Override
        public boolean willAutoUpdateDisplay() {
            info();
            return false;
        }

        @Override
        public void setAutoUpdateDisplay(boolean update) {
            if (update) {
                throw new UnsupportedOperationException(
                        "Open Bukkit Layer: objectives that update their display are not implemented yet");
            }
            info();
        }

        @Override
        public NumberFormat numberFormat() {
            return info().format();
        }

        @Override
        public void numberFormat(NumberFormat f) {
            var s = Native.scratch();
            check(
                    SoulScoreboard.objective_set_format(
                            Native.plugin, s.str(name), formatKind(f), json(formatValue(f))),
                    "Objective " + name);
        }

        @Override
        public boolean equals(Object o) {
            return o instanceof VObjective v && v.name.equals(name);
        }

        @Override
        public int hashCode() {
            return name.hashCode();
        }

        @Override
        public String toString() {
            return "VObjective{name=" + name + "}";
        }
    }

    /** A score of an entry on an objective of the main scoreboard: a view, set or not. */
    static final class VScore implements Score {
        private final VObjective objective;
        private final String entry;

        VScore(VObjective objective, String entry) {
            this.objective = objective;
            this.entry = entry;
        }

        private ScoreInfo info() {
            for (ScoreInfo s : scores(objective.info().name())) {
                if (s.holder().equals(entry)) {
                    return s;
                }
            }
            return null;
        }

        @Override
        public OfflinePlayer getPlayer() {
            return Bukkit.getOfflinePlayer(entry);
        }

        @Override
        public String getEntry() {
            return entry;
        }

        @Override
        public Objective getObjective() {
            return objective;
        }

        @Override
        public int getScore() {
            objective.info();
            var s = Native.scratch();
            MemorySegment out = s.alloc(4);
            return Ctx.found(
                            SoulScoreboard.score(Native.plugin, s.str(objective.name), s.str(entry), out),
                            "score lookup")
                    ? out.get(JAVA_INT, 0)
                    : 0;
        }

        @Override
        public void setScore(int score) {
            var s = Native.scratch();
            check(SoulScoreboard.score_set(Native.plugin, s.str(objective.name), s.str(entry), score), "Score");
        }

        @Override
        public boolean isScoreSet() {
            objective.info();
            var s = Native.scratch();
            return Ctx.found(
                    SoulScoreboard.score(Native.plugin, s.str(objective.name), s.str(entry), s.alloc(4)),
                    "score lookup");
        }

        @Override
        public Scoreboard getScoreboard() {
            return objective.getScoreboard();
        }

        @Override
        public void resetScore() {
            var s = Native.scratch();
            check(SoulScoreboard.score_reset(Native.plugin, s.str(objective.name), s.str(entry)), "Score");
        }

        @Override
        public boolean isTriggerable() {
            if (!objective.getCriteria().equals("trigger")) {
                return false;
            }
            ScoreInfo i = info();
            return i != null && !i.locked();
        }

        @Override
        public void setTriggerable(boolean triggerable) {
            if (!objective.getCriteria().equals("trigger")) {
                throw new IllegalArgumentException("The objective's criteria is not trigger");
            }
            var s = Native.scratch();
            check(
                    SoulScoreboard.score_set_locked(
                            Native.plugin, s.str(objective.name), s.str(entry), triggerable ? 0 : 1),
                    "Score");
        }

        @Override
        public Component customName() {
            ScoreInfo i = info();
            return i == null ? null : i.display();
        }

        @Override
        public void customName(Component name) {
            var s = Native.scratch();
            check(
                    SoulScoreboard.score_set_display(Native.plugin, s.str(objective.name), s.str(entry), json(name)),
                    "Score");
        }

        @Override
        public NumberFormat numberFormat() {
            ScoreInfo i = info();
            return i == null ? null : i.format();
        }

        @Override
        public void numberFormat(NumberFormat f) {
            var s = Native.scratch();
            check(
                    SoulScoreboard.score_set_format(
                            Native.plugin, s.str(objective.name), s.str(entry), formatKind(f), json(formatValue(f))),
                    "Score");
        }

        @Override
        public boolean equals(Object o) {
            return o instanceof VScore v && v.objective.equals(objective) && v.entry.equals(entry);
        }

        @Override
        public int hashCode() {
            return objective.hashCode() * 31 + entry.hashCode();
        }
    }
}

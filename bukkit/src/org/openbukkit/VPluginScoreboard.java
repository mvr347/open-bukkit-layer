// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import io.papermc.paper.scoreboard.numbers.FixedFormat;
import io.papermc.paper.scoreboard.numbers.NumberFormat;
import io.papermc.paper.scoreboard.numbers.StyledFormat;
import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import net.kyori.adventure.audience.Audience;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextColor;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.scoreboard.Criteria;
import org.bukkit.scoreboard.DisplaySlot;
import org.bukkit.scoreboard.NameTagVisibility;
import org.bukkit.scoreboard.Objective;
import org.bukkit.scoreboard.RenderType;
import org.bukkit.scoreboard.Score;
import org.bukkit.scoreboard.Scoreboard;
import org.bukkit.scoreboard.Team;

/**
 * A scoreboard a plugin made ({@code ScoreboardManager.getNewScoreboard}): its objectives, scores
 * and teams live here, and the players who see it ({@code Player.setScoreboard}) get every change.
 * With {@code soulshale.client} the host keeps a copy (a board) and shows it to its viewers, also
 * after a reconfiguration; otherwise the viewers get Vanilla's scoreboard packets from here.
 * Criteria other than dummy and trigger are not tracked on it.
 */
public final class VPluginScoreboard implements Scoreboard {
    private static final LegacyComponentSerializer LEGACY = LegacyComponentSerializer.legacySection();
    /** Vanilla's {@code ChatFormatting} colours in id order (team colours, team display slots). */
    static final List<NamedTextColor> COLORS = List.of(
            NamedTextColor.BLACK,
            NamedTextColor.DARK_BLUE,
            NamedTextColor.DARK_GREEN,
            NamedTextColor.DARK_AQUA,
            NamedTextColor.DARK_RED,
            NamedTextColor.DARK_PURPLE,
            NamedTextColor.GOLD,
            NamedTextColor.GRAY,
            NamedTextColor.DARK_GRAY,
            NamedTextColor.BLUE,
            NamedTextColor.GREEN,
            NamedTextColor.AQUA,
            NamedTextColor.RED,
            NamedTextColor.LIGHT_PURPLE,
            NamedTextColor.YELLOW,
            NamedTextColor.WHITE);

    private static final int MAX_NAME = Short.MAX_VALUE;
    /**
     * Vanilla's {@code Team.Visibility} id of each {@link Team.OptionStatus} (applying visibility
     * to other teams only hides it from the own team), which is also the {@link NameTagVisibility}
     * ordinal; the mapping is its own inverse. Collision rules have the option's order.
     */
    static final int[] VISIBILITY_ID = {0, 1, 3, 2};

    private final Map<String, Obj> objectives = new LinkedHashMap<>();
    private final Map<DisplaySlot, Obj> slots = new EnumMap<>(DisplaySlot.class);
    private final Map<String, PTeam> teams = new LinkedHashMap<>();
    private final Map<String, PTeam> entryTeams = new LinkedHashMap<>();
    private final Set<UUID> viewers = new LinkedHashSet<>();
    /** The host's board ({@code soulshale.client}), 0 without it. */
    final long handle = ClientApi.on() ? ClientApi.boardCreate(this) : 0;

    // ----- Viewers

    /** Shows this scoreboard to a player (all of it). */
    synchronized void show(UUID player) {
        if (!viewers.add(player)) {
            return;
        }
        for (Obj o : objectives.values()) {
            ClientPackets.send(player, o.packet(0));
            for (Map.Entry<String, Data> s : o.scores.entrySet()) {
                ClientPackets.send(player, o.scorePacket(s.getKey(), s.getValue()));
            }
        }
        for (Map.Entry<DisplaySlot, Obj> s : slots.entrySet()) {
            ClientPackets.send(player, slotPacket(s.getKey(), s.getValue().name));
        }
        for (PTeam t : teams.values()) {
            ClientPackets.send(player, t.packet(0, t.entries));
        }
    }

    /** Takes this scoreboard from a player's screen; {@code online} false when the player left. */
    synchronized void hide(UUID player, boolean online) {
        if (!viewers.remove(player) || !online) {
            return;
        }
        for (Obj o : objectives.values()) {
            ClientPackets.send(player, o.packet(1));
        }
        for (PTeam t : teams.values()) {
            ClientPackets.send(player, t.packet(1, List.of()));
        }
    }

    /** A change: the host's board gets it, else every viewer its packet. */
    private void emit(Runnable host, java.util.function.Supplier<ClientPackets.Packet> packet) {
        if (handle != 0) {
            host.run();
        } else {
            broadcast(packet);
        }
    }

    /** A number format as {@code soulshale.client} takes it. */
    static ClientApi.Format format(NumberFormat f) {
        if (f == null) {
            return new ClientApi.Format(org.openbukkit.abi.SoulScoreboard.NUMBER_FORMAT_NONE, Component.empty());
        }
        if (f instanceof StyledFormat st) {
            return new ClientApi.Format(
                    org.openbukkit.abi.SoulScoreboard.NUMBER_FORMAT_STYLED,
                    Component.empty().style(st.style()));
        }
        if (f instanceof FixedFormat x) {
            return new ClientApi.Format(org.openbukkit.abi.SoulScoreboard.NUMBER_FORMAT_FIXED, x.component());
        }
        return new ClientApi.Format(org.openbukkit.abi.SoulScoreboard.NUMBER_FORMAT_BLANK, Component.empty());
    }

    /** Vanilla's {@code Team.Visibility} names by id. */
    private static final String[] VISIBILITY_NAMES = {"always", "never", "hideForOtherTeams", "hideForOwnTeam"};
    /** Vanilla's {@code Team.CollisionRule} names in {@link Team.OptionStatus} order. */
    private static final String[] COLLISION_NAMES = {"always", "never", "pushOtherTeams", "pushOwnTeam"};

    /** Sends a packet to every viewer; it is only built when there is one. */
    private void broadcast(java.util.function.Supplier<ClientPackets.Packet> packet) {
        if (viewers.isEmpty()) {
            return;
        }
        ClientPackets.Packet p = packet.get();
        for (UUID v : viewers) {
            ClientPackets.send(v, p);
        }
    }

    static int slotId(DisplaySlot slot) {
        return switch (slot) {
            case PLAYER_LIST -> 0;
            case SIDEBAR -> 1;
            case BELOW_NAME -> 2;
            default -> {
                String color = slot.getId().substring(slot.getId().lastIndexOf('.') + 1);
                yield 3 + COLORS.indexOf(NamedTextColor.NAMES.value(color));
            }
        };
    }

    private static ClientPackets.Packet slotPacket(DisplaySlot slot, String objective) {
        return ClientPackets.of(
                "minecraft:set_display_objective",
                new ClientPackets.Buf().varInt(slotId(slot)).string(objective));
    }

    private static void writeFormat(ClientPackets.Buf b, NumberFormat f) {
        b.bool(f != null);
        if (f instanceof StyledFormat s) {
            b.varInt(1).style(s.style());
        } else if (f instanceof FixedFormat x) {
            b.varInt(2).component(x.component());
        } else if (f != null) {
            b.varInt(0);
        }
    }

    // ----- Objectives

    private static String checkName(String name, String what) {
        if (name == null) {
            throw new IllegalArgumentException(what + " cannot be null");
        }
        if (name.length() > MAX_NAME) {
            throw new IllegalArgumentException(what + " '" + name + "' is longer than the limit of 32767 characters");
        }
        return name;
    }

    @Override
    public synchronized Objective registerNewObjective(
            String name, Criteria criteria, Component displayName, RenderType renderType) {
        checkName(name, "Objective name");
        if (criteria == null) {
            throw new IllegalArgumentException("Criteria cannot be null");
        }
        if (renderType == null) {
            throw new IllegalArgumentException("RenderType cannot be null");
        }
        if (objectives.containsKey(name)) {
            throw new IllegalArgumentException("An objective of name '" + name + "' already exists");
        }
        Obj o = new Obj(name, criteria, displayName == null ? Component.empty() : displayName, renderType);
        objectives.put(name, o);
        emit(o::sync, () -> o.packet(0));
        return o;
    }

    @Override
    public Objective registerNewObjective(String name, String criteria, Component displayName, RenderType renderType) {
        java.util.Objects.requireNonNull(criteria, "criteria");
        return registerNewObjective(name, Criteria.create(criteria), displayName, renderType);
    }

    @Override
    public Objective registerNewObjective(String name, String criteria, String displayName, RenderType renderType) {
        return registerNewObjective(
                name,
                criteria,
                LEGACY.deserialize(java.util.Objects.requireNonNull(displayName, "displayName")),
                renderType);
    }

    @Override
    public synchronized Objective getObjective(String name) {
        if (name == null) {
            throw new IllegalArgumentException("Objective name cannot be null");
        }
        return objectives.get(name);
    }

    @Override
    public synchronized Set<Objective> getObjectivesByCriteria(String criteria) {
        if (criteria == null) {
            throw new IllegalArgumentException("Criteria cannot be null");
        }
        Set<Objective> out = new LinkedHashSet<>();
        for (Obj o : objectives.values()) {
            if (o.criteria.getName().equals(criteria)) {
                out.add(o);
            }
        }
        return out;
    }

    @Override
    public Set<Objective> getObjectivesByCriteria(Criteria criteria) {
        if (criteria == null) {
            throw new IllegalArgumentException("Criteria cannot be null");
        }
        return getObjectivesByCriteria(criteria.getName());
    }

    @Override
    public synchronized Set<Objective> getObjectives() {
        return new LinkedHashSet<>(objectives.values());
    }

    @Override
    public synchronized Objective getObjective(DisplaySlot slot) {
        if (slot == null) {
            throw new IllegalArgumentException("Display slot cannot be null");
        }
        return slots.get(slot);
    }

    @Override
    public synchronized void clearSlot(DisplaySlot slot) {
        if (slot == null) {
            throw new IllegalArgumentException("Display slot cannot be null");
        }
        if (slots.remove(slot) != null) {
            emit(() -> ClientApi.boardDisplay(handle, slotId(slot), ""), () -> slotPacket(slot, ""));
        }
    }

    // ----- Scores

    private static String entry(String entry) {
        if (entry == null) {
            throw new IllegalArgumentException("Entry cannot be null");
        }
        return entry;
    }

    @Override
    public synchronized Set<Score> getScores(String entry) {
        // a score of every objective, set or not, as on Paper
        Set<Score> out = new LinkedHashSet<>();
        for (Obj o : objectives.values()) {
            out.add(new PScore(o, entry));
        }
        return out;
    }

    @Override
    @SuppressWarnings("deprecation")
    public Set<Score> getScores(OfflinePlayer player) {
        if (player == null) {
            throw new IllegalArgumentException("OfflinePlayer cannot be null");
        }
        return getScores(player.getName());
    }

    @Override
    public Set<Score> getScoresFor(Entity entity) {
        if (entity == null) {
            throw new IllegalArgumentException("Entity cannot be null");
        }
        return getScores(VScoreboard.entry(entity));
    }

    @Override
    public synchronized void resetScores(String entry) {
        if (entry == null) {
            // as Paper: no entry has no scores to reset
            return;
        }
        boolean any = false;
        for (Obj o : objectives.values()) {
            any |= o.scores.remove(entry) != null;
        }
        if (any) {
            emit(
                    () -> ClientApi.boardScoreReset(handle, "", entry),
                    () -> ClientPackets.of(
                            "minecraft:reset_score",
                            new ClientPackets.Buf().string(entry).bool(false)));
        }
    }

    @Override
    @SuppressWarnings("deprecation")
    public void resetScores(OfflinePlayer player) {
        if (player == null) {
            throw new IllegalArgumentException("OfflinePlayer cannot be null");
        }
        if (player.getName() != null) {
            // a player without a name has no scores: nothing to reset, as on Paper
            resetScores(player.getName());
        }
    }

    @Override
    public void resetScoresFor(Entity entity) {
        if (entity == null) {
            throw new IllegalArgumentException("Entity cannot be null");
        }
        resetScores(VScoreboard.entry(entity));
    }

    @Override
    public synchronized Set<String> getEntries() {
        Set<String> out = new LinkedHashSet<>();
        for (Obj o : objectives.values()) {
            out.addAll(o.scores.keySet());
        }
        return out;
    }

    @Override
    public Set<OfflinePlayer> getPlayers() {
        Set<OfflinePlayer> out = new LinkedHashSet<>();
        for (String e : getEntries()) {
            out.add(Bukkit.getOfflinePlayer(e));
        }
        return out;
    }

    // ----- Teams

    @Override
    public synchronized Team getTeam(String name) {
        if (name == null) {
            throw new IllegalArgumentException("Team name cannot be null");
        }
        return teams.get(name);
    }

    @Override
    public synchronized Set<Team> getTeams() {
        return new LinkedHashSet<>(teams.values());
    }

    @Override
    public synchronized Team registerNewTeam(String name) {
        checkName(name, "Team name");
        if (teams.containsKey(name)) {
            throw new IllegalArgumentException("Team name '" + name + "' is already in use");
        }
        PTeam t = new PTeam(name);
        teams.put(name, t);
        emit(t::sync, () -> t.packet(0, t.entries));
        return t;
    }

    @Override
    public synchronized Team getEntryTeam(String entry) {
        if (entry == null) {
            throw new IllegalArgumentException("Entry cannot be null");
        }
        return entryTeams.get(entry);
    }

    @Override
    @SuppressWarnings("deprecation")
    public Team getPlayerTeam(OfflinePlayer player) {
        if (player == null) {
            throw new IllegalArgumentException("OfflinePlayer cannot be null");
        }
        return player.getName() == null ? null : getEntryTeam(player.getName());
    }

    @Override
    public Team getEntityTeam(Entity entity) {
        if (entity == null) {
            throw new IllegalArgumentException("Entity cannot be null");
        }
        return getEntryTeam(VScoreboard.entry(entity));
    }

    /** A score's state. */
    private static final class Data {
        int value;
        Component display;
        NumberFormat format;
        boolean locked = true;
    }

    /** An objective of this scoreboard. */
    final class Obj implements Objective {
        final String name;
        final Criteria criteria;
        Component displayName;
        RenderType renderType;
        NumberFormat format;
        /** Paper's plugin objectives update their display name from the criterion by default. */
        boolean autoUpdate = true;

        final Map<String, Data> scores = new LinkedHashMap<>();
        boolean registered = true;

        Obj(String name, Criteria criteria, Component displayName, RenderType renderType) {
            this.name = name;
            this.criteria = criteria;
            this.displayName = displayName;
            this.renderType = renderType;
        }

        private void live() {
            if (!registered) {
                throw new IllegalStateException("Unregistered scoreboard component");
            }
        }

        /** The {@code set_objective} packet of a method (0 add, 1 remove, 2 change). */
        ClientPackets.Packet packet(int method) {
            ClientPackets.Buf b = new ClientPackets.Buf().string(name).u8(method);
            if (method != 1) {
                b.component(displayName).varInt(renderType == RenderType.HEARTS ? 1 : 0);
                writeFormat(b, format);
            }
            return ClientPackets.of("minecraft:set_objective", b);
        }

        ClientPackets.Packet scorePacket(String entry, Data d) {
            ClientPackets.Buf b = new ClientPackets.Buf()
                    .string(entry)
                    .string(name)
                    .varInt(d.value)
                    .bool(d.display != null);
            if (d.display != null) {
                b.component(d.display);
            }
            writeFormat(b, d.format);
            return ClientPackets.of("minecraft:set_score", b);
        }

        private void changed() {
            emit(this::sync, () -> packet(2));
        }

        /** The objective to the host's board (an objective without a name stays here). */
        void sync() {
            if (!name.isEmpty()) {
                ClientApi.boardObjective(handle, name, displayName, renderType == RenderType.HEARTS, format(format));
            }
        }

        @Override
        public String getName() {
            synchronized (VPluginScoreboard.this) {
                live();
                return name;
            }
        }

        @Override
        public Component displayName() {
            synchronized (VPluginScoreboard.this) {
                live();
                return displayName;
            }
        }

        @Override
        public void displayName(Component c) {
            synchronized (VPluginScoreboard.this) {
                live();
                displayName = c == null ? Component.empty() : c;
                changed();
            }
        }

        @Override
        public String getDisplayName() {
            return LEGACY.serialize(displayName());
        }

        @Override
        public void setDisplayName(String s) {
            displayName(s == null ? null : LEGACY.deserialize(s));
        }

        @Override
        public String getCriteria() {
            synchronized (VPluginScoreboard.this) {
                live();
                return criteria.getName();
            }
        }

        @Override
        public Criteria getTrackedCriteria() {
            synchronized (VPluginScoreboard.this) {
                live();
                return criteria;
            }
        }

        @Override
        public boolean isModifiable() {
            synchronized (VPluginScoreboard.this) {
                live();
                return !criteria.isReadOnly();
            }
        }

        @Override
        public Scoreboard getScoreboard() {
            synchronized (VPluginScoreboard.this) {
                live();
                return VPluginScoreboard.this;
            }
        }

        @Override
        public void unregister() {
            synchronized (VPluginScoreboard.this) {
                live();
                registered = false;
                objectives.remove(name);
                slots.values().removeIf(o -> o == this);
                emit(
                        () -> {
                            if (!name.isEmpty()) {
                                ClientApi.boardObjectiveRemove(handle, name);
                            }
                        },
                        () -> packet(1));
            }
        }

        @Override
        public void setDisplaySlot(DisplaySlot slot) {
            synchronized (VPluginScoreboard.this) {
                live();
                for (DisplaySlot s : DisplaySlot.values()) {
                    if (slots.get(s) == this && s != slot) {
                        slots.remove(s);
                        emit(() -> ClientApi.boardDisplay(handle, slotId(s), ""), () -> slotPacket(s, ""));
                    }
                }
                if (slot != null && slots.put(slot, this) != this) {
                    emit(() -> ClientApi.boardDisplay(handle, slotId(slot), name), () -> slotPacket(slot, name));
                }
            }
        }

        @Override
        public DisplaySlot getDisplaySlot() {
            synchronized (VPluginScoreboard.this) {
                live();
                for (Map.Entry<DisplaySlot, Obj> s : slots.entrySet()) {
                    if (s.getValue() == this) {
                        return s.getKey();
                    }
                }
                return null;
            }
        }

        @Override
        public void setRenderType(RenderType type) {
            if (type == null) {
                throw new IllegalArgumentException("RenderType cannot be null");
            }
            synchronized (VPluginScoreboard.this) {
                live();
                renderType = type;
                changed();
            }
        }

        @Override
        public RenderType getRenderType() {
            synchronized (VPluginScoreboard.this) {
                live();
                return renderType;
            }
        }

        @Override
        @SuppressWarnings("deprecation")
        public Score getScore(OfflinePlayer player) {
            if (player == null) {
                throw new IllegalArgumentException("Player cannot be null");
            }
            if (player.getName() == null) {
                // the score of a player without a name, as Paper hands it out
                synchronized (VPluginScoreboard.this) {
                    live();
                    return new PScore(this, null);
                }
            }
            return getScore(player.getName());
        }

        @Override
        public Score getScore(String entry) {
            if (entry == null) {
                throw new IllegalArgumentException("Entry cannot be null");
            }
            synchronized (VPluginScoreboard.this) {
                live();
                return new PScore(this, entry);
            }
        }

        @Override
        public Score getScoreFor(Entity entity) {
            if (entity == null) {
                throw new IllegalArgumentException("Entity cannot be null");
            }
            return getScore(VScoreboard.entry(entity));
        }

        @Override
        public boolean willAutoUpdateDisplay() {
            synchronized (VPluginScoreboard.this) {
                live();
                return autoUpdate;
            }
        }

        @Override
        public void setAutoUpdateDisplay(boolean b) {
            synchronized (VPluginScoreboard.this) {
                live();
                autoUpdate = b;
            }
        }

        @Override
        public NumberFormat numberFormat() {
            synchronized (VPluginScoreboard.this) {
                live();
                return format;
            }
        }

        @Override
        public void numberFormat(NumberFormat f) {
            synchronized (VPluginScoreboard.this) {
                live();
                format = f;
                changed();
            }
        }

        @Override
        public String toString() {
            return "VPluginObjective{name=" + name + "}";
        }
    }

    /** A score of an entry on an objective: a view, set or not. */
    final class PScore implements Score {
        private final Obj objective;
        private final String entry;

        PScore(Obj objective, String entry) {
            this.objective = objective;
            this.entry = entry;
        }

        private Data data() {
            objective.live();
            return objective.scores.get(entry);
        }

        /** The score's state, set to 0 first when it has none. */
        private Data create() {
            objective.live();
            return objective.scores.computeIfAbsent(entry, e -> new Data());
        }

        private void changed(Data d) {
            emit(
                    () -> {
                        if (!objective.name.isEmpty()) {
                            ClientApi.boardScore(handle, objective.name, entry, d.value, d.display, format(d.format));
                        }
                    },
                    () -> objective.scorePacket(entry, d));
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
            synchronized (VPluginScoreboard.this) {
                Data d = data();
                return d == null ? 0 : d.value;
            }
        }

        @Override
        public void setScore(int score) {
            synchronized (VPluginScoreboard.this) {
                Data d = create();
                d.value = score;
                changed(d);
            }
        }

        @Override
        public boolean isScoreSet() {
            synchronized (VPluginScoreboard.this) {
                return data() != null;
            }
        }

        @Override
        public Scoreboard getScoreboard() {
            return objective.getScoreboard();
        }

        @Override
        public void resetScore() {
            synchronized (VPluginScoreboard.this) {
                if (data() != null) {
                    objective.scores.remove(entry);
                    emit(
                            () -> {
                                if (!objective.name.isEmpty()) {
                                    ClientApi.boardScoreReset(handle, objective.name, entry);
                                }
                            },
                            () -> ClientPackets.of(
                                    "minecraft:reset_score",
                                    new ClientPackets.Buf()
                                            .string(entry)
                                            .bool(true)
                                            .string(objective.name)));
                }
            }
        }

        @Override
        public boolean isTriggerable() {
            synchronized (VPluginScoreboard.this) {
                if (!objective.criteria.getName().equals("trigger")) {
                    return false;
                }
                Data d = data();
                return d != null && !d.locked;
            }
        }

        @Override
        public void setTriggerable(boolean triggerable) {
            synchronized (VPluginScoreboard.this) {
                objective.live();
                if (!objective.criteria.getName().equals("trigger")) {
                    throw new IllegalArgumentException("The objective's criteria is not trigger");
                }
                create().locked = !triggerable;
            }
        }

        @Override
        public Component customName() {
            synchronized (VPluginScoreboard.this) {
                Data d = data();
                return d == null ? null : d.display;
            }
        }

        @Override
        public void customName(Component name) {
            synchronized (VPluginScoreboard.this) {
                Data d = create();
                d.display = name;
                changed(d);
            }
        }

        @Override
        public NumberFormat numberFormat() {
            synchronized (VPluginScoreboard.this) {
                Data d = data();
                return d == null ? null : d.format;
            }
        }

        @Override
        public void numberFormat(NumberFormat f) {
            synchronized (VPluginScoreboard.this) {
                Data d = create();
                d.format = f;
                changed(d);
            }
        }

        @Override
        public boolean equals(Object o) {
            return o instanceof PScore s && s.objective == objective && java.util.Objects.equals(s.entry, entry);
        }

        @Override
        public int hashCode() {
            // a null entry is allowed: Paper answers getScores(null) with a score per objective
            return objective.hashCode() * 31 + java.util.Objects.hashCode(entry);
        }
    }

    /** A team of this scoreboard. */
    final class PTeam implements Team {
        private final String name;
        private Component displayName;
        private Component prefix = Component.empty();
        private Component suffix = Component.empty();
        private NamedTextColor color;
        private boolean friendlyFire = true;
        private boolean seeInvisibles = true;
        private OptionStatus nameTags = OptionStatus.ALWAYS;
        private OptionStatus deathMessages = OptionStatus.ALWAYS;
        private OptionStatus collision = OptionStatus.ALWAYS;
        final Set<String> entries = new LinkedHashSet<>();
        private boolean registered = true;

        PTeam(String name) {
            this.name = name;
            this.displayName = Component.text(name);
        }

        private void live() {
            if (!registered) {
                throw new IllegalStateException("Unregistered scoreboard component");
            }
        }

        /** The {@code set_player_team} packet of a method (0 add, 1 remove, 2 change, 3 join, 4 leave). */
        ClientPackets.Packet packet(int method, Collection<String> members) {
            ClientPackets.Buf b = new ClientPackets.Buf().string(name).u8(method);
            if (method == 0 || method == 2) {
                b.component(displayName)
                        .component(prefix)
                        .component(suffix)
                        .varInt(VISIBILITY_ID[nameTags.ordinal()])
                        .varInt(collision.ordinal())
                        .bool(color != null);
                if (color != null) {
                    b.varInt(COLORS.indexOf(color));
                }
                b.u8((friendlyFire ? 1 : 0) | (seeInvisibles ? 2 : 0));
            }
            if (method == 0 || method == 3 || method == 4) {
                b.strings(members);
            }
            return ClientPackets.of("minecraft:set_player_team", b);
        }

        private void changed() {
            emit(this::sync, () -> packet(2, List.of()));
        }

        /** The team's state to the host's board. */
        void sync() {
            ClientApi.boardTeam(
                    handle,
                    new ClientApi.Team(
                            name,
                            displayName,
                            prefix,
                            suffix,
                            color == null ? "reset" : NamedTextColor.NAMES.key(color),
                            friendlyFire,
                            seeInvisibles,
                            VISIBILITY_NAMES[VISIBILITY_ID[nameTags.ordinal()]],
                            VISIBILITY_NAMES[VISIBILITY_ID[deathMessages.ordinal()]],
                            COLLISION_NAMES[collision.ordinal()]));
        }

        @Override
        public String getName() {
            synchronized (VPluginScoreboard.this) {
                live();
                return name;
            }
        }

        @Override
        public Component displayName() {
            synchronized (VPluginScoreboard.this) {
                live();
                return displayName;
            }
        }

        @Override
        public void displayName(Component c) {
            synchronized (VPluginScoreboard.this) {
                live();
                displayName = c == null ? Component.empty() : c;
                changed();
            }
        }

        @Override
        public Component prefix() {
            synchronized (VPluginScoreboard.this) {
                live();
                return prefix;
            }
        }

        @Override
        public void prefix(Component c) {
            synchronized (VPluginScoreboard.this) {
                live();
                prefix = c == null ? Component.empty() : c;
                changed();
            }
        }

        @Override
        public Component suffix() {
            synchronized (VPluginScoreboard.this) {
                live();
                return suffix;
            }
        }

        @Override
        public void suffix(Component c) {
            synchronized (VPluginScoreboard.this) {
                live();
                suffix = c == null ? Component.empty() : c;
                changed();
            }
        }

        @Override
        public boolean hasColor() {
            synchronized (VPluginScoreboard.this) {
                live();
                return color != null;
            }
        }

        @Override
        public TextColor color() {
            synchronized (VPluginScoreboard.this) {
                live();
                if (color == null) {
                    throw new IllegalStateException("Team colors must have hex values");
                }
                return color;
            }
        }

        @Override
        public void color(NamedTextColor c) {
            synchronized (VPluginScoreboard.this) {
                live();
                color = c;
                changed();
            }
        }

        @Override
        public String getDisplayName() {
            return LEGACY.serialize(displayName());
        }

        @Override
        public void setDisplayName(String s) {
            if (s == null) throw new IllegalArgumentException("Display name cannot be null");
            displayName(LEGACY.deserialize(s));
        }

        @Override
        public String getPrefix() {
            return LEGACY.serialize(prefix());
        }

        @Override
        public void setPrefix(String s) {
            prefix(s == null ? null : LEGACY.deserialize(s));
        }

        @Override
        public String getSuffix() {
            return LEGACY.serialize(suffix());
        }

        @Override
        public void setSuffix(String s) {
            suffix(s == null ? null : LEGACY.deserialize(s));
        }

        @Override
        public ChatColor getColor() {
            synchronized (VPluginScoreboard.this) {
                live();
                return color == null
                        ? ChatColor.RESET
                        : ChatColor.valueOf(NamedTextColor.NAMES.key(color).toUpperCase(Locale.ROOT));
            }
        }

        @Override
        public void setColor(ChatColor c) {
            if (c == null || c.isFormat()) {
                throw new IllegalArgumentException("Color must be a color, not a format");
            }
            color(
                    c == ChatColor.RESET
                            ? null
                            : NamedTextColor.NAMES.value(c.name().toLowerCase(Locale.ROOT)));
        }

        @Override
        public boolean allowFriendlyFire() {
            synchronized (VPluginScoreboard.this) {
                live();
                return friendlyFire;
            }
        }

        @Override
        public void setAllowFriendlyFire(boolean b) {
            synchronized (VPluginScoreboard.this) {
                live();
                friendlyFire = b;
                changed();
            }
        }

        @Override
        public boolean canSeeFriendlyInvisibles() {
            synchronized (VPluginScoreboard.this) {
                live();
                return seeInvisibles;
            }
        }

        @Override
        public void setCanSeeFriendlyInvisibles(boolean b) {
            synchronized (VPluginScoreboard.this) {
                live();
                seeInvisibles = b;
                changed();
            }
        }

        @Override
        @SuppressWarnings("deprecation")
        public NameTagVisibility getNameTagVisibility() {
            return NameTagVisibility.values()[
                    VISIBILITY_ID[getOption(Option.NAME_TAG_VISIBILITY).ordinal()]];
        }

        @Override
        @SuppressWarnings("deprecation")
        public void setNameTagVisibility(NameTagVisibility v) {
            if (v == null) {
                throw new IllegalArgumentException("Visibility cannot be null");
            }
            setOption(Option.NAME_TAG_VISIBILITY, OptionStatus.values()[VISIBILITY_ID[v.ordinal()]]);
        }

        @Override
        public OptionStatus getOption(Option option) {
            synchronized (VPluginScoreboard.this) {
                live();
                return switch (option) {
                    case NAME_TAG_VISIBILITY -> nameTags;
                    case DEATH_MESSAGE_VISIBILITY -> deathMessages;
                    case COLLISION_RULE -> collision;
                };
            }
        }

        @Override
        public void setOption(Option option, OptionStatus status) {
            java.util.Objects.requireNonNull(option, "option");
            if (status == null) {
                throw new IllegalArgumentException("Option status cannot be null");
            }
            synchronized (VPluginScoreboard.this) {
                live();
                switch (option) {
                    case NAME_TAG_VISIBILITY -> nameTags = status;
                    case DEATH_MESSAGE_VISIBILITY -> deathMessages = status;
                    case COLLISION_RULE -> collision = status;
                }
                changed();
            }
        }

        @Override
        public Set<String> getEntries() {
            synchronized (VPluginScoreboard.this) {
                live();
                return new LinkedHashSet<>(entries);
            }
        }

        @Override
        public Set<OfflinePlayer> getPlayers() {
            Set<OfflinePlayer> out = new LinkedHashSet<>();
            for (String e : getEntries()) {
                out.add(Bukkit.getOfflinePlayer(e));
            }
            return out;
        }

        @Override
        public int getSize() {
            synchronized (VPluginScoreboard.this) {
                live();
                return entries.size();
            }
        }

        @Override
        public Scoreboard getScoreboard() {
            synchronized (VPluginScoreboard.this) {
                live();
                return VPluginScoreboard.this;
            }
        }

        @Override
        public void addEntry(String entry) {
            addEntries(List.of(entry(entry)));
        }

        @Override
        public void addEntries(Collection<String> list) {
            if (list == null) {
                throw new IllegalArgumentException("Entries cannot be null");
            }
            synchronized (VPluginScoreboard.this) {
                live();
                List<String> added = new ArrayList<>();
                for (String e : list) {
                    entry(e);
                    PTeam old = entryTeams.put(e, this);
                    if (old != null && old != this) {
                        old.entries.remove(e);
                    }
                    if (entries.add(e)) {
                        added.add(e);
                    }
                }
                if (!added.isEmpty()) {
                    emit(() -> ClientApi.boardTeamMembers(handle, name, added, true), () -> packet(3, added));
                }
            }
        }

        @Override
        @SuppressWarnings("deprecation")
        public void addPlayer(OfflinePlayer player) {
            if (player == null) {
                throw new IllegalArgumentException("OfflinePlayer cannot be null");
            }
            addEntry(player.getName());
        }

        @Override
        public void addEntity(Entity entity) {
            if (entity == null) {
                throw new IllegalArgumentException("Entity cannot be null");
            }
            addEntry(VScoreboard.entry(entity));
        }

        @Override
        public void addEntities(Collection<Entity> list) {
            List<String> names = new ArrayList<>();
            for (Entity e : list) {
                names.add(VScoreboard.entry(e));
            }
            addEntries(names);
        }

        @Override
        public boolean removeEntry(String entry) {
            return removeEntries(List.of(entry(entry)));
        }

        @Override
        public boolean removeEntries(Collection<String> list) {
            if (list == null) {
                throw new IllegalArgumentException("Entries cannot be null");
            }
            synchronized (VPluginScoreboard.this) {
                live();
                List<String> removed = new ArrayList<>();
                for (String e : list) {
                    if (entries.remove(entry(e))) {
                        entryTeams.remove(e);
                        removed.add(e);
                    }
                }
                if (!removed.isEmpty()) {
                    emit(() -> ClientApi.boardTeamMembers(handle, name, removed, false), () -> packet(4, removed));
                }
                return !removed.isEmpty();
            }
        }

        @Override
        @SuppressWarnings("deprecation")
        public boolean removePlayer(OfflinePlayer player) {
            if (player == null) {
                throw new IllegalArgumentException("OfflinePlayer cannot be null");
            }
            return removeEntry(player.getName());
        }

        @Override
        public boolean removeEntity(Entity entity) {
            if (entity == null) {
                throw new IllegalArgumentException("Entity cannot be null");
            }
            return removeEntry(VScoreboard.entry(entity));
        }

        @Override
        public boolean removeEntities(Collection<Entity> list) {
            List<String> names = new ArrayList<>();
            for (Entity e : list) {
                names.add(VScoreboard.entry(e));
            }
            return removeEntries(names);
        }

        @Override
        public void unregister() {
            synchronized (VPluginScoreboard.this) {
                live();
                registered = false;
                teams.remove(name);
                for (String e : entries) {
                    entryTeams.remove(e);
                }
                emit(() -> ClientApi.boardTeamRemove(handle, name), () -> packet(1, List.of()));
            }
        }

        @Override
        @SuppressWarnings("deprecation")
        public boolean hasPlayer(OfflinePlayer player) {
            if (player == null) {
                throw new IllegalArgumentException("OfflinePlayer cannot be null");
            }
            return hasEntry(player.getName());
        }

        @Override
        public boolean hasEntry(String entry) {
            synchronized (VPluginScoreboard.this) {
                live();
                return entries.contains(entry(entry));
            }
        }

        @Override
        public boolean hasEntity(Entity entity) {
            if (entity == null) {
                throw new IllegalArgumentException("Entity cannot be null");
            }
            return hasEntry(VScoreboard.entry(entity));
        }

        @Override
        public Iterable<? extends Audience> audiences() {
            List<Audience> online = new ArrayList<>();
            for (String e : getEntries()) {
                Player p = Bukkit.getPlayerExact(e);
                if (p != null) {
                    online.add(p);
                }
            }
            return online;
        }

        @Override
        public String toString() {
            return "VPluginTeam{name=" + name + "}";
        }
    }
}

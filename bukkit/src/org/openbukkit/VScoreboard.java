// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.lang.foreign.MemorySegment;
import java.lang.invoke.MethodHandle;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import net.kyori.adventure.audience.Audience;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextColor;
import net.kyori.adventure.text.serializer.gson.GsonComponentSerializer;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.scoreboard.NameTagVisibility;
import org.bukkit.scoreboard.Scoreboard;
import org.bukkit.scoreboard.ScoreboardManager;
import org.bukkit.scoreboard.Team;
import org.openbukkit.abi.*;
import org.openbukkit.jvm.Native;

/**
 * The server's main scoreboard: its teams (all of their options and entries) and its objectives
 * and scores ({@link VMainObjectives}). Teams are live views of Soulshale's teams by name, as
 * CraftBukkit's are.
 */
public abstract class VScoreboard extends org.bukkit.craftbukkit.scoreboard.CraftScoreboard implements Scoreboard {
    static final VScoreboard MAIN = Impl.create(VScoreboard.class);
    static final ScoreboardManager MANAGER = new ScoreboardManager() {
        @Override
        public Scoreboard getMainScoreboard() {
            return MAIN;
        }

        @Override
        public Scoreboard getNewScoreboard() {
            PaperRefusals.NEW_SCOREBOARD.check();
            return new VPluginScoreboard();
        }
    };

    /** A host call that fills a string buffer. */
    interface StringCall {
        int call(Native.Scratch s, MemorySegment buf);
    }

    /** The string a host call writes; null when not found. Grows the buffer when it is too small. */
    static String read(StringCall c) {
        long cap = 1024;
        while (true) {
            Native.Scratch s = Native.scratch();
            MemorySegment buf = s.strBuf(cap);
            int status = c.call(s, buf);
            if (status == SoulCore.STATUS_BUFFER_TOO_SMALL) {
                cap = buf.get(JAVA_LONG, SoulCore.StrBuf.len);
                continue;
            }
            if (!Ctx.found(status, "string lookup")) {
                return null;
            }
            String out = Native.string(buf, true);
            if (out != null) {
                return out;
            }
            cap = buf.get(JAVA_LONG, SoulCore.StrBuf.len);
        }
    }

    private static void check(int status, String what) {
        if (status == SoulCore.STATUS_NOT_FOUND) {
            throw new IllegalStateException("Unregistered scoreboard component");
        }
        if (status != SoulCore.STATUS_OK) {
            throw new IllegalArgumentException(what + " failed with status " + status);
        }
    }

    /** The score holder name of an entity: a player's name, otherwise its UUID. */
    static String entry(Entity e) {
        return e instanceof Player p ? p.getName() : e.getUniqueId().toString();
    }

    @Override
    public Team getEntryTeam(String entry) {
        if (entry == null) {
            throw new IllegalArgumentException("Entry cannot be null");
        }
        String name = read((s, buf) -> SoulScoreboard.team_of(Native.plugin, s.str(entry), buf));
        return name == null ? null : VTeam.create(name);
    }

    @Override
    @SuppressWarnings("deprecation")
    public Team getPlayerTeam(OfflinePlayer player) {
        return player.getName() == null ? null : getEntryTeam(player.getName());
    }

    @Override
    public Team getEntityTeam(Entity entity) {
        return getEntryTeam(entry(entity));
    }

    @Override
    public Team getTeam(String name) {
        if (name == null) {
            throw new IllegalArgumentException("Team name cannot be null");
        }
        return VTeam.info(name) == null ? null : VTeam.create(name);
    }

    @Override
    public Set<Team> getTeams() {
        Native.scratch();
        List<String> names = Ctx.strings(sink -> SoulScoreboard.teams(Native.plugin, sink), "list teams");
        Set<Team> teams = new LinkedHashSet<>();
        for (String name : names) {
            teams.add(VTeam.create(name));
        }
        return teams;
    }

    @Override
    public Team registerNewTeam(String name) {
        if (name == null) {
            throw new IllegalArgumentException("Team name cannot be null");
        }
        var s = Native.scratch();
        int status = SoulScoreboard.team_add(Native.plugin, s.str(name));
        if (status == SoulCore.STATUS_INVALID_ARGUMENT) {
            throw new IllegalArgumentException("Team name '" + name + "' is already in use or invalid");
        }
        Ctx.check(status, "team registration");
        return VTeam.create(name);
    }

    @Override
    public void resetScores(String entry) {
        if (entry == null) {
            // as Paper: no entry has no scores to reset
            return;
        }
        var s = Native.scratch();
        Ctx.check(SoulScoreboard.score_reset(Native.plugin, s.str(""), s.str(entry)), "reset scores");
    }

    @Override
    @SuppressWarnings("deprecation")
    public void resetScores(OfflinePlayer player) {
        if (player.getName() != null) {
            resetScores(player.getName());
        }
    }

    @Override
    public void resetScoresFor(Entity entity) {
        resetScores(entry(entity));
    }

    // ----- Objectives and scores (VMainObjectives)

    @Override
    public org.bukkit.scoreboard.Objective registerNewObjective(
            String name,
            org.bukkit.scoreboard.Criteria criteria,
            Component displayName,
            org.bukkit.scoreboard.RenderType renderType) {
        return VMainObjectives.register(name, criteria, displayName, renderType);
    }

    @Override
    public org.bukkit.scoreboard.Objective registerNewObjective(
            String name, String criteria, Component displayName, org.bukkit.scoreboard.RenderType renderType) {
        return VMainObjectives.register(name, VCriteria.of(criteria), displayName, renderType);
    }

    @Override
    public org.bukkit.scoreboard.Objective registerNewObjective(
            String name, String criteria, String displayName, org.bukkit.scoreboard.RenderType renderType) {
        return VMainObjectives.register(
                name, VCriteria.of(criteria), displayName == null ? null : Texts.legacy(displayName), renderType);
    }

    @Override
    public org.bukkit.scoreboard.Objective getObjective(String name) {
        if (name == null) {
            throw new IllegalArgumentException("Objective name cannot be null");
        }
        return VMainObjectives.objective(name) == null ? null : VMainObjectives.VObjective.create(name);
    }

    @Override
    public org.bukkit.scoreboard.Objective getObjective(org.bukkit.scoreboard.DisplaySlot slot) {
        int id = VPluginScoreboard.slotId(slot);
        for (VMainObjectives.Info i : VMainObjectives.objectives()) {
            if (i.slots().contains(id)) {
                return VMainObjectives.VObjective.create(i.name());
            }
        }
        return null;
    }

    @Override
    public Set<org.bukkit.scoreboard.Objective> getObjectivesByCriteria(String criteria) {
        if (criteria == null) {
            throw new IllegalArgumentException("Criteria name cannot be null");
        }
        Set<org.bukkit.scoreboard.Objective> out = new LinkedHashSet<>();
        for (VMainObjectives.Info i : VMainObjectives.objectives()) {
            if (i.criterion().equals(criteria)) {
                out.add(VMainObjectives.VObjective.create(i.name()));
            }
        }
        return out;
    }

    @Override
    public Set<org.bukkit.scoreboard.Objective> getObjectivesByCriteria(org.bukkit.scoreboard.Criteria criteria) {
        return getObjectivesByCriteria(criteria.getName());
    }

    @Override
    public Set<org.bukkit.scoreboard.Objective> getObjectives() {
        Set<org.bukkit.scoreboard.Objective> out = new LinkedHashSet<>();
        for (VMainObjectives.Info i : VMainObjectives.objectives()) {
            out.add(VMainObjectives.VObjective.create(i.name()));
        }
        return out;
    }

    @Override
    public void clearSlot(org.bukkit.scoreboard.DisplaySlot slot) {
        if (slot == null) {
            throw new IllegalArgumentException("Slot cannot be null");
        }
        var s = Native.scratch();
        VMainObjectives.check(
                SoulScoreboard.objective_display(Native.plugin, VPluginScoreboard.slotId(slot), s.str("")),
                "Display slot");
    }

    @Override
    public Set<org.bukkit.scoreboard.Score> getScores(String entry) {
        if (entry == null) {
            throw new IllegalArgumentException("Entry cannot be null");
        }
        Set<org.bukkit.scoreboard.Score> out = new LinkedHashSet<>();
        // a score of every objective, set or not, as on Paper
        for (VMainObjectives.Info i : VMainObjectives.objectives()) {
            out.add(new VMainObjectives.VScore(VMainObjectives.VObjective.create(i.name()), entry));
        }
        return out;
    }

    @Override
    @SuppressWarnings("deprecation")
    public Set<org.bukkit.scoreboard.Score> getScores(OfflinePlayer player) {
        return player.getName() == null ? Set.of() : getScores(player.getName());
    }

    @Override
    public Set<org.bukkit.scoreboard.Score> getScoresFor(Entity entity) {
        return getScores(entry(entity));
    }

    @Override
    public Set<String> getEntries() {
        return new LinkedHashSet<>(VMainObjectives.holders());
    }

    @Override
    @SuppressWarnings("deprecation")
    public Set<OfflinePlayer> getPlayers() {
        Set<OfflinePlayer> out = new LinkedHashSet<>();
        for (String e : VMainObjectives.holders()) {
            out.add(Bukkit.getOfflinePlayer(e));
        }
        return out;
    }

    /** A team of the main scoreboard by name. */
    public abstract static class VTeam implements Team {
        private static final MethodHandle NEW = Impl.constructor(VTeam.class, String.class);
        /** Vanilla's visibility values in id order (also {@link NameTagVisibility}'s order). */
        private static final List<String> VISIBILITY =
                List.of("always", "never", "hideForOtherTeams", "hideForOwnTeam");
        /** Vanilla's collision values in the order of {@link Team.OptionStatus}. */
        private static final List<String> COLLISION = List.of("always", "never", "pushOtherTeams", "pushOwnTeam");

        private static final LegacyComponentSerializer LEGACY = LegacyComponentSerializer.legacySection();
        private final String name;

        protected VTeam(String name) {
            this.name = name;
        }

        static Team create(String name) {
            try {
                return (VTeam) NEW.invokeExact(name);
            } catch (Throwable t) {
                throw Native.rethrow(t);
            }
        }

        /**
         * The team as {@code scoreboard.team} reports it, with the option names of {@code /team
         * modify} as keys (texts as JSON trees) and its members as {@code players}; null when it
         * does not exist.
         */
        static JsonObject info(String name) {
            var s = Native.scratch();
            JsonObject[] out = new JsonObject[1];
            int status = Native.forEach(sink -> SoulScoreboard.team(Native.plugin, s.str(name), sink), rec -> {
                JsonObject o = new JsonObject();
                o.add("displayName", jsonText(str(rec, SoulScoreboard.TeamInfo.display_name)));
                o.add("prefix", jsonText(str(rec, SoulScoreboard.TeamInfo.prefix)));
                o.add("suffix", jsonText(str(rec, SoulScoreboard.TeamInfo.suffix)));
                o.addProperty("color", str(rec, SoulScoreboard.TeamInfo.color));
                o.addProperty("friendlyFire", rec.get(JAVA_INT, SoulScoreboard.TeamInfo.friendly_fire) != 0);
                o.addProperty(
                        "seeFriendlyInvisibles",
                        rec.get(JAVA_INT, SoulScoreboard.TeamInfo.see_friendly_invisibles) != 0);
                o.addProperty("nametagVisibility", str(rec, SoulScoreboard.TeamInfo.nametag_visibility));
                o.addProperty("deathMessageVisibility", str(rec, SoulScoreboard.TeamInfo.death_message_visibility));
                o.addProperty("collisionRule", str(rec, SoulScoreboard.TeamInfo.collision_rule));
                com.google.gson.JsonArray players = new com.google.gson.JsonArray();
                MemorySegment members = rec.asSlice(SoulScoreboard.TeamInfo.members, SoulCore.Items.SIZE);
                long n = members.get(JAVA_LONG, SoulCore.Items.len);
                if (n > 0) {
                    MemorySegment data =
                            members.get(ADDRESS, SoulCore.Items.ptr).reinterpret(n * SoulCore.Str.SIZE);
                    for (long i = 0; i < n; i++) {
                        players.add(Native.string(data.asSlice(i * SoulCore.Str.SIZE, SoulCore.Str.SIZE)));
                    }
                }
                o.add("players", players);
                out[0] = o;
            });
            return Ctx.found(status, "team lookup") ? out[0] : null;
        }

        private static String str(MemorySegment rec, long offset) {
            return Native.string(rec.asSlice(offset, SoulCore.Str.SIZE));
        }

        private static JsonElement jsonText(String json) {
            return json.isEmpty() ? new com.google.gson.JsonPrimitive("") : JsonParser.parseString(json);
        }

        /** {@code SoulScoreboard.team_option} by the name {@code /team modify} gives the option. */
        private static int option(String name) {
            return switch (name) {
                case "displayName" -> SoulScoreboard.TEAM_OPTION_DISPLAY_NAME;
                case "color" -> SoulScoreboard.TEAM_OPTION_COLOR;
                case "prefix" -> SoulScoreboard.TEAM_OPTION_PREFIX;
                case "suffix" -> SoulScoreboard.TEAM_OPTION_SUFFIX;
                case "friendlyFire" -> SoulScoreboard.TEAM_OPTION_FRIENDLY_FIRE;
                case "seeFriendlyInvisibles" -> SoulScoreboard.TEAM_OPTION_SEE_FRIENDLY_INVISIBLES;
                case "nametagVisibility" -> SoulScoreboard.TEAM_OPTION_NAMETAG_VISIBILITY;
                case "deathMessageVisibility" -> SoulScoreboard.TEAM_OPTION_DEATH_MESSAGE_VISIBILITY;
                case "collisionRule" -> SoulScoreboard.TEAM_OPTION_COLLISION_RULE;
                default -> throw new IllegalArgumentException("Unknown team option " + name);
            };
        }

        private JsonObject info() {
            JsonObject o = info(name);
            if (o == null) {
                throw new IllegalStateException("Unregistered scoreboard component");
            }
            return o;
        }

        private Component text(String key) {
            return GsonComponentSerializer.gson().deserializeFromTree(info().get(key));
        }

        private void modify(String option, String value) {
            var s = Native.scratch();
            check(
                    SoulScoreboard.team_set(Native.plugin, s.str(name), option(option), s.str(value)),
                    "Team option " + option);
        }

        private Component orEmpty(Component c) {
            return c == null ? Component.empty() : c;
        }

        @Override
        public String getName() {
            return name;
        }

        @Override
        public Scoreboard getScoreboard() {
            return MAIN;
        }

        @Override
        public Component displayName() {
            return text("displayName");
        }

        @Override
        public void displayName(Component c) {
            modify("displayName", Texts.json(orEmpty(c)));
        }

        @Override
        public Component prefix() {
            return text("prefix");
        }

        @Override
        public void prefix(Component c) {
            modify("prefix", Texts.json(orEmpty(c)));
        }

        @Override
        public Component suffix() {
            return text("suffix");
        }

        @Override
        public void suffix(Component c) {
            modify("suffix", Texts.json(orEmpty(c)));
        }

        @Override
        public String getDisplayName() {
            return LEGACY.serialize(displayName());
        }

        @Override
        public void setDisplayName(String s) {
            if (s == null) throw new IllegalArgumentException("Display name cannot be null");
            modify("displayName", Texts.legacyJson(s == null ? "" : s));
        }

        @Override
        public String getPrefix() {
            return LEGACY.serialize(prefix());
        }

        @Override
        public void setPrefix(String s) {
            modify("prefix", Texts.legacyJson(s == null ? "" : s));
        }

        @Override
        public String getSuffix() {
            return LEGACY.serialize(suffix());
        }

        @Override
        public void setSuffix(String s) {
            modify("suffix", Texts.legacyJson(s == null ? "" : s));
        }

        private String colorName() {
            return info().get("color").getAsString();
        }

        @Override
        public boolean hasColor() {
            return !colorName().equals("reset");
        }

        @Override
        public TextColor color() {
            NamedTextColor c = NamedTextColor.NAMES.value(colorName());
            if (c == null) {
                throw new IllegalStateException("Team colors must have hex values");
            }
            return c;
        }

        @Override
        public void color(NamedTextColor c) {
            modify("color", c == null ? "reset" : NamedTextColor.NAMES.key(c));
        }

        @Override
        public ChatColor getColor() {
            String c = colorName();
            return c.equals("reset") ? ChatColor.RESET : ChatColor.valueOf(c.toUpperCase(Locale.ROOT));
        }

        @Override
        public void setColor(ChatColor c) {
            if (c == null || (c.isFormat())) {
                throw new IllegalArgumentException("Color must be a color, not a format");
            }
            modify("color", c == ChatColor.RESET ? "reset" : c.name().toLowerCase(Locale.ROOT));
        }

        @Override
        public boolean allowFriendlyFire() {
            return info().get("friendlyFire").getAsBoolean();
        }

        @Override
        public void setAllowFriendlyFire(boolean b) {
            modify("friendlyFire", Boolean.toString(b));
        }

        @Override
        public boolean canSeeFriendlyInvisibles() {
            return info().get("seeFriendlyInvisibles").getAsBoolean();
        }

        @Override
        public void setCanSeeFriendlyInvisibles(boolean b) {
            modify("seeFriendlyInvisibles", Boolean.toString(b));
        }

        @Override
        @SuppressWarnings("deprecation")
        public NameTagVisibility getNameTagVisibility() {
            int i = VISIBILITY.indexOf(info().get("nametagVisibility").getAsString());
            return NameTagVisibility.values()[Math.max(i, 0)];
        }

        @Override
        @SuppressWarnings("deprecation")
        public void setNameTagVisibility(NameTagVisibility v) {
            modify("nametagVisibility", VISIBILITY.get(v.ordinal()));
        }

        @Override
        public OptionStatus getOption(Option option) {
            JsonObject o = info();
            int i = switch (option) {
                case NAME_TAG_VISIBILITY ->
                    status(VISIBILITY.indexOf(o.get("nametagVisibility").getAsString()));
                case DEATH_MESSAGE_VISIBILITY ->
                    status(VISIBILITY.indexOf(o.get("deathMessageVisibility").getAsString()));
                case COLLISION_RULE -> COLLISION.indexOf(o.get("collisionRule").getAsString());
            };
            return OptionStatus.values()[Math.max(i, 0)];
        }

        /** The option status of a Vanilla visibility id (-1: always). */
        private static int status(int visibility) {
            return visibility < 0 ? 0 : VPluginScoreboard.VISIBILITY_ID[visibility];
        }

        @Override
        public void setOption(Option option, OptionStatus status) {
            switch (option) {
                case NAME_TAG_VISIBILITY ->
                    modify("nametagVisibility", VISIBILITY.get(VPluginScoreboard.VISIBILITY_ID[status.ordinal()]));
                case DEATH_MESSAGE_VISIBILITY ->
                    modify("deathMessageVisibility", VISIBILITY.get(VPluginScoreboard.VISIBILITY_ID[status.ordinal()]));
                case COLLISION_RULE -> modify("collisionRule", COLLISION.get(status.ordinal()));
            }
        }

        @Override
        public Set<String> getEntries() {
            Set<String> entries = new LinkedHashSet<>();
            for (JsonElement e : info().getAsJsonArray("players")) {
                entries.add(e.getAsString());
            }
            return entries;
        }

        @Override
        public Set<OfflinePlayer> getPlayers() {
            Set<OfflinePlayer> players = new LinkedHashSet<>();
            for (String e : getEntries()) {
                players.add(Bukkit.getOfflinePlayer(e));
            }
            return players;
        }

        @Override
        public int getSize() {
            return info().getAsJsonArray("players").size();
        }

        @Override
        public boolean hasEntry(String entry) {
            return getEntries().contains(entry);
        }

        @Override
        @SuppressWarnings("deprecation")
        public boolean hasPlayer(OfflinePlayer player) {
            return player.getName() != null && hasEntry(player.getName());
        }

        @Override
        public boolean hasEntity(Entity entity) {
            return hasEntry(entry(entity));
        }

        @Override
        public void addEntry(String entry) {
            if (entry == null) {
                throw new IllegalArgumentException("Entry cannot be null");
            }
            var s = Native.scratch();
            check(SoulScoreboard.team_join(Native.plugin, s.str(name), s.str(entry)), "Team join");
        }

        @Override
        public void addEntries(Collection<String> entries) {
            for (String e : entries) {
                addEntry(e);
            }
        }

        @Override
        @SuppressWarnings("deprecation")
        public void addPlayer(OfflinePlayer player) {
            addEntry(player.getName());
        }

        @Override
        public void addEntity(Entity entity) {
            addEntry(entry(entity));
        }

        @Override
        public void addEntities(Collection<Entity> entities) {
            for (Entity e : entities) {
                addEntity(e);
            }
        }

        @Override
        public boolean removeEntry(String entry) {
            if (entry == null) {
                throw new IllegalArgumentException("Entry cannot be null");
            }
            if (!hasEntry(entry)) {
                return false;
            }
            var s = Native.scratch();
            Ctx.check(SoulScoreboard.team_leave(Native.plugin, s.str(entry)), "team leave");
            return true;
        }

        @Override
        public boolean removeEntries(Collection<String> entries) {
            boolean any = false;
            for (String e : entries) {
                any |= removeEntry(e);
            }
            return any;
        }

        @Override
        @SuppressWarnings("deprecation")
        public boolean removePlayer(OfflinePlayer player) {
            return player.getName() != null && removeEntry(player.getName());
        }

        @Override
        public boolean removeEntity(Entity entity) {
            return removeEntry(entry(entity));
        }

        @Override
        public boolean removeEntities(Collection<Entity> entities) {
            boolean any = false;
            for (Entity e : entities) {
                any |= removeEntity(e);
            }
            return any;
        }

        @Override
        public void unregister() {
            var s = Native.scratch();
            check(SoulScoreboard.team_remove(Native.plugin, s.str(name)), "Team unregister");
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
        public boolean equals(Object o) {
            return o instanceof VTeam t && t.name.equals(name);
        }

        @Override
        public int hashCode() {
            return name.hashCode();
        }
    }
}

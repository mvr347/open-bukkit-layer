// SPDX-License-Identifier: GPL-3.0-only
package io.papermc.paper.command.brigadier.argument;

import com.destroystokyo.paper.profile.PlayerProfile;
import com.google.common.collect.Range;
import com.mojang.brigadier.LiteralMessage;
import com.mojang.brigadier.StringReader;
import com.mojang.brigadier.arguments.ArgumentType;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.exceptions.DynamicCommandExceptionType;
import com.mojang.brigadier.exceptions.SimpleCommandExceptionType;
import com.mojang.brigadier.suggestion.Suggestions;
import com.mojang.brigadier.suggestion.SuggestionsBuilder;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import io.papermc.paper.command.brigadier.argument.position.ColumnBlockPosition;
import io.papermc.paper.command.brigadier.argument.position.ColumnFinePosition;
import io.papermc.paper.command.brigadier.argument.range.DoubleRangeProvider;
import io.papermc.paper.command.brigadier.argument.range.IntegerRangeProvider;
import io.papermc.paper.command.brigadier.argument.resolvers.AngleResolver;
import io.papermc.paper.command.brigadier.argument.resolvers.BlockPositionResolver;
import io.papermc.paper.command.brigadier.argument.resolvers.ColumnBlockPositionResolver;
import io.papermc.paper.command.brigadier.argument.resolvers.ColumnFinePositionResolver;
import io.papermc.paper.command.brigadier.argument.resolvers.FinePositionResolver;
import io.papermc.paper.command.brigadier.argument.resolvers.PlayerProfileListResolver;
import io.papermc.paper.command.brigadier.argument.resolvers.RotationResolver;
import io.papermc.paper.command.brigadier.argument.resolvers.selector.EntitySelectorArgumentResolver;
import io.papermc.paper.command.brigadier.argument.resolvers.selector.PlayerSelectorArgumentResolver;
import io.papermc.paper.entity.LookAnchor;
import io.papermc.paper.math.Position;
import io.papermc.paper.math.Rotation;
import io.papermc.paper.registry.RegistryAccess;
import io.papermc.paper.registry.RegistryKey;
import io.papermc.paper.registry.TypedKey;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Function;
import java.util.function.Predicate;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.Style;
import net.kyori.adventure.text.format.TextColor;
import net.kyori.adventure.text.serializer.gson.GsonComponentSerializer;
import org.bukkit.Axis;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.HeightMap;
import org.bukkit.Keyed;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.block.structure.Mirror;
import org.bukkit.block.structure.StructureRotation;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Player;
import org.bukkit.scoreboard.DisplaySlot;
import org.openbukkit.CommandTrees;
import org.openbukkit.abi.*;

/**
 * Paper's Vanilla argument types that need no Mojang code: entity and player selectors
 * ({@code @p @a @r @s @e} with the common options, names, UUIDs), positions with {@code ~} and
 * {@code ^}, rotations, colours, components, keys, worlds, game modes, ranges and registry
 * entries. They are read in the layer's dispatcher, with Vanilla's error messages; clients get
 * the native argument type that reads the same text ({@link CommandTrees}).
 */
abstract class VanillaArguments implements VanillaArgumentProvider {
    private static final SimpleCommandExceptionType NO_ENTITY = simple("No entity was found");
    private static final SimpleCommandExceptionType NO_PLAYER = simple("No player was found");
    private static final SimpleCommandExceptionType TOO_MANY_ENTITIES =
            simple("Only one entity is allowed, but the provided selector allows more than one");
    private static final SimpleCommandExceptionType TOO_MANY_PLAYERS =
            simple("Only one player is allowed, but the provided selector allows more than one");
    private static final SimpleCommandExceptionType ONLY_PLAYERS =
            simple("Only players may be affected by this command, but the provided selector includes entities");
    private static final SimpleCommandExceptionType INVALID_NAME = simple("Invalid name or UUID");
    private static final SimpleCommandExceptionType POS_INCOMPLETE = simple("Incomplete (expected 3 coordinates)");
    private static final SimpleCommandExceptionType POS2_INCOMPLETE = simple("Incomplete (expected 2 coordinates)");
    private static final SimpleCommandExceptionType POS_MIXED =
            simple("Cannot mix world & local coordinates (everything must either use ^ or not)");
    private static final SimpleCommandExceptionType EXPECTED_COORD = simple("Expected a coordinate");
    private static final SimpleCommandExceptionType RANGE_EMPTY = simple("Expected value or range of values");
    private static final SimpleCommandExceptionType RANGE_SWAPPED = simple("Min cannot be bigger than max");
    private static final SimpleCommandExceptionType INVALID_UUID = simple("Invalid UUID");
    private static final SimpleCommandExceptionType INVALID_TIME_UNIT = simple("Invalid unit");
    private static final DynamicCommandExceptionType UNKNOWN_SELECTOR = dynamic("Unknown selector type '%s'");
    private static final DynamicCommandExceptionType UNKNOWN_OPTION = dynamic("Unknown option '%s'");
    private static final DynamicCommandExceptionType INVALID_VALUE = dynamic("Invalid value '%s'");
    private static final DynamicCommandExceptionType UNKNOWN_ENTRY = dynamic("Unknown element: %s");

    protected VanillaArguments() {}

    private static SimpleCommandExceptionType simple(String message) {
        return new SimpleCommandExceptionType(new LiteralMessage(message));
    }

    private static DynamicCommandExceptionType dynamic(String format) {
        return new DynamicCommandExceptionType(v -> new LiteralMessage(String.format(format, v)));
    }

    /** An argument type from a reader function, with optional suggestions and examples. */
    private static <T> ArgumentType<T> type(
            Reader<T> reader, Function<String, List<String>> suggestions, String... examples) {
        return new ArgumentType<>() {
            @Override
            public T parse(StringReader r) throws CommandSyntaxException {
                return reader.read(r);
            }

            @Override
            public <S> CompletableFuture<Suggestions> listSuggestions(
                    CommandContext<S> context, SuggestionsBuilder builder) {
                if (suggestions != null) {
                    String rest = builder.getRemainingLowerCase();
                    for (String s : suggestions.apply(rest)) {
                        if (s.toLowerCase(Locale.ROOT).startsWith(rest)) {
                            builder.suggest(s);
                        }
                    }
                }
                return builder.buildFuture();
            }

            @Override
            public Collection<String> getExamples() {
                return List.of(examples);
            }
        };
    }

    /** {@code inner}, sent to clients as the native argument type {@code kind} ({@code ask}: the server suggests). */
    static <T> ArgumentType<T> sent(int kind, boolean ask, ArgumentType<T> inner) {
        return new Sent<>(kind, ask, inner);
    }

    private record Sent<T>(int nativeKind, boolean serverSuggests, ArgumentType<T> inner)
            implements ArgumentType<T>, CommandTrees.NativeArgument {
        @Override
        public T parse(StringReader r) throws CommandSyntaxException {
            return inner.parse(r);
        }

        @Override
        public <S> T parse(StringReader r, S source) throws CommandSyntaxException {
            return inner.parse(r, source);
        }

        @Override
        public <S> CompletableFuture<Suggestions> listSuggestions(
                CommandContext<S> context, SuggestionsBuilder builder) {
            return inner.listSuggestions(context, builder);
        }

        @Override
        public Collection<String> getExamples() {
            return inner.getExamples();
        }
    }

    private interface Reader<T> {
        T read(StringReader r) throws CommandSyntaxException;
    }

    /** A word up to the next space. */
    private static String word(StringReader r) {
        int start = r.getCursor();
        while (r.canRead() && r.peek() != ' ') {
            r.skip();
        }
        return r.getString().substring(start, r.getCursor());
    }

    // ----- Selectors

    /** A parsed selector: a player name or UUID, or {@code @x[...]} with its filters. */
    private record Selector(
            String name,
            UUID uuid,
            char kind,
            List<Predicate<Entity>> filters,
            Location origin,
            double[] box,
            Range<Double> distance,
            int limit,
            String sort,
            boolean playersOnly) {
        List<Entity> find(CommandSourceStack source) {
            if (name != null) {
                Player p = Bukkit.getPlayerExact(name);
                return p == null ? List.of() : List.of(p);
            }
            if (uuid != null) {
                Entity e = Bukkit.getEntity(uuid);
                return e == null ? List.of() : List.of(e);
            }
            Location base = source.getLocation();
            Location from = base.clone();
            if (origin != null) {
                from.setX(Double.isNaN(origin.getX()) ? base.getX() : origin.getX());
                from.setY(Double.isNaN(origin.getY()) ? base.getY() : origin.getY());
                from.setZ(Double.isNaN(origin.getZ()) ? base.getZ() : origin.getZ());
            }
            if (kind == 's') {
                Entity self = source.getExecutor();
                return self != null && matches(self, from) ? List.of(self) : List.of();
            }
            List<Entity> found = new ArrayList<>();
            boolean local = distance != null || box != null;
            Collection<? extends Entity> candidates = playersOnly ? Bukkit.getOnlinePlayers() : null;
            if (candidates == null) {
                List<Entity> all = new ArrayList<>();
                for (World w : Bukkit.getWorlds()) {
                    if (!local || w.equals(from.getWorld())) {
                        all.addAll(w.getEntities());
                    }
                }
                candidates = all;
            }
            for (Entity e : candidates) {
                if ((!local || e.getWorld().equals(from.getWorld())) && matches(e, from)) {
                    found.add(e);
                }
            }
            String order = sort != null ? sort : kind == 'p' ? "nearest" : kind == 'r' ? "random" : "arbitrary";
            switch (order) {
                case "nearest" -> found.sort(Comparator.comparingDouble(e -> distanceSquared(e, from)));
                case "furthest" ->
                    found.sort(Comparator.comparingDouble((Entity e) -> distanceSquared(e, from))
                            .reversed());
                case "random" -> java.util.Collections.shuffle(found, ThreadLocalRandom.current());
                default -> {}
            }
            return found.size() > limit ? new ArrayList<>(found.subList(0, limit)) : found;
        }

        private boolean matches(Entity e, Location from) {
            if (playersOnly && !(e instanceof Player)) {
                return false;
            }
            if (distance != null
                    && (!e.getWorld().equals(from.getWorld())
                            || !distance.contains(Math.sqrt(distanceSquared(e, from))))) {
                return false;
            }
            if (box != null) {
                Location l = e.getLocation();
                double x0 = from.getX(), y0 = from.getY(), z0 = from.getZ();
                double x1 = x0 + box[0], y1 = y0 + box[1], z1 = z0 + box[2];
                if (l.getX() < Math.min(x0, x1)
                        || l.getX() > Math.max(x0, x1) + 1
                        || l.getY() < Math.min(y0, y1)
                        || l.getY() > Math.max(y0, y1) + 1
                        || l.getZ() < Math.min(z0, z1)
                        || l.getZ() > Math.max(z0, z1) + 1) {
                    return false;
                }
            }
            for (Predicate<Entity> f : filters) {
                if (!f.test(e)) {
                    return false;
                }
            }
            return true;
        }

        private static double distanceSquared(Entity e, Location from) {
            Location l = e.getLocation();
            return l.getWorld() != null && l.getWorld().equals(from.getWorld())
                    ? l.distanceSquared(from)
                    : Double.MAX_VALUE;
        }
    }

    private static Selector readSelector(StringReader r, boolean single, boolean players)
            throws CommandSyntaxException {
        int start = r.getCursor();
        if (!r.canRead() || r.peek() != '@') {
            return readName(r, start, players);
        }
        r.skip();
        if (!r.canRead()) {
            throw UNKNOWN_SELECTOR.createWithContext(r, "");
        }
        char kind = r.read();
        if ("parse".indexOf(kind) < 0) {
            r.setCursor(start);
            throw UNKNOWN_SELECTOR.createWithContext(r, "@" + kind);
        }
        List<Predicate<Entity>> filters = new ArrayList<>();
        int limit = kind == 'a' || kind == 'e' ? Integer.MAX_VALUE : 1;
        String sort = null;
        Range<Double> distance = null;
        double[] origin = {Double.NaN, Double.NaN, Double.NaN};
        double[] box = null;
        boolean onlyPlayers = kind != 'e' && kind != 's';
        boolean typeIsPlayer = false;
        if (r.canRead() && r.peek() == '[') {
            r.skip();
            r.skipWhitespace();
            while (r.canRead() && r.peek() != ']') {
                int optStart = r.getCursor();
                String option = r.readUnquotedString();
                r.skipWhitespace();
                r.expect('=');
                r.skipWhitespace();
                boolean negated = false;
                if (r.canRead() && r.peek() == '!') {
                    r.skip();
                    negated = true;
                }
                switch (option) {
                    case "limit" -> limit = r.readInt();
                    case "sort" -> sort = r.readUnquotedString();
                    case "distance" -> distance = readDoubleRange(r);
                    case "x" -> origin[0] = r.readDouble();
                    case "y" -> origin[1] = r.readDouble();
                    case "z" -> origin[2] = r.readDouble();
                    case "dx", "dy", "dz" -> {
                        if (box == null) {
                            box = new double[3];
                        }
                        box["xyz".indexOf(option.charAt(1))] = r.readDouble();
                    }
                    case "name" -> {
                        String name = r.readString();
                        boolean neg = negated;
                        filters.add(e -> e.getName().equals(name) != neg);
                    }
                    case "tag" -> {
                        String tag = r.readUnquotedString();
                        boolean neg = negated;
                        filters.add(e -> (tag.isEmpty()
                                        ? e.getScoreboardTags().isEmpty()
                                        : e.getScoreboardTags().contains(tag))
                                != neg);
                    }
                    case "type" -> {
                        int typeStart = r.getCursor();
                        String id = readId(r);
                        NamespacedKey key = NamespacedKey.fromString(id);
                        EntityType type = key == null ? null : org.bukkit.Registry.ENTITY_TYPE.get(key);
                        if (type == null) {
                            r.setCursor(typeStart);
                            throw INVALID_VALUE.createWithContext(r, id);
                        }
                        boolean neg = negated;
                        filters.add(e -> (e.getType() == type) != neg);
                        if (!neg && type == EntityType.PLAYER) {
                            typeIsPlayer = true;
                        }
                    }
                    case "gamemode" -> {
                        String mode = r.readUnquotedString();
                        GameMode gm = gameMode(mode);
                        if (gm == null) {
                            throw INVALID_VALUE.createWithContext(r, mode);
                        }
                        boolean neg = negated;
                        filters.add(e -> e instanceof Player p && (p.getGameMode() == gm) != neg);
                    }
                    case "team" -> {
                        String team = r.readUnquotedString();
                        boolean neg = negated;
                        filters.add(e -> {
                            var t = Bukkit.getScoreboardManager()
                                    .getMainScoreboard()
                                    .getEntityTeam(e);
                            boolean in = team.isEmpty()
                                    ? t != null
                                    : t != null && t.getName().equals(team);
                            return in != neg;
                        });
                    }
                    default -> {
                        r.setCursor(optStart);
                        throw UNKNOWN_OPTION.createWithContext(r, option);
                    }
                }
                r.skipWhitespace();
                if (r.canRead() && r.peek() == ',') {
                    r.skip();
                    r.skipWhitespace();
                } else if (!r.canRead() || r.peek() != ']') {
                    throw UNKNOWN_OPTION.createWithContext(r, word(r));
                }
            }
            r.expect(']');
        }
        if (single && limit > 1) {
            r.setCursor(start);
            throw (players ? TOO_MANY_PLAYERS : TOO_MANY_ENTITIES).createWithContext(r);
        }
        boolean selectsPlayers = onlyPlayers || typeIsPlayer;
        if (players && !selectsPlayers && kind != 's') {
            r.setCursor(start);
            throw ONLY_PLAYERS.createWithContext(r);
        }
        if (players && kind == 's') {
            filters.add(e -> e instanceof Player);
        }
        Location originLocation = Double.isNaN(origin[0]) && Double.isNaN(origin[1]) && Double.isNaN(origin[2])
                ? null
                : new Location(null, origin[0], origin[1], origin[2]);
        return new Selector(null, null, kind, filters, originLocation, box, distance, limit, sort, selectsPlayers);
    }

    /** A selector that names a player or an entity by its UUID (no {@code @}). */
    private static Selector readName(StringReader r, int start, boolean players) throws CommandSyntaxException {
        // As Vanilla: a (quoted or unquoted) string, a UUID or a name of at most 16 characters
        String text = r.readString();
        UUID uuid = null;
        if (text.length() == 36 && text.chars().filter(c -> c == '-').count() == 4) {
            try {
                uuid = UUID.fromString(text);
            } catch (IllegalArgumentException e) {
                uuid = null;
            }
        }
        if (uuid == null && (text.isEmpty() || text.length() > 16)) {
            r.setCursor(start);
            throw INVALID_NAME.createWithContext(r);
        }
        if (uuid != null && players) {
            Entity e = Bukkit.getEntity(uuid);
            if (e != null && !(e instanceof Player)) {
                r.setCursor(start);
                throw ONLY_PLAYERS.createWithContext(r);
            }
        }
        return new Selector(uuid == null ? text : null, uuid, ' ', List.of(), null, null, null, 1, null, players);
    }

    /** Minecraft's {@code Identifier.readGreedy}: the characters an identifier may have, '/' included. */
    private static String readId(StringReader r) {
        int start = r.getCursor();
        while (r.canRead() && isIdentifierChar(r.peek())) {
            r.skip();
        }
        return r.getString().substring(start, r.getCursor());
    }

    private static boolean isIdentifierChar(char c) {
        return c >= '0' && c <= '9' || c >= 'a' && c <= 'z' || c == '_' || c == ':' || c == '/' || c == '.' || c == '-';
    }

    private static GameMode gameMode(String name) {
        for (GameMode g : GameMode.values()) {
            if (g.name().equalsIgnoreCase(name)) {
                return g;
            }
        }
        return null;
    }

    private static List<String> playerNames(String prefix) {
        List<String> out = new ArrayList<>();
        for (Player p : Bukkit.getOnlinePlayers()) {
            out.add(p.getName());
        }
        if (prefix.isEmpty() || prefix.startsWith("@")) {
            out.addAll(List.of("@p", "@a", "@r", "@s", "@e"));
        }
        return out;
    }

    private static List<Player> asPlayers(List<Entity> entities) {
        List<Player> out = new ArrayList<>(entities.size());
        for (Entity e : entities) {
            if (e instanceof Player p) {
                out.add(p);
            }
        }
        return out;
    }

    @Override
    public ArgumentType<EntitySelectorArgumentResolver> entity() {
        return sent(
                SoulCommands.ARG_ENTITY,
                false,
                type(
                        r -> {
                            Selector s = readSelector(r, true, false);
                            return source -> {
                                List<Entity> found = s.find(source);
                                if (found.isEmpty()) {
                                    throw NO_ENTITY.create();
                                }
                                return found;
                            };
                        },
                        VanillaArguments::playerNames,
                        "Player",
                        "0123",
                        "@e",
                        "@e[type=foo]",
                        "dd12be42-52a9-4a91-a8a1-11c01849e498"));
    }

    @Override
    public ArgumentType<EntitySelectorArgumentResolver> entities() {
        return sent(
                SoulCommands.ARG_ENTITIES,
                false,
                type(
                        r -> {
                            Selector s = readSelector(r, false, false);
                            return s::find;
                        },
                        VanillaArguments::playerNames,
                        "Player",
                        "0123",
                        "@e",
                        "@e[type=foo]",
                        "dd12be42-52a9-4a91-a8a1-11c01849e498"));
    }

    @Override
    public ArgumentType<PlayerSelectorArgumentResolver> player() {
        return sent(
                SoulCommands.ARG_PLAYER,
                false,
                type(
                        r -> {
                            Selector s = readSelector(r, true, true);
                            return source -> {
                                List<Player> found = asPlayers(s.find(source));
                                if (found.isEmpty()) {
                                    throw NO_PLAYER.create();
                                }
                                return found;
                            };
                        },
                        VanillaArguments::playerNames,
                        "Player",
                        "0123",
                        "@e",
                        "@e[type=foo]",
                        "dd12be42-52a9-4a91-a8a1-11c01849e498"));
    }

    @Override
    public ArgumentType<PlayerSelectorArgumentResolver> players() {
        return sent(
                SoulCommands.ARG_PLAYERS,
                false,
                type(
                        r -> {
                            Selector s = readSelector(r, false, true);
                            return source -> asPlayers(s.find(source));
                        },
                        VanillaArguments::playerNames,
                        "Player",
                        "0123",
                        "@e",
                        "@e[type=foo]",
                        "dd12be42-52a9-4a91-a8a1-11c01849e498"));
    }

    @Override
    public ArgumentType<PlayerProfileListResolver> playerProfiles() {
        return type(
                r -> {
                    Selector s = readSelector(r, false, true);
                    return source -> {
                        List<PlayerProfile> out = new ArrayList<>();
                        if (s.name() != null && Bukkit.getPlayerExact(s.name()) == null) {
                            out.add(Bukkit.createProfile(s.name()));
                            return out;
                        }
                        for (Player p : asPlayers(s.find(source))) {
                            out.add(p.getPlayerProfile());
                        }
                        if (out.isEmpty()) {
                            throw NO_PLAYER.create();
                        }
                        return out;
                    };
                },
                VanillaArguments::playerNames,
                "Player",
                "0123",
                "dd12be42-52a9-4a91-a8a1-11c01849e498",
                "@e");
    }

    // ----- Positions

    /** One coordinate: absolute, relative ({@code ~}) or local ({@code ^}). */
    private record Coord(double value, boolean relative, boolean local, boolean decimal) {
        double resolve(double base) {
            return relative ? base + value : value;
        }
    }

    private static Coord readCoord(StringReader r, boolean integer) throws CommandSyntaxException {
        if (!r.canRead()) {
            throw EXPECTED_COORD.createWithContext(r);
        }
        boolean relative = r.peek() == '~';
        boolean local = r.peek() == '^';
        if (relative || local) {
            r.skip();
        }
        if (!r.canRead() || r.peek() == ' ') {
            return new Coord(0, relative, local, false);
        }
        int start = r.getCursor();
        double v = integer && !relative && !local ? r.readInt() : r.readDouble();
        boolean decimal = r.getString().substring(start, r.getCursor()).contains(".");
        return new Coord(v, relative, local, decimal);
    }

    private static Coord[] readCoords(StringReader r, int n, boolean integer) throws CommandSyntaxException {
        int start = r.getCursor();
        Coord[] c = new Coord[n];
        for (int i = 0; i < n; i++) {
            if (i > 0) {
                if (!r.canRead() || r.peek() != ' ') {
                    r.setCursor(start);
                    throw (n == 3 ? POS_INCOMPLETE : POS2_INCOMPLETE).createWithContext(r);
                }
                r.skip();
            }
            c[i] = readCoord(r, integer);
        }
        boolean local = c[0].local();
        for (Coord x : c) {
            if (x.local() != local) {
                r.setCursor(start);
                throw POS_MIXED.createWithContext(r);
            }
        }
        return c;
    }

    /** Resolves three coordinates against the source; {@code center} adds .5 to whole x and z. */
    private static double[] resolve(Coord[] c, CommandSourceStack source, boolean center) {
        Location l = source.getLocation();
        if (c[0].local()) {
            // Local coordinates: left, up, forwards relative to the source's rotation (Vanilla's formula).
            double yaw = Math.toRadians(l.getYaw() + 90), pitch = Math.toRadians(-l.getPitch());
            double pitchUp = Math.toRadians(-l.getPitch() + 90);
            double[] fwd = {Math.cos(yaw) * Math.cos(pitch), Math.sin(pitch), Math.sin(yaw) * Math.cos(pitch)};
            double[] up = {Math.cos(yaw) * Math.cos(pitchUp), Math.sin(pitchUp), Math.sin(yaw) * Math.cos(pitchUp)};
            double[] left = {
                fwd[1] * up[2] - fwd[2] * up[1], fwd[2] * up[0] - fwd[0] * up[2], fwd[0] * up[1] - fwd[1] * up[0]
            };
            for (int i = 0; i < 3; i++) {
                left[i] = -left[i];
            }
            double[] out = new double[3];
            double[] base = {l.getX(), l.getY(), l.getZ()};
            for (int i = 0; i < 3; i++) {
                out[i] = base[i] + left[i] * c[0].value() + up[i] * c[1].value() + fwd[i] * c[2].value();
            }
            return out;
        }
        double[] base = {l.getX(), l.getY(), l.getZ()};
        double[] out = new double[3];
        for (int i = 0; i < 3; i++) {
            out[i] = c[i].resolve(base[i]);
            if (center && i != 1 && !c[i].relative() && !c[i].decimal()) {
                out[i] += 0.5;
            }
        }
        return out;
    }

    private static List<String> coordSuggestions(String prefix) {
        return List.of("~ ~ ~", "^ ^ ^");
    }

    @Override
    public ArgumentType<BlockPositionResolver> blockPosition() {
        return sent(
                SoulCommands.ARG_BLOCK_POS,
                false,
                type(
                        r -> {
                            Coord[] c = readCoords(r, 3, true);
                            return source -> {
                                double[] p = resolve(c, source, false);
                                return Position.block(
                                        (int) Math.floor(p[0]), (int) Math.floor(p[1]), (int) Math.floor(p[2]));
                            };
                        },
                        VanillaArguments::coordSuggestions,
                        "0 0 0",
                        "~ ~ ~",
                        "^ ^ ^",
                        "^1 ^ ^-5",
                        "~0.5 ~1 ~-5"));
    }

    @Override
    public ArgumentType<FinePositionResolver> finePosition(boolean centerIntegers) {
        return sent(
                SoulCommands.ARG_VEC3,
                false,
                type(
                        r -> {
                            Coord[] c = readCoords(r, 3, false);
                            return source -> {
                                double[] p = resolve(c, source, centerIntegers);
                                return Position.fine(p[0], p[1], p[2]);
                            };
                        },
                        VanillaArguments::coordSuggestions,
                        "0 0 0",
                        "~ ~ ~",
                        "^ ^ ^",
                        "^1 ^ ^-5",
                        "0.1 -0.5 .9",
                        "~0.5 ~1 ~-5"));
    }

    @Override
    public ArgumentType<ColumnBlockPositionResolver> columnBlockPosition() {
        return type(
                r -> {
                    Coord[] c = readCoords(r, 2, true);
                    return source -> {
                        Location l = source.getLocation();
                        int x = (int) Math.floor(c[0].resolve(l.getX()));
                        int z = (int) Math.floor(c[1].resolve(l.getZ()));
                        return new ColumnBlockPosition() {
                            @Override
                            public int blockX() {
                                return x;
                            }

                            @Override
                            public int blockZ() {
                                return z;
                            }
                        };
                    };
                },
                p -> List.of("~ ~"),
                "0 0",
                "~ ~",
                "~1 ~-2");
    }

    @Override
    public ArgumentType<ColumnFinePositionResolver> columnFinePosition(boolean centerIntegers) {
        return type(
                r -> {
                    Coord[] c = readCoords(r, 2, false);
                    return source -> {
                        Location l = source.getLocation();
                        double x = c[0].resolve(l.getX())
                                + (centerIntegers && !c[0].relative() && !c[0].decimal() ? 0.5 : 0);
                        double z = c[1].resolve(l.getZ())
                                + (centerIntegers && !c[1].relative() && !c[1].decimal() ? 0.5 : 0);
                        return new ColumnFinePosition() {
                            @Override
                            public double x() {
                                return x;
                            }

                            @Override
                            public double z() {
                                return z;
                            }
                        };
                    };
                },
                p -> List.of("~ ~"),
                "0 0",
                "~ ~",
                "0.1 -0.5",
                "~1 ~-2");
    }

    @Override
    public ArgumentType<RotationResolver> rotation() {
        return sent(
                SoulCommands.ARG_ROTATION,
                false,
                type(
                        r -> {
                            Coord[] c = readCoords(r, 2, false);
                            return source -> {
                                Location l = source.getLocation();
                                return Rotation.rotation(
                                        (float) c[0].resolve(l.getYaw()), (float) c[1].resolve(l.getPitch()));
                            };
                        },
                        p -> List.of("~ ~"),
                        "0 0",
                        "~ ~",
                        "~-5 ~5"));
    }

    @Override
    public ArgumentType<AngleResolver> angle() {
        return type(r -> new Angle(readCoord(r, false)), p -> List.of("~"), "0", "~", "~-5");
    }

    /** {@code AngleArgument.SingleAngle}: degrees, relative to the source's yaw with {@code ~}, wrapped to -180..180. */
    private record Angle(Coord coord) implements AngleResolver {
        @Override
        public float resolve(io.papermc.paper.command.brigadier.CommandSourceStack source) {
            float angle = (float) coord.resolve(source.getLocation().getYaw()) % 360.0f;
            if (angle >= 180.0f) {
                angle -= 360.0f;
            }
            if (angle < -180.0f) {
                angle += 360.0f;
            }
            return angle;
        }
    }

    @Override
    public ArgumentType<AxisSet> axes() {
        return sent(
                SoulCommands.ARG_WORD,
                false,
                type(
                        r -> {
                            int start = r.getCursor();
                            String text = word(r);
                            EnumSet<Axis> axes = EnumSet.noneOf(Axis.class);
                            for (char ch : text.toCharArray()) {
                                Axis a = switch (ch) {
                                    case 'x' -> Axis.X;
                                    case 'y' -> Axis.Y;
                                    case 'z' -> Axis.Z;
                                    default -> null;
                                };
                                if (a == null || !axes.add(a)) {
                                    r.setCursor(start);
                                    throw simple("Invalid swizzle, expected combination of 'x', 'y' and 'z'")
                                            .createWithContext(r);
                                }
                            }
                            if (axes.isEmpty()) {
                                throw simple("Invalid swizzle, expected combination of 'x', 'y' and 'z'")
                                        .createWithContext(r);
                            }
                            return new AxisSetImpl(axes);
                        },
                        null,
                        "xyz",
                        "x"));
    }

    /** The axes of {@link #axes()}. */
    private static final class AxisSetImpl extends java.util.AbstractSet<Axis> implements AxisSet {
        private final EnumSet<Axis> axes;

        AxisSetImpl(EnumSet<Axis> axes) {
            this.axes = axes;
        }

        @Override
        public java.util.Iterator<Axis> iterator() {
            return java.util.Collections.unmodifiableSet(axes).iterator();
        }

        @Override
        public int size() {
            return axes.size();
        }
    }

    // ----- Text, keys and simple values

    private static <E extends Enum<E>> ArgumentType<E> enumType(Class<E> type, Map<String, E> names) {
        return type(
                r -> {
                    int start = r.getCursor();
                    String text = r.readUnquotedString();
                    E value = names.get(text);
                    if (value == null) {
                        r.setCursor(start);
                        throw INVALID_VALUE.createWithContext(r, text);
                    }
                    return value;
                },
                p -> new ArrayList<>(names.keySet()),
                names.keySet().toArray(new String[0]));
    }

    private static <E extends Enum<E>> Map<String, E> lowerNames(E[] values) {
        Map<String, E> out = new java.util.LinkedHashMap<>();
        for (E e : values) {
            out.put(e.name().toLowerCase(Locale.ROOT), e);
        }
        return out;
    }

    @Override
    public ArgumentType<NamedTextColor> namedColor() {
        return sent(
                SoulCommands.ARG_WORD,
                true,
                type(
                        r -> {
                            int start = r.getCursor();
                            String text = r.readUnquotedString();
                            NamedTextColor c = NamedTextColor.NAMES.value(text);
                            if (c == null) {
                                r.setCursor(start);
                                throw INVALID_VALUE.createWithContext(r, text);
                            }
                            return c;
                        },
                        p -> new ArrayList<>(NamedTextColor.NAMES.keys()),
                        "red",
                        "green"));
    }

    @Override
    public ArgumentType<TextColor> hexColor() {
        return sent(
                SoulCommands.ARG_WORD,
                false,
                type(
                        r -> {
                            int start = r.getCursor();
                            String text = r.readUnquotedString();
                            TextColor c = text.length() == 6 ? TextColor.fromHexString("#" + text) : null;
                            if (c == null) {
                                r.setCursor(start);
                                throw simple("Invalid hex color").createWithContext(r);
                            }
                            return c;
                        },
                        null,
                        "F00",
                        "FF0000"));
    }

    @Override
    public ArgumentType<Component> component() {
        return sent(
                SoulCommands.ARG_COMPONENT,
                false,
                type(
                        r -> {
                            int start = r.getCursor();
                            String rest = r.getRemaining();
                            try {
                                com.google.gson.stream.JsonReader json =
                                        new com.google.gson.stream.JsonReader(new java.io.StringReader(rest));
                                json.setStrictness(com.google.gson.Strictness.LENIENT);
                                com.google.gson.JsonElement element = com.google.gson.JsonParser.parseReader(json);
                                int used = consumed(rest, element);
                                r.setCursor(start + used);
                                return GsonComponentSerializer.gson().deserializeFromTree(element);
                            } catch (RuntimeException e) {
                                r.setCursor(start);
                                throw simple("Invalid chat component: " + e.getMessage())
                                        .createWithContext(r);
                            }
                        },
                        null,
                        "\"hello world\"",
                        "\"\"",
                        "{\"text\":\"hello world\"}",
                        "[\"\"]"));
    }

    @Override
    public ArgumentType<Style> style() {
        return type(
                r -> {
                    int start = r.getCursor();
                    String rest = r.getRemaining();
                    try {
                        com.google.gson.JsonElement element = com.google.gson.JsonParser.parseString(rest);
                        r.setCursor(start + consumed(rest, element));
                        com.google.gson.JsonObject o = element.getAsJsonObject().deepCopy();
                        o.addProperty("text", "");
                        return GsonComponentSerializer.gson()
                                .deserializeFromTree(o)
                                .style();
                    } catch (RuntimeException e) {
                        r.setCursor(start);
                        throw simple("Invalid style: " + e.getMessage()).createWithContext(r);
                    }
                },
                null,
                "{\"bold\": true}");
    }

    /** How many characters of {@code text} the JSON value takes (the whole rest when it parsed). */
    private static int consumed(String text, com.google.gson.JsonElement element) {
        String compact = element.toString();
        return text.trim().length() >= compact.length() && text.startsWith(compact) ? compact.length() : text.length();
    }

    @Override
    public ArgumentType<DisplaySlot> scoreboardDisplaySlot() {
        return sent(
                SoulCommands.ARG_WORD,
                true,
                type(
                        r -> {
                            int start = r.getCursor();
                            String text = r.readUnquotedString();
                            for (DisplaySlot s : DisplaySlot.values()) {
                                if (s.getId().equals(text)) {
                                    return s;
                                }
                            }
                            r.setCursor(start);
                            throw simple("Unknown display slot '" + text + "'").createWithContext(r);
                        },
                        p -> java.util.Arrays.stream(DisplaySlot.values())
                                .map(DisplaySlot::getId)
                                .toList(),
                        "sidebar",
                        "foo.bar"));
    }

    @Override
    public ArgumentType<NamespacedKey> namespacedKey() {
        return sent(
                SoulCommands.ARG_IDENTIFIER,
                false,
                type(
                        r -> {
                            int start = r.getCursor();
                            String text = readId(r);
                            NamespacedKey key = NamespacedKey.fromString(text);
                            if (key == null) {
                                r.setCursor(start);
                                throw simple("Invalid ID").createWithContext(r);
                            }
                            return key;
                        },
                        null,
                        "foo",
                        "foo:bar",
                        "012"));
    }

    @Override
    public ArgumentType<Key> key() {
        ArgumentType<NamespacedKey> keys = namespacedKey();
        return sent(SoulCommands.ARG_IDENTIFIER, false, type(keys::parse, null, "foo", "foo:bar", "012"));
    }

    private static Range<Double> readDoubleRange(StringReader r) throws CommandSyntaxException {
        int start = r.getCursor();
        String text = word(r);
        int comma = text.indexOf(',');
        int bracket = text.indexOf(']');
        int end = Math.min(comma < 0 ? text.length() : comma, bracket < 0 ? text.length() : bracket);
        r.setCursor(start + end);
        text = text.substring(0, end);
        try {
            return range(text, Double::parseDouble);
        } catch (IllegalArgumentException e) {
            r.setCursor(start);
            throw (text.isEmpty() || text.equals("..") ? RANGE_EMPTY : RANGE_SWAPPED).createWithContext(r);
        }
    }

    private static <T extends Comparable<T>> Range<T> range(String text, Function<String, T> parse) {
        int dots = text.indexOf("..");
        if (dots < 0) {
            T v = parse.apply(text);
            return Range.singleton(v);
        }
        String lo = text.substring(0, dots), hi = text.substring(dots + 2);
        if (lo.isEmpty() && hi.isEmpty()) {
            throw new IllegalArgumentException("empty range");
        }
        if (lo.isEmpty()) {
            return Range.atMost(parse.apply(hi));
        }
        if (hi.isEmpty()) {
            return Range.atLeast(parse.apply(lo));
        }
        return Range.closed(parse.apply(lo), parse.apply(hi));
    }

    @Override
    public ArgumentType<IntegerRangeProvider> integerRange() {
        return sent(
                SoulCommands.ARG_WORD,
                false,
                type(
                        r -> {
                            int start = r.getCursor();
                            String text = word(r);
                            try {
                                Range<Integer> range = range(text, Integer::parseInt);
                                return () -> range;
                            } catch (IllegalArgumentException e) {
                                r.setCursor(start);
                                throw (text.isEmpty() || text.equals("..") ? RANGE_EMPTY : RANGE_SWAPPED)
                                        .createWithContext(r);
                            }
                        },
                        null,
                        "0..5",
                        "0",
                        "-5",
                        "-100..",
                        "..100"));
    }

    @Override
    public ArgumentType<DoubleRangeProvider> doubleRange() {
        return sent(
                SoulCommands.ARG_WORD,
                false,
                type(
                        r -> {
                            Range<Double> range = readDoubleRange(r);
                            return () -> range;
                        },
                        null,
                        "0..5.2",
                        "0",
                        "-5.4",
                        "-100.76..",
                        "..100"));
    }

    @Override
    public ArgumentType<World> world() {
        return sent(
                SoulCommands.ARG_IDENTIFIER,
                true,
                type(
                        r -> {
                            int start = r.getCursor();
                            String text = readId(r);
                            NamespacedKey key = NamespacedKey.fromString(text);
                            World w = key == null ? null : Bukkit.getWorld(key);
                            if (w == null) {
                                w = Bukkit.getWorld(text);
                            }
                            if (w == null) {
                                r.setCursor(start);
                                throw simple("Unknown dimension '" + text + "'").createWithContext(r);
                            }
                            return w;
                        },
                        p -> Bukkit.getWorlds().stream()
                                .map(w -> w.getKey().asString())
                                .toList(),
                        "world",
                        "minecraft:overworld"));
    }

    @Override
    public ArgumentType<GameMode> gameMode() {
        return sent(SoulCommands.ARG_GAME_MODE, false, enumType(GameMode.class, lowerNames(GameMode.values())));
    }

    @Override
    public ArgumentType<HeightMap> heightMap() {
        return sent(SoulCommands.ARG_WORD, true, enumType(HeightMap.class, lowerNames(HeightMap.values())));
    }

    @Override
    public ArgumentType<UUID> uuid() {
        return sent(
                SoulCommands.ARG_UUID,
                false,
                type(
                        r -> {
                            int start = r.getCursor();
                            String text = word(r);
                            try {
                                return UUID.fromString(text);
                            } catch (IllegalArgumentException e) {
                                r.setCursor(start);
                                throw INVALID_UUID.createWithContext(r);
                            }
                        },
                        null,
                        "dd12be42-52a9-4a91-a8a1-11c01849e498"));
    }

    @Override
    public ArgumentType<LookAnchor> entityAnchor() {
        return sent(SoulCommands.ARG_WORD, true, enumType(LookAnchor.class, lowerNames(LookAnchor.values())));
    }

    @Override
    public ArgumentType<Integer> time(int minTime) {
        return sent(
                SoulCommands.ARG_TIME,
                false,
                type(
                        r -> {
                            int start = r.getCursor();
                            float value = r.readFloat();
                            int factor = 1;
                            if (r.canRead() && r.peek() != ' ') {
                                factor = switch (r.read()) {
                                    case 't' -> 1;
                                    case 's' -> 20;
                                    case 'd' -> 24000;
                                    default -> {
                                        r.setCursor(start);
                                        throw INVALID_TIME_UNIT.createWithContext(r);
                                    }
                                };
                            }
                            int ticks = Math.round(value * factor);
                            if (ticks < minTime) {
                                r.setCursor(start);
                                throw simple("Tick count must not be less than " + minTime + ", found " + ticks)
                                        .createWithContext(r);
                            }
                            return ticks;
                        },
                        null,
                        "0d",
                        "0s",
                        "0t",
                        "0"));
    }

    @Override
    public ArgumentType<Mirror> templateMirror() {
        return sent(SoulCommands.ARG_WORD, true, enumType(Mirror.class, lowerNames(Mirror.values())));
    }

    @Override
    public ArgumentType<StructureRotation> templateRotation() {
        return sent(
                SoulCommands.ARG_WORD, true, enumType(StructureRotation.class, lowerNames(StructureRotation.values())));
    }

    @Override
    public <T> ArgumentType<TypedKey<T>> resourceKey(RegistryKey<T> registryKey) {
        return sent(
                SoulCommands.ARG_IDENTIFIER,
                true,
                type(
                        r -> {
                            int start = r.getCursor();
                            NamespacedKey key = NamespacedKey.fromString(readId(r));
                            if (key == null) {
                                r.setCursor(start);
                                throw simple("Invalid ID").createWithContext(r);
                            }
                            return TypedKey.create(registryKey, key);
                        },
                        p -> registryKeys(registryKey),
                        "foo",
                        "foo:bar",
                        "012"));
    }

    @Override
    public <T> ArgumentType<T> resource(RegistryKey<T> registryKey) {
        return sent(
                SoulCommands.ARG_IDENTIFIER,
                true,
                type(
                        r -> {
                            int start = r.getCursor();
                            String id = readId(r);
                            NamespacedKey key = NamespacedKey.fromString(id);
                            @SuppressWarnings({"unchecked", "rawtypes"})
                            T value = key == null
                                    ? null
                                    : (T) RegistryAccess.registryAccess()
                                            .getRegistry((RegistryKey) registryKey)
                                            .get(key);
                            if (value == null) {
                                r.setCursor(start);
                                throw UNKNOWN_ENTRY.createWithContext(r, id);
                            }
                            return value;
                        },
                        p -> registryKeys(registryKey),
                        "foo",
                        "foo:bar",
                        "012"));
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static List<String> registryKeys(RegistryKey<?> registryKey) {
        List<String> out = new ArrayList<>();
        try {
            for (Object o : RegistryAccess.registryAccess().getRegistry((RegistryKey) registryKey)) {
                if (o instanceof Keyed k) {
                    out.add(k.getKey().asString());
                }
            }
        } catch (RuntimeException e) {
            return out;
        }
        return out;
    }
}

// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_DOUBLE;
import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;

import com.mojang.brigadier.arguments.ArgumentType;
import com.mojang.brigadier.arguments.BoolArgumentType;
import com.mojang.brigadier.arguments.DoubleArgumentType;
import com.mojang.brigadier.arguments.FloatArgumentType;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.LongArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.suggestion.Suggestion;
import com.mojang.brigadier.suggestion.Suggestions;
import com.mojang.brigadier.tree.ArgumentCommandNode;
import com.mojang.brigadier.tree.CommandNode;
import com.mojang.brigadier.tree.LiteralCommandNode;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import io.papermc.paper.command.brigadier.argument.CustomArgumentType;
import java.lang.foreign.MemorySegment;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;
import org.bukkit.GameMode;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.openbukkit.abi.*;

/**
 * The native command trees of Paper's Brigadier commands, as Paper sends them: every literal and
 * argument with the argument type the client parses and highlights (Brigadier's own types, the
 * Vanilla types of {@code ArgumentTypes} and the native types of {@link CustomArgumentType}s),
 * the nodes that run, the server's suggestions where the plugin or the type provides them and the
 * nodes' requirements, checked per player through the permission provider. An argument with no
 * native counterpart and a redirect become a greedy argument that takes the rest of the line;
 * the layer's dispatcher parses the whole line when the command runs.
 */
public final class CommandTrees {
    private CommandTrees() {}

    /** The server's limit of nodes per command tree. */
    private static final int MAX_NODES = 4096;
    /** Permission node prefix of a Brigadier node's requirement: the provider answers it for the node after it. */
    static final String REQUIREMENT = "openbukkit.node:";
    /** Brigadier's default requirement (everyone), shared by all builders. */
    private static final Predicate<?> ANYONE =
            LiteralArgumentBuilder.literal("x").getRequirement();
    /** How many providers and requirements fit above {@link Commands#PROVIDERS} (numbers stay below 65536). */
    private static final int LIMIT = 65_535 - Commands.PROVIDERS - 1;
    /** Suggestion providers and requirements by their number minus one. */
    private static final List<Object> NUMBERED = new ArrayList<>();

    /** An argument type of the layer that is sent to clients as a native argument type. */
    public interface NativeArgument {
        /** One of {@link SoulCommands.arg}. */
        int nativeKind();

        /** Whether the server answers the client's suggestions (the client has none of its own). */
        boolean serverSuggests();
    }

    /** One node of a native tree. */
    record Node(
            int parent,
            int kind,
            String name,
            int argType,
            Double min,
            Double max,
            boolean executes,
            int suggests,
            String permission) {}

    /** A suggestion provider: the root's label and the nodes typed before the suggested argument. */
    private record Provider(String label, List<CommandNode<CommandSourceStack>> before) {}

    /** The native type of an argument type; null when it has none. */
    private record Kind(int type, Double min, Double max, boolean ask) {}

    /**
     * The native nodes of a Brigadier command under {@code label}; null when the tree cannot be
     * sent (too large, a name the server refuses), so the caller sends a greedy argument.
     */
    static synchronized List<Node> of(String label, LiteralCommandNode<CommandSourceStack> root, String permission) {
        if (NUMBERED.size() > LIMIT - 2 * MAX_NODES) {
            return null;
        }
        List<Node> nodes = new ArrayList<>();
        nodes.add(new Node(
                -1, SoulCommands.node.LITERAL, label, 0, null, null, root.getCommand() != null, 0, permission));
        int mark = NUMBERED.size();
        if (!add(nodes, label, root, 0, new ArrayList<>())) {
            NUMBERED.subList(mark, NUMBERED.size()).clear();
            return null;
        }
        return nodes;
    }

    private static boolean add(
            List<Node> nodes,
            String label,
            CommandNode<CommandSourceStack> parent,
            int index,
            List<CommandNode<CommandSourceStack>> path) {
        if (parent.getRedirect() != null) {
            return greedy(nodes, label, index, path);
        }
        for (CommandNode<CommandSourceStack> child : parent.getChildren()) {
            String name = child.getName();
            if (nodes.size() >= MAX_NODES || name.isEmpty() || name.length() > 64 || name.contains(" ")) {
                return false;
            }
            String permission = child.getRequirement() == ANYONE ? "" : REQUIREMENT + number(child);
            boolean runs = child.getCommand() != null;
            int at = nodes.size();
            if (child instanceof ArgumentCommandNode<CommandSourceStack, ?> arg) {
                Kind kind = kind(arg.getType());
                if (kind == null) {
                    nodes.add(new Node(
                            index,
                            SoulCommands.node.ARGUMENT,
                            name,
                            SoulCommands.arg.GREEDY_STRING,
                            null,
                            null,
                            true,
                            number(new Provider(label, List.copyOf(path))),
                            permission));
                    continue;
                }
                boolean ask = kind.ask() || arg.getCustomSuggestions() != null;
                nodes.add(new Node(
                        index,
                        SoulCommands.node.ARGUMENT,
                        name,
                        kind.type(),
                        kind.min(),
                        kind.max(),
                        runs,
                        ask ? number(new Provider(label, List.copyOf(path))) : 0,
                        permission));
                if (kind.type() == SoulCommands.arg.GREEDY_STRING) {
                    continue;
                }
            } else {
                nodes.add(new Node(index, SoulCommands.node.LITERAL, name, 0, null, null, runs, 0, permission));
            }
            path.add(child);
            boolean ok = add(nodes, label, child, at, path);
            path.removeLast();
            if (!ok) {
                return false;
            }
        }
        return true;
    }

    /** A greedy argument for the rest of the line after a redirect. */
    private static boolean greedy(
            List<Node> nodes, String label, int index, List<CommandNode<CommandSourceStack>> path) {
        if (nodes.size() >= MAX_NODES) {
            return false;
        }
        nodes.add(new Node(
                index,
                SoulCommands.node.ARGUMENT,
                "args",
                SoulCommands.arg.GREEDY_STRING,
                null,
                null,
                true,
                number(new Provider(label, List.copyOf(path))),
                ""));
        return true;
    }

    private static int number(Object o) {
        NUMBERED.add(o);
        return Commands.PROVIDERS + NUMBERED.size();
    }

    private static Object numbered(int number) {
        int i = number - Commands.PROVIDERS - 1;
        synchronized (CommandTrees.class) {
            return i >= 0 && i < NUMBERED.size() ? NUMBERED.get(i) : null;
        }
    }

    private static Kind kind(ArgumentType<?> type) {
        return switch (type) {
            case BoolArgumentType b -> new Kind(SoulCommands.arg.BOOL, null, null, false);
            case IntegerArgumentType i ->
                new Kind(
                        SoulCommands.arg.INTEGER,
                        i.getMinimum() == Integer.MIN_VALUE ? null : (double) i.getMinimum(),
                        i.getMaximum() == Integer.MAX_VALUE ? null : (double) i.getMaximum(),
                        false);
            case LongArgumentType l ->
                new Kind(
                        SoulCommands.arg.LONG,
                        l.getMinimum() == Long.MIN_VALUE ? null : (double) l.getMinimum(),
                        l.getMaximum() == Long.MAX_VALUE ? null : (double) l.getMaximum(),
                        false);
            case FloatArgumentType f ->
                new Kind(
                        SoulCommands.arg.FLOAT,
                        f.getMinimum() == -Float.MAX_VALUE ? null : (double) f.getMinimum(),
                        f.getMaximum() == Float.MAX_VALUE ? null : (double) f.getMaximum(),
                        false);
            case DoubleArgumentType d ->
                new Kind(
                        SoulCommands.arg.DOUBLE,
                        d.getMinimum() == -Double.MAX_VALUE ? null : d.getMinimum(),
                        d.getMaximum() == Double.MAX_VALUE ? null : d.getMaximum(),
                        false);
            case StringArgumentType s ->
                new Kind(
                        switch (s.getType()) {
                            case SINGLE_WORD -> SoulCommands.arg.WORD;
                            case QUOTABLE_PHRASE -> SoulCommands.arg.STRING;
                            case GREEDY_PHRASE -> SoulCommands.arg.GREEDY_STRING;
                        },
                        null,
                        null,
                        false);
            case NativeArgument n -> new Kind(n.nativeKind(), null, null, n.serverSuggests());
            case CustomArgumentType<?, ?> c -> {
                Kind inner = kind(c.getNativeType());
                yield inner == null ? null : new Kind(inner.type(), inner.min(), inner.max(), true);
            }
            default -> null;
        };
    }

    /** The permission provider's answer for a node's requirement; null when the node is not one of ours. */
    static Boolean requirement(Player player, String node) {
        try {
            int number = Integer.parseInt(node.substring(REQUIREMENT.length()));
            if (numbered(number) instanceof CommandNode<?> n) {
                @SuppressWarnings("unchecked")
                CommandNode<CommandSourceStack> c = (CommandNode<CommandSourceStack>) n;
                return c.canUse(PaperCommands.Source.of(player));
            }
        } catch (NumberFormatException e) {
            return null;
        }
        return null;
    }

    /**
     * The suggestions of provider {@code number} for the argument text {@code remaining}, each
     * the argument's whole new text; null when the number is not a provider of this class.
     */
    static List<String> suggest(
            int number, CommandSender who, String remaining, MemorySegment request, org.bukkit.Location at) {
        if (!(numbered(number) instanceof Provider p)) {
            return null;
        }
        StringBuilder line = new StringBuilder(p.label());
        long argsOffset = Commands.LEGACY_COMMANDS ? 80L : SoulCommands.SuggestRequest.args;
        long count = request.get(JAVA_LONG, argsOffset + SoulCore.Items.len);
        // The arguments are `size` bytes apart (a newer server's records are longer); none when
        // they are shorter than this layer's.
        MemorySegment first = count == 0
                ? MemorySegment.NULL
                : request.get(ADDRESS, argsOffset + SoulCore.Items.ptr);
        long stride = count == 0
                ? 0
                : Commands.LEGACY_COMMANDS
                        ? 112L
                        : Integer.toUnsignedLong(first.reinterpret(4).get(JAVA_INT, SoulCommands.CommandArg.size));
        if (!Commands.LEGACY_COMMANDS && stride < SoulCommands.CommandArg.SIZE) {
            count = 0;
        }
        MemorySegment args = count == 0 ? MemorySegment.NULL : first.reinterpret(count * stride);
        int arg = 0;
        for (CommandNode<CommandSourceStack> node : p.before()) {
            line.append(' ');
            if (node instanceof ArgumentCommandNode<CommandSourceStack, ?> a && arg < count) {
                line.append(text(kind(a.getType()), args.asSlice(arg++ * stride, stride)));
            } else {
                line.append(node.getName());
            }
        }
        line.append(' ');
        int start = line.length();
        line.append(remaining);
        String full = line.toString();
        var parse = PaperCommands.DISPATCHER.parse(full, PaperCommands.Source.of(who, at));
        Suggestions found;
        try {
            found = PaperCommands.DISPATCHER.getCompletionSuggestions(parse).get(1, TimeUnit.SECONDS);
        } catch (java.util.concurrent.TimeoutException | java.util.concurrent.ExecutionException e) {
            return List.of();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return List.of();
        }
        List<String> out = new ArrayList<>();
        for (Suggestion s : found.getList()) {
            int from = s.getRange().getStart();
            if (from >= start && from <= full.length()) {
                out.add(full.substring(start, from) + s.getText());
            }
        }
        return out;
    }

    /** An argument the server parsed, as text the layer's dispatcher reads again. */
    private static String text(Kind kind, MemorySegment arg) {
        int type = kind == null ? SoulCommands.arg.GREEDY_STRING : kind.type();
        long s = Commands.LEGACY_COMMANDS ? -8L : 0L;
        return switch (type) {
            case SoulCommands.arg.BOOL ->
                arg.get(JAVA_LONG, SoulCommands.CommandArg.integer + s) != 0 ? "true" : "false";
            case SoulCommands.arg.INTEGER, SoulCommands.arg.LONG ->
                Long.toString(arg.get(JAVA_LONG, SoulCommands.CommandArg.integer + s));
            case SoulCommands.arg.FLOAT, SoulCommands.arg.DOUBLE ->
                plain(arg.get(JAVA_DOUBLE, SoulCommands.CommandArg.number + s));
            case SoulCommands.arg.STRING ->
                StringArgumentType.escapeIfRequired(Events.str(arg, SoulCommands.CommandArg.text + s));
            case SoulCommands.arg.GAME_MODE -> {
                GameMode mode = GameMode.getByValue((int) arg.get(JAVA_LONG, SoulCommands.CommandArg.integer + s));
                yield mode == null ? "survival" : mode.name().toLowerCase(Locale.ROOT);
            }
            case SoulCommands.arg.TIME -> arg.get(JAVA_LONG, SoulCommands.CommandArg.integer + s) + "t";
            case SoulCommands.arg.PLAYER,
                    SoulCommands.arg.PLAYERS,
                    SoulCommands.arg.ENTITY,
                    SoulCommands.arg.ENTITIES -> {
                long n = arg.get(JAVA_LONG, SoulCommands.CommandArg.entities + s + SoulCore.Items.len);
                if (n == 1) {
                    MemorySegment uuids = arg.get(ADDRESS, SoulCommands.CommandArg.entities + s + SoulCore.Items.ptr)
                            .reinterpret(SoulCore.Uuid.SIZE);
                    UUID u = org.openbukkit.jvm.Native.uuid(uuids);
                    yield u.toString();
                }
                yield type == SoulCommands.arg.PLAYER || type == SoulCommands.arg.PLAYERS ? "@a" : "@e";
            }
            case SoulCommands.arg.BLOCK_POS ->
                arg.get(JAVA_INT, SoulCommands.CommandArg.pos + s + SoulCore.BlockPos.x) + " "
                        + arg.get(JAVA_INT, SoulCommands.CommandArg.pos + s + SoulCore.BlockPos.y) + " "
                        + arg.get(JAVA_INT, SoulCommands.CommandArg.pos + s + SoulCore.BlockPos.z);
            case SoulCommands.arg.VEC3 ->
                plain(arg.get(JAVA_DOUBLE, SoulCommands.CommandArg.vec + s + SoulCore.Vec3.x)) + " "
                        + plain(arg.get(JAVA_DOUBLE, SoulCommands.CommandArg.vec + s + SoulCore.Vec3.y)) + " "
                        + plain(arg.get(JAVA_DOUBLE, SoulCommands.CommandArg.vec + s + SoulCore.Vec3.z));
            case SoulCommands.arg.ROTATION ->
                plain(arg.get(JAVA_DOUBLE, SoulCommands.CommandArg.vec + s + SoulCore.Vec3.x)) + " "
                        + plain(arg.get(JAVA_DOUBLE, SoulCommands.CommandArg.vec + s + SoulCore.Vec3.y));
            default -> Events.str(arg, SoulCommands.CommandArg.text + s);
        };
    }

    /** A number as Brigadier reads it (no exponent). */
    private static String plain(double v) {
        return Double.isFinite(v) ? BigDecimal.valueOf(v).toPlainString() : "0";
    }
}

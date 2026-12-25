// SPDX-License-Identifier: GPL-3.0-only
package io.papermc.paper.command.brigadier.argument;

import com.mojang.brigadier.LiteralMessage;
import com.mojang.brigadier.StringReader;
import com.mojang.brigadier.arguments.ArgumentType;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.exceptions.DynamicCommandExceptionType;
import com.mojang.brigadier.exceptions.SimpleCommandExceptionType;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import io.papermc.paper.command.brigadier.argument.predicate.BlockInWorldPredicate;
import io.papermc.paper.command.brigadier.argument.predicate.ItemStackPredicate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import net.kyori.adventure.chat.SignedMessage;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.block.BlockState;
import org.bukkit.inventory.ItemStack;
import org.bukkit.scoreboard.Criteria;
import org.openbukkit.ArgumentValues;
import org.openbukkit.Impl;
import org.openbukkit.Snbt;
import org.openbukkit.VItemStack;

/**
 * Paper's Vanilla argument types ({@code ArgumentTypes}): item stacks, block states, block and
 * item predicates, criteria and messages here, most others in
 * {@link VanillaArguments}; the rest throw naming themselves (through {@link Impl}). Registered as the service of
 * {@link VanillaArgumentProvider} (in its package: the interface is not public).
 */
public abstract class OpenBukkitArguments extends VanillaArguments {
    private static final SimpleCommandExceptionType BAD_ITEM =
            new SimpleCommandExceptionType(new LiteralMessage("Invalid item"));

    protected OpenBukkitArguments() {}

    /** An item as Vanilla's {@code item_stack} argument reads it: {@code id[component=value,!component,...]}. */
    @Override
    public ArgumentType<ItemStack> itemStack() {
        return sent(org.openbukkit.abi.SoulCommands.ARG_ITEM_STACK, false, new ArgumentType<>() {
            @Override
            public ItemStack parse(StringReader reader) throws CommandSyntaxException {
                return readItem(reader);
            }

            @Override
            public java.util.Collection<String> getExamples() {
                return List.of("stick", "minecraft:stick", "stick[minecraft:max_stack_size=1]");
            }
        });
    }

    private static final DynamicCommandExceptionType UNKNOWN_BLOCK =
            new DynamicCommandExceptionType(v -> new LiteralMessage("Unknown block type '" + v + "'"));
    private static final DynamicCommandExceptionType UNKNOWN_BLOCK_TAG =
            new DynamicCommandExceptionType(v -> new LiteralMessage("Unknown block tag '" + v + "'"));
    private static final DynamicCommandExceptionType UNKNOWN_ITEM =
            new DynamicCommandExceptionType(v -> new LiteralMessage("Unknown item '" + v + "'"));
    private static final DynamicCommandExceptionType UNKNOWN_ITEM_TAG =
            new DynamicCommandExceptionType(v -> new LiteralMessage("Unknown item tag '" + v + "'"));
    private static final DynamicCommandExceptionType UNKNOWN_CRITERION =
            new DynamicCommandExceptionType(v -> new LiteralMessage("Unknown criterion '" + v + "'"));
    private static final SimpleCommandExceptionType UNCLOSED_PROPERTIES =
            new SimpleCommandExceptionType(new LiteralMessage("Expected closing ] for block state properties"));
    private static final SimpleCommandExceptionType BAD_NBT =
            new SimpleCommandExceptionType(new LiteralMessage("Invalid NBT"));
    private static final SimpleCommandExceptionType SUB_PREDICATES =
            new SimpleCommandExceptionType(new LiteralMessage("Item sub-predicates (~) are not supported"));

    /** A block as Vanilla's block arguments read it: {@code id} or {@code #tag}, properties, NBT (null: none). */
    private record BlockInput(String id, boolean tag, Map<String, String> properties, Map<String, Object> nbt) {
        String text() {
            StringBuilder b = new StringBuilder(id);
            if (!properties.isEmpty()) {
                b.append('[');
                properties.forEach((k, v) -> b.append(b.charAt(b.length() - 1) == '[' ? "" : ",")
                        .append(k)
                        .append('=')
                        .append(v));
                b.append(']');
            }
            return b.toString();
        }
    }

    private static String readId(StringReader reader) {
        int start = reader.getCursor();
        while (reader.canRead() && isIdChar(reader.peek())) {
            reader.skip();
        }
        String id = reader.getString().substring(start, reader.getCursor());
        return id.contains(":") ? id : "minecraft:" + id;
    }

    private static BlockInput readBlock(StringReader reader, boolean tags) throws CommandSyntaxException {
        int start = reader.getCursor();
        boolean tag = tags && reader.canRead() && reader.peek() == '#';
        if (tag) {
            reader.skip();
        }
        String id = readId(reader);
        if (!ArgumentValues.knownBlock(id, tag)) {
            reader.setCursor(start);
            throw (tag ? UNKNOWN_BLOCK_TAG : UNKNOWN_BLOCK).createWithContext(reader, id);
        }
        Map<String, String> properties = new LinkedHashMap<>();
        if (reader.canRead() && reader.peek() == '[') {
            reader.skip();
            reader.skipWhitespace();
            while (reader.canRead() && reader.peek() != ']') {
                String key = reader.readUnquotedString();
                reader.skipWhitespace();
                reader.expect('=');
                reader.skipWhitespace();
                properties.put(key, reader.readUnquotedString());
                reader.skipWhitespace();
                if (reader.canRead() && reader.peek() == ',') {
                    reader.skip();
                    reader.skipWhitespace();
                }
            }
            if (!reader.canRead()) {
                throw UNCLOSED_PROPERTIES.createWithContext(reader);
            }
            reader.skip();
        }
        Map<String, Object> nbt = null;
        if (reader.canRead() && reader.peek() == '{') {
            nbt = readCompound(reader);
        }
        return new BlockInput(id, tag, properties, nbt);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> readCompound(StringReader reader) throws CommandSyntaxException {
        int[] end = new int[1];
        Object v;
        try {
            v = Snbt.parsePrefix(reader.getString(), reader.getCursor(), end);
        } catch (IllegalArgumentException e) {
            throw BAD_NBT.createWithContext(reader);
        }
        if (!(v instanceof Map<?, ?>)) {
            throw BAD_NBT.createWithContext(reader);
        }
        reader.setCursor(end[0]);
        return (Map<String, Object>) v;
    }

    /** A block state with optional block entity data, as Vanilla's {@code block_state} argument reads it. */
    @Override
    public ArgumentType<BlockState> blockState() {
        return sent(org.openbukkit.abi.SoulCommands.ARG_BLOCK_STATE, false, new ArgumentType<>() {
            @Override
            public BlockState parse(StringReader reader) throws CommandSyntaxException {
                int start = reader.getCursor();
                BlockInput in = readBlock(reader, false);
                BlockState state = ArgumentValues.blockState(in.text(), in.nbt() == null ? Map.of() : in.nbt());
                if (state == null) {
                    reader.setCursor(start);
                    throw UNKNOWN_BLOCK.createWithContext(reader, in.text());
                }
                return state;
            }

            @Override
            public java.util.Collection<String> getExamples() {
                return List.of("stone", "minecraft:stone", "stone[foo=bar]", "foo{bar=baz}");
            }
        });
    }

    /** A block predicate as Vanilla's {@code block_predicate} argument reads it: a block or block tag, properties, NBT. */
    @Override
    public ArgumentType<BlockInWorldPredicate> blockInWorldPredicate() {
        return new ArgumentType<>() {
            @Override
            public BlockInWorldPredicate parse(StringReader reader) throws CommandSyntaxException {
                BlockInput in = readBlock(reader, true);
                return new BlockTest(in);
            }

            @Override
            public java.util.Collection<String> getExamples() {
                return List.of("stone", "minecraft:stone", "stone[foo=bar]", "#stone", "#stone[foo=bar]{baz=nbt}");
            }
        };
    }

    /** A parsed {@code block_predicate}, tested against blocks in a world. */
    private record BlockTest(BlockInput in) implements BlockInWorldPredicate {
        @Override
        public Result testBlock(org.bukkit.block.Block block, boolean loadChunks) {
            return ArgumentValues.test(block, loadChunks, in.id(), in.tag(), in.properties(), in.nbt());
        }
    }

    /** One component test of an item predicate: exists ({@code value} null) or equals; {@code negate} inverts it. */
    private record ComponentTest(String component, boolean negate, Object value) {
        boolean test(ItemStack item) {
            Object actual = ArgumentValues.component(item, component);
            boolean ok = value == null ? actual != null : value.equals(actual);
            return ok != negate;
        }
    }

    /**
     * An item predicate as Vanilla's {@code item_predicate} argument reads it: {@code *}, an
     * item or {@code #tag}, then component tests in brackets ({@code ,} for and, {@code |} for
     * or, {@code !} for not, {@code name} for presence, {@code name=value} for equality).
     */
    @Override
    public ArgumentType<ItemStackPredicate> itemStackPredicate() {
        return new ArgumentType<>() {
            @Override
            public ItemStackPredicate parse(StringReader reader) throws CommandSyntaxException {
                int start = reader.getCursor();
                boolean any = reader.canRead() && reader.peek() == '*';
                boolean tag = !any && reader.canRead() && reader.peek() == '#';
                String id = null;
                if (any || tag) {
                    reader.skip();
                }
                if (!any) {
                    id = readId(reader);
                    if (!ArgumentValues.knownItem(id, tag)) {
                        reader.setCursor(start);
                        throw (tag ? UNKNOWN_ITEM_TAG : UNKNOWN_ITEM).createWithContext(reader, id);
                    }
                }
                List<List<ComponentTest>> all = readTests(reader);
                String item = id;
                return stack -> stack != null
                        && (any || ArgumentValues.itemIs(stack, item, tag))
                        && all.stream().allMatch(or -> or.stream().anyMatch(t -> t.test(stack)));
            }

            @Override
            public java.util.Collection<String> getExamples() {
                return List.of("stick", "minecraft:stick", "#stick", "#stick{foo:'bar'}");
            }
        };
    }

    private static List<List<ComponentTest>> readTests(StringReader reader) throws CommandSyntaxException {
        List<List<ComponentTest>> all = new ArrayList<>();
        if (!reader.canRead() || reader.peek() != '[') {
            return all;
        }
        reader.skip();
        reader.skipWhitespace();
        List<ComponentTest> or = new ArrayList<>();
        while (reader.canRead() && reader.peek() != ']') {
            boolean negate = reader.peek() == '!';
            if (negate) {
                reader.skip();
            }
            String component = readId(reader);
            reader.skipWhitespace();
            Object value = null;
            if (reader.canRead() && reader.peek() == '~') {
                throw SUB_PREDICATES.createWithContext(reader);
            }
            if (reader.canRead() && reader.peek() == '=') {
                reader.skip();
                int[] end = new int[1];
                try {
                    value = Snbt.parsePrefix(reader.getString(), reader.getCursor(), end);
                } catch (IllegalArgumentException e) {
                    throw BAD_NBT.createWithContext(reader);
                }
                reader.setCursor(end[0]);
            }
            or.add(new ComponentTest(component, negate, value));
            reader.skipWhitespace();
            if (reader.canRead() && reader.peek() == '|') {
                reader.skip();
                reader.skipWhitespace();
                continue;
            }
            all.add(or);
            or = new ArrayList<>();
            if (reader.canRead() && reader.peek() == ',') {
                reader.skip();
                reader.skipWhitespace();
            } else if (!reader.canRead() || reader.peek() != ']') {
                throw BAD_ITEM.createWithContext(reader);
            }
        }
        reader.expect(']');
        return all;
    }

    /** A scoreboard criterion: a word up to the next space ({@code dummy}, {@code minecraft.used:minecraft.stick}). */
    @Override
    public ArgumentType<Criteria> objectiveCriteria() {
        return new ArgumentType<>() {
            @Override
            public Criteria parse(StringReader reader) throws CommandSyntaxException {
                int start = reader.getCursor();
                while (reader.canRead() && reader.peek() != ' ') {
                    reader.skip();
                }
                String name = reader.getString().substring(start, reader.getCursor());
                if (name.isEmpty()) {
                    throw UNKNOWN_CRITERION.createWithContext(reader, name);
                }
                return Bukkit.getScoreboardCriteria(name);
            }

            @Override
            public java.util.Collection<String> getExamples() {
                return List.of("foo", "foo.bar.baz", "minecraft:foo");
            }
        };
    }

    /** A chat message (the rest of the line); clients send no signature for plugin commands, so it is a system message. */
    @Override
    public ArgumentType<SignedMessageResolver> signedMessage() {
        return sent(org.openbukkit.abi.SoulCommands.ARG_GREEDY_STRING, false, new ArgumentType<>() {
            @Override
            public SignedMessageResolver parse(StringReader reader) {
                String text = reader.getRemaining();
                reader.setCursor(reader.getTotalLength());
                return new SignedMessageResolver() {
                    @Override
                    public String content() {
                        return text;
                    }

                    @Override
                    public CompletableFuture<SignedMessage> resolveSignedMessage(
                            String argument, CommandContext<CommandSourceStack> context) {
                        return CompletableFuture.completedFuture(SignedMessage.system(text, Component.text(text)));
                    }
                };
            }

            @Override
            public java.util.Collection<String> getExamples() {
                return List.of("Hello world!", "foo", "@e", "Hello @p :)");
            }
        });
    }

    static ItemStack readItem(StringReader reader) throws CommandSyntaxException {
        int start = reader.getCursor();
        while (reader.canRead() && isIdChar(reader.peek())) {
            reader.skip();
        }
        String id = reader.getString().substring(start, reader.getCursor());
        if (id.isEmpty()) {
            throw BAD_ITEM.createWithContext(reader);
        }
        Map<String, Object> components = new LinkedHashMap<>();
        if (reader.canRead() && reader.peek() == '[') {
            reader.skip();
            reader.skipWhitespace();
            while (reader.canRead() && reader.peek() != ']') {
                boolean removed = reader.peek() == '!';
                if (removed) {
                    reader.skip();
                }
                int keyStart = reader.getCursor();
                while (reader.canRead() && isIdChar(reader.peek())) {
                    reader.skip();
                }
                String key = reader.getString().substring(keyStart, reader.getCursor());
                if (key.isEmpty()) {
                    throw BAD_ITEM.createWithContext(reader);
                }
                if (!key.contains(":")) {
                    key = "minecraft:" + key;
                }
                reader.skipWhitespace();
                if (removed) {
                    components.put("!" + key, Map.of());
                } else {
                    reader.expect('=');
                    int[] end = new int[1];
                    try {
                        components.put(key, Snbt.parsePrefix(reader.getString(), reader.getCursor(), end));
                    } catch (IllegalArgumentException e) {
                        throw BAD_ITEM.createWithContext(reader);
                    }
                    reader.setCursor(end[0]);
                }
                reader.skipWhitespace();
                if (reader.canRead() && reader.peek() == ',') {
                    reader.skip();
                    reader.skipWhitespace();
                } else if (!reader.canRead() || reader.peek() != ']') {
                    throw BAD_ITEM.createWithContext(reader);
                }
            }
            reader.expect(']');
        }
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("id", id.contains(":") ? id : "minecraft:" + id);
        item.put("count", 1);
        if (!components.isEmpty()) {
            item.put("components", components);
        }
        VItemStack stack = VItemStack.fromSnbt(Snbt.write(item));
        if (stack.isEmpty()) {
            throw BAD_ITEM.createWithContext(reader);
        }
        return stack;
    }

    private static boolean isIdChar(char c) {
        return c >= 'a' && c <= 'z' || c >= '0' && c <= '9' || c == '_' || c == '-' || c == '.' || c == '/' || c == ':';
    }
}

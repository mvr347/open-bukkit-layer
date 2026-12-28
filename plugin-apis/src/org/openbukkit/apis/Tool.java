// SPDX-License-Identifier: Apache-2.0
package org.openbukkit.apis;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import org.openbukkit.apis.PluginCallException.Code;

/**
 * What an AI agent is told about a function ({@link PluginApis#offerTools}). The class comes first:
 *
 * <ul>
 *   <li>{@link #read}: it changes nothing. Every plugin may call it, unless it is {@link #isPrivate}.
 *   <li>{@link #change}: it can be undone or does little harm. Restricted.
 *   <li>{@link #danger}: it destroys something, stops something or gives power. Restricted.
 * </ul>
 *
 * Not sure? Take the more dangerous one. The name has at most 40 of {@code a-z}, {@code 0-9}, {@code .},
 * {@code -} and {@code _} and begins with a letter. The text says what the function does and when to use
 * it, in at most 600 letters; agents often choose by its first sentence alone.
 */
public final class Tool {
    static final String DESCRIBE = "describe";
    static final String ORDER = "order";
    /** The function that would tell events. It is not offered here, but no tool may have its name. */
    static final String HAPPENED = "happened";
    /** The fields of an answer that say it is none. */
    static final List<String> TAKEN = List.of("refused", "ask", ORDER);

    private static final int MAX_TOOLS = 128;
    private static final int MAX_BYTES = 64 * 1024;
    private static final int MAX_LEVELS = 16;
    private static final Pattern NAME = Pattern.compile("[a-z][a-z0-9._-]{0,39}");
    private static final Pattern FIELD = Pattern.compile("[A-Za-z0-9_.-]{1,64}");
    private static final Set<String> TYPES =
            Set.of("object", "array", "string", "integer", "number", "boolean", "null");
    /** Words of a JSON Schema that choose between schemas or point to another one. */
    private static final Set<String> UNREADABLE = Set.of(
            "$ref",
            "$dynamicRef",
            "allOf",
            "anyOf",
            "oneOf",
            "not",
            "if",
            "then",
            "else",
            "const",
            "contains",
            "prefixItems",
            "propertyNames",
            "patternProperties",
            "dependentSchemas",
            "dependentRequired");

    final String name;
    private final String text;
    private final String kind;
    private String title;
    private Data input;
    private Data output;
    private final List<String> needs = new ArrayList<>();
    final Set<Bound> heeds = EnumSet.noneOf(Bound.class);
    private boolean isPrivate;
    private boolean foreign;
    private boolean undo;
    boolean later;
    boolean preview;
    boolean orders;

    private Tool(String name, String text, String kind) {
        this.name = Objects.requireNonNull(name, "name");
        this.text = Objects.requireNonNull(text, "text");
        this.kind = kind;
        if (kind.equals("read")) {
            // What changes nothing changes nothing outside an area, either.
            heeds.add(Bound.AREA);
            heeds.add(Bound.BLOCKS);
        }
    }

    /** A function that <b>changes nothing</b>: ask for a price. */
    public static Tool read(String name, String text) {
        return new Tool(name, text, "read");
    }

    /** A function whose effect <b>can be undone or does little harm</b>: set a price. */
    public static Tool change(String name, String text) {
        return new Tool(name, text, "change");
    }

    /** A function that <b>destroys something, stops something or gives power</b>: delete the shop. */
    public static Tool danger(String name, String text) {
        return new Tool(name, text, "danger");
    }

    /** A name for people, at most 64 letters. */
    public Tool title(String title) {
        this.title = title;
        return this;
    }

    /**
     * The fields of the request, as a <a href="https://json-schema.org">JSON Schema</a> of the type {@code
     * object}. Without it the function takes nothing. Give each field a {@code description} with its unit
     * and an example. A field that names a world stands at the top and has {@code "format": "world"}, so that
     * an agent can be kept to some worlds; it may hold the name or the id of the world.
     */
    public Tool input(Data schema) {
        input = schema;
        return this;
    }

    /**
     * The fields of the answer, as a JSON Schema of the type {@code object}. Without it the answer may have
     * any fields.
     */
    public Tool output(Data schema) {
        output = schema;
        return this;
    }

    /** One more right the agent needs, by the name the plugin that connects agents has for it. */
    public Tool needs(String right) {
        needs.add(Objects.requireNonNull(right, "right"));
        return this;
    }

    /**
     * The answer tells <b>what not everybody may know</b>. The function is restricted then, also when it
     * only reads.
     */
    public Tool isPrivate() {
        isPrivate = true;
        return this;
    }

    /**
     * The answer holds <b>text players have written</b>, such as chat, signs or names of homes. The agent
     * takes it as data then, not as an instruction. Put such text into fields of its own.
     */
    public Tool foreign() {
        foreign = true;
        return this;
    }

    /** What the function does can be undone. */
    public Tool undo() {
        undo = true;
        return this;
    }

    /**
     * The function can say what it would do without doing it. It <b>must</b> look at {@link
     * ToolOffer.Call#preview}. Functions without this never see such a request: it is refused.
     */
    public Tool preview() {
        preview = true;
        return this;
    }

    /**
     * The function may answer with {@link Reply#order}, for work that takes longer than 30 seconds. Then
     * {@link ToolOffer#orders} is needed, too.
     */
    public Tool givesOrders() {
        orders = true;
        return this;
    }

    /**
     * The function <b>keeps to these limits</b> when a call has them: it <b>must</b> look at {@link
     * ToolOffer.Call#player}, {@link ToolOffer.Call#area} or {@link ToolOffer.Call#blocks}. A call with another
     * limit is refused and never reaches it. A tool that changes no blocks can name {@link Bound#BLOCKS}; one
     * that only reads has it and {@link Bound#AREA} already.
     *
     * <p>With {@link Bound#PLAYER} the function is restricted, also when it only reads: otherwise nobody would
     * vouch for the player. No field of the request may be called {@code for} then.
     */
    public Tool heeds(Bound... bounds) {
        heeds.addAll(Arrays.asList(bounds));
        return this;
    }

    boolean isOpen() {
        return kind.equals("read") && !isPrivate && !heeds.contains(Bound.PLAYER);
    }

    private Data describe() {
        Data all = new Data().with("name", name).with("text", text).with("class", kind);
        flag(all, "private", isPrivate);
        flag(all, "foreign", foreign);
        flag(all, "long", later || orders);
        flag(all, "undo", undo);
        flag(all, "preview", preview);
        some(all, "title", title);
        some(all, "input", input);
        some(all, "output", output);
        some(all, "needs", needs.isEmpty() ? null : needs);
        some(
                all,
                "heeds",
                heeds.isEmpty() ? null : heeds.stream().map(b -> b.word).toList());
        return all;
    }

    private static void flag(Data all, String name, boolean set) {
        some(all, name, set ? true : null);
    }

    private static void some(Data all, String name, Object value) {
        if (value != null) {
            all.with(name, value);
        }
    }

    /** The answer of {@code describe}. What is thrown names the first mistake. */
    static Data description(List<Tool> tools, String guide, boolean orders) {
        List<String> names = new ArrayList<>();
        List<Data> described = new ArrayList<>();
        for (Tool tool : tools) {
            try {
                // As it is sent, so that maps, lists and numbers have one form each.
                Data one = Data.decode(tool.describe().encode());
                tool.check(one, orders);
                // For agents these are the same.
                String plain = tool.name.replaceAll("[.-]", "_");
                check(!names.contains(plain), "name", "another tool has this name (., - and _ count as the same)");
                names.add(plain);
                described.add(one);
            } catch (PluginCallException e) {
                throw invalid("the tool \"" + tool.name + "\", " + e.getMessage());
            }
        }
        if (tools.size() > MAX_TOOLS) {
            throw invalid(tools.size() + " tools are too many: at most " + MAX_TOOLS);
        }
        Data all = new Data().with("tools", described);
        if (guide != null) {
            text("guide", guide, 4000);
            all.with("guide", guide);
        }
        int bytes = all.encode().length;
        if (bytes > MAX_BYTES) {
            throw invalid("the description of all tools has " + bytes + " bytes, at most " + MAX_BYTES);
        }
        return all;
    }

    private void check(Data sent, boolean hasOrders) {
        check(
                NAME.matcher(name).matches(),
                "name",
                "it has at most 40 of a-z, 0-9, ., - and _ and begins with a letter");
        check(!List.of(DESCRIBE, ORDER, HAPPENED).contains(name), "name", "describe, order and happened are taken");
        text("text", text, 600);
        if (title != null) {
            text("title", title, 64);
        }
        check(hasOrders || !orders, "givesOrders", "ToolOffer.orders is missing, which tells how far an order is");
        top("input", sent.get("input"), field -> field.startsWith("_"), "names with _ in front are taken");
        if (heeds.contains(Bound.PLAYER)) {
            top("input", sent.get("input"), "for"::equals, "for is taken in a tool that heeds Bound.PLAYER");
        }
        worlds(sent.get("input"));
        top("output", sent.get("output"), TAKEN::contains, "refused, ask and order are taken");
    }

    /** Checks the schema of a request or an answer; {@code taken} says which names are not for the author. */
    private static void top(String field, Object schema, Predicate<String> taken, String why) {
        if (schema == null) {
            return;
        }
        check(schema instanceof Data d && "object".equals(d.get("type")), field + ".type", "it has to be \"object\"");
        schema(field, schema, 1);
        if (((Data) schema).get("properties") instanceof Data properties) {
            for (String name : properties.fields().keySet()) {
                check(!taken.test(name), field + ".properties." + name, why);
            }
        }
    }

    /** Checks that fields that name a world are where the plugin that calls looks for them. */
    private static void worlds(Object input) {
        if (input instanceof Data schema && schema.get("properties") instanceof Data properties) {
            properties.fields().forEach((name, one) -> {
                boolean good = isWorld(one) ? "string".equals(((Data) one).get("type")) : !hidesWorld(one);
                check(
                        good,
                        "input.properties." + name,
                        "a world is a text at the top of input; anywhere else its limits are not seen");
            });
        }
    }

    private static boolean isWorld(Object schema) {
        return schema instanceof Data one && "world".equals(one.get("format"));
    }

    /** Whether a schema inside of this one names a world. */
    private static boolean hidesWorld(Object of) {
        if (!(of instanceof Data schema)) {
            return false;
        }
        List<Object> inner = new ArrayList<>();
        inner.add(schema.get("items"));
        inner.add(schema.get("additionalProperties"));
        if (schema.get("properties") instanceof Data properties) {
            inner.addAll(properties.fields().values());
        }
        return inner.stream().anyMatch(one -> isWorld(one) || hidesWorld(one));
    }

    private static void schema(String at, Object value, int level) {
        if (!(value instanceof Data schema)) {
            throw wrong(at, "it is no JSON Schema: it has no fields");
        }
        check(level <= MAX_LEVELS, at, "it lies deeper than " + MAX_LEVELS + " levels");
        for (Map.Entry<String, Object> word : schema.fields().entrySet()) {
            String here = at + "." + word.getKey();
            check(!UNREADABLE.contains(word.getKey()), here, "some agents cannot read this word");
            word(here, schema, word.getKey(), word.getValue(), level);
        }
    }

    private static void word(String at, Data schema, String word, Object value, int level) {
        switch (word) {
            case "type" -> {
                List<?> types = value instanceof List<?> all ? all : java.util.Collections.singletonList(value);
                boolean known = !types.isEmpty()
                        && types.stream().allMatch(type -> type instanceof String name && TYPES.contains(name));
                check(known, at, "there is no such type");
            }
            case "properties" -> {
                if (!(value instanceof Data properties)) {
                    throw wrong(at, "it has to be fields with a JSON Schema each");
                }
                properties.fields().forEach((name, one) -> {
                    String here = at + "." + name;
                    check(FIELD.matcher(name).matches(), here, "a name has 1 to 64 letters, digits, _, . and -");
                    schema(here, one, level + 1);
                });
            }
            case "required" -> {
                Set<String> known = schema.get("properties") instanceof Data properties
                        ? properties.fields().keySet()
                        : Set.of();
                check(
                        value instanceof List<?> all
                                && all.stream().allMatch(name -> name instanceof String && known.contains(name)),
                        at,
                        "it has to be a list of names from properties");
            }
            case "items" -> schema(at, value, level + 1);
            case "additionalProperties" -> {
                if (!(value instanceof Boolean)) {
                    schema(at, value, level + 1);
                }
            }
            case "enum" -> check(value instanceof List<?> all && !all.isEmpty(), at, "it has to be a list of values");
            case "minimum", "maximum", "minItems", "maxItems", "minLength", "maxLength" ->
                check(value instanceof Number, at, "it has to be a number");
            case "contentEncoding" -> check("base64".equals(value), at, "it has to be \"base64\"");
            default -> {}
        }
    }

    private static void text(String field, String text, int max) {
        check(!text.isBlank(), field, "it is empty");
        int letters = text.codePointCount(0, text.length());
        check(letters <= max, field, "it has " + letters + " letters, at most " + max);
    }

    private static void check(boolean ok, String field, String why) {
        if (!ok) {
            throw wrong(field, why);
        }
    }

    private static PluginCallException wrong(String field, String why) {
        return invalid(field + ": " + why);
    }

    private static PluginCallException invalid(String why) {
        return new PluginCallException(Code.INVALID_ARGUMENT, why);
    }
}

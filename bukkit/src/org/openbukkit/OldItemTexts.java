// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TextComponent;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;

/**
 * Names and lore that layers up to 0.1.53 stored from legacy strings, in Adventure's compact form instead
 * of {@link Texts#fromString}'s. A plugin's items that players got then stay similar to the ones it makes
 * now. Stored stacks are never rewritten for it: a component a plugin sets itself can have the same
 * compact form, and with another form it would look different (not italic) and no longer stack.
 */
final class OldItemTexts {
    private OldItemTexts() {}

    private static final String CUSTOM_NAME = "minecraft:custom_name";

    /** The components with texts of a stack, and those with stacks inside. */
    private static final List<String> TEXTS = List.of(CUSTOM_NAME, "minecraft:item_name", "minecraft:lore");

    private static final List<String> STACKS =
            List.of("minecraft:container", "minecraft:bundle_contents", "minecraft:charged_projectiles");

    /** Components no player can give a stack without a plugin or a command. */
    private static final Set<String> MARKS = Set.of(
            "minecraft:lore",
            "minecraft:item_name",
            "minecraft:item_model",
            "minecraft:custom_data",
            "minecraft:custom_model_data",
            "minecraft:tooltip_display",
            "minecraft:enchantment_glint_override",
            "minecraft:unbreakable",
            "minecraft:attribute_modifiers",
            "minecraft:max_stack_size");

    /** Whether two stacks' components are equal but for texts set as the same string then and now. */
    static boolean same(Map<String, Object> a, Map<String, Object> b) {
        if (Snbt.same(a, b)) {
            return true;
        }
        if (!a.keySet().equals(b.keySet())) {
            return false;
        }
        Map<String, Object> x = alike(a);
        return x != a && Snbt.same(x, alike(b));
    }

    /**
     * Which of two equal metas a stack has that takes both's items: the one with today's texts, always the
     * longer, so that a plugin's items of older layers stack again.
     */
    static VItemMeta toFill(VItemMeta has, VItemMeta added) {
        return Snbt.write(added.toComponents()).length()
                        > Snbt.write(has.toComponents()).length()
                ? added
                : has;
    }

    /** The components with one form for both forms of a text; the same map without any. Only to compare. */
    @SuppressWarnings("unchecked")
    static Map<String, Object> alike(Map<String, Object> components) {
        Map<String, Object> out = components;
        for (String id : TEXTS) {
            Object v = components.get(id);
            if (v == null) {
                continue;
            }
            Object text = v;
            if (v instanceof List<?> lines) {
                List<Object> all = new ArrayList<>(lines.size());
                lines.forEach(l -> all.add(codesOr(l)));
                text = all;
            } else {
                String codes = codes(v);
                // An anvil gives a plain name too: it alone never makes a stack a plugin's item.
                if (codes != null
                        && (id != CUSTOM_NAME
                                || codes.indexOf('§') >= 0
                                || components.keySet().stream().anyMatch(MARKS::contains))) {
                    text = codes;
                }
            }
            out = with(out, components, id, text);
        }
        for (String id : STACKS) {
            if (components.get(id) instanceof List<?> stacks) {
                List<Object> all = new ArrayList<>(stacks.size());
                stacks.forEach(s -> all.add(s instanceof Map<?, ?> m ? stack((Map<String, Object>) m) : s));
                out = with(out, components, id, all);
            }
        }
        return out;
    }

    /** A stack inside another, or a container's slot with its {@code item}. */
    @SuppressWarnings("unchecked")
    private static Map<String, Object> stack(Map<String, Object> stack) {
        String key = stack.get("item") instanceof Map<?, ?> ? "item" : "components";
        if (!(stack.get(key) instanceof Map<?, ?> inner)) {
            return stack;
        }
        Map<String, Object> m = (Map<String, Object>) inner;
        return with(stack, stack, key, key.equals("item") ? stack(m) : alike(m));
    }

    private static Map<String, Object> with(Map<String, Object> out, Map<String, Object> from, String key, Object v) {
        if (from.get(key) == v) {
            return out;
        }
        Map<String, Object> changed = out == from ? new LinkedHashMap<>(from) : out;
        changed.put(key, v);
        return changed;
    }

    /** {@link Texts#toLegacy} of an item's text: one of the old form reads as the same string set now does. */
    static String toLegacy(Component c) {
        List<Component> parts = c.children();
        if (!(c instanceof TextComponent text)
                || (parts.isEmpty() ? text.content().indexOf('.') < 0 : isNew(text, parts.get(0)))) {
            return Texts.toLegacy(c);
        }
        String codes = runs(TextNbt.of(c), true);
        return Texts.toLegacy(codes == null ? c : Texts.fromText(codes));
    }

    /** A quick look for the new form of a coloured text. */
    private static boolean isNew(TextComponent text, Component first) {
        return text.content().isEmpty()
                && first.style().decoration(TextDecoration.ITALIC) == TextDecoration.State.FALSE;
    }

    private static Object codesOr(Object text) {
        String codes = codes(text);
        return codes == null ? text : codes;
    }

    /** What both forms of a string show, as codes; null for a text of neither form. */
    private static String codes(Object text) {
        String old = runs(text, true);
        return old != null ? old : runs(text, false);
    }

    private static String runs(Object text, boolean old) {
        Runs out = new Runs(old);
        return (old || bare(text)) && out.add(text, "", 0, 0) ? out.codes.toString() : null;
    }

    /** The new form's outer part: nothing but its runs. */
    private static boolean bare(Object text) {
        return text instanceof Map<?, ?> m
                && m.size() == 2
                && "".equals(m.get("text"))
                && m.get("extra") instanceof List<?>;
    }

    /**
     * The runs of a text in one of the forms, equal ones joined and empty ones left out. The old form nests
     * parts and only turns decorations on; in the new one every coloured run says whether it is italic,
     * and web addresses are links.
     */
    private static final class Runs {
        final StringBuilder codes = new StringBuilder();
        private final boolean old;
        private String last = "";

        Runs(boolean old) {
            this.old = old;
        }

        boolean add(Object part, String color, int decorations, int depth) {
            if (part instanceof String s) {
                run(s, color, decorations);
                return true;
            }
            if (!(part instanceof Map<?, ?> m) || !(m.get("text") instanceof String text)) {
                return false;
            }
            for (var e : m.entrySet()) {
                Object v = e.getValue();
                switch (String.valueOf(e.getKey())) {
                    case "text" -> {}
                    case "extra" -> {
                        if (!(v instanceof List<?>) || !old && depth > 0) return false;
                    }
                    case "color" -> {
                        color = color(v);
                        if (color == null || !old && !m.containsKey("italic")) return false;
                    }
                    case "click_event" -> {
                        if (old || !link(v, text)) return false;
                    }
                    default -> {
                        int i = Texts.decoration(String.valueOf(e.getKey()));
                        boolean on = Boolean.TRUE.equals(v) || v instanceof Number n && n.intValue() != 0;
                        if (i < 0 || old && !on) return false;
                        decorations = on ? decorations | 1 << i : decorations & ~(1 << i);
                    }
                }
            }
            run(text, color, decorations);
            if (m.get("extra") instanceof List<?> extra) {
                for (Object child : extra) {
                    if (!add(child, color, decorations, depth + 1)) return false;
                }
            }
            return true;
        }

        private void run(String text, String color, int decorations) {
            if (text.isEmpty()) {
                return;
            }
            String style = color + Texts.decorationCodes(decorations);
            if (!style.equals(last)) {
                codes.append(color.isEmpty() && !last.isEmpty() ? "§r" : "").append(style);
                last = style;
            }
            codes.append(text);
        }

        private static String color(Object v) {
            if (!(v instanceof String s)) {
                return null;
            }
            if (!s.startsWith("#")) {
                NamedTextColor named = NamedTextColor.NAMES.value(s);
                return named == null ? null : Texts.toLegacy(Component.text("", named));
            }
            StringBuilder hex = new StringBuilder("§x");
            s.substring(1)
                    .toLowerCase(java.util.Locale.ROOT)
                    .chars()
                    .forEach(d -> hex.append('§').append((char) d));
            return hex.toString();
        }

        /** The link {@link Texts#fromString} gives a web address. */
        private static boolean link(Object click, String text) {
            return click instanceof Map<?, ?> m
                    && "open_url".equals(m.get("action"))
                    && m.get("url") instanceof String url
                    && url.endsWith(text);
        }
    }
}

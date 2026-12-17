// SPDX-License-Identifier: GPL-3.0-only
package dev.soulshale.bukkit;

import dev.soulshale.jvm.Native;
import dev.soulshale.jvm.abi.SsCore;
import dev.soulshale.jvm.abi.SsRecipes;
import java.lang.foreign.MemorySegment;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.Keyed;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Registry;
import org.bukkit.Tag;
import org.bukkit.inventory.BlastingRecipe;
import org.bukkit.inventory.CampfireRecipe;
import org.bukkit.inventory.CookingRecipe;
import org.bukkit.inventory.CraftingRecipe;
import org.bukkit.inventory.FurnaceRecipe;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.Recipe;
import org.bukkit.inventory.RecipeChoice;
import org.bukkit.inventory.ShapedRecipe;
import org.bukkit.inventory.ShapelessRecipe;
import org.bukkit.inventory.SmithingTransformRecipe;
import org.bukkit.inventory.SmithingTrimRecipe;
import org.bukkit.inventory.SmokingRecipe;
import org.bukkit.inventory.StonecuttingRecipe;
import org.bukkit.inventory.TransmuteRecipe;
import org.bukkit.inventory.recipe.CookingBookCategory;
import org.bukkit.inventory.recipe.CraftingBookCategory;

import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_FLOAT;
import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;

/**
 * The server's recipes ({@code soulshale.recipes}): plugins' recipes go into the server's recipe
 * manager as recipe records, so players craft them like data pack recipes; recipes of the server
 * read back as Bukkit's recipe classes; players discover and forget recipes.
 */
final class VRecipes {
    private VRecipes() {}

    static boolean available() {
        return SsRecipes.available();
    }

    private static void require() {
        if (!available()) {
            throw new UnsupportedOperationException("Soulshale: the server does not offer recipes to plugins");
        }
    }

    // ----- Bukkit recipe -> record

    /** A recipe the record cannot carry (an exact item choice); the message says why. */
    static final class Unsupported extends IllegalArgumentException {
        Unsupported(String why) {
            super(why);
        }
    }

    /** Whether any registered recipe uses {@link RecipeChoice.ExactChoice}. */
    static volatile boolean hasExactChoiceRecipes;

    static MemorySegment ingredient(Native.Scratch s, MemorySegment at, RecipeChoice choice) {
        List<String> items = new ArrayList<>();
        if (choice instanceof RecipeChoice.MaterialChoice m) {
            for (Material mat : m.getChoices()) {
                items.add(mat.getKey().toString());
            }
        } else if (choice instanceof RecipeChoice.ExactChoice ex) {
            hasExactChoiceRecipes = true;
            for (ItemStack stack : ex.getChoices()) {
                if (stack != null && !stack.isEmpty()) {
                    String key = stack.getType().getKey().toString();
                    if (!items.contains(key)) {
                        items.add(key);
                    }
                }
            }
        } else if (choice != null && choice != RecipeChoice.empty()) {
            throw new Unsupported("recipe choices other than materials (" + choice.getClass().getSimpleName()
                    + ") are not supported yet");
        }
        MemorySegment data = s.alloc(Math.max(1, items.size()) * SsRecipes.RecipeChoice.SIZE);
        for (int i = 0; i < items.size(); i++) {
            MemorySegment c = data.asSlice(i * SsRecipes.RecipeChoice.SIZE, SsRecipes.RecipeChoice.SIZE);
            c.set(JAVA_INT, SsRecipes.RecipeChoice.kind, SsRecipes.choice_kind.ITEM);
            MemorySegment.copy(s.str(items.get(i)), 0, c, SsRecipes.RecipeChoice.key, SsCore.Str.SIZE);
        }
        at.set(ADDRESS, SsRecipes.RecipeIngredient.choices + SsCore.Items.ptr, data);
        at.set(JAVA_LONG, SsRecipes.RecipeIngredient.choices + SsCore.Items.len, items.size());
        return at;
    }

    /** Validates {@link RecipeChoice.ExactChoice} ingredients against the crafting matrix. */
    static boolean matchesExactChoices(Recipe recipe, ItemStack[] matrix) {
        if (recipe instanceof ShapedRecipe sr) {
            Map<Character, RecipeChoice> map = sr.getChoiceMap();
            boolean hasExact = false;
            for (RecipeChoice c : map.values()) {
                if (c instanceof RecipeChoice.ExactChoice) {
                    hasExact = true;
                    break;
                }
            }
            if (!hasExact) {
                return true;
            }
            String[] shape = sr.getShape();
            int side = matrix.length == 4 ? 2 : 3;
            int rows = shape.length;
            int cols = rows > 0 ? shape[0].length() : 0;
            if (rows > side || cols > side) {
                return false;
            }
            for (int rOff = 0; rOff <= side - rows; rOff++) {
                for (int cOff = 0; cOff <= side - cols; cOff++) {
                    if (matchesShapedAt(shape, map, matrix, side, rOff, cOff, false)
                            || matchesShapedAt(shape, map, matrix, side, rOff, cOff, true)) {
                        return true;
                    }
                }
            }
            return false;
        }
        if (recipe instanceof ShapelessRecipe sl) {
            List<RecipeChoice> choices = sl.getChoiceList();
            boolean hasExact = false;
            for (RecipeChoice c : choices) {
                if (c instanceof RecipeChoice.ExactChoice) {
                    hasExact = true;
                    break;
                }
            }
            if (!hasExact) {
                return true;
            }
            List<ItemStack> items = new ArrayList<>();
            for (ItemStack item : matrix) {
                if (item != null && !item.isEmpty()) {
                    items.add(item);
                }
            }
            if (items.size() != choices.size()) {
                return false;
            }
            return matchesShapeless(choices, items, 0, new boolean[items.size()]);
        }
        return true;
    }

    private static boolean matchesShapedAt(String[] shape, Map<Character, RecipeChoice> map,
            ItemStack[] matrix, int side, int rOff, int cOff, boolean mirror) {
        int rows = shape.length;
        int cols = rows > 0 ? shape[0].length() : 0;
        for (int r = 0; r < side; r++) {
            for (int c = 0; c < side; c++) {
                ItemStack item = matrix[r * side + c];
                boolean empty = item == null || item.isEmpty();
                int sr = r - rOff;
                int sc = c - cOff;
                if (sr < 0 || sr >= rows || sc < 0 || sc >= cols) {
                    if (!empty) {
                        return false;
                    }
                    continue;
                }
                char ch = shape[sr].charAt(mirror ? cols - 1 - sc : sc);
                RecipeChoice choice = map.get(ch);
                if (choice == null || choice == RecipeChoice.empty()) {
                    if (!empty) {
                        return false;
                    }
                } else if (empty || !choice.test(item)) {
                    return false;
                }
            }
        }
        return true;
    }

    private static boolean matchesShapeless(List<RecipeChoice> choices, List<ItemStack> items,
            int idx, boolean[] used) {
        if (idx == choices.size()) {
            return true;
        }
        RecipeChoice choice = choices.get(idx);
        for (int i = 0; i < items.size(); i++) {
            if (!used[i] && choice.test(items.get(i))) {
                used[i] = true;
                if (matchesShapeless(choices, items, idx + 1, used)) {
                    return true;
                }
                used[i] = false;
            }
        }
        return false;
    }

    private static void ingredients(Native.Scratch s, MemorySegment rec, List<RecipeChoice> choices) {
        MemorySegment data = s.alloc(Math.max(1, choices.size()) * SsRecipes.RecipeIngredient.SIZE);
        for (int i = 0; i < choices.size(); i++) {
            ingredient(s, data.asSlice(i * SsRecipes.RecipeIngredient.SIZE, SsRecipes.RecipeIngredient.SIZE), choices.get(i));
        }
        rec.set(ADDRESS, SsRecipes.Recipe.ingredients + SsCore.Items.ptr, data);
        rec.set(JAVA_LONG, SsRecipes.Recipe.ingredients + SsCore.Items.len, choices.size());
    }

    private static void str(Native.Scratch s, MemorySegment rec, long offset, String value) {
        MemorySegment.copy(s.str(value == null ? "" : value), 0, rec, offset, SsCore.Str.SIZE);
    }

    private static int category(CraftingBookCategory c) {
        return switch (c == null ? CraftingBookCategory.MISC : c) {
            case BUILDING -> SsRecipes.recipe_category.BUILDING;
            case REDSTONE -> SsRecipes.recipe_category.REDSTONE;
            case EQUIPMENT -> SsRecipes.recipe_category.EQUIPMENT;
            default -> SsRecipes.recipe_category.MISC;
        };
    }

    private static int category(CookingBookCategory c) {
        return switch (c == null ? CookingBookCategory.MISC : c) {
            case FOOD -> SsRecipes.recipe_category.FOOD;
            case BLOCKS -> SsRecipes.recipe_category.BLOCKS;
            default -> SsRecipes.recipe_category.MISC;
        };
    }

    @SuppressWarnings("deprecation")
    private static String trimPattern(SmithingTrimRecipe r) {
        return r.getTrimPattern() == null ? "" : r.getTrimPattern().getKey().toString();
    }

    /**
     * A recipe as its record, its result as a new stack handle in {@code result[0]} (the caller
     * releases it); {@link Unsupported} for a recipe the record cannot carry.
     */
    static MemorySegment record(Native.Scratch s, Recipe recipe, long[] result) {
        return record(s, recipe, result, out -> Api.stack(VItemStack.snbt(out)));
    }

    /** {@link #record(Native.Scratch, Recipe, long[])} with the result's handle from {@code stacks}. */
    static MemorySegment record(Native.Scratch s, Recipe recipe, long[] result, java.util.function.ToLongFunction<ItemStack> stacks) {
        // First: making the result's handle may call the server through the scratch memory,
        // which would overwrite the record built in it.
        ItemStack out = recipe instanceof SmithingTrimRecipe ? ItemStack.empty() : recipe.getResult();
        result[0] = out == null || out.isEmpty() ? SsCore.item_stack.EMPTY : stacks.applyAsLong(out);
        MemorySegment rec = s.alloc(SsRecipes.Recipe.SIZE);
        rec.fill((byte) 0);
        rec.set(JAVA_INT, SsRecipes.Recipe.size, (int) SsRecipes.Recipe.SIZE);
        str(s, rec, SsRecipes.Recipe.key, ((Keyed) recipe).getKey().toString());
        str(s, rec, SsRecipes.Recipe.group, "");
        str(s, rec, SsRecipes.Recipe.trim_pattern, "");
        rec.set(JAVA_INT, SsRecipes.Recipe.show_notification, 1);
        int type;
        switch (recipe) {
            case ShapedRecipe r -> {
                type = SsRecipes.recipe_type.SHAPED;
                rec.set(JAVA_INT, SsRecipes.Recipe.category, category(r.getCategory()));
                str(s, rec, SsRecipes.Recipe.group, r.getGroup());
                // As Bukkit: a symbol without an ingredient is an empty slot.
                Map<Character, RecipeChoice> choices = r.getChoiceMap();
                String[] shape = r.getShape().clone();
                for (int i = 0; i < shape.length; i++) {
                    StringBuilder row = new StringBuilder(shape[i]);
                    for (int j = 0; j < row.length(); j++) {
                        if (choices.get(row.charAt(j)) == null) {
                            row.setCharAt(j, ' ');
                        }
                    }
                    shape[i] = row.toString();
                }
                MemorySegment rows = s.alloc(Math.max(1, shape.length) * SsCore.Str.SIZE);
                for (int i = 0; i < shape.length; i++) {
                    MemorySegment.copy(s.str(shape[i]), 0, rows, i * SsCore.Str.SIZE, SsCore.Str.SIZE);
                }
                rec.set(ADDRESS, SsRecipes.Recipe.pattern + SsCore.Items.ptr, rows);
                rec.set(JAVA_LONG, SsRecipes.Recipe.pattern + SsCore.Items.len, shape.length);
                List<Map.Entry<Character, RecipeChoice>> keys = new ArrayList<>();
                choices.forEach((c, choice) -> {
                    if (choice != null) {
                        keys.add(Map.entry(c, choice));
                    }
                });
                MemorySegment data = s.alloc(Math.max(1, keys.size()) * SsRecipes.PatternKey.SIZE);
                for (int i = 0; i < keys.size(); i++) {
                    MemorySegment k = data.asSlice(i * SsRecipes.PatternKey.SIZE, SsRecipes.PatternKey.SIZE);
                    k.set(JAVA_INT, SsRecipes.PatternKey.symbol, keys.get(i).getKey());
                    ingredient(s, k.asSlice(SsRecipes.PatternKey.ingredient, SsRecipes.RecipeIngredient.SIZE), keys.get(i).getValue());
                }
                rec.set(ADDRESS, SsRecipes.Recipe.keys + SsCore.Items.ptr, data);
                rec.set(JAVA_LONG, SsRecipes.Recipe.keys + SsCore.Items.len, keys.size());
            }
            case ShapelessRecipe r -> {
                type = SsRecipes.recipe_type.SHAPELESS;
                rec.set(JAVA_INT, SsRecipes.Recipe.category, category(r.getCategory()));
                str(s, rec, SsRecipes.Recipe.group, r.getGroup());
                ingredients(s, rec, r.getChoiceList());
            }
            case TransmuteRecipe r -> {
                type = SsRecipes.recipe_type.TRANSMUTE;
                rec.set(JAVA_INT, SsRecipes.Recipe.category, category(r.getCategory()));
                str(s, rec, SsRecipes.Recipe.group, r.getGroup());
                ingredients(s, rec, List.of(r.getInput(), r.getMaterial()));
            }
            case CookingRecipe<?> r -> {
                type = r instanceof BlastingRecipe ? SsRecipes.recipe_type.BLASTING
                        : r instanceof SmokingRecipe ? SsRecipes.recipe_type.SMOKING
                        : r instanceof CampfireRecipe ? SsRecipes.recipe_type.CAMPFIRE_COOKING : SsRecipes.recipe_type.SMELTING;
                rec.set(JAVA_INT, SsRecipes.Recipe.category, category(r.getCategory()));
                str(s, rec, SsRecipes.Recipe.group, r.getGroup());
                ingredients(s, rec, List.of(r.getInputChoice()));
                rec.set(JAVA_FLOAT, SsRecipes.Recipe.experience, r.getExperience());
                rec.set(JAVA_INT, SsRecipes.Recipe.cooking_time, r.getCookingTime());
            }
            case StonecuttingRecipe r -> {
                type = SsRecipes.recipe_type.STONECUTTING;
                str(s, rec, SsRecipes.Recipe.group, r.getGroup());
                ingredients(s, rec, List.of(r.getInputChoice()));
            }
            case SmithingTrimRecipe r -> {
                type = SsRecipes.recipe_type.SMITHING_TRIM;
                ingredients(s, rec, List.of(r.getTemplate(), r.getBase(), r.getAddition()));
                str(s, rec, SsRecipes.Recipe.trim_pattern, trimPattern(r));
            }
            case SmithingTransformRecipe r -> {
                type = SsRecipes.recipe_type.SMITHING_TRANSFORM;
                ingredients(s, rec, List.of(r.getTemplate(), r.getBase(), r.getAddition()));
            }
            default -> throw new Unsupported("recipes of type " + recipe.getClass().getSimpleName() + " are not supported yet");
        }
        rec.set(JAVA_INT, SsRecipes.Recipe.recipe_type, type);
        rec.set(JAVA_LONG, SsRecipes.Recipe.result, result[0]);
        return rec;
    }

    // ----- Record -> Bukkit recipe

    private static String string(MemorySegment rec, long offset) {
        return Native.string(rec.asSlice(offset, SsCore.Str.SIZE));
    }

    static RecipeChoice choice(MemorySegment ingredient) {
        long n = ingredient.get(JAVA_LONG, SsRecipes.RecipeIngredient.choices + SsCore.Items.len);
        if (n == 0) {
            return RecipeChoice.empty();
        }
        MemorySegment data = ingredient.get(ADDRESS, SsRecipes.RecipeIngredient.choices + SsCore.Items.ptr)
                .reinterpret(n * SsRecipes.RecipeChoice.SIZE);
        List<Material> materials = new ArrayList<>();
        for (long i = 0; i < n; i++) {
            MemorySegment c = data.asSlice(i * SsRecipes.RecipeChoice.SIZE, SsRecipes.RecipeChoice.SIZE);
            NamespacedKey key = NamespacedKey.fromString(string(c, SsRecipes.RecipeChoice.key));
            if (key == null) {
                continue;
            }
            if (c.get(JAVA_INT, SsRecipes.RecipeChoice.kind) == SsRecipes.choice_kind.TAG) {
                Tag<Material> tag = Bukkit.getTag(Tag.REGISTRY_ITEMS, key, Material.class);
                if (tag != null) {
                    materials.addAll(tag.getValues());
                }
            } else {
                Material m = Material.matchMaterial(key.toString());
                if (m != null) {
                    materials.add(m);
                }
            }
        }
        return materials.isEmpty() ? RecipeChoice.empty() : new RecipeChoice.MaterialChoice(materials);
    }

    private static List<RecipeChoice> ingredients(MemorySegment rec) {
        long n = rec.get(JAVA_LONG, SsRecipes.Recipe.ingredients + SsCore.Items.len);
        List<RecipeChoice> out = new ArrayList<>();
        if (n > 0) {
            MemorySegment data = rec.get(ADDRESS, SsRecipes.Recipe.ingredients + SsCore.Items.ptr)
                    .reinterpret(n * SsRecipes.RecipeIngredient.SIZE);
            for (long i = 0; i < n; i++) {
                out.add(choice(data.asSlice(i * SsRecipes.RecipeIngredient.SIZE, SsRecipes.RecipeIngredient.SIZE)));
            }
        }
        return out;
    }

    private static <E extends Enum<E>> E category(int code, Class<E> type, E fallback) {
        String name = switch (code) {
            case SsRecipes.recipe_category.BUILDING -> "BUILDING";
            case SsRecipes.recipe_category.REDSTONE -> "REDSTONE";
            case SsRecipes.recipe_category.EQUIPMENT -> "EQUIPMENT";
            case SsRecipes.recipe_category.FOOD -> "FOOD";
            case SsRecipes.recipe_category.BLOCKS -> "BLOCKS";
            default -> "MISC";
        };
        try {
            return Enum.valueOf(type, name);
        } catch (IllegalArgumentException e) {
            return fallback;
        }
    }

    private static RecipeChoice at(List<RecipeChoice> l, int i) {
        return i < l.size() ? l.get(i) : RecipeChoice.empty();
    }

    /** A recipe record as Bukkit's recipe; null for a special recipe Bukkit has no class for. */
    @SuppressWarnings("deprecation")
    static Recipe recipe(NamespacedKey key, MemorySegment rec, ItemStack result) {
        int type = rec.get(JAVA_INT, SsRecipes.Recipe.recipe_type);
        int cat = rec.get(JAVA_INT, SsRecipes.Recipe.category);
        String group = string(rec, SsRecipes.Recipe.group);
        List<RecipeChoice> in = ingredients(rec);
        switch (type) {
            case SsRecipes.recipe_type.SHAPED -> {
                ShapedRecipe r = new ShapedRecipe(key, result);
                long rows = rec.get(JAVA_LONG, SsRecipes.Recipe.pattern + SsCore.Items.len);
                MemorySegment data = rec.get(ADDRESS, SsRecipes.Recipe.pattern + SsCore.Items.ptr).reinterpret(rows * SsCore.Str.SIZE);
                String[] shape = new String[(int) rows];
                for (int i = 0; i < rows; i++) {
                    shape[i] = Native.string(data.asSlice(i * SsCore.Str.SIZE, SsCore.Str.SIZE));
                }
                r.shape(shape);
                long n = rec.get(JAVA_LONG, SsRecipes.Recipe.keys + SsCore.Items.len);
                MemorySegment keys = rec.get(ADDRESS, SsRecipes.Recipe.keys + SsCore.Items.ptr).reinterpret(n * SsRecipes.PatternKey.SIZE);
                for (long i = 0; i < n; i++) {
                    MemorySegment k = keys.asSlice(i * SsRecipes.PatternKey.SIZE, SsRecipes.PatternKey.SIZE);
                    char symbol = (char) k.get(JAVA_INT, SsRecipes.PatternKey.symbol);
                    RecipeChoice c = choice(k.asSlice(SsRecipes.PatternKey.ingredient, SsRecipes.RecipeIngredient.SIZE));
                    if (c != RecipeChoice.empty() && String.join("", shape).indexOf(symbol) >= 0) {
                        r.setIngredient(symbol, c);
                    }
                }
                r.setGroup(group);
                r.setCategory(category(cat, CraftingBookCategory.class, CraftingBookCategory.MISC));
                return r;
            }
            case SsRecipes.recipe_type.SHAPELESS -> {
                ShapelessRecipe r = new ShapelessRecipe(key, result);
                for (RecipeChoice c : in) {
                    if (c != RecipeChoice.empty()) {
                        r.addIngredient(c);
                    }
                }
                r.setGroup(group);
                r.setCategory(category(cat, CraftingBookCategory.class, CraftingBookCategory.MISC));
                return r;
            }
            case SsRecipes.recipe_type.TRANSMUTE -> {
                TransmuteRecipe r = new TransmuteRecipe(key, result.getType(), at(in, 0), at(in, 1));
                r.setGroup(group);
                r.setCategory(category(cat, CraftingBookCategory.class, CraftingBookCategory.MISC));
                return r;
            }
            case SsRecipes.recipe_type.SMELTING, SsRecipes.recipe_type.BLASTING, SsRecipes.recipe_type.SMOKING,
                    SsRecipes.recipe_type.CAMPFIRE_COOKING -> {
                float xp = rec.get(JAVA_FLOAT, SsRecipes.Recipe.experience);
                int time = rec.get(JAVA_INT, SsRecipes.Recipe.cooking_time);
                CookingRecipe<?> r = switch (type) {
                    case SsRecipes.recipe_type.BLASTING -> new BlastingRecipe(key, result, at(in, 0), xp, time);
                    case SsRecipes.recipe_type.SMOKING -> new SmokingRecipe(key, result, at(in, 0), xp, time);
                    case SsRecipes.recipe_type.CAMPFIRE_COOKING -> new CampfireRecipe(key, result, at(in, 0), xp, time);
                    default -> new FurnaceRecipe(key, result, at(in, 0), xp, time);
                };
                r.setGroup(group);
                r.setCategory(category(cat, CookingBookCategory.class, CookingBookCategory.MISC));
                return r;
            }
            case SsRecipes.recipe_type.STONECUTTING -> {
                StonecuttingRecipe r = new StonecuttingRecipe(key, result, at(in, 0));
                r.setGroup(group);
                return r;
            }
            case SsRecipes.recipe_type.SMITHING_TRANSFORM -> {
                return new SmithingTransformRecipe(key, result, at(in, 0), at(in, 1), at(in, 2));
            }
            case SsRecipes.recipe_type.SMITHING_TRIM -> {
                NamespacedKey pattern = NamespacedKey.fromString(string(rec, SsRecipes.Recipe.trim_pattern));
                var trim = pattern == null ? null : Registry.TRIM_PATTERN.get(pattern);
                return trim == null ? new SmithingTrimRecipe(key, at(in, 0), at(in, 1), at(in, 2))
                        : new SmithingTrimRecipe(key, at(in, 0), at(in, 1), at(in, 2), trim);
            }
            default -> {
                return null;
            }
        }
    }

    // ----- Calls

    /** The ids of all recipes. */
    static List<String> ids() {
        require();
        List<String> out = Native.strings(sink -> SsRecipes.list(Native.plugin, sink));
        return out == null ? List.of() : out;
    }

    /** A recipe of the server as Bukkit's recipe; null for none or a special one. */
    static Recipe get(NamespacedKey key) {
        require();
        var s = Native.scratch();
        Recipe[] out = new Recipe[1];
        Native.forEach(sink -> SsRecipes.info(Native.plugin, s.str(key.toString()), sink), rec -> {
            String snbt = Api.take(rec.get(JAVA_LONG, SsRecipes.Recipe.result));
            ItemStack result = snbt.isEmpty() ? ItemStack.empty() : VItemStack.fromSnbt(snbt);
            out[0] = recipe(key, rec, result);
        });
        return out[0];
    }

    /** Whether the server has a recipe of this id (special ones included). */
    static boolean has(NamespacedKey key) {
        require();
        var s = Native.scratch();
        return Native.forEach(sink -> SsRecipes.info(Native.plugin, s.str(key.toString()), sink),
                rec -> Api.release(rec.get(JAVA_LONG, SsRecipes.Recipe.result))) == SsCore.status.OK;
    }

    /** Adds a recipe; false when one of its id exists. */
    static boolean add(Recipe recipe) {
        require();
        var s = Native.scratch();
        long[] result = {SsCore.item_stack.EMPTY};
        try {
            MemorySegment rec = record(s, recipe, result);
            MemorySegment out = s.alloc(4);
            int status = SsRecipes.add(Native.plugin, rec, out);
            if (status == SsCore.status.INVALID_ARGUMENT) {
                throw new IllegalArgumentException("The server rejects the recipe " + ((Keyed) recipe).getKey() + ": "
                        + Native.lastError());
            }
            Ctx.check(status, "add recipe");
            return out.get(JAVA_INT, 0) != 0;
        } finally {
            Api.release(result[0]);
        }
    }

    /** Removes a recipe a plugin added; false when there is none. */
    static boolean remove(NamespacedKey key) {
        require();
        var s = Native.scratch();
        MemorySegment out = s.alloc(4);
        return SsRecipes.remove(Native.plugin, s.str(key.toString()), out) == SsCore.status.OK && out.get(JAVA_INT, 0) != 0;
    }

    /** Discovers or forgets a recipe for a player; false when it changed nothing. */
    static boolean discover(UUID player, NamespacedKey key, boolean discovered) {
        require();
        var s = Native.scratch();
        MemorySegment out = s.alloc(4);
        int status = SsRecipes.discover(Ctx.current(), s.uuid(player), s.str(key.toString()), discovered ? 1 : 0, out);
        if (status == SsCore.status.NOT_FOUND) {
            return false;
        }
        Ctx.check(status, "discover recipe");
        return out.get(JAVA_INT, 0) != 0;
    }

    /** The recipes a player has discovered. */
    static List<NamespacedKey> discovered(UUID player) {
        require();
        var s = Native.scratch();
        List<String> ids = Native.strings(sink -> SsRecipes.discovered(Ctx.current(), s.uuid(player), sink));
        List<NamespacedKey> out = new ArrayList<>();
        for (String id : ids == null ? List.<String>of() : ids) {
            NamespacedKey k = NamespacedKey.fromString(id.toLowerCase(Locale.ROOT));
            if (k != null) {
                out.add(k);
            }
        }
        return out;
    }
}

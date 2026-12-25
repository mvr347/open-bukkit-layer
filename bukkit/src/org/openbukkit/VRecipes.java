// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_FLOAT;
import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;

import java.lang.foreign.MemorySegment;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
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
import org.openbukkit.abi.SoulCore;
import org.openbukkit.abi.SoulRecipes;
import org.openbukkit.jvm.Native;

/**
 * The server's recipes ({@code soulshale.recipes}): plugins' recipes go into the server's recipe
 * manager as recipe records, so players craft them like data pack recipes; recipes of the server
 * read back as Bukkit's recipe classes; players discover and forget recipes.
 */
final class VRecipes {
    private VRecipes() {}

    static boolean available() {
        return SoulRecipes.available();
    }

    private static void require() {
        if (!available()) {
            throw new UnsupportedOperationException("Open Bukkit Layer: the server does not offer recipes to plugins");
        }
    }

    // ----- Bukkit recipe -> record

    /** A recipe the record cannot carry; the message says why. */
    static final class Unsupported extends IllegalArgumentException {
        Unsupported(String why) {
            super(why);
        }
    }

    /** {@link #ingredient(Native.Scratch, MemorySegment, RecipeChoice, List)} without exact choices. */
    static MemorySegment ingredient(Native.Scratch s, MemorySegment at, RecipeChoice choice) {
        return ingredient(s, at, choice, null);
    }

    /**
     * An ingredient as its record; an exact choice's stacks as their SNBT {@code exact} (made
     * before the record: making it may call the server through the scratch memory).
     */
    static MemorySegment ingredient(Native.Scratch s, MemorySegment at, RecipeChoice choice, List<String> exact) {
        List<String> items = new ArrayList<>();
        int kind = SoulRecipes.CHOICE_KIND_ITEM;
        if (choice instanceof RecipeChoice.MaterialChoice m) {
            for (Material mat : m.getChoices()) {
                items.add(mat.getKey().toString());
            }
        } else if (choice instanceof RecipeChoice.ExactChoice && exact != null) {
            kind = SoulRecipes.CHOICE_KIND_STACK;
            items.addAll(exact);
        } else if (choice != null && choice != RecipeChoice.empty()) {
            throw new Unsupported("recipe choices other than materials and exact stacks ("
                    + choice.getClass().getSimpleName() + ") are not supported");
        }
        MemorySegment data = s.alloc(Math.max(1, items.size()) * SoulRecipes.RecipeChoice.SIZE);
        for (int i = 0; i < items.size(); i++) {
            MemorySegment c = data.asSlice(i * SoulRecipes.RecipeChoice.SIZE, SoulRecipes.RecipeChoice.SIZE);
            c.set(JAVA_INT, SoulRecipes.RecipeChoice.kind, kind);
            MemorySegment.copy(s.str(items.get(i)), 0, c, SoulRecipes.RecipeChoice.key, SoulCore.Str.SIZE);
        }
        at.set(ADDRESS, SoulRecipes.RecipeIngredient.choices + SoulCore.Items.ptr, data);
        at.set(JAVA_LONG, SoulRecipes.RecipeIngredient.choices + SoulCore.Items.len, items.size());
        return at;
    }

    /** The ingredients of a recipe other than a shaped one, in the order of its record. */
    private static List<RecipeChoice> choicesOf(Recipe recipe) {
        return switch (recipe) {
            case VPotionBrewer.Mix r -> List.of(r.mix().getInput(), r.mix().getIngredient());
            case ShapelessRecipe r -> r.getChoiceList();
            case TransmuteRecipe r -> Arrays.asList(r.getInput(), r.getMaterial());
            case CookingRecipe<?> r -> Arrays.asList(r.getInputChoice());
            case StonecuttingRecipe r -> Arrays.asList(r.getInputChoice());
            case SmithingTrimRecipe r -> Arrays.asList(r.getTemplate(), r.getBase(), r.getAddition());
            case SmithingTransformRecipe r -> Arrays.asList(r.getTemplate(), r.getBase(), r.getAddition());
            default -> List.of();
        };
    }

    /** The SNBT of an exact choice's stacks; null for another choice. */
    private static List<String> exactSnbt(RecipeChoice choice) {
        if (!(choice instanceof RecipeChoice.ExactChoice e)) {
            return null;
        }
        if (SoulRecipes.hostMinor() < 3) {
            throw new Unsupported("the server's recipes do not take exact stacks (ExactChoice)");
        }
        List<String> out = new ArrayList<>();
        for (ItemStack stack : e.getChoices()) {
            out.add(VItemStack.snbt(stack));
        }
        return out;
    }

    /**
     * The SNBT of a recipe's exact choices: by symbol for a shaped recipe, else by the
     * ingredient's index.
     */
    private static Map<Object, List<String>> exactStacks(Recipe recipe) {
        Map<Object, List<String>> out = new HashMap<>();
        if (recipe instanceof ShapedRecipe r) {
            r.getChoiceMap().forEach((symbol, choice) -> {
                List<String> exact = exactSnbt(choice);
                if (exact != null) {
                    out.put(symbol, exact);
                }
            });
            return out;
        }
        List<RecipeChoice> in = choicesOf(recipe);
        for (int i = 0; i < in.size(); i++) {
            List<String> exact = exactSnbt(in.get(i));
            if (exact != null) {
                out.put(i, exact);
            }
        }
        return out;
    }

    private static void ingredients(
            Native.Scratch s, MemorySegment rec, List<RecipeChoice> choices, Map<Object, List<String>> exact) {
        MemorySegment data = s.alloc(Math.max(1, choices.size()) * SoulRecipes.RecipeIngredient.SIZE);
        for (int i = 0; i < choices.size(); i++) {
            ingredient(
                    s,
                    data.asSlice(i * SoulRecipes.RecipeIngredient.SIZE, SoulRecipes.RecipeIngredient.SIZE),
                    choices.get(i),
                    exact.get(i));
        }
        rec.set(ADDRESS, SoulRecipes.Recipe.ingredients + SoulCore.Items.ptr, data);
        rec.set(JAVA_LONG, SoulRecipes.Recipe.ingredients + SoulCore.Items.len, choices.size());
    }

    private static void str(Native.Scratch s, MemorySegment rec, long offset, String value) {
        MemorySegment.copy(s.str(value == null ? "" : value), 0, rec, offset, SoulCore.Str.SIZE);
    }

    private static int category(CraftingBookCategory c) {
        return switch (c == null ? CraftingBookCategory.MISC : c) {
            case BUILDING -> SoulRecipes.RECIPE_CATEGORY_BUILDING;
            case REDSTONE -> SoulRecipes.RECIPE_CATEGORY_REDSTONE;
            case EQUIPMENT -> SoulRecipes.RECIPE_CATEGORY_EQUIPMENT;
            default -> SoulRecipes.RECIPE_CATEGORY_MISC;
        };
    }

    private static int category(CookingBookCategory c) {
        return switch (c == null ? CookingBookCategory.MISC : c) {
            case FOOD -> SoulRecipes.RECIPE_CATEGORY_FOOD;
            case BLOCKS -> SoulRecipes.RECIPE_CATEGORY_BLOCKS;
            default -> SoulRecipes.RECIPE_CATEGORY_MISC;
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
    static MemorySegment record(
            Native.Scratch s, Recipe recipe, long[] result, java.util.function.ToLongFunction<ItemStack> stacks) {
        // First: making the exact stacks' SNBT and the result's handle may call the server
        // through the scratch memory, which would overwrite the record built in it.
        Map<Object, List<String>> exact = exactStacks(recipe);
        ItemStack out = recipe instanceof SmithingTrimRecipe ? ItemStack.empty() : recipe.getResult();
        result[0] = out == null || out.isEmpty() ? SoulCore.ITEM_STACK_EMPTY : stacks.applyAsLong(out);
        MemorySegment rec = s.alloc(SoulRecipes.Recipe.SIZE);
        rec.fill((byte) 0);
        rec.set(JAVA_INT, SoulRecipes.Recipe.size, (int) SoulRecipes.Recipe.SIZE);
        str(s, rec, SoulRecipes.Recipe.key, ((Keyed) recipe).getKey().toString());
        str(s, rec, SoulRecipes.Recipe.group, "");
        str(s, rec, SoulRecipes.Recipe.trim_pattern, "");
        rec.set(JAVA_INT, SoulRecipes.Recipe.show_notification, 1);
        int type;
        switch (recipe) {
            case VPotionBrewer.Mix r -> {
                type = SoulRecipes.RECIPE_TYPE_BREWING;
                ingredients(s, rec, choicesOf(r), exact);
            }
            case ShapedRecipe r -> {
                type = SoulRecipes.RECIPE_TYPE_SHAPED;
                rec.set(JAVA_INT, SoulRecipes.Recipe.category, category(r.getCategory()));
                str(s, rec, SoulRecipes.Recipe.group, r.getGroup());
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
                MemorySegment rows = s.alloc(Math.max(1, shape.length) * SoulCore.Str.SIZE);
                for (int i = 0; i < shape.length; i++) {
                    MemorySegment.copy(s.str(shape[i]), 0, rows, i * SoulCore.Str.SIZE, SoulCore.Str.SIZE);
                }
                rec.set(ADDRESS, SoulRecipes.Recipe.pattern + SoulCore.Items.ptr, rows);
                rec.set(JAVA_LONG, SoulRecipes.Recipe.pattern + SoulCore.Items.len, shape.length);
                List<Map.Entry<Character, RecipeChoice>> keys = new ArrayList<>();
                choices.forEach((c, choice) -> {
                    if (choice != null) {
                        keys.add(Map.entry(c, choice));
                    }
                });
                MemorySegment data = s.alloc(Math.max(1, keys.size()) * SoulRecipes.PatternKey.SIZE);
                for (int i = 0; i < keys.size(); i++) {
                    MemorySegment k = data.asSlice(i * SoulRecipes.PatternKey.SIZE, SoulRecipes.PatternKey.SIZE);
                    k.set(JAVA_INT, SoulRecipes.PatternKey.symbol, keys.get(i).getKey());
                    ingredient(
                            s,
                            k.asSlice(SoulRecipes.PatternKey.ingredient, SoulRecipes.RecipeIngredient.SIZE),
                            keys.get(i).getValue(),
                            exact.get(keys.get(i).getKey()));
                }
                rec.set(ADDRESS, SoulRecipes.Recipe.keys + SoulCore.Items.ptr, data);
                rec.set(JAVA_LONG, SoulRecipes.Recipe.keys + SoulCore.Items.len, keys.size());
            }
            case ShapelessRecipe r -> {
                type = SoulRecipes.RECIPE_TYPE_SHAPELESS;
                rec.set(JAVA_INT, SoulRecipes.Recipe.category, category(r.getCategory()));
                str(s, rec, SoulRecipes.Recipe.group, r.getGroup());
                ingredients(s, rec, r.getChoiceList(), exact);
            }
            case TransmuteRecipe r -> {
                type = SoulRecipes.RECIPE_TYPE_TRANSMUTE;
                rec.set(JAVA_INT, SoulRecipes.Recipe.category, category(r.getCategory()));
                str(s, rec, SoulRecipes.Recipe.group, r.getGroup());
                ingredients(s, rec, List.of(r.getInput(), r.getMaterial()), exact);
            }
            case CookingRecipe<?> r -> {
                type = r instanceof BlastingRecipe
                        ? SoulRecipes.RECIPE_TYPE_BLASTING
                        : r instanceof SmokingRecipe
                                ? SoulRecipes.RECIPE_TYPE_SMOKING
                                : r instanceof CampfireRecipe
                                        ? SoulRecipes.RECIPE_TYPE_CAMPFIRE_COOKING
                                        : SoulRecipes.RECIPE_TYPE_SMELTING;
                rec.set(JAVA_INT, SoulRecipes.Recipe.category, category(r.getCategory()));
                str(s, rec, SoulRecipes.Recipe.group, r.getGroup());
                ingredients(s, rec, List.of(r.getInputChoice()), exact);
                rec.set(JAVA_FLOAT, SoulRecipes.Recipe.experience, r.getExperience());
                rec.set(JAVA_INT, SoulRecipes.Recipe.cooking_time, r.getCookingTime());
            }
            case StonecuttingRecipe r -> {
                type = SoulRecipes.RECIPE_TYPE_STONECUTTING;
                str(s, rec, SoulRecipes.Recipe.group, r.getGroup());
                ingredients(s, rec, List.of(r.getInputChoice()), exact);
            }
            case SmithingTrimRecipe r -> {
                type = SoulRecipes.RECIPE_TYPE_SMITHING_TRIM;
                ingredients(s, rec, List.of(r.getTemplate(), r.getBase(), r.getAddition()), exact);
                str(s, rec, SoulRecipes.Recipe.trim_pattern, trimPattern(r));
            }
            case SmithingTransformRecipe r -> {
                type = SoulRecipes.RECIPE_TYPE_SMITHING_TRANSFORM;
                ingredients(s, rec, List.of(r.getTemplate(), r.getBase(), r.getAddition()), exact);
            }
            default ->
                throw new Unsupported(
                        "recipes of type " + recipe.getClass().getSimpleName() + " are not supported yet");
        }
        rec.set(JAVA_INT, SoulRecipes.Recipe.recipe_type, type);
        rec.set(JAVA_LONG, SoulRecipes.Recipe.result, result[0]);
        return rec;
    }

    // ----- Record -> Bukkit recipe

    private static String string(MemorySegment rec, long offset) {
        return Native.string(rec.asSlice(offset, SoulCore.Str.SIZE));
    }

    static RecipeChoice choice(MemorySegment ingredient) {
        long n = ingredient.get(JAVA_LONG, SoulRecipes.RecipeIngredient.choices + SoulCore.Items.len);
        if (n == 0) {
            return RecipeChoice.empty();
        }
        MemorySegment data = ingredient
                .get(ADDRESS, SoulRecipes.RecipeIngredient.choices + SoulCore.Items.ptr)
                .reinterpret(n * SoulRecipes.RecipeChoice.SIZE);
        List<Material> materials = new ArrayList<>();
        List<ItemStack> stacks = new ArrayList<>();
        for (long i = 0; i < n; i++) {
            MemorySegment c = data.asSlice(i * SoulRecipes.RecipeChoice.SIZE, SoulRecipes.RecipeChoice.SIZE);
            if (c.get(JAVA_INT, SoulRecipes.RecipeChoice.kind) == SoulRecipes.CHOICE_KIND_STACK) {
                ItemStack stack = VItemStack.fromSnbt(string(c, SoulRecipes.RecipeChoice.key));
                if (!stack.isEmpty()) {
                    stacks.add(stack);
                }
                continue;
            }
            NamespacedKey key = NamespacedKey.fromString(string(c, SoulRecipes.RecipeChoice.key));
            if (key == null) {
                continue;
            }
            if (c.get(JAVA_INT, SoulRecipes.RecipeChoice.kind) == SoulRecipes.CHOICE_KIND_TAG) {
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
        if (!stacks.isEmpty()) {
            return new RecipeChoice.ExactChoice(stacks);
        }
        return materials.isEmpty() ? RecipeChoice.empty() : new RecipeChoice.MaterialChoice(materials);
    }

    private static List<RecipeChoice> ingredients(MemorySegment rec) {
        long n = rec.get(JAVA_LONG, SoulRecipes.Recipe.ingredients + SoulCore.Items.len);
        List<RecipeChoice> out = new ArrayList<>();
        if (n > 0) {
            MemorySegment data = rec.get(ADDRESS, SoulRecipes.Recipe.ingredients + SoulCore.Items.ptr)
                    .reinterpret(n * SoulRecipes.RecipeIngredient.SIZE);
            for (long i = 0; i < n; i++) {
                out.add(choice(data.asSlice(i * SoulRecipes.RecipeIngredient.SIZE, SoulRecipes.RecipeIngredient.SIZE)));
            }
        }
        return out;
    }

    private static <E extends Enum<E>> E category(int code, Class<E> type, E fallback) {
        String name = switch (code) {
            case SoulRecipes.RECIPE_CATEGORY_BUILDING -> "BUILDING";
            case SoulRecipes.RECIPE_CATEGORY_REDSTONE -> "REDSTONE";
            case SoulRecipes.RECIPE_CATEGORY_EQUIPMENT -> "EQUIPMENT";
            case SoulRecipes.RECIPE_CATEGORY_FOOD -> "FOOD";
            case SoulRecipes.RECIPE_CATEGORY_BLOCKS -> "BLOCKS";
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
        int type = rec.get(JAVA_INT, SoulRecipes.Recipe.recipe_type);
        int cat = rec.get(JAVA_INT, SoulRecipes.Recipe.category);
        String group = string(rec, SoulRecipes.Recipe.group);
        List<RecipeChoice> in = ingredients(rec);
        switch (type) {
            case SoulRecipes.RECIPE_TYPE_SHAPED -> {
                ShapedRecipe r = new ShapedRecipe(key, result);
                long rows = rec.get(JAVA_LONG, SoulRecipes.Recipe.pattern + SoulCore.Items.len);
                MemorySegment data = rec.get(ADDRESS, SoulRecipes.Recipe.pattern + SoulCore.Items.ptr)
                        .reinterpret(rows * SoulCore.Str.SIZE);
                String[] shape = new String[(int) rows];
                for (int i = 0; i < rows; i++) {
                    shape[i] = Native.string(data.asSlice(i * SoulCore.Str.SIZE, SoulCore.Str.SIZE));
                }
                r.shape(shape);
                long n = rec.get(JAVA_LONG, SoulRecipes.Recipe.keys + SoulCore.Items.len);
                MemorySegment keys = rec.get(ADDRESS, SoulRecipes.Recipe.keys + SoulCore.Items.ptr)
                        .reinterpret(n * SoulRecipes.PatternKey.SIZE);
                for (long i = 0; i < n; i++) {
                    MemorySegment k = keys.asSlice(i * SoulRecipes.PatternKey.SIZE, SoulRecipes.PatternKey.SIZE);
                    char symbol = (char) k.get(JAVA_INT, SoulRecipes.PatternKey.symbol);
                    RecipeChoice c =
                            choice(k.asSlice(SoulRecipes.PatternKey.ingredient, SoulRecipes.RecipeIngredient.SIZE));
                    if (c != RecipeChoice.empty() && String.join("", shape).indexOf(symbol) >= 0) {
                        r.setIngredient(symbol, c);
                    }
                }
                r.setGroup(group);
                r.setCategory(category(cat, CraftingBookCategory.class, CraftingBookCategory.MISC));
                return r;
            }
            case SoulRecipes.RECIPE_TYPE_SHAPELESS -> {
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
            case SoulRecipes.RECIPE_TYPE_TRANSMUTE -> {
                TransmuteRecipe r = new TransmuteRecipe(key, result.getType(), at(in, 0), at(in, 1));
                r.setGroup(group);
                r.setCategory(category(cat, CraftingBookCategory.class, CraftingBookCategory.MISC));
                return r;
            }
            case SoulRecipes.RECIPE_TYPE_SMELTING,
                    SoulRecipes.RECIPE_TYPE_BLASTING,
                    SoulRecipes.RECIPE_TYPE_SMOKING,
                    SoulRecipes.RECIPE_TYPE_CAMPFIRE_COOKING -> {
                float xp = rec.get(JAVA_FLOAT, SoulRecipes.Recipe.experience);
                int time = rec.get(JAVA_INT, SoulRecipes.Recipe.cooking_time);
                CookingRecipe<?> r = switch (type) {
                    case SoulRecipes.RECIPE_TYPE_BLASTING -> new BlastingRecipe(key, result, at(in, 0), xp, time);
                    case SoulRecipes.RECIPE_TYPE_SMOKING -> new SmokingRecipe(key, result, at(in, 0), xp, time);
                    case SoulRecipes.RECIPE_TYPE_CAMPFIRE_COOKING ->
                        new CampfireRecipe(key, result, at(in, 0), xp, time);
                    default -> new FurnaceRecipe(key, result, at(in, 0), xp, time);
                };
                r.setGroup(group);
                r.setCategory(category(cat, CookingBookCategory.class, CookingBookCategory.MISC));
                return r;
            }
            case SoulRecipes.RECIPE_TYPE_STONECUTTING -> {
                StonecuttingRecipe r = new StonecuttingRecipe(key, result, at(in, 0));
                r.setGroup(group);
                return r;
            }
            case SoulRecipes.RECIPE_TYPE_SMITHING_TRANSFORM -> {
                return new SmithingTransformRecipe(key, result, at(in, 0), at(in, 1), at(in, 2));
            }
            case SoulRecipes.RECIPE_TYPE_SMITHING_TRIM -> {
                NamespacedKey pattern = NamespacedKey.fromString(string(rec, SoulRecipes.Recipe.trim_pattern));
                var trim = pattern == null ? null : Registry.TRIM_PATTERN.get(pattern);
                return trim == null
                        ? new SmithingTrimRecipe(key, at(in, 0), at(in, 1), at(in, 2))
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
        return Ctx.strings(sink -> SoulRecipes.list(Native.plugin, sink), "list recipes");
    }

    /** A recipe of the server as Bukkit's recipe; null for none or a special one. */
    static Recipe get(NamespacedKey key) {
        require();
        var s = Native.scratch();
        Recipe[] out = new Recipe[1];
        int status = Native.forEach(sink -> SoulRecipes.info(Native.plugin, s.str(key.toString()), sink), rec -> {
            String snbt = Api.take(rec.get(JAVA_LONG, SoulRecipes.Recipe.result));
            ItemStack result = snbt.isEmpty() ? ItemStack.empty() : VItemStack.fromSnbt(snbt);
            if (!snbt.isEmpty() && result.isEmpty()) {
                // an item newer than the API's materials (Bukkit's recipes need a result)
                return;
            }
            try {
                out[0] = recipe(key, rec, result);
            } catch (IllegalArgumentException e) {
                // an ingredient newer than the API's materials
            }
        });
        return Ctx.found(status, "recipe lookup") ? out[0] : null;
    }

    /** Whether the server has a recipe of this id (special ones included). */
    static boolean has(NamespacedKey key) {
        require();
        var s = Native.scratch();
        return Ctx.found(
                Native.forEach(
                        sink -> SoulRecipes.info(Native.plugin, s.str(key.toString()), sink),
                        rec -> Api.release(rec.get(JAVA_LONG, SoulRecipes.Recipe.result))),
                "recipe lookup");
    }

    /** Adds a recipe; false when one of its id exists. */
    static boolean add(Recipe recipe) {
        require();
        var s = Native.scratch();
        long[] result = {SoulCore.ITEM_STACK_EMPTY};
        try {
            MemorySegment rec = record(s, recipe, result);
            MemorySegment out = s.alloc(4);
            int status = SoulRecipes.add(Native.plugin, rec, out);
            if (status == SoulCore.STATUS_INVALID_ARGUMENT) {
                throw new IllegalArgumentException(
                        "The server rejects the recipe " + ((Keyed) recipe).getKey() + ": " + Native.lastError());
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
        Ctx.check(SoulRecipes.remove(Native.plugin, s.str(key.toString()), out), "remove recipe");
        return out.get(JAVA_INT, 0) != 0;
    }

    /** A discovery cannot reenter the server while the outer call holds the player. */
    private static final ThreadLocal<Boolean> DISCOVERING = new ThreadLocal<>();

    static boolean discover(UUID player, NamespacedKey key, boolean discovered) {
        require();
        if (DISCOVERING.get() != null) return false;
        DISCOVERING.set(true);
        try {
            return discoverNow(player, key, discovered);
        } finally {
            DISCOVERING.remove();
        }
    }

    private static boolean discoverNow(UUID player, NamespacedKey key, boolean discovered) {
        var s = Native.scratch();
        MemorySegment out = s.alloc(4);
        int status =
                SoulRecipes.discover(Ctx.current(), s.uuid(player), s.str(key.toString()), discovered ? 1 : 0, out);
        if (status == SoulCore.STATUS_NOT_FOUND) {
            return false;
        }
        if (status == SoulCore.STATUS_WRONG_OWNER && Events.depth > 0) return false;
        Ctx.check(status, "discover recipe");
        return out.get(JAVA_INT, 0) != 0;
    }

    /** The recipes a player has discovered. */
    static List<NamespacedKey> discovered(UUID player) {
        require();
        var s = Native.scratch();
        List<String> ids =
                Ctx.strings(sink -> SoulRecipes.discovered(Ctx.current(), s.uuid(player), sink), "discovered recipes");
        List<NamespacedKey> out = new ArrayList<>();
        for (String id : ids) {
            NamespacedKey k = NamespacedKey.fromString(id.toLowerCase(Locale.ROOT));
            if (k != null) {
                out.add(k);
            }
        }
        return out;
    }
}

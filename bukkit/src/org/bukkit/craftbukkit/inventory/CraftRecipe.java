// SPDX-License-Identifier: GPL-3.0-only
package org.bukkit.craftbukkit.inventory;

import java.util.ArrayList;
import java.util.List;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.crafting.CookingBookCategory;
import net.minecraft.world.item.crafting.CraftingBookCategory;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.level.ItemLike;
import org.bukkit.Material;
import org.bukkit.craftbukkit.util.CraftMagicNumbers;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.Recipe;
import org.bukkit.inventory.RecipeChoice;

/** Compatibility interface for CraftBukkit recipes (NMS mode). */
public interface CraftRecipe extends Recipe {
    void addToRecipeManager();

    default Ingredient toNMS(RecipeChoice bukkit, boolean requireNotEmpty) {
        List<ItemLike> items = new ArrayList<>();
        if (bukkit instanceof RecipeChoice.MaterialChoice mc) {
            for (Material mat : mc.getChoices()) {
                Item item = CraftMagicNumbers.getItem(mat);
                if (item != null) {
                    items.add(item);
                }
            }
        } else if (bukkit instanceof RecipeChoice.ExactChoice ec) {
            for (ItemStack stack : ec.getChoices()) {
                Item item = CraftMagicNumbers.getItem(stack.getType());
                if (item != null) {
                    items.add(item);
                }
            }
        }
        if (items.isEmpty()) {
            if (requireNotEmpty) {
                throw new IllegalArgumentException("Recipe requires at least one non-air ingredient");
            }
            return Ingredient.of(items.stream());
        }
        return Ingredient.of(items.stream());
    }

    static CookingBookCategory getCategory(org.bukkit.inventory.recipe.CookingBookCategory bukkit) {
        return switch (bukkit) {
            case FOOD -> CookingBookCategory.FOOD;
            case BLOCKS -> CookingBookCategory.BLOCKS;
            case MISC -> CookingBookCategory.MISC;
        };
    }

    static CraftingBookCategory getCategory(org.bukkit.inventory.recipe.CraftingBookCategory bukkit) {
        return switch (bukkit) {
            case BUILDING -> CraftingBookCategory.BUILDING;
            case REDSTONE -> CraftingBookCategory.REDSTONE;
            case EQUIPMENT -> CraftingBookCategory.EQUIPMENT;
            case MISC -> CraftingBookCategory.MISC;
        };
    }
}

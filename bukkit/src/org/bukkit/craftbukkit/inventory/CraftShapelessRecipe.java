// SPDX-License-Identifier: GPL-3.0-only
package org.bukkit.craftbukkit.inventory;

import org.bukkit.Bukkit;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.RecipeChoice;
import org.bukkit.inventory.ShapelessRecipe;

/** Compatibility wrapper for {@link ShapelessRecipe} (NMS mode). */
public class CraftShapelessRecipe extends ShapelessRecipe implements CraftRecipe {
    public CraftShapelessRecipe(NamespacedKey key, ItemStack result) {
        super(key, result);
    }

    public static CraftShapelessRecipe fromBukkitRecipe(ShapelessRecipe recipe) {
        if (recipe instanceof CraftShapelessRecipe csr) {
            return csr;
        }
        CraftShapelessRecipe ret = new CraftShapelessRecipe(recipe.getKey(), recipe.getResult());
        ret.setGroup(recipe.getGroup());
        ret.setCategory(recipe.getCategory());
        for (RecipeChoice choice : recipe.getChoiceList()) {
            if (choice != null) {
                ret.addIngredient(choice);
            }
        }
        return ret;
    }

    @Override
    public void addToRecipeManager() {
        Bukkit.addRecipe(this);
    }
}

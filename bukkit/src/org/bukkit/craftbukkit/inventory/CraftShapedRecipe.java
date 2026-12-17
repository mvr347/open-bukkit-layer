// SPDX-License-Identifier: GPL-3.0-only
package org.bukkit.craftbukkit.inventory;

import java.util.Map;
import org.bukkit.Bukkit;
import org.bukkit.NamespacedKey;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.RecipeChoice;
import org.bukkit.inventory.ShapedRecipe;

/** Compatibility wrapper for {@link ShapedRecipe} (NMS mode). */
public class CraftShapedRecipe extends ShapedRecipe implements CraftRecipe {
    public CraftShapedRecipe(NamespacedKey key, ItemStack result) {
        super(key, result);
    }

    public static CraftShapedRecipe fromBukkitRecipe(ShapedRecipe recipe) {
        if (recipe instanceof CraftShapedRecipe csr) {
            return csr;
        }
        CraftShapedRecipe ret = new CraftShapedRecipe(recipe.getKey(), recipe.getResult());
        ret.setGroup(recipe.getGroup());
        ret.setCategory(recipe.getCategory());
        ret.shape(recipe.getShape());
        for (Map.Entry<Character, RecipeChoice> entry : recipe.getChoiceMap().entrySet()) {
            if (entry.getValue() != null) {
                ret.setIngredient(entry.getKey(), entry.getValue());
            }
        }
        return ret;
    }

    @Override
    public void addToRecipeManager() {
        Bukkit.addRecipe(this);
    }
}

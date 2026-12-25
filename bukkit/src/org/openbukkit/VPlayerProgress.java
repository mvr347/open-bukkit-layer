// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import org.bukkit.NamespacedKey;
import org.bukkit.advancement.Advancement;
import org.bukkit.advancement.AdvancementProgress;
import org.bukkit.entity.Player;

/**
 * A player's progress on the server: discovering and forgetting one recipe (the recipe book, as
 * {@code /recipe}) and the progress of advancements (as {@code /advancement}); the recipe book's
 * lists are in {@link VPlayerMore}.
 */
public interface VPlayerProgress extends Player {
    @Override
    default boolean discoverRecipe(NamespacedKey recipe) {
        return VRecipes.discover(getUniqueId(), recipe, true);
    }

    @Override
    default boolean undiscoverRecipe(NamespacedKey recipe) {
        return VRecipes.discover(getUniqueId(), recipe, false);
    }

    @Override
    default AdvancementProgress getAdvancementProgress(Advancement advancement) {
        if (advancement == null) {
            throw new IllegalArgumentException("advancement");
        }
        return new VAdvancements.VProgress((VPlayer) this, advancement);
    }
}

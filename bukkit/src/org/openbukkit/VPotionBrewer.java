// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import java.util.Collection;
import java.util.List;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.potion.PotionType;

/**
 * Potion effects and the custom brewing recipes registered through this brewer.
 */
final class VPotionBrewer implements org.bukkit.potion.PotionBrewer {
    static final VPotionBrewer INSTANCE = new VPotionBrewer();

    private VPotionBrewer() {}

    private final java.util.Set<org.bukkit.NamespacedKey> mixes = new java.util.HashSet<>();

    record Mix(io.papermc.paper.potion.PotionMix mix) implements org.bukkit.inventory.Recipe, org.bukkit.Keyed {
        @Override
        public org.bukkit.NamespacedKey getKey() {
            return mix.getKey();
        }

        @Override
        public org.bukkit.inventory.ItemStack getResult() {
            return mix.getResult();
        }
    }

    @Override
    public synchronized void addPotionMix(io.papermc.paper.potion.PotionMix mix) {
        if (org.openbukkit.abi.SoulRecipes.hostMinor() < 4) {
            throw new UnsupportedOperationException("Potion mixes require recipes 1.4");
        }
        if (!VRecipes.add(new Mix(mix))) throw new IllegalArgumentException("Duplicate recipe " + mix.getKey());
        mixes.add(mix.getKey());
    }

    @Override
    public synchronized void removePotionMix(org.bukkit.NamespacedKey key) {
        if (mixes.contains(key)) {
            VRecipes.remove(key);
            mixes.remove(key);
        }
    }

    @Override
    public synchronized void resetPotionMixes() {
        PaperRefusals.POTION_MIXES.check();
        for (var key : List.copyOf(mixes)) removePotionMix(key);
    }

    @Override
    public PotionEffect createEffect(PotionEffectType type, int duration, int amplifier) {
        return new PotionEffect(type, type.isInstant() ? 1 : duration, amplifier);
    }

    @Override
    public Collection<PotionEffect> getEffects(PotionType type, boolean upgraded, boolean extended) {
        PotionType variant = upgraded ? variant(type, "STRONG_") : extended ? variant(type, "LONG_") : type;
        return List.copyOf(variant.getPotionEffects());
    }

    private static PotionType variant(PotionType type, String prefix) {
        try {
            return PotionType.valueOf(prefix + type.name());
        } catch (IllegalArgumentException e) {
            return type;
        }
    }
}

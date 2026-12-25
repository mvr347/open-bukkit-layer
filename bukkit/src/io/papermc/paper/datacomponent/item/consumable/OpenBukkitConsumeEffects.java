// SPDX-License-Identifier: GPL-3.0-only
package io.papermc.paper.datacomponent.item.consumable;

import io.papermc.paper.registry.set.RegistryKeySet;
import java.util.List;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.openbukkit.VUseComponents;

/**
 * Paper's consume effects on Soulshale (found through {@link java.util.ServiceLoader}; in the
 * API's package, as the bridge is not public). The values are {@link VUseComponents}'.
 */
public final class OpenBukkitConsumeEffects implements ConsumableTypesBridge {
    @Override
    public ConsumeEffect.ApplyStatusEffects applyStatusEffects(List<PotionEffect> effects, float probability) {
        if (probability < 0 || probability > 1) {
            throw new IllegalArgumentException("probability must be between 0 and 1, was " + probability);
        }
        return new VUseComponents.ApplyEffects(List.copyOf(effects), probability);
    }

    @Override
    public ConsumeEffect.RemoveStatusEffects removeStatusEffects(RegistryKeySet<PotionEffectType> effects) {
        return new VUseComponents.RemoveEffects(effects);
    }

    @Override
    public ConsumeEffect.ClearAllStatusEffects clearAllStatusEffects() {
        return VUseComponents.ClearEffects.INSTANCE;
    }

    @Override
    public ConsumeEffect.PlaySound playSoundEffect(org.bukkit.Sound sound) {
        return new VUseComponents.PlaySound(sound);
    }

    @Override
    public ConsumeEffect.TeleportRandomly teleportRandomlyEffect(float diameter, boolean directionalParticles) {
        if (diameter <= 0) {
            throw new IllegalArgumentException("diameter must be positive, was " + diameter);
        }
        return new VUseComponents.Teleport(diameter, directionalParticles);
    }
}

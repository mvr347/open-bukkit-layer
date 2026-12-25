// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import java.util.ArrayList;
import java.util.List;
import org.bukkit.Color;
import org.bukkit.inventory.meta.PotionMeta;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.potion.PotionType;

/** A potion's (or tipped arrow's) meta: the {@code minecraft:potion_contents} component. */
public abstract class VPotionMeta extends VItemMeta implements PotionMeta {
    private static final String CONTENTS = "minecraft:potion_contents";

    protected VPotionMeta() {}

    private VComponents.Potion contents() {
        Object v = unhandledTags.get(CONTENTS);
        return v == null ? new VComponents.Potion(null, null, List.of(), null) : VComponents.potion(v);
    }

    private void contents(PotionType potion, Color color, List<PotionEffect> effects, String name) {
        VComponents.Potion p = new VComponents.Potion(potion, color, List.copyOf(effects), name);
        if (potion == null && color == null && effects.isEmpty() && name == null) {
            unhandledTags.remove(CONTENTS);
        } else {
            unhandledTags.put(CONTENTS, VComponents.potion(p));
        }
    }

    @Override
    public void setBasePotionType(PotionType type) {
        VComponents.Potion p = contents();
        contents(type, p.customColor(), p.customEffects(), p.customName());
    }

    @Override
    public PotionType getBasePotionType() {
        return contents().potion();
    }

    /** The legacy form of the base potion: the potion without its {@code long_}/{@code strong_} variant and that variant as flags. */
    @Override
    @SuppressWarnings({"deprecation", "removal"})
    public org.bukkit.potion.PotionData getBasePotionData() {
        PotionType type = getBasePotionType();
        if (type == null) {
            return null;
        }
        String name = type.getKey().getKey();
        boolean extended = name.startsWith(LONG);
        boolean upgraded = name.startsWith(STRONG);
        PotionType base = extended || upgraded ? byKey(name.substring(name.indexOf('_') + 1)) : null;
        return base == null
                ? new org.bukkit.potion.PotionData(type)
                : new org.bukkit.potion.PotionData(base, extended, upgraded);
    }

    /** The potion of a legacy form: its {@code long_} or {@code strong_} variant when the flags ask for one. */
    @Override
    @SuppressWarnings({"deprecation", "removal"})
    public void setBasePotionData(org.bukkit.potion.PotionData data) {
        if (data == null) {
            setBasePotionType(null);
            return;
        }
        String name = data.getType().getKey().getKey();
        PotionType variant = data.isExtended() ? byKey(LONG + name) : data.isUpgraded() ? byKey(STRONG + name) : null;
        setBasePotionType(variant != null ? variant : data.getType());
    }

    private static final String LONG = "long_";
    private static final String STRONG = "strong_";

    private static PotionType byKey(String path) {
        for (PotionType t : PotionType.values()) {
            if (t.getKey().getKey().equals(path)) {
                return t;
            }
        }
        return null;
    }

    @Override
    public boolean hasBasePotionType() {
        return contents().potion() != null;
    }

    @Override
    public boolean hasCustomEffects() {
        return !contents().customEffects().isEmpty();
    }

    @Override
    public List<PotionEffect> getCustomEffects() {
        return contents().customEffects();
    }

    @Override
    public List<PotionEffect> getAllEffects() {
        return contents().allEffects();
    }

    @Override
    public boolean addCustomEffect(PotionEffect effect, boolean overwrite) {
        VComponents.Potion p = contents();
        List<PotionEffect> effects = new ArrayList<>(p.customEffects());
        for (int i = 0; i < effects.size(); i++) {
            if (effects.get(i).getType().equals(effect.getType())) {
                if (!overwrite) {
                    return false;
                }
                effects.set(i, effect);
                contents(p.potion(), p.customColor(), effects, p.customName());
                return true;
            }
        }
        effects.add(effect);
        contents(p.potion(), p.customColor(), effects, p.customName());
        return true;
    }

    @Override
    public boolean removeCustomEffect(PotionEffectType type) {
        VComponents.Potion p = contents();
        List<PotionEffect> effects = new ArrayList<>(p.customEffects());
        boolean removed = effects.removeIf(e -> e.getType().equals(type));
        contents(p.potion(), p.customColor(), effects, p.customName());
        return removed;
    }

    @Override
    public boolean hasCustomEffect(PotionEffectType type) {
        return contents().customEffects().stream().anyMatch(e -> e.getType().equals(type));
    }

    @Override
    public boolean setMainEffect(PotionEffectType type) {
        VComponents.Potion p = contents();
        List<PotionEffect> effects = new ArrayList<>(p.customEffects());
        for (int i = 0; i < effects.size(); i++) {
            if (effects.get(i).getType().equals(type)) {
                effects.addFirst(effects.remove(i));
                contents(p.potion(), p.customColor(), effects, p.customName());
                return true;
            }
        }
        return false;
    }

    @Override
    public boolean clearCustomEffects() {
        VComponents.Potion p = contents();
        boolean had = !p.customEffects().isEmpty();
        contents(p.potion(), p.customColor(), List.of(), p.customName());
        return had;
    }

    @Override
    public boolean hasColor() {
        return contents().customColor() != null;
    }

    @Override
    public Color getColor() {
        return contents().customColor();
    }

    @Override
    public void setColor(Color color) {
        VComponents.Potion p = contents();
        contents(p.potion(), color, p.customEffects(), p.customName());
    }

    @Override
    public Color computeEffectiveColor() {
        return contents().computeEffectiveColor();
    }

    @Override
    public boolean hasCustomPotionName() {
        return contents().customName() != null;
    }

    @Override
    public String getCustomPotionName() {
        return contents().customName();
    }

    @Override
    public void setCustomPotionName(String name) {
        VComponents.Potion p = contents();
        contents(p.potion(), p.customColor(), p.customEffects(), name);
    }

    @Override
    public VPotionMeta clone() {
        return (VPotionMeta) super.clone();
    }

    /**
     * A potion's internal data without NMS mode: whether it has a {@code long_} or {@code strong_}
     * variant (and so its levels) from the potions there are, and its effects from the server's
     * {@code minecraft:potion} entry (on an older server they need NMS mode).
     */
    static final class Variants implements PotionType.InternalPotionData {
        private final org.bukkit.NamespacedKey key;
        private final String path;
        private volatile List<PotionEffect> effects;

        Variants(org.bukkit.NamespacedKey key) {
            this.key = key;
            this.path = key.getKey();
        }

        /** The potion's effects; null when the server does not give them. */
        private List<PotionEffect> effects() {
            List<PotionEffect> list = effects;
            if (list == null) {
                com.google.gson.JsonObject entry = VWorldRules.registryEntry("minecraft:potion", key.toString());
                if (!(entry.get("effects") instanceof com.google.gson.JsonArray array)) {
                    return null;
                }
                List<PotionEffect> out = new ArrayList<>();
                for (com.google.gson.JsonElement e : array) {
                    com.google.gson.JsonObject o = e.getAsJsonObject();
                    PotionEffectType type = org.bukkit.Registry.EFFECT.get(
                            org.bukkit.NamespacedKey.fromString(o.get("id").getAsString()));
                    if (type != null) {
                        out.add(new PotionEffect(
                                type,
                                o.get("duration").getAsInt(),
                                o.get("amplifier").getAsInt(),
                                o.get("ambient").getAsBoolean(),
                                o.get("show_particles").getAsBoolean(),
                                o.get("show_icon").getAsBoolean()));
                    }
                }
                list = List.copyOf(out);
                effects = list;
            }
            return list;
        }

        @Override
        public PotionEffectType getEffectType() {
            List<PotionEffect> list = effects();
            if (list == null) {
                NmsMode.require("PotionType.getEffectType");
                return null;
            }
            return list.isEmpty() ? null : list.getFirst().getType();
        }

        @Override
        public List<PotionEffect> getPotionEffects() {
            List<PotionEffect> list = effects();
            if (list == null) {
                NmsMode.require("PotionType.getPotionEffects");
                return List.of();
            }
            return list;
        }

        @Override
        public boolean isInstant() {
            List<PotionEffect> list = effects();
            if (list == null) {
                NmsMode.require("PotionType.isInstant");
                return false;
            }
            return list.stream().anyMatch(e -> e.getType().isInstant());
        }

        @Override
        public boolean isUpgradeable() {
            return byKey(STRONG + path) != null;
        }

        @Override
        public boolean isExtendable() {
            return byKey(LONG + path) != null;
        }

        @Override
        public int getMaxLevel() {
            return isUpgradeable() ? 2 : 1;
        }
    }
}

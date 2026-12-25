// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static org.openbukkit.VEntityKinds.b;
import static org.openbukkit.VEntityKinds.bool;
import static org.openbukkit.VEntityKinds.merge;
import static org.openbukkit.VEntityKinds.nbt;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.bukkit.DyeColor;
import org.bukkit.NamespacedKey;
import org.bukkit.Particle;
import org.bukkit.entity.AbstractHorse;
import org.bukkit.entity.AbstractVillager;
import org.bukkit.entity.AreaEffectCloud;
import org.bukkit.entity.Arrow;
import org.bukkit.entity.Cat;
import org.bukkit.entity.Husk;
import org.bukkit.entity.LargeFireball;
import org.bukkit.entity.TNTPrimed;
import org.bukkit.entity.ThrownPotion;
import org.bukkit.entity.Wolf;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.MerchantRecipe;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.potion.PotionType;

/**
 * More entity kinds: explosion powers, potion contents of clouds and tipped arrows, villager
 * offers ({@code Offers}), and the methods entity interfaces declare again that a mixin of their
 * super interface already implements. All as Vanilla saves the entity.
 */
final class VEntityMobsMore {
    private VEntityMobsMore() {}

    static void register() {
        VEntityKinds.register(Wolf.class, KWolfCollar.class);
        VEntityKinds.register(Cat.class, KCatCollar.class);
        VEntityKinds.register(Husk.class, KHusk.class);
        VEntityKinds.register(TNTPrimed.class, KTntYield.class);
        VEntityKinds.register(org.bukkit.entity.Fireball.class, KFireballYield.class);
        VEntityKinds.register(AbstractHorse.class, KHorseEating.class);
        VEntityKinds.register(AreaEffectCloud.class, KCloudContents.class);
        VEntityKinds.register(Arrow.class, KArrowContents.class);
        VEntityKinds.register(ThrownPotion.class, KThrownPotionEffects.class);
        VEntityKinds.register(AbstractVillager.class, KVillagerOffers.class);
    }

    // ----- Declared again by the entity interface

    public interface KWolfCollar extends Wolf, VEntityMobs.KCollarColorable {
        @Override
        default DyeColor getCollarColor() {
            return VEntityMobs.KCollarColorable.super.getCollarColor();
        }

        @Override
        default void setCollarColor(DyeColor color) {
            VEntityMobs.KCollarColorable.super.setCollarColor(color);
        }
    }

    public interface KCatCollar extends Cat, VEntityMobs.KCollarColorable {
        @Override
        default DyeColor getCollarColor() {
            return VEntityMobs.KCollarColorable.super.getCollarColor();
        }

        @Override
        default void setCollarColor(DyeColor color) {
            VEntityMobs.KCollarColorable.super.setCollarColor(color);
        }
    }

    /** A husk converts to a zombie under water as a zombie converts to a drowned. */
    public interface KHusk extends Husk, VEntityMobs.KZombie {
        @Override
        default boolean isConverting() {
            return VEntityMobs.KZombie.super.isConverting();
        }

        @Override
        default int getConversionTime() {
            return VEntityMobs.KZombie.super.getConversionTime();
        }

        @Override
        default void setConversionTime(int ticks) {
            VEntityMobs.KZombie.super.setConversionTime(ticks);
        }
    }

    // ----- Explosion powers

    /** Vanilla's {@code PrimedTnt.DEFAULT_EXPLOSION_POWER}: the power it does not save. */
    static final float TNT_POWER = 4.0F;
    /** Vanilla's {@code LargeFireball.DEFAULT_EXPLOSION_POWER}. */
    static final int FIREBALL_POWER = 1;

    public interface KTntYield extends TNTPrimed {
        @Override
        default float getYield() {
            return VEntityKinds.floatOf(this, "explosion_power", TNT_POWER);
        }

        @Override
        default void setYield(float yield) {
            merge(this, "explosion_power", yield);
        }
    }

    public interface KFireballYield extends org.bukkit.entity.Fireball {
        int KEPT_YIELD = -7;

        @Override
        default float getYield() {
            if (this instanceof LargeFireball) return VEntityKinds.integer(this, "ExplosionPower", FIREBALL_POWER);
            return (float) ((VEntity) this).kept(KEPT_YIELD, this instanceof org.bukkit.entity.WitherSkull ? 1 : 0);
        }

        @Override
        default void setYield(float yield) {
            if (this instanceof LargeFireball) merge(this, "ExplosionPower", (byte) (int) yield);
            else ((VEntity) this).keep(KEPT_YIELD, yield);
        }
    }

    public interface KHorseEating extends AbstractHorse {
        @Override
        default boolean isEating() {
            return bool(this, "EatingHaystack");
        }

        @Override
        default void setEating(boolean eating) {
            merge(this, "EatingHaystack", b(eating));
        }
    }

    // ----- Potion contents (a potion id or a compound)

    /** Potion contents as a compound to change: a bare potion id becomes {@code {potion}}. */
    static Map<String, Object> contents(Object raw) {
        Map<String, Object> m = new LinkedHashMap<>();
        if (raw instanceof Map<?, ?> old) {
            old.forEach((k, v) -> m.put(String.valueOf(k), v));
        } else if (raw instanceof String potion) {
            m.put("potion", potion);
        }
        return m;
    }

    static List<PotionEffect> customEffects(Map<String, Object> contents) {
        List<PotionEffect> out = new ArrayList<>();
        if (contents.get("custom_effects") instanceof List<?> list) {
            for (Object o : list) {
                PotionEffect e = o instanceof Map<?, ?> m ? VComponents.effect(m) : null;
                if (e == null) throw new IllegalStateException("Unreadable custom potion effect");
                out.add(e);
            }
        }
        return out;
    }

    static void putEffects(Map<String, Object> contents, List<PotionEffect> effects) {
        List<Object> nbt = new ArrayList<>();
        effects.forEach(e -> nbt.add(VComponents.effectNbt(e)));
        contents.put("custom_effects", nbt);
    }

    /** {@code addCustomEffect} on potion contents: false when the type is there and not to be overwritten. */
    static boolean addEffect(Map<String, Object> contents, PotionEffect effect, boolean overwrite) {
        Objects.requireNonNull(effect, "Potion effect cannot be null");
        List<PotionEffect> effects = customEffects(contents);
        for (int i = 0; i < effects.size(); i++) {
            if (effects.get(i).getType().equals(effect.getType())) {
                if (!overwrite || effects.get(i).equals(effect)) {
                    return false;
                }
                effects.set(i, effect);
                putEffects(contents, effects);
                return true;
            }
        }
        effects.add(effect);
        putEffects(contents, effects);
        return true;
    }

    static boolean removeEffect(Map<String, Object> contents, PotionEffectType type) {
        Objects.requireNonNull(type, "Potion effect type cannot be null");
        List<PotionEffect> effects = customEffects(contents);
        if (!effects.removeIf(e -> e.getType().equals(type))) {
            return false;
        }
        putEffects(contents, effects);
        return true;
    }

    public interface KCloudContents extends AreaEffectCloud {
        private Map<String, Object> contents() {
            return VEntityMobsMore.contents(nbt(this).get("potion_contents"));
        }

        private void write(Map<String, Object> contents) {
            merge(this, "potion_contents", contents);
        }

        @Override
        default boolean addCustomEffect(PotionEffect effect, boolean overwrite) {
            Map<String, Object> c = contents();
            boolean changed = addEffect(c, effect, overwrite);
            if (!changed) return false;
            write(c);
            return customEffects(contents()).equals(customEffects(c));
        }

        @Override
        default boolean removeCustomEffect(PotionEffectType type) {
            Map<String, Object> c = contents();
            boolean changed = removeEffect(c, type);
            if (!changed) return false;
            write(c);
            return customEffects(contents()).equals(customEffects(c));
        }

        /** The custom particle, else Vanilla's default: the potion's entity effect. */
        @Override
        default Particle getParticle() {
            if (nbt(this).get("custom_particle") instanceof Map<?, ?> p
                    && NamespacedKey.fromString(String.valueOf(p.get("type"))) instanceof NamespacedKey key) {
                for (Particle particle : Particle.values()) {
                    if (key.equals(particle.getKey())) {
                        return particle;
                    }
                }
            }
            return Particle.ENTITY_EFFECT;
        }

        @Override
        default void setParticle(Particle particle) {
            setParticle(particle, null);
        }

        @Override
        default <T> void setParticle(Particle particle, T data) {
            Objects.requireNonNull(particle, "Particle cannot be null");
            VParticles.text(particle, data);
            Map<String, Object> options = new LinkedHashMap<>();
            options.put("type", particle.getKey().toString());
            options.putAll(VParticles.options(particle, data));
            merge(this, "custom_particle", options);
        }
    }

    /** A tipped arrow's potion contents are those of the item it was shot as. */
    public interface KArrowContents extends Arrow {
        private Map<String, Object> contents() {
            Object raw = nbt(this).get("item") instanceof Map<?, ?> item
                            && item.get("components") instanceof Map<?, ?> components
                    ? components.get("minecraft:potion_contents")
                    : null;
            return VEntityMobsMore.contents(raw);
        }

        private void write(Map<String, Object> contents) {
            merge(this, "item", Map.of("components", Map.of("minecraft:potion_contents", contents)));
        }

        @Override
        default org.bukkit.Color getColor() {
            return contents().get("custom_color") instanceof Number c ? org.bukkit.Color.fromARGB(c.intValue()) : null;
        }

        @Override
        default void setColor(org.bukkit.Color color) {
            if (color == null) {
                VEntityKinds.removeField(this, "item", "components", "minecraft:potion_contents", "custom_color");
                return;
            }
            Map<String, Object> c = contents();
            c.put("custom_color", color.asARGB());
            write(c);
        }

        @Override
        default boolean addCustomEffect(PotionEffect effect, boolean overwrite) {
            Map<String, Object> c = contents();
            boolean changed = addEffect(c, effect, overwrite);
            if (!changed) return false;
            write(c);
            return customEffects(contents()).equals(customEffects(c));
        }

        @Override
        default boolean removeCustomEffect(PotionEffectType type) {
            Map<String, Object> c = contents();
            boolean changed = removeEffect(c, type);
            if (!changed) return false;
            write(c);
            return customEffects(contents()).equals(customEffects(c));
        }

        @Override
        default void clearCustomEffects() {
            Map<String, Object> c = contents();
            if (c.containsKey("custom_effects")) {
                c.put("custom_effects", List.of());
                write(c);
            }
        }

        @Override
        default void setBasePotionType(PotionType type) {
            if (type == null) {
                VEntityKinds.removeField(this, "item", "components", "minecraft:potion_contents", "potion");
                return;
            }
            Map<String, Object> c = contents();
            c.put("potion", type.getKey().toString());
            write(c);
        }
    }

    public interface KThrownPotionEffects extends ThrownPotion {
        @Override
        default Collection<PotionEffect> getEffects() {
            return List.copyOf(getPotionMeta().getAllEffects());
        }
    }

    // ----- Villager offers ({@code Offers.Recipes}, Vanilla's MerchantOffer)

    public interface KVillagerOffers extends AbstractVillager {
        @Override
        default org.bukkit.inventory.Inventory getInventory() {
            return VMobInventory.create(this);
        }

        /**
         * Paper's {@code offers = null}: the offers go and the merchant makes its offers anew as
         * Vanilla's {@code getOffers} does without any ({@code updateTrades}, of the current level).
         */
        @Override
        default void resetOffers() {
            VEntityBase.checkLiveHandle(this);
            setRecipes(List.of());
            if (this instanceof org.bukkit.entity.Villager) {
                VEntityActions.act(
                        this,
                        org.openbukkit.abi.SoulEntities.ENTITY_ACTION_VILLAGER_ADD_TRADES,
                        1,
                        null,
                        null,
                        "Villager.resetOffers");
            }
        }

        @Override
        default List<MerchantRecipe> getRecipes() {
            if (VEntityKinds.detached(this) == null
                    && !(this instanceof VEntity v && v.removedData != null)
                    && NativeBatch.hasOffers()) {
                return NativeBatch.offers(NativeBatch.Holder.entity(getUniqueId()));
            }
            List<MerchantRecipe> out = new ArrayList<>();
            if (nbt(this).get("Offers") instanceof Map<?, ?> offers && offers.get("Recipes") instanceof List<?> list) {
                for (Object o : list) {
                    if (o instanceof Map<?, ?> m) {
                        out.add(recipe(m));
                    }
                }
            }
            return out;
        }

        @Override
        default void setRecipes(List<MerchantRecipe> recipes) {
            // A trading player's menu gets the new offers at once, its result slot empties.
            if (VEntityKinds.detached(this) == null
                    && !(this instanceof VEntity v && v.removedData != null)
                    && NativeBatch.hasOffers()) {
                Ctx.check(
                        NativeBatch.setOffers(NativeBatch.Holder.entity(getUniqueId()), recipes),
                        "Merchant.setRecipes");
                return;
            }
            List<Object> list = new ArrayList<>();
            for (MerchantRecipe r : recipes) {
                list.add(offerNbt(r));
            }
            merge(this, "Offers", Map.of("Recipes", list));
        }

        @Override
        default MerchantRecipe getRecipe(int i) {
            List<MerchantRecipe> recipes = getRecipes();
            return recipes.get(Objects.checkIndex(i, recipes.size()));
        }

        @Override
        default void setRecipe(int i, MerchantRecipe recipe) {
            List<MerchantRecipe> recipes = new ArrayList<>(getRecipes());
            recipes.set(i, Objects.requireNonNull(recipe, "recipe"));
            setRecipes(recipes);
        }

        @Override
        default int getRecipeCount() {
            return getRecipes().size();
        }
    }

    private static int number(Map<?, ?> m, String key, int fallback) {
        return m.get(key) instanceof Number n ? n.intValue() : fallback;
    }

    /** An offer as Vanilla's codec reads it, with its defaults for absent fields. */
    static MerchantRecipe recipe(Map<?, ?> m) {
        MerchantRecipe r = new MerchantRecipe(
                VEntityKinds.item(m.get("sell")),
                number(m, "uses", 0),
                number(m, "maxUses", 4),
                !(m.get("rewardExp") instanceof Number n) || n.intValue() != 0,
                number(m, "xp", 1),
                m.get("priceMultiplier") instanceof Number n ? n.floatValue() : 0,
                number(m, "demand", 0),
                number(m, "specialPrice", 0));
        List<ItemStack> ingredients = new ArrayList<>();
        ingredients.add(VEntityKinds.item(m.get("buy")));
        if (m.get("buyB") instanceof Map<?, ?> second && !second.isEmpty()) {
            ingredients.add(VEntityKinds.item(second));
        }
        r.setIngredients(ingredients);
        return r;
    }

    /** An offer with every field written; costs as {@code ItemCost} ({@code id}, {@code count}, {@code components}). */
    static Map<String, Object> offerNbt(MerchantRecipe r) {
        List<ItemStack> ingredients = r.getIngredients();
        if (ingredients.isEmpty()
                || ingredients.getFirst() == null
                || ingredients.getFirst().isEmpty()) {
            throw new IllegalArgumentException("A merchant recipe needs an ingredient");
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("buy", cost(ingredients.getFirst()));
        if (ingredients.size() > 1
                && ingredients.get(1) != null
                && !ingredients.get(1).isEmpty()) {
            m.put("buyB", cost(ingredients.get(1)));
        }
        m.put("sell", VEntityKinds.itemNbt(r.getResult()));
        m.put("uses", r.getUses());
        m.put("maxUses", r.getMaxUses());
        m.put("rewardExp", b(r.hasExperienceReward()));
        m.put("xp", r.getVillagerExperience());
        m.put("priceMultiplier", r.getPriceMultiplier());
        m.put("demand", r.getDemand());
        m.put("specialPrice", r.getSpecialPrice());
        return m;
    }

    private static Map<String, Object> cost(ItemStack item) {
        Map<String, Object> nbt = VEntityKinds.itemNbt(item);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", nbt.get("id"));
        m.put("count", item.getAmount());
        if (nbt.get("components") instanceof Map<?, ?> components) {
            Map<String, Object> kept = new LinkedHashMap<>();
            // An item cost matches components exactly; it has no removed ones ("!key").
            components.forEach((k, v) -> {
                if (!String.valueOf(k).startsWith("!")) {
                    kept.put(String.valueOf(k), v);
                }
            });
            if (!kept.isEmpty()) {
                m.put("components", kept);
            }
        }
        return m;
    }
}

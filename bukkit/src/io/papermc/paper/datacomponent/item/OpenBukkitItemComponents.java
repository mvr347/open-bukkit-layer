// SPDX-License-Identifier: GPL-3.0-only
package io.papermc.paper.datacomponent.item;

import com.destroystokyo.paper.profile.PlayerProfile;
import com.destroystokyo.paper.profile.ProfileProperty;
import io.papermc.paper.datacomponent.DataComponentType;
import io.papermc.paper.text.Filtered;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.ComponentLike;
import org.bukkit.Color;
import org.bukkit.FireworkEffect;
import org.bukkit.Location;
import org.bukkit.block.banner.Pattern;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.ItemType;
import org.bukkit.inventory.meta.trim.ArmorTrim;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionType;
import org.openbukkit.VComponents.Banner;
import org.openbukkit.VComponents.Dyed;
import org.openbukkit.VComponents.Enchants;
import org.openbukkit.VComponents.Lore;
import org.openbukkit.VComponents.ModelData;
import org.openbukkit.VComponents.Potion;
import org.openbukkit.VComponents.Profile;
import org.openbukkit.VComponents.Rocket;
import org.openbukkit.VComponents.Skin;
import org.openbukkit.VComponents.Tooltip;
import org.openbukkit.VComponents.Trim;
import org.openbukkit.VMoreComponents;
import org.openbukkit.VUseComponents;

/**
 * The builders of Paper's data component values on Soulshale (found through {@link
 * java.util.ServiceLoader}; in the API's package, as the bridge is not public). The builders it
 * does not have throw; the values are {@link org.openbukkit.VComponents}'.
 */
public abstract class OpenBukkitItemComponents implements ItemComponentTypesBridge {
    protected OpenBukkitItemComponents() {}

    @Override
    public ItemLore.Builder lore() {
        return new ItemLore.Builder() {
            final List<Component> lines = new ArrayList<>();

            @Override
            public ItemLore.Builder lines(List<? extends ComponentLike> l) {
                lines.clear();
                return addLines(l);
            }

            @Override
            public ItemLore.Builder addLine(ComponentLike line) {
                lines.add(line.asComponent());
                return this;
            }

            @Override
            public ItemLore.Builder addLines(List<? extends ComponentLike> l) {
                l.forEach(this::addLine);
                return this;
            }

            @Override
            public ItemLore build() {
                return new Lore(List.copyOf(lines));
            }
        };
    }

    @Override
    public TooltipDisplay.Builder tooltipDisplay() {
        return new TooltipDisplay.Builder() {
            boolean split = true;
            boolean hide;
            final Set<DataComponentType> hidden = new LinkedHashSet<>();

            @Override
            public TooltipDisplay.Builder splitLines(boolean split) {
                this.split = split;
                return this;
            }

            @Override
            public TooltipDisplay.Builder hiddenComponents(
                    io.papermc.paper.registry.set.RegistryKeySet<DataComponentType> types) {
                hidden.clear();
                hidden.addAll(types.resolve());
                return this;
            }

            @Override
            public TooltipDisplay.Builder hideTooltip(boolean hide) {
                this.hide = hide;
                return this;
            }

            @Override
            public TooltipDisplay.Builder addHiddenComponents(DataComponentType... types) {
                hidden.addAll(List.of(types));
                return this;
            }

            @Override
            public TooltipDisplay.Builder hiddenComponents(Set<DataComponentType> types) {
                hidden.clear();
                hidden.addAll(types);
                return this;
            }

            @Override
            public TooltipDisplay build() {
                return new Tooltip(split, hide, Set.copyOf(hidden));
            }
        };
    }

    @Override
    public CustomModelData.Builder customModelData() {
        return new CustomModelData.Builder() {
            final List<Float> floats = new ArrayList<>();
            final List<Boolean> flags = new ArrayList<>();
            final List<String> strings = new ArrayList<>();
            final List<Color> colors = new ArrayList<>();

            @Override
            public CustomModelData.Builder addFloat(float f) {
                floats.add(f);
                return this;
            }

            @Override
            public CustomModelData.Builder addFloats(List<Float> l) {
                floats.addAll(l);
                return this;
            }

            @Override
            public CustomModelData.Builder addFlag(boolean f) {
                flags.add(f);
                return this;
            }

            @Override
            public CustomModelData.Builder addFlags(List<Boolean> l) {
                flags.addAll(l);
                return this;
            }

            @Override
            public CustomModelData.Builder addString(String s) {
                strings.add(s);
                return this;
            }

            @Override
            public CustomModelData.Builder addStrings(List<String> l) {
                strings.addAll(l);
                return this;
            }

            @Override
            public CustomModelData.Builder addColor(Color c) {
                colors.add(c);
                return this;
            }

            @Override
            public CustomModelData.Builder addColors(List<Color> l) {
                colors.addAll(l);
                return this;
            }

            @Override
            public CustomModelData build() {
                return new ModelData(
                        List.copyOf(floats), List.copyOf(flags), List.copyOf(strings), List.copyOf(colors));
            }
        };
    }

    @Override
    public ItemEnchantments.Builder enchantments() {
        return new ItemEnchantments.Builder() {
            final Map<Enchantment, Integer> levels = new LinkedHashMap<>();

            @Override
            public ItemEnchantments.Builder add(Enchantment e, int level) {
                levels.put(e, level);
                return this;
            }

            @Override
            public ItemEnchantments.Builder addAll(Map<Enchantment, Integer> all) {
                levels.putAll(all);
                return this;
            }

            @Override
            public ItemEnchantments build() {
                return new Enchants(Map.copyOf(levels));
            }
        };
    }

    @Override
    public ResolvableProfile resolvableProfile(PlayerProfile profile) {
        return new Profile(profile.getId(), profile.getName(), List.copyOf(profile.getProperties()), Skin.EMPTY);
    }

    @Override
    public ResolvableProfile.Builder resolvableProfile() {
        return new ResolvableProfile.Builder() {
            String name;
            UUID uuid;
            final List<ProfileProperty> props = new ArrayList<>();
            ResolvableProfile.SkinPatch skin = Skin.EMPTY;

            @Override
            public ResolvableProfile.Builder name(String name) {
                this.name = name;
                return this;
            }

            @Override
            public ResolvableProfile.Builder uuid(UUID uuid) {
                this.uuid = uuid;
                return this;
            }

            @Override
            public ResolvableProfile.Builder addProperty(ProfileProperty p) {
                props.add(p);
                return this;
            }

            @Override
            public ResolvableProfile.Builder addProperties(Collection<ProfileProperty> p) {
                props.addAll(p);
                return this;
            }

            @Override
            public ResolvableProfile.Builder skinPatch(ResolvableProfile.SkinPatch patch) {
                skin = patch == null ? Skin.EMPTY : patch;
                return this;
            }

            @Override
            public ResolvableProfile.Builder skinPatch(
                    java.util.function.Consumer<ResolvableProfile.SkinPatchBuilder> patch) {
                ResolvableProfile.SkinPatchBuilder b = new org.openbukkit.VComponents.SkinBuilder();
                patch.accept(b);
                skin = b.build();
                return this;
            }

            @Override
            public ResolvableProfile build() {
                return new Profile(uuid, name, List.copyOf(props), skin);
            }
        };
    }

    @Override
    public ResolvableProfile.SkinPatchBuilder skinPatch() {
        return new org.openbukkit.VComponents.SkinBuilder();
    }

    @Override
    public ResolvableProfile.SkinPatch emptySkinPatch() {
        return Skin.EMPTY;
    }

    @Override
    public DyedItemColor.Builder dyedItemColor() {
        return new DyedItemColor.Builder() {
            Color color = Color.WHITE;

            @Override
            public DyedItemColor.Builder color(Color c) {
                color = c;
                return this;
            }

            @Override
            public DyedItemColor build() {
                return new Dyed(color);
            }
        };
    }

    @Override
    public PotionContents.Builder potionContents() {
        return new PotionContents.Builder() {
            PotionType potion;
            Color color;
            String name;
            final List<PotionEffect> effects = new ArrayList<>();

            @Override
            public PotionContents.Builder potion(PotionType p) {
                potion = p;
                return this;
            }

            @Override
            public PotionContents.Builder customColor(Color c) {
                color = c;
                return this;
            }

            @Override
            public PotionContents.Builder customName(String n) {
                name = n;
                return this;
            }

            @Override
            public PotionContents.Builder addCustomEffect(PotionEffect e) {
                effects.add(e);
                return this;
            }

            @Override
            public PotionContents.Builder addCustomEffects(List<PotionEffect> l) {
                effects.addAll(l);
                return this;
            }

            @Override
            public PotionContents build() {
                return new Potion(potion, color, List.copyOf(effects), name);
            }
        };
    }

    @Override
    public Fireworks.Builder fireworks() {
        return new Fireworks.Builder() {
            int duration;
            final List<FireworkEffect> effects = new ArrayList<>();

            @Override
            public Fireworks.Builder flightDuration(int d) {
                duration = d;
                return this;
            }

            @Override
            public Fireworks.Builder addEffect(FireworkEffect e) {
                effects.add(e);
                return this;
            }

            @Override
            public Fireworks.Builder addEffects(List<FireworkEffect> l) {
                effects.addAll(l);
                return this;
            }

            @Override
            public Fireworks build() {
                return new Rocket(List.copyOf(effects), duration);
            }
        };
    }

    @Override
    public BannerPatternLayers.Builder bannerPatternLayers() {
        return new BannerPatternLayers.Builder() {
            final List<Pattern> patterns = new ArrayList<>();

            @Override
            public BannerPatternLayers.Builder add(Pattern p) {
                patterns.add(p);
                return this;
            }

            @Override
            public BannerPatternLayers.Builder addAll(List<Pattern> l) {
                patterns.addAll(l);
                return this;
            }

            @Override
            public BannerPatternLayers build() {
                return new Banner(List.copyOf(patterns));
            }
        };
    }

    @Override
    public ItemArmorTrim.Builder itemArmorTrim(ArmorTrim trim) {
        return new ItemArmorTrim.Builder() {
            ArmorTrim value = trim;

            @Override
            public ItemArmorTrim.Builder armorTrim(ArmorTrim t) {
                value = t;
                return this;
            }

            @Override
            public ItemArmorTrim build() {
                return new Trim(value);
            }
        };
    }

    @Override
    public FoodProperties.Builder food() {
        return new VMoreComponents.FoodBuilder(0, 0, false);
    }

    @Override
    public UseCooldown.Builder useCooldown(float seconds) {
        if (seconds <= 0) {
            throw new IllegalArgumentException("seconds must be positive, was " + seconds);
        }
        return new UseCooldown.Builder() {
            Key group;

            @Override
            public UseCooldown.Builder cooldownGroup(Key key) {
                group = key;
                return this;
            }

            @Override
            public UseCooldown build() {
                return new VMoreComponents.Cooldown(seconds, group);
            }
        };
    }

    @Override
    public Weapon.Builder weapon() {
        return new Weapon.Builder() {
            int damage = 1;
            float disable;

            @Override
            public Weapon.Builder itemDamagePerAttack(int d) {
                damage = d;
                return this;
            }

            @Override
            public Weapon.Builder disableBlockingForSeconds(float s) {
                disable = s;
                return this;
            }

            @Override
            public Weapon build() {
                return new VMoreComponents.WeaponValue(damage, disable);
            }
        };
    }

    @Override
    public ItemContainerContents.Builder itemContainerContents() {
        return new ItemContainerContents.Builder() {
            final List<ItemStack> items = new ArrayList<>();

            @Override
            public ItemContainerContents.Builder add(ItemStack s) {
                items.add(s);
                return this;
            }

            @Override
            public ItemContainerContents.Builder addAll(List<ItemStack> l) {
                items.addAll(l);
                return this;
            }

            @Override
            public ItemContainerContents build() {
                return new VMoreComponents.Container(List.copyOf(items));
            }
        };
    }

    @Override
    public BundleContents.Builder bundleContents() {
        return new BundleContents.Builder() {
            final List<ItemStack> items = new ArrayList<>();

            @Override
            public BundleContents.Builder add(ItemStack s) {
                items.add(s);
                return this;
            }

            @Override
            public BundleContents.Builder addAll(List<ItemStack> l) {
                items.addAll(l);
                return this;
            }

            @Override
            public BundleContents build() {
                return new VMoreComponents.Bundle(List.copyOf(items));
            }
        };
    }

    @Override
    public ChargedProjectiles.Builder chargedProjectiles() {
        return new ChargedProjectiles.Builder() {
            final List<ItemStack> items = new ArrayList<>();

            @Override
            public ChargedProjectiles.Builder add(ItemStack s) {
                items.add(s);
                return this;
            }

            @Override
            public ChargedProjectiles.Builder addAll(List<ItemStack> l) {
                items.addAll(l);
                return this;
            }

            @Override
            public ChargedProjectiles build() {
                return new VMoreComponents.Charged(List.copyOf(items));
            }
        };
    }

    @Override
    public LodestoneTracker.Builder lodestoneTracker() {
        return new LodestoneTracker.Builder() {
            Location at;
            boolean tracked = true;

            @Override
            public LodestoneTracker.Builder location(Location l) {
                at = l == null ? null : l.clone();
                return this;
            }

            @Override
            public LodestoneTracker.Builder tracked(boolean t) {
                tracked = t;
                return this;
            }

            @Override
            public LodestoneTracker build() {
                return new VMoreComponents.Lodestone(at, tracked);
            }
        };
    }

    @Override
    public WritableBookContent.Builder writeableBookContent() {
        return new WritableBookContent.Builder() {
            final List<Filtered<String>> pages = new ArrayList<>();

            @Override
            public WritableBookContent.Builder addPage(String p) {
                return addFilteredPage(Filtered.of(p, null));
            }

            @Override
            public WritableBookContent.Builder addPages(List<String> l) {
                l.forEach(this::addPage);
                return this;
            }

            @Override
            public WritableBookContent.Builder addFilteredPage(Filtered<String> p) {
                pages.add(p);
                return this;
            }

            @Override
            public WritableBookContent.Builder addFilteredPages(List<Filtered<String>> l) {
                pages.addAll(l);
                return this;
            }

            @Override
            public WritableBookContent build() {
                return new VMoreComponents.Writable(List.copyOf(pages));
            }
        };
    }

    @Override
    public WrittenBookContent.Builder writtenBookContent(Filtered<String> title, String author) {
        return new WrittenBookContent.Builder() {
            Filtered<String> t = title;
            String a = author;
            int generation;
            boolean resolved;
            final List<Filtered<Component>> pages = new ArrayList<>();

            @Override
            public WrittenBookContent.Builder title(String s) {
                return filteredTitle(Filtered.of(s, null));
            }

            @Override
            public WrittenBookContent.Builder filteredTitle(Filtered<String> f) {
                t = f;
                return this;
            }

            @Override
            public WrittenBookContent.Builder author(String s) {
                a = s;
                return this;
            }

            @Override
            public WrittenBookContent.Builder generation(int g) {
                if (g < 0 || g > 3) {
                    throw new IllegalArgumentException("generation must be between 0 and 3, was " + g);
                }
                generation = g;
                return this;
            }

            @Override
            public WrittenBookContent.Builder resolved(boolean r) {
                resolved = r;
                return this;
            }

            @Override
            public WrittenBookContent.Builder addPage(ComponentLike p) {
                pages.add(Filtered.of(p.asComponent(), null));
                return this;
            }

            @Override
            public WrittenBookContent.Builder addPages(List<? extends ComponentLike> l) {
                l.forEach(this::addPage);
                return this;
            }

            @Override
            public WrittenBookContent.Builder addFilteredPage(Filtered<? extends ComponentLike> p) {
                pages.add(Filtered.of(
                        p.raw().asComponent(),
                        p.filtered() == null ? null : p.filtered().asComponent()));
                return this;
            }

            @Override
            public WrittenBookContent.Builder addFilteredPages(List<Filtered<? extends ComponentLike>> l) {
                l.forEach(this::addFilteredPage);
                return this;
            }

            @Override
            public WrittenBookContent build() {
                return new VMoreComponents.Written(t, a, generation, List.copyOf(pages), resolved);
            }
        };
    }

    @Override
    public PotDecorations.Builder potDecorations() {
        return new PotDecorations.Builder() {
            ItemType back;
            ItemType left;
            ItemType right;
            ItemType front;

            @Override
            public PotDecorations.Builder back(ItemType t) {
                back = t;
                return this;
            }

            @Override
            public PotDecorations.Builder left(ItemType t) {
                left = t;
                return this;
            }

            @Override
            public PotDecorations.Builder right(ItemType t) {
                right = t;
                return this;
            }

            @Override
            public PotDecorations.Builder front(ItemType t) {
                front = t;
                return this;
            }

            @Override
            public PotDecorations build() {
                return new VMoreComponents.Pot(back, left, right, front);
            }
        };
    }

    @Override
    public SeededContainerLoot.Builder seededContainerLoot(Key lootTable) {
        return new SeededContainerLoot.Builder() {
            Key table = lootTable;
            long seed;

            @Override
            public SeededContainerLoot.Builder lootTable(Key k) {
                table = k;
                return this;
            }

            @Override
            public SeededContainerLoot.Builder seed(long s) {
                seed = s;
                return this;
            }

            @Override
            public SeededContainerLoot build() {
                return new VMoreComponents.Loot(table, seed);
            }
        };
    }

    @Override
    public Equippable.Builder equippable(EquipmentSlot slot) {
        return new VMoreComponents.EquipBuilder(slot);
    }

    // ----- Using items (org.openbukkit.VUseComponents)

    @Override
    public ItemAttributeModifiers.Builder modifiers() {
        return new VUseComponents.ModifiersBuilder();
    }

    @Override
    public SuspiciousStewEffects.Builder suspiciousStewEffects() {
        return new VUseComponents.StewBuilder();
    }

    @Override
    public MapDecorations.Builder mapDecorations() {
        return new VUseComponents.DecorationsBuilder();
    }

    @Override
    public MapDecorations.DecorationEntry mapDecorationEntry(
            org.bukkit.map.MapCursor.Type type, double x, double z, float rotation) {
        return new VUseComponents.Decoration(type, x, z, rotation);
    }

    @Override
    public BlockItemDataProperties.Builder blockItemStateProperties() {
        return () -> new VUseComponents.BlockStateValue(Map.of());
    }

    @Override
    public JukeboxPlayable.Builder jukeboxPlayable(org.bukkit.JukeboxSong song) {
        return new JukeboxPlayable.Builder() {
            org.bukkit.JukeboxSong value = song;

            @Override
            public JukeboxPlayable.Builder jukeboxSong(org.bukkit.JukeboxSong s) {
                value = s;
                return this;
            }

            @Override
            public JukeboxPlayable build() {
                return new VUseComponents.Jukebox(value);
            }
        };
    }

    @Override
    public Tool.Builder tool() {
        return new VUseComponents.ToolBuilder();
    }

    @Override
    public Tool.Rule toolRule(
            io.papermc.paper.registry.set.RegistryKeySet<org.bukkit.block.BlockType> blocks,
            Float speed,
            net.kyori.adventure.util.TriState correctForDrops) {
        return new VUseComponents.Rule(blocks, speed, correctForDrops);
    }

    @Override
    public ItemAdventurePredicate.Builder itemAdventurePredicate() {
        return new VUseComponents.AdventureBuilder();
    }

    @Override
    public MapId mapId(int id) {
        return new VUseComponents.MapIdValue(id);
    }

    @Override
    public UseRemainder useRemainder(ItemStack item) {
        return new VUseComponents.Remainder(item.clone());
    }

    @Override
    public Consumable.Builder consumable() {
        return new VUseComponents.ConsBuilder();
    }

    @Override
    public DamageResistant damageResistant(
            io.papermc.paper.registry.set.RegistryKeySet<org.bukkit.damage.DamageType> types) {
        if (!(types instanceof io.papermc.paper.registry.tag.Tag<?>)) {
            throw new IllegalArgumentException("DamageResistant types must be a tag");
        }
        return new VUseComponents.Resistant(types);
    }

    @Override
    public Enchantable enchantable(int value) {
        if (value < 1) {
            throw new IllegalArgumentException("enchantable must be positive, was " + value);
        }
        return new VUseComponents.EnchantableValue(value);
    }

    @Override
    public Repairable repairable(io.papermc.paper.registry.set.RegistryKeySet<ItemType> types) {
        return new VUseComponents.RepairableValue(types);
    }

    @Override
    public DeathProtection.Builder deathProtection() {
        return new VUseComponents.DeathBuilder();
    }

    @Override
    public OminousBottleAmplifier ominousBottleAmplifier(int amplifier) {
        if (amplifier < 0 || amplifier > 4) {
            throw new IllegalArgumentException("amplifier must be between 0 and 4, was " + amplifier);
        }
        return new VUseComponents.Amplifier(amplifier);
    }

    @Override
    public BlocksAttacks.Builder blocksAttacks() {
        return new VUseComponents.BlockingBuilder();
    }

    @Override
    public KineticWeapon.Builder kineticWeapon() {
        return new VUseComponents.KineticBuilder();
    }

    @Override
    public KineticWeapon.Condition kineticWeaponCondition(
            int maxDurationTicks, float minSpeed, float minRelativeSpeed) {
        if (maxDurationTicks < 0) {
            throw new IllegalArgumentException("maxDurationTicks must be non-negative, was " + maxDurationTicks);
        }
        return new VUseComponents.Condition(maxDurationTicks, minSpeed, minRelativeSpeed);
    }

    @Override
    public UseEffects.Builder useEffects() {
        return new VUseComponents.UseBuilder();
    }

    @Override
    public PiercingWeapon.Builder piercingWeapon() {
        return new VUseComponents.PiercingBuilder();
    }

    @Override
    public AttackRange.Builder attackRange() {
        return new VUseComponents.RangeBuilder();
    }

    @Override
    public SwingAnimation.Builder swingAnimation() {
        return new VUseComponents.SwingBuilder();
    }

    @Override
    public SulfurCubeContent sulfurCubeContent(ItemStack item) {
        return new VUseComponents.SulfurCube(item.clone());
    }

    @Override
    public MobVisibility mobVisibility(
            io.papermc.paper.registry.set.RegistryKeySet<org.bukkit.entity.EntityType> types, float visibility) {
        return new VUseComponents.Visibility(types, visibility);
    }

    @Override
    public VillagerFood villagerFood(int nutrition) {
        return new VUseComponents.Food(nutrition);
    }

    @Override
    public SignText.Builder signText() {
        return new VUseComponents.SignBuilder();
    }
}

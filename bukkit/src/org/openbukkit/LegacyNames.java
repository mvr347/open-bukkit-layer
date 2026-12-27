// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.ClassTransform;
import java.lang.classfile.CodeTransform;
import java.lang.classfile.Opcode;
import java.lang.classfile.constantpool.FieldRefEntry;
import java.lang.classfile.constantpool.MethodRefEntry;
import java.lang.classfile.constantpool.PoolEntry;
import java.lang.classfile.instruction.FieldInstruction;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.constant.ClassDesc;
import java.lang.constant.MethodTypeDesc;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Old names of Bukkit constants that the current API renamed ({@code Enchantment.DURABILITY} is
 * {@code UNBREAKING} since 1.20.5, {@code Attribute.GENERIC_MAX_HEALTH} is {@code MAX_HEALTH} since
 * 1.21.3): a plugin class that reads a constant the API no longer has is rewritten when it is
 * loaded to read the new one, as Paper does for older plugins. Only classes that name one of
 * these API classes are looked at, and only references to missing constants are changed.
 *
 * <p>Also as Paper: {@code Material.values()} in a plugin is the materials without the legacy
 * ones ({@link Materials#modernValues}), so a plugin may ask every value for its key; calls on
 * {@code InventoryView}, a class before 1.21, are interface calls.
 */
public final class LegacyNames {
    private LegacyNames() {}

    private static final Map<String, Map<String, String>> RENAMED = with(
            // Banner patterns under their Vanilla ids since 1.20.5.
            "org/bukkit/block/banner/PatternType",
            pairs(
                    "STRIPE_SMALL SMALL_STRIPES",
                    "CIRCLE_MIDDLE CIRCLE",
                    "RHOMBUS_MIDDLE RHOMBUS",
                    "HALF_VERTICAL_MIRROR HALF_VERTICAL_RIGHT",
                    "HALF_HORIZONTAL_MIRROR HALF_HORIZONTAL_BOTTOM",
                    "DIAGONAL_LEFT_MIRROR DIAGONAL_UP_LEFT",
                    "DIAGONAL_RIGHT_MIRROR DIAGONAL_RIGHT"),
            Map.of(
                    "org/bukkit/enchantments/Enchantment",
                            pairs(
                                    "PROTECTION_ENVIRONMENTAL PROTECTION",
                                    "PROTECTION_FIRE FIRE_PROTECTION",
                                    "PROTECTION_FALL FEATHER_FALLING",
                                    "PROTECTION_EXPLOSIONS BLAST_PROTECTION",
                                    "PROTECTION_PROJECTILE PROJECTILE_PROTECTION",
                                    "OXYGEN RESPIRATION",
                                    "WATER_WORKER AQUA_AFFINITY",
                                    "DAMAGE_ALL SHARPNESS",
                                    "DAMAGE_UNDEAD SMITE",
                                    "DAMAGE_ARTHROPODS BANE_OF_ARTHROPODS",
                                    "LOOT_BONUS_MOBS LOOTING",
                                    "DIG_SPEED EFFICIENCY",
                                    "DURABILITY UNBREAKING",
                                    "LOOT_BONUS_BLOCKS FORTUNE",
                                    "ARROW_DAMAGE POWER",
                                    "ARROW_KNOCKBACK PUNCH",
                                    "ARROW_FIRE FLAME",
                                    "ARROW_INFINITE INFINITY",
                                    "LUCK LUCK_OF_THE_SEA",
                                    "SWEEPING SWEEPING_EDGE"),
                    // Potions Vanilla renamed in 1.20.5.
                    "org/bukkit/potion/PotionType",
                            pairs(
                                    "JUMP LEAPING",
                                    "SPEED SWIFTNESS",
                                    "INSTANT_HEAL HEALING",
                                    "INSTANT_DAMAGE HARMING",
                                    "REGEN REGENERATION"),
                    "org/bukkit/inventory/ItemFlag", pairs("HIDE_POTION_EFFECTS HIDE_ADDITIONAL_TOOLTIP"),
                    "org/bukkit/Statistic", pairs("PLAY_ONE_TICK PLAY_ONE_MINUTE"),
                    "org/bukkit/potion/PotionEffectType",
                            pairs(
                                    "SLOW SLOWNESS",
                                    "FAST_DIGGING HASTE",
                                    "SLOW_DIGGING MINING_FATIGUE",
                                    "INCREASE_DAMAGE STRENGTH",
                                    "HEAL INSTANT_HEALTH",
                                    "HARM INSTANT_DAMAGE",
                                    "JUMP JUMP_BOOST",
                                    "CONFUSION NAUSEA",
                                    "DAMAGE_RESISTANCE RESISTANCE"),
                    "org/bukkit/Particle",
                            pairs(
                                    "EXPLOSION_NORMAL POOF",
                                    "EXPLOSION_LARGE EXPLOSION",
                                    "EXPLOSION_HUGE EXPLOSION_EMITTER",
                                    "FIREWORKS_SPARK FIREWORK",
                                    "WATER_BUBBLE BUBBLE",
                                    "WATER_SPLASH SPLASH",
                                    "WATER_WAKE FISHING",
                                    "SUSPENDED UNDERWATER",
                                    "SUSPENDED_DEPTH UNDERWATER",
                                    "CRIT_MAGIC ENCHANTED_HIT",
                                    "SMOKE_NORMAL SMOKE",
                                    "SMOKE_LARGE LARGE_SMOKE",
                                    "SPELL EFFECT",
                                    "SPELL_INSTANT INSTANT_EFFECT",
                                    "SPELL_MOB ENTITY_EFFECT",
                                    "SPELL_WITCH WITCH",
                                    "DRIP_WATER DRIPPING_WATER",
                                    "DRIP_LAVA DRIPPING_LAVA",
                                    "VILLAGER_ANGRY ANGRY_VILLAGER",
                                    "VILLAGER_HAPPY HAPPY_VILLAGER",
                                    "TOWN_AURA MYCELIUM",
                                    "ENCHANTMENT_TABLE ENCHANT",
                                    "REDSTONE DUST",
                                    "SNOWBALL ITEM_SNOWBALL",
                                    "SNOW_SHOVEL ITEM_SNOWBALL",
                                    "SLIME ITEM_SLIME",
                                    "ITEM_CRACK ITEM",
                                    "BLOCK_CRACK BLOCK",
                                    "BLOCK_DUST BLOCK",
                                    "WATER_DROP RAIN",
                                    "MOB_APPEARANCE ELDER_GUARDIAN",
                                    "TOTEM TOTEM_OF_UNDYING"),
                    "org/bukkit/entity/EntityType",
                            pairs(
                                    "DROPPED_ITEM ITEM",
                                    "LEASH_HITCH LEASH_KNOT",
                                    "ENDER_SIGNAL EYE_OF_ENDER",
                                    "SPLASH_POTION POTION",
                                    "POTION SPLASH_POTION",
                                    "THROWN_EXP_BOTTLE EXPERIENCE_BOTTLE",
                                    "PRIMED_TNT TNT",
                                    "FIREWORK FIREWORK_ROCKET",
                                    "MINECART_COMMAND COMMAND_BLOCK_MINECART",
                                    "MINECART_CHEST CHEST_MINECART",
                                    "MINECART_FURNACE FURNACE_MINECART",
                                    "MINECART_TNT TNT_MINECART",
                                    "MINECART_HOPPER HOPPER_MINECART",
                                    "MINECART_MOB_SPAWNER SPAWNER_MINECART",
                                    "MUSHROOM_COW MOOSHROOM",
                                    "SNOWMAN SNOW_GOLEM",
                                    "ENDER_CRYSTAL END_CRYSTAL",
                                    "FISHING_HOOK FISHING_BOBBER",
                                    "LIGHTNING LIGHTNING_BOLT",
                                    "PIG_ZOMBIE ZOMBIFIED_PIGLIN",
                                    "ZOMBIE_PIGMAN ZOMBIFIED_PIGLIN",
                                    "XP_ORB EXPERIENCE_ORB",
                                    "XP_BOTTLE EXPERIENCE_BOTTLE",
                                    "EYE_OF_ENDER_SIGNAL EYE_OF_ENDER",
                                    "FIREWORKS_ROCKET FIREWORK_ROCKET",
                                    "EVOCATION_FANGS EVOKER_FANGS",
                                    "EVOCATION_ILLAGER EVOKER",
                                    "VINDICATION_ILLAGER VINDICATOR",
                                    "ILLUSION_ILLAGER ILLUSIONER",
                                    "COMMANDBLOCK_MINECART COMMAND_BLOCK_MINECART",
                                    "VILLAGER_GOLEM IRON_GOLEM",
                                    "BOAT OAK_BOAT",
                                    "CHEST_BOAT OAK_CHEST_BOAT"),
                    // Items and blocks Vanilla renamed after 1.13 (its world upgrade's item and block renames).
                    "org/bukkit/Material",
                            pairs(
                                    "CACTUS_GREEN GREEN_DYE",
                                    "ROSE_RED RED_DYE",
                                    "DANDELION_YELLOW YELLOW_DYE",
                                    "SIGN OAK_SIGN",
                                    "WALL_SIGN OAK_WALL_SIGN",
                                    "ZOMBIE_PIGMAN_SPAWN_EGG ZOMBIFIED_PIGLIN_SPAWN_EGG",
                                    "GRASS_PATH DIRT_PATH",
                                    "GRASS SHORT_GRASS",
                                    "SCUTE TURTLE_SCUTE",
                                    "CHAIN IRON_CHAIN"),
                    // Biomes of 1.12 (no api-version) and 1.13 renamed or merged since, as Vanilla's world
                    // upgrade maps them; NETHER is Bukkit's 1.13 name of nether_wastes.
                    "org/bukkit/block/Biome",
                            pairs(
                                    "BADLANDS_PLATEAU BADLANDS",
                                    "BAMBOO_JUNGLE_HILLS BAMBOO_JUNGLE",
                                    "BEACHES BEACH",
                                    "BIRCH_FOREST_HILLS BIRCH_FOREST",
                                    "COLD_BEACH SNOWY_BEACH",
                                    "COLD_DEEP_OCEAN DEEP_COLD_OCEAN",
                                    "DARK_FOREST_HILLS DARK_FOREST",
                                    "DESERT_HILLS DESERT",
                                    "DESERT_LAKES DESERT",
                                    "EXTREME_HILLS WINDSWEPT_HILLS",
                                    "EXTREME_HILLS_WITH_TREES WINDSWEPT_FOREST",
                                    "FOREST_HILLS FOREST",
                                    "FROZEN_DEEP_OCEAN DEEP_FROZEN_OCEAN",
                                    "GIANT_SPRUCE_TAIGA OLD_GROWTH_SPRUCE_TAIGA",
                                    "GIANT_SPRUCE_TAIGA_HILLS OLD_GROWTH_SPRUCE_TAIGA",
                                    "GIANT_TREE_TAIGA OLD_GROWTH_PINE_TAIGA",
                                    "GIANT_TREE_TAIGA_HILLS OLD_GROWTH_PINE_TAIGA",
                                    "GRAVELLY_MOUNTAINS WINDSWEPT_GRAVELLY_HILLS",
                                    "HELL NETHER_WASTES",
                                    "ICE_FLATS SNOWY_PLAINS",
                                    "ICE_MOUNTAINS SNOWY_PLAINS",
                                    "JUNGLE_EDGE SPARSE_JUNGLE",
                                    "JUNGLE_HILLS JUNGLE",
                                    "LOFTY_PEAKS JAGGED_PEAKS",
                                    "LUKEWARM_DEEP_OCEAN DEEP_LUKEWARM_OCEAN",
                                    "MESA BADLANDS",
                                    "MESA_CLEAR_ROCK BADLANDS",
                                    "MESA_ROCK WOODED_BADLANDS",
                                    "MODIFIED_BADLANDS_PLATEAU BADLANDS",
                                    "MODIFIED_GRAVELLY_MOUNTAINS WINDSWEPT_GRAVELLY_HILLS",
                                    "MODIFIED_JUNGLE JUNGLE",
                                    "MODIFIED_JUNGLE_EDGE SPARSE_JUNGLE",
                                    "MODIFIED_WOODED_BADLANDS_PLATEAU WOODED_BADLANDS",
                                    "MOUNTAINS WINDSWEPT_HILLS",
                                    "MOUNTAIN_EDGE WINDSWEPT_HILLS",
                                    "MUSHROOM_FIELD_SHORE MUSHROOM_FIELDS",
                                    "MUSHROOM_ISLAND MUSHROOM_FIELDS",
                                    "MUSHROOM_ISLAND_SHORE MUSHROOM_FIELDS",
                                    "MUTATED_BIRCH_FOREST OLD_GROWTH_BIRCH_FOREST",
                                    "MUTATED_BIRCH_FOREST_HILLS OLD_GROWTH_BIRCH_FOREST",
                                    "MUTATED_DESERT DESERT",
                                    "MUTATED_EXTREME_HILLS WINDSWEPT_GRAVELLY_HILLS",
                                    "MUTATED_EXTREME_HILLS_WITH_TREES WINDSWEPT_GRAVELLY_HILLS",
                                    "MUTATED_FOREST FLOWER_FOREST",
                                    "MUTATED_ICE_FLATS ICE_SPIKES",
                                    "MUTATED_JUNGLE JUNGLE",
                                    "MUTATED_JUNGLE_EDGE SPARSE_JUNGLE",
                                    "MUTATED_MESA ERODED_BADLANDS",
                                    "MUTATED_MESA_CLEAR_ROCK BADLANDS",
                                    "MUTATED_MESA_ROCK WOODED_BADLANDS",
                                    "MUTATED_PLAINS SUNFLOWER_PLAINS",
                                    "MUTATED_REDWOOD_TAIGA OLD_GROWTH_SPRUCE_TAIGA",
                                    "MUTATED_REDWOOD_TAIGA_HILLS OLD_GROWTH_SPRUCE_TAIGA",
                                    "MUTATED_ROOFED_FOREST DARK_FOREST",
                                    "MUTATED_SAVANNA WINDSWEPT_SAVANNA",
                                    "MUTATED_SAVANNA_ROCK WINDSWEPT_SAVANNA",
                                    "MUTATED_SWAMPLAND SWAMP",
                                    "MUTATED_TAIGA TAIGA",
                                    "MUTATED_TAIGA_COLD SNOWY_TAIGA",
                                    "NETHER NETHER_WASTES",
                                    "REDWOOD_TAIGA OLD_GROWTH_PINE_TAIGA",
                                    "REDWOOD_TAIGA_HILLS OLD_GROWTH_PINE_TAIGA",
                                    "ROOFED_FOREST DARK_FOREST",
                                    "SAVANNA_ROCK SAVANNA_PLATEAU",
                                    "SHATTERED_SAVANNA WINDSWEPT_SAVANNA",
                                    "SHATTERED_SAVANNA_PLATEAU WINDSWEPT_SAVANNA",
                                    "SKY THE_END",
                                    "SKY_ISLAND_BARREN END_BARRENS",
                                    "SKY_ISLAND_HIGH END_HIGHLANDS",
                                    "SKY_ISLAND_LOW SMALL_END_ISLANDS",
                                    "SKY_ISLAND_MEDIUM END_MIDLANDS",
                                    "SMALLER_EXTREME_HILLS WINDSWEPT_HILLS",
                                    "SNOWCAPPED_PEAKS FROZEN_PEAKS",
                                    "SNOWY_MOUNTAINS SNOWY_PLAINS",
                                    "SNOWY_TAIGA_HILLS SNOWY_TAIGA",
                                    "SNOWY_TAIGA_MOUNTAINS SNOWY_TAIGA",
                                    "SNOWY_TUNDRA SNOWY_PLAINS",
                                    "STONE_BEACH STONY_SHORE",
                                    "STONE_SHORE STONY_SHORE",
                                    "SWAMPLAND SWAMP",
                                    "SWAMP_HILLS SWAMP",
                                    "TAIGA_COLD SNOWY_TAIGA",
                                    "TAIGA_COLD_HILLS SNOWY_TAIGA",
                                    "TAIGA_HILLS TAIGA",
                                    "TAIGA_MOUNTAINS TAIGA",
                                    "TALL_BIRCH_FOREST OLD_GROWTH_BIRCH_FOREST",
                                    "TALL_BIRCH_HILLS OLD_GROWTH_BIRCH_FOREST",
                                    "VOID THE_VOID",
                                    "WARM_DEEP_OCEAN DEEP_WARM_OCEAN",
                                    "WOODED_BADLANDS_PLATEAU WOODED_BADLANDS",
                                    "WOODED_HILLS FOREST",
                                    "WOODED_MOUNTAINS WINDSWEPT_FOREST"),
                    // Attributes lost their GENERIC_/PLAYER_/ZOMBIE_/HORSE_ prefixes (rule in rename()).
                    "org/bukkit/attribute/Attribute", Map.of()));

    private static Map<String, Map<String, String>> with(
            String owner, Map<String, String> names, Map<String, Map<String, String>> rest) {
        Map<String, Map<String, String>> all = new java.util.HashMap<>(rest);
        all.put(owner, names);
        return Map.copyOf(all);
    }

    private static final byte[][] OWNERS = RENAMED.keySet().stream()
            .map(o -> o.getBytes(StandardCharsets.ISO_8859_1))
            .toArray(byte[][]::new);
    /** {@code owner.name} → new name, "" when the constant exists or has no new name. */
    private static final Map<String, String> RESOLVED = new ConcurrentHashMap<>();

    private static Map<String, String> pairs(String... pairs) {
        Map<String, String> m = new java.util.HashMap<>();
        for (String p : pairs) {
            String[] s = p.split(" ");
            m.put(s[0], s[1]);
        }
        return Map.copyOf(m);
    }

    /**
     * API classes that are interfaces now ({@code InventoryView} since 1.21): an older plugin's
     * class method calls on them become interface calls, as Paper rewrites them.
     */
    private static final String INVENTORY_VIEW = "org/bukkit/inventory/InventoryView";

    private static final byte[] INVENTORY_VIEW_BYTES = INVENTORY_VIEW.getBytes(StandardCharsets.ISO_8859_1);

    private static boolean formerClass(MethodRefEntry m) {
        return m.owner().asInternalName().equals(INVENTORY_VIEW);
    }

    private static final ClassDesc MATERIALS = ClassDesc.of("org.openbukkit.Materials");

    private static final String BY_NAME_TYPE = "(Ljava/lang/String;)Lorg/bukkit/enchantments/Enchantment;";
    private static final ClassDesc LEGACY_NAMES = ClassDesc.of("org.openbukkit.LegacyNames");

    /** {@code Enchantment.getByName(String)}, which Paper reroutes to know the old names. */
    private static boolean enchantmentByName(MethodRefEntry m) {
        return m.owner().asInternalName().equals("org/bukkit/enchantments/Enchantment")
                && m.name().equalsString("getByName")
                && m.type().equalsString(BY_NAME_TYPE);
    }

    /**
     * {@code Enchantment.getByName} for plugins: the old names ({@code ARROW_DAMAGE}) as Paper
     * answers them, then the current ones.
     */
    public static org.bukkit.enchantments.Enchantment enchantment(String name) {
        if (name == null) {
            return null;
        }
        String to = newName("org/bukkit/enchantments/Enchantment", name.toUpperCase(java.util.Locale.ROOT));
        return org.bukkit.enchantments.Enchantment.getByName(to != null ? to : name);
    }

    private static final String EFFECT_BY_NAME_TYPE = "(Ljava/lang/String;)Lorg/bukkit/potion/PotionEffectType;";

    /** {@code PotionEffectType.getByName(String)}, which Paper reroutes to know the old names. */
    private static boolean effectByName(MethodRefEntry m) {
        return m.owner().asInternalName().equals("org/bukkit/potion/PotionEffectType")
                && m.name().equalsString("getByName")
                && m.type().equalsString(EFFECT_BY_NAME_TYPE);
    }

    /** {@code PotionEffectType.getByName} for plugins: the old names ({@code JUMP}, any case) as Paper answers them, then the current ones. */
    @SuppressWarnings("deprecation")
    public static org.bukkit.potion.PotionEffectType potionEffectType(String name) {
        if (name == null) {
            return null;
        }
        String to = newName("org/bukkit/potion/PotionEffectType", name.toUpperCase(java.util.Locale.ROOT));
        return org.bukkit.potion.PotionEffectType.getByName(to != null ? to : name);
    }

    /** {@code valueOf(String)} of the renamed enums, which Paper reroutes to know the old names. */
    private static final Map<String, String> VALUE_OF = Map.of(
            "org/bukkit/entity/EntityType", "entityType",
            "org/bukkit/Particle", "particle",
            "org/bukkit/inventory/ItemFlag", "itemFlag");

    private static boolean enumValueOf(MethodRefEntry m) {
        String owner = m.owner().asInternalName();
        return VALUE_OF.containsKey(owner)
                && m.name().equalsString("valueOf")
                && m.type().equalsString("(Ljava/lang/String;)L" + owner + ";");
    }

    /** {@code EntityType.valueOf} for plugins: the current name, else the old one ({@code ENDER_CRYSTAL}). */
    public static org.bukkit.entity.EntityType entityType(String name) {
        return valueOf(org.bukkit.entity.EntityType.class, "org/bukkit/entity/EntityType", name);
    }

    /** {@code Particle.valueOf} for plugins: the current name, else the old one ({@code REDSTONE}). */
    public static org.bukkit.Particle particle(String name) {
        return valueOf(org.bukkit.Particle.class, "org/bukkit/Particle", name);
    }

    public static org.bukkit.inventory.ItemFlag itemFlag(String name) {
        return valueOf(org.bukkit.inventory.ItemFlag.class, "org/bukkit/inventory/ItemFlag", name);
    }

    private static <E extends Enum<E>> E valueOf(Class<E> type, String owner, String name) {
        try {
            return Enum.valueOf(type, name);
        } catch (IllegalArgumentException e) {
            String to = name == null ? null : newName(owner, name);
            if (to == null) {
                throw e;
            }
            return Enum.valueOf(type, to);
        }
    }

    private static final String PATTERN_TYPE = "org/bukkit/block/banner/PatternType";
    private static final String PATTERN_VALUE_OF = "(Ljava/lang/String;)Lorg/bukkit/block/banner/PatternType;";

    /** {@code PatternType.valueOf(String)} (an interface's static method), which Paper reroutes to know the old names. */
    private static boolean patternValueOf(java.lang.classfile.constantpool.MemberRefEntry m) {
        return m instanceof java.lang.classfile.constantpool.InterfaceMethodRefEntry
                && m.owner().asInternalName().equals(PATTERN_TYPE)
                && m.name().equalsString("valueOf")
                && m.type().equalsString(PATTERN_VALUE_OF);
    }

    /** {@code PatternType.valueOf} for plugins: the old names ({@code RHOMBUS_MIDDLE}) as Paper answers them, then the current ones. */
    @SuppressWarnings("removal")
    public static org.bukkit.block.banner.PatternType patternType(String name) {
        String to = name == null ? null : newName(PATTERN_TYPE, name.toUpperCase(java.util.Locale.ROOT));
        return org.bukkit.block.banner.PatternType.valueOf(to != null ? to : name);
    }

    private static boolean materialValues(MethodRefEntry m) {
        return m.owner().asInternalName().equals("org/bukkit/Material")
                && m.name().equalsString("values")
                && m.type().equalsString("()[Lorg/bukkit/Material;");
    }

    /**
     * The class with renamed constants replaced; the same array when nothing needs it. Stack maps
     * are computed again with the class hierarchy read from the plugin's class files (its own
     * types are not loaded yet); types nobody knows count as plain classes.
     */
    static byte[] rewrite(byte[] bytes, ClassLoader api, VPluginClassLoader plugin) {
        // Material.values() ("()[Lorg/bukkit/Material;") names Material, one of the owners.
        if (!containsAny(bytes, BUKKIT_PREFIX, NEEDLES)) {
            return bytes;
        }
        ClassModel model = ClassFile.of().parse(bytes);
        boolean any = false;
        for (PoolEntry e : model.constantPool()) {
            if ((e instanceof FieldRefEntry f && !rename(f, api).isEmpty())
                    || (e instanceof MethodRefEntry m
                            && (materialValues(m)
                                    || enchantmentByName(m)
                                    || effectByName(m)
                                    || enumValueOf(m)
                                    || formerClass(m)))
                    || (e instanceof java.lang.classfile.constantpool.InterfaceMethodRefEntry im
                            && patternValueOf(im))) {
                any = true;
                break;
            }
        }
        if (!any) {
            return bytes;
        }
        CodeTransform code = (cob, ce) -> {
            if (ce instanceof FieldInstruction fi && fi.opcode() == Opcode.GETSTATIC) {
                String to = rename(fi.field(), api);
                if (!to.isEmpty()) {
                    cob.getstatic(fi.owner().asSymbol(), to, fi.typeSymbol());
                    return;
                }
            }
            if (ce instanceof InvokeInstruction ii && ii.method() instanceof MethodRefEntry m && formerClass(m)) {
                switch (ii.opcode()) {
                    case INVOKEVIRTUAL ->
                        cob.invokeinterface(ii.owner().asSymbol(), ii.name().stringValue(), ii.typeSymbol());
                    case INVOKESTATIC ->
                        cob.invokestatic(ii.owner().asSymbol(), ii.name().stringValue(), ii.typeSymbol(), true);
                    default -> cob.with(ce);
                }
                return;
            }
            if (ce instanceof InvokeInstruction ii
                    && ii.opcode() == Opcode.INVOKESTATIC
                    && ii.method() instanceof MethodRefEntry m
                    && materialValues(m)) {
                cob.invokestatic(MATERIALS, "modernValues", MethodTypeDesc.ofDescriptor("()[Lorg/bukkit/Material;"));
                return;
            }
            if (ce instanceof InvokeInstruction ii
                    && ii.opcode() == Opcode.INVOKESTATIC
                    && ii.method() instanceof MethodRefEntry m
                    && enchantmentByName(m)) {
                cob.invokestatic(LEGACY_NAMES, "enchantment", MethodTypeDesc.ofDescriptor(BY_NAME_TYPE));
                return;
            }
            if (ce instanceof InvokeInstruction ii
                    && ii.opcode() == Opcode.INVOKESTATIC
                    && ii.method() instanceof MethodRefEntry m
                    && effectByName(m)) {
                cob.invokestatic(LEGACY_NAMES, "potionEffectType", MethodTypeDesc.ofDescriptor(EFFECT_BY_NAME_TYPE));
                return;
            }
            if (ce instanceof InvokeInstruction ii
                    && ii.opcode() == Opcode.INVOKESTATIC
                    && patternValueOf(ii.method())) {
                cob.invokestatic(LEGACY_NAMES, "patternType", MethodTypeDesc.ofDescriptor(PATTERN_VALUE_OF));
                return;
            }
            if (ce instanceof InvokeInstruction ii
                    && ii.opcode() == Opcode.INVOKESTATIC
                    && ii.method() instanceof MethodRefEntry m
                    && enumValueOf(m)) {
                cob.invokestatic(LEGACY_NAMES, VALUE_OF.get(m.owner().asInternalName()), m.typeSymbol());
                return;
            }
            cob.with(ce);
        };
        java.lang.classfile.ClassHierarchyResolver files =
                java.lang.classfile.ClassHierarchyResolver.ofResourceParsing(d -> plugin.classFile(
                        d.descriptorString().substring(1, d.descriptorString().length() - 1)));
        ClassFile cf = ClassFile.of(
                ClassFile.ClassHierarchyResolverOption.of(java.lang.classfile.ClassHierarchyResolver.defaultResolver()
                        .orElse(files)
                        .orElse(d -> java.lang.classfile.ClassHierarchyResolver.ClassHierarchyInfo.ofClass(
                                java.lang.constant.ConstantDescs.CD_Object))));
        return cf.transformClass(model, ClassTransform.transformingMethodBodies(code));
    }

    /** What every name {@link #rewrite} looks for starts with. */
    private static final byte[] BUKKIT_PREFIX = "org/bukkit/".getBytes(StandardCharsets.ISO_8859_1);

    /** The owners of renamed constants and the former classes. */
    private static final byte[][] NEEDLES = java.util.stream.Stream.concat(
                    java.util.Arrays.stream(OWNERS), java.util.stream.Stream.of(INVENTORY_VIEW_BYTES))
            .toArray(byte[][]::new);

    /**
     * Whether {@code bytes} contain one of {@code needles}, which all start with {@code prefix}:
     * one pass over a class file for all of them, where one search per name cost a tenth of a
     * second of every start with a few plugins (#594).
     */
    static boolean containsAny(byte[] bytes, byte[] prefix, byte[][] needles) {
        for (int at = indexOf(bytes, prefix, 0); at >= 0; at = indexOf(bytes, prefix, at + 1)) {
            for (byte[] needle : needles) {
                if (startsWith(bytes, at, needle)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean startsWith(byte[] a, int at, byte[] b) {
        if (at + b.length > a.length) {
            return false;
        }
        for (int j = 0; j < b.length; j++) {
            if (a[at + j] != b[j]) {
                return false;
            }
        }
        return true;
    }

    private static int indexOf(byte[] a, byte[] b, int from) {
        byte first = b[0];
        for (int i = from, end = a.length - b.length; i <= end; i++) {
            if (a[i] == first && startsWith(a, i, b)) {
                return i;
            }
        }
        return -1;
    }

    static int indexOf(byte[] a, byte[] b) {
        outer:
        for (int i = 0, end = a.length - b.length; i <= end; i++) {
            for (int j = 0; j < b.length; j++) {
                if (a[i + j] != b[j]) {
                    continue outer;
                }
            }
            return i;
        }
        return -1;
    }

    /** The new name of a field reference to a renamed constant; "" when it needs none. */
    private static String rename(FieldRefEntry f, ClassLoader api) {
        String owner = f.owner().asInternalName();
        Map<String, String> table = RENAMED.get(owner);
        if (table == null) {
            return "";
        }
        String name = f.name().stringValue();
        return RESOLVED.computeIfAbsent(owner + '.' + name, k -> {
            if (exists(owner, name, api)) {
                return "";
            }
            String to = newName(owner, name);
            return to != null && exists(owner, to, api) ? to : "";
        });
    }

    /**
     * A block, item or biome id ({@code minecraft:grass}, also with block states) under its
     * current name ({@code minecraft:short_grass}), as the renamed constants of {@code owner}
     * ({@code org/bukkit/Material} or {@code org/bukkit/block/Biome}) say; others unchanged. The
     * DataFixer of the layer's WorldEdit and FAWE adapters.
     */
    public static String renamedId(String id, String owner) {
        if (id == null || !id.startsWith("minecraft:")) {
            return id;
        }
        int end = id.indexOf('[');
        String path = id.substring("minecraft:".length(), end < 0 ? id.length() : end);
        String to = newName(owner, path.toUpperCase(java.util.Locale.ROOT));
        String states = end < 0 ? "" : id.substring(end);
        if (path.endsWith("_wall") && !states.isEmpty()) {
            // walls before 1.16: boolean sides, now none/low/tall
            states = OLD_WALL_SIDE
                    .matcher(states)
                    .replaceAll(r -> r.group(1) + ("true".equals(r.group(2)) ? "low" : "none"));
        }
        return "minecraft:" + (to == null ? path : to.toLowerCase(java.util.Locale.ROOT)) + states;
    }

    private static final java.util.regex.Pattern OLD_WALL_SIDE =
            java.util.regex.Pattern.compile("\\b((?:east|west|north|south)=)(true|false)\\b");

    /** The current name of a constant the API renamed; null when it knows none. */
    static String newName(String owner, String name) {
        Map<String, String> table = RENAMED.get(owner);
        if (table == null) {
            return null;
        }
        String to = table.get(name);
        if (to == null && owner.equals("org/bukkit/attribute/Attribute")) {
            for (String prefix : List.of("GENERIC_", "PLAYER_", "ZOMBIE_", "HORSE_")) {
                if (name.startsWith(prefix)) {
                    to = name.substring(prefix.length());
                }
            }
        }
        return to;
    }

    private static boolean exists(String owner, String field, ClassLoader api) {
        try {
            return Class.forName(owner.replace('/', '.'), false, api).getField(field) != null;
        } catch (ReflectiveOperationException | LinkageError e) {
            return false;
        }
    }
}

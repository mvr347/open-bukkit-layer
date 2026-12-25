// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.JAVA_FLOAT;
import static java.lang.foreign.ValueLayout.JAVA_INT;

import io.papermc.paper.datacomponent.DataComponentTypes;
import io.papermc.paper.datacomponent.item.Tool;
import io.papermc.paper.registry.RegistryKey;
import io.papermc.paper.registry.TypedKey;
import java.lang.foreign.MemorySegment;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import net.kyori.adventure.util.TriState;
import org.bukkit.Color;
import org.bukkit.Sound;
import org.bukkit.SoundGroup;
import org.bukkit.attribute.Attribute;
import org.bukkit.block.BlockFace;
import org.bukkit.block.PistonMoveReaction;
import org.bukkit.inventory.ItemStack;
import org.bukkit.map.MapPalette;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.util.BoundingBox;
import org.bukkit.util.VoxelShape;
import org.openbukkit.abi.SoulCore;
import org.openbukkit.abi.SoulData;
import org.openbukkit.jvm.Native;

/**
 * Static facts of block states as the server's block data has them ({@code data.block_state_info}):
 * light emission, map colour, piston reaction, sound type and flags, read once per state.
 */
final class BlockFacts {
    private BlockFacts() {}

    /** The facts of one state; {@code sound} is shared by every state of a sound type. */
    record Facts(int flags, int lightEmission, int mapColor, int pushReaction, float destroySpeed, Sounds sound) {
        boolean has(int flag) {
            return (flags & flag) != 0;
        }
    }

    private static final Map<Integer, Facts> FACTS = new ConcurrentHashMap<>();
    private static final Facts NONE = new Facts(0, 0, 0, SoulData.PUSH_REACTION_NORMAL, 0, null);

    /** The facts of a state id; empty facts for an unknown state. */
    static Facts of(int state) {
        return FACTS.computeIfAbsent(state, BlockFacts::read);
    }

    private static Facts read(int state) {
        var s = Native.scratch();
        MemorySegment out = s.alloc(SoulData.BlockStateInfo.SIZE);
        out.set(JAVA_INT, SoulData.BlockStateInfo.size, (int) SoulData.BlockStateInfo.SIZE);
        if (SoulData.block_state_info(Native.plugin, state, out) != SoulCore.STATUS_OK) {
            return NONE;
        }
        int[] keys = {
            out.get(JAVA_INT, SoulData.BlockStateInfo.break_sound),
                    out.get(JAVA_INT, SoulData.BlockStateInfo.step_sound),
            out.get(JAVA_INT, SoulData.BlockStateInfo.place_sound),
                    out.get(JAVA_INT, SoulData.BlockStateInfo.hit_sound),
            out.get(JAVA_INT, SoulData.BlockStateInfo.fall_sound),
        };
        float volume = out.get(JAVA_FLOAT, SoulData.BlockStateInfo.sound_volume);
        float pitch = out.get(JAVA_FLOAT, SoulData.BlockStateInfo.sound_pitch);
        int flags = out.get(JAVA_INT, SoulData.BlockStateInfo.flags);
        int light = out.get(JAVA_INT, SoulData.BlockStateInfo.light_emission);
        int mapColor = out.get(JAVA_INT, SoulData.BlockStateInfo.map_color);
        int push = out.get(JAVA_INT, SoulData.BlockStateInfo.push_reaction);
        float destroySpeed = out.get(JAVA_FLOAT, SoulData.BlockStateInfo.destroy_speed);
        // The key names are further host calls on the scratch buffer: read the record first.
        Sounds sound = new Sounds(
                volume, pitch, sound(keys[0]), sound(keys[1]), sound(keys[2]), sound(keys[3]), sound(keys[4]));
        return new Facts(flags, light, mapColor, push, destroySpeed, sound);
    }

    /** The sound of a host key; null for none. */
    static Sound sound(int key) {
        return key == SoulCore.KEY_NONE ? null : VEntityKinds.registry(RegistryKey.SOUND_EVENT, Api.keyName(key));
    }

    /** A block sound type ({@code SoundType}) as Bukkit's sound group. */
    record Sounds(
            float volume,
            float pitch,
            Sound breakSound,
            Sound stepSound,
            Sound placeSound,
            Sound hitSound,
            Sound fallSound)
            implements SoundGroup {
        @Override
        public float getVolume() {
            return volume;
        }

        @Override
        public float getPitch() {
            return pitch;
        }

        @Override
        public Sound getBreakSound() {
            return breakSound;
        }

        @Override
        public Sound getStepSound() {
            return stepSound;
        }

        @Override
        public Sound getPlaceSound() {
            return placeSound;
        }

        @Override
        public Sound getHitSound() {
            return hitSound;
        }

        @Override
        public Sound getFallSound() {
            return fallSound;
        }
    }

    /** Bukkit's piston reaction of a state's {@code PushReaction}. */
    static PistonMoveReaction pistonReaction(int state) {
        return switch (of(state).pushReaction) {
            case SoulData.PUSH_REACTION_DESTROY -> PistonMoveReaction.BREAK;
            case SoulData.PUSH_REACTION_BLOCK -> PistonMoveReaction.BLOCK;
            case SoulData.PUSH_REACTION_PUSH_ONLY -> PistonMoveReaction.PUSH_ONLY;
            default -> PistonMoveReaction.MOVE;
        };
    }

    /** The colour of a state's map colour at normal brightness, as maps show it. */
    @SuppressWarnings("deprecation")
    static Color mapColor(int state) {
        // Map colour ids times four plus the brightness: 2 is the normal one.
        java.awt.Color c = MapPalette.getColor((byte) (of(state).mapColor * 4 + 2));
        return Color.fromRGB(c.getRed(), c.getGreen(), c.getBlue());
    }

    /**
     * Whether {@code tool} is correct for dropping {@code state} ({@code isCorrectToolForDrops}):
     * the first rule of its tool component that covers the block and says so.
     */
    static boolean correctTool(ItemStack tool, int state) {
        if (tool == null || tool.isEmpty()) {
            return false;
        }
        Tool component = tool.getData(DataComponentTypes.TOOL);
        if (component == null) {
            return false;
        }
        TypedKey<org.bukkit.block.BlockType> block =
                TypedKey.create(RegistryKey.BLOCK, Materials.of(state).getKey());
        for (Tool.Rule rule : component.rules()) {
            if (rule.correctForDrops() != TriState.NOT_SET && rule.blocks().contains(block)) {
                return rule.correctForDrops() == TriState.TRUE;
            }
        }
        return false;
    }

    /**
     * {@code ItemStack.getDestroySpeed(state)}: the speed of the first rule of the tool component
     * that covers the block, else its default speed; 1 without a tool component. With
     * {@code enchantments} a speed above 1 gains the {@code mining_efficiency} attribute the
     * item's enchantments add (Efficiency), as {@code Player.getDestroySpeed} does.
     */
    static float destroySpeed(ItemStack tool, int state, boolean enchantments) {
        if (tool == null || tool.isEmpty()) {
            return 1.0f;
        }
        float speed = 1.0f;
        Tool component = tool.getData(DataComponentTypes.TOOL);
        if (component != null) {
            speed = component.defaultMiningSpeed();
            TypedKey<org.bukkit.block.BlockType> block =
                    TypedKey.create(RegistryKey.BLOCK, Materials.of(state).getKey());
            for (Tool.Rule rule : component.rules()) {
                if (rule.speed() != null && rule.blocks().contains(block)) {
                    speed = rule.speed();
                    break;
                }
            }
        }
        if (enchantments && speed > 1.0f) {
            for (var e : tool.getEnchantments().entrySet()) {
                speed += (float) miningEfficiency(e.getKey().getKey().toString(), e.getValue());
            }
        }
        return speed;
    }

    /** {@code BlockState.getDestroyProgress} of a player from its values ({@code Player.getDestroySpeed}). */
    static float breakSpeed(org.bukkit.entity.Player player, int state) {
        float hardness = of(state).destroySpeed();
        if (hardness == -1.0f) {
            return 0.0f;
        }
        ItemStack tool = player.getInventory().getItemInMainHand();
        float speed = destroySpeed(tool, state, false);
        if (speed > 1.0f) {
            speed += attribute(player, Attribute.MINING_EFFICIENCY, 0.0);
        }
        int haste =
                Math.max(amplifier(player, PotionEffectType.HASTE), amplifier(player, PotionEffectType.CONDUIT_POWER));
        if (haste >= 0) {
            speed *= 1.0f + (haste + 1) * 0.2f;
        }
        int fatigue = amplifier(player, PotionEffectType.MINING_FATIGUE);
        if (fatigue >= 0) {
            speed *= (float) Math.pow(0.3, fatigue + 1);
        }
        speed *= attribute(player, Attribute.BLOCK_BREAK_SPEED, 1.0);
        if (player.isUnderWater()) {
            speed *= attribute(player, Attribute.SUBMERGED_MINING_SPEED, 0.2);
        }
        if (!player.isOnGround()) {
            speed /= 5.0f;
        }
        return speed / hardness / (preferredTool(tool, state) ? 30 : 100);
    }

    private static float attribute(org.bukkit.entity.Player player, Attribute attribute, double initial) {
        var instance = VEntity.attributeQuiet(player, attribute);
        return (float) (instance == null ? initial : instance.getValue());
    }

    /** The amplifier of an effect the player has, -1 without it. */
    private static int amplifier(org.bukkit.entity.Player player, PotionEffectType type) {
        var effect = player.getPotionEffect(type);
        return effect == null ? -1 : effect.getAmplifier();
    }

    /** What an enchantment at {@code level} adds to {@code mining_efficiency} (its {@code attributes} effects). */
    private static double miningEfficiency(String enchantment, int level) {
        var s = Native.scratch();
        String json = Native.readString(
                buf -> SoulData.registry_entry(Native.plugin, s.str("minecraft:enchantment"), s.str(enchantment), buf));
        if (json == null
                || !(com.google.gson.JsonParser.parseString(json) instanceof com.google.gson.JsonObject def)
                || !(def.get("effects") instanceof com.google.gson.JsonObject effects)
                || !(effects.get("minecraft:attributes") instanceof com.google.gson.JsonArray list)) {
            return 0;
        }
        double sum = 0;
        for (var element : list) {
            if (element instanceof com.google.gson.JsonObject a
                    && "minecraft:mining_efficiency".equals(namespaced(a.get("attribute")))
                    && "add_value"
                            .equals(a.has("operation") ? a.get("operation").getAsString() : "")) {
                sum += levelValue(a.get("amount"), level);
            }
        }
        return sum;
    }

    private static String namespaced(com.google.gson.JsonElement e) {
        if (e == null || !e.isJsonPrimitive()) {
            return "";
        }
        String s = e.getAsString();
        return s.contains(":") ? s : "minecraft:" + s;
    }

    /** Vanilla's {@code LevelBasedValue} at {@code level}. */
    static double levelValue(com.google.gson.JsonElement e, int level) {
        if (e == null || e.isJsonNull()) {
            return 0;
        }
        if (e.isJsonPrimitive()) {
            return e.getAsDouble();
        }
        com.google.gson.JsonObject o = e.getAsJsonObject();
        String type = namespaced(o.get("type"));
        return switch (type) {
            case "minecraft:linear" -> num(o, "base") + num(o, "per_level_above_first") * (level - 1);
            case "minecraft:levels_squared" -> (double) level * level + num(o, "added");
            case "minecraft:clamped" -> Math.clamp(levelValue(o.get("value"), level), num(o, "min"), num(o, "max"));
            case "minecraft:fraction" -> {
                double d = levelValue(o.get("denominator"), level);
                yield d == 0 ? 0 : levelValue(o.get("numerator"), level) / d;
            }
            case "minecraft:exponent" -> Math.pow(levelValue(o.get("base"), level), levelValue(o.get("power"), level));
            case "minecraft:lookup" -> {
                var values = o.getAsJsonArray("values");
                yield level <= values.size()
                        ? values.get(level - 1).getAsDouble()
                        : levelValue(o.get("fallback"), level);
            }
            default -> 0;
        };
    }

    private static double num(com.google.gson.JsonObject o, String field) {
        return o.has(field) ? o.get(field).getAsDouble() : 0;
    }

    /** Bukkit's {@code isPreferredTool}: the state drops without a correct tool or {@code tool} is one. */
    static boolean preferredTool(ItemStack tool, int state) {
        return !of(state).has(SoulData.BLOCK_STATE_FLAG_REQUIRES_TOOL) || correctTool(tool, state);
    }

    /** The ABI face of a block face; -1 for other faces ({@code SELF}, diagonals). */
    static int face(BlockFace face) {
        return switch (face) {
            case DOWN -> SoulCore.FACE_DOWN;
            case UP -> SoulCore.FACE_UP;
            case NORTH -> SoulCore.FACE_NORTH;
            case SOUTH -> SoulCore.FACE_SOUTH;
            case WEST -> SoulCore.FACE_WEST;
            case EAST -> SoulCore.FACE_EAST;
            default -> -1;
        };
    }

    /** A collision shape as boxes relative to its block. */
    record Shape(List<BoundingBox> boxes) implements VoxelShape {
        @Override
        public Collection<BoundingBox> getBoundingBoxes() {
            List<BoundingBox> out = new ArrayList<>(boxes.size());
            boxes.forEach(b -> out.add(b.clone()));
            return out;
        }

        @Override
        public boolean overlaps(BoundingBox other) {
            for (BoundingBox b : boxes) {
                if (b.overlaps(other)) {
                    return true;
                }
            }
            return false;
        }
    }
}

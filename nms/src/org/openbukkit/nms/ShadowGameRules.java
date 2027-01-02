// SPDX-License-Identifier: Apache-2.0
package org.openbukkit.nms;

import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.gamerules.GameRule;
import net.minecraft.world.level.gamerules.GameRules;
import org.bukkit.NamespacedKey;

/**
 * The game rules of a {@link ShadowLevel} ({@code ServerLevel.getGameRules()}, per world as on
 * Paper): reads and writes go to its world in Soulshale, so the code of a plugin's own entities
 * and players (a bot's {@code doTick}) sees the rules the world has. A rule Soulshale does not know
 * keeps Mojang's default.
 */
public final class ShadowGameRules extends GameRules {
    private final String dimension;

    ShadowGameRules(String dimension) {
        super(Nms.features());
        this.dimension = dimension;
    }

    @Override
    @SuppressWarnings("unchecked")
    public <T> T get(GameRule<T> rule) {
        if (world() instanceof org.bukkit.World world && bukkit(rule) instanceof org.bukkit.GameRule<?> bukkit) {
            Object value = world.getGameRuleValue(bukkit);
            if (rule.valueClass().isInstance(value)) {
                return (T) value;
            }
        }
        return super.get(rule);
    }

    @Override
    @SuppressWarnings({"unchecked", "rawtypes"})
    public <T> void set(GameRule<T> rule, T value, MinecraftServer server) {
        if (world() instanceof org.bukkit.World world && bukkit(rule) instanceof org.bukkit.GameRule bukkit) {
            world.setGameRule(bukkit, value);
            return;
        }
        super.set(rule, value, server);
    }

    @Override
    public <T> String getAsString(GameRule<T> rule) {
        return rule.serialize(get(rule));
    }

    String dimensionName() {
        return dimension;
    }

    /** The world in Soulshale; null while it has no Bukkit world yet. */
    private Object world() {
        try {
            return Nms.host().bukkitWorld(dimension);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static org.bukkit.GameRule<?> bukkit(GameRule<?> rule) {
        Identifier id = BuiltInRegistries.GAME_RULE.getKey(rule);
        return id == null
                ? null
                : org.bukkit.Registry.GAME_RULE.get(new NamespacedKey(id.getNamespace(), id.getPath()));
    }
}

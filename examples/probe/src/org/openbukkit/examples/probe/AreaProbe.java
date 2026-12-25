// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit.examples.probe;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.StringJoiner;
import java.util.function.Function;
import org.bukkit.Bukkit;
import org.bukkit.HeightMap;
import org.bukkit.World;
import org.bukkit.block.Block;

/**
 * What a world editor changes, for the scenario probe: {@code area <world> x1 y1 z1 x2 y2 z2
 * [unlit]} answers an area's blocks, light (not with {@code unlit}), biomes and heightmaps in
 * order, repeated values as {@code n*value}; {@code state_ids <name;name...>} and {@code state_name <id>} are Minecraft's block
 * state ids, which a client mod's packets carry (from the server's own classes, as the plugins
 * that read them do).
 */
final class AreaProbe {
    private AreaProbe() {}

    static Object area(String[] a) {
        World w = Bukkit.getWorld(a[0]);
        int[] c = new int[6];
        for (int i = 0; i < 6; i++) {
            c[i] = Integer.parseInt(a[i + 1]);
        }
        List<Block> blocks = new ArrayList<>();
        for (int y = c[1]; y <= c[4]; y++) {
            for (int z = c[2]; z <= c[5]; z++) {
                for (int x = c[0]; x <= c[3]; x++) {
                    blocks.add(w.getBlockAt(x, y, z));
                }
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("blocks", runs(blocks, b -> b.getBlockData().getAsString()));
        if (a.length < 8) {
            out.put("block_light", runs(blocks, b -> b.getLightFromBlocks()));
            out.put("sky_light", runs(blocks, b -> b.getLightFromSky()));
        }
        out.put("biomes", runs(blocks, b -> b.getBiome().getKey().getKey()));
        List<Block> columns = blocks.subList(0, (c[3] - c[0] + 1) * (c[5] - c[2] + 1));
        for (HeightMap map : List.of(
                HeightMap.WORLD_SURFACE,
                HeightMap.OCEAN_FLOOR,
                HeightMap.MOTION_BLOCKING,
                HeightMap.MOTION_BLOCKING_NO_LEAVES)) {
            out.put(map.name(), runs(columns, b -> w.getHighestBlockYAt(b.getX(), b.getZ(), map)));
        }
        return out;
    }

    private static String runs(List<Block> blocks, Function<Block, Object> value) {
        StringJoiner out = new StringJoiner(" ");
        Object last = null;
        int n = 0;
        for (Block b : blocks) {
            Object v = value.apply(b);
            if (v.equals(last)) {
                n++;
                continue;
            }
            if (n > 0) {
                out.add(n + "*" + last);
            }
            last = v;
            n = 1;
        }
        return out.add(n + "*" + last).toString();
    }

    static Object stateIds(String names) throws ReflectiveOperationException {
        List<Object> out = new ArrayList<>();
        Class<?> state = Class.forName("net.minecraft.world.level.block.state.BlockState");
        var id = Class.forName("net.minecraft.world.level.block.Block").getMethod("getId", state);
        for (String name : names.split(";")) {
            Object data = Bukkit.createBlockData(name);
            out.add(id.invoke(null, data.getClass().getMethod("getState").invoke(data)));
        }
        return out;
    }

    static Object stateName(int id) throws ReflectiveOperationException {
        Object state = Class.forName("net.minecraft.world.level.block.Block")
                .getMethod("stateById", int.class)
                .invoke(null, id);
        return Class.forName("net.minecraft.commands.arguments.blocks.BlockStateParser")
                .getMethod("serialize", state.getClass())
                .invoke(null, state);
    }
}

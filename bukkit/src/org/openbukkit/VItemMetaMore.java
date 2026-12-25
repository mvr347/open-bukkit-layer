// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.block.data.BlockData;
import org.bukkit.inventory.meta.BlockDataMeta;

/**
 * What every item meta has besides {@link VItemMeta}'s own: the block state properties a block
 * item places ({@link BlockDataMeta}, the {@code minecraft:block_state} component) and Spigot's
 * BungeeCord forms of the name and lore.
 */
public interface VItemMetaMore extends BlockDataMeta {
    String BLOCK_STATE = "minecraft:block_state";

    private VItemMeta meta() {
        return (VItemMeta) this;
    }

    // ----- BlockDataMeta

    @Override
    default boolean hasBlockData() {
        return meta().tags().get(BLOCK_STATE) instanceof Map<?, ?> m && !m.isEmpty();
    }

    /** The type's default state with the component's properties that the type has. */
    @Override
    default BlockData getBlockData(Material type) {
        BlockData base = Bukkit.createBlockData(type);
        if (!(meta().tags().get(BLOCK_STATE) instanceof Map<?, ?> props) || props.isEmpty()) {
            return base;
        }
        Map<String, String> own = properties(base);
        StringBuilder state = new StringBuilder();
        for (var e : props.entrySet()) {
            String name = String.valueOf(e.getKey());
            if (own.containsKey(name)) {
                state.append(state.isEmpty() ? "" : ",")
                        .append(name)
                        .append('=')
                        .append(e.getValue());
            }
        }
        return state.isEmpty() ? base : Bukkit.createBlockData(type, "[" + state + "]");
    }

    /** Every property of the state, as Paper keeps them; null removes the component. */
    @Override
    default void setBlockData(BlockData data) {
        Map<String, String> props = data == null ? Map.of() : properties(data);
        if (props.isEmpty()) {
            meta().tags().remove(BLOCK_STATE);
        } else {
            meta().tags().put(BLOCK_STATE, new LinkedHashMap<String, Object>(props));
        }
    }

    /** The properties of a state from its text ({@code minecraft:oak_log[axis=y]}), in order. */
    private static Map<String, String> properties(BlockData data) {
        String text = data.getAsString();
        int open = text.indexOf('[');
        Map<String, String> out = new LinkedHashMap<>();
        if (open < 0 || !text.endsWith("]")) {
            return out;
        }
        for (String p : text.substring(open + 1, text.length() - 1).split(",")) {
            int eq = p.indexOf('=');
            if (eq > 0) {
                out.put(p.substring(0, eq).trim(), p.substring(eq + 1).trim());
            }
        }
        return out;
    }

    // ----- BungeeCord chat components (Spigot's forms of the name and lore)

    default net.md_5.bungee.api.chat.BaseComponent[] getDisplayNameComponent() {
        Component name = meta().displayName();
        return name == null ? new net.md_5.bungee.api.chat.BaseComponent[0] : Texts.toBungee(name);
    }

    default void setDisplayNameComponent(net.md_5.bungee.api.chat.BaseComponent[] component) {
        displayName(component == null || component.length == 0 ? null : Texts.bungee(component));
    }

    default List<net.md_5.bungee.api.chat.BaseComponent[]> getLoreComponents() {
        List<Component> lore = meta().lore();
        if (lore == null) {
            return null;
        }
        List<net.md_5.bungee.api.chat.BaseComponent[]> out = new ArrayList<>();
        lore.forEach(line -> out.add(Texts.toBungee(line)));
        return out;
    }

    default void setLoreComponents(List<net.md_5.bungee.api.chat.BaseComponent[]> lines) {
        if (lines == null) {
            lore(null);
            return;
        }
        List<Component> out = new ArrayList<>();
        lines.forEach(l -> out.add(Texts.bungee(l)));
        lore(out);
    }

    // ----- Adventure mode predicates (can_break, can_place_on) as Bukkit's old block lists

    String CAN_BREAK = "minecraft:can_break";
    String CAN_PLACE_ON = "minecraft:can_place_on";

    /** The block ids and {@code #tags} of the component's predicates. */
    private Set<String> predicateBlocks(String component) {
        Set<String> out = new java.util.LinkedHashSet<>();
        Object v = meta().tags().get(component);
        List<?> predicates = v instanceof List<?> l ? l : v instanceof Map<?, ?> ? List.of(v) : List.of();
        for (Object p : predicates) {
            if (p instanceof Map<?, ?> m) {
                Object blocks = m.get("blocks");
                if (blocks instanceof String b) {
                    out.add(b);
                } else if (blocks instanceof List<?> bl) {
                    bl.forEach(b -> out.add(String.valueOf(b)));
                }
            }
        }
        return out;
    }

    /** One predicate of these blocks; none removes the component. */
    private void setPredicateBlocks(String component, List<String> ids) {
        if (ids.isEmpty()) {
            meta().tags().remove(component);
            return;
        }
        Map<String, Object> predicate = new java.util.LinkedHashMap<>();
        predicate.put("blocks", ids.size() == 1 ? ids.getFirst() : new ArrayList<>(ids));
        meta().tags().put(component, predicate);
    }

    private static Set<Material> materials(Set<String> ids) {
        Set<Material> out = java.util.EnumSet.noneOf(Material.class);
        for (String id : ids) {
            Material m = id.startsWith("#") ? null : Material.matchMaterial(id);
            if (m != null) {
                out.add(m);
            }
        }
        return out;
    }

    private static List<String> ids(Set<Material> materials) {
        List<String> out = new ArrayList<>();
        if (materials != null) {
            materials.forEach(m -> out.add(m.getKey().toString()));
        }
        return out;
    }

    private static Set<com.destroystokyo.paper.Namespaced> namespaced(Set<String> ids) {
        Set<com.destroystokyo.paper.Namespaced> out = new java.util.LinkedHashSet<>();
        for (String id : ids) {
            boolean tag = id.startsWith("#");
            org.bukkit.NamespacedKey k = org.bukkit.NamespacedKey.fromString(tag ? id.substring(1) : id);
            if (k != null) {
                out.add(tag ? new com.destroystokyo.paper.NamespacedTag(k.getNamespace(), k.getKey()) : k);
            }
        }
        return out;
    }

    private static List<String> ids(java.util.Collection<com.destroystokyo.paper.Namespaced> keys) {
        List<String> out = new ArrayList<>();
        for (com.destroystokyo.paper.Namespaced n : keys) {
            String id = n.getNamespace() + ":" + n.getKey();
            out.add(n instanceof com.destroystokyo.paper.NamespacedTag ? "#" + id : id);
        }
        return out;
    }

    @Override
    @SuppressWarnings("deprecation")
    default Set<Material> getCanDestroy() {
        return materials(predicateBlocks(CAN_BREAK));
    }

    @Override
    @SuppressWarnings("deprecation")
    default void setCanDestroy(Set<Material> canDestroy) {
        VEntityKinds.notNull(canDestroy, "Set");
        setPredicateBlocks(CAN_BREAK, ids(canDestroy));
    }

    @Override
    @SuppressWarnings("deprecation")
    default Set<Material> getCanPlaceOn() {
        return materials(predicateBlocks(CAN_PLACE_ON));
    }

    @Override
    @SuppressWarnings("deprecation")
    default void setCanPlaceOn(Set<Material> canPlaceOn) {
        VEntityKinds.notNull(canPlaceOn, "Set");
        setPredicateBlocks(CAN_PLACE_ON, ids(canPlaceOn));
    }

    @Override
    @SuppressWarnings("deprecation")
    default Set<com.destroystokyo.paper.Namespaced> getDestroyableKeys() {
        return namespaced(predicateBlocks(CAN_BREAK));
    }

    @Override
    @SuppressWarnings("deprecation")
    default void setDestroyableKeys(java.util.Collection<com.destroystokyo.paper.Namespaced> canDestroy) {
        setPredicateBlocks(CAN_BREAK, ids(java.util.Objects.requireNonNull(canDestroy, "canDestroy")));
    }

    @Override
    @SuppressWarnings("deprecation")
    default Set<com.destroystokyo.paper.Namespaced> getPlaceableKeys() {
        return namespaced(predicateBlocks(CAN_PLACE_ON));
    }

    @Override
    @SuppressWarnings("deprecation")
    default void setPlaceableKeys(java.util.Collection<com.destroystokyo.paper.Namespaced> canPlaceOn) {
        setPredicateBlocks(CAN_PLACE_ON, ids(java.util.Objects.requireNonNull(canPlaceOn, "canPlaceOn")));
    }

    @Override
    @SuppressWarnings("deprecation")
    default boolean hasDestroyableKeys() {
        return !predicateBlocks(CAN_BREAK).isEmpty();
    }

    @Override
    @SuppressWarnings("deprecation")
    default boolean hasPlaceableKeys() {
        return !predicateBlocks(CAN_PLACE_ON).isEmpty();
    }

    // ----- damage_resistant as a registry key set

    @Override
    default io.papermc.paper.registry.set.RegistryKeySet<org.bukkit.damage.DamageType> getDamageResistantTypes() {
        Object v = meta().tags().get("minecraft:damage_resistant") instanceof Map<?, ?> m ? m.get("types") : null;
        if (v == null) {
            return null;
        }
        com.google.gson.JsonElement json;
        if (v instanceof List<?> l) {
            com.google.gson.JsonArray a = new com.google.gson.JsonArray();
            l.forEach(e -> a.add(String.valueOf(e)));
            json = a;
        } else {
            json = new com.google.gson.JsonPrimitive(String.valueOf(v));
        }
        return RegistryEntries.keySet(io.papermc.paper.registry.RegistryKey.DAMAGE_TYPE, json);
    }

    @Override
    default void setDamageResistantTypes(
            io.papermc.paper.registry.set.RegistryKeySet<org.bukkit.damage.DamageType> types) {
        if (types == null) {
            meta().tags().remove("minecraft:damage_resistant");
            return;
        }
        com.google.gson.JsonElement json = RegistryEntries.keySet(types);
        Object value;
        if (json.isJsonArray()) {
            List<Object> l = new ArrayList<>();
            json.getAsJsonArray().forEach(e -> l.add(e.getAsString()));
            value = l;
        } else {
            value = json.getAsString();
        }
        Map<String, Object> c = new java.util.LinkedHashMap<>();
        c.put("types", value);
        meta().tags().put("minecraft:damage_resistant", c);
    }
}

// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.JAVA_INT;

import java.lang.foreign.MemorySegment;
import org.bukkit.Material;
import org.bukkit.UnsafeValues;
import org.bukkit.material.MaterialData;
import org.bukkit.plugin.PluginDescriptionFile;
import org.openbukkit.abi.*;
import org.openbukkit.jvm.Native;

/**
 * Bukkit's {@link UnsafeValues}, as far as plugins use it without server internals. Legacy
 * (pre-1.13) materials convert with {@link LegacyMaterials}.
 */
@SuppressWarnings("deprecation")
public abstract class VUnsafe implements UnsafeValues {
    /** A potion's data: in NMS mode from Mojang's {@code potion} registry, else its variants only. */
    @Override
    public org.bukkit.potion.PotionType.InternalPotionData getInternalPotionData(org.bukkit.NamespacedKey key) {
        return NmsMode.running() ? NmsMode.potionData(key) : new VPotionMeta.Variants(key);
    }

    static final VUnsafe INSTANCE = Impl.create(VUnsafe.class);

    /**
     * Adds an advancement from its JSON; it stays over {@code /reload}, not over a restart (Bukkit
     * writes it to a data pack). Null when the server rejects it or the key is in use.
     */
    @Override
    public org.bukkit.advancement.Advancement loadAdvancement(org.bukkit.NamespacedKey key, String advancement) {
        try {
            return VAdvancements.load(key, advancement);
        } catch (IllegalArgumentException e) {
            org.openbukkit.jvm.Native.log(
                    SoulCore.LOG_LEVEL_WARN, "Could not load advancement " + key + ": " + e.getMessage());
            return null;
        }
    }

    /** As {@link #loadAdvancement(org.bukkit.NamespacedKey, String)}; with {@code persist} also saved in the {@code bukkit} data pack. */
    @Override
    public org.bukkit.advancement.Advancement loadAdvancement(
            net.kyori.adventure.key.Key key, String advancement, boolean persist) {
        VEntityKinds.notNull(key, "Key");
        VEntityKinds.notNull(advancement, "Advancement");
        org.bukkit.advancement.Advancement loaded =
                loadAdvancement(new org.bukkit.NamespacedKey(key.namespace(), key.value()), advancement);
        if (loaded != null && persist) {
            UnsafeEntities.persist(key, advancement);
        }
        return loaded;
    }

    @Override
    public java.util.List<org.bukkit.advancement.Advancement> loadAdvancements(
            java.util.Map<net.kyori.adventure.key.Key, String> advancements, boolean persist) {
        VEntityKinds.notNull(advancements, "Advancements");
        java.util.List<org.bukkit.advancement.Advancement> out = new java.util.ArrayList<>();
        for (var e : advancements.entrySet()) {
            org.bukkit.advancement.Advancement a = loadAdvancement(e.getKey(), e.getValue(), persist);
            if (a != null) {
                out.add(a);
            }
        }
        return out;
    }

    /** Removes the advancement and, when {@link #loadAdvancement(net.kyori.adventure.key.Key, String, boolean)} saved it, its file. */
    @Override
    public boolean removeAdvancement(org.bukkit.NamespacedKey key) {
        boolean removed = VAdvancements.remove(key);
        return UnsafeEntities.unpersist(key) || removed;
    }

    @Override
    public byte[] serializeEntity(
            org.bukkit.entity.Entity entity, io.papermc.paper.entity.EntitySerializationFlag... flags) {
        return UnsafeEntities.serialize(entity, flags);
    }

    @Override
    public org.bukkit.entity.Entity deserializeEntity(
            byte[] data, org.bukkit.World world, boolean preserveUUID, boolean preservePassengers) {
        return UnsafeEntities.deserialize(data, world, preserveUUID, preservePassengers);
    }

    /** A new id from the server's entity id counter, so custom packets never collide with an entity's. */
    @Override
    public int nextEntityId(org.bukkit.World world) {
        if (Native.table(SoulServer.NAME, SoulServer.MAJOR, 5).equals(MemorySegment.NULL)) {
            throw new UnsupportedOperationException(
                    "Open Bukkit Layer: nextEntityId needs a newer server (server 1.5)");
        }
        MemorySegment out = Native.scratch().alloc(4);
        Ctx.check(SoulServer.next_entity_id(Native.plugin, out), "nextEntityId");
        return out.get(JAVA_INT, 0);
    }

    /** The shown item: its type, count and the components the hover carries. */
    @Override
    public org.bukkit.inventory.ItemStack deserializeItemHover(
            net.kyori.adventure.text.event.HoverEvent.ShowItem hover) {
        VEntityKinds.notNull(hover, "Hover");
        java.util.Map<String, Object> nbt = new java.util.LinkedHashMap<>();
        nbt.put("id", hover.item().asString());
        nbt.put("count", hover.count());
        java.util.Map<String, Object> components = new java.util.LinkedHashMap<>();
        for (var e : hover.dataComponents().entrySet()) {
            if (e.getValue() instanceof net.kyori.adventure.text.event.DataComponentValue.TagSerializable tag) {
                components.put(
                        e.getKey().asString(), Snbt.parse(tag.asBinaryTag().string()));
            } else if (e.getValue() instanceof net.kyori.adventure.text.event.DataComponentValue.Removed) {
                components.put("!" + e.getKey().asString(), java.util.Map.of());
            }
        }
        if (!components.isEmpty()) {
            nbt.put("components", components);
        }
        VItemStack stack = VItemStack.fromSnbt(Snbt.write(nbt));
        if (stack.isEmpty()) {
            throw new IllegalArgumentException("Not an item: " + hover.item());
        }
        return stack;
    }

    @Override
    public Material toLegacy(Material material) {
        return LegacyMaterials.legacy(material, false);
    }

    @Override
    public Material fromLegacy(Material material) {
        return LegacyMaterials.modern(material, 0, false);
    }

    @Override
    public Material fromLegacy(MaterialData data) {
        return fromLegacy(data, false);
    }

    @Override
    public Material fromLegacy(MaterialData data, boolean itemPriority) {
        return LegacyMaterials.modern(data.getItemType(), data.getData(), itemPriority);
    }

    @Override
    public org.bukkit.block.data.BlockData fromLegacy(Material material, byte data) {
        return LegacyMaterials.blockData(material, data);
    }

    /** A material of a stack serialized by an older version ({@code ItemStack.deserialize}): old names too. */
    @Override
    public Material getMaterial(String material, int version) {
        Material m = Material.getMaterial(material);
        if (m == null) {
            String to = LegacyNames.newName("org/bukkit/Material", material);
            m = to != null ? Material.getMaterial(to) : null;
        }
        return m;
    }

    @Override
    public int getDataVersion() {
        return ServerGame.get().dataVersion();
    }

    @Override
    public int getProtocolVersion() {
        var s = Native.scratch();
        MemorySegment out = s.alloc(4);
        return SoulNetwork.protocol_version(Native.plugin, out) == SoulCore.STATUS_OK
                ? out.get(JAVA_INT, 0)
                : ServerGame.get().protocol();
    }

    /** A plugin without api-version is a legacy one ({@code UnsafeValues.isLegacyPlugin}), as on Paper. */
    @Override
    public boolean isSupportedApiVersion(String apiVersion) {
        return apiVersion != null && !LegacyApi.older(apiVersion, "1.13");
    }

    @Override
    public void checkSupported(PluginDescriptionFile pdf) {}

    @Override
    public String getMainLevelName() {
        return "world";
    }

    @Override
    public org.bukkit.inventory.ItemStack deserializeStack(java.util.Map<String, Object> args) {
        StringBuilder b = new StringBuilder("{id:")
                .append(Snbt.quote(String.valueOf(args.get("id"))))
                .append(",count:")
                .append(args.get("count") instanceof Number n ? n.intValue() : 1);
        if (args.get("components") instanceof String c && !c.isBlank()) {
            b.append(",components:").append(c);
        } else if (args.get("components") instanceof java.util.Map<?, ?> m && !m.isEmpty()) {
            // Paper's form: each component's value as SNBT
            java.util.Map<String, Object> components = new java.util.LinkedHashMap<>();
            for (var e : m.entrySet()) {
                components.put(String.valueOf(e.getKey()), Snbt.parse(String.valueOf(e.getValue())));
            }
            b.append(",components:").append(Snbt.write(components));
        }
        return VItemStack.fromSnbt(b.append('}').toString());
    }

    /**
     * Applies item components in the item argument's syntax ({@code [name=value,!removed]}, as
     * {@code /give} takes them after the item) to {@code stack} and returns it.
     */
    @Override
    @SuppressWarnings("unchecked")
    public org.bukkit.inventory.ItemStack modifyItemStack(org.bukkit.inventory.ItemStack stack, String arguments) {
        java.util.Map<String, Object> item = Snbt.compound(VItemStack.snbt(stack));
        java.util.Map<String, Object> components = item.get("components") instanceof java.util.Map<?, ?> m
                ? new java.util.LinkedHashMap<>((java.util.Map<String, Object>) m)
                : new java.util.LinkedHashMap<>();
        parseComponents(arguments.strip(), components);
        item.put("components", components);
        stack.setItemMeta(VItemStack.fromSnbt(Snbt.write(item)).getItemMeta());
        return stack;
    }

    /** {@code [name=value,...]} into item SNBT components; {@code !name} removes a default component. */
    static void parseComponents(String text, java.util.Map<String, Object> out) {
        if (text.isEmpty()) {
            return;
        }
        if (text.charAt(0) != '[') {
            throw new IllegalArgumentException("expected '[' at the start of " + text);
        }
        int i = 1;
        int[] end = new int[1];
        while (true) {
            i = skipSpace(text, i);
            if (i < text.length() && text.charAt(i) == ']') {
                return;
            }
            boolean remove = i < text.length() && text.charAt(i) == '!';
            int start = remove ? i + 1 : i;
            int stop = start;
            while (stop < text.length() && "=,]".indexOf(text.charAt(stop)) < 0) {
                stop++;
            }
            String name = text.substring(start, stop).strip();
            if (name.isEmpty() || stop >= text.length()) {
                throw new IllegalArgumentException("malformed item components: " + text);
            }
            String key = name.contains(":") ? name : "minecraft:" + name;
            if (remove) {
                out.remove(key);
                out.put("!" + key, new java.util.LinkedHashMap<>());
                i = stop;
            } else {
                if (text.charAt(stop) != '=') {
                    throw new IllegalArgumentException("expected '=' after " + name);
                }
                out.remove("!" + key);
                out.put(key, Snbt.parsePrefix(text, stop + 1, end));
                i = end[0];
            }
            i = skipSpace(text, i);
            if (i < text.length() && text.charAt(i) == ',') {
                i++;
            } else if (i >= text.length() || text.charAt(i) != ']') {
                throw new IllegalArgumentException("expected ',' or ']' in " + text);
            }
        }
    }

    private static int skipSpace(String text, int i) {
        while (i < text.length() && Character.isWhitespace(text.charAt(i))) {
            i++;
        }
        return i;
    }

    /** The current name of a constant the API renamed ({@code EntityType}, {@code ENDER_CRYSTAL}); the name itself otherwise. */
    @Override
    public String get(Class<?> type, String value) {
        String to = type == null || value == null
                ? null
                : LegacyNames.newName(type.getName().replace('.', '/'), value);
        return to != null ? to : value;
    }

    @Override
    public <B extends org.bukkit.Keyed> B get(
            io.papermc.paper.registry.RegistryKey<B> registry, org.bukkit.NamespacedKey key) {
        return io.papermc.paper.registry.RegistryAccess.registryAccess()
                .getRegistry(registry)
                .get(key);
    }

    /** The class as the layer would load it for that plugin; unchanged for a plugin it did not load. */
    @Override
    public byte[] processClass(org.bukkit.plugin.PluginDescriptionFile pdf, String path, byte[] clazz) {
        org.bukkit.plugin.Plugin plugin = org.bukkit.Bukkit.getPluginManager().getPlugin(pdf.getName());
        if (plugin != null && plugin.getClass().getClassLoader() instanceof VPluginClassLoader loader) {
            String name = path.endsWith(".class") ? path.substring(0, path.length() - 6) : path;
            return loader.process(name.replace('/', '.'), clazz);
        }
        return clazz;
    }

    /** As Paper: the stack in Vanilla's item form ({@code id}, {@code count}, {@code components}) as JSON, with the data version. */
    @Override
    public com.google.gson.JsonObject serializeItemAsJson(org.bukkit.inventory.ItemStack itemStack) {
        if (itemStack == null || itemStack.isEmpty()) {
            throw new IllegalArgumentException("Cannot serialize empty ItemStack");
        }
        com.google.gson.JsonObject json =
                Snbt.json(Snbt.compound(VItemStack.of(itemStack).toSnbt())).getAsJsonObject();
        json.addProperty("DataVersion", getDataVersion());
        return json;
    }

    /** A stack of {@link #serializeItemAsJson} (or Paper's): the data version is dropped, the rest read as the item. */
    @Override
    public org.bukkit.inventory.ItemStack deserializeItemFromJson(com.google.gson.JsonObject data) {
        java.util.Objects.requireNonNull(data, "data cannot be null");
        com.google.gson.JsonObject copy = data.deepCopy();
        copy.remove("DataVersion");
        VItemStack stack = VItemStack.fromSnbt(Snbt.write(Snbt.fromJson(copy)));
        if (stack.isEmpty()) {
            throw new IllegalArgumentException("Not an item: " + data);
        }
        return stack;
    }
}

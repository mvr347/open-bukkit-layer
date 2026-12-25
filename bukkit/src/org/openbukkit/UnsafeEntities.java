// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import io.papermc.paper.entity.EntitySerializationFlag;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.Registry;
import org.bukkit.World;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Player;

/**
 * {@code UnsafeValues}' entity serialization (the entity's NBT with {@code id} and
 * {@code DataVersion}, gzip-compressed as Vanilla's {@code NbtIo.writeCompressed}) and the
 * advancements it keeps in the {@code bukkit} data pack.
 */
final class UnsafeEntities {
    private UnsafeEntities() {}

    /** The data pack {@code loadAdvancement(..., true)} writes to. */
    static final String PACK = "bukkit";

    /** Entity types Vanilla never saves (its {@code noSave()} types besides the player). */
    private static final Set<EntityType> MISC = EnumSet.of(EntityType.LIGHTNING_BOLT, EntityType.FISHING_BOBBER);

    static byte[] serialize(Entity entity, EntitySerializationFlag... flags) {
        VEntityKinds.notNull(entity, "Entity");
        Set<EntitySerializationFlag> set = EnumSet.noneOf(EntitySerializationFlag.class);
        for (EntitySerializationFlag f : flags) {
            set.add(VEntityKinds.notNull(f, "Flag"));
        }
        Map<String, Object> nbt = nbt(entity, set, true);
        nbt.put("DataVersion", org.bukkit.Bukkit.getUnsafe().getDataVersion());
        var out = new ByteArrayOutputStream();
        try (var gz = new GZIPOutputStream(out)) {
            gz.write(BinaryNbt.write(nbt));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return out.toByteArray();
    }

    /** The entity's data with its {@code id}; throws where the flags do not allow it. */
    private static Map<String, Object> nbt(Entity entity, Set<EntitySerializationFlag> flags, boolean root) {
        if (entity instanceof Player) {
            if (!flags.contains(EntitySerializationFlag.PLAYER)) {
                throw new IllegalArgumentException("Cannot serialize a player without the PLAYER flag");
            }
        } else if (MISC.contains(entity.getType()) && !flags.contains(EntitySerializationFlag.MISC)) {
            throw new IllegalArgumentException(
                    "Cannot serialize misc non-saveable entity " + entity.getType() + " without the MISC flag");
        }
        if (!flags.contains(EntitySerializationFlag.FORCE)) {
            if (root && !entity.isValid()) {
                throw new IllegalArgumentException("Cannot serialize an invalid entity without the FORCE flag");
            }
            if (!entity.isPersistent()) {
                throw new IllegalArgumentException("Cannot serialize a non-persistent entity without the FORCE flag");
            }
        }
        Map<String, Object> nbt = new LinkedHashMap<>();
        nbt.put("id", entity.getType().getKey().toString());
        nbt.putAll(VEntityKinds.nbt(entity));
        nbt.remove("Passengers");
        if (flags.contains(EntitySerializationFlag.PASSENGERS)) {
            List<Object> passengers = new ArrayList<>();
            for (Entity p : entity.getPassengers()) {
                passengers.add(nbt(p, flags, false));
            }
            if (!passengers.isEmpty()) {
                nbt.put("Passengers", passengers);
            }
        }
        return nbt;
    }

    static Entity deserialize(byte[] data, World world, boolean preserveUUID, boolean preservePassengers) {
        VEntityKinds.notNull(data, "Data");
        VEntityKinds.notNull(world, "World");
        Map<String, Object> nbt;
        try (var in = new GZIPInputStream(new ByteArrayInputStream(data))) {
            nbt = new LinkedHashMap<>(BinaryNbt.read(in.readAllBytes()));
        } catch (IOException | RuntimeException e) {
            throw new IllegalArgumentException("Not serialized entity data: " + e.getMessage(), e);
        }
        nbt.remove("DataVersion");
        EntityType type = type(nbt.remove("id"));
        if (type == EntityType.PLAYER) {
            throw new IllegalArgumentException("Players cannot be deserialized");
        }
        Object uuid = nbt.remove("UUID");
        if (!preservePassengers) {
            nbt.remove("Passengers");
        } else if (!preserveUUID) {
            stripUuids(nbt);
        }
        List<?> pos = nbt.get("Pos") instanceof List<?> l && l.size() == 3 ? l : List.of(0.0, 0.0, 0.0);
        Location at = new Location(
                world,
                ((Number) pos.get(0)).doubleValue(),
                ((Number) pos.get(1)).doubleValue(),
                ((Number) pos.get(2)).doubleValue());
        java.util.UUID kept = preserveUUID ? VEntityKinds.uuid(uuid) : null;
        java.util.UUID id = kept != null ? kept : java.util.UUID.randomUUID();
        return VWorldGaps.Unspawned.create((VWorld) world, type, at, nbt, id);
    }

    private static EntityType type(Object id) {
        NamespacedKey key = id instanceof String s ? NamespacedKey.fromString(s) : null;
        EntityType type = key == null ? null : Registry.ENTITY_TYPE.get(key);
        if (type == null || type == EntityType.UNKNOWN) {
            throw new IllegalArgumentException("Unknown entity type " + id);
        }
        return type;
    }

    /** Drops the UUIDs of the passengers, at every depth. */
    private static void stripUuids(Map<String, Object> nbt) {
        if (nbt.get("Passengers") instanceof List<?> list) {
            List<Object> copy = new ArrayList<>();
            for (Object p : list) {
                if (p instanceof Map<?, ?> m) {
                    @SuppressWarnings("unchecked")
                    Map<String, Object> passenger = new LinkedHashMap<>((Map<String, Object>) m);
                    passenger.remove("UUID");
                    stripUuids(passenger);
                    copy.add(passenger);
                }
            }
            nbt.put("Passengers", copy);
        }
    }

    // ----- Persisted advancements

    private static Path file(net.kyori.adventure.key.Key key) {
        return VDatapacks.folder()
                .resolve(PACK)
                .resolve("data")
                .resolve(key.namespace())
                .resolve("advancement")
                .resolve(key.value() + ".json");
    }

    /** Saves the advancement's JSON in the {@code bukkit} pack, which the server loads on the next start. */
    static synchronized void persist(net.kyori.adventure.key.Key key, String json) {
        Path pack = VDatapacks.folder().resolve(PACK);
        try {
            Path meta = pack.resolve("pack.mcmeta");
            if (!Files.exists(meta)) {
                Files.createDirectories(pack);
                Files.writeString(
                        meta,
                        "{\"pack\":{\"description\":\"Data pack for resources provided by Bukkit plugins\","
                                + "\"min_format\":82,\"max_format\":" + Integer.MAX_VALUE + "}}",
                        StandardCharsets.UTF_8);
            }
            Path file = file(key);
            Files.createDirectories(file.getParent());
            Files.writeString(file, json, StandardCharsets.UTF_8);
        } catch (IOException e) {
            org.openbukkit.jvm.Native.log(
                    org.openbukkit.abi.SoulCore.LOG_LEVEL_WARN,
                    "Could not save advancement " + key.asString() + ": " + e.getMessage());
        }
    }

    /** Deletes a saved advancement's file; whether there was one. */
    static synchronized boolean unpersist(NamespacedKey key) {
        try {
            return Files.deleteIfExists(file(key));
        } catch (IOException e) {
            return false;
        }
    }
}

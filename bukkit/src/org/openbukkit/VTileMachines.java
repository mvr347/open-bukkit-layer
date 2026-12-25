// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static org.openbukkit.VTileKinds.*;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.kyori.adventure.text.Component;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.Registry;
import org.bukkit.block.structure.Mirror;
import org.bukkit.block.structure.StructureRotation;
import org.bukkit.block.structure.UsageMode;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.util.BlockVector;

/** Tile states of blocks that work on their own: spawners, beacons, command blocks and structure blocks. */
final class VTileMachines {
    private VTileMachines() {}

    // ----- Spawners

    /** A monster spawner: what it spawns and its timing and ranges. */
    public abstract static class VSpawner extends VTileState
            implements org.bukkit.block.CreatureSpawner, VSpawnerTimes {
        @Override
        public Object spawnTag(String key) {
            return get(key);
        }

        @Override
        public void spawnTag(String key, Object value) {
            put(key, value);
        }

        protected VSpawner(VWorld world, int x, int y, int z, int state) {
            super(world, x, y, z, state);
        }

        @Override
        public EntityType getSpawnedType() {
            if (get("SpawnData") instanceof Map<?, ?> d && d.get("entity") instanceof Map<?, ?> e) {
                NamespacedKey k = key(e.get("id"));
                return k == null ? null : Registry.ENTITY_TYPE.get(k);
            }
            return null;
        }

        /** The path of the spawned entity's id ({@code zombie}), null when the spawner spawns nothing. */
        @Override
        @Deprecated
        public String getCreatureTypeName() {
            if (get("SpawnData") instanceof Map<?, ?> d && d.get("entity") instanceof Map<?, ?> e) {
                NamespacedKey k = key(e.get("id"));
                return k == null ? null : k.getKey();
            }
            return null;
        }

        /** The type by its legacy name ({@code EntityType.fromName}); an unknown name empties the spawner. */
        @Override
        @Deprecated
        @SuppressWarnings("deprecation")
        public void setCreatureTypeByName(String creatureType) {
            setSpawnedType(creatureType == null ? null : EntityType.fromName(creatureType));
        }

        private void spawnData(Map<String, Object> entity) {
            put("SpawnData", new LinkedHashMap<>(Map.of("entity", entity)));
            put("SpawnPotentials", new ArrayList<>());
        }

        @Override
        public void setSpawnedType(EntityType type) {
            if (type != null && (!type.isSpawnable() || type == EntityType.UNKNOWN)) {
                throw new IllegalArgumentException("Can't spawn EntityType " + type + " from mob spawners!");
            }
            Map<String, Object> entity = new LinkedHashMap<>();
            if (type != null) {
                entity.put("id", type.getKey().toString());
            }
            spawnData(entity);
        }
    }

    // ----- Beacons

    /** A beacon: its pyramid tier and chosen effects. */
    public abstract static class VBeacon extends VTileState implements org.bukkit.block.Beacon {
        protected VBeacon(VWorld world, int x, int y, int z, int state) {
            super(world, x, y, z, state);
        }

        @Override
        public int getTier() {
            return getInt("Levels", 0);
        }

        private PotionEffect effect(String key, boolean primary) {
            NamespacedKey k = key(get(key));
            PotionEffectType type = k == null ? null : Registry.EFFECT.get(k);
            if (type == null) {
                return null;
            }
            int tier = getTier();
            boolean strong = primary && tier >= 4 && k.equals(key(get("secondary_effect")));
            return new PotionEffect(type, (9 + tier * 2) * 20, strong ? 1 : 0, true, true);
        }

        @Override
        public PotionEffect getPrimaryEffect() {
            return effect("primary_effect", true);
        }

        @Override
        public PotionEffect getSecondaryEffect() {
            return effect("secondary_effect", false);
        }

        private void setEffect(String key, PotionEffectType type) {
            if (type == null) {
                if (get(key) != null) {
                    throw new UnsupportedOperationException(
                            "Open Bukkit Layer: clearing a beacon's effect is not implemented yet");
                }
                return;
            }
            put(key, type.getKey().toString());
        }

        @Override
        public void setPrimaryEffect(PotionEffectType type) {
            setEffect("primary_effect", type);
        }

        @Override
        public void setSecondaryEffect(PotionEffectType type) {
            setEffect("secondary_effect", type);
        }

        /** Paper's effect range ({@code Paper.Range}, a plugin's), else Vanilla's by the tier. */
        @Override
        public double getEffectRange() {
            return get("Paper.Range") instanceof Number n && n.doubleValue() >= 0
                    ? n.doubleValue()
                    : getTier() * 10 + 10;
        }

        @Override
        public void setEffectRange(double range) {
            put("Paper.Range", range < 0 ? -1.0 : range);
        }

        @Override
        public void resetEffectRange() {
            put("Paper.Range", -1.0);
        }

        @Override
        public Collection<LivingEntity> getEntitiesInRange() {
            List<LivingEntity> out = new ArrayList<>();
            int tier = getTier();
            if (tier <= 0) {
                return out;
            }
            double r = getEffectRange();
            for (Player p : world.getPlayers()) {
                Location l = p.getLocation();
                if (l.getX() >= x - r
                        && l.getX() <= x + 1 + r
                        && l.getZ() >= z - r
                        && l.getZ() <= z + 1 + r
                        && l.getY() >= y - r
                        && l.getY() <= y + 1 + r + world.getMaxHeight() - world.getMinHeight()) {
                    out.add(p);
                }
            }
            return out;
        }
    }

    // ----- Command blocks

    /** A command block: its command, name, last output and success count. */
    public abstract static class VCommandBlock extends VTileState implements org.bukkit.block.CommandBlock {
        protected VCommandBlock(VWorld world, int x, int y, int z, int state) {
            super(world, x, y, z, state);
        }

        @Override
        public String getCommand() {
            return get("Command") instanceof String s ? s : "";
        }

        @Override
        public void setCommand(String command) {
            put("Command", command == null ? "" : command);
        }

        @Override
        public Component name() {
            Component c = customName();
            return c == null ? Component.text("@") : c;
        }

        @Override
        public void name(Component name) {
            customName(name == null ? Component.text("@") : name);
        }

        @Override
        public String getName() {
            return net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer.legacySection()
                    .serialize(name());
        }

        @Override
        public void setName(String name) {
            name(name == null ? null : Texts.legacy(name));
        }

        @Override
        public Component lastOutput() {
            Component c = text("LastOutput");
            return c == null ? Component.empty() : c;
        }

        @Override
        public void lastOutput(Component output) {
            put("LastOutput", textNbt(output));
        }

        @Override
        public int getSuccessCount() {
            return getInt("SuccessCount", 0);
        }

        @Override
        public void setSuccessCount(int count) {
            put("SuccessCount", count);
        }
    }

    // ----- Structure blocks

    /** A structure block: its structure, area, transformation and mode. */
    public abstract static class VStructure extends VTileState implements org.bukkit.block.Structure {
        /** Vanilla's largest size and offset per axis. */
        private static final int MAX = 48;

        protected VStructure(VWorld world, int x, int y, int z, int state) {
            super(world, x, y, z, state);
        }

        private String string(String key) {
            return get(key) instanceof String s ? s : "";
        }

        @Override
        public String getStructureName() {
            return string("name");
        }

        @Override
        public void setStructureName(String name) {
            if (name == null) {
                throw new IllegalArgumentException("Structure name cannot be null");
            }
            put("name", name);
        }

        @Override
        public String getAuthor() {
            return string("author");
        }

        @Override
        public void setAuthor(String author) {
            if (author == null || author.isEmpty()) {
                throw new IllegalArgumentException("Author name cannot be null nor empty");
            }
            put("author", author);
        }

        @Override
        public void setAuthor(LivingEntity entity) {
            if (entity == null) {
                throw new IllegalArgumentException("Structure Block author entity cannot be null");
            }
            put("author", entity.getName());
        }

        private BlockVector vector(String prefix) {
            return new BlockVector(getInt(prefix + "X", 0), getInt(prefix + "Y", 0), getInt(prefix + "Z", 0));
        }

        private void vector(String prefix, BlockVector v) {
            put(prefix + "X", v.getBlockX());
            put(prefix + "Y", v.getBlockY());
            put(prefix + "Z", v.getBlockZ());
        }

        @Override
        public BlockVector getRelativePosition() {
            return vector("pos");
        }

        @Override
        public void setRelativePosition(BlockVector v) {
            if (Math.abs(v.getBlockX()) > MAX || Math.abs(v.getBlockY()) > MAX || Math.abs(v.getBlockZ()) > MAX) {
                throw new IllegalArgumentException("Structure Block position vector must be between -48 and 48");
            }
            vector("pos", v);
        }

        @Override
        public BlockVector getStructureSize() {
            return vector("size");
        }

        @Override
        public void setStructureSize(BlockVector v) {
            if (v.getBlockX() < 0
                    || v.getBlockY() < 0
                    || v.getBlockZ() < 0
                    || v.getBlockX() > MAX
                    || v.getBlockY() > MAX
                    || v.getBlockZ() > MAX) {
                throw new IllegalArgumentException("Structure Block size vector must be between 0 and 48");
            }
            vector("size", v);
        }

        private <E extends Enum<E>> E value(String key, Class<E> type, E fallback) {
            try {
                return Enum.valueOf(type, string(key));
            } catch (IllegalArgumentException e) {
                return fallback;
            }
        }

        @Override
        public Mirror getMirror() {
            return value("mirror", Mirror.class, Mirror.NONE);
        }

        @Override
        public void setMirror(Mirror mirror) {
            put("mirror", mirror.name());
        }

        @Override
        public StructureRotation getRotation() {
            return value("rotation", StructureRotation.class, StructureRotation.NONE);
        }

        @Override
        public void setRotation(StructureRotation rotation) {
            put("rotation", rotation.name());
        }

        @Override
        public UsageMode getUsageMode() {
            return value("mode", UsageMode.class, UsageMode.DATA);
        }

        @Override
        public void setUsageMode(UsageMode mode) {
            put("mode", mode.name());
        }

        @Override
        public boolean isIgnoreEntities() {
            return getBool("ignoreEntities");
        }

        @Override
        public void setIgnoreEntities(boolean ignore) {
            put("ignoreEntities", ignore);
        }

        @Override
        public boolean isShowAir() {
            return getBool("showair");
        }

        @Override
        public void setShowAir(boolean show) {
            put("showair", show);
        }

        @Override
        public boolean isBoundingBoxVisible() {
            return getBool("showboundingbox");
        }

        @Override
        public void setBoundingBoxVisible(boolean show) {
            put("showboundingbox", show);
        }

        @Override
        public float getIntegrity() {
            return get("integrity") instanceof Number n ? n.floatValue() : 1;
        }

        @Override
        public void setIntegrity(float integrity) {
            if (integrity < 0 || integrity > 1) {
                throw new IllegalArgumentException("Integrity must be between 0.0f and 1.0f");
            }
            put("integrity", integrity);
        }

        @Override
        public long getSeed() {
            return get("seed") instanceof Number n ? n.longValue() : 0;
        }

        @Override
        public void setSeed(long seed) {
            put("seed", seed);
        }

        @Override
        public String getMetadata() {
            return string("metadata");
        }

        @Override
        public void setMetadata(String metadata) {
            if (metadata == null) {
                throw new IllegalArgumentException("Structure metadata cannot be null");
            }
            put("metadata", metadata);
        }
    }
}

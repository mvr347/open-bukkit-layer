// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.JAVA_DOUBLE;
import static java.lang.foreign.ValueLayout.JAVA_INT;

import java.lang.foreign.MemorySegment;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.text.Component;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.PistonMoveReaction;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.util.BoundingBox;
import org.openbukkit.abi.*;
import org.openbukkit.jvm.Native;

/**
 * What every entity answers besides {@link VEntity}'s members (#529): collisions with the world,
 * entity events and animations its viewers see, snapshots and copies of its data, sounds and the
 * places it is in (rain, water, powder snow), as Vanilla's {@code Entity} answers them.
 */
public interface VEntityMore extends Entity, VEntityBody.KEntity {
    // ----- Packets for the entity's viewers

    /** An animation of the entity for the players that see it, and for itself when it is a player. */
    static void animate(Entity e, ClientApi.Animation a, boolean self) {
        java.util.List<java.util.UUID> viewers = new java.util.ArrayList<>();
        for (Player p : e.getTrackedBy()) {
            viewers.add(p.getUniqueId());
        }
        if (self && e instanceof Player) {
            viewers.add(e.getUniqueId());
        }
        ClientApi.animate(e.getEntityId(), a, viewers);
    }

    /** An animation of the entity for some players. */
    static void animate(Entity e, ClientApi.Animation a, Collection<Player> players) {
        java.util.List<java.util.UUID> viewers = new java.util.ArrayList<>();
        for (Player p : players) {
            viewers.add(p.getUniqueId());
        }
        ClientApi.animate(e.getEntityId(), a, viewers);
    }

    @Override
    default void playEffect(org.bukkit.EntityEffect effect) {
        if (!effect.isApplicableTo(this)) {
            throw new IllegalArgumentException(effect + " does not apply to " + getType());
        }
        animate(this, ClientApi.Animation.event(effect.getData()), true);
    }

    @Override
    default void broadcastHurtAnimation(Collection<Player> players) {
        // Vanilla's hurt direction of the entity is not known to the layer: straight ahead.
        animate(this, ClientApi.Animation.hurt(0), players);
    }

    @Override
    default Set<Player> getTrackedPlayers() {
        return getTrackedBy();
    }

    @Override
    default boolean isTrackedBy(Player player) {
        if (player == null) {
            throw new IllegalArgumentException("player cannot be null");
        }
        return getTrackedBy().contains(player);
    }

    // ----- Collisions with the world

    /** What a box overlaps in the entity's world ({@link SoulWorlds.box_hit} bits), the world border included. */
    private int boxCheck(double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
        var s = Native.scratch();
        MemorySegment area = s.alloc(SoulCore.Aabb.SIZE);
        area.set(JAVA_DOUBLE, SoulCore.Aabb.min + SoulCore.Vec3.x, minX);
        area.set(JAVA_DOUBLE, SoulCore.Aabb.min + SoulCore.Vec3.y, minY);
        area.set(JAVA_DOUBLE, SoulCore.Aabb.min + SoulCore.Vec3.z, minZ);
        area.set(JAVA_DOUBLE, SoulCore.Aabb.max + SoulCore.Vec3.x, maxX);
        area.set(JAVA_DOUBLE, SoulCore.Aabb.max + SoulCore.Vec3.y, maxY);
        area.set(JAVA_DOUBLE, SoulCore.Aabb.max + SoulCore.Vec3.z, maxZ);
        MemorySegment out = s.alloc(4);
        Ctx.check(
                SoulWorlds.box_check(
                        Ctx.current(),
                        Api.world(((VEntity) this).worldId()),
                        area,
                        SoulWorlds.COLLIDE_FLAG_BORDER,
                        out),
                "Entity collision check");
        return out.get(JAVA_INT, 0);
    }

    @Override
    default boolean collidesAt(Location location) {
        VEntityKinds.sameWorld(this, location);
        double half = getWidth() / 2;
        // Vanilla's noCollision of the moved box, shrunk by 1e-7 as it does.
        return (boxCheck(
                                location.getX() - half + 1e-7,
                                location.getY() + 1e-7,
                                location.getZ() - half + 1e-7,
                                location.getX() + half - 1e-7,
                                location.getY() + getHeight() - 1e-7,
                                location.getZ() + half - 1e-7)
                        & SoulWorlds.BOX_HIT_COLLISION)
                != 0;
    }

    @Override
    default boolean wouldCollideUsing(BoundingBox box) {
        return (boxCheck(
                                box.getMinX() + 1e-7,
                                box.getMinY() + 1e-7,
                                box.getMinZ() + 1e-7,
                                box.getMaxX() - 1e-7,
                                box.getMaxY() - 1e-7,
                                box.getMaxZ() - 1e-7)
                        & SoulWorlds.BOX_HIT_COLLISION)
                != 0;
    }

    // ----- Its data: snapshots and copies

    /** Vanilla's {@code HasVisualFire}: the entity shows as burning without burning. */
    @Override
    default boolean isVisualFire() {
        return VEntityKinds.bool(this, "HasVisualFire");
    }

    @Override
    default void setVisualFire(boolean fire) {
        VEntityKinds.merge(this, "HasVisualFire", VEntityKinds.b(fire));
    }

    /**
     * Vanilla knows only "shown" and "not forced": {@code FALSE} cannot hide real fire and is
     * kept as not set.
     */
    @Override
    default net.kyori.adventure.util.TriState getVisualFire() {
        return isVisualFire() ? net.kyori.adventure.util.TriState.TRUE : net.kyori.adventure.util.TriState.NOT_SET;
    }

    @Override
    default void setVisualFire(net.kyori.adventure.util.TriState fire) {
        setVisualFire(fire == net.kyori.adventure.util.TriState.TRUE);
    }

    /** The entity's data as {@code /summon} takes it (without its UUID); null for a player. */
    private Map<String, Object> summonData() {
        if (this instanceof Player) {
            return null;
        }
        Map<String, Object> data = new java.util.LinkedHashMap<>(VEntityKinds.nbt(this));
        data.remove("UUID");
        // the selected item is only in what NBT predicates compare, not in a player's saved data
        if (this instanceof Player) {
            data.remove("SelectedItem");
        }
        return data;
    }

    @Override
    default String getAsString() {
        Map<String, Object> data =
                this instanceof Player ? new java.util.LinkedHashMap<>(VEntityKinds.nbt(this)) : summonData();
        if (data == null || data.isEmpty()) {
            return null;
        }
        data.remove("UUID");
        // As Paper: the saved data without the position, its keys sorted (Vanilla's NBT printer)
        data.remove("Pos");
        data.put("id", getType().getKey().toString());
        return Snbt.write(sorted(data));
    }

    /** A copy of NBT data with the keys of every compound sorted. */
    private static Object sorted(Object v) {
        if (v instanceof Map<?, ?> m) {
            Map<String, Object> out = new java.util.TreeMap<>();
            m.forEach((k, x) -> out.put(String.valueOf(k), sorted(x)));
            return out;
        }
        if (v instanceof List<?> l) {
            List<Object> out = new java.util.ArrayList<>(l.size());
            l.forEach(x -> out.add(sorted(x)));
            return out;
        }
        return v;
    }

    @Override
    default org.bukkit.entity.EntitySnapshot createSnapshot() {
        // as Paper: a removed entity (killed, discarded, converted) and an unsaved one are not saved
        if (this instanceof VEntity v && v.removed()) return null;
        Map<String, Object> data = VEntityKinds.detached(this);
        boolean saved = data == null
                ? isPersistent()
                : !(data.get("Bukkit.persist") instanceof Number persist && persist.intValue() == 0);
        if (!saved) return null;
        return snapshotNow();
    }

    /** The snapshot a copy is made of: as on Paper also of a removed entity, while the layer has its data. */
    private org.bukkit.entity.EntitySnapshot copied() {
        if (this instanceof org.bukkit.entity.HumanEntity) {
            throw new UnsupportedOperationException("Cannot copy human entities"); // as Paper
        }
        boolean lost = this instanceof VEntity v
                && v.removedData == null
                && v.kept(VEntity.KEPT_CONVERTED, 0) == 0
                && VEntityKinds.detached(this) == null
                && v.removed();
        org.bukkit.entity.EntitySnapshot snapshot = lost ? null : snapshotNow();
        if (snapshot == null) {
            throw new IllegalArgumentException("Error creating new entity.");
        }
        return snapshot;
    }

    /** The entity's data as a snapshot. */
    private org.bukkit.entity.EntitySnapshot snapshotNow() {
        Map<String, Object> data = summonData();
        if (data == null) {
            return null;
        }
        if (this instanceof VEntity v
                && VEntityKinds.detached(this) == null
                && v.removedData == null
                && org.openbukkit.abi.SoulEntities.hostMinor() < 19
                && !getPersistentDataContainer().isEmpty()) {
            throw new UnsupportedOperationException("Copying persistent data requires entities 1.19");
        }
        data.remove("Pos");
        return new Snapshot(getType(), Snbt.write(data));
    }

    /** An entity's type and data, to spawn copies of it. */
    record Snapshot(EntityType type, String snbt) implements org.bukkit.entity.EntitySnapshot {
        @Override
        public EntityType getEntityType() {
            return type;
        }

        @Override
        public String getAsString() {
            return snbt;
        }

        @Override
        public Entity createEntity(World world) {
            VEntityKinds.notNull(world, "World");
            return VWorldGaps.Unspawned.create(
                    (VWorld) world, type, new Location(world, 0, 0, 0), VEntityKinds.compound(snbt));
        }

        @Override
        public Entity createEntity(Location to) {
            if (to.getWorld() == null) {
                throw new IllegalArgumentException("Location has no world");
            }
            Entity e = createEntity(to.getWorld());
            // Paper's setPos: the place of the location, the turn of the entity
            Location at = to.clone();
            at.setYaw(e.getYaw());
            at.setPitch(e.getPitch());
            Map<String, Object> data = VEntityKinds.detached(e);
            if (data.containsKey("block_pos")) {
                data.put("block_pos", new int[] {to.getBlockX(), to.getBlockY(), to.getBlockZ()});
            }
            // Paper's World.addEntity: the copy also when a listener cancelled its spawn
            if (VWorldGaps.Unspawned.add(e, at, to.getWorld()) == null) {
                throw new IllegalArgumentException("Could not spawn " + type + " at " + to);
            }
            return e;
        }
    }

    /** A copy of the entity with all its data, in no world yet ({@code World.addEntity} spawns it). */
    @Override
    default Entity copy() {
        String data = copied().getAsString();
        return VWorldGaps.Unspawned.create((VWorld) getWorld(), getType(), getLocation(), VEntityKinds.compound(data));
    }

    @Override
    default Entity copy(Location to) {
        var copy = copied();
        PaperRefusals.ENTITY_ADD.check();
        return copy.createEntity(to);
    }

    @Override
    default int getInvulnerableTime() {
        return this instanceof VEntity v ? (int) v.kept(VEntity.KEPT_INVULNERABLE_TIME, 0) : 0;
    }

    @Override
    default void setInvulnerableTime(int ticks) {
        // Paper's field apart from a living entity's no-damage ticks: neither saved nor sent, kept here
        if (ticks < 0) {
            throw new IllegalArgumentException("ticks must be >= 0");
        }
        if (this instanceof VEntity v) {
            v.keep(VEntity.KEPT_INVULNERABLE_TIME, ticks);
        }
    }

    @Override
    default boolean isMarkedInvulnerable() {
        return isInvulnerable();
    }

    // ----- What the entity is and how it sounds

    /**
     * The item a player picks for the entity in creative mode: its spawn egg, else the item of
     * the same name (armor stands, boats, minecarts, paintings, ...); empty for none.
     */
    @Override
    default ItemStack getPickItemStack() {
        String key = getType().getKey().getKey();
        Material m = Material.matchMaterial(key + "_spawn_egg");
        if (m == null || !m.isItem()) {
            m = Material.matchMaterial(key);
        }
        return m == null || !m.isItem() || m.isAir() ? ItemStack.empty() : new ItemStack(m);
    }

    /** Vanilla's push reaction: decorations, markers and clouds ignore pistons, spectators too. */
    @Override
    default PistonMoveReaction getPistonMoveReaction() {
        return switch (getType()) {
            case AREA_EFFECT_CLOUD,
                    MARKER,
                    ITEM_FRAME,
                    GLOW_ITEM_FRAME,
                    PAINTING,
                    LEASH_KNOT,
                    BLOCK_DISPLAY,
                    ITEM_DISPLAY,
                    TEXT_DISPLAY,
                    INTERACTION -> PistonMoveReaction.IGNORE;
            case PLAYER ->
                ((Player) this).getGameMode() == org.bukkit.GameMode.SPECTATOR
                        ? PistonMoveReaction.IGNORE
                        : PistonMoveReaction.MOVE;
            default -> PistonMoveReaction.MOVE;
        };
    }

    @Override
    default org.bukkit.SoundCategory getSoundCategory() {
        if (this instanceof Player) {
            return org.bukkit.SoundCategory.PLAYERS;
        }
        if (this instanceof org.bukkit.entity.Item) {
            return org.bukkit.SoundCategory.AMBIENT;
        }
        return this instanceof org.bukkit.entity.Enemy
                ? org.bukkit.SoundCategory.HOSTILE
                : org.bukkit.SoundCategory.NEUTRAL;
    }

    /** A sound event by key, null when the server has none of that name. */
    static org.bukkit.Sound sound(String key) {
        return io.papermc.paper.registry.RegistryAccess.registryAccess()
                .getRegistry(io.papermc.paper.registry.RegistryKey.SOUND_EVENT)
                .get(NamespacedKey.minecraft(key));
    }

    /** The prefix of the entity's swim and fall sounds: players', hostile mobs' or the generic ones. */
    private String soundGroup() {
        if (this instanceof Player) {
            return "entity.player.";
        }
        return this instanceof org.bukkit.entity.Monster ? "entity.hostile." : "entity.generic.";
    }

    @Override
    default org.bukkit.Sound getSwimSound() {
        return getType() == EntityType.DOLPHIN ? sound("entity.dolphin.swim") : sound(soundGroup() + "swim");
    }

    @Override
    default org.bukkit.Sound getSwimSplashSound() {
        return getType() == EntityType.DOLPHIN ? sound("entity.dolphin.splash") : sound(soundGroup() + "splash");
    }

    @Override
    default org.bukkit.Sound getSwimHighSpeedSplashSound() {
        if (this instanceof Player) {
            return sound("entity.player.splash.high_speed");
        }
        return sound("entity.generic.splash");
    }

    // ----- Where the entity is

    @Override
    default boolean isInPowderedSnow() {
        return getLocation().getBlock().getType() == Material.POWDER_SNOW;
    }

    /** Vanilla's {@code isRainingAt}: rain falls on the block (no block above it, a biome where it rains). */
    private static boolean rainAt(World world, int x, int y, int z) {
        if (!world.hasStorm() || world.getHighestBlockYAt(x, z, org.bukkit.HeightMap.MOTION_BLOCKING) >= y) {
            return false;
        }
        com.google.gson.JsonObject biome = VWorld.registryEntry(
                "minecraft:worldgen/biome", world.getBiome(x, y, z).getKey().toString());
        com.google.gson.JsonElement precipitation = biome.get("has_precipitation");
        return precipitation != null && precipitation.getAsBoolean() && world.getTemperature(x, y, z) >= 0.15;
    }

    /** Rain at the entity's feet or at the top of its box, as Vanilla checks. */
    @Override
    default boolean isInRain() {
        Location at = getLocation();
        World w = at.getWorld();
        return rainAt(w, at.getBlockX(), at.getBlockY(), at.getBlockZ())
                || rainAt(w, at.getBlockX(), (int) Math.floor(at.getY() + getHeight()), at.getBlockZ());
    }

    /** Whether the entity's eyes are in water (Vanilla's default eyes: 85 % of its height). */
    @Override
    default boolean isUnderWater() {
        Location at = getLocation();
        double eye = this instanceof org.bukkit.entity.LivingEntity l ? l.getEyeHeight() : getHeight() * 0.85;
        Block b = at.getWorld().getBlockAt(at.getBlockX(), (int) Math.floor(at.getY() + eye), at.getBlockZ());
        Material type = b.getType();
        return type == Material.WATER
                || type == Material.BUBBLE_COLUMN
                || b.getBlockData() instanceof org.bukkit.block.data.Waterlogged w && w.isWaterlogged();
    }

    // ----- Rotation and teleports

    @Override
    default void lookAt(double x, double y, double z, io.papermc.paper.entity.LookAnchor anchor) {
        java.util.Objects.requireNonNull(anchor, "anchor");
        if (this instanceof VPlayer p && ClientApi.on()) {
            ClientApi.lookAt(p.getUniqueId(), anchor.ordinal(), x, y, z, -1, 0);
            turn(p, x, y, z, anchor);
            return;
        }
        if (this instanceof VPlayer p) {
            ClientPackets.send(
                    p.getUniqueId(),
                    ClientPackets.of(
                            "minecraft:player_look_at",
                            new ClientPackets.Buf()
                                    .varInt(anchor.ordinal())
                                    .i64(Double.doubleToLongBits(x))
                                    .i64(Double.doubleToLongBits(y))
                                    .i64(Double.doubleToLongBits(z))
                                    .bool(false)));
            turn(p, x, y, z, anchor);
            return;
        }
        float[] r = rotationTo(this, x, y, z, anchor);
        setRotation(r[0], r[1]);
    }

    /** Vanilla's {@code lookAt} rotation (yaw, pitch) from the entity's feet or eyes to a point. */
    private static float[] rotationTo(
            Entity e, double x, double y, double z, io.papermc.paper.entity.LookAnchor anchor) {
        Location from =
                anchor == io.papermc.paper.entity.LookAnchor.EYES && e instanceof org.bukkit.entity.LivingEntity l
                        ? l.getEyeLocation()
                        : e.getLocation();
        double dx = x - from.getX();
        double dy = y - from.getY();
        double dz = z - from.getZ();
        double flat = Math.sqrt(dx * dx + dz * dz);
        // Vanilla's arithmetic: Mth.atan2, degrees by the float pi, wrapped
        double pi = (float) Math.PI;
        return new float[] {
            VMath.wrapDegrees((float) (VMath.atan2(dz, dx) * 180.0F / pi) - 90.0F),
            VMath.wrapDegrees((float) -(VMath.atan2(dy, flat) * 180.0F / pi))
        };
    }

    /** A player's {@code lookAt}: Vanilla turns the server's player at once too; the client answers with the same rotation. */
    static void turn(VPlayer p, double x, double y, double z, io.papermc.paper.entity.LookAnchor anchor) {
        float[] r = rotationTo(p, x, y, z, anchor);
        p.setProp(SoulEntities.PROP_YAW, Location.normalizeYaw(r[0]), "Player.lookAt");
        p.setProp(SoulEntities.PROP_PITCH, Location.normalizePitch(r[1]), "Player.lookAt");
    }

    /**
     * A teleport with Paper's flags: the relative ones keep parts of the motion. The entity
     * states change nothing any more: what rides the entity always comes along, and the entity
     * always leaves its vehicle.
     */
    @Override
    default boolean teleport(
            Location location,
            org.bukkit.event.player.PlayerTeleportEvent.TeleportCause cause,
            io.papermc.paper.entity.TeleportFlag... flags) {
        return ((VEntityCommon) this).teleport(location, cause, Teleports.bits(flags));
    }

    // ----- Teams and allies

    @Override
    default Component teamDisplayName() {
        org.bukkit.scoreboard.Team team = team(this);
        Component name = name();
        Component shown = name;
        if (team != null) {
            net.kyori.adventure.text.format.TextColor color = team.hasColor() ? team.color() : null;
            shown = Component.empty()
                    .append(team.prefix())
                    .append(color == null ? name : name.colorIfAbsent(color))
                    .append(team.suffix());
        }
        // Vanilla's getDisplayName: hovering shows the entity, shift-clicking inserts its UUID (a player's name)
        if (getType() != org.bukkit.entity.EntityType.UNKNOWN) {
            shown = shown.hoverEvent(net.kyori.adventure.text.event.HoverEvent.showEntity(
                    getType().getKey(), getUniqueId(), name));
        }
        if (this instanceof Player p) {
            return shown.insertion(p.getName())
                    .clickEvent(net.kyori.adventure.text.event.ClickEvent.suggestCommand("/tell " + p.getName() + " "));
        }
        return shown.insertion(getUniqueId().toString());
    }

    /** The main scoreboard's team of an entity; null for none. */
    static org.bukkit.scoreboard.Team team(Entity e) {
        return org.bukkit.Bukkit.getScoreboardManager().getMainScoreboard().getEntryTeam(e.getScoreboardEntryName());
    }

    /**
     * Paper's additional allied rules, per entity while it is loaded; entries of entities that
     * are gone are dropped when the table grows.
     */
    Map<UUID, Map<Key, Predicate<Entity>>> ALLIED = new java.util.concurrent.ConcurrentHashMap<>();

    @Override
    default void addAdditionalAlliedRule(Key key, Predicate<Entity> rule) {
        if (ALLIED.size() >= 1024 && !ALLIED.containsKey(getUniqueId())) {
            ALLIED.keySet().removeIf(id -> org.bukkit.Bukkit.getEntity(id) == null);
        }
        ALLIED.computeIfAbsent(getUniqueId(), id -> new java.util.concurrent.ConcurrentHashMap<>())
                .put(key, rule);
    }

    @Override
    default void removeAdditionalAlliedRule(Key key) {
        if (key == null) {
            throw new IllegalArgumentException("key cannot be null");
        }
        Map<Key, Predicate<Entity>> rules = ALLIED.get(getUniqueId());
        if (rules != null) {
            rules.remove(Key.key(key.namespace(), key.value()));
            if (rules.isEmpty()) {
                ALLIED.remove(getUniqueId());
            }
        }
    }

    @Override
    default void removeAdditionalAlliedRule(net.kyori.adventure.key.Namespaced key) {
        if (key instanceof Key k) {
            removeAdditionalAlliedRule(k);
        } else if (key instanceof NamespacedKey k) {
            removeAdditionalAlliedRule(Key.key(k.getNamespace(), k.getKey()));
        }
    }

    @Override
    default Map<Key, Predicate<Entity>> getAdditionalAlliedRules() {
        Map<Key, Predicate<Entity>> rules = ALLIED.get(getUniqueId());
        return rules == null ? Map.of() : java.util.Collections.unmodifiableMap(rules);
    }

    /**
     * Vanilla's {@code isAlliedTo}: on the same team, or the owner of a tamed animal; then
     * Paper's additional rules.
     */
    @Override
    default boolean isAlliedTo(Entity other) {
        if (other == null) {
            return false;
        }
        if (other.getUniqueId().equals(getUniqueId())) {
            return true;
        }
        org.bukkit.scoreboard.Team mine = team(this);
        if (mine != null && mine.equals(team(other))) {
            return true;
        }
        if (this instanceof org.bukkit.entity.Tameable t && t.isTamed()) {
            UUID owner = t.getOwnerUniqueId();
            if (other.getUniqueId().equals(owner)) {
                return true;
            }
            Entity o = org.bukkit.Bukkit.getEntity(owner);
            if (o != null && o != this && o.isAlliedTo(other)) {
                return true;
            }
        }
        Map<Key, Predicate<Entity>> rules = ALLIED.get(getUniqueId());
        if (rules != null) {
            for (Predicate<Entity> rule : rules.values()) {
                if (rule.test(other)) {
                    return true;
                }
            }
        }
        return false;
    }
}

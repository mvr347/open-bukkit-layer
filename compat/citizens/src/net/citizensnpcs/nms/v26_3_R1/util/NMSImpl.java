// SPDX-License-Identifier: GPL-3.0-only
package net.citizensnpcs.nms.v26_3_R1.util;

import com.mojang.authlib.GameProfile;
import com.mojang.authlib.GameProfileRepository;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import net.citizensnpcs.api.ai.NavigatorParameters;
import net.citizensnpcs.api.command.CommandManager;
import net.citizensnpcs.api.command.exception.CommandException;
import net.citizensnpcs.api.npc.BlockBreaker;
import net.citizensnpcs.api.npc.NPC;
import net.citizensnpcs.api.util.BoundingBox;
import net.citizensnpcs.api.util.EntityDim;
import net.citizensnpcs.api.util.SpigotUtil;
import net.citizensnpcs.npc.ai.MCNavigationStrategy;
import net.citizensnpcs.npc.ai.MCTargetStrategy;
import net.citizensnpcs.npc.skin.SkinnableEntity;
import net.citizensnpcs.trait.EntityPoseTrait;
import net.citizensnpcs.util.EntityMetadataValue;
import net.citizensnpcs.util.EntityPacketTracker;
import net.citizensnpcs.util.NMS;
import net.citizensnpcs.util.NMSBridge;
import net.citizensnpcs.util.PlayerAnimation;
import org.bukkit.Location;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.command.BlockCommandSender;
import org.bukkit.entity.Enderman;
import org.bukkit.entity.Entity;
import org.bukkit.entity.FishHook;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Ocelot;
import org.bukkit.entity.Player;
import org.bukkit.entity.Tameable;
import org.bukkit.event.entity.CreatureSpawnEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryView;
import org.bukkit.inventory.meta.SkullMeta;
import org.bukkit.scoreboard.Team;
import org.bukkit.util.Vector;
import org.openbukkit.Npcs;
import org.openbukkit.abi.*;
import org.openbukkit.compat.citizens.Bridge;

/**
 * Soulshale's bridge for Citizens, under the name Citizens loads for this Minecraft version: its
 * NPCs are Soulshale NPCs ({@code npc_spawn}), moved by Soulshale's pathfinding and physics.
 * Written for the Open Bukkit Layer; it contains no code of Citizens' own bridge. What it does not map is
 * listed in {@code compat/citizens/README.md}.
 */
public final class NMSImpl implements NMSBridge {
    /** The point each NPC walks straight to ({@link #setDestination}). */
    private final Map<UUID, Location> destinations = new ConcurrentHashMap<>();

    public NMSImpl() {}

    @Override
    public void load(CommandManager commands) {
        Bridge.registerControllers();
        Bridge.adventureMessages();
        Bridge.startTicking();
    }

    @Override
    public void shutdown() {}

    // ----- Spawning and removing

    @Override
    public void addEntityToWorld(Entity entity, CreatureSpawnEvent.SpawnReason reason, Consumer<Boolean> callback) {
        callback.accept(Bridge.spawn(entity));
    }

    @Override
    public void remove(Entity entity) {
        Bridge.despawn(entity);
        destinations.remove(entity.getUniqueId());
    }

    @Override
    public void removeFromWorld(Entity entity) {
        remove(entity);
    }

    @Override
    public boolean isValid(Entity entity) {
        return entity != null && entity.isValid();
    }

    @Override
    public void addOrRemoveFromPlayerList(Entity entity, boolean remove) {
        // Soulshale's player NPCs are never in the server's player list.
    }

    @Override
    public void removeFromServerPlayerList(Player player) {}

    @Override
    public void registerEntityClass(Class<?> clazz, Object type) {}

    @Override
    public void replaceTrackerEntry(Entity entity) {}

    @Override
    public void removeHookIfNecessary(FishHook hook) {}

    @Override
    public Runnable playerTicker(NPC npc, Player player) {
        return () -> {};
    }

    // ----- Navigation and movement

    @Override
    public MCNavigationStrategy.MCNavigator getTargetNavigator(
            Entity entity, Location dest, NavigatorParameters params) {
        return Bridge.toPoint(entity, dest, params);
    }

    @Override
    public MCNavigationStrategy.MCNavigator getTargetNavigator(
            Entity entity, Iterable<Vector> path, NavigatorParameters params) {
        return Bridge.toPoint(entity, Bridge.last(entity, path), params);
    }

    @Override
    public MCTargetStrategy.TargetNavigator getTargetNavigator(
            Entity entity, Entity target, NavigatorParameters params) {
        return Bridge.toEntity(entity, target, params);
    }

    @Override
    public boolean canNavigateTo(Entity entity, Location dest, NavigatorParameters params) {
        return entity.getWorld().equals(dest.getWorld());
    }

    @Override
    public void setDestination(Entity entity, double x, double y, double z, float speed) {
        destinations.put(entity.getUniqueId(), new Location(entity.getWorld(), x, y, z));
        Npcs.moveTo(entity, x, y, z, Bridge.modifier(entity, speed));
    }

    @Override
    public Location getDestination(Entity entity) {
        return destinations.get(entity.getUniqueId());
    }

    @Override
    public void cancelMoveDestination(Entity entity) {
        destinations.remove(entity.getUniqueId());
        Location at = entity.getLocation();
        Npcs.moveTo(entity, at.getX(), at.getY(), at.getZ(), 0);
    }

    @Override
    public void setNavigationTarget(Entity entity, Entity target, float speed) {
        Location to = target.getLocation();
        Npcs.navigate(entity, to.getX(), to.getY(), to.getZ(), speed > 0 ? Bridge.modifier(entity, speed) : 1);
    }

    @Override
    public void setNavigationType(Entity entity, NMS.MinecraftNavigationType type) {}

    @Override
    public void updateNavigationWorld(Entity entity, World world) {}

    @Override
    public void updatePathfindingRange(NPC npc, float range) {
        if (npc.getEntity() instanceof LivingEntity living) {
            Bridge.attributeBase(living, "follow_range", range);
        }
    }

    @Override
    public void setLocationDirectly(Entity entity, Location location) {
        entity.teleport(location);
    }

    @Override
    public void setShouldJump(Entity entity) {
        Npcs.set(entity, SoulEntities.PROP_JUMP, 1);
    }

    @Override
    public boolean shouldJump(Entity entity) {
        return false;
    }

    @Override
    public void trySwim(Entity entity) {
        trySwim(entity, 0.04f);
    }

    @Override
    public void trySwim(Entity entity, float power) {
        if (entity.isInWater() || entity.isInLava()) {
            Vector v = entity.getVelocity();
            entity.setVelocity(v.setY(v.getY() + power));
        }
    }

    @Override
    public void setVerticalMovement(Entity entity, double movement) {}

    @Override
    public float getForwardBackwardMovement(Entity entity) {
        return 0;
    }

    @Override
    public float getXZMovement(Entity entity) {
        return 0;
    }

    @Override
    public float getMovementSpeed(Entity entity) {
        return entity instanceof LivingEntity living ? (float) Bridge.attribute(living, "movement_speed", 0.1) : 0.1f;
    }

    @Override
    public float getStepHeight(Entity entity) {
        return entity instanceof LivingEntity living ? (float) Bridge.attribute(living, "step_height", 0.6) : 0.6f;
    }

    @Override
    public void setStepHeight(Entity entity, float height) {
        if (entity instanceof LivingEntity living) {
            Bridge.attributeBase(living, "step_height", height);
        }
    }

    @Override
    public boolean isOnGround(Entity entity) {
        return entity.isOnGround();
    }

    @Override
    public void setNoGravity(Entity entity, boolean noGravity) {
        entity.setGravity(!noGravity);
    }

    @Override
    public void setNoPhysics(Entity entity, boolean noPhysics) {}

    @Override
    public void mount(Entity entity, Entity passenger) {
        if (passenger != null) {
            entity.addPassenger(passenger);
        }
    }

    @Override
    public List<Entity> getPassengers(Entity entity) {
        return entity.getPassengers();
    }

    @Override
    public Entity getVehicle(Entity entity) {
        return entity.getVehicle();
    }

    // ----- Looking

    @Override
    public void look(Entity entity, Entity to) {
        Location eye = to instanceof LivingEntity l ? l.getEyeLocation() : to.getLocation();
        look(entity, eye, false, true);
    }

    @Override
    public void look(Entity entity, float yaw, float pitch) {
        Npcs.set(entity, SoulEntities.PROP_YAW, yaw);
        Npcs.set(entity, SoulEntities.PROP_BODY_YAW, yaw);
        Npcs.set(entity, SoulEntities.PROP_HEAD_YAW, yaw);
        Npcs.set(entity, SoulEntities.PROP_PITCH, pitch);
    }

    @Override
    public void look(Entity entity, Location to, boolean headOnly, boolean immediate) {
        Location from = entity instanceof LivingEntity l ? l.getEyeLocation() : entity.getLocation();
        double dx = to.getX() - from.getX();
        double dy = to.getY() - from.getY();
        double dz = to.getZ() - from.getZ();
        float yaw = (float) Math.toDegrees(Math.atan2(-dx, dz));
        float pitch = (float) -Math.toDegrees(Math.atan2(dy, Math.sqrt(dx * dx + dz * dz)));
        if (headOnly) {
            Npcs.set(entity, SoulEntities.PROP_HEAD_YAW, yaw);
            Npcs.set(entity, SoulEntities.PROP_PITCH, pitch);
        } else {
            look(entity, yaw, pitch);
        }
    }

    @Override
    public float getHeadYaw(Entity entity) {
        return (float) Bridge.property(
                entity, SoulEntities.PROP_HEAD_YAW, entity.getLocation().getYaw());
    }

    @Override
    public float getYaw(Entity entity) {
        return (float) Bridge.property(
                entity, SoulEntities.PROP_YAW, entity.getLocation().getYaw());
    }

    @Override
    public void setHeadYaw(Entity entity, float yaw) {
        Npcs.set(entity, SoulEntities.PROP_HEAD_YAW, yaw);
    }

    @Override
    public void setBodyYaw(Entity entity, float yaw) {
        Npcs.set(entity, SoulEntities.PROP_BODY_YAW, yaw);
    }

    @Override
    public void setHeadAndBodyYaw(Entity entity, float yaw) {
        Npcs.set(entity, SoulEntities.PROP_YAW, yaw);
        Npcs.set(entity, SoulEntities.PROP_BODY_YAW, yaw);
        Npcs.set(entity, SoulEntities.PROP_HEAD_YAW, yaw);
    }

    @Override
    public void setPitch(Entity entity, float pitch) {
        Npcs.set(entity, SoulEntities.PROP_PITCH, pitch);
    }

    @Override
    public void sendPositionUpdate(
            Entity entity, Iterable<Player> to, boolean position, Float bodyYaw, Float pitch, Float headYaw) {
        // The server sends the NPC's rotation to everyone who sees it (gap: per player).
        if (bodyYaw != null) {
            Npcs.set(entity, SoulEntities.PROP_YAW, bodyYaw);
            Npcs.set(entity, SoulEntities.PROP_BODY_YAW, bodyYaw);
        }
        if (pitch != null) {
            Npcs.set(entity, SoulEntities.PROP_PITCH, pitch);
        }
        if (headYaw != null) {
            Npcs.set(entity, SoulEntities.PROP_HEAD_YAW, headYaw);
        }
    }

    // ----- Combat, poses and animations

    @Override
    public void attack(LivingEntity attacker, LivingEntity target) {
        if (!Npcs.attack(attacker, target)) {
            // Not a mob (or a miss): Bukkit's damage by the attacker.
            Bridge.damage(attacker, target);
        }
    }

    @Override
    public void setPose(Entity entity, EntityPoseTrait.EntityPose pose) {
        Bridge.pose(entity, pose.name());
    }

    @Override
    public boolean isSneaking(Entity entity) {
        return Bridge.property(entity, SoulEntities.PROP_POSE, 0) == 5;
    }

    @Override
    public void setSneaking(Entity entity, boolean sneaking) {
        Bridge.pose(entity, sneaking ? "CROUCHING" : "STANDING");
    }

    @Override
    public void sleep(Player player, boolean sleep) {
        Bridge.pose(player, sleep ? "SLEEPING" : "STANDING");
    }

    @Override
    public void playAnimation(PlayerAnimation animation, Player player, Iterable<Player> to) {
        Bridge.animate(animation.name(), player, to);
    }

    @Override
    public void setSitting(Ocelot ocelot, boolean sitting) {}

    @Override
    public void setSitting(Tameable tameable, boolean sitting) {
        if (tameable instanceof org.bukkit.entity.Sittable s) {
            s.setSitting(sitting);
        }
    }

    @Override
    public void setEndermanAngry(Enderman enderman, boolean angry) {}

    @Override
    public BlockBreaker getBlockBreaker(Entity entity, Block block, BlockBreaker.BlockBreakerConfiguration config) {
        return Bridge.blockBreaker(block);
    }

    // ----- Shape

    @Override
    public BoundingBox getBoundingBox(Entity entity) {
        return BoundingBox.convert(entity.getBoundingBox());
    }

    @Override
    public BoundingBox getCollisionBox(Block block) {
        // The block's own box, relative to it: a full block for solid blocks (gap: no shapes).
        return block.getType().isSolid() ? new BoundingBox(0, 0, 0, 1, 1, 1) : BoundingBox.EMPTY;
    }

    @Override
    public boolean isSolid(Block block) {
        return block.getType().isSolid();
    }

    @Override
    public double getWidth(Entity entity) {
        return entity.getWidth();
    }

    @Override
    public void setBoundingBox(Entity entity, BoundingBox box) {}

    @Override
    public void setDimensions(Entity entity, EntityDim dim) {}

    // ----- Names, profiles and skins

    @Override
    public void setCustomName(Entity entity, Object component, String legacy) {
        entity.setCustomName(legacy);
    }

    @Override
    public GameProfile fillProfileProperties(GameProfile profile, boolean requireSecure) throws Throwable {
        return Bridge.fill(profile);
    }

    @Override
    public GameProfileRepository getGameProfileRepository() {
        return Bridge.profiles();
    }

    @Override
    public GameProfile getProfile(Player player) {
        if (player instanceof SkinnableEntity skinnable) {
            return skinnable.gameProfile();
        }
        return new GameProfile(player.getUniqueId(), player.getName());
    }

    @Override
    public GameProfile getProfile(SkullMeta meta) {
        return Bridge.profileOf(meta);
    }

    @Override
    public void setProfile(SkullMeta meta, GameProfile profile) {
        Bridge.setProfile(meta, profile);
    }

    @Override
    public boolean sendTabListAdd(Player recipient, Player listPlayer) {
        // The server adds a player NPC to its viewers' player infos with the NPC itself.
        return true;
    }

    @Override
    public void sendTabListRemove(Player recipient, Collection<Player> players) {
        // Player NPCs are unlisted; the server keeps their entries while they exist.
    }

    @Override
    public void sendTeamPacket(Player recipient, Team team, int mode) {}

    @Override
    public void setOpWithoutSaving(Player player, boolean op) {}

    // ----- Packets and other server internals (gaps)

    @Override
    public EntityPacketTracker createPacketTracker(Entity entity, EntityPacketTracker.PacketBundler bundler) {
        return null;
    }

    @Override
    public EntityPacketTracker getPacketTracker(Entity entity) {
        return null;
    }

    @Override
    public List<EntityMetadataValue> getMetadata(Entity entity) {
        return List.of();
    }

    @Override
    public Collection<Player> getViewingPlayers(Entity entity) {
        return Bridge.viewers(entity);
    }

    @Override
    public void sendCameraPacket(Player player, Entity entity) {}

    @Override
    public void sendComponent(Player player, Object component) {
        net.kyori.adventure.text.Component text = Bridge.toNative(component);
        if (text != null) {
            player.sendMessage(text);
        }
    }

    @Override
    public String getSoundPath(Sound sound) throws CommandException {
        try {
            return org.bukkit.Registry.SOUNDS.getKeyOrThrow(sound).getKey();
        } catch (RuntimeException e) {
            throw new CommandException("unknown sound " + sound);
        }
    }

    @Override
    public Entity getSource(BlockCommandSender sender) {
        return null;
    }

    @Override
    public InventoryView openAnvilInventory(Player player, Inventory inventory, String title) {
        return null;
    }

    @Override
    public void updateInventoryTitle(Player player, SpigotUtil.InventoryViewAPI view, String title) {}
}

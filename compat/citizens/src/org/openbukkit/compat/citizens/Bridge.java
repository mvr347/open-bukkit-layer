// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit.compat.citizens;

import com.mojang.authlib.GameProfile;
import com.mojang.authlib.GameProfileRepository;
import com.mojang.authlib.properties.Property;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import net.citizensnpcs.api.ai.NavigatorParameters;
import net.citizensnpcs.api.ai.tree.BehaviorStatus;
import net.citizensnpcs.api.npc.BlockBreaker;
import net.citizensnpcs.npc.EntityControllers;
import net.citizensnpcs.npc.ai.MCNavigationStrategy;
import net.citizensnpcs.npc.ai.MCTargetStrategy;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.Registry;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.block.Block;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.inventory.meta.SkullMeta;
import org.bukkit.util.Vector;
import org.openbukkit.Npcs;
import org.openbukkit.abi.*;

/** What the Citizens bridge ({@code NMSImpl}) does on Soulshale, in the adapter's own package. */
public final class Bridge {
    private Bridge() {}

    /** Vanilla's poses in protocol order (Citizens names them as Vanilla does). */
    private static final List<String> POSES = List.of(
            "STANDING",
            "FALL_FLYING",
            "SLEEPING",
            "SWIMMING",
            "SPIN_ATTACK",
            "CROUCHING",
            "LONG_JUMPING",
            "DYING",
            "CROAKING",
            "USING_TONGUE",
            "SITTING",
            "ROARING",
            "SNIFFING",
            "EMERGING",
            "DIGGING",
            "SLIDING",
            "SHOOTING",
            "INHALING");

    /** Every living type (and players) gets Soulshale's controller; armor stands are no NPCs here. */
    public static void registerControllers() {
        for (EntityType type : EntityType.values()) {
            if (type == EntityType.PLAYER || type.isAlive() && type.isSpawnable() && type != EntityType.ARMOR_STAND) {
                EntityControllers.setEntityControllerForType(type, OpenBukkitController.forType(type));
            }
        }
    }

    /**
     * Citizens sends chat to players through Adventure's Bukkit platform, whose audiences need
     * Minecraft's internals (NMS mode). Its audiences here are the Bukkit senders themselves: a
     * message is Adventure's JSON, read by the server's own Adventure ({@link #toNative}). They
     * come from the stand-in {@code BukkitAudiences.create}; this sets them when Citizens has none.
     */
    public static void adventureMessages() {
        try {
            Class<?> messaging = Class.forName("net.citizensnpcs.api.util.Messaging");
            java.lang.reflect.Field audiences = messaging.getDeclaredField("AUDIENCES");
            audiences.setAccessible(true);
            if (audiences.get(null) != null) {
                return;
            }
            audiences.set(null, audiences(messaging.getClassLoader()));
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            org.bukkit.Bukkit.getLogger().warning("Citizens' chat messages to players stay plain: " + e);
        }
    }

    /**
     * Citizens' {@code BukkitAudiences} (its relocated type, loaded by {@code loader}): every
     * audience it hands out is the Bukkit sender it was asked for.
     */
    @SuppressWarnings("unchecked")
    public static <T> T audiences(ClassLoader loader) {
        try {
            Class<?> platform = Class.forName("clib.net.kyori.adventure.platform.bukkit.BukkitAudiences", true, loader);
            Class<?> audience = Class.forName("clib.net.kyori.adventure.audience.Audience", true, loader);
            return (T) java.lang.reflect.Proxy.newProxyInstance(loader, new Class<?>[] {platform}, (p, m, args) -> {
                if (m.getReturnType() == audience) {
                    java.util.List<Object> to = new java.util.ArrayList<>();
                    if (args != null && args.length > 0 && args[0] instanceof org.bukkit.command.CommandSender cs) {
                        to.add(cs);
                    }
                    return audience(loader, audience, to);
                }
                return defaultValue(m.getReturnType());
            });
        } catch (ClassNotFoundException e) {
            throw new IllegalStateException("Citizens' Adventure is not loaded", e);
        }
    }

    /** An Adventure audience (Citizens' relocated type) of Bukkit senders. */
    private static Object audience(ClassLoader loader, Class<?> type, java.util.List<Object> to) {
        return java.lang.reflect.Proxy.newProxyInstance(loader, new Class<?>[] {type}, (p, m, args) -> {
            if (args != null
                    && args.length >= 1
                    && (m.getName().equals("sendMessage") || m.getName().equals("sendActionBar"))) {
                net.kyori.adventure.text.Component text = toNative(args[args.length == 1 ? 0 : args.length - 1]);
                if (text == null && args.length > 1) {
                    text = toNative(args[0]);
                }
                if (text != null) {
                    for (Object o : to) {
                        if (m.getName().equals("sendActionBar") && o instanceof Player player) {
                            player.sendActionBar(text);
                        } else {
                            ((org.bukkit.command.CommandSender) o).sendMessage(text);
                        }
                    }
                }
                return null;
            }
            if (m.getName().equals("equals")) {
                return p == args[0];
            }
            if (m.getName().equals("hashCode")) {
                return System.identityHashCode(p);
            }
            return defaultValue(m.getReturnType());
        });
    }

    private static Object defaultValue(Class<?> type) {
        if (type == boolean.class) {
            return false;
        }
        if (type == int.class
                || type == long.class
                || type == short.class
                || type == byte.class
                || type == char.class) {
            return 0;
        }
        if (type == float.class || type == double.class) {
            return 0.0;
        }
        return null;
    }

    /**
     * The server's Adventure component of one of Citizens' (relocated) components, through
     * Adventure's JSON; null for anything else.
     */
    public static net.kyori.adventure.text.Component toNative(Object component) {
        if (component == null) {
            return null;
        }
        if (component instanceof net.kyori.adventure.text.Component c) {
            return c;
        }
        try {
            ClassLoader loader = component.getClass().getClassLoader();
            Class<?> type = Class.forName("clib.net.kyori.adventure.text.Component", false, loader);
            if (!type.isInstance(component)) {
                return null;
            }
            Class<?> gson = Class.forName(
                    "clib.net.kyori.adventure.text.serializer.gson.GsonComponentSerializer", true, loader);
            Object serializer = gson.getMethod("gson").invoke(null);
            Object json = gson.getMethod("serialize", type).invoke(serializer, component);
            return net.kyori.adventure.text.serializer.gson.GsonComponentSerializer.gson()
                    .deserialize((String) json);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            return null;
        }
    }

    /**
     * The spawned NPCs: they are updated every tick ({@link #tick}). By identity: entities are
     * equal by UUID, and a respawned NPC has the old one's.
     */
    private static final java.util.Set<NpcMob> SPAWNED =
            java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());

    /**
     * Updates the spawned NPCs every tick, as Citizens' own entities do from their tick on Paper
     * (traits, navigation, looking): started with the bridge.
     */
    public static void startTicking() {
        org.bukkit.Bukkit.getScheduler().runTaskTimer(net.citizensnpcs.api.CitizensAPI.getPlugin(), Bridge::tick, 1, 1);
    }

    private static void tick() {
        if (SPAWNED.isEmpty()) {
            return;
        }
        for (NpcMob mob : List.copyOf(SPAWNED)) {
            if (!(mob.npc instanceof net.citizensnpcs.npc.CitizensNPC npc) || !mob.spawned) {
                continue;
            }
            try {
                boolean ai = npc.useMinecraftAI();
                if (ai != mob.ai) {
                    mob.ai = ai;
                    Npcs.set(mob, SoulEntities.PROP_NPC_AI, ai ? 1 : 0);
                }
                npc.update();
            } catch (RuntimeException | LinkageError e) {
                org.bukkit.Bukkit.getLogger().warning("Citizens NPC " + npc.getId() + " update failed: " + e);
            }
        }
    }

    /** Adds an NPC's entity to its world. */
    public static boolean spawn(Entity entity) {
        if (entity instanceof NpcMob npc && npc.spawn()) {
            SPAWNED.add(npc);
            return true;
        }
        return false;
    }

    /** Removes an NPC's entity. */
    public static void despawn(Entity entity) {
        if (entity instanceof NpcMob npc) {
            npc.despawn();
            SPAWNED.remove(npc);
        } else if (entity != null) {
            entity.remove();
        }
    }

    public static MCNavigationStrategy.MCNavigator toPoint(Entity entity, Location dest, NavigatorParameters params) {
        return new Navigators.ToPoint(entity, dest, params);
    }

    public static Location last(Entity entity, Iterable<Vector> path) {
        return Navigators.last(entity, path);
    }

    public static MCTargetStrategy.TargetNavigator toEntity(Entity entity, Entity target, NavigatorParameters params) {
        return new Navigators.ToEntity(entity, target, params);
    }

    private static AttributeInstance instance(LivingEntity e, String key) {
        try {
            Attribute a = Registry.ATTRIBUTE.get(NamespacedKey.minecraft(key));
            return a == null ? null : e.getAttribute(a);
        } catch (RuntimeException ex) {
            return null;
        }
    }

    /** An attribute's value; {@code fallback} when the entity has none. */
    public static double attribute(LivingEntity e, String key, double fallback) {
        AttributeInstance a = instance(e, key);
        return a == null ? fallback : a.getValue();
    }

    /** Sets an attribute's base value when the entity has the attribute. */
    public static void attributeBase(LivingEntity e, String key, double value) {
        AttributeInstance a = instance(e, key);
        if (a != null) {
            try {
                a.setBaseValue(value);
            } catch (RuntimeException ex) {
                // out of the attribute's range
            }
        }
    }

    /**
     * The speed modifier of Soulshale's navigation and move control for one of Citizens' speeds,
     * which are movement speeds themselves (Citizens' base speed is the entity's {@code
     * movement_speed}; a player NPC's is a player's 0.1).
     */
    public static double modifier(Entity entity, double speed) {
        double base = entity instanceof NpcHuman
                ? 0.1
                : entity instanceof LivingEntity l ? attribute(l, "movement_speed", 0) : 0;
        return base > 0 ? speed / base : 1.0;
    }

    /** Damage by an attacker that is no Soulshale mob: its attack damage, at least 1. */
    public static void damage(LivingEntity attacker, LivingEntity target) {
        target.damage(Math.max(1, attribute(attacker, "attack_damage", 1)), attacker);
    }

    /** Sets a pose by its Vanilla name. */
    public static void pose(Entity entity, String name) {
        int id = POSES.indexOf(name);
        if (id >= 0) {
            Npcs.set(entity, SoulEntities.PROP_POSE, id);
        }
    }

    /** Citizens' player animations: arm swings and critical hits as {@code animate}, sleeping and sneaking as poses. */
    public static void animate(String animation, Player npc, Iterable<Player> to) {
        int action = switch (animation) {
            case "ARM_SWING" -> 0;
            case "ARM_SWING_OFFHAND" -> 3;
            case "CRIT" -> 4;
            case "MAGIC_CRIT" -> 5;
            case "LEAVE_BED" -> 2;
            default -> -1;
        };
        switch (animation) {
            case "SLEEP" -> pose(npc, "SLEEPING");
            case "STOP_SLEEPING", "LEAVE_BED", "STOP_SNEAKING" -> pose(npc, "STANDING");
            case "SNEAK" -> pose(npc, "CROUCHING");
            default -> {}
        }
        if (action < 0) {
            return;
        }
        java.io.ByteArrayOutputStream fields = new java.io.ByteArrayOutputStream();
        Npcs.writeVarInt(fields, npc.getEntityId());
        fields.write(action);
        byte[] body = fields.toByteArray();
        for (Player p : to) {
            Npcs.send(p.getUniqueId(), "animate", body);
        }
    }

    /** A block breaker that breaks the block at once (gap: no breaking time or animation). */
    public static BlockBreaker blockBreaker(Block block) {
        return new BlockBreaker() {
            private boolean done;

            @Override
            public void reset() {
                done = false;
            }

            @Override
            public BehaviorStatus run() {
                if (!done) {
                    done = true;
                    block.breakNaturally();
                }
                return BehaviorStatus.SUCCESS;
            }

            @Override
            public boolean shouldExecute() {
                return !done;
            }
        };
    }

    public static GameProfile fill(GameProfile profile) throws Exception {
        return Profiles.fill(profile);
    }

    public static GameProfileRepository profiles() {
        return Profiles.INSTANCE;
    }

    /** A skull's owner as Mojang's profile. */
    public static GameProfile profileOf(SkullMeta meta) {
        var p = meta.getPlayerProfile();
        if (p == null) {
            return null;
        }
        com.google.common.collect.Multimap<String, Property> map =
                com.google.common.collect.LinkedHashMultimap.create();
        for (var q : p.getProperties()) {
            map.put(q.getName(), new Property(q.getName(), q.getValue(), q.getSignature()));
        }
        return new GameProfile(
                p.getId() == null ? new UUID(0, 0) : p.getId(),
                p.getName() == null ? "" : p.getName(),
                new com.mojang.authlib.properties.PropertyMap(map));
    }

    /** Sets a skull's owner from Mojang's profile. */
    public static void setProfile(SkullMeta meta, GameProfile profile) {
        var p = Bukkit.createProfile(profile.id(), profile.name());
        for (Property q : profile.properties().values()) {
            p.setProperty(new com.destroystokyo.paper.profile.ProfileProperty(q.name(), q.value(), q.signature()));
        }
        meta.setPlayerProfile(p);
    }

    /** Only the local draft has no server properties yet. */
    public static double property(Entity entity, int prop, double draftValue) {
        if (entity instanceof NpcMob mob && !mob.spawned) {
            return draftValue;
        }
        return Npcs.get(entity, prop);
    }

    /** The online players that see an entity. */
    public static Collection<Player> viewers(Entity entity) {
        if (entity instanceof NpcMob mob && !mob.spawned) {
            return List.of();
        }
        List<Player> out = new ArrayList<>();
        for (UUID id : Npcs.viewers(entity)) {
            Player p = Bukkit.getPlayer(id);
            if (p != null) {
                out.add(p);
            }
        }
        return out;
    }
}

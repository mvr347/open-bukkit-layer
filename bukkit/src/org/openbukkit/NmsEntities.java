// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

/** Mojang entities a plugin makes without adding them to a world. Only loaded in NMS mode. */
final class NmsEntities {
    private NmsEntities() {}

    /** Paper's entity task lists on the shadow server, which plugins read through it (MagicSpells). */
    static void listSchedulers(Object server) throws ReflectiveOperationException {
        net.minecraft.server.MinecraftServer.class
                .getField("entitySchedulerTickList")
                .set(server, VFolia.ENTITY_SCHEDULERS);
    }

    /** Paper's {@code Entity.bukkitEntity}: the Bukkit object {@code getBukkitEntity()} gives out once made. */
    private static final class Own {
        static final java.lang.reflect.Field FIELD;

        static {
            try {
                FIELD = net.minecraft.world.entity.Entity.class.getField("bukkitEntity");
            } catch (NoSuchFieldException e) {
                throw new ExceptionInInitializerError(e);
            }
        }
    }

    /**
     * Paper's {@code getBukkitEntity()} of a Mojang entity a plugin made that is only in a shadow
     * level (CMI's chat bubbles and holograms: text displays it sends as packets): a Bukkit object
     * of its type whose data, and so every display setter, is the entity's own, kept as the
     * entity's Bukkit object. Null for a player (an NPC plugin's own).
     */
    static Object view(net.minecraft.world.entity.Entity e, VWorld world) {
        if (e instanceof net.minecraft.world.entity.player.Player) {
            return null;
        }
        org.bukkit.entity.EntityType type =
                org.bukkit.craftbukkit.entity.CraftEntityType.minecraftToBukkit(e.getType());
        if (!(VEntity.create(world, e.getUUID(), type) instanceof VEntity view)) {
            return null;
        }
        view.shadow = e;
        view.cacheLocation(new org.bukkit.Location(world, e.getX(), e.getY(), e.getZ(), e.getYRot(), e.getXRot()));
        try {
            Own.FIELD.set(e, view);
        } catch (IllegalAccessException x) {
            throw new IllegalStateException(x);
        }
        return view;
    }

    /** The entity is now in Soulshale's world: its view (if any) reads and writes the world's entity. */
    static void adopted(net.minecraft.world.entity.Entity e) {
        try {
            if (Own.FIELD.get(e) instanceof VEntity view && view.shadow == e) {
                view.shadow = null;
                PacketEntities.adopted(view);
            }
        } catch (IllegalAccessException x) {
            throw new IllegalStateException(x);
        }
    }

    /** The saved data of a Mojang entity as SNBT. */
    static String data(Object entity) {
        var e = (net.minecraft.world.entity.Entity) entity;
        var out = net.minecraft.world.level.storage.TagValueOutput.createWithContext(
                net.minecraft.util.ProblemReporter.DISCARDING, e.registryAccess());
        e.saveWithoutId(out);
        return out.buildResult().toString();
    }

    /** Loads a Mojang entity from data (SNBT), as vanilla copies an entity. */
    static void load(Object entity, String snbt) {
        var e = (net.minecraft.world.entity.Entity) entity;
        e.load(net.minecraft.world.level.storage.TagValueInput.create(
                net.minecraft.util.ProblemReporter.DISCARDING,
                e.registryAccess(),
                org.openbukkit.nms.Values.tag(snbt)));
    }

    /**
     * {@code CraftEntity.getHandle()} of an entity a plugin made outside the world ({@code
     * World.createEntity}; Prism reads one per type through NBT-API for its defaults): on Paper a
     * Mojang entity before it is added. One of its type in the world's shadow level, in no list of
     * it, kept with the entity and loaded with the entity's data at each call; what a plugin changes
     * on it goes into the entity's data when it is added ({@link #draftChanges}).
     */
    static Object draft(VEntity entity, VWorldGaps.Unspawned.State state) {
        synchronized (state) {
            var e = (net.minecraft.world.entity.Entity) state.mojang;
            if (e == null) {
                var level = (net.minecraft.server.level.ServerLevel) NmsBridge.level((VWorld) entity.getWorld());
                var type = (net.minecraft.world.entity.EntityType<?>)
                        org.bukkit.craftbukkit.entity.CraftEntityType.bukkitToMinecraftHolder(entity.getType())
                                .value();
                // no spawn checks: they read the world's difficulty, which an event may not own
                e = type.create(
                        level,
                        new net.minecraft.world.entity.EntitySpawnRequest(
                                net.minecraft.world.entity.EntitySpawnReason.LOAD, true));
                if (e == null) {
                    throw new UnsupportedOperationException(
                            "CraftEntity.getHandle: no Mojang class for " + entity.getType());
                }
                e.setUUID(entity.getUniqueId());
                state.mojang = e;
            } else {
                draftChanges(state);
            }
            load(e, Snbt.write(state.snapshot()));
            state.mojangData = data(e);
            return e;
        }
    }

    /** The tags a plugin changed on the Mojang entity of {@link #draft} since its last load, into the entity's spawn data. */
    static void draftChanges(VWorldGaps.Unspawned.State state) {
        synchronized (state) {
            String now = data(state.mojang);
            if (now.equals(state.mojangData)) {
                return;
            }
            var before = VEntityKinds.compound(state.mojangData);
            var after = VEntityKinds.compound(now);
            after.forEach((k, v) -> {
                // the UUID as well: a rolled back mob comes back as the one it was
                Object was = before.get(k);
                if (k.equals("UUID") ? !java.util.Arrays.equals((int[]) v, (int[]) was) : !v.equals(was)) {
                    state.nbt.put(k, v);
                }
            });
            before.keySet().stream().filter(k -> !after.containsKey(k)).forEach(state.nbt::remove);
            state.mojangData = now;
        }
    }

    /** A new Mojang entity of a Bukkit entity class at {@code at} ({@code CraftWorld.createEntity}). */
    static Object create(
            VWorld world, org.bukkit.Location at, Class<? extends org.bukkit.entity.Entity> type, boolean randomize) {
        org.bukkit.entity.EntityType bukkit = null;
        for (org.bukkit.entity.EntityType t : org.bukkit.entity.EntityType.values()) {
            if (t.getEntityClass() == type && t != org.bukkit.entity.EntityType.UNKNOWN) {
                bukkit = t;
                break;
            }
        }
        if (bukkit == null || !bukkit.isSpawnable()) {
            throw new IllegalArgumentException("Cannot spawn an entity for " + type.getName());
        }
        net.minecraft.server.level.ServerLevel level = (net.minecraft.server.level.ServerLevel) NmsBridge.level(world);
        var mojang = (net.minecraft.world.entity.EntityType<?>)
                org.bukkit.craftbukkit.entity.CraftEntityType.bukkitToMinecraftHolder(bukkit)
                        .value();
        net.minecraft.world.entity.Entity entity =
                mojang.create(level, net.minecraft.world.entity.EntitySpawnReason.COMMAND);
        if (entity == null) {
            throw new IllegalArgumentException("Cannot spawn an entity for " + type.getName());
        }
        entity.snapTo(at.getX(), at.getY(), at.getZ(), at.getYaw(), at.getPitch());
        entity.setYHeadRot(at.getYaw());
        if (randomize && entity instanceof net.minecraft.world.entity.Mob mob) {
            mob.finalizeSpawn(
                    level,
                    level.getCurrentDifficultyAt(mob.blockPosition()),
                    net.minecraft.world.entity.EntitySpawnReason.COMMAND,
                    null);
        }
        return entity;
    }
}

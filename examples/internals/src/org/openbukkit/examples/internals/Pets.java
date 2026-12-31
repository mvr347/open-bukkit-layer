// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit.examples.internals;

import java.util.UUID;
import java.util.logging.Logger;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.EntityTypes;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.craftbukkit.CraftServer;
import org.bukkit.craftbukkit.entity.CraftEntity;
import org.bukkit.craftbukkit.entity.CraftLivingEntity;
import org.bukkit.craftbukkit.entity.CraftMob;
import org.bukkit.entity.Entity;

/**
 * Plugins' own Mojang entity classes with their own Bukkit objects: a pig whose {@code
 * getBukkitEntity()} is a plugin subclass of {@code CraftLivingEntity} (SimplePets' pets), a zombie
 * whose object subclasses {@code CraftMob} (MyPet) and a plugin's {@code CraftEntity} view of an
 * entity that exists (BetterHud). Reports which object the world hands out for each.
 */
final class Pets {
    private Pets() {}

    static void run(Logger log, World world, ServerLevel level) throws ReflectiveOperationException {
        CraftServer server = (CraftServer) (Object) Bukkit.getServer();
        PetPig pig = new PetPig(level, server);
        pig.snapTo(-4.5, 200, 3.5, 0, 0);
        log.info("pets pig: " + level.addFreshEntity(pig) + ", " + describe(world, pig, LivingView.class));
        PetZombie zombie = new PetZombie(level, server);
        zombie.snapTo(-6.5, 200, 3.5, 0, 0);
        log.info("pets zombie: " + level.addFreshEntity(zombie) + ", " + describe(world, zombie, MobView.class));
        Entity view = (Entity) (Object) new EntityView(server, zombie);
        log.info("pets view: " + view.getType() + ", same entity "
                + view.getUniqueId().equals(zombie.getUUID()) + ", handle " + (InternalsPlugin.handle(view) == zombie));
        // eco's toBukkitEntity: Paper's static CraftEntity.getEntity(CraftServer, Entity)
        Entity found = (Entity) CraftEntity.class
                .getMethod("getEntity", CraftServer.class, net.minecraft.world.entity.Entity.class)
                .invoke(null, server, pig);
        log.info("pets getEntity: " + found.getType() + ", same entity "
                + found.getUniqueId().equals(pig.getUUID()));
        bubble(log, world, level, world.getEntity(pig.getUUID()));
        UUID pigId = pig.getUUID();
        pig.discard();
        zombie.discard();
        log.info("pets removed: " + (world.getEntity(pigId) == null));
    }

    /**
     * CMI's chat bubble: a text display that only exists for its packets, set up through the Bukkit
     * object Paper gives for it ({@code getBukkitEntity()}); the settings are the entity's data.
     */
    private static void bubble(Logger log, World world, ServerLevel level, Entity pig)
            throws ReflectiveOperationException {
        var text = new net.minecraft.world.entity.Display.TextDisplay(EntityTypes.TEXT_DISPLAY, level);
        text.absSnapTo(-4.5, 202, 3.5, 0, 0);
        var getBukkitEntity = net.minecraft.world.entity.Entity.class.getMethod("getBukkitEntity");
        Object bukkit = getBukkitEntity.invoke(text);
        if (!(bukkit instanceof org.bukkit.entity.TextDisplay bubble)) {
            log.info("pets bubble: " + bukkit);
            return;
        }
        bubble.setBillboard(org.bukkit.entity.Display.Billboard.CENTER);
        bubble.setLineWidth(120);
        bubble.setText("bubble");
        bubble.setTextOpacity((byte) 100);
        var values = text.getEntityData().getNonDefaultValues();
        log.info("pets bubble: " + bubble.getLineWidth() + " " + bubble.getText() + " " + bubble.getBillboard()
                + " " + bubble.getTextOpacity() + ", same object " + (getBukkitEntity.invoke(text) == bubble)
                + ", handle " + (InternalsPlugin.handle(bubble) == text) + ", changed data "
                + (values == null ? 0 : values.size()) + ", in world " + (world.getEntity(text.getUUID()) != null));
        boolean rode = bubble.leaveVehicle();
        var other = new net.minecraft.world.entity.Display.TextDisplay(EntityTypes.TEXT_DISPLAY, level);
        other.absSnapTo(-4.5, 202, 3.5, 0, 0);
        Entity seat = (Entity) getBukkitEntity.invoke(other);
        log.info("pets bubble rode " + rode + ", mounts " + seat.addPassenger(bubble) + ", on seat "
                + (bubble.getVehicle() == seat) + ", leaves " + bubble.leaveVehicle() + ", carried "
                + seat.getPassengers().size() + ", valid " + bubble.isValid() + ", dead " + bubble.isDead());
        log.info("pets bubble mounts one in the world " + pig.addPassenger(bubble) + ", on it "
                + (bubble.getVehicle() == pig) + ", carried "
                + pig.getPassengers().equals(java.util.List.of(bubble))
                + ", ejected " + pig.eject() + ", rides " + bubble.isInsideVehicle() + ", carried "
                + pig.getPassengers().size());
        pig.addPassenger(bubble);
        bubble.remove();
        log.info("pets bubble removed: dead " + bubble.isDead() + ", carried "
                + pig.getPassengers().size());
        var mob = new net.minecraft.world.entity.monster.zombie.Husk(EntityTypes.HUSK, level);
        var husk = (org.bukkit.entity.LivingEntity) getBukkitEntity.invoke(mob);
        var speed = org.bukkit.potion.PotionEffectType.SPEED;
        log.info("pets husk effect " + husk.addPotionEffect(new org.bukkit.potion.PotionEffect(speed, 200, 1)) + " "
                + husk.hasPotionEffect(speed) + " " + mob.getActiveEffects().size());
        husk.removePotionEffect(speed);
        log.info("pets husk effect removed " + !husk.hasPotionEffect(speed) + ", spawned "
                + husk.spawnAt(new Location(world, -4.5, 202, 3.5)) + ", in world "
                + (world.getEntity(mob.getUUID()) == husk) + ", valid " + husk.isValid());
        husk.remove();
    }

    private static String describe(World world, net.minecraft.world.entity.Entity handle, Class<?> own)
            throws ReflectiveOperationException {
        Entity e = world.getEntity(handle.getUUID());
        if (e == null) {
            return "not found";
        }
        boolean near = false;
        Location at = e.getLocation();
        for (Entity n : world.getNearbyEntities(at, 1, 1, 1)) {
            near |= n == e;
        }
        Object bukkit = e;
        return e.getType() + " own object " + (e.getClass() == own) + ", CraftLivingEntity "
                + (bukkit instanceof CraftLivingEntity) + ", CraftMob " + (bukkit instanceof CraftMob)
                + ", Pig " + (e instanceof org.bukkit.entity.Pig) + ", handle "
                + (InternalsPlugin.handle(e) == handle) + ", nearby same object " + near;
    }

    /** SimplePets' pet: its Bukkit object is its own subclass of CraftLivingEntity. */
    static final class PetPig extends net.minecraft.world.entity.animal.pig.Pig {
        private final CraftServer server;
        private LivingView bukkit;

        PetPig(ServerLevel level, CraftServer server) {
            super(EntityTypes.PIG, level);
            this.server = server;
        }

        /** Paper's member of Mojang's Entity, overridden. */
        public CraftEntity getBukkitEntity() {
            if (bukkit == null) {
                bukkit = new LivingView(server, this);
            }
            return bukkit;
        }
    }

    /** MyPet's pet: its Bukkit object is its own subclass of CraftMob. */
    static final class PetZombie extends net.minecraft.world.entity.monster.zombie.Zombie {
        private final CraftServer server;
        private MobView bukkit;

        PetZombie(ServerLevel level, CraftServer server) {
            super(EntityTypes.ZOMBIE, level);
            this.server = server;
        }

        /** Paper's member of Mojang's Entity, overridden. */
        public CraftEntity getBukkitEntity() {
            if (bukkit == null) {
                bukkit = new MobView(server, this);
            }
            return bukkit;
        }
    }

    static final class LivingView extends CraftLivingEntity {
        LivingView(CraftServer server, net.minecraft.world.entity.LivingEntity entity) {
            super(server, entity);
        }
    }

    static final class MobView extends CraftMob {
        MobView(CraftServer server, net.minecraft.world.entity.Mob entity) {
            super(server, entity);
        }
    }

    static final class EntityView extends CraftEntity {
        EntityView(CraftServer server, net.minecraft.world.entity.Entity entity) {
            super(server, entity);
        }
    }
}

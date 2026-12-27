// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static org.openbukkit.VEntityKinds.merge;
import static org.openbukkit.VEntityKinds.nbt;

import io.papermc.paper.entity.RemovalReason;
import java.lang.foreign.MemorySegment;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import net.kyori.adventure.sound.Sound;
import net.kyori.adventure.util.TriState;
import org.bukkit.Bukkit;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.AbstractArrow;
import org.bukkit.entity.AbstractSkeleton;
import org.bukkit.entity.Enemy;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.ExperienceOrb;
import org.bukkit.entity.HappyGhast;
import org.bukkit.entity.Item;
import org.bukkit.entity.LightningStrike;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Mob;
import org.bukkit.entity.Phantom;
import org.bukkit.entity.Player;
import org.bukkit.entity.Rabbit;
import org.bukkit.entity.ShulkerBullet;
import org.bukkit.entity.Steerable;
import org.bukkit.entity.SulfurCube;
import org.bukkit.entity.Villager;
import org.bukkit.entity.Zombie;
import org.bukkit.event.entity.ArrowBodyCountChangeEvent;
import org.bukkit.event.entity.EntityRegainHealthEvent;
import org.bukkit.event.entity.EntityRemoveEvent;
import org.bukkit.inventory.EntityEquipment;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.loot.LootTable;
import org.openbukkit.abi.SoulEntities;
import org.openbukkit.abi.SoulEvents;
import org.openbukkit.jvm.Native;

/**
 * Entity state of {@code soulshale.entities} 1.10 (#683) and what follows from what the layer
 * knows already: gravity and air drag, the sound source, a fixed pose, why an entity was removed,
 * its weapon and Paper's freeze tick lock for every entity; the arrows and stingers in a living
 * entity's body, healing, killing and its movement input; a mob's death loot table, despawning in
 * peaceful and burning in the sun; a pig's or strider's boost. The server runs the game's own
 * code for each; a server without entities 1.10 answers its parts with an
 * {@link UnsupportedOperationException}.
 */
final class VEntityBody {
    private VEntityBody() {}

    static final int ARROWS_IN_BODY = 194;
    static final int ARROW_REMOVE_TIME = 195;
    static final int STINGERS_IN_BODY = 196;
    static final int STINGER_REMOVE_TIME = 197;
    static final int FREEZE_LOCKED = 198;
    static final int AIR_DRAG = 199;
    static final int BOOST_TICKS = 200;
    static final int CURRENT_BOOST_TICKS = 201;
    static final int DESPAWN_IN_PEACEFUL = 202;
    static final int DESPAWNS_IN_PEACEFUL = 203;
    static final int BURNS_IN_DAY = 204;
    static final int MOVE_SIDEWAYS = 205;
    static final int MOVE_UPWARDS = 206;
    static final int MOVE_FORWARDS = 207;
    static final int PLAYER_AFFECTS_SPAWNING = 208;

    /** Whether the server has entities 1.10 (asked once). */
    private static final class On {
        static final boolean ON =
                !Native.table(SoulEntities.NAME, SoulEntities.MAJOR, 10).equals(MemorySegment.NULL);
    }

    static void need(String what) {
        if (!On.ON) {
            throw new UnsupportedOperationException(
                    "Open Bukkit Layer: " + what + " needs a newer server (entities 1.10)");
        }
    }

    static double number(Entity e, int prop, String what) {
        need(what);
        Double kept = VEntityBase.removedKept(e, prop);
        if (kept != null) {
            return kept;
        }
        return Api.number(VEntityGameActs.value(e, prop, what));
    }

    static boolean flag(Entity e, int prop, String what) {
        return number(e, prop, what) != 0;
    }

    static void set(Entity e, int prop, double value, String what) {
        need(what);
        VEntityProps.set(e, prop, value, what);
    }

    static void register() {
        VEntityKinds.register(LivingEntity.class, KLiving.class);
        VEntityKinds.register(Mob.class, KMobBody.class);
        VEntityKinds.register(Steerable.class, KSteerable.class);
        VEntityKinds.register(Zombie.class, KZombieBody.class);
        VEntityKinds.register(Zombie.class, KPlainZombie.class, EntityType.ZOMBIE_VILLAGER);
        VEntityKinds.register(AbstractSkeleton.class, KSkeletonBurn.class);
        VEntityKinds.register(Phantom.class, KPhantomBurn.class);
        VEntityKinds.register(org.bukkit.entity.Animals.class, KBreedFood.class);
    }

    /** {@code soulshale.entities} 1.14: a player's {@code hurtDir} (where its camera last tilted from a hit). */
    static final int HURT_DIRECTION = 285;

    // ----- Why entities were removed (the server's remove events the layer saw)

    private static final int REMEMBERED = 4096;
    private static final Map<UUID, Integer> REMOVED = new LinkedHashMap<>() {
        @Override
        protected boolean removeEldestEntry(Map.Entry<UUID, Integer> eldest) {
            return size() > REMEMBERED;
        }
    };

    /** Remembers the cause ({@code SoulEvents.remove_cause}) of an entity's removal. */
    static void removed(Entity e, int cause) {
        synchronized (REMOVED) {
            REMOVED.put(e.getUniqueId(), cause);
        }
    }

    /**
     * Whether Paper's armor stand died without a removal event (its kill removes it without a cause),
     * which a plugin's {@code remove} then still fires once, with cause {@code PLUGIN}.
     */
    static boolean standKilledQuietly(Entity e) {
        return e instanceof org.bukkit.entity.ArmorStand
                && removeCause(e) == org.openbukkit.abi.SoulEvents.REMOVE_CAUSE_DEATH;
    }

    /**
     * Whether a plugin removed the entity already: a later removal of the server (the pickup of an
     * item a pickup handler removed) fires only Paper's {@code EntityRemoveEvent} once more, as
     * its {@code setRemoved} does; the entity left its world once.
     */
    static boolean removedByPlugin(Entity e) {
        return removeCause(e) == org.openbukkit.abi.SoulEvents.REMOVE_CAUSE_PLUGIN;
    }

    /** The remembered cause of the entity's removal, -1 when the layer did not see it. */
    private static int removeCause(Entity e) {
        synchronized (REMOVED) {
            return REMOVED.getOrDefault(e.getUniqueId(), -1);
        }
    }

    private static final String[] CAUSES = {
        "DEATH",
        "DESPAWN",
        "DROP",
        "ENTER_BLOCK",
        "EXPLODE",
        "HIT",
        "MERGE",
        "OUT_OF_WORLD",
        "PICKUP",
        "PLAYER_QUIT",
        "PLUGIN",
        "TRANSFORMATION",
        "UNLOAD"
    };

    // ----- Every entity

    public interface KEntity extends Entity {
        @Override
        default double getGravity() {
            return hasGravity() ? getDefaultGravity() : 0;
        }

        @Override
        default float getAirDrag() {
            return (float) number(this, AIR_DRAG, "Entity.getAirDrag");
        }

        /** Vanilla's {@code getSoundSource} of the entity's type. */
        @Override
        default Sound.Source soundSource() {
            if (this instanceof Player) {
                return Sound.Source.PLAYER;
            }
            if (this instanceof LightningStrike) {
                return Sound.Source.WEATHER;
            }
            if (this instanceof Item || this instanceof ExperienceOrb) {
                return Sound.Source.AMBIENT;
            }
            if (this instanceof SulfurCube || this instanceof HappyGhast) {
                return Sound.Source.NEUTRAL;
            }
            if (this instanceof Rabbit r) {
                return r.getRabbitType() == Rabbit.Type.THE_KILLER_BUNNY ? Sound.Source.HOSTILE : Sound.Source.NEUTRAL;
            }
            return this instanceof Enemy || this instanceof ShulkerBullet ? Sound.Source.HOSTILE : Sound.Source.NEUTRAL;
        }

        @Override
        default boolean hasFixedPose() {
            return VEntityTraits.flag(this, VEntityTraits.POSE_FIXED, "Entity.hasFixedPose");
        }

        @Override
        default boolean isFreezeTickingLocked() {
            return flag(this, FREEZE_LOCKED, "Entity.isFreezeTickingLocked");
        }

        @Override
        default void lockFreezeTicks(boolean locked) {
            set(this, FREEZE_LOCKED, locked ? 1 : 0, "Entity.lockFreezeTicks");
        }

        /** Null while the entity is in its world; then the cause the layer saw, a player's quit. */
        @Override
        default EntityRemoveEvent.Cause getRemoveEventCause() {
            if (VEntityBase.there(this)) {
                return null;
            }
            int cause = removeCause(this);
            if (cause >= 0 && cause < CAUSES.length) {
                return EntityRemoveEvent.Cause.valueOf(CAUSES[cause]);
            }
            return this instanceof Player p && !p.isOnline() ? EntityRemoveEvent.Cause.PLAYER_QUIT : null;
        }

        /** Vanilla's {@code RemovalReason} of the removal ({@link #getRemoveEventCause}). */
        @Override
        default RemovalReason getRemovalReason() {
            EntityRemoveEvent.Cause cause = getRemoveEventCause();
            if (cause == null) {
                return null;
            }
            return switch (cause) {
                case DEATH -> RemovalReason.KILLED;
                case UNLOAD -> RemovalReason.UNLOADED_TO_CHUNK;
                case PLAYER_QUIT -> RemovalReason.UNLOADED_WITH_PLAYER;
                default -> RemovalReason.DISCARDED;
            };
        }

        /** Vanilla's {@code getWeaponItem}: an arrow's bow or crossbow; none for the other non-living entities. */
        @Override
        default ItemStack getWeapon() {
            if (this instanceof AbstractArrow && nbt(this).get("weapon") instanceof Map<?, ?> m && !m.isEmpty()) {
                VItemStack s = VItemStack.fromSnbt(Snbt.write(m));
                return s.isEmpty() ? null : s;
            }
            return null;
        }
    }

    // ----- Living entities

    public interface KLiving extends LivingEntity, KEntity {
        /** {@code getMainHandItem}. */
        @Override
        default ItemStack getWeapon() {
            EntityEquipment eq = getEquipment();
            return eq == null ? ItemStack.empty() : eq.getItemInMainHand();
        }

        @Override
        default int getArrowsInBody() {
            return (int) number(this, ARROWS_IN_BODY, "LivingEntity.getArrowsInBody");
        }

        /** Paper's: with {@code fireEvent} an {@link ArrowBodyCountChangeEvent} may cancel or change it. */
        @Override
        default void setArrowsInBody(int count, boolean fireEvent) {
            if (count < 0) {
                throw new IllegalArgumentException("New arrow amount must be >= 0");
            }
            if (fireEvent) {
                int old = getArrowsInBody();
                ArrowBodyCountChangeEvent event = new ArrowBodyCountChangeEvent(this, old, count, false);
                Bukkit.getPluginManager().callEvent(event);
                if (event.isCancelled()) {
                    return;
                }
                count = event.getNewAmount();
            }
            set(this, ARROWS_IN_BODY, count, "LivingEntity.setArrowsInBody");
        }

        @Override
        default int getArrowCooldown() {
            return (int) number(this, ARROW_REMOVE_TIME, "LivingEntity.getArrowCooldown");
        }

        @Override
        default void setArrowCooldown(int ticks) {
            // Paper keeps an int; the server Vanilla's short
            set(this, ARROW_REMOVE_TIME, Math.min(ticks, Short.MAX_VALUE), "LivingEntity.setArrowCooldown");
        }

        @Override
        default int getBeeStingersInBody() {
            return (int) number(this, STINGERS_IN_BODY, "LivingEntity.getBeeStingersInBody");
        }

        @Override
        default void setBeeStingersInBody(int count) {
            if (count < 0) {
                throw new IllegalArgumentException("New bee stinger amount must be >= 0");
            }
            set(this, STINGERS_IN_BODY, count, "LivingEntity.setBeeStingersInBody");
        }

        @Override
        default int getBeeStingerCooldown() {
            return (int) number(this, STINGER_REMOVE_TIME, "LivingEntity.getBeeStingerCooldown");
        }

        @Override
        default void setBeeStingerCooldown(int ticks) {
            set(this, STINGER_REMOVE_TIME, ticks, "LivingEntity.setBeeStingerCooldown");
        }

        /**
         * {@code hurtDir}: only a player's camera tilts on the server ({@code indicateDamage}), so
         * the other entities' is 0.
         */
        @Override
        default float getHurtDirection() {
            if (this instanceof VPlayer player) {
                if (SoulEntities.hostMinor() < 14) {
                    throw new UnsupportedOperationException("Player.getHurtDirection requires entities 1.14");
                }
                return (float) player.get(HURT_DIRECTION);
            }
            return 0;
        }

        @Override
        @SuppressWarnings("deprecation")
        default void setHurtDirection(float hurtDirection) {
            throw new UnsupportedOperationException("Cannot set the hurt direction on a non player");
        }

        @Override
        default float getSidewaysMovement() {
            return (float) number(this, MOVE_SIDEWAYS, "LivingEntity.getSidewaysMovement");
        }

        @Override
        default float getUpwardsMovement() {
            return (float) number(this, MOVE_UPWARDS, "LivingEntity.getUpwardsMovement");
        }

        @Override
        default float getForwardsMovement() {
            return (float) number(this, MOVE_FORWARDS, "LivingEntity.getForwardsMovement");
        }

        /** {@code LivingEntity.heal}: a living one gains the health an {@link EntityRegainHealthEvent} leaves. */
        @Override
        default void heal(double amount, EntityRegainHealthEvent.RegainReason reason) {
            VEntityKinds.notNull(reason, "Reason");
            double health = getHealth();
            if (health <= 0) {
                return;
            }
            EntityRegainHealthEvent event = new EntityRegainHealthEvent(this, amount, reason);
            if (!(this instanceof VEntity v && v.detached())) {
                // as Paper: an entity out of its world (removed, converted) heals without the event
                Bukkit.getPluginManager().callEvent(event);
            }
            if (!event.isCancelled()) {
                double to = Math.clamp(health + event.getAmount(), 0, getMaxHealth());
                if (this instanceof VEntity v && !(this instanceof Player) && to >= 0) v.setCheckedHealth(to);
                else setHealth(to);
            }
        }

        /**
         * Vanilla's {@code /kill}: a hit of the most damage there is, which no invulnerability
         * stops; as on Paper without a damage event (the death events fire).
         */
        @Override
        default void kill(org.bukkit.damage.DamageSource damageSource) {
            VEntityKinds.notNull(damageSource, "Damage source");
            if (this instanceof VEntity v && v.removedData != null) {
                // as Paper: a removed entity's health goes to 0, nothing else happens
                v.keep(SoulEntities.PROP_HEALTH, 0);
                return;
            }
            if (Ctx.offMain() && isValid()) {
                PaperRefusals.syncEvent(
                        this instanceof org.bukkit.entity.Player ? "PlayerDeathEvent" : "EntityDeathEvent");
            }
            Object[] before = this instanceof VEntity v ? v.dataNow() : null;
            // as Paper: a kill is no hit, the no-damage ticks and the last damage stay
            int noDamage = getNoDamageTicks();
            org.bukkit.event.entity.EntityDamageEvent last = getLastDamageCause();
            ApiEvents.killing(this, () -> damage(Float.MAX_VALUE, damageSource));
            if (this instanceof VEntity v) {
                v.keepIfGone(before);
            }
            if (isDead() || getHealth() <= 0) {
                setLastDamageCause(last);
                if (getNoDamageTicks() != noDamage) {
                    setNoDamageTicks(noDamage);
                }
            }
        }

        /** {@code ItemStack.hurtAndBreak} of the slot's stack; viewers see it break. */
        @Override
        default void damageItemStack(EquipmentSlot slot, int amount) {
            EntityEquipment eq = getEquipment();
            if (slot == null || eq == null) {
                // as Paper: no slot holds no item to damage
                return;
            }
            ItemStack before = eq.getItem(slot);
            if (before.isEmpty()) {
                return;
            }
            WornItem worn = WornItem.begin(this, before, slot);
            ItemStack after;
            try {
                after = damageItemStack(before, amount);
                // as Paper: the item wears in its slot, or in none once a handler wrote another there
                if (after != before && (worn == null || worn.stays())) {
                    eq.setItem(slot, after);
                }
            } finally {
                if (worn != null) {
                    worn.end();
                }
            }
            if (after.isEmpty() && (worn == null || !worn.live(before).isEmpty())) {
                broadcastSlotBreak(slot);
            }
        }
    }

    // ----- Players

    public interface KPlayer extends Player, KLiving {
        /** The pose is no longer fixed: at once the one Vanilla's {@code updatePlayerPose} picks from what it does. */
        @Override
        default void unsetFixedPose() {
            VEntityTraits.set(this, VEntityTraits.POSE_FIXED, false, "Player.unsetFixedPose");
            org.bukkit.entity.Pose want = isSleeping()
                    ? org.bukkit.entity.Pose.SLEEPING
                    : isSwimming()
                            ? org.bukkit.entity.Pose.SWIMMING
                            : isGliding()
                                    ? org.bukkit.entity.Pose.FALL_FLYING
                                    : isRiptiding()
                                            ? org.bukkit.entity.Pose.SPIN_ATTACK
                                            : isSneaking() && !isFlying()
                                                    ? org.bukkit.entity.Pose.SNEAKING
                                                    : org.bukkit.entity.Pose.STANDING;
            if (getPose() != want) {
                setPose(want, false);
            }
        }

        @Override
        default void setHurtDirection(float hurtDirection) {
            if (SoulEntities.hostMinor() < 14) {
                throw new UnsupportedOperationException("Player.setHurtDirection requires entities 1.14");
            }
            ((VPlayer) this).set(HURT_DIRECTION, hurtDirection);
        }

        @Override
        default boolean getAffectsSpawning() {
            return flag(this, PLAYER_AFFECTS_SPAWNING, "Player.getAffectsSpawning");
        }

        @Override
        default void setAffectsSpawning(boolean affects) {
            set(this, PLAYER_AFFECTS_SPAWNING, affects ? 1 : 0, "Player.setAffectsSpawning");
        }

        @Override
        default boolean isAllowingServerListings() {
            return Boolean.TRUE.equals(getClientOption(com.destroystokyo.paper.ClientOption.ALLOW_SERVER_LISTINGS));
        }

        /** Soulshale takes no PROXY protocol header: no player came through an HAProxy. */
        @Override
        default java.net.InetSocketAddress getHAProxyAddress() {
            return null;
        }

        @Override
        default void sendRawMessage(UUID sender, String message) {
            sendRawMessage(message);
        }

        @Override
        default Map<String, Object> serialize() {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("name", getName());
            return out;
        }

        /** The ender pearls the player threw that are still in a world ({@code ServerPlayer.enderPearls}). */
        @Override
        default java.util.Collection<org.bukkit.entity.EnderPearl> getEnderPearls() {
            java.util.List<org.bukkit.entity.EnderPearl> out = new java.util.ArrayList<>();
            for (org.bukkit.World w : Bukkit.getWorlds()) {
                for (Entity e : ((VWorld) w).allEntities()) {
                    if (e instanceof org.bukkit.entity.EnderPearl pearl
                            && pearl.getShooter() instanceof Player p
                            && p.getUniqueId().equals(getUniqueId())) {
                        out.add(pearl);
                    }
                }
            }
            return out;
        }
    }

    // ----- Mobs

    public interface KMobBody extends Mob {
        @Override
        default boolean shouldDespawnInPeaceful() {
            return flag(this, DESPAWNS_IN_PEACEFUL, "Mob.shouldDespawnInPeaceful");
        }

        @Override
        default TriState getDespawnInPeacefulOverride() {
            return switch ((int) number(this, DESPAWN_IN_PEACEFUL, "Mob.getDespawnInPeacefulOverride")) {
                case 0 -> TriState.FALSE;
                case 1 -> TriState.TRUE;
                default -> TriState.NOT_SET;
            };
        }

        @Override
        default void setDespawnInPeacefulOverride(TriState state) {
            VEntityKinds.notNull(state, "State");
            int v = switch (state) {
                case TRUE -> 1;
                case FALSE -> 0;
                case NOT_SET -> -1;
            };
            set(this, DESPAWN_IN_PEACEFUL, v, "Mob.setDespawnInPeacefulOverride");
        }

        /** The death loot table: a plugin's or data's ({@code DeathLootTable}), else the type's. */
        @Override
        default LootTable getLootTable() {
            NamespacedKey key =
                    nbt(this).get("DeathLootTable") instanceof String s ? NamespacedKey.fromString(s) : null;
            if (key == null) {
                NamespacedKey type = getType().getKey();
                key = new NamespacedKey(type.getNamespace(), "entities/" + type.getKey());
            }
            return new VLootTable(key);
        }

        /** Null: the type's table again (a value that is no table name, as Vanilla reads {@code DeathLootTable}). */
        @Override
        default void setLootTable(LootTable table) {
            if (table == null) {
                if (nbt(this).containsKey("DeathLootTable")) {
                    merge(this, "DeathLootTable", (byte) 0);
                }
                return;
            }
            merge(this, "DeathLootTable", table.getKey().toString());
        }

        @Override
        default void setLootTable(LootTable table, long seed) {
            setLootTable(table);
            setSeed(seed);
        }

        @Override
        default void setSeed(long seed) {
            merge(this, "DeathLootTableSeed", seed);
        }

        @Override
        default long getSeed() {
            return nbt(this).get("DeathLootTableSeed") instanceof Number n ? n.longValue() : 0;
        }
    }

    /**
     * {@code Animal.isFood}: the type's food item tag ({@code #minecraft:<type>_food}; cows' for
     * mooshrooms, horses' for donkeys, mules and skeleton horses, llamas' for trader llamas). Parrots
     * have none; a wild grown nautilus takes only its taming items.
     */
    public interface KBreedFood extends org.bukkit.entity.Animals {
        @Override
        default boolean isBreedItem(ItemStack stack) {
            return stack != null && isBreedItem(stack.getType());
        }

        @Override
        default boolean isBreedItem(org.bukkit.Material material) {
            if (material == null || getType() == EntityType.PARROT) {
                return false;
            }
            String type = switch (getType()) {
                case MOOSHROOM -> "cow";
                case DONKEY, MULE, SKELETON_HORSE -> "horse";
                case TRADER_LLAMA -> "llama";
                case NAUTILUS, ZOMBIE_NAUTILUS -> "nautilus";
                default -> getType().getKey().getKey();
            };
            boolean taming = this instanceof org.bukkit.entity.AbstractNautilus n && !n.isTamed() && n.isAdult();
            org.bukkit.Tag<org.bukkit.Material> food = Bukkit.getTag(
                    org.bukkit.Tag.REGISTRY_ITEMS,
                    NamespacedKey.minecraft(type + (taming ? "_taming_items" : "_food")),
                    org.bukkit.Material.class);
            return food != null && food.isTagged(material);
        }
    }

    /** {@code ItemBasedSteering}: Bukkit's boost of a pig or strider. */
    public interface KSteerable extends Steerable {
        @Override
        default int getBoostTicks() {
            return (int) number(this, BOOST_TICKS, "Steerable.getBoostTicks");
        }

        @Override
        default void setBoostTicks(int ticks) {
            if (ticks < 0) {
                throw new IllegalArgumentException("ticks must be >= 0");
            }
            set(this, BOOST_TICKS, ticks, "Steerable.setBoostTicks");
        }

        @Override
        default int getCurrentBoostTicks() {
            return (int) number(this, CURRENT_BOOST_TICKS, "Steerable.getCurrentBoostTicks");
        }

        @Override
        default void setCurrentBoostTicks(int ticks) {
            int max = getBoostTicks();
            if (ticks < 0 || ticks > max) {
                throw new IllegalArgumentException("boost ticks must not exceed 0 or " + max + " (inclusive)");
            }
            set(this, CURRENT_BOOST_TICKS, ticks, "Steerable.setCurrentBoostTicks");
        }
    }

    /** Zombies: Bukkit's {@code Ageable} members, which do nothing for them; the raised arms are the aggressive flag. */
    public interface KZombieBody extends Zombie {
        @Override
        default boolean canBreed() {
            return false;
        }

        @Override
        default void setBreed(boolean breed) {}

        @Override
        default boolean getAgeLock() {
            return false;
        }

        @Override
        default void setAgeLock(boolean lock) {}

        @Override
        @SuppressWarnings("deprecation")
        default boolean isArmsRaised() {
            return VEntityTraits.flag(this, VEntityTraits.AGGRESSIVE, "Zombie.isArmsRaised");
        }

        @Override
        @SuppressWarnings("deprecation")
        default void setArmsRaised(boolean raised) {
            VEntityTraits.set(this, VEntityTraits.AGGRESSIVE, raised, "Zombie.setArmsRaised");
        }

        @Override
        default boolean shouldBurnInDay() {
            return flag(this, BURNS_IN_DAY, "Zombie.shouldBurnInDay");
        }

        @Override
        default void setShouldBurnInDay(boolean shouldBurnInDay) {
            set(this, BURNS_IN_DAY, shouldBurnInDay ? 1 : 0, "Zombie.setShouldBurnInDay");
        }
    }

    /** Zombies that are no zombie villager have no profession. */
    public interface KPlainZombie extends Zombie {
        @Override
        @SuppressWarnings("deprecation")
        default Villager.Profession getVillagerProfession() {
            return null;
        }

        /** As Paper: only zombie villagers have a profession. */
        @Override
        default void setVillagerProfession(Villager.Profession profession) {
            throw new UnsupportedOperationException("Not supported.");
        }
    }

    public interface KSkeletonBurn extends AbstractSkeleton {
        @Override
        default boolean shouldBurnInDay() {
            return flag(this, BURNS_IN_DAY, "AbstractSkeleton.shouldBurnInDay");
        }

        @Override
        default void setShouldBurnInDay(boolean shouldBurnInDay) {
            set(this, BURNS_IN_DAY, shouldBurnInDay ? 1 : 0, "AbstractSkeleton.setShouldBurnInDay");
        }
    }

    public interface KPhantomBurn extends Phantom {
        @Override
        default boolean shouldBurnInDay() {
            return flag(this, BURNS_IN_DAY, "Phantom.shouldBurnInDay");
        }

        @Override
        default void setShouldBurnInDay(boolean shouldBurnInDay) {
            set(this, BURNS_IN_DAY, shouldBurnInDay ? 1 : 0, "Phantom.setShouldBurnInDay");
        }
    }

    /** {@code SoulEvents.remove_cause} is the order of {@link #CAUSES}. */
    static {
        assert SoulEvents.REMOVE_CAUSE_UNLOAD == CAUSES.length - 1;
    }
}

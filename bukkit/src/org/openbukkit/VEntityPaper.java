// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.JAVA_LONG;

import java.lang.foreign.MemorySegment;
import java.util.AbstractSet;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.bukkit.entity.AbstractArrow;
import org.bukkit.entity.AbstractHorse;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Explosive;
import org.bukkit.entity.Item;
import org.bukkit.entity.LargeFireball;
import org.bukkit.entity.Llama;
import org.bukkit.entity.Minecart;
import org.bukkit.entity.Mob;
import org.bukkit.entity.SmallFireball;
import org.bukkit.entity.TNTPrimed;
import org.bukkit.util.Vector;
import org.openbukkit.abi.SoulCore;
import org.openbukkit.abi.SoulEntities;
import org.openbukkit.jvm.Native;

/**
 * The entity state Paper adds to Vanilla's, which the server gives its behaviour
 * ({@code soulshale.entities} 1.7, newer than the generated bindings): whether a living
 * entity collides and its exemptions, whether a mob is aware, whether a fireball or primed TNT sets
 * fire, a living entity's maximum air, a horse's maximum domestication, whether mobs pick an
 * item up, whether an armor stand ticks and moves, and a minecart's maximum speed and motion
 * factors. A server without them keeps Vanilla's behaviour; setting another value then fails
 * instead of being kept without effect.
 */
final class VEntityPaper {
    private VEntityPaper() {}

    /** Whether the server has the properties, entities 1.7 (asked once the first is used). */
    private static final class On {
        static final boolean ON =
                !Native.table(SoulEntities.NAME, SoulEntities.MAJOR, 7).equals(MemorySegment.NULL);
    }

    static final int COLLIDABLE = 51;
    static final int AWARE = 52;
    static final int INCENDIARY = 53;
    static final int MAX_AIR = 54;
    static final int MAX_DOMESTICATION = 55;
    static final int MOB_PICKUP = 56;
    static final int ARMOR_STAND_TICKS = 57;
    static final int ARMOR_STAND_MOVES = 58;
    static final int MINECART_MAX_SPEED = 59;
    static final int MINECART_SLOW_WHEN_EMPTY = 60;
    static final int MINECART_DERAILED_X = 96;
    static final int MINECART_FLYING_X = 99;
    static final int COLLIDABLE_EXEMPT = 12;

    /** An item's pickup delay that keeps players from ever picking it up. */
    private static final int NO_PICKUP = 32767;
    /** A minecart's Vanilla derailed velocity factor. */
    private static final double DERAILED = 0.5;
    /** A minecart's Vanilla flying velocity factor ({@code getAirDrag}, a float). */
    private static final double AIR_DRAG = 0.95f;

    /** The collidable exemptions plugins set, by entity: the server keeps them, this lists them. */
    private static final Map<UUID, Set<UUID>> EXEMPTIONS = new ConcurrentHashMap<>();

    static void register() {
        VEntityKinds.register(Mob.class, KAware.class);
        VEntityKinds.register(Explosive.class, KIncendiary.class);
        VEntityKinds.register(AbstractHorse.class, KDomestication.class);
        VEntityKinds.register(Item.class, KPickup.class);
        VEntityKinds.register(ArmorStand.class, KStandTick.class);
        VEntityKinds.register(Minecart.class, KCartMods.class);
        VEntityKinds.register(AbstractArrow.class, KKnockback.class);
    }

    static double get(Entity e, int prop, double vanilla) {
        if (!On.ON) {
            return vanilla;
        }
        if (e instanceof VPlayer p) {
            return p.get(prop);
        }
        return VEntityProps.get(e, prop, vanilla);
    }

    static void set(Entity e, int prop, double value, double vanilla, String what) {
        if (!On.ON) {
            if (value != vanilla) {
                throw new UnsupportedOperationException("Open Bukkit Layer: " + what + " needs a newer server");
            }
            return;
        }
        if (e instanceof VPlayer p) {
            p.set(prop, value);
        } else if (e instanceof VEntity v) {
            v.setProp(prop, value, what);
        } else {
            Native.scratch();
            Ctx.check(Api.setProp(e.getUniqueId(), prop, value), what);
        }
    }

    /** {@code getMaxAirSupply} of a type without a plugin's maximum. */
    static int vanillaMaxAir(Entity e) {
        return switch (e.getType()) {
            case DOLPHIN -> 4800;
            case AXOLOTL -> 6000;
            default -> 300;
        };
    }

    static Set<UUID> exemptions(Entity e) {
        return new Exemptions(e);
    }

    /** Paper's live set of collidable exemptions: each change goes to the server. */
    private static final class Exemptions extends AbstractSet<UUID> {
        private final Entity entity;

        Exemptions(Entity entity) {
            this.entity = entity;
        }

        private Set<UUID> kept() {
            return EXEMPTIONS.getOrDefault(entity.getUniqueId(), Set.of());
        }

        private boolean change(int arg, UUID target) {
            if (!On.ON) {
                throw new UnsupportedOperationException(
                        "Open Bukkit Layer: LivingEntity.getCollidableExemptions needs a newer server");
            }
            return VEntityActions.act(
                                    entity,
                                    COLLIDABLE_EXEMPT,
                                    arg,
                                    target,
                                    null,
                                    "LivingEntity.getCollidableExemptions")
                            .get(JAVA_LONG, SoulCore.Value.i)
                    != 0;
        }

        @Override
        public int size() {
            return kept().size();
        }

        @Override
        public boolean contains(Object o) {
            return kept().contains(o);
        }

        @Override
        public boolean add(UUID uuid) {
            Objects.requireNonNull(uuid, "uuid");
            boolean changed = change(1, uuid);
            EXEMPTIONS
                    .computeIfAbsent(entity.getUniqueId(), k -> ConcurrentHashMap.newKeySet())
                    .add(uuid);
            return changed;
        }

        @Override
        public boolean remove(Object o) {
            if (!(o instanceof UUID uuid) || !contains(uuid)) {
                return false;
            }
            change(0, uuid);
            kept().remove(uuid);
            return true;
        }

        @Override
        public void clear() {
            if (!isEmpty()) {
                change(2, null);
                EXEMPTIONS.remove(entity.getUniqueId());
            }
        }

        @Override
        public Iterator<UUID> iterator() {
            Iterator<UUID> it = new ArrayList<>(kept()).iterator();
            return new Iterator<>() {
                private UUID last;

                @Override
                public boolean hasNext() {
                    return it.hasNext();
                }

                @Override
                public UUID next() {
                    last = it.next();
                    return last;
                }

                @Override
                public void remove() {
                    Exemptions.this.remove(last);
                }
            };
        }
    }

    /** {@code Mob.setAware}: an unaware mob runs no AI, only physics (saved as Paper saves it). */
    public interface KAware extends Mob {
        @Override
        default boolean isAware() {
            return VEntityPaper.get(this, AWARE, 1) != 0;
        }

        @Override
        default void setAware(boolean aware) {
            VEntityPaper.set(this, AWARE, aware ? 1 : 0, 1, "Mob.setAware");
        }
    }

    /** {@code Explosive.setIsIncendiary}: whether the explosion (a small fireball's hit) sets fire. */
    public interface KIncendiary extends Explosive {
        @Override
        default boolean isIncendiary() {
            // Servers before entities 1.27 know no choice of a TNT minecart.
            boolean cart = this instanceof org.bukkit.entity.minecart.ExplosiveMinecart;
            double v = cart && !NativeProps.hasEntities27() ? -1 : VEntityPaper.get(this, INCENDIARY, -1);
            if (v >= 0) {
                return v != 0;
            }
            // Vanilla's choice: no fire from TNT, a ghast's fireball as mobs may grief, a small
            // fireball unless a mob shot it and mobs may not grief.
            if (this instanceof TNTPrimed || cart) {
                return false;
            }
            boolean griefing = !(getWorld() instanceof VWorld w && "false".equals(w.ruleText("mob_griefing")));
            if (this instanceof LargeFireball) {
                return griefing;
            }
            if (this instanceof SmallFireball f) {
                return griefing || !(f.getShooter() instanceof Mob);
            }
            return true;
        }

        @Override
        default void setIsIncendiary(boolean incendiary) {
            VEntityPaper.set(this, INCENDIARY, incendiary ? 1 : 0, -1, "Explosive.setIsIncendiary");
        }
    }

    /** {@code AbstractHorse.setMaxDomestication}: the cap of feeding and the bound of the taming roll. */
    public interface KDomestication extends AbstractHorse {
        @Override
        default int getMaxDomestication() {
            return (int) VEntityPaper.get(this, MAX_DOMESTICATION, this instanceof Llama ? 30 : 100);
        }

        @Override
        default void setMaxDomestication(int max) {
            if (max <= 0) {
                throw new IllegalArgumentException("Max domestication (" + max + ") cannot be zero or less");
            }
            VEntityPaper.set(
                    this,
                    MAX_DOMESTICATION,
                    max,
                    this instanceof Llama ? 30 : 100,
                    "AbstractHorse.setMaxDomestication");
        }
    }

    /** {@code Item.setCanMobPickup} (kept by the server) and {@code setCanPlayerPickup} (the pickup delay). */
    public interface KPickup extends Item {
        @Override
        default boolean canMobPickup() {
            return VEntityPaper.get(this, MOB_PICKUP, 1) != 0;
        }

        @Override
        default void setCanMobPickup(boolean pickup) {
            VEntityPaper.set(this, MOB_PICKUP, pickup ? 1 : 0, 1, "Item.setCanMobPickup");
        }

        @Override
        default boolean canPlayerPickup() {
            return getPickupDelay() != NO_PICKUP;
        }

        @Override
        default void setCanPlayerPickup(boolean pickup) {
            setPickupDelay(pickup ? 0 : NO_PICKUP);
        }
    }

    /** {@code ArmorStand.setCanTick} (saved as Paper saves it) and {@code setCanMove}. */
    public interface KStandTick extends ArmorStand {
        @Override
        default boolean canTick() {
            return VEntityPaper.get(this, ARMOR_STAND_TICKS, 1) != 0;
        }

        @Override
        default void setCanTick(boolean tick) {
            VEntityPaper.set(this, ARMOR_STAND_TICKS, tick ? 1 : 0, 1, "ArmorStand.setCanTick");
        }

        @Override
        default boolean canMove() {
            return VEntityPaper.get(this, ARMOR_STAND_MOVES, 1) != 0;
        }

        @Override
        default void setCanMove(boolean move) {
            VEntityPaper.set(this, ARMOR_STAND_MOVES, move ? 1 : 0, 1, "ArmorStand.setCanMove");
        }
    }

    /** A minecart's maximum speed and motion factors (Bukkit's, not saved). */
    public interface KCartMods extends Minecart {
        /** The behaviour's {@code getMaxSpeed}: the plugin's speed or Vanilla's, halved in water. */
        @Override
        default double getMaxSpeed() {
            double own = VEntityPaper.get(this, MINECART_MAX_SPEED, -1);
            double water = isInWater() ? 0.5 : 1.0;
            if (own >= 0) {
                return own * water;
            }
            // The minecart experiment's rule (only in worlds with it), else the old behaviour's 0.4.
            String rule = getWorld() instanceof VWorld w ? w.ruleText("max_minecart_speed") : null;
            if (rule != null) {
                try {
                    return Integer.parseInt(rule) * water / 20.0;
                } catch (NumberFormatException ignored) {
                    // not a number: the old behaviour's speed
                }
            }
            return 0.4 * water;
        }

        @Override
        default void setMaxSpeed(double speed) {
            if (speed >= 0) {
                VEntityPaper.set(this, MINECART_MAX_SPEED, speed, -1, "Minecart.setMaxSpeed");
            }
        }

        @Override
        default boolean isSlowWhenEmpty() {
            return VEntityPaper.get(this, MINECART_SLOW_WHEN_EMPTY, 1) != 0;
        }

        @Override
        default void setSlowWhenEmpty(boolean slow) {
            VEntityPaper.set(this, MINECART_SLOW_WHEN_EMPTY, slow ? 1 : 0, 1, "Minecart.setSlowWhenEmpty");
        }

        @Override
        default Vector getDerailedVelocityMod() {
            return VEntityPaper.vector(this, MINECART_DERAILED_X, DERAILED);
        }

        @Override
        default void setDerailedVelocityMod(Vector derailed) {
            VEntityPaper.setVector(this, MINECART_DERAILED_X, derailed, DERAILED, "Minecart.setDerailedVelocityMod");
        }

        @Override
        default Vector getFlyingVelocityMod() {
            return VEntityPaper.vector(this, MINECART_FLYING_X, AIR_DRAG);
        }

        @Override
        default void setFlyingVelocityMod(Vector flying) {
            VEntityPaper.setVector(this, MINECART_FLYING_X, flying, AIR_DRAG, "Minecart.setFlyingVelocityMod");
        }
    }

    static Vector vector(Entity e, int x, double vanilla) {
        return new Vector(get(e, x, vanilla), get(e, x + 1, vanilla), get(e, x + 2, vanilla));
    }

    static void setVector(Entity e, int x, Vector v, double vanilla, String what) {
        Objects.requireNonNull(v, "vector");
        set(e, x, v.getX(), vanilla, what);
        set(e, x + 1, v.getY(), vanilla, what);
        set(e, x + 2, v.getZ(), vanilla, what);
    }

    /**
     * {@code AbstractArrow.setKnockbackStrength}: since 1.21 an arrow's knockback comes from its
     * weapon's enchantments, and Paper keeps no own strength either: setting it does nothing.
     */
    public interface KKnockback extends AbstractArrow {
        @Override
        default int getKnockbackStrength() {
            return 0;
        }

        @Override
        default void setKnockbackStrength(int strength) {
            // As Paper: no effect.
        }
    }
}

// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static org.openbukkit.VEntityKinds.b;
import static org.openbukkit.VEntityKinds.bool;
import static org.openbukkit.VEntityKinds.integer;
import static org.openbukkit.VEntityKinds.merge;
import static org.openbukkit.VEntityKinds.nbt;
import static org.openbukkit.VEntityMobs.setPos;

import org.bukkit.Location;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.data.BlockData;
import org.bukkit.entity.*;

/** The entity kinds of golems, endermen, phantoms, piglins, hoglins, raiders and other monsters ({@link VEntityMobs} registers them). */
final class VEntityMonsters {
    private VEntityMonsters() {}

    // ----- Golems, endermen, phantoms

    public interface KIronGolem extends IronGolem {
        @Override
        default boolean isPlayerCreated() {
            return bool(this, "PlayerCreated");
        }

        @Override
        default void setPlayerCreated(boolean created) {
            merge(this, "PlayerCreated", b(created));
        }
    }

    public interface KSnowman extends Snowman {
        @Override
        default boolean isDerp() {
            return !VEntityKinds.bool(this, "Pumpkin", true);
        }

        @Override
        default void setDerp(boolean derp) {
            merge(this, "Pumpkin", b(!derp));
        }
    }

    public interface KEnderman extends Enderman {
        @Override
        default BlockData getCarriedBlock() {
            return VEntityKinds.blockData(nbt(this).get("carriedBlockState"));
        }

        @Override
        default void setCarriedBlock(BlockData block) {
            if (block == null || block.getMaterial().isAir()) {
                VEntityKinds.clear(this, "carriedBlockState");
                return;
            }
            merge(this, "carriedBlockState", VEntityKinds.blockDataNbt(block));
        }
    }

    public interface KEndermite extends Endermite {
        @Override
        default int getLifetimeTicks() {
            return integer(this, "Lifetime", 0);
        }

        @Override
        default void setLifetimeTicks(int ticks) {
            merge(this, "Lifetime", ticks);
        }
    }

    public interface KPhantom extends Phantom {
        @Override
        default Location getAnchorLocation() {
            return VEntityKinds.pos(this, nbt(this).get("anchor_pos"));
        }

        @Override
        default void setAnchorLocation(Location at) {
            setPos(this, "anchor_pos", VEntityKinds.notNull(at, "Anchor"));
        }
    }

    // ----- Piglins and hoglins

    /** Zoglins: Bukkit's age lock and breeding, which do nothing for them (as Paper). */
    public interface KZoglin extends Zoglin {
        @Override
        default boolean getAgeLock() {
            return false;
        }

        @Override
        default void setAgeLock(boolean lock) {}

        @Override
        default boolean canBreed() {
            return false;
        }

        @Override
        default void setBreed(boolean breed) {}
    }

    /** Piglins and piglin brutes: Bukkit's age lock and breeding, which do nothing for them (as Paper). */
    public interface KPiglinAbstract extends PiglinAbstract {
        @Override
        default boolean getAgeLock() {
            return false;
        }

        @Override
        default void setAgeLock(boolean lock) {}

        @Override
        default boolean canBreed() {
            return false;
        }

        @Override
        default void setBreed(boolean breed) {}

        @Override
        default boolean isImmuneToZombification() {
            return bool(this, "IsImmuneToZombification");
        }

        @Override
        default void setImmuneToZombification(boolean immune) {
            merge(this, "IsImmuneToZombification", b(immune));
        }
    }

    public interface KPiglin extends Piglin {
        @Override
        default boolean isAbleToHunt() {
            return !bool(this, "CannotHunt");
        }

        @Override
        default void setIsAbleToHunt(boolean flag) {
            merge(this, "CannotHunt", b(!flag));
        }
    }

    /** Vanilla's {@code InventoryCarrier}: the mob's own inventory. */
    public interface KCarrier extends org.bukkit.inventory.InventoryHolder {
        @Override
        default org.bukkit.inventory.Inventory getInventory() {
            return VMobInventory.create((org.bukkit.entity.Entity) this);
        }
    }

    public interface KHoglin extends Hoglin {
        @Override
        default boolean isImmuneToZombification() {
            return bool(this, "IsImmuneToZombification");
        }

        @Override
        default void setImmuneToZombification(boolean immune) {
            merge(this, "IsImmuneToZombification", b(immune));
        }

        @Override
        default boolean isAbleToBeHunted() {
            return !bool(this, "CannotBeHunted");
        }

        @Override
        default void setIsAbleToBeHunted(boolean flag) {
            merge(this, "CannotBeHunted", b(!flag));
        }
    }

    // ----- Raiders and other monsters

    public interface KRaider extends Raider {
        /** The raid of the raider's {@code RaidId}, null without one. */
        @Override
        default org.bukkit.Raid getRaid() {
            int id = integer(this, "RaidId", -1);
            return id < 0 || !(getWorld() instanceof VWorld world) ? null : VRaid.byId(world, id);
        }

        @Override
        default void setRaid(org.bukkit.Raid raid) {
            throw new UnsupportedOperationException("Raider.setRaid is not supported by this server");
        }

        @Override
        default boolean isPatrolLeader() {
            return bool(this, "PatrolLeader");
        }

        @Override
        default void setPatrolLeader(boolean leader) {
            merge(this, "PatrolLeader", b(leader));
        }

        @Override
        default boolean isCanJoinRaid() {
            return bool(this, "CanJoinRaid");
        }

        @Override
        default void setCanJoinRaid(boolean join) {
            merge(this, "CanJoinRaid", b(join));
        }

        @Override
        default int getWave() {
            return integer(this, "Wave", 0);
        }

        @Override
        default void setWave(int wave) {
            if (wave < 0) {
                throw new IllegalArgumentException("Wave must not be negative");
            }
            merge(this, "Wave", wave);
        }

        @Override
        default Block getPatrolTarget() {
            Location at = VEntityKinds.pos(this, nbt(this).get("patrol_target"));
            return at == null ? null : at.getBlock();
        }

        @Override
        default void setPatrolTarget(Block block) {
            setPos(this, "patrol_target", block == null ? null : block.getLocation());
        }
    }

    public interface KVindicator extends Vindicator {
        @Override
        default boolean isJohnny() {
            return bool(this, "Johnny");
        }

        @Override
        default void setJohnny(boolean johnny) {
            merge(this, "Johnny", b(johnny));
        }
    }

    public interface KRavager extends Ravager {
        @Override
        default int getAttackTicks() {
            return integer(this, "AttackTick", 0);
        }

        @Override
        default void setAttackTicks(int ticks) {
            merge(this, "AttackTick", ticks);
        }

        @Override
        default int getStunnedTicks() {
            return integer(this, "StunTick", 0);
        }

        @Override
        default void setStunnedTicks(int ticks) {
            merge(this, "StunTick", ticks);
        }

        @Override
        default int getRoarTicks() {
            return integer(this, "RoarTick", 0);
        }

        @Override
        default void setRoarTicks(int ticks) {
            merge(this, "RoarTick", ticks);
        }
    }

    public interface KShulker extends Shulker {
        @Override
        default org.bukkit.DyeColor getColor() {
            int color = VEntityKinds.integer(this, "Color", 16);
            return color < 0 || color >= 16 ? null : org.bukkit.DyeColor.values()[color];
        }

        @Override
        default void setColor(org.bukkit.DyeColor color) {
            VEntityKinds.merge(this, "Color", (byte) (color == null ? 16 : color.ordinal()));
        }

        @Override
        default float getPeek() {
            return integer(this, "Peek", 0) / 100f;
        }

        @Override
        default void setPeek(float peek) {
            if (peek < 0 || peek > 1) {
                throw new IllegalArgumentException("Peek must be between 0 and 1");
            }
            merge(this, "Peek", (byte) (peek * 100));
        }

        @Override
        default BlockFace getAttachedFace() {
            return byIdFace(integer(this, "AttachFace", 0));
        }

        @Override
        default void setAttachedFace(BlockFace face) {
            merge(this, "AttachFace", (byte) VEntityProjectiles.directionId(VEntityKinds.notNull(face, "Face")));
        }
    }

    static BlockFace byIdFace(int id) {
        return id >= 0 && id < 6 ? VEntityProjectiles.DIRECTIONS[id] : BlockFace.DOWN;
    }

    public interface KVex extends Vex {
        @Override
        default Location getBound() {
            return VEntityKinds.pos(this, nbt(this).get("bound_pos"));
        }

        @Override
        default void setBound(Location at) {
            setPos(this, "bound_pos", at);
        }

        @Override
        default boolean hasLimitedLifetime() {
            return nbt(this).containsKey("life_ticks");
        }

        /** The ticks left, also while they do not run ({@link #setLimitedLifetime}). */
        @Override
        default int getLimitedLifetimeTicks() {
            return VEntityKinds.live(this, VEntityMobState.DETAILS)
                    ? VEntityMobState.number(this, VEntityMobState.VEX_LIFE_TICKS, "Vex.getLimitedLifetimeTicks")
                    : integer(this, "life_ticks", 0);
        }

        /** Sets the ticks left; whether they run stays. */
        @Override
        default void setLimitedLifetimeTicks(int ticks) {
            if (VEntityKinds.live(this, VEntityMobState.DETAILS)) {
                VEntityMobState.set(this, VEntityMobState.VEX_LIFE_TICKS, ticks, "Vex.setLimitedLifetimeTicks");
            } else {
                merge(this, "life_ticks", ticks);
            }
        }

        /** Sets the ticks left and lets them run, below 0 stops them. */
        @Override
        default void setLifeTicks(int ticks) {
            if (VEntityKinds.live(this, VEntityMobState.DETAILS)) {
                setLimitedLifetimeTicks(ticks);
                setLimitedLifetime(ticks >= 0);
            } else if (ticks < 0) {
                VEntityKinds.clear(this, "life_ticks");
            } else {
                merge(this, "life_ticks", ticks);
            }
        }

        /** Whether the ticks left run; they stay when they stop. */
        @Override
        default void setLimitedLifetime(boolean limited) {
            if (VEntityKinds.live(this, VEntityMobState.DETAILS)) {
                VEntityMobState.set(this, VEntityMobState.VEX_LIMITED_LIFE, limited, "Vex.setLimitedLifetime");
            } else if (!limited) {
                VEntityKinds.clear(this, "life_ticks");
            } else if (!hasLimitedLifetime()) {
                merge(this, "life_ticks", 0);
            }
        }
    }

    public interface KGlowSquid extends GlowSquid {
        @Override
        default int getDarkTicksRemaining() {
            return integer(this, "DarkTicksRemaining", 0);
        }

        @Override
        default void setDarkTicksRemaining(int ticks) {
            if (ticks < 0) {
                throw new IllegalArgumentException("Dark ticks must not be negative");
            }
            merge(this, "DarkTicksRemaining", ticks);
        }
    }

    public interface KBat extends Bat {
        @Override
        default boolean isAwake() {
            return (integer(this, "BatFlags", 0) & 1) == 0;
        }

        @Override
        default void setAwake(boolean awake) {
            int flags = integer(this, "BatFlags", 0);
            merge(this, "BatFlags", (byte) (awake ? flags & ~1 : flags | 1));
        }
    }

    public interface KWither extends Wither {
        /** The wither's boss bar on the server ({@code soulshale.bossbars} 1.1). */
        @Override
        default org.bukkit.boss.BossBar getBossBar() {
            return VEntityBossBar.of(getUniqueId());
        }

        @Override
        default int getInvulnerabilityTicks() {
            return integer(this, "Invul", 0);
        }

        @Override
        default void setInvulnerabilityTicks(int ticks) {
            if (ticks < 0) {
                throw new IllegalArgumentException("Ticks must not be negative");
            }
            merge(this, "Invul", ticks);
        }

        @Override
        default int getInvulnerableTicks() {
            return getInvulnerabilityTicks();
        }

        @Override
        default void setInvulnerableTicks(int ticks) {
            setInvulnerabilityTicks(ticks);
        }

        /** Charged (armored): at half health or below. */
        @Override
        default boolean isCharged() {
            return getHealth() <= getMaxHealth() / 2;
        }
    }

    public interface KGhast extends Ghast {
        @Override
        default int getExplosionPower() {
            return integer(this, "ExplosionPower", 1);
        }

        @Override
        default void setExplosionPower(int power) {
            if (power < 0 || power > 127) {
                throw new IllegalArgumentException("Explosion power must be between 0 and 127");
            }
            merge(this, "ExplosionPower", (byte) power);
        }
    }

    public interface KAllay extends Allay {
        @Override
        default org.bukkit.inventory.Inventory getInventory() {
            return VMobInventory.create(this);
        }

        @Override
        default long getDuplicationCooldown() {
            return VEntityKinds.longOf(this, "DuplicationCooldown", 0);
        }

        @Override
        default void setDuplicationCooldown(long ticks) {
            merge(this, "DuplicationCooldown", ticks);
        }

        @Override
        default void resetDuplicationCooldown() {
            merge(this, "DuplicationCooldown", 6000L);
        }
    }

    public interface KArmadillo extends Armadillo {
        @Override
        default Armadillo.State getState() {
            Armadillo.State s =
                    VEntityKinds.named(Armadillo.State.class, nbt(this).get("state"));
            return s == null ? Armadillo.State.IDLE : s;
        }
    }

    public interface KCreaking extends Creaking {
        @Override
        default Location getHome() {
            return VEntityKinds.pos(this, nbt(this).get("home_pos"));
        }
    }

    public interface KOcelot extends Ocelot {
        @Override
        default boolean isTrusting() {
            return bool(this, "Trusting");
        }

        @Override
        default void setTrusting(boolean trusting) {
            merge(this, "Trusting", b(trusting));
        }
    }
}

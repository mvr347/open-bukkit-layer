// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static org.openbukkit.VEntityKinds.bool;
import static org.openbukkit.VEntityKinds.integer;
import static org.openbukkit.VEntityKinds.merge;

import java.util.LinkedHashMap;
import java.util.Map;
import org.bukkit.Material;
import org.bukkit.block.data.BlockData;
import org.bukkit.entity.EnderDragon;
import org.bukkit.entity.Enderman;
import org.bukkit.entity.Hoglin;
import org.bukkit.entity.Item;
import org.bukkit.entity.PiglinAbstract;
import org.bukkit.entity.Steerable;
import org.bukkit.entity.Strider;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;

/**
 * Entity data Vanilla saves that the other kinds leave out (#550): the ender dragon's phase,
 * hoglin and piglin conversion in worlds where they zombify, saddles of steerable mobs, an
 * enderman's carried block as legacy material and items that never despawn.
 */
final class VEntityState {
    private VEntityState() {}

    /** Vanilla's {@code HoglinBase.CONVERSION_TIME} and {@code AbstractPiglin.CONVERSION_TIME}. */
    static final int CONVERSION_TIME = 300;

    /** The {@code Age} of an item that never despawns ({@code ItemEntity.INFINITE_LIFETIME}). */
    static final short NO_AGE = Short.MIN_VALUE;

    static void register() {
        VEntityKinds.register(EnderDragon.class, KEnderDragon.class);
        VEntityKinds.register(Hoglin.class, KHoglinConversion.class);
        VEntityKinds.register(PiglinAbstract.class, KPiglinConversion.class);
        VEntityKinds.register(Steerable.class, KSteerable.class);
        VEntityKinds.register(Enderman.class, KEndermanMaterial.class);
        VEntityKinds.register(Item.class, KItemAge.class);
    }

    public interface KEnderDragon extends EnderDragon {
        /** The boss bar of the dragon's fight; null for a dragon outside a fight. */
        @Override
        default org.bukkit.boss.BossBar getBossBar() {
            return VEntityBossBar.of(getUniqueId());
        }

        /** {@code DragonPhase}: Bukkit's phases are Vanilla's phase ids in order. */
        @Override
        default EnderDragon.Phase getPhase() {
            EnderDragon.Phase[] phases = EnderDragon.Phase.values();
            int id = integer(this, "DragonPhase", 0);
            return id >= 0 && id < phases.length ? phases[id] : EnderDragon.Phase.HOVER;
        }

        @Override
        default void setPhase(EnderDragon.Phase phase) {
            merge(this, "DragonPhase", VEntityKinds.notNull(phase, "Phase").ordinal());
        }
    }

    /**
     * Zombification as {@code isConverting}: in a world whose {@code piglins_zombify} attribute is
     * on, unless the mob is immune or has no AI; the time left counts {@code TimeInOverworld} up
     * to {@link #CONVERSION_TIME}. Layer-only entities (the self test's) count as in such a world.
     */
    static boolean converting(org.bukkit.entity.Mob e) {
        boolean zombify = VEntityKinds.detached(e) != null || e.getWorld() instanceof VWorld w && w.piglinsZombify();
        return zombify && !bool(e, "IsImmuneToZombification") && !bool(e, "NoAI");
    }

    static int conversionTime(org.bukkit.entity.Mob e) {
        if (!converting(e)) {
            throw VEntity.answer("Entity not converting");
        }
        return CONVERSION_TIME - integer(e, "TimeInOverworld", 0);
    }

    /** As Paper: a negative time stops the conversion and drops the immunity. */
    static void setConversionTime(org.bukkit.entity.Mob e, int ticks) {
        Map<String, Object> m = new LinkedHashMap<>();
        if (ticks < 0) {
            m.put("TimeInOverworld", -1);
            m.put("IsImmuneToZombification", VEntityKinds.b(false));
        } else {
            m.put("TimeInOverworld", CONVERSION_TIME - ticks);
        }
        merge(e, m);
    }

    public interface KHoglinConversion extends Hoglin {
        @Override
        default boolean isConverting() {
            return converting(this);
        }

        @Override
        default int getConversionTime() {
            return conversionTime(this);
        }

        @Override
        default void setConversionTime(int ticks) {
            VEntityState.setConversionTime(this, ticks);
        }
    }

    public interface KPiglinConversion extends PiglinAbstract {
        @Override
        default boolean isConverting() {
            return converting(this);
        }

        @Override
        default int getConversionTime() {
            return conversionTime(this);
        }

        @Override
        default void setConversionTime(int ticks) {
            VEntityState.setConversionTime(this, ticks);
        }
    }

    /**
     * Pigs and striders: the saddle is the item in their {@code saddle} equipment slot, counted
     * only while they are alive (Vanilla's {@code canUseSlot}): a removed one has none.
     */
    public interface KSteerable extends Steerable {
        @Override
        default boolean hasSaddle() {
            if (this instanceof VEntity v && v.removedNow()) return false;
            ItemStack saddle = getEquipment().getItem(EquipmentSlot.SADDLE);
            return saddle != null && !saddle.isEmpty();
        }

        @Override
        default void setSaddle(boolean saddled) {
            getEquipment().setItem(EquipmentSlot.SADDLE, saddled ? ItemStack.of(Material.SADDLE) : null);
        }

        @Override
        default Material getSteerMaterial() {
            return this instanceof Strider ? Material.WARPED_FUNGUS_ON_A_STICK : Material.CARROT_ON_A_STICK;
        }
    }

    public interface KEndermanMaterial extends Enderman {
        @Override
        @SuppressWarnings("deprecation")
        default org.bukkit.material.MaterialData getCarriedMaterial() {
            BlockData block = getCarriedBlock();
            Material m = block == null ? Material.AIR : block.getMaterial();
            return VUnsafe.INSTANCE.toLegacy(m).getNewData((byte) 0);
        }

        @Override
        @SuppressWarnings("deprecation")
        default void setCarriedMaterial(org.bukkit.material.MaterialData material) {
            setCarriedBlock(
                    material == null ? null : VUnsafe.INSTANCE.fromLegacy(material.getItemType(), material.getData()));
        }
    }

    /** {@code Age}: {@link #NO_AGE} keeps the item forever. */
    public interface KItemAge extends Item {
        @Override
        default boolean willAge() {
            return integer(this, "Age", 0) != NO_AGE;
        }

        @Override
        default void setWillAge(boolean willAge) {
            if (willAge != willAge()) {
                merge(this, "Age", willAge ? (short) 0 : NO_AGE);
            }
        }
    }
}

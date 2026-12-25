// SPDX-License-Identifier: Apache-2.0
package io.papermc.paper.configuration;

/**
 * Paper's per-world settings ({@code Level.paperConfig()}) as far as plugins read them: the
 * {@code misc} section with Paper's defaults (Worlds asks whether end credits are off). Soulshale
 * has no paper-world files; its own settings decide what these would.
 */
public class WorldConfiguration extends ConfigurationPart {
    public int version;
    public Misc misc = new Misc();
    public Anticheat anticheat = new Anticheat();

    public boolean isDefault() {
        return true;
    }

    /** Paper's {@code anticheat} section of a world: Soulshale hides no ores from clients, so anti-xray is off. */
    public class Anticheat extends ConfigurationPart {
        public AntiXray antiXray = new AntiXray();

        /** Paper's anti-xray settings, off (its default) with Paper's default height and no hidden blocks. */
        public class AntiXray extends ConfigurationPart {
            public boolean enabled;
            public int maxBlockHeight = 64;
            public int updateRadius = 2;
            public boolean lavaObscures;
            public boolean usePermission;
            public java.util.List<net.minecraft.world.level.block.Block> hiddenBlocks = java.util.List.of();
            public java.util.List<net.minecraft.world.level.block.Block> replacementBlocks = java.util.List.of();
        }
    }

    /** Paper's {@code misc} section of a world, with Paper's defaults. */
    public class Misc extends ConfigurationPart {
        public boolean updatePathfindingOnBlockUpdate = true;
        public boolean showSignClickCommandFailureMsgsToPlayer;
        public boolean disableEndCredits;
        public boolean disableSprintInterruptionOnAttack;
        public boolean disableRelativeProjectileVelocity;
        public boolean legacyEnderPearlBehavior;
        public boolean allowRemoteEnderDragonRespawning;
    }
}

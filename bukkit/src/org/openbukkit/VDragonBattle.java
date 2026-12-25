// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.JAVA_INT;

import java.lang.foreign.MemorySegment;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import org.bukkit.Location;
import org.bukkit.boss.BossBar;
import org.bukkit.boss.DragonBattle;
import org.bukkit.entity.EnderCrystal;
import org.bukkit.entity.EnderDragon;
import org.openbukkit.abi.SoulCore;
import org.openbukkit.abi.SoulWorlds;
import org.openbukkit.jvm.Native;

/**
 * A world's dragon fight ({@code World.getEnderDragonBattle}) over the server's
 * {@code EndDragonFight}: its dragon, exit portal, respawn stage, gateways and crystals.
 */
final class VDragonBattle implements DragonBattle {
    /** Vanilla's twenty end gateways. */
    private static final int GATEWAYS = 20;

    private final VWorld world;

    private VDragonBattle(VWorld world) {
        this.world = world;
    }

    /** The world's fight, null in a world without one (as Paper's). */
    static DragonBattle of(VWorld world) {
        return info(world) == null ? null : new VDragonBattle(world);
    }

    private static MemorySegment info(VWorld world) {
        MemorySegment out = Native.scratch().alloc(SoulWorlds.DragonFightInfo.SIZE);
        out.set(JAVA_INT, SoulWorlds.DragonFightInfo.size, (int) SoulWorlds.DragonFightInfo.SIZE);
        int status = SoulWorlds.dragon_fight(Ctx.current(), Api.world(world.id), out);
        if (status == SoulCore.STATUS_NOT_FOUND) {
            return null;
        }
        Ctx.check(status, "World.getEnderDragonBattle");
        return out;
    }

    private MemorySegment info() {
        MemorySegment i = info(world);
        if (i == null) {
            throw new IllegalStateException("The world's dragon fight is gone");
        }
        return i;
    }

    private boolean act(int action, long arg, String what) {
        MemorySegment out = Native.scratch().alloc(4);
        Ctx.check(SoulWorlds.dragon_fight_act(Ctx.current(), Api.world(world.id), action, arg, out), what);
        return out.get(JAVA_INT, 0) != 0;
    }

    @Override
    public EnderDragon getEnderDragon() {
        UUID id = Native.uuid(info().asSlice(SoulWorlds.DragonFightInfo.dragon, SoulCore.Uuid.SIZE));
        return id.getMostSignificantBits() == 0 && id.getLeastSignificantBits() == 0
                ? null
                : VEntityKinds.entity(id) instanceof EnderDragon d ? d : null;
    }

    /** The bar is the dragon's own ({@code dragonEvent}); null while the fight has no dragon. */
    @Override
    public BossBar getBossBar() {
        EnderDragon dragon = getEnderDragon();
        return dragon == null ? null : dragon.getBossBar();
    }

    @Override
    public Location getEndPortalLocation() {
        MemorySegment i = info();
        if (i.get(JAVA_INT, SoulWorlds.DragonFightInfo.has_portal) == 0) {
            return null;
        }
        long p = SoulWorlds.DragonFightInfo.portal;
        return new Location(
                world,
                i.get(JAVA_INT, p + SoulCore.BlockPos.x),
                i.get(JAVA_INT, p + SoulCore.BlockPos.y),
                i.get(JAVA_INT, p + SoulCore.BlockPos.z));
    }

    @Override
    public boolean generateEndPortal(boolean withPortals) {
        return act(
                SoulWorlds.DRAGON_FIGHT_ACTION_GENERATE_PORTAL, withPortals ? 1 : 0, "DragonBattle.generateEndPortal");
    }

    @Override
    public boolean hasBeenPreviouslyKilled() {
        return info().get(JAVA_INT, SoulWorlds.DragonFightInfo.previously_killed) != 0;
    }

    @Override
    public void setPreviouslyKilled(boolean previouslyKilled) {
        act(
                SoulWorlds.DRAGON_FIGHT_ACTION_SET_PREVIOUSLY_KILLED,
                previouslyKilled ? 1 : 0,
                "DragonBattle.setPreviouslyKilled");
    }

    @Override
    public void initiateRespawn() {
        act(SoulWorlds.DRAGON_FIGHT_ACTION_INITIATE_RESPAWN, 0, "DragonBattle.initiateRespawn");
    }

    /** The server takes the four crystals on the exit portal, as the game's own respawn does. */
    @Override
    public boolean initiateRespawn(Collection<EnderCrystal> crystals) {
        return act(SoulWorlds.DRAGON_FIGHT_ACTION_INITIATE_RESPAWN, 0, "DragonBattle.initiateRespawn");
    }

    @Override
    public RespawnPhase getRespawnPhase() {
        int phase = info().get(JAVA_INT, SoulWorlds.DragonFightInfo.respawn_phase);
        RespawnPhase[] phases = RespawnPhase.values();
        return phase < 0 || phase >= phases.length - 1 ? RespawnPhase.NONE : phases[phase];
    }

    @Override
    public boolean setRespawnPhase(RespawnPhase phase) {
        if (phase == null || phase == RespawnPhase.NONE) {
            throw new IllegalArgumentException("Invalid respawn phase provided: " + phase);
        }
        return act(SoulWorlds.DRAGON_FIGHT_ACTION_SET_RESPAWN_PHASE, phase.ordinal(), "DragonBattle.setRespawnPhase");
    }

    @Override
    public void resetCrystals() {
        act(SoulWorlds.DRAGON_FIGHT_ACTION_RESET_CRYSTALS, 0, "DragonBattle.resetCrystals");
    }

    /** The gateways placed so far. */
    @Override
    public int getGatewayCount() {
        return GATEWAYS - info().get(JAVA_INT, SoulWorlds.DragonFightInfo.gateways_left);
    }

    @Override
    public boolean spawnNewGateway() {
        return act(SoulWorlds.DRAGON_FIGHT_ACTION_SPAWN_GATEWAY, 0, "DragonBattle.spawnNewGateway");
    }

    @Override
    public void spawnNewGateway(io.papermc.paper.math.Position position) {
        throw new UnsupportedOperationException(
                "Open Bukkit Layer: a gateway at a chosen position (DragonBattle.spawnNewGateway(Position))");
    }

    /** The crystals on the exit portal's edges (within 4 blocks of its centre, above it). */
    @Override
    public List<EnderCrystal> getRespawnCrystals() {
        Location portal = getEndPortalLocation();
        List<EnderCrystal> out = new ArrayList<>();
        if (portal != null) {
            for (EnderCrystal c : world.getEntitiesByClass(EnderCrystal.class)) {
                Location l = c.getLocation();
                if (Math.abs(l.getX() - portal.getX() - 0.5) <= 4
                        && Math.abs(l.getZ() - portal.getZ() - 0.5) <= 4
                        && l.getY() >= portal.getY()) {
                    out.add(c);
                }
            }
        }
        return out;
    }

    /** The crystals on the pillars (those that show their bedrock base, away from the portal). */
    @Override
    public List<EnderCrystal> getHealingCrystals() {
        List<EnderCrystal> respawn = getRespawnCrystals();
        List<EnderCrystal> out = new ArrayList<>();
        for (EnderCrystal c : world.getEntitiesByClass(EnderCrystal.class)) {
            if (c.isShowingBottom() && !respawn.contains(c)) {
                out.add(c);
            }
        }
        return out;
    }
}

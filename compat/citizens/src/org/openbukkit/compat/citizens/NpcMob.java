// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit.compat.citizens;

import java.util.UUID;
import net.citizensnpcs.api.npc.NPC;
import net.citizensnpcs.npc.ai.NPCHolder;
import org.bukkit.Location;
import org.bukkit.entity.EntityType;
import org.openbukkit.Npcs;
import org.openbukkit.VEntity;
import org.openbukkit.VWorld;

/**
 * A Citizens NPC as a Soulshale entity: a mob of the NPC's type spawned with {@code npc_spawn}.
 * The layer's entity class of its type (a zombie NPC is a {@code Zombie}) is generated on top,
 * so plugins' {@code instanceof} checks and the NPC lookup ({@link NPCHolder}) work.
 */
public abstract class NpcMob extends VEntity implements NPCHolder {
    NPC npc;
    EntityType type;
    /** Where it spawns ({@link #spawnAt}). */
    Location spawnAt;

    boolean spawned;
    /** Whether its Vanilla AI runs (Citizens' {@code useMinecraftAI}). */
    boolean ai;

    protected NpcMob(VWorld world, UUID uuid) {
        super(world, uuid);
    }

    @Override
    public NPC getNPC() {
        return npc;
    }

    @Override
    public EntityType getType() {
        return type;
    }

    /** The NPC's profile for a player NPC; null for a mob. */
    String profileName() {
        return null;
    }

    /** The NPC's profile properties as JSON for a player NPC. */
    String profileProperties() {
        return "";
    }

    /** Adds the NPC to its world; false when the server refuses. */
    boolean spawn() {
        if (spawned) {
            return false;
        }
        String key =
                type == EntityType.PLAYER ? "minecraft:player" : type.getKey().toString();
        ai = npc != null && npc.useMinecraftAI();
        spawned = Npcs.spawn(spawnAt, getUniqueId(), key, profileName(), profileProperties(), false, ai);
        if (spawned) {
            Npcs.register(this);
        }
        return spawned;
    }

    /** Removes the NPC from its world. */
    void despawn() {
        if (spawned) {
            // A respawned NPC's new entity has the same UUID: only this one's is removed.
            if (Npcs.current(this)) {
                Npcs.remove(this);
            }
            spawned = false;
        }
        Npcs.unregister(this);
    }

    @Override
    public boolean isValid() {
        return spawned && Npcs.current(this) && super.isValid();
    }

    @Override
    public void remove() {
        Bridge.despawn(this);
    }

    @Override
    public Location getLocation(Location into) {
        if (spawned || spawnAt == null || into == null) {
            return super.getLocation(into);
        }
        into.setWorld(spawnAt.getWorld());
        into.set(spawnAt.getX(), spawnAt.getY(), spawnAt.getZ());
        into.setYaw(spawnAt.getYaw());
        into.setPitch(spawnAt.getPitch());
        return into;
    }

    /** The height of its eyes above its feet: Vanilla's default of 85 % of its height. */
    public double getEyeHeight() {
        return Bridge.property(this, org.openbukkit.abi.SoulEntities.PROP_HEIGHT, 1.8) * 0.85;
    }

    public double getEyeHeight(boolean ignorePose) {
        return getEyeHeight();
    }

    public Location getEyeLocation() {
        Location at = getLocation();
        at.setY(at.getY() + getEyeHeight());
        at.setYaw((float) Bridge.property(this, org.openbukkit.abi.SoulEntities.PROP_HEAD_YAW, at.getYaw()));
        return at;
    }

    /** Citizens' spawn protection: kept here, the server's own hurt cooldown stays Vanilla's. */
    private int noDamageTicks;

    public int getNoDamageTicks() {
        return noDamageTicks;
    }

    public void setNoDamageTicks(int ticks) {
        noDamageTicks = ticks;
    }
}

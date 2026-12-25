// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit.compat.citizens;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.mojang.authlib.GameProfile;
import com.mojang.authlib.properties.Property;
import java.util.UUID;
import net.citizensnpcs.npc.skin.SkinPacketTracker;
import net.citizensnpcs.npc.skin.SkinnableEntity;
import net.citizensnpcs.util.SkinProperty;
import org.bukkit.GameMode;
import org.bukkit.entity.EntityType;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.PlayerInventory;
import org.openbukkit.Npcs;
import org.openbukkit.VNpcInventory;
import org.openbukkit.VWorld;
import org.openbukkit.abi.*;

/**
 * A Citizens player NPC: Soulshale's player NPC (a mannequin that clients see as a player with
 * the NPC's game profile), as a Bukkit {@code Player} that is not online. Its skin is the
 * profile's {@code textures} property.
 */
public abstract class NpcHuman extends NpcMob implements SkinnableEntity, InventoryHolder {
    String name = "NPC";
    SkinProperty texture;
    private SkinPacketTracker tracker;
    private GameMode mode = GameMode.SURVIVAL;
    private PlayerInventory inventory;

    protected NpcHuman(VWorld world, UUID uuid) {
        super(world, uuid);
        type = EntityType.PLAYER;
    }

    @Override
    String profileName() {
        return name;
    }

    @Override
    String profileProperties() {
        if (texture == null) {
            return "";
        }
        JsonObject p = new JsonObject();
        p.addProperty("name", texture.name);
        p.addProperty("value", texture.value);
        if (texture.signature != null) {
            p.addProperty("signature", texture.signature);
        }
        JsonArray a = new JsonArray();
        a.add(p);
        return a.toString();
    }

    @Override
    public void applyTexture(SkinProperty property) {
        texture = property;
        if (spawned) {
            Npcs.setProfile(this, name, profileProperties());
        }
    }

    @Override
    public GameProfile gameProfile() {
        com.google.common.collect.Multimap<String, Property> map =
                com.google.common.collect.LinkedHashMultimap.create();
        if (texture != null) {
            map.put(texture.name, new Property(texture.name, texture.value, texture.signature));
        }
        return new GameProfile(getUniqueId(), name, new com.mojang.authlib.properties.PropertyMap(map));
    }

    /**
     * Its inventory, as a player NPC's on Paper: Citizens' inventory trait fills it when the NPC
     * spawns and saves it when it despawns.
     */
    @Override
    public synchronized PlayerInventory getInventory() {
        if (inventory == null) {
            inventory = VNpcInventory.create(this);
        }
        return inventory;
    }

    @Override
    public SkinPacketTracker getSkinTracker() {
        if (tracker == null) {
            tracker = new SkinPacketTracker(this);
        }
        return tracker;
    }

    @Override
    public void setSkinFlags(byte flags) {
        // The mannequin shows all skin layers (gap: Citizens' skin layer trait).
    }

    @Override
    public String getName() {
        return name;
    }

    public String getDisplayName() {
        return name;
    }

    public String getPlayerListName() {
        return name;
    }

    public void setPlayerListName(String listName) {}

    public boolean isOnline() {
        return false;
    }

    public boolean isOp() {
        return false;
    }

    public void setOp(boolean op) {}

    public GameMode getGameMode() {
        return mode;
    }

    public void setGameMode(GameMode mode) {
        this.mode = mode;
    }

    public void setSleepingIgnored(boolean ignored) {}

    public boolean isSleepingIgnored() {
        return true;
    }

    public void sendMessage(String message) {}

    public void sendMessage(String... messages) {}

    public boolean canSee(org.bukkit.entity.Entity entity) {
        return true;
    }

    public boolean canSee(org.bukkit.entity.Player player) {
        return true;
    }

    public void hidePlayer(org.bukkit.plugin.Plugin plugin, org.bukkit.entity.Player player) {}

    public void showPlayer(org.bukkit.plugin.Plugin plugin, org.bukkit.entity.Player player) {}

    public void hideEntity(org.bukkit.plugin.Plugin plugin, org.bukkit.entity.Entity entity) {}

    public void showEntity(org.bukkit.plugin.Plugin plugin, org.bukkit.entity.Entity entity) {}

    @Override
    public double getEyeHeight() {
        return isSneaking() ? 1.27 : 1.62;
    }

    @Override
    public boolean isSneaking() {
        return Bridge.property(this, SoulEntities.PROP_POSE, 0) == 5;
    }

    public void setSneaking(boolean sneak) {
        Npcs.set(this, SoulEntities.PROP_POSE, sneak ? 5 : 0);
    }

    public boolean isSprinting() {
        return false;
    }

    public void setSprinting(boolean sprinting) {}

    public boolean isFlying() {
        return false;
    }

    public void setFlying(boolean flying) {}

    public boolean getAllowFlight() {
        return false;
    }

    public void setAllowFlight(boolean flight) {}

    public boolean isSleeping() {
        return Bridge.property(this, SoulEntities.PROP_POSE, 0) == 2;
    }

    public boolean isBlocking() {
        return false;
    }

    public boolean hasPermission(String node) {
        return false;
    }

    public boolean hasPermission(org.bukkit.permissions.Permission perm) {
        return false;
    }

    public boolean isPermissionSet(String node) {
        return false;
    }

    public boolean isConversing() {
        return false;
    }

    public void updateInventory() {}

    public void closeInventory() {}

    public org.bukkit.inventory.ItemStack getItemOnCursor() {
        return new org.bukkit.inventory.ItemStack(org.bukkit.Material.AIR);
    }

    public void setItemOnCursor(org.bukkit.inventory.ItemStack item) {}

    public boolean isWhitelisted() {
        return false;
    }

    public long getFirstPlayed() {
        return 0;
    }

    public long getLastPlayed() {
        return 0;
    }

    public boolean hasPlayedBefore() {
        return false;
    }

    public int getPing() {
        return 0;
    }

    public java.net.InetSocketAddress getAddress() {
        return null;
    }

    public org.bukkit.inventory.MainHand getMainHand() {
        return org.bukkit.inventory.MainHand.RIGHT;
    }

    public org.bukkit.entity.Player getPlayer() {
        return (org.bukkit.entity.Player) this;
    }
}

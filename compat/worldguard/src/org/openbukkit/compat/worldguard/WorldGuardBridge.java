// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit.compat.worldguard;

import com.sk89q.worldedit.bukkit.BukkitAdapter;
import com.sk89q.worldedit.math.BlockVector3;
import com.sk89q.worldguard.LocalPlayer;
import com.sk89q.worldguard.WorldGuard;
import com.sk89q.worldguard.bukkit.WorldGuardPlugin;
import com.sk89q.worldguard.bukkit.util.Entities;
import com.sk89q.worldguard.domains.Association;
import com.sk89q.worldguard.domains.DefaultDomain;
import com.sk89q.worldguard.protection.association.RegionAssociable;
import com.sk89q.worldguard.protection.flags.Flags;
import com.sk89q.worldguard.protection.flags.StateFlag;
import com.sk89q.worldguard.protection.regions.ProtectedRegion;
import com.sk89q.worldguard.protection.regions.RegionQuery;
import java.util.List;
import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.OfflinePlayer;
import org.bukkit.World;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.openbukkit.NativeServices;
import org.openbukkit.abi.SoulServices;

/**
 * WorldGuard's regions answer the protection queries of native plugins, started by the layer when
 * WorldGuard is enabled. WorldGuard only denies: where its regions allow an action (or none
 * applies) it abstains, so native protection providers of a lower priority are still asked. A
 * query without a player abstains (WorldGuard decides those by its own flags of each cause).
 * WorldGuard has no hook for other plugins' answers, so the other direction is the native
 * provider's own enforcement: the events it cancels are cancelled for Paper plugins too.
 */
public final class WorldGuardBridge {
    private WorldGuardBridge() {}

    private static final int ABSTAIN = SoulServices.PROTECTION_ANSWER_ABSTAIN;
    private static final int DENY = SoulServices.PROTECTION_ANSWER_DENY;

    /** WorldGuard is enabled: its regions answer native plugins. */
    public static void enable(Plugin worldGuard) {
        if (NativeServices.provideProtection(WorldGuardBridge::check, SoulServices.SERVICE_PRIORITY_NORMAL)) {
            NativeServices.provideAreaProtection(WorldGuardBridge::checkArea);
        }
    }

    /** WorldGuard is disabled. */
    public static void disable(Plugin worldGuard) {
        NativeServices.withdrawProtection();
    }

    private static int check(
            UUID player, int action, World world, int x, int y, int z, UUID target, Material block, EntityType type) {
        if (player == null) {
            return ABSTAIN;
        }
        var platform = WorldGuard.getInstance().getPlatform();
        RegionQuery query = platform.getRegionContainer().createQuery();
        var at = BukkitAdapter.adapt(new Location(world, x + 0.5, y, z + 0.5));
        boolean damage = action == SoulServices.PROTECTION_ACTION_DAMAGE;
        Entity entity = target != null && (damage || action == SoulServices.PROTECTION_ACTION_INTERACT)
                ? NativeServices.entity(world, target)
                : null;
        // The entity itself decides, else the type the asking plugin names; null if neither is known.
        Class<?> kind = entity != null ? entity.getClass() : type == null ? null : type.getEntityClass();
        boolean npc = entity != null && Entities.isNPC(entity);
        boolean pvp = damage && UseFlags.isPlayer(kind);
        if (pvp && (player.equals(target) || npc)) {
            return ABSTAIN;
        }
        // A question about an entity of an unknown kind is not one about the block there.
        Material used = target == null && type == null ? block : null;
        Player online = Bukkit.getPlayer(player);
        if (online != null) {
            LocalPlayer who = WorldGuardPlugin.inst().wrapPlayer(online);
            boolean allowed = pvp
                    ? allowsPvp(query, at, who, NativeServices.location(online))
                    : platform.getSessionManager().hasBypass(who, BukkitAdapter.adapt(world))
                            || allows(query, at, who, action, used, kind, npc);
            return allowed ? ABSTAIN : DENY;
        }
        // WorldGuard's bypass check needs the online player, so an offline player has no bypass
        OfflinePlayer offline = Bukkit.getOfflinePlayer(player);
        LocalPlayer who = WorldGuardPlugin.inst().wrapOfflinePlayer(offline);
        Location left = pvp ? offline.getLocation() : null;
        for (boolean listed : new boolean[] {false, true}) {
            var as = new OfflineAssociation(who, offline.getName(), listed);
            if (!(pvp ? allowsPvp(query, at, as, left) : allows(query, at, as, action, used, kind, npc))) {
                return DENY;
            }
        }
        return ABSTAIN;
    }

    /** The same for a whole box ({@link Areas}): the answer of {@link #check} for each of its blocks. */
    private static int checkArea(
            UUID player,
            int action,
            World world,
            int minX,
            int minY,
            int minZ,
            int maxX,
            int maxY,
            int maxZ,
            long[] denied) {
        StateFlag flag = action == SoulServices.PROTECTION_ACTION_PLACE
                ? Flags.BLOCK_PLACE
                : action == SoulServices.PROTECTION_ACTION_BREAK ? Flags.BLOCK_BREAK : null;
        if (player == null || flag == null) {
            return ABSTAIN;
        }
        List<RegionAssociable> as;
        Player online = Bukkit.getPlayer(player);
        if (online != null) {
            LocalPlayer who = WorldGuardPlugin.inst().wrapPlayer(online);
            if (WorldGuard.getInstance().getPlatform().getSessionManager().hasBypass(who, BukkitAdapter.adapt(world))) {
                return ABSTAIN;
            }
            as = List.of(who);
        } else {
            OfflinePlayer offline = Bukkit.getOfflinePlayer(player);
            LocalPlayer who = WorldGuardPlugin.inst().wrapOfflinePlayer(offline);
            as = List.of(
                    new OfflineAssociation(who, offline.getName(), false),
                    new OfflineAssociation(who, offline.getName(), true));
        }
        return new Areas(BukkitAdapter.adapt(world), as, flag)
                .check(BlockVector3.at(minX, minY, minZ), BlockVector3.at(maxX, maxY, maxZ), denied);
    }

    /**
     * Whether WorldGuard lets a player hit another one at {@code at}, as its listener decides it: the
     * flag has no default, so the build answer counts where it is not set, it must not be denied where
     * the attacker stands either (or left the server; null if unknown), and the bypass permission does
     * not count.
     */
    private static boolean allowsPvp(
            RegionQuery query, com.sk89q.worldedit.util.Location at, RegionAssociable who, Location attacker) {
        return query.testBuild(at, who, Flags.PVP)
                && (attacker == null
                        || query.queryState(BukkitAdapter.adapt(attacker), who, Flags.PVP) != StateFlag.State.DENY);
    }

    private static boolean allows(
            RegionQuery query,
            com.sk89q.worldedit.util.Location at,
            RegionAssociable who,
            int action,
            Material block,
            Class<?> kind,
            boolean npc) {
        UseFlags.Build build = flags -> query.testBuild(at, who, flags);
        return switch (action) {
            case SoulServices.PROTECTION_ACTION_PLACE -> build.allows(Flags.BLOCK_PLACE);
            case SoulServices.PROTECTION_ACTION_BREAK -> build.allows(Flags.BLOCK_BREAK);
            case SoulServices.PROTECTION_ACTION_INTERACT ->
                kind != null ? UseFlags.usesEntity(build, kind, npc) : UseFlags.usesBlock(build, block);
            case SoulServices.PROTECTION_ACTION_DAMAGE -> UseFlags.hurts(build, kind);
            case SoulServices.PROTECTION_ACTION_ENTER -> query.testState(at, who, Flags.ENTRY);
            default -> true;
        };
    }

    /**
     * An offline player's place in regions, as {@link LocalPlayer} finds it, by UUID, name and
     * groups. The name or the groups may be unknown until the player joins: {@code listed} is
     * whether the regions that list names or groups then count the player in. An action is allowed
     * only if it is either way, so flags against members do not miss an offline member.
     */
    private record OfflineAssociation(LocalPlayer who, String name, boolean listed) implements RegionAssociable {
        @Override
        public Association getAssociation(List<ProtectedRegion> regions) {
            boolean member = false;
            for (ProtectedRegion region : regions) {
                for (ProtectedRegion r = region; r != null; r = r.getParent()) {
                    if (in(r.getOwners())) {
                        return Association.OWNER;
                    }
                    member = member || in(r.getMembers());
                }
            }
            return member ? Association.MEMBER : Association.NON_MEMBER;
        }

        private boolean in(DefaultDomain domain) {
            // WorldGuard throws when it compares names with an unknown one
            boolean unnamed = name == null && !domain.getPlayers().isEmpty();
            if (unnamed
                    ? domain.contains(who.getUniqueId())
                            || domain.getGroupDomain().contains(who)
                    : domain.contains(who)) {
                return true;
            }
            return listed && (unnamed || !domain.getGroups().isEmpty() && groupsUnknown());
        }

        private boolean groupsUnknown() {
            String[] groups = who.getGroups();
            return groups == null || groups.length == 0;
        }
    }
}

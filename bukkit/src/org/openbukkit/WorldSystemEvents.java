// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.JAVA_DOUBLE;
import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;
import static org.openbukkit.Events.str;
import static org.openbukkit.Events.uuid;
import static org.openbukkit.WorldEvents.block;
import static org.openbukkit.WorldEvents.pos;

import com.destroystokyo.paper.event.server.WhitelistToggleEvent;
import io.papermc.paper.event.entity.EntityPortalReadyEvent;
import io.papermc.paper.event.player.PlayerAdvancementCriterionRevokeEvent;
import io.papermc.paper.event.player.PlayerAdvancementRevokeEvent;
import io.papermc.paper.event.server.WhitelistStateUpdateEvent;
import io.papermc.paper.event.world.WorldDifficultyChangeEvent;
import io.papermc.paper.event.world.WorldGameRuleChangeEvent;
import io.papermc.paper.event.world.border.WorldBorderBoundsChangeEvent;
import io.papermc.paper.event.world.border.WorldBorderBoundsChangeFinishEvent;
import io.papermc.paper.event.world.border.WorldBorderCenterChangeEvent;
import java.lang.foreign.MemorySegment;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.bukkit.Difficulty;
import org.bukkit.GameEvent;
import org.bukkit.GameRule;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.PortalType;
import org.bukkit.Raid;
import org.bukkit.Registry;
import org.bukkit.World;
import org.bukkit.advancement.Advancement;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.LightningStrike;
import org.bukkit.entity.Player;
import org.bukkit.entity.Raider;
import org.bukkit.event.Event;
import org.bukkit.event.entity.EntityPortalEnterEvent;
import org.bukkit.event.entity.EntityPortalExitEvent;
import org.bukkit.event.raid.RaidFinishEvent;
import org.bukkit.event.raid.RaidSpawnWaveEvent;
import org.bukkit.event.raid.RaidStopEvent;
import org.bukkit.event.raid.RaidTriggerEvent;
import org.bukkit.event.weather.LightningStrikeEvent;
import org.bukkit.event.world.GenericGameEvent;
import org.bukkit.event.world.LootGenerateEvent;
import org.bukkit.event.world.SpawnChangeEvent;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.util.Vector;
import org.openbukkit.abi.SoulEvents;

/**
 * Native world events of ABI 1.2 → Bukkit and Paper events: game events, loot, spawn point,
 * difficulty, game rules, the world border, lightning, raids, advancement criteria and
 * portals.
 */
final class WorldSystemEvents {
    private WorldSystemEvents() {}

    static void kinds(Map<Class<? extends Event>, Integer> m) {
        m.put(GenericGameEvent.class, SoulEvents.EVENT_GENERIC_GAME_EVENT);
        m.put(LootGenerateEvent.class, SoulEvents.EVENT_LOOT_GENERATE);
        m.put(SpawnChangeEvent.class, SoulEvents.EVENT_SPAWN_CHANGE);
        m.put(WorldDifficultyChangeEvent.class, SoulEvents.EVENT_DIFFICULTY_CHANGE);
        m.put(WorldGameRuleChangeEvent.class, SoulEvents.EVENT_GAME_RULE_CHANGE);
        m.put(WhitelistToggleEvent.class, SoulEvents.EVENT_WHITELIST_TOGGLE);
        m.put(WhitelistStateUpdateEvent.class, SoulEvents.EVENT_WHITELIST_CHANGE);
        m.put(WorldBorderBoundsChangeEvent.class, SoulEvents.EVENT_BORDER_SIZE_CHANGE);
        m.put(WorldBorderBoundsChangeFinishEvent.class, SoulEvents.EVENT_BORDER_SIZE_FINISH);
        m.put(WorldBorderCenterChangeEvent.class, SoulEvents.EVENT_BORDER_CENTER_CHANGE);
        m.put(LightningStrikeEvent.class, SoulEvents.EVENT_LIGHTNING_STRIKE);
        m.put(RaidTriggerEvent.class, SoulEvents.EVENT_RAID_TRIGGER);
        m.put(RaidSpawnWaveEvent.class, SoulEvents.EVENT_RAID_SPAWN_WAVE);
        m.put(RaidFinishEvent.class, SoulEvents.EVENT_RAID_FINISH);
        m.put(RaidStopEvent.class, SoulEvents.EVENT_RAID_STOP);
        m.put(PlayerAdvancementCriterionRevokeEvent.class, SoulEvents.EVENT_PLAYER_ADVANCEMENT_CRITERION_REVOKE);
        m.put(PlayerAdvancementRevokeEvent.class, SoulEvents.EVENT_PLAYER_ADVANCEMENT_REVOKE);
        m.put(EntityPortalEnterEvent.class, SoulEvents.EVENT_ENTITY_PORTAL_ENTER);
        m.put(EntityPortalReadyEvent.class, SoulEvents.EVENT_ENTITY_PORTAL_READY);
        m.put(EntityPortalExitEvent.class, SoulEvents.EVENT_ENTITY_PORTAL_EXIT);
    }

    static Events.State create(int kind, MemorySegment h) {
        return switch (kind) {
            case SoulEvents.EVENT_GENERIC_GAME_EVENT -> gameEvent(h.reinterpret(SoulEvents.GameSignalEvent.SIZE));
            case SoulEvents.EVENT_LOOT_GENERATE -> loot(h.reinterpret(SoulEvents.LootEvent.SIZE));
            case SoulEvents.EVENT_SPAWN_CHANGE -> spawn(h.reinterpret(SoulEvents.SpawnChangeEvent.SIZE));
            case SoulEvents.EVENT_DIFFICULTY_CHANGE -> difficulty(h.reinterpret(SoulEvents.DifficultyEvent.SIZE));
            case SoulEvents.EVENT_GAME_RULE_CHANGE -> gameRule(h.reinterpret(SoulEvents.GameRuleEvent.SIZE));
            case SoulEvents.EVENT_WHITELIST_TOGGLE -> whitelist(h.reinterpret(SoulEvents.WhitelistToggleEvent.SIZE));
            case SoulEvents.EVENT_WHITELIST_CHANGE -> listed(h.reinterpret(SoulEvents.WhitelistChangeEvent.SIZE));
            case SoulEvents.EVENT_BORDER_SIZE_CHANGE,
                    SoulEvents.EVENT_BORDER_SIZE_FINISH,
                    SoulEvents.EVENT_BORDER_CENTER_CHANGE -> border(kind, h.reinterpret(SoulEvents.BorderEvent.SIZE));
            case SoulEvents.EVENT_LIGHTNING_STRIKE -> lightning(h.reinterpret(SoulEvents.LightningEvent.SIZE));
            case SoulEvents.EVENT_RAID_TRIGGER,
                    SoulEvents.EVENT_RAID_SPAWN_WAVE,
                    SoulEvents.EVENT_RAID_FINISH,
                    SoulEvents.EVENT_RAID_STOP -> raid(kind, h.reinterpret(SoulEvents.RaidEvent.SIZE));
            case SoulEvents.EVENT_PLAYER_ADVANCEMENT_CRITERION_REVOKE ->
                criterion(h.reinterpret(SoulEvents.AdvancementCriterionEvent.SIZE));
            case SoulEvents.EVENT_PLAYER_ADVANCEMENT_REVOKE -> revoke(h.reinterpret(SoulEvents.AdvancementEvent.SIZE));
            case SoulEvents.EVENT_ENTITY_PORTAL_ENTER,
                    SoulEvents.EVENT_ENTITY_PORTAL_READY,
                    SoulEvents.EVENT_ENTITY_PORTAL_EXIT -> portal(kind, h.reinterpret(SoulEvents.PortalEvent.SIZE));
            default -> null;
        };
    }

    private static Location vec(World w, MemorySegment e, long offset) {
        return new Location(
                w,
                e.get(JAVA_DOUBLE, offset + org.openbukkit.abi.SoulCore.Vec3.x),
                e.get(JAVA_DOUBLE, offset + org.openbukkit.abi.SoulCore.Vec3.y),
                e.get(JAVA_DOUBLE, offset + org.openbukkit.abi.SoulCore.Vec3.z));
    }

    private static Events.State gameEvent(MemorySegment e) {
        VWorld w = Events.world(e, SoulEvents.GameSignalEvent.world);
        if (w == null || !Events.listens(GenericGameEvent.class)) {
            return null;
        }
        GameEvent ge = BlockSystemEvents.gameEvent(e, SoulEvents.GameSignalEvent.event);
        if (ge == null) {
            return null;
        }
        UUID source = uuid(e, SoulEvents.GameSignalEvent.entity);
        Entity entity = VServer.onlineOrLeaving(source);
        if (entity == null) {
            entity = WorldEvents.entity(w, source, null);
        }
        // Paper names the block it happened in.
        var event = new GenericGameEvent(
                ge,
                vec(w, e, SoulEvents.GameSignalEvent.at).toBlockLocation(),
                entity,
                e.get(JAVA_INT, SoulEvents.GameSignalEvent.radius),
                false);
        return EventStates.Fire.of(
                        e, event, () -> e.set(JAVA_INT, SoulEvents.GameSignalEvent.radius, event.getRadius()))
                .follows(JAVA_INT, SoulEvents.GameSignalEvent.radius, v -> event.setRadius((int) v))
                .about(entity);
    }

    private static Events.State loot(MemorySegment e) {
        VWorld w = Events.world(e, SoulEvents.LootEvent.world);
        if (w == null || !Events.listens(LootGenerateEvent.class)) {
            return null;
        }
        int[] p = pos(e, SoulEvents.LootEvent.pos);
        Entity entity = WorldEvents.entity(w, uuid(e, SoulEvents.LootEvent.entity), null);
        Player player = Layer.server.players.get(uuid(e, SoulEvents.LootEvent.player));
        InventoryHolder holder = entity instanceof InventoryHolder h
                ? h
                : block(w, p).getState() instanceof InventoryHolder h ? h : null;
        Location at = entity != null ? entity.getLocation() : new Location(w, p[0] + 0.5, p[1] + 0.5, p[2] + 0.5);
        var context =
                new org.bukkit.loot.LootContext.Builder(at).lootedEntity(player).build();
        List<ItemStack> loot = WorldEvents.stacks(e, SoulEvents.LootEvent.drops);
        var event = new LootGenerateEvent(
                w,
                player,
                holder,
                BlockSystemEvents.lootTable(str(e, SoulEvents.LootEvent.loot_table)),
                context,
                loot,
                false);
        return EventStates.Fire.of(e, event)
                .shares(Shared.stacks(
                        e, SoulEvents.LootEvent.drops, SoulEvents.LootEvent.drops_out, event::getLoot, event::setLoot));
    }

    /** Set while Server.setRespawnWorld moves the respawn world: Paper fires no SpawnChangeEvent there. */
    static boolean respawnWorldChange;

    private static Events.State spawn(MemorySegment e) {
        VWorld w = Events.world(e, SoulEvents.SpawnChangeEvent.world);
        if (w == null || respawnWorldChange || !Events.listens(SpawnChangeEvent.class)) {
            return null;
        }
        Location from = Events.location(e, SoulEvents.SpawnChangeEvent.from);
        from.setWorld(w);
        return EventStates.Fire.of(e, new SpawnChangeEvent(w, from));
    }

    private static CommandSender by(MemorySegment e, long player, long program) {
        return by(uuid(e, player), SoulEvents.hostMinor() >= 92 ? e.get(JAVA_LONG, program) : 0);
    }

    /** Who ran a command: the player, the program (null when it is closed already) or the console. */
    static CommandSender by(java.util.UUID player, long program) {
        if (program != 0) {
            VSenders.Feedback feedback = FeedbackLines.of(program);
            return feedback != null ? feedback : VProgram.of(program);
        }
        Player p = Layer.server.players.get(player);
        return p != null ? p : Layer.server.getConsoleSender();
    }

    private static Events.State difficulty(MemorySegment e) {
        VWorld w = Events.world(e, SoulEvents.DifficultyEvent.world);
        if (w == null || !Events.listens(WorldDifficultyChangeEvent.class)) {
            return null;
        }
        @SuppressWarnings("deprecation")
        Difficulty d = Difficulty.getByValue(e.get(JAVA_INT, SoulEvents.DifficultyEvent.difficulty));
        io.papermc.paper.command.brigadier.CommandSourceStack source = null;
        if (NativeProps.hasEventCauses() && e.get(JAVA_INT, SoulEvents.DifficultyEvent.by_command) != 0) {
            CommandSender by = by(e, SoulEvents.DifficultyEvent.player, SoulEvents.DifficultyEvent.program);
            source = by == null ? null : PaperCommands.Source.of(by);
        }
        return EventStates.Fire.of(e, new WorldDifficultyChangeEvent(w, source, d));
    }

    private static Events.State gameRule(MemorySegment e) {
        VWorld w = Events.world(e, SoulEvents.GameRuleEvent.world);
        if (w == null || !Events.listens(WorldGameRuleChangeEvent.class)) {
            return null;
        }
        String name = str(e, SoulEvents.GameRuleEvent.rule);
        NamespacedKey key = NamespacedKey.fromString(name);
        GameRule<?> rule = key == null ? null : Registry.GAME_RULE.get(key);
        if (rule == null) {
            return null;
        }
        CommandSender sender = by(e, SoulEvents.GameRuleEvent.player, SoulEvents.GameRuleEvent.program);
        String value = str(e, SoulEvents.GameRuleEvent.value);
        var event = new WorldGameRuleChangeEvent(w, sender, rule, value);
        return EventStates.Fire.of(e, event)
                .shares(Shared.text(
                        e,
                        SoulEvents.GameRuleEvent.value,
                        SoulEvents.GameRuleEvent.value_out,
                        event::getValue,
                        event::setValue,
                        value));
    }

    /** {@code /whitelist on|off}, or another plugin; {@code Server.setWhitelist} fires its own. */
    private static Events.State whitelist(MemorySegment e) {
        return Events.listens(WhitelistToggleEvent.class)
                ? EventStates.Fire.of(
                        e, new WhitelistToggleEvent(e.get(JAVA_INT, SoulEvents.WhitelistToggleEvent.on) != 0))
                : null;
    }

    /** {@code /whitelist add|remove}, or another plugin; {@code setWhitelisted} fires its own. */
    private static Events.State listed(MemorySegment e) {
        return Events.listens(WhitelistStateUpdateEvent.class)
                ? EventStates.Fire.of(
                        e,
                        VOfflinePlayer.whitelistEvent(
                                Events.uuid(e, SoulEvents.WhitelistChangeEvent.player),
                                Events.str(e, SoulEvents.WhitelistChangeEvent.name),
                                e.get(JAVA_INT, SoulEvents.WhitelistChangeEvent.add) != 0))
                : null;
    }

    private static Events.State border(int kind, MemorySegment e) {
        VWorld w = Events.world(e, SoulEvents.BorderEvent.world);
        Class<? extends Event> type = switch (kind) {
            case SoulEvents.EVENT_BORDER_SIZE_CHANGE -> WorldBorderBoundsChangeEvent.class;
            case SoulEvents.EVENT_BORDER_SIZE_FINISH -> WorldBorderBoundsChangeFinishEvent.class;
            default -> WorldBorderCenterChangeEvent.class;
        };
        if (w == null || !Events.listens(type)) {
            return null;
        }
        var wb = w.getWorldBorder();
        double oldSize = e.get(JAVA_DOUBLE, SoulEvents.BorderEvent.old_size);
        double newSize = e.get(JAVA_DOUBLE, SoulEvents.BorderEvent.new_size);
        long duration = e.get(JAVA_LONG, SoulEvents.BorderEvent.duration);
        if (kind == SoulEvents.EVENT_BORDER_SIZE_CHANGE) {
            var event = new WorldBorderBoundsChangeEvent(
                    w,
                    wb,
                    duration > 0
                            ? WorldBorderBoundsChangeEvent.Type.STARTED_MOVE
                            : WorldBorderBoundsChangeEvent.Type.INSTANT_MOVE,
                    oldSize,
                    newSize,
                    duration);
            return EventStates.Fire.of(e, event, () -> {
                        e.set(JAVA_DOUBLE, SoulEvents.BorderEvent.new_size, event.getNewSize());
                        e.set(JAVA_LONG, SoulEvents.BorderEvent.duration, event.getDurationTicks());
                    })
                    .follows(JAVA_LONG, SoulEvents.BorderEvent.duration, v -> event.setDurationTicks((long) v))
                    .follows(JAVA_DOUBLE, SoulEvents.BorderEvent.new_size, v -> event.setNewSize(v));
        }
        if (kind == SoulEvents.EVENT_BORDER_SIZE_FINISH) {
            return EventStates.Fire.of(e, new WorldBorderBoundsChangeFinishEvent(w, wb, oldSize, newSize, 0));
        }
        Location from = new Location(
                w,
                e.get(JAVA_DOUBLE, SoulEvents.BorderEvent.old_x),
                0,
                e.get(JAVA_DOUBLE, SoulEvents.BorderEvent.old_z));
        Location to = new Location(
                w,
                e.get(JAVA_DOUBLE, SoulEvents.BorderEvent.new_x),
                0,
                e.get(JAVA_DOUBLE, SoulEvents.BorderEvent.new_z));
        var event = new WorldBorderCenterChangeEvent(w, wb, from, to);
        return EventStates.Fire.of(e, event, () -> {
            e.set(
                    JAVA_DOUBLE,
                    SoulEvents.BorderEvent.new_x,
                    event.getNewCenter().getX());
            e.set(
                    JAVA_DOUBLE,
                    SoulEvents.BorderEvent.new_z,
                    event.getNewCenter().getZ());
        });
    }

    private static Events.State lightning(MemorySegment e) {
        VWorld w = Events.world(e, SoulEvents.LightningEvent.world);
        if (w == null || !Events.listens(LightningStrikeEvent.class)) {
            return null;
        }
        // The bolt is not in the world yet: a handle of its type and place stands for it.
        UUID id = uuid(e, SoulEvents.LightningEvent.bolt);
        Location at = new Location(
                w,
                e.get(JAVA_DOUBLE, SoulEvents.LightningEvent.pos + org.openbukkit.abi.SoulCore.Vec3.x),
                e.get(JAVA_DOUBLE, SoulEvents.LightningEvent.pos + org.openbukkit.abi.SoulCore.Vec3.y),
                e.get(JAVA_DOUBLE, SoulEvents.LightningEvent.pos + org.openbukkit.abi.SoulCore.Vec3.z));
        if (!(VEntity.pending(w, id.equals(WorldEvents.NIL) ? UUID.randomUUID() : id, EntityType.LIGHTNING_BOLT, at)
                instanceof LightningStrike bolt)) {
            return null;
        }
        var cause = switch (e.get(JAVA_INT, SoulEvents.LightningEvent.cause)) {
            case SoulEvents.LIGHTNING_CAUSE_WEATHER -> LightningStrikeEvent.Cause.WEATHER;
            case SoulEvents.LIGHTNING_CAUSE_TRIDENT -> LightningStrikeEvent.Cause.TRIDENT;
            case SoulEvents.LIGHTNING_CAUSE_COMMAND -> LightningStrikeEvent.Cause.COMMAND;
            case SoulEvents.LIGHTNING_CAUSE_TRAP -> LightningStrikeEvent.Cause.TRAP;
            case SoulEvents.LIGHTNING_CAUSE_CUSTOM -> LightningStrikeEvent.Cause.CUSTOM;
            default -> LightningStrikeEvent.Cause.UNKNOWN;
        };
        // The server adds the bolt after the event as a fresh one.
        return ((VEntity) bolt).announcedBy(EventStates.Fire.of(e, new LightningStrikeEvent(w, bolt, cause)), true);
    }

    private static Events.State raid(int kind, MemorySegment e) {
        VWorld w = Events.world(e, SoulEvents.RaidEvent.world);
        Class<? extends Event> type = switch (kind) {
            case SoulEvents.EVENT_RAID_TRIGGER -> RaidTriggerEvent.class;
            case SoulEvents.EVENT_RAID_SPAWN_WAVE -> RaidSpawnWaveEvent.class;
            case SoulEvents.EVENT_RAID_FINISH -> RaidFinishEvent.class;
            default -> RaidStopEvent.class;
        };
        if (w == null || !Events.listens(type)) {
            return null;
        }
        Raid raid = VRaid.byId(w, e.get(JAVA_INT, SoulEvents.RaidEvent.raid));
        if (raid == null) {
            return null;
        }
        List<Entity> entities = new ArrayList<>();
        int n = WorldEvents.count(e, SoulEvents.RaidEvent.entities);
        MemorySegment ids = WorldEvents.items(e, SoulEvents.RaidEvent.entities, 16);
        for (int i = 0; i < n; i++) {
            Entity en = WorldEvents.entity(w, uuid(ids, i * 16L), null);
            if (en != null) {
                entities.add(en);
            }
        }
        Event event = switch (kind) {
            case SoulEvents.EVENT_RAID_TRIGGER -> {
                Player player = Layer.server.players.get(uuid(e, SoulEvents.RaidEvent.player));
                yield player == null ? null : new RaidTriggerEvent(raid, w, player);
            }
            case SoulEvents.EVENT_RAID_SPAWN_WAVE -> {
                List<Raider> raiders = new ArrayList<>();
                entities.forEach(en -> {
                    if (en instanceof Raider r) {
                        raiders.add(r);
                    }
                });
                Raider leader = WorldEvents.entity(w, uuid(e, SoulEvents.RaidEvent.leader), null) instanceof Raider r
                        ? r
                        : null;
                yield new RaidSpawnWaveEvent(raid, w, leader, raiders);
            }
            case SoulEvents.EVENT_RAID_FINISH -> {
                List<Player> heroes = new ArrayList<>();
                entities.forEach(en -> {
                    if (en instanceof Player p) {
                        heroes.add(p);
                    }
                });
                yield new RaidFinishEvent(raid, w, heroes);
            }
            default ->
                new RaidStopEvent(
                        raid,
                        w,
                        switch (e.get(JAVA_INT, SoulEvents.RaidEvent.reason)) {
                            case SoulEvents.RAID_STOP_REASON_PEACE -> RaidStopEvent.Reason.PEACE;
                            case SoulEvents.RAID_STOP_REASON_TIMEOUT -> RaidStopEvent.Reason.TIMEOUT;
                            case SoulEvents.RAID_STOP_REASON_UNSPAWNABLE -> RaidStopEvent.Reason.UNSPAWNABLE;
                            case SoulEvents.RAID_STOP_REASON_NOT_IN_VILLAGE -> RaidStopEvent.Reason.NOT_IN_VILLAGE;
                            default -> RaidStopEvent.Reason.FINISHED;
                        });
        };
        return EventStates.Fire.of(e, event);
    }

    private static Advancement advancement(String id) {
        NamespacedKey key = NamespacedKey.fromString(id);
        return key == null ? null : Layer.server.getAdvancement(key);
    }

    private static Events.State criterion(MemorySegment e) {
        if (!Events.listens(PlayerAdvancementCriterionRevokeEvent.class)) {
            return null;
        }
        Player player = Layer.server.players.get(uuid(e, SoulEvents.AdvancementCriterionEvent.player));
        Advancement advancement = advancement(str(e, SoulEvents.AdvancementCriterionEvent.advancement));
        if (player == null || advancement == null) {
            return null;
        }
        String criterion = str(e, SoulEvents.AdvancementCriterionEvent.criterion);
        return EventStates.Fire.of(e, new PlayerAdvancementCriterionRevokeEvent(player, advancement, criterion));
    }

    private static Events.State revoke(MemorySegment e) {
        if (!Events.listens(PlayerAdvancementRevokeEvent.class)) {
            return null;
        }
        Player player = Layer.server.players.get(uuid(e, SoulEvents.AdvancementEvent.player));
        Advancement advancement = advancement(str(e, SoulEvents.AdvancementEvent.advancement));
        return player == null || advancement == null
                ? null
                : EventStates.Fire.of(e, new PlayerAdvancementRevokeEvent(player, advancement));
    }

    private static Events.State portal(int kind, MemorySegment e) {
        Class<? extends Event> type = switch (kind) {
            case SoulEvents.EVENT_ENTITY_PORTAL_ENTER -> EntityPortalEnterEvent.class;
            case SoulEvents.EVENT_ENTITY_PORTAL_READY -> EntityPortalReadyEvent.class;
            default -> EntityPortalExitEvent.class;
        };
        if (!Events.listens(type)) {
            return null;
        }
        Location from = Events.location(e, SoulEvents.PortalEvent.from);
        Location to = Events.location(e, SoulEvents.PortalEvent.to);
        VWorld w = to.getWorld() instanceof VWorld tw ? tw : WorldEvents.contextWorld();
        Entity entity = WorldEvents.entity(w, uuid(e, SoulEvents.PortalEvent.entity), null);
        if (entity == null) {
            return null;
        }
        PortalType portal = switch (e.get(JAVA_INT, SoulEvents.PortalEvent.portal)) {
            case SoulEvents.PORTAL_KIND_END -> PortalType.ENDER;
            case SoulEvents.PORTAL_KIND_END_GATEWAY -> PortalType.END_GATEWAY;
            default -> PortalType.NETHER;
        };
        if (kind == SoulEvents.EVENT_ENTITY_PORTAL_ENTER) {
            return EventStates.Fire.of(e, new EntityPortalEnterEvent(entity, to, portal));
        }
        if (kind == SoulEvents.EVENT_ENTITY_PORTAL_READY) {
            World target = portalTarget(entity.getWorld());
            return EventStates.Fire.of(e, new EntityPortalReadyEvent(entity, target, portal));
        }
        Vector velocity = entity.getVelocity();
        var event = new EntityPortalExitEvent(entity, from.getWorld() == null ? to : from, to, velocity, velocity);
        Location written = to.clone();
        return EventStates.Fire.of(e, event, () -> {
            if (event.getTo() != null && !event.getTo().equals(written)) {
                Events.writeLocation(e, SoulEvents.PortalEvent.to, event.getTo());
            }
        });
    }

    /** The world a nether portal leads to from {@code from}: the overworld or the Nether, null when that is closed. */
    private static World portalTarget(World from) {
        boolean back = from != null && from.getEnvironment() == World.Environment.NETHER;
        return Layer.server.getWorld(NamespacedKey.minecraft(back ? "overworld" : "the_nether"));
    }
}

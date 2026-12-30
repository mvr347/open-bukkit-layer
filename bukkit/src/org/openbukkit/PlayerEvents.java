// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.JAVA_INT;
import static org.openbukkit.Events.str;
import static org.openbukkit.Events.uuid;
import static org.openbukkit.Events.world;

import io.papermc.paper.event.player.PrePlayerAttackEntityEvent;
import java.lang.foreign.MemorySegment;
import java.util.Map;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import org.bukkit.GameMode;
import org.bukkit.NamespacedKey;
import org.bukkit.block.Block;
import org.bukkit.entity.Entity;
import org.bukkit.event.Event;
import org.bukkit.event.EventPriority;
import org.bukkit.event.player.PlayerAdvancementDoneEvent;
import org.bukkit.event.player.PlayerBedEnterEvent;
import org.bukkit.event.player.PlayerBedLeaveEvent;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerExpChangeEvent;
import org.bukkit.event.player.PlayerGameModeChangeEvent;
import org.bukkit.event.player.PlayerItemConsumeEvent;
import org.bukkit.event.player.PlayerItemHeldEvent;
import org.bukkit.event.player.PlayerKickEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerResourcePackStatusEvent;
import org.bukkit.event.player.PlayerSpawnChangeEvent;
import org.bukkit.event.player.PlayerStatisticIncrementEvent;
import org.bukkit.event.player.PlayerSwapHandItemsEvent;
import org.bukkit.event.player.PlayerToggleFlightEvent;
import org.bukkit.event.player.PlayerToggleSneakEvent;
import org.bukkit.event.player.PlayerToggleSprintEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.openbukkit.abi.SoulCore;
import org.openbukkit.abi.SoulEvents;

/**
 * Native player events → Bukkit events: sneaking, sprinting, flying, the held slot, eating and
 * drinking, swapping hands, kicks, statistics, resource pack answers, experience from orbs,
 * attacks, beds and respawn points, world and game mode changes, advancements.
 */
final class PlayerEvents {
    private PlayerEvents() {}

    static void kinds(Map<Class<? extends Event>, Integer> m) {
        m.put(PlayerToggleSneakEvent.class, SoulEvents.EVENT_PLAYER_TOGGLE_SNEAK);
        m.put(PlayerToggleSprintEvent.class, SoulEvents.EVENT_PLAYER_TOGGLE_SPRINT);
        m.put(PlayerToggleFlightEvent.class, SoulEvents.EVENT_PLAYER_TOGGLE_FLIGHT);
        m.put(PlayerItemHeldEvent.class, SoulEvents.EVENT_PLAYER_ITEM_HELD);
        m.put(PlayerItemConsumeEvent.class, SoulEvents.EVENT_PLAYER_ITEM_CONSUME);
        m.put(PlayerKickEvent.class, SoulEvents.EVENT_PLAYER_KICK);
        m.put(PlayerStatisticIncrementEvent.class, SoulEvents.EVENT_PLAYER_STATISTIC);
        m.put(PlayerResourcePackStatusEvent.class, SoulEvents.EVENT_PLAYER_RESOURCE_PACK);
        m.put(PlayerSwapHandItemsEvent.class, SoulEvents.EVENT_PLAYER_SWAP_HANDS);
        m.put(PlayerExpChangeEvent.class, SoulEvents.EVENT_PLAYER_EXP_CHANGE);
        m.put(PrePlayerAttackEntityEvent.class, SoulEvents.EVENT_PLAYER_ATTACK_ENTITY);
        m.put(PlayerBedEnterEvent.class, SoulEvents.EVENT_PLAYER_BED_ENTER);
        m.put(PlayerBedLeaveEvent.class, SoulEvents.EVENT_PLAYER_BED_LEAVE);
        m.put(PlayerSpawnChangeEvent.class, SoulEvents.EVENT_PLAYER_SPAWN_CHANGE);
        m.put(com.destroystokyo.paper.event.player.PlayerSetSpawnEvent.class, SoulEvents.EVENT_PLAYER_SPAWN_CHANGE);
        m.put(PlayerChangedWorldEvent.class, SoulEvents.EVENT_PLAYER_CHANGE_WORLD);
        m.put(PlayerGameModeChangeEvent.class, SoulEvents.EVENT_PLAYER_GAME_MODE_CHANGE);
        m.put(PlayerAdvancementDoneEvent.class, SoulEvents.EVENT_PLAYER_ADVANCEMENT_DONE);
        m.put(io.papermc.paper.event.player.PlayerCustomClickEvent.class, SoulEvents.EVENT_PLAYER_CUSTOM_CLICK);
    }

    private static VPlayer player(MemorySegment e, long offset) {
        return Layer.server.players.get(uuid(e, offset));
    }

    static Events.State create(int kind, MemorySegment h) {
        return switch (kind) {
            case SoulEvents.EVENT_PLAYER_TOGGLE_SNEAK,
                    SoulEvents.EVENT_PLAYER_TOGGLE_SPRINT,
                    SoulEvents.EVENT_PLAYER_TOGGLE_FLIGHT ->
                toggle(kind, h.reinterpret(SoulEvents.PlayerToggleEvent.SIZE));
            case SoulEvents.EVENT_PLAYER_ITEM_HELD -> held(h.reinterpret(SoulEvents.ItemHeldEvent.SIZE));
            case SoulEvents.EVENT_PLAYER_ITEM_CONSUME -> consume(h.reinterpret(SoulEvents.PlayerItemEvent.SIZE));
            case SoulEvents.EVENT_PLAYER_KICK ->
                kick(h.reinterpret(SoulEvents.KickEvent.SIZE), SoulEvents.hostMinor() >= 74);
            case SoulEvents.EVENT_PLAYER_STATISTIC -> statistic(h.reinterpret(SoulEvents.StatisticEvent.SIZE));
            case SoulEvents.EVENT_PLAYER_RESOURCE_PACK -> pack(h.reinterpret(SoulEvents.ResourcePackEvent.SIZE));
            case SoulEvents.EVENT_PLAYER_SWAP_HANDS -> swap(h.reinterpret(SoulEvents.SwapHandsEvent.SIZE));
            case SoulEvents.EVENT_PLAYER_EXP_CHANGE -> exp(h.reinterpret(SoulEvents.ExpChangeEvent.SIZE));
            case SoulEvents.EVENT_PLAYER_ATTACK_ENTITY -> attack(h.reinterpret(SoulEvents.InteractEntityEvent.SIZE));
            case SoulEvents.EVENT_PLAYER_BED_ENTER,
                    SoulEvents.EVENT_PLAYER_BED_LEAVE,
                    SoulEvents.EVENT_PLAYER_SPAWN_CHANGE -> bed(kind, h.reinterpret(SoulEvents.PlayerBlockEvent.SIZE));
            case SoulEvents.EVENT_PLAYER_CHANGE_WORLD -> changeWorld(h.reinterpret(SoulEvents.PlayerWorldEvent.SIZE));
            case SoulEvents.EVENT_PLAYER_GAME_MODE_CHANGE -> gameMode(h.reinterpret(SoulEvents.GameModeEvent.SIZE));
            case SoulEvents.EVENT_PLAYER_ADVANCEMENT_DONE ->
                advancement(h.reinterpret(SoulEvents.AdvancementEvent.SIZE));
            case SoulEvents.EVENT_PLAYER_CUSTOM_CLICK -> customClick(h.reinterpret(SoulEvents.CustomClickEvent.SIZE));
            case SoulEvents.EVENT_PLAYER_LAUNCH_PROJECTILE ->
                PaperEvents.aboutToLaunch(player(
                        h.reinterpret(SoulEvents.LaunchProjectileEvent.SIZE), SoulEvents.LaunchProjectileEvent.player));
            default -> null;
        };
    }

    private static Events.State toggle(int kind, MemorySegment e) {
        VPlayer p = player(e, SoulEvents.PlayerToggleEvent.player);
        boolean on = e.get(JAVA_INT, SoulEvents.PlayerToggleEvent.on) != 0;
        if (p == null) {
            return null;
        }
        Event event = switch (kind) {
            case SoulEvents.EVENT_PLAYER_TOGGLE_SNEAK ->
                Events.listens(PlayerToggleSneakEvent.class) ? new PlayerToggleSneakEvent(p, on) : null;
            case SoulEvents.EVENT_PLAYER_TOGGLE_SPRINT ->
                Events.listens(PlayerToggleSprintEvent.class) ? new PlayerToggleSprintEvent(p, on) : null;
            default -> Events.listens(PlayerToggleFlightEvent.class) ? new PlayerToggleFlightEvent(p, on) : null;
        };
        return EventStates.Fire.of(e, event);
    }

    private static Events.State held(MemorySegment e) {
        VPlayer p = player(e, SoulEvents.ItemHeldEvent.player);
        if (p == null || !Events.listens(PlayerItemHeldEvent.class)) {
            return null;
        }
        return EventStates.Fire.of(
                e,
                new PlayerItemHeldEvent(
                        p,
                        e.get(JAVA_INT, SoulEvents.ItemHeldEvent.previous),
                        e.get(JAVA_INT, SoulEvents.ItemHeldEvent.slot)));
    }

    static EquipmentSlot hand(int hand) {
        return hand == 1 ? EquipmentSlot.OFF_HAND : EquipmentSlot.HAND;
    }

    private static Events.State consume(MemorySegment e) {
        VPlayer p = player(e, SoulEvents.PlayerItemEvent.player);
        if (p == null || !Events.listens(PlayerItemConsumeEvent.class)) {
            return null;
        }
        return EventStates.Fire.of(
                e,
                new PlayerItemConsumeEvent(
                        p,
                        WorldEvents.stack(e, SoulEvents.PlayerItemEvent.item),
                        hand(e.get(JAVA_INT, SoulEvents.PlayerItemEvent.hand))));
    }

    private static PlayerKickEvent.Cause kickCause(MemorySegment e) {
        return switch (e.get(JAVA_INT, SoulEvents.KickEvent.cause)) {
            case SoulEvents.KICK_CAUSE_PLUGIN ->
                VPlayer.Kick.NOW.get() instanceof VPlayer.Kick kick ? kick.cause() : PlayerKickEvent.Cause.PLUGIN;
            case SoulEvents.KICK_CAUSE_COMMAND -> PlayerKickEvent.Cause.KICK_COMMAND;
            case SoulEvents.KICK_CAUSE_WHITELIST -> PlayerKickEvent.Cause.WHITELIST;
            case SoulEvents.KICK_CAUSE_BANNED -> PlayerKickEvent.Cause.BANNED;
            case SoulEvents.KICK_CAUSE_IP_BANNED -> PlayerKickEvent.Cause.IP_BANNED;
            case SoulEvents.KICK_CAUSE_IDLING -> PlayerKickEvent.Cause.IDLING;
            case SoulEvents.KICK_CAUSE_FLYING -> PlayerKickEvent.Cause.FLYING_PLAYER;
            case SoulEvents.KICK_CAUSE_FLYING_VEHICLE -> PlayerKickEvent.Cause.FLYING_VEHICLE;
            case SoulEvents.KICK_CAUSE_SPAM -> PlayerKickEvent.Cause.SPAM;
            // Since soulshale.events 1.91, newer than the pinned ABI.
            case 10 -> PlayerKickEvent.Cause.TIMEOUT;
            case 11 -> PlayerKickEvent.Cause.RESOURCE_PACK_REJECTION;
            case 12 -> PlayerKickEvent.Cause.DUPLICATE_LOGIN;
            case 13 -> PlayerKickEvent.Cause.INVALID_PLAYER_MOVEMENT;
            case 14 -> PlayerKickEvent.Cause.INVALID_VEHICLE_MOVEMENT;
            case 15 -> PlayerKickEvent.Cause.ILLEGAL_ACTION;
            case 16 -> PlayerKickEvent.Cause.ILLEGAL_CHARACTERS;
            case 17 -> PlayerKickEvent.Cause.CHAT_VALIDATION_FAILED;
            case 18 -> PlayerKickEvent.Cause.EXPIRED_PROFILE_PUBLIC_KEY;
            case 19 -> PlayerKickEvent.Cause.INVALID_PUBLIC_KEY_SIGNATURE;
            case 20 -> PlayerKickEvent.Cause.INVALID_COOKIE;
            case 21 -> PlayerKickEvent.Cause.INVALID_PAYLOAD;
            case 22 -> PlayerKickEvent.Cause.TOO_MANY_PENDING_CHATS;
            case 23 -> PlayerKickEvent.Cause.SELF_INTERACTION;
            case 24 -> PlayerKickEvent.Cause.INVALID_ENTITY_ATTACKED;
            default -> PlayerKickEvent.Cause.UNKNOWN;
        };
    }

    /** {@code named}: whether the server says the cause (events 1.74). */
    static Events.State kick(MemorySegment e, boolean named) {
        VPlayer p = player(e, SoulEvents.KickEvent.player);
        if (p == null) {
            return null;
        }
        // As Paper: the leave message names the player by its plain name.
        Component leave = Component.translatable(
                "multiplayer.player.left",
                net.kyori.adventure.text.format.NamedTextColor.YELLOW,
                Component.text(p.getName()));
        PlayerKickEvent.Cause cause = named ? kickCause(e) : PlayerKickEvent.Cause.PLUGIN;
        // A second login with its UUID needs the player gone.
        if (NmsMode.running()
                && cause != PlayerKickEvent.Cause.DUPLICATE_LOGIN
                && org.openbukkit.nms.Nms.kickedByConnection(p.getUniqueId())) {
            Component reason = Events.fromJson(str(e, SoulEvents.KickEvent.reason));
            return new PlacedKick(e, p, new PlayerKickEvent(p, reason, leave, cause));
        }
        if (!Events.listens(PlayerKickEvent.class)) {
            kicked(p, leave);
            return null;
        }
        Component reason = Events.fromJson(str(e, SoulEvents.KickEvent.reason));
        PlayerKickEvent event = new PlayerKickEvent(p, reason, leave, cause);
        return EventStates.Fire.of(e, event)
                .shares(Shared.message(
                        e,
                        SoulEvents.KickEvent.reason,
                        SoulEvents.KickEvent.reason_out,
                        event::reason,
                        now -> event.reason(now == null ? Component.empty() : now),
                        reason))
                .then(() -> {
                    if (!event.isCancelled()) {
                        kicked(p, event.leaveMessage());
                    }
                });
    }

    /**
     * The kick of a player a plugin placed with its own connection: Soulshale keeps the player, and
     * the connection hears of the kick ({@link org.openbukkit.nms.Nms#kicked}).
     */
    private static final class PlacedKick extends Events.State {
        private final VPlayer player;
        private final PlayerKickEvent event;

        private PlacedKick(MemorySegment e, VPlayer player, PlayerKickEvent event) {
            super(e);
            this.player = player;
            this.event = event;
            event.setCancelled(cancelled());
        }

        @Override
        void stage(EventPriority p) {
            Layer.server.pluginManager.call(event, p);
            // Monitors cannot cancel any more.
            if (p != EventPriority.MONITOR) {
                cancel(p == EventPriority.HIGHEST || event.isCancelled());
            }
        }

        @Override
        void adopt(boolean cancelled) {
            event.setCancelled(cancelled);
        }

        @Override
        void done() {
            if (!event.isCancelled()) {
                player.kickLeaveMessage = event.leaveMessage();
                player.kicked = true;
                org.openbukkit.nms.Nms.kicked(player.getUniqueId(), Texts.json(event.reason()));
            }
        }
    }

    /** As on Paper: an open menu of a kicked player closes first, so that the stack on the cursor goes to the inventory. */
    private static void kicked(VPlayer p, Component leave) {
        p.kickLeaveMessage = leave;
        p.kicked = true;
        if (p.openView != null || NmsMode.running() && NmsMode.pluginMenuView(p.getUniqueId()) != null) {
            p.closeInventory(org.bukkit.event.inventory.InventoryCloseEvent.Reason.CANT_USE);
        }
    }

    private static Events.State statistic(MemorySegment e) {
        VPlayer p = player(e, SoulEvents.StatisticEvent.player);
        if (p == null || !Events.listens(PlayerStatisticIncrementEvent.class)) {
            return null;
        }
        String name = str(e, SoulEvents.StatisticEvent.statistic);
        if (highFrequency(name)) {
            return null;
        }
        p.sharedRecords.changed();
        VStatistics.Parsed stat = VStatistics.parse(name);
        if (stat == null) {
            return null;
        }
        int previous = e.get(JAVA_INT, SoulEvents.StatisticEvent.previous);
        int value = e.get(JAVA_INT, SoulEvents.StatisticEvent.value);
        PlayerStatisticIncrementEvent event = stat.material() != null
                ? new PlayerStatisticIncrementEvent(p, stat.statistic(), previous, value, stat.material())
                : stat.entity() != null
                        ? new PlayerStatisticIncrementEvent(p, stat.statistic(), previous, value, stat.entity())
                        : new PlayerStatisticIncrementEvent(p, stat.statistic(), previous, value);
        return EventStates.Fire.of(e, event);
    }

    /**
     * The statistics Paper fires no {@code PlayerStatisticIncrementEvent} for: the distances moved
     * and the times counted every tick.
     */
    private static boolean highFrequency(String name) {
        return name.endsWith("_one_cm")
                || name.endsWith(":minecraft.play_time")
                || name.endsWith(":minecraft.total_world_time")
                || name.endsWith(":minecraft.time_since_death")
                || name.endsWith(":minecraft.time_since_rest")
                || name.endsWith(":minecraft.sneak_time");
    }

    /** The callback {@code sendResourcePacks} gave for the pack, as Paper: until a final status. */
    static void packCallback(VPlayer p, UUID id, PlayerResourcePackStatusEvent.Status status) {
        var adventure = net.kyori.adventure.resource.ResourcePackStatus.valueOf(status.name());
        var callback = adventure.intermediate() ? p.packCallbacks.get(id) : p.packCallbacks.remove(id);
        if (callback == null) {
            return;
        }
        try {
            callback.packEventReceived(id, adventure, p);
        } catch (RuntimeException ex) {
            org.bukkit.Bukkit.getLogger().log(java.util.logging.Level.SEVERE, "A resource pack callback failed", ex);
        }
    }

    private static Events.State pack(MemorySegment e) {
        VPlayer p = player(e, SoulEvents.ResourcePackEvent.player);
        if (p == null) {
            return null;
        }
        PlayerResourcePackStatusEvent.Status status = switch (e.get(JAVA_INT, SoulEvents.ResourcePackEvent.status)) {
            case SoulEvents.RESOURCE_PACK_STATUS_SUCCESSFULLY_LOADED ->
                PlayerResourcePackStatusEvent.Status.SUCCESSFULLY_LOADED;
            case SoulEvents.RESOURCE_PACK_STATUS_DECLINED -> PlayerResourcePackStatusEvent.Status.DECLINED;
            case SoulEvents.RESOURCE_PACK_STATUS_FAILED_DOWNLOAD ->
                PlayerResourcePackStatusEvent.Status.FAILED_DOWNLOAD;
            case SoulEvents.RESOURCE_PACK_STATUS_ACCEPTED -> PlayerResourcePackStatusEvent.Status.ACCEPTED;
            case SoulEvents.RESOURCE_PACK_STATUS_DOWNLOADED -> PlayerResourcePackStatusEvent.Status.DOWNLOADED;
            case SoulEvents.RESOURCE_PACK_STATUS_INVALID_URL -> PlayerResourcePackStatusEvent.Status.INVALID_URL;
            case SoulEvents.RESOURCE_PACK_STATUS_FAILED_RELOAD -> PlayerResourcePackStatusEvent.Status.FAILED_RELOAD;
            default -> PlayerResourcePackStatusEvent.Status.DISCARDED;
        };
        p.resourcePackStatus = status;
        UUID id = uuid(e, SoulEvents.ResourcePackEvent.pack);
        packCallback(p, id, status);
        if (!Events.listens(PlayerResourcePackStatusEvent.class)) {
            return null;
        }
        return EventStates.Fire.of(e, new PlayerResourcePackStatusEvent(p, id, status));
    }

    private static Events.State swap(MemorySegment e) {
        VPlayer p = player(e, SoulEvents.SwapHandsEvent.player);
        if (p == null || !Events.listens(PlayerSwapHandItemsEvent.class)) {
            return null;
        }
        // The event carries the items each hand gets.
        return EventStates.Fire.of(
                e,
                new PlayerSwapHandItemsEvent(
                        p,
                        WorldEvents.stack(e, SoulEvents.SwapHandsEvent.off_hand),
                        WorldEvents.stack(e, SoulEvents.SwapHandsEvent.main_hand)));
    }

    private static Events.State exp(MemorySegment e) {
        VPlayer p = player(e, SoulEvents.ExpChangeEvent.player);
        if (p == null || !Events.listens(PlayerExpChangeEvent.class)) {
            return null;
        }
        Entity orb = WorldEvents.entity((VWorld) p.getWorld(), uuid(e, SoulEvents.ExpChangeEvent.orb), null);
        PlayerExpChangeEvent event =
                new PlayerExpChangeEvent(p, orb, e.get(JAVA_INT, SoulEvents.ExpChangeEvent.amount));
        return EventStates.Fire.of(e, event, () -> e.set(JAVA_INT, SoulEvents.ExpChangeEvent.amount, event.getAmount()))
                .follows(JAVA_INT, SoulEvents.ExpChangeEvent.amount, v -> event.setAmount((int) v));
    }

    private static Events.State attack(MemorySegment e) {
        VPlayer p = player(e, SoulEvents.InteractEntityEvent.player);
        if (p == null || !Events.listens(PrePlayerAttackEntityEvent.class)) {
            return null;
        }
        Entity target = WorldEvents.entity((VWorld) p.getWorld(), uuid(e, SoulEvents.InteractEntityEvent.entity), null);
        if (target == null) {
            return null;
        }
        boolean willAttack = e.get(JAVA_INT, SoulEvents.InteractEntityEvent.will_attack) != 0;
        EventStates.Fire fire = EventStates.Fire.of(e, new PrePlayerAttackEntityEvent(p, target, willAttack));
        // Without an attack the event is cancelled from the start; the frame or interaction still takes the hit.
        return willAttack ? fire : fire.cancelsNothing();
    }

    private static Events.State bed(int kind, MemorySegment e) {
        VPlayer p = player(e, SoulEvents.PlayerBlockEvent.player);
        VWorld w = world(e, SoulEvents.PlayerBlockEvent.world);
        if (p == null || w == null) {
            return null;
        }
        if (kind == SoulEvents.EVENT_PLAYER_SPAWN_CHANGE) {
            return SpawnPointEvents.create(e, p, w);
        }
        Block bed = WorldEvents.block(w, WorldEvents.pos(e, SoulEvents.PlayerBlockEvent.pos));
        Event event = switch (kind) {
            case SoulEvents.EVENT_PLAYER_BED_ENTER ->
                Events.listens(PlayerBedEnterEvent.class)
                        ? new PlayerBedEnterEvent(p, bed, PlayerBedEnterEvent.BedEnterResult.OK, new BedAction())
                        : null;
            case SoulEvents.EVENT_PLAYER_BED_LEAVE ->
                Events.listens(PlayerBedLeaveEvent.class) ? new PlayerBedLeaveEvent(p, bed, true) : null;
            default -> null;
        };
        return EventStates.Fire.of(e, event);
    }

    private static Events.State changeWorld(MemorySegment e) {
        VPlayer p = player(e, SoulEvents.PlayerWorldEvent.player);
        VWorld from = world(e, SoulEvents.PlayerWorldEvent.from);
        if (p == null || from == null || !Events.listens(PlayerChangedWorldEvent.class)) {
            return null;
        }
        return EventStates.Fire.of(e, new PlayerChangedWorldEvent(p, from));
    }

    static GameMode gameMode(int id) {
        return switch (id) {
            case 1 -> GameMode.CREATIVE;
            case 2 -> GameMode.ADVENTURE;
            case 3 -> GameMode.SPECTATOR;
            default -> GameMode.SURVIVAL;
        };
    }

    /** The cause of the change event while a plugin's call changes a player's game mode; null outside one. */
    static final ThreadLocal<PlayerGameModeChangeEvent.Cause> GAME_MODE_CAUSE = new ThreadLocal<>();

    private static Events.State gameMode(MemorySegment e) {
        VPlayer p = player(e, SoulEvents.GameModeEvent.player);
        if (p == null || !Events.listens(PlayerGameModeChangeEvent.class)) {
            return null;
        }
        // Changes the server makes itself come from commands (the native event has no cause).
        var given = GAME_MODE_CAUSE.get();
        var cause = given != null ? given : PlayerGameModeChangeEvent.Cause.COMMAND;
        return EventStates.Fire.of(
                e,
                new PlayerGameModeChangeEvent(p, gameMode(e.get(JAVA_INT, SoulEvents.GameModeEvent.to)), cause, null));
    }

    private static Events.State advancement(MemorySegment e) {
        VPlayer p = player(e, SoulEvents.AdvancementEvent.player);
        NamespacedKey key = NamespacedKey.fromString(str(e, SoulEvents.AdvancementEvent.advancement));
        if (p == null
                || key == null
                || !Events.listens(PlayerAdvancementDoneEvent.class)
                || !VAdvancements.available()) {
            return null;
        }
        p.sharedRecords.changed();
        var a = VAdvancements.get(key);
        if (a == null) {
            return null;
        }
        if (!NativeProps.hasEvents18()) {
            return EventStates.Fire.of(e, new PlayerAdvancementDoneEvent(p, a));
        }
        // The chat announcement (none when the advancement does not announce): plugins may change or remove it.
        String json = str(e, SoulEvents.AdvancementEvent.message);
        Component message = json.isEmpty() ? null : Events.fromJson(json);
        var event = new PlayerAdvancementDoneEvent(p, a, message);
        return EventStates.Fire.of(e, event)
                .shares(Shared.message(
                        e,
                        SoulEvents.AdvancementEvent.message,
                        SoulEvents.AdvancementEvent.message_out,
                        event::message,
                        event::message,
                        message));
    }

    /** A dialog's custom action: a callback of the layer's, or {@code PlayerCustomClickEvent}. */
    private static Events.State customClick(MemorySegment e) {
        VPlayer p = player(e, SoulEvents.CustomClickEvent.player);
        String id = str(e, SoulEvents.CustomClickEvent.id);
        String payload = str(e, SoulEvents.CustomClickEvent.payload);
        if (p == null
                || VDialogs.runCallback(id, payload, p)
                || !Events.listens(io.papermc.paper.event.player.PlayerCustomClickEvent.class)) {
            return null;
        }
        net.kyori.adventure.key.Key key = net.kyori.adventure.key.Key.key(id);
        return EventStates.Fire.of(
                e,
                new io.papermc.paper.event.player.PaperPlayerCustomClickEvent(
                        key,
                        VGameConnection.of(p),
                        payload.isEmpty() ? null : net.kyori.adventure.nbt.api.BinaryTagHolder.binaryTagHolder(payload),
                        VDialogs.response(payload)));
    }

    /** The action of a player who falls asleep: the server fires the event only when sleeping is allowed. */
    record BedAction() implements io.papermc.paper.block.bed.BedEnterAction {
        @Override
        public io.papermc.paper.block.bed.BedRuleResult canSleep() {
            return io.papermc.paper.block.bed.BedRuleResult.ALLOWED;
        }

        @Override
        public io.papermc.paper.block.bed.BedRuleResult canSetSpawn() {
            return io.papermc.paper.block.bed.BedRuleResult.ALLOWED;
        }

        @Override
        public io.papermc.paper.block.bed.BedEnterProblem problem() {
            return null;
        }

        @Override
        public Component errorMessage() {
            return null;
        }
    }

    /** Why the player left; older servers do not say it. */
    static PlayerQuitEvent.QuitReason quitReason(MemorySegment e) {
        if (e.get(JAVA_INT, SoulCore.EventHeader.size) <= SoulEvents.PlayerJoinEvent.reason) {
            return PlayerQuitEvent.QuitReason.DISCONNECTED;
        }
        return quitReason(e.get(JAVA_INT, SoulEvents.PlayerJoinEvent.reason));
    }

    /** The server's reason of a leave; one that a newer server added is a plain disconnect. */
    static PlayerQuitEvent.QuitReason quitReason(int reason) {
        return switch (reason) {
            case SoulEvents.LEAVE_REASON_KICKED -> PlayerQuitEvent.QuitReason.KICKED;
            case SoulEvents.LEAVE_REASON_TIMED_OUT -> PlayerQuitEvent.QuitReason.TIMED_OUT;
            case SoulEvents.LEAVE_REASON_ERRONEOUS_STATE -> PlayerQuitEvent.QuitReason.ERRONEOUS_STATE;
            default -> PlayerQuitEvent.QuitReason.DISCONNECTED;
        };
    }
}

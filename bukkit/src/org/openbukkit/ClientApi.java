// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_BYTE;
import static java.lang.foreign.ValueLayout.JAVA_DOUBLE;
import static java.lang.foreign.ValueLayout.JAVA_FLOAT;
import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;

import java.lang.foreign.MemorySegment;
import java.lang.ref.Cleaner;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import org.bukkit.Location;
import org.openbukkit.abi.SoulClient;
import org.openbukkit.abi.SoulCore;
import org.openbukkit.jvm.Native;

/**
 * What single players see through {@code soulshale.client}: boss bars, scoreboards, borders,
 * animations and the other views the host keeps per viewer and sends again when a client lost
 * them (a world change, a respawn, a reconfiguration). Without the interface ({@link #on} false)
 * the callers write Vanilla's packets themselves.
 */
final class ClientApi {
    private ClientApi() {}

    /** Releases host handles of bars and boards nobody references any more. */
    static final Cleaner CLEANER = Cleaner.create();

    /**
     * The JVM option {@code -Dopenbukkit.client-views=packets} keeps the layer's own packets even on
     * servers with {@code soulshale.client} (to compare both paths, or to work around a host).
     */
    private static final boolean PACKETS_ONLY = "packets".equals(System.getProperty("openbukkit.client-views"));

    /** Whether the server keeps client views ({@code soulshale.client}). */
    static boolean on() {
        return !PACKETS_ONLY && SoulClient.available();
    }

    /**
     * The outcome of a call: true when done, false when the player (or the one viewer named) is
     * offline; a refused argument throws {@link IllegalArgumentException}, anything else
     * {@link IllegalStateException}.
     */
    static boolean ok(int status) {
        if (status == SoulCore.STATUS_OK) {
            return true;
        }
        if (status == SoulCore.STATUS_NOT_FOUND) {
            return false;
        }
        if (status == SoulCore.STATUS_INVALID_ARGUMENT) {
            throw new IllegalArgumentException(Native.lastError());
        }
        throw new IllegalStateException("soulshale.client: " + Native.lastError());
    }

    /** A record of {@code size} bytes with its size field at {@code sizeField}. */
    private static MemorySegment record(Native.Scratch s, long size, long sizeField) {
        // Zeroed: scratch memory keeps what earlier calls wrote, and a field a caller leaves
        // out (flags) must not take that.
        MemorySegment r = s.alloc(size).fill((byte) 0);
        r.set(JAVA_INT, sizeField, (int) size);
        return r;
    }

    private static void text(Native.Scratch s, MemorySegment rec, long offset, Component c) {
        MemorySegment.copy(EntityApi.json(s, Texts.json(c)), 0, rec, offset, SoulCore.Text.SIZE);
    }

    private static void str(Native.Scratch s, MemorySegment rec, long offset, String value) {
        MemorySegment.copy(s.str(value), 0, rec, offset, SoulCore.Str.SIZE);
    }

    /** An {@code Items<Uuid>} of players. */
    static MemorySegment viewers(Native.Scratch s, Collection<UUID> players) {
        MemorySegment data = s.alloc(Math.max(1, players.size()) * SoulCore.Uuid.SIZE);
        int i = 0;
        for (UUID p : players) {
            MemorySegment.copy(s.uuid(p), 0, data, i * SoulCore.Uuid.SIZE, SoulCore.Uuid.SIZE);
            i++;
        }
        return s.items(data, i);
    }

    /** An {@code Items<Str>}. */
    private static MemorySegment strings(Native.Scratch s, Collection<String> values) {
        MemorySegment data = s.alloc(Math.max(1, values.size()) * SoulCore.Str.SIZE);
        int i = 0;
        for (String v : values) {
            MemorySegment.copy(s.str(v), 0, data, i * SoulCore.Str.SIZE, SoulCore.Str.SIZE);
            i++;
        }
        return s.items(data, i);
    }

    /** A {@code Bytes}. */
    static MemorySegment bytes(Native.Scratch s, byte[] value) {
        MemorySegment data = s.alloc(Math.max(1, value.length));
        MemorySegment.copy(value, 0, data, JAVA_BYTE, 0, value.length);
        MemorySegment b = s.alloc(SoulCore.Bytes.SIZE);
        b.set(ADDRESS, SoulCore.Bytes.ptr, data);
        b.set(JAVA_LONG, SoulCore.Bytes.len, value.length);
        return b;
    }

    // ----- Boss bars

    private static MemorySegment barSpec(Native.Scratch s, VBossBars.Look look) {
        MemorySegment spec = record(s, SoulClient.BarSpec.SIZE, SoulClient.BarSpec.size);
        text(s, spec, SoulClient.BarSpec.name, look.name());
        spec.set(JAVA_FLOAT, SoulClient.BarSpec.progress, look.progress());
        spec.set(JAVA_INT, SoulClient.BarSpec.color, look.color());
        spec.set(JAVA_INT, SoulClient.BarSpec.style, look.overlay());
        spec.set(JAVA_INT, SoulClient.BarSpec.flags, look.flags());
        return spec;
    }

    /** A boss bar shown to nobody yet; released when {@code owner} is gone. */
    static long barCreate(Object owner, VBossBars.Look look) {
        var s = Native.scratch();
        MemorySegment out = s.alloc(Long.BYTES);
        ok(SoulClient.bar_create(Native.plugin, barSpec(s, look), out));
        long handle = out.get(JAVA_LONG, 0);
        CLEANER.register(owner, () -> SoulClient.bar_release(Native.plugin, handle));
        return handle;
    }

    static void barSet(long bar, VBossBars.Look look) {
        var s = Native.scratch();
        ok(SoulClient.bar_set(Native.plugin, bar, barSpec(s, look)));
    }

    static void barShow(long bar, Collection<UUID> players, boolean shown) {
        if (players.isEmpty()) {
            return;
        }
        var s = Native.scratch();
        ok(SoulClient.bar_show(Native.plugin, bar, viewers(s, players), shown ? 1 : 0));
    }

    // ----- Scoreboards

    /** A board shown to nobody yet; released when {@code owner} is gone. */
    static long boardCreate(Object owner) {
        var s = Native.scratch();
        MemorySegment out = s.alloc(Long.BYTES);
        ok(SoulClient.board_create(Native.plugin, out));
        long handle = out.get(JAVA_LONG, 0);
        CLEANER.register(owner, () -> SoulClient.board_release(Native.plugin, handle));
        return handle;
    }

    /** A number format as {@code soulshale.scoreboard} passes it: kind and JSON value. */
    record Format(int kind, Component value) {}

    static void boardObjective(long board, String name, Component display, boolean hearts, Format format) {
        var s = Native.scratch();
        MemorySegment spec = record(s, SoulClient.ObjectiveSpec.SIZE, SoulClient.ObjectiveSpec.size);
        str(s, spec, SoulClient.ObjectiveSpec.name, name);
        text(s, spec, SoulClient.ObjectiveSpec.display, display);
        spec.set(
                JAVA_INT,
                SoulClient.ObjectiveSpec.render_type,
                hearts
                        ? org.openbukkit.abi.SoulScoreboard.RENDER_TYPE_HEARTS
                        : org.openbukkit.abi.SoulScoreboard.RENDER_TYPE_INTEGER);
        spec.set(JAVA_INT, SoulClient.ObjectiveSpec.number_format, format.kind());
        text(s, spec, SoulClient.ObjectiveSpec.format_value, format.value());
        ok(SoulClient.board_objective(Native.plugin, board, spec));
    }

    static void boardObjectiveRemove(long board, String name) {
        var s = Native.scratch();
        ok(SoulClient.board_objective_remove(Native.plugin, board, s.str(name)));
    }

    static void boardDisplay(long board, int slot, String objective) {
        var s = Native.scratch();
        ok(SoulClient.board_display(Native.plugin, board, slot, s.str(objective)));
    }

    static void boardScore(long board, String objective, String holder, int value, Component display, Format format) {
        var s = Native.scratch();
        MemorySegment spec = record(s, SoulClient.ScoreSpec.SIZE, SoulClient.ScoreSpec.size);
        spec.set(JAVA_INT, SoulClient.ScoreSpec.value, value);
        if (display == null) {
            MemorySegment.copy(
                    s.text("", SoulCore.TEXT_FORMAT_PLAIN), 0, spec, SoulClient.ScoreSpec.display, SoulCore.Text.SIZE);
        } else {
            text(s, spec, SoulClient.ScoreSpec.display, display);
        }
        spec.set(JAVA_INT, SoulClient.ScoreSpec.number_format, format.kind());
        text(s, spec, SoulClient.ScoreSpec.format_value, format.value());
        ok(SoulClient.board_score(Native.plugin, board, s.str(objective), s.str(holder), spec));
    }

    /** Resets a holder's score; an empty objective: in every objective. */
    static void boardScoreReset(long board, String objective, String holder) {
        var s = Native.scratch();
        ok(SoulClient.board_score_reset(Native.plugin, board, s.str(objective), s.str(holder)));
    }

    /** A team's state as {@code TeamSpec} takes it (the options in their {@code /team modify} forms). */
    record Team(
            String name,
            Component display,
            Component prefix,
            Component suffix,
            String color,
            boolean friendlyFire,
            boolean seeInvisibles,
            String nametag,
            String deathMessages,
            String collision) {}

    static void boardTeam(long board, Team t) {
        var s = Native.scratch();
        MemorySegment spec = record(s, SoulClient.TeamSpec.SIZE, SoulClient.TeamSpec.size);
        str(s, spec, SoulClient.TeamSpec.name, t.name());
        text(s, spec, SoulClient.TeamSpec.display, t.display());
        text(s, spec, SoulClient.TeamSpec.prefix, t.prefix());
        text(s, spec, SoulClient.TeamSpec.suffix, t.suffix());
        str(s, spec, SoulClient.TeamSpec.color, t.color());
        spec.set(
                JAVA_INT,
                SoulClient.TeamSpec.flags,
                (t.friendlyFire() ? SoulClient.TEAM_FLAG_FRIENDLY_FIRE : 0)
                        | (t.seeInvisibles() ? SoulClient.TEAM_FLAG_SEE_FRIENDLY_INVISIBLES : 0));
        str(s, spec, SoulClient.TeamSpec.nametag_visibility, t.nametag());
        str(s, spec, SoulClient.TeamSpec.death_message_visibility, t.deathMessages());
        str(s, spec, SoulClient.TeamSpec.collision_rule, t.collision());
        ok(SoulClient.board_team(Native.plugin, board, spec));
    }

    static void boardTeamRemove(long board, String name) {
        var s = Native.scratch();
        ok(SoulClient.board_team_remove(Native.plugin, board, s.str(name)));
    }

    static void boardTeamMembers(long board, String team, Collection<String> holders, boolean add) {
        if (holders.isEmpty()) {
            return;
        }
        var s = Native.scratch();
        ok(SoulClient.board_team_members(Native.plugin, board, s.str(team), strings(s, holders), add ? 1 : 0));
    }

    /** Shows a board to a player; 0 the main scoreboard. */
    static void boardShow(UUID player, long board) {
        var s = Native.scratch();
        ok(SoulClient.board_show(Native.plugin, s.uuid(player), board));
    }

    // ----- Borders

    /** A player's own border; null: its world's again. */
    static void setBorder(
            UUID player, double[] centerSizeTarget, long lerpTicks, int warningBlocks, int warningSeconds) {
        var s = Native.scratch();
        MemorySegment spec = MemorySegment.NULL;
        if (centerSizeTarget != null) {
            spec = record(s, SoulClient.ClientBorder.SIZE, SoulClient.ClientBorder.size);
            spec.set(JAVA_DOUBLE, SoulClient.ClientBorder.center_x, centerSizeTarget[0]);
            spec.set(JAVA_DOUBLE, SoulClient.ClientBorder.center_z, centerSizeTarget[1]);
            spec.set(JAVA_DOUBLE, SoulClient.ClientBorder.diameter, centerSizeTarget[2]);
            spec.set(JAVA_DOUBLE, SoulClient.ClientBorder.target, centerSizeTarget[3]);
            spec.set(JAVA_LONG, SoulClient.ClientBorder.lerp_ticks, lerpTicks);
            spec.set(JAVA_INT, SoulClient.ClientBorder.warning_blocks, warningBlocks);
            spec.set(JAVA_INT, SoulClient.ClientBorder.warning_time, warningSeconds);
        }
        ok(SoulClient.set_border(Native.plugin, s.uuid(player), spec));
    }

    // ----- One-shots

    /** An animation of an entity ({@code animate}). */
    record Animation(int kind, int target, int amount, float yaw, int data) {
        static Animation swing(boolean main) {
            return new Animation(
                    main ? SoulClient.ANIMATION_SWING_MAIN_HAND : SoulClient.ANIMATION_SWING_OFF_HAND, 0, 0, 0, 0);
        }

        static Animation hurt(float yaw) {
            return new Animation(SoulClient.ANIMATION_HURT, 0, 0, yaw, 0);
        }

        static Animation pickup(int item, int amount) {
            return new Animation(SoulClient.ANIMATION_PICKUP, item, amount, 0, 0);
        }

        static Animation event(int event) {
            return new Animation(SoulClient.ANIMATION_ENTITY_EVENT, 0, 0, 0, event & 0xFF);
        }

        /** Vanilla's packet of the animation, for servers without {@code soulshale.client}. */
        ClientPackets.Packet packet(int entity) {
            if (kind == SoulClient.ANIMATION_HURT) {
                return ClientPackets.of(
                        "minecraft:hurt_animation",
                        new ClientPackets.Buf().varInt(entity).f32(yaw));
            }
            if (kind == SoulClient.ANIMATION_PICKUP) {
                return ClientPackets.of(
                        "minecraft:take_item_entity",
                        new ClientPackets.Buf().varInt(target).varInt(entity).varInt(amount));
            }
            if (kind == SoulClient.ANIMATION_ENTITY_EVENT) {
                return ClientPackets.of(
                        "minecraft:entity_event",
                        new ClientPackets.Buf().i32(entity).u8(data));
            }
            int action = kind == SoulClient.ANIMATION_SWING_OFF_HAND ? 3 : 0;
            return ClientPackets.of(
                    "minecraft:animate", new ClientPackets.Buf().varInt(entity).u8(action));
        }
    }

    /** An animation of the entity with network id {@code entity} for players. */
    static void animate(int entity, Animation a, Collection<UUID> players) {
        if (players.isEmpty()) {
            return;
        }
        if (!on()) {
            ClientPackets.Packet p = a.packet(entity);
            for (UUID v : players) {
                ClientPackets.send(v, p);
            }
            return;
        }
        var s = Native.scratch();
        MemorySegment spec = record(s, SoulClient.AnimationSpec.SIZE, SoulClient.AnimationSpec.size);
        spec.set(JAVA_INT, SoulClient.AnimationSpec.kind, a.kind());
        spec.set(JAVA_INT, SoulClient.AnimationSpec.target, a.target());
        spec.set(JAVA_INT, SoulClient.AnimationSpec.amount, a.amount());
        spec.set(JAVA_FLOAT, SoulClient.AnimationSpec.yaw, a.yaw());
        spec.set(JAVA_INT, SoulClient.AnimationSpec.data, a.data());
        ok(SoulClient.animate(Native.plugin, entity, spec, viewers(s, players)));
    }

    static void blockDamage(UUID player, Location at, int source, int stage) {
        // Keys and world handles first: looking them up may use this thread's scratch memory.
        long world = Api.handle(((VWorld) at.getWorld()).id);
        var s = Native.scratch();
        ok(SoulClient.block_damage(
                Native.plugin,
                s.world(world),
                s.pos(at.getBlockX(), at.getBlockY(), at.getBlockZ()),
                source,
                stage,
                viewers(s, List.of(player))));
    }

    /** A level event for players; none: the world's players within 64 blocks. */
    static void levelEvent(Location at, int event, int data, Collection<UUID> players) {
        long world = Api.handle(((VWorld) at.getWorld()).id);
        var s = Native.scratch();
        MemorySegment spec = record(s, SoulClient.LevelEventSpec.SIZE, SoulClient.LevelEventSpec.size);
        MemorySegment.copy(
                s.pos(at.getBlockX(), at.getBlockY(), at.getBlockZ()),
                0,
                spec,
                SoulClient.LevelEventSpec.pos,
                SoulCore.BlockPos.SIZE);
        spec.set(JAVA_INT, SoulClient.LevelEventSpec.event, event);
        spec.set(JAVA_INT, SoulClient.LevelEventSpec.data, data);
        ok(SoulClient.level_event(Native.plugin, s.world(world), spec, viewers(s, players)));
    }

    static void showHealth(UUID player, float health, int food, float saturation) {
        var s = Native.scratch();
        ok(SoulClient.show_health(Native.plugin, s.uuid(player), health, food, saturation));
    }

    static void showExperience(UUID player, float progress, int level, int total) {
        var s = Native.scratch();
        ok(SoulClient.show_experience(Native.plugin, s.uuid(player), progress, level, total));
    }

    static void showEffect(UUID player, int entity, String effect, int amplifier, int duration, int flags) {
        int key = Api.key(effect);
        var s = Native.scratch();
        MemorySegment spec = record(s, SoulClient.ShownEffect.SIZE, SoulClient.ShownEffect.size);
        spec.set(JAVA_INT, SoulClient.ShownEffect.effect, key);
        spec.set(JAVA_INT, SoulClient.ShownEffect.amplifier, amplifier);
        spec.set(JAVA_INT, SoulClient.ShownEffect.duration, duration);
        spec.set(JAVA_INT, SoulClient.ShownEffect.flags, flags);
        ok(SoulClient.show_effect(Native.plugin, s.uuid(player), entity, spec));
    }

    static void hideEffect(UUID player, int entity, String effect) {
        int key = Api.key(effect);
        var s = Native.scratch();
        ok(SoulClient.hide_effect(Native.plugin, s.uuid(player), entity, key));
    }

    static void clearTitle(UUID player, boolean reset) {
        var s = Native.scratch();
        ok(SoulClient.clear_title(Native.plugin, s.uuid(player), reset ? 1 : 0));
    }

    static void showScreen(UUID player, int screen) {
        var s = Native.scratch();
        ok(SoulClient.show_screen(Native.plugin, s.uuid(player), screen));
    }

    /** Turns a player's view to a point or (entity id 0 or more) an entity. */
    static void lookAt(UUID player, int anchor, double x, double y, double z, int entity, int entityAnchor) {
        var s = Native.scratch();
        MemorySegment spec = record(s, SoulClient.LookSpec.SIZE, SoulClient.LookSpec.size);
        spec.set(JAVA_INT, SoulClient.LookSpec.flags, entity >= 0 ? SoulClient.LOOK_FLAG_AT_ENTITY : 0);
        spec.set(JAVA_INT, SoulClient.LookSpec.anchor, anchor);
        MemorySegment.copy(s.vec3(x, y, z), 0, spec, SoulClient.LookSpec.pos, SoulCore.Vec3.SIZE);
        spec.set(JAVA_INT, SoulClient.LookSpec.entity, Math.max(0, entity));
        spec.set(JAVA_INT, SoulClient.LookSpec.entity_anchor, entityAnchor);
        ok(SoulClient.look_at(Native.plugin, s.uuid(player), spec));
    }

    static void showOpLevel(UUID player, int level) {
        var s = Native.scratch();
        ok(SoulClient.show_op_level(Native.plugin, s.uuid(player), level));
    }

    static void showBlockEntity(UUID player, Location at, String kind, byte[] namedNbt) {
        int key = Api.key(kind);
        var s = Native.scratch();
        ok(SoulClient.show_block_entity(
                Native.plugin,
                s.uuid(player),
                s.pos(at.getBlockX(), at.getBlockY(), at.getBlockZ()),
                key,
                bytes(s, namedNbt)));
    }

    /** The colours of an area of a map for a player (no cursors). */
    static void mapColors(
            UUID player, int map, int scale, boolean locked, int x, int z, int width, int height, byte[] colors) {
        var s = Native.scratch();
        MemorySegment spec = record(s, SoulClient.MapUpdate.SIZE, SoulClient.MapUpdate.size);
        spec.set(
                JAVA_INT,
                SoulClient.MapUpdate.flags,
                SoulClient.MAP_UPDATE_FLAG_COLORS | (locked ? SoulClient.MAP_UPDATE_FLAG_LOCKED : 0));
        spec.set(JAVA_INT, SoulClient.MapUpdate.scale, scale);
        spec.set(JAVA_INT, SoulClient.MapUpdate.x, x);
        spec.set(JAVA_INT, SoulClient.MapUpdate.z, z);
        spec.set(JAVA_INT, SoulClient.MapUpdate.width, width);
        spec.set(JAVA_INT, SoulClient.MapUpdate.height, height);
        MemorySegment data = s.alloc(Math.max(1, colors.length));
        MemorySegment.copy(colors, 0, data, JAVA_BYTE, 0, colors.length);
        MemorySegment.copy(s.items(data, colors.length), 0, spec, SoulClient.MapUpdate.colors, SoulCore.Items.SIZE);
        MemorySegment.copy(s.items(data, 0), 0, spec, SoulClient.MapUpdate.cursors, SoulCore.Items.SIZE);
        ok(SoulClient.map_update(Native.plugin, map, spec, viewers(s, List.of(player))));
    }

    static void storeCookie(UUID player, String key, byte[] value) {
        var s = Native.scratch();
        ok(SoulClient.store_cookie(Native.plugin, s.uuid(player), s.str(key), bytes(s, value)));
    }

    /** A link of the pause menu: a known kind ({@code server_link}) or a label. */
    record Link(int kind, Component label, String url) {}

    static void serverLinks(UUID player, List<Link> links) {
        var s = Native.scratch();
        MemorySegment data = s.alloc(Math.max(1, links.size()) * SoulClient.ServerLink.SIZE);
        for (int i = 0; i < links.size(); i++) {
            Link l = links.get(i);
            long at = i * SoulClient.ServerLink.SIZE;
            data.set(JAVA_INT, at + SoulClient.ServerLink.kind, l.kind());
            MemorySegment.copy(
                    EntityApi.json(s, Texts.json(l.label() == null ? Component.empty() : l.label())),
                    0,
                    data,
                    at + SoulClient.ServerLink.label,
                    SoulCore.Text.SIZE);
            MemorySegment.copy(s.str(l.url()), 0, data, at + SoulClient.ServerLink.url, SoulCore.Str.SIZE);
        }
        ok(SoulClient.server_links(Native.plugin, s.uuid(player), s.items(data, links.size())));
    }

    static void chatCompletions(UUID player, int action, Collection<String> entries) {
        var s = Native.scratch();
        ok(SoulClient.chat_completions(Native.plugin, s.uuid(player), action, strings(s, entries)));
    }

    static boolean tabListed(UUID viewer, UUID player, boolean listed) {
        var s = Native.scratch();
        return ok(SoulClient.tab_listed(Native.plugin, s.uuid(viewer), s.uuid(player), listed ? 1 : 0));
    }
}

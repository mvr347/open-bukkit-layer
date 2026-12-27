// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_DOUBLE;
import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;
import static org.openbukkit.Events.uuid;
import static org.openbukkit.Events.world;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.lang.foreign.MemorySegment;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import net.kyori.adventure.text.Component;
import org.bukkit.Material;
import org.bukkit.Tag;
import org.bukkit.TreeType;
import org.bukkit.block.Block;
import org.bukkit.block.BlockState;
import org.bukkit.block.sign.Side;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.block.BlockDispenseEvent;
import org.bukkit.event.block.BlockFadeEvent;
import org.bukkit.event.block.BlockFertilizeEvent;
import org.bukkit.event.block.BlockFormEvent;
import org.bukkit.event.block.BlockGrowEvent;
import org.bukkit.event.block.BlockSpreadEvent;
import org.bukkit.event.block.LeavesDecayEvent;
import org.bukkit.event.block.SignChangeEvent;
import org.bukkit.event.world.StructureGrowEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.util.Vector;
import org.openbukkit.abi.SoulCore;
import org.openbukkit.abi.SoulEvents;

/**
 * Native block events → Bukkit events: growing, forming, spreading, fading, leaves decaying,
 * bone meal, trees and huge mushrooms growing, sign texts and dispensers.
 */
final class BlockEvents {
    private BlockEvents() {}

    static void kinds(Map<Class<? extends Event>, Integer> m) {
        m.put(BlockGrowEvent.class, SoulEvents.EVENT_BLOCK_GROW);
        m.put(BlockFormEvent.class, SoulEvents.EVENT_BLOCK_FORM);
        m.put(BlockSpreadEvent.class, SoulEvents.EVENT_BLOCK_SPREAD);
        m.put(BlockFadeEvent.class, SoulEvents.EVENT_BLOCK_FADE);
        m.put(LeavesDecayEvent.class, SoulEvents.EVENT_LEAVES_DECAY);
        // Servers before events 1.71 name the block that grows, not what becomes of it.
        boolean blocks = SoulEvents.hostMinor() >= 71;
        m.put(BlockFertilizeEvent.class, blocks ? SoulEvents.EVENT_GROWTH_BLOCKS : SoulEvents.EVENT_BLOCK_FERTILIZE);
        m.put(StructureGrowEvent.class, blocks ? SoulEvents.EVENT_GROWTH_BLOCKS : SoulEvents.EVENT_STRUCTURE_GROW);
        m.put(SignChangeEvent.class, SoulEvents.EVENT_SIGN_CHANGE);
        m.put(BlockDispenseEvent.class, SoulEvents.EVENT_BLOCK_DISPENSE);
    }

    static Events.State create(int kind, MemorySegment h) {
        return switch (kind) {
            case SoulEvents.EVENT_BLOCK_GROW,
                    SoulEvents.EVENT_BLOCK_FORM,
                    SoulEvents.EVENT_BLOCK_SPREAD,
                    SoulEvents.EVENT_BLOCK_FADE,
                    SoulEvents.EVENT_LEAVES_DECAY -> change(kind, h.reinterpret(SoulEvents.BlockChangeEvent.SIZE));
            case SoulEvents.EVENT_GROWTH_BLOCKS -> GrowEvents.of(h.reinterpret(SoulEvents.GrowthBlocksEvent.SIZE));
            case SoulEvents.EVENT_BLOCK_FERTILIZE -> fertilize(h.reinterpret(SoulEvents.PlayerBlockEvent.SIZE));
            case SoulEvents.EVENT_STRUCTURE_GROW -> structure(h.reinterpret(SoulEvents.StructureGrowEvent.SIZE));
            case SoulEvents.EVENT_SIGN_CHANGE -> sign(h.reinterpret(SoulEvents.SignChangeEvent.SIZE));
            case SoulEvents.EVENT_BLOCK_DISPENSE -> dispense(h.reinterpret(SoulEvents.DispenseEvent.SIZE));
            case SoulEvents.EVENT_BLOCK_DROP -> PaperEvents.blockDrop(h.reinterpret(SoulEvents.BlockDropEvent.SIZE));
            default -> null;
        };
    }

    private static Events.State change(int kind, MemorySegment e) {
        Class<? extends Event> type = switch (kind) {
            case SoulEvents.EVENT_BLOCK_GROW -> BlockGrowEvent.class;
            case SoulEvents.EVENT_BLOCK_FORM -> BlockFormEvent.class;
            case SoulEvents.EVENT_BLOCK_SPREAD -> BlockSpreadEvent.class;
            case SoulEvents.EVENT_BLOCK_FADE -> BlockFadeEvent.class;
            default -> LeavesDecayEvent.class;
        };
        VWorld w = world(e, SoulEvents.BlockChangeEvent.world);
        if (w == null || !Events.listens(type)) {
            return null;
        }
        int[] p = WorldEvents.pos(e, SoulEvents.BlockChangeEvent.pos);
        Block block = WorldEvents.block(w, p);
        // Paper asks about a sapling's tree (StructureGrowEvent), not about its stage or a propagule's age.
        if (kind == SoulEvents.EVENT_BLOCK_GROW && Tag.SAPLINGS.isTagged(block.getType())) {
            return null;
        }
        BlockState next =
                VBlockState.create(w, p[0], p[1], p[2], e.get(JAVA_INT, SoulEvents.BlockChangeEvent.new_state));
        Event event = switch (kind) {
            case SoulEvents.EVENT_BLOCK_GROW -> new BlockGrowEvent(block, next);
            case SoulEvents.EVENT_BLOCK_FORM -> new BlockFormEvent(block, next);
            // An older server names the block itself or nothing.
            case SoulEvents.EVENT_BLOCK_SPREAD ->
                new BlockSpreadEvent(
                        block,
                        e.get(JAVA_INT, SoulCore.EventHeader.size) < SoulEvents.BlockChangeEvent.SIZE
                                ? block
                                : WorldEvents.block(w, WorldEvents.pos(e, SoulEvents.BlockChangeEvent.source)),
                        next);
            case SoulEvents.EVENT_BLOCK_FADE -> new BlockFadeEvent(block, next);
            default -> new LeavesDecayEvent(block);
        };
        return EventStates.Fire.of(e, event);
    }

    private static Events.State fertilize(MemorySegment e) {
        VWorld w = world(e, SoulEvents.PlayerBlockEvent.world);
        if (w == null || !Events.listens(BlockFertilizeEvent.class)) {
            return null;
        }
        Player player = Layer.server.players.get(uuid(e, SoulEvents.PlayerBlockEvent.player));
        Block block = WorldEvents.block(w, WorldEvents.pos(e, SoulEvents.PlayerBlockEvent.pos));
        // The changed blocks are not known before the bone meal applies: the list is empty.
        return EventStates.Fire.of(e, new BlockFertilizeEvent(block, player, new ArrayList<>()));
    }

    /** The tree or huge mushroom a sapling, propagule, fungus or mushroom grows into. */
    static TreeType tree(Material m) {
        return switch (m) {
            case SPRUCE_SAPLING -> TreeType.REDWOOD;
            case BIRCH_SAPLING -> TreeType.BIRCH;
            case JUNGLE_SAPLING -> TreeType.SMALL_JUNGLE;
            case ACACIA_SAPLING -> TreeType.ACACIA;
            case DARK_OAK_SAPLING -> TreeType.DARK_OAK;
            case CHERRY_SAPLING -> TreeType.CHERRY;
            case PALE_OAK_SAPLING -> TreeType.PALE_OAK;
            case MANGROVE_PROPAGULE -> TreeType.MANGROVE;
            case AZALEA, FLOWERING_AZALEA -> TreeType.AZALEA;
            case RED_MUSHROOM -> TreeType.RED_MUSHROOM;
            case BROWN_MUSHROOM -> TreeType.BROWN_MUSHROOM;
            case CRIMSON_FUNGUS -> TreeType.CRIMSON_FUNGUS;
            case WARPED_FUNGUS -> TreeType.WARPED_FUNGUS;
            default -> TreeType.TREE;
        };
    }

    private static Events.State structure(MemorySegment e) {
        VWorld w = world(e, SoulEvents.StructureGrowEvent.world);
        if (w == null || !Events.listens(StructureGrowEvent.class)) {
            return null;
        }
        int[] p = WorldEvents.pos(e, SoulEvents.StructureGrowEvent.pos);
        Material from = Materials.of(e.get(JAVA_INT, SoulEvents.StructureGrowEvent.state));
        Player player = Layer.server.players.get(uuid(e, SoulEvents.StructureGrowEvent.player));
        // The blocks of the tree are not known before it grows: the list is empty.
        return EventStates.Fire.of(
                e,
                new StructureGrowEvent(
                        new org.bukkit.Location(w, p[0], p[1], p[2]),
                        tree(from),
                        player != null,
                        player,
                        new ArrayList<>()));
    }

    private static Events.State sign(MemorySegment e) {
        VWorld w = world(e, SoulEvents.SignChangeEvent.world);
        Player player = Layer.server.players.get(uuid(e, SoulEvents.SignChangeEvent.player));
        if (w == null || player == null || !Events.listens(SignChangeEvent.class)) {
            return null;
        }
        Block block = WorldEvents.block(w, WorldEvents.pos(e, SoulEvents.SignChangeEvent.pos));
        List<Component> lines = lines(e);
        List<Component> sent = new ArrayList<>(lines);
        Side side = e.get(JAVA_INT, SoulEvents.SignChangeEvent.front) != 0 ? Side.FRONT : Side.BACK;
        SignChangeEvent event = new SignChangeEvent(block, player, lines, side);
        return EventStates.Fire.of(e, event, () -> {
                    if (!event.lines().equals(sent)) {
                        Shared.replace(sent, event.lines());
                        JsonArray out = new JsonArray();
                        for (Component c : event.lines()) {
                            out.add(signLine(c == null ? Component.empty() : c, NativeProps.hasEvents87()));
                        }
                        Events.setText(
                                e.get(ADDRESS, SoulEvents.SignChangeEvent.lines_out),
                                out.toString(),
                                SoulCore.TEXT_FORMAT_JSON);
                    }
                })
                .follows(JAVA_LONG, SoulEvents.SignChangeEvent.lines, start -> {
                    // Another plugin of the server set the lines; before events 1.87 they come
                    // without their style.
                    List<Component> now = lines(e);
                    for (int i = 0; i < now.size(); i++) {
                        String line = PLAIN.serialize(now.get(i));
                        boolean same = NativeProps.hasEvents87()
                                ? i < sent.size() && now.get(i).equals(sent.get(i))
                                : i < sent.size() && line.equals(PLAIN.serialize(sent.get(i)));
                        if (i < sent.size() && !same) {
                            sent.set(i, now.get(i));
                            event.line(i, now.get(i));
                        }
                    }
                });
    }

    private static final net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer PLAIN =
            net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText();

    private static final net.kyori.adventure.text.serializer.gson.GsonComponentSerializer GSON =
            net.kyori.adventure.text.serializer.gson.GsonComponentSerializer.gson();

    /**
     * A line of a sign for the server, which gives a bare string the style the line had. With {@code
     * styled} listeners read that style: a text without one is meant to have none.
     */
    static JsonElement signLine(Component line, boolean styled) {
        JsonElement json = GSON.serializeToTree(line);
        if (!styled || !json.isJsonPrimitive()) {
            return json;
        }
        JsonObject plain = new JsonObject();
        plain.add("text", json);
        return plain;
    }

    /** The four lines of a sign's event, since events 1.87 in the style the sign has. */
    private static List<Component> lines(MemorySegment e) {
        boolean styled = NativeProps.hasEvents87();
        long at = styled ? SoulEvents.SignChangeEvent.lines_json : SoulEvents.SignChangeEvent.lines;
        List<Component> lines = new ArrayList<>();
        int n = WorldEvents.count(e, at);
        MemorySegment data = WorldEvents.items(e, at, SoulCore.Str.SIZE);
        for (int i = 0; i < n; i++) {
            String line = org.openbukkit.jvm.Native.string(data.asSlice(i * SoulCore.Str.SIZE, SoulCore.Str.SIZE));
            lines.add(styled ? GSON.deserialize(line) : Component.text(line));
        }
        while (lines.size() < 4) {
            lines.add(Component.empty());
        }
        return lines;
    }

    private static Events.State dispense(MemorySegment e) {
        VWorld w = world(e, SoulEvents.DispenseEvent.world);
        if (w == null || !Events.listens(BlockDispenseEvent.class)) {
            return null;
        }
        Block block = WorldEvents.block(w, WorldEvents.pos(e, SoulEvents.DispenseEvent.pos));
        ItemStack item = WorldEvents.stack(e, SoulEvents.DispenseEvent.item);
        // Servers before events 1.67 say no velocity.
        boolean moves = e.get(JAVA_INT, SoulCore.EventHeader.size) >= SoulEvents.DispenseEvent.SIZE;
        BlockDispenseEvent event = new BlockDispenseEvent(block, item, moves ? velocity(e) : new Vector());
        EventStates.Fire fire = EventStates.Fire.of(e, event, () -> {
            if (moves) {
                Vector now = event.getVelocity();
                e.set(JAVA_DOUBLE, VELOCITY + SoulCore.Vec3.x, now.getX());
                e.set(JAVA_DOUBLE, VELOCITY + SoulCore.Vec3.y, now.getY());
                e.set(JAVA_DOUBLE, VELOCITY + SoulCore.Vec3.z, now.getZ());
            }
        });
        fire.shares(Shared.stack(e, SoulEvents.DispenseEvent.item, event::getItem, event::setItem, item));
        if (moves) {
            for (long at : new long[] {SoulCore.Vec3.x, SoulCore.Vec3.y, SoulCore.Vec3.z}) {
                fire.follows(JAVA_DOUBLE, VELOCITY + at, v -> event.setVelocity(velocity(e)));
            }
        }
        return fire;
    }

    private static final long VELOCITY = SoulEvents.DispenseEvent.velocity;

    private static Vector velocity(MemorySegment e) {
        return new Vector(
                e.get(JAVA_DOUBLE, VELOCITY + SoulCore.Vec3.x),
                e.get(JAVA_DOUBLE, VELOCITY + SoulCore.Vec3.y),
                e.get(JAVA_DOUBLE, VELOCITY + SoulCore.Vec3.z));
    }
}

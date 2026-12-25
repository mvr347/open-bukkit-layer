// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.JAVA_INT;
import static org.openbukkit.Events.uuid;
import static org.openbukkit.Events.world;
import static org.openbukkit.WorldEvents.count;
import static org.openbukkit.WorldEvents.items;
import static org.openbukkit.WorldEvents.pos;

import java.lang.foreign.MemorySegment;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.bukkit.Location;
import org.bukkit.TreeType;
import org.bukkit.block.BlockState;
import org.bukkit.entity.Player;
import org.bukkit.event.Cancellable;
import org.bukkit.event.EventPriority;
import org.bukkit.event.block.BlockFertilizeEvent;
import org.bukkit.event.world.StructureGrowEvent;
import org.bukkit.plugin.RegisteredListener;
import org.openbukkit.abi.SoulCore;
import org.openbukkit.abi.SoulEvents;
import org.openbukkit.jvm.Native;

/**
 * The events of a growing tree and of bone meal, with every block that is set: {@link
 * StructureGrowEvent} for a tree or huge plant, then {@link BlockFertilizeEvent} unless it grows
 * on its own. Both have the same list, and the second starts cancelled when the first was; the
 * last one decides. What listeners do to the list is what the server places.
 */
final class GrowEvents extends Events.State {
    private final VWorld world;
    /** Null when nobody listens or it does not come; one of both is there. */
    private final StructureGrowEvent grow;

    private final BlockFertilizeEvent fertilize;
    private final List<BlockState> list;
    private final VBlockState[] planned;
    /** Per planned block the state the server has for it, -1 for one that stays as it is. */
    private final int[] known;
    /** What the first event last told the second. */
    private boolean told;

    private GrowEvents(
            MemorySegment e,
            VWorld world,
            VBlockState[] planned,
            List<BlockState> list,
            StructureGrowEvent grow,
            BlockFertilizeEvent fertilize) {
        super(e);
        this.world = world;
        this.planned = planned;
        this.list = list;
        this.grow = grow;
        this.fertilize = fertilize;
        this.known = new int[planned.length];
        for (int i = 0; i < known.length; i++) {
            known[i] = now(i);
            if (known[i] < 0) {
                list.remove(planned[i]);
            } else {
                planned[i].state = known[i];
            }
        }
        adopt(cancelled());
    }

    static GrowEvents of(MemorySegment e) {
        VWorld w = world(e, SoulEvents.GrowthBlocksEvent.world);
        if (w == null) {
            return null;
        }
        String feature = Native.string(e.asSlice(SoulEvents.GrowthBlocksEvent.feature, SoulCore.Str.SIZE));
        int cause = e.get(JAVA_INT, SoulEvents.GrowthBlocksEvent.cause);
        boolean grows = !feature.isEmpty() && Events.listens(StructureGrowEvent.class);
        boolean fertilizes = cause != SoulEvents.GROW_CAUSE_RANDOM_TICK && Events.listens(BlockFertilizeEvent.class);
        if (!grows && !fertilizes) {
            return null;
        }
        int[] at = pos(e, SoulEvents.GrowthBlocksEvent.pos);
        Player player = Layer.server.players.get(uuid(e, SoulEvents.GrowthBlocksEvent.player));
        VBlockState[] planned = new VBlockState[count(e, SoulEvents.GrowthBlocksEvent.blocks)];
        MemorySegment blocks = items(e, SoulEvents.GrowthBlocksEvent.blocks, SoulCore.BlockPos.SIZE);
        MemorySegment states = items(e, SoulEvents.GrowthBlocksEvent.states, JAVA_INT.byteSize());
        List<BlockState> list = new ArrayList<>(planned.length);
        for (int i = 0; i < planned.length; i++) {
            int[] p = pos(blocks, i * SoulCore.BlockPos.SIZE);
            planned[i] = VBlockState.plain(w, p[0], p[1], p[2], states.getAtIndex(JAVA_INT, i));
            list.add(planned[i]);
        }
        StructureGrowEvent grow = null;
        if (grows) {
            // Not for a dispenser, as on Paper.
            boolean bonemeal = cause == SoulEvents.GROW_CAUSE_PLAYER || cause == SoulEvents.GROW_CAUSE_PLUGIN;
            TreeType type = Trees.type(feature);
            if (type == null) {
                type = BlockEvents.tree(Materials.of(e.get(JAVA_INT, SoulEvents.GrowthBlocksEvent.state)));
            }
            grow = new StructureGrowEvent(new Location(w, at[0], at[1], at[2]), type, bonemeal, player, list);
        }
        BlockFertilizeEvent fertilize =
                fertilizes ? new BlockFertilizeEvent(WorldEvents.block(w, at), player, list) : null;
        return new GrowEvents(e, w, planned, list, grow, fertilize);
    }

    private MemorySegment states() {
        return items(header, SoulEvents.GrowthBlocksEvent.states, JAVA_INT.byteSize());
    }

    private MemorySegment keeps() {
        return items(header, SoulEvents.GrowthBlocksEvent.keep, JAVA_INT.byteSize());
    }

    private int now(int i) {
        return keeps().getAtIndex(JAVA_INT, i) == 0 ? -1 : states().getAtIndex(JAVA_INT, i);
    }

    /** The event whose listeners decide last. */
    private Cancellable last() {
        return fertilize != null ? fertilize : grow;
    }

    @Override
    void adopt(boolean cancelled) {
        if (grow != null) grow.setCancelled(cancelled);
        if (fertilize != null) fertilize.setCancelled(cancelled);
        told = cancelled;
    }

    /** The second event starts as the first left it; what its own listeners decide after that stays. */
    private void tell() {
        if (grow != null && fertilize != null && grow.isCancelled() != told) {
            told = grow.isCancelled();
            fertilize.setCancelled(told);
        }
    }

    /** The layer has every stage: one event after the other, as Paper calls them. */
    @Override
    void allStages() {
        if (grow != null) {
            for (RegisteredListener l : grow.getHandlers().getRegisteredListeners()) {
                VPluginManager.callListener(grow, l);
            }
            tell();
        }
        if (fertilize != null) {
            for (RegisteredListener l : fertilize.getHandlers().getRegisteredListeners()) {
                VPluginManager.callListener(fertilize, l);
            }
        }
        cancel(last().isCancelled());
        sync();
        done();
    }

    @Override
    void stage(EventPriority p) {
        read();
        if (grow != null) Layer.server.pluginManager.call(grow, p);
        tell();
        if (fertilize != null) Layer.server.pluginManager.call(fertilize, p);
        if (p != EventPriority.MONITOR) {
            cancel(last().isCancelled());
            sync();
        }
    }

    /** What another plugin of the server took out, gave back or changed since the last stage goes to the list. */
    private void read() {
        for (int i = 0; i < planned.length; i++) {
            int now = now(i);
            if (now == known[i]) {
                continue;
            }
            known[i] = now;
            VBlockState s = planned[i];
            list.removeIf(b -> at(b, s));
            if (now >= 0) {
                s.state = now;
                list.add(s);
            }
        }
    }

    private boolean at(BlockState b, VBlockState planned) {
        return b == planned
                || b instanceof VBlockState s
                        && s.isPlaced()
                        && s.x == planned.x
                        && s.y == planned.y
                        && s.z == planned.z
                        && s.world == world;
    }

    /** Whether the list is as the server knows it. */
    private boolean unchanged() {
        if (list.size() != planned.length) {
            return false;
        }
        for (int i = 0; i < planned.length; i++) {
            if (list.get(i) != planned[i] || planned[i].state != known[i]) {
                return false;
            }
        }
        return true;
    }

    /** The states of the list the server does not place: other blocks, or ones with a block entity's data. */
    private List<VBlockState> own = List.of();

    /** Tells the server which blocks stay and what the others become. */
    private void sync() {
        if (unchanged()) {
            own = List.of();
            return;
        }
        // As the list is placed in order, the last state of a block counts.
        Map<Location, VBlockState> left = new LinkedHashMap<>();
        for (BlockState b : list) {
            if (b instanceof VBlockState s && s.isPlaced()) {
                left.put(s.getLocation(), s);
            }
        }
        MemorySegment states = states();
        MemorySegment keep = keeps();
        for (int i = 0; i < planned.length; i++) {
            Location at = planned[i].getLocation();
            VBlockState s = left.get(at);
            boolean kept = s != null && !(s instanceof VTileState);
            if (kept) {
                left.remove(at);
                states.setAtIndex(JAVA_INT, i, s.state);
            }
            keep.setAtIndex(JAVA_INT, i, kept ? 1 : 0);
            known[i] = now(i);
        }
        own = List.copyOf(left.values());
    }

    @Override
    void done() {
        if (!cancelled()) {
            for (VBlockState s : own) {
                s.update(true);
            }
        }
    }
}

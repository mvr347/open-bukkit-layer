// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;
import static org.openbukkit.Events.uuid;

import com.destroystokyo.paper.event.server.ServerTickEndEvent;
import com.destroystokyo.paper.event.server.ServerTickStartEvent;
import io.papermc.paper.event.player.PlayerItemFrameChangeEvent;
import io.papermc.paper.event.server.ServerResourcesReloadedEvent;
import java.lang.foreign.MemorySegment;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.entity.Entity;
import org.bukkit.entity.ItemFrame;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.player.PlayerEditBookEvent;
import org.bukkit.event.player.PlayerHarvestBlockEvent;
import org.bukkit.event.world.EntitiesLoadEvent;
import org.bukkit.event.world.EntitiesUnloadEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.BookMeta;
import org.openbukkit.abi.SoulCore;
import org.openbukkit.abi.SoulEvents;
import org.openbukkit.jvm.Native;

/**
 * The native events of soulshale.events 1.30 → Bukkit events: the tick's start and end, reloaded
 * data packs, the entities of a chunk loading and unloading, book edits, harvests of berry bushes
 * and cave vines, and item frame changes. Servers without them keep the layer's own emulation
 * ({@link ServerTicks}, {@link WorldStateEvents}); the others were not delivered there.
 */
final class ServerStateEvents {
    private ServerStateEvents() {}

    /**
     * Whether the server fires the events of soulshale.events 1.30. The JVM option {@code
     * -Dopenbukkit.server-events=layer} keeps the layer's own paths (ping packets, tick
     * emulation, cookie packets) to compare both.
     */
    static final boolean NATIVE = !"layer".equals(System.getProperty("openbukkit.server-events"))
            && !Native.table(SoulEvents.NAME, SoulEvents.MAJOR, 30).equals(MemorySegment.NULL);

    static void kinds(Map<Class<? extends Event>, Integer> m) {
        if (!NATIVE) {
            return;
        }
        m.put(ServerTickStartEvent.class, SoulEvents.EVENT_TICK_START);
        m.put(ServerTickEndEvent.class, SoulEvents.EVENT_TICK_END);
        m.put(ServerResourcesReloadedEvent.class, SoulEvents.EVENT_RESOURCES_RELOADED);
        m.put(EntitiesLoadEvent.class, SoulEvents.EVENT_ENTITIES_LOAD);
        m.put(EntitiesUnloadEvent.class, SoulEvents.EVENT_ENTITIES_UNLOAD);
        m.put(PlayerEditBookEvent.class, SoulEvents.EVENT_PLAYER_EDIT_BOOK);
        m.put(PlayerHarvestBlockEvent.class, SoulEvents.EVENT_PLAYER_HARVEST_BLOCK);
        m.put(PlayerItemFrameChangeEvent.class, SoulEvents.EVENT_PLAYER_ITEM_FRAME_CHANGE);
    }

    static Events.State create(int kind, MemorySegment h) {
        if (!NATIVE) {
            // the layer asks for this kind itself to drop what it keeps, whichever path fires Bukkit's event
            if (kind == SoulEvents.EVENT_RESOURCES_RELOADED) {
                VAdvancements.changed();
            }
            return null;
        }
        return switch (kind) {
            case SoulEvents.EVENT_TICK_START, SoulEvents.EVENT_TICK_END ->
                tick(kind == SoulEvents.EVENT_TICK_END, h.reinterpret(SoulEvents.TickEvent.SIZE));
            case SoulEvents.EVENT_RESOURCES_RELOADED -> reloaded(h.reinterpret(SoulEvents.ReloadEvent.SIZE));
            case SoulEvents.EVENT_ENTITIES_LOAD, SoulEvents.EVENT_ENTITIES_UNLOAD ->
                entities(kind == SoulEvents.EVENT_ENTITIES_UNLOAD, h.reinterpret(SoulEvents.ChunkEntitiesEvent.SIZE));
            case SoulEvents.EVENT_PLAYER_EDIT_BOOK -> editBook(h.reinterpret(SoulEvents.EditBookEvent.SIZE));
            case SoulEvents.EVENT_PLAYER_HARVEST_BLOCK -> harvest(h.reinterpret(SoulEvents.HarvestBlockEvent.SIZE));
            case SoulEvents.EVENT_PLAYER_ITEM_FRAME_CHANGE ->
                itemFrame(h.reinterpret(SoulEvents.ItemFrameChangeEvent.SIZE));
            default -> null;
        };
    }

    private static Events.State tick(boolean end, MemorySegment e) {
        int tick = (int) e.get(JAVA_LONG, SoulEvents.TickEvent.tick);
        if (!end) {
            return Events.listens(ServerTickStartEvent.class)
                    ? EventStates.Fire.of(e, new ServerTickStartEvent(tick), null)
                    : null;
        }
        if (!Events.listens(ServerTickEndEvent.class)) {
            return null;
        }
        double millis = e.get(JAVA_LONG, SoulEvents.TickEvent.duration) / 1e6;
        long remaining = e.get(JAVA_LONG, SoulEvents.TickEvent.remaining);
        return EventStates.Fire.of(e, new ServerTickEndEvent(tick, millis, remaining), null);
    }

    private static Events.State reloaded(MemorySegment e) {
        VAdvancements.changed();
        WarmUp.dataReloaded();
        if (!Events.listens(ServerResourcesReloadedEvent.class)) {
            return null;
        }
        var cause = e.get(JAVA_INT, SoulEvents.ReloadEvent.cause) == SoulEvents.RELOAD_CAUSE_PLUGIN
                ? ServerResourcesReloadedEvent.Cause.PLUGIN
                : ServerResourcesReloadedEvent.Cause.COMMAND;
        return EventStates.Fire.of(e, new ServerResourcesReloadedEvent(cause), null);
    }

    private static Events.State entities(boolean unload, MemorySegment e) {
        VWorld w = Events.world(e, SoulEvents.ChunkEntitiesEvent.world);
        if (w == null || !Events.listens(unload ? EntitiesUnloadEvent.class : EntitiesLoadEvent.class)) {
            return null;
        }
        var chunk = VChunk.create(
                w, e.get(JAVA_INT, SoulEvents.ChunkEntitiesEvent.x), e.get(JAVA_INT, SoulEvents.ChunkEntitiesEvent.z));
        long n = e.get(JAVA_LONG, SoulEvents.ChunkEntitiesEvent.entities + SoulCore.Items.len);
        MemorySegment ids = n == 0
                ? MemorySegment.NULL
                : e.get(ADDRESS, SoulEvents.ChunkEntitiesEvent.entities + SoulCore.Items.ptr)
                        .reinterpret(n * SoulCore.Uuid.SIZE);
        List<Entity> list = new ArrayList<>((int) n);
        for (long i = 0; i < n; i++) {
            UUID id = Native.uuid(ids.asSlice(i * SoulCore.Uuid.SIZE, SoulCore.Uuid.SIZE));
            Entity entity = WorldEvents.entity(w, id, null);
            if (entity != null) {
                list.add(entity);
            }
        }
        if (unload) {
            // As Paper: the event has the entities, and what listeners change is saved, but no
            // world finds them any more and none is valid.
            list.forEach(entity -> unloads(entity, true));
            return EventStates.Fire.of(e, new EntitiesUnloadEvent(chunk, list), null)
                    .then(() -> list.forEach(entity -> unloads(entity, false)));
        }
        List<Event> events = new ArrayList<>(2);
        events.add(new EntitiesLoadEvent(chunk, list));
        if (w.populating.remove(VWorld.packChunk(chunk.getX(), chunk.getZ()))) {
            events.add(new org.bukkit.event.world.ChunkPopulateEvent(chunk));
        }
        return new EventStates.Fire(e, events, null).inTurn();
    }

    private static void unloads(Entity entity, boolean runs) {
        if (entity instanceof VEntityBase v) {
            v.unloading = runs;
            v.announced(runs);
        }
    }

    private static Events.State editBook(MemorySegment e) {
        Player player = Layer.server.players.get(uuid(e, SoulEvents.EditBookEvent.player));
        if (player == null || !Events.listens(PlayerEditBookEvent.class)) {
            return null;
        }
        ItemStack previous = WorldEvents.stack(e, SoulEvents.EditBookEvent.previous);
        ItemStack book = WorldEvents.stack(e, SoulEvents.EditBookEvent.book);
        if (!(previous.getItemMeta() instanceof BookMeta before) || !(book.getItemMeta() instanceof BookMeta after)) {
            return null;
        }
        boolean signing = e.get(JAVA_INT, SoulEvents.EditBookEvent.signing) != 0;
        int slot = e.get(JAVA_INT, SoulEvents.EditBookEvent.slot);
        var event = new PlayerEditBookEvent(player, slot == 40 ? -1 : slot, before, after, signing);
        BookMeta[] sent = {after.clone()};
        boolean[] signs = {signing};
        return EventStates.Fire.of(e, event, () -> {
                    e.set(JAVA_INT, SoulEvents.EditBookEvent.signing, event.isSigning() ? 1 : 0);
                    if (event.getNewBookMeta().equals(sent[0]) && event.isSigning() == signs[0]) {
                        return;
                    }
                    sent[0] = event.getNewBookMeta();
                    signs[0] = event.isSigning();
                    // The book the server keeps: the plugin's pages and title, as written or writable book.
                    ItemStack out = new ItemStack(event.isSigning() ? Material.WRITTEN_BOOK : Material.WRITABLE_BOOK);
                    out.setItemMeta(event.getNewBookMeta());
                    WorldEvents.setStacks(e.get(ADDRESS, SoulEvents.EditBookEvent.book_out), List.of(out));
                })
                .followsFlag(SoulEvents.EditBookEvent.signing, v -> {
                    event.setSigning(v);
                    signs[0] = v;
                })
                .follows(JAVA_LONG, SoulEvents.EditBookEvent.book, handle -> {
                    // Another plugin of the server set the book.
                    if (WorldEvents.stack(e, SoulEvents.EditBookEvent.book).getItemMeta() instanceof BookMeta now
                            && !now.equals(sent[0])) {
                        sent[0] = now.clone();
                        event.setNewBookMeta(now);
                    }
                });
    }

    private static Events.State harvest(MemorySegment e) {
        VWorld w = Events.world(e, SoulEvents.HarvestBlockEvent.world);
        Player player = Layer.server.players.get(uuid(e, SoulEvents.HarvestBlockEvent.player));
        if (w == null || player == null || !Events.listens(PlayerHarvestBlockEvent.class)) {
            return null;
        }
        List<ItemStack> drops = WorldEvents.stacks(e, SoulEvents.HarvestBlockEvent.drops);
        Block block = WorldEvents.block(w, WorldEvents.pos(e, SoulEvents.HarvestBlockEvent.pos));
        EquipmentSlot hand =
                e.get(JAVA_INT, SoulEvents.HarvestBlockEvent.hand) == 0 ? EquipmentSlot.HAND : EquipmentSlot.OFF_HAND;
        var event = new PlayerHarvestBlockEvent(player, block, hand, drops);
        return EventStates.Fire.of(e, event)
                .shares(Shared.stacks(
                        e, SoulEvents.HarvestBlockEvent.drops, SoulEvents.HarvestBlockEvent.drops_out, drops));
    }

    private static Events.State itemFrame(MemorySegment e) {
        Player player = Layer.server.players.get(uuid(e, SoulEvents.ItemFrameChangeEvent.player));
        if (player == null || !Events.listens(PlayerItemFrameChangeEvent.class)) {
            return null;
        }
        if (!(WorldEvents.entity((VWorld) player.getWorld(), uuid(e, SoulEvents.ItemFrameChangeEvent.frame), null)
                instanceof ItemFrame frame)) {
            return null;
        }
        var action = switch (e.get(JAVA_INT, SoulEvents.ItemFrameChangeEvent.action)) {
            case SoulEvents.ITEM_FRAME_ACTION_PLACE -> PlayerItemFrameChangeEvent.ItemFrameChangeAction.PLACE;
            case SoulEvents.ITEM_FRAME_ACTION_REMOVE -> PlayerItemFrameChangeEvent.ItemFrameChangeAction.REMOVE;
            default -> PlayerItemFrameChangeEvent.ItemFrameChangeAction.ROTATE;
        };
        ItemStack item = WorldEvents.stack(e, SoulEvents.ItemFrameChangeEvent.item);
        var event = new PlayerItemFrameChangeEvent(player, frame, item, action);
        return EventStates.Fire.of(e, event)
                .shares(Shared.stack(
                        e,
                        SoulEvents.ItemFrameChangeEvent.item,
                        event::getItemStack,
                        event::setItemStack,
                        s -> WorldEvents.setStacks(
                                e.get(ADDRESS, SoulEvents.ItemFrameChangeEvent.item_out), List.of(s)),
                        item));
    }
}

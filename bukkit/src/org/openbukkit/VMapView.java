// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;

import java.lang.foreign.MemorySegment;
import java.lang.invoke.MethodHandle;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.map.MapCanvas;
import org.bukkit.map.MapRenderer;
import org.bukkit.map.MapView;
import org.openbukkit.abi.SoulCore;
import org.openbukkit.abi.SoulMaps;
import org.openbukkit.jvm.Native;

/**
 * A map by its id: its state is the server's map data ({@code soulshale.maps}). It starts with
 * the world renderer, which shows what the server draws; once plugins change its renderers, the
 * layer draws it for each of its holders every tick and sends them what changed, and the server
 * sends no colours of its own for it.
 */
public abstract class VMapView extends org.bukkit.craftbukkit.map.CraftMapView {
    private static final MethodHandle NEW = Impl.constructor(VMapView.class, int.class);
    private static final Map<Integer, VMapView> VIEWS = new ConcurrentHashMap<>();
    /** The views plugins draw, rendered every tick. */
    private static final Set<VMapView> DRAWN = ConcurrentHashMap.newKeySet();

    private static volatile boolean ticking;

    private final int id;
    private final List<MapRenderer> renderers = new CopyOnWriteArrayList<>();
    /** Each renderer's canvases: by player for contextual renderers, else one under {@code null}. */
    private final Map<MapRenderer, Map<UUID, VMapCanvas>> canvases = new ConcurrentHashMap<>();
    /** What each holder last got. */
    private final Map<UUID, byte[]> sent = new HashMap<>();
    /** The server's colours of the current render pass. */
    private byte[] worldColors;

    protected VMapView(int id) {
        this.id = id;
        renderers.add(new WorldRenderer());
    }

    /** The view of a map id (one per id, as Bukkit keeps them). */
    static VMapView of(int id) {
        return VIEWS.computeIfAbsent(id, i -> {
            try {
                return (VMapView) NEW.invokeExact((int) i);
            } catch (Throwable t) {
                throw Native.rethrow(t);
            }
        });
    }

    /** The view of a map that has data on the server, else null. */
    static VMapView existing(int id) {
        return info(id) == null ? null : of(id);
    }

    /** A new map of a world around its spawn, as {@code Server.createMap}. */
    static VMapView create(World world) {
        org.bukkit.Location spawn = world.getSpawnLocation();
        var s = Native.scratch();
        MemorySegment out = s.alloc(4);
        Ctx.check(
                SoulMaps.create(
                        Native.plugin,
                        Api.key(((VWorld) world).dimensionKey()),
                        spawn.getBlockX(),
                        spawn.getBlockZ(),
                        3,
                        0,
                        out),
                "Server.createMap");
        VMapView view = of(out.get(JAVA_INT, 0));
        Bukkit.getPluginManager().callEvent(new org.bukkit.event.server.MapInitializeEvent(view));
        return view;
    }

    // ----- State: the server's map data

    /** {flags, scale, centre x, centre z, dimension key}; null without map data. */
    private static int[] info(int id) {
        var s = Native.scratch();
        MemorySegment out = s.alloc(SoulMaps.MapInfo.SIZE);
        out.set(JAVA_INT, SoulMaps.MapInfo.size, (int) SoulMaps.MapInfo.SIZE);
        if (!Ctx.found(SoulMaps.info(Native.plugin, id, out), "map lookup")) {
            return null;
        }
        return new int[] {
            out.get(JAVA_INT, SoulMaps.MapInfo.flags), out.get(JAVA_INT, SoulMaps.MapInfo.scale),
            out.get(JAVA_INT, SoulMaps.MapInfo.center_x), out.get(JAVA_INT, SoulMaps.MapInfo.center_z),
            out.get(JAVA_INT, SoulMaps.MapInfo.dimension),
        };
    }

    private int[] info() {
        int[] info = info(id);
        if (info == null) {
            throw new IllegalStateException("map " + id + " has no data on the server");
        }
        return info;
    }

    /** Changes the map's data: {@code change} edits the {@link #info(int)} array. */
    private void change(java.util.function.Consumer<int[]> change) {
        int[] info = info();
        change.accept(info);
        var s = Native.scratch();
        MemorySegment rec = s.alloc(SoulMaps.MapInfo.SIZE);
        rec.set(JAVA_INT, SoulMaps.MapInfo.size, (int) SoulMaps.MapInfo.SIZE);
        rec.set(JAVA_INT, SoulMaps.MapInfo.flags, info[0]);
        rec.set(JAVA_INT, SoulMaps.MapInfo.scale, info[1]);
        rec.set(JAVA_INT, SoulMaps.MapInfo.center_x, info[2]);
        rec.set(JAVA_INT, SoulMaps.MapInfo.center_z, info[3]);
        rec.set(JAVA_INT, SoulMaps.MapInfo.dimension, info[4]);
        Ctx.check(SoulMaps.set_info(Native.plugin, id, rec), "MapView change");
    }

    private boolean flag(int flag) {
        return (info()[0] & flag) != 0;
    }

    private void setFlag(int flag, boolean on) {
        change(i -> i[0] = on ? i[0] | flag : i[0] & ~flag);
    }

    @Override
    public int getId() {
        return id;
    }

    /** As Paper: a map whose first renderer is not the world's. */
    @Override
    public boolean isVirtual() {
        return !renderers.isEmpty() && !(renderers.get(0) instanceof WorldRenderer);
    }

    @SuppressWarnings("deprecation")
    @Override
    public Scale getScale() {
        return Scale.valueOf((byte) info()[1]);
    }

    @SuppressWarnings("deprecation")
    @Override
    public void setScale(Scale scale) {
        change(i -> i[1] = scale.getValue());
    }

    @Override
    public int getCenterX() {
        return info()[2];
    }

    @Override
    public int getCenterZ() {
        return info()[3];
    }

    @Override
    public void setCenterX(int x) {
        change(i -> i[2] = x);
    }

    @Override
    public void setCenterZ(int z) {
        change(i -> i[3] = z);
    }

    /** The loaded world of the map's dimension; null when none is loaded. */
    @Override
    public World getWorld() {
        String dimension = Api.keyName(info()[4]);
        for (World w : Bukkit.getWorlds()) {
            if (((VWorld) w).dimensionKey().equals(dimension)) {
                return w;
            }
        }
        return null;
    }

    @Override
    public void setWorld(World world) {
        int key = Api.key(((VWorld) world).dimensionKey());
        change(i -> i[4] = key);
    }

    @Override
    public boolean isTrackingPosition() {
        return flag(SoulMaps.MAP_FLAG_TRACKING_POSITION);
    }

    @Override
    public void setTrackingPosition(boolean tracking) {
        setFlag(SoulMaps.MAP_FLAG_TRACKING_POSITION, tracking);
    }

    @Override
    public boolean isUnlimitedTracking() {
        return flag(SoulMaps.MAP_FLAG_UNLIMITED_TRACKING);
    }

    @Override
    public void setUnlimitedTracking(boolean unlimited) {
        setFlag(SoulMaps.MAP_FLAG_UNLIMITED_TRACKING, unlimited);
    }

    @Override
    public boolean isLocked() {
        return flag(SoulMaps.MAP_FLAG_LOCKED);
    }

    @Override
    public void setLocked(boolean locked) {
        setFlag(SoulMaps.MAP_FLAG_LOCKED, locked);
    }

    // ----- Renderers

    @Override
    public List<MapRenderer> getRenderers() {
        return new ArrayList<>(renderers);
    }

    @Override
    public void addRenderer(MapRenderer renderer) {
        if (renderer != null && !renderers.contains(renderer)) {
            renderers.add(renderer);
            canvases.put(renderer, new ConcurrentHashMap<>());
            renderer.initialize(this);
            drawnChanged();
        }
    }

    @Override
    public boolean removeRenderer(MapRenderer renderer) {
        if (!renderers.remove(renderer)) {
            return false;
        }
        canvases.remove(renderer);
        drawnChanged();
        return true;
    }

    /** Whether the server draws the map: only the world renderer draws it. */
    private boolean serverDrawn() {
        return renderers.size() == 1 && renderers.get(0) instanceof WorldRenderer;
    }

    private void drawnChanged() {
        boolean drawn = !serverDrawn();
        Ctx.check(SoulMaps.set_plugin_drawn(Native.plugin, id, drawn ? 1 : 0), "MapView renderers");
        if (drawn) {
            DRAWN.add(this);
            startTicking();
        } else {
            DRAWN.remove(this);
            sent.clear();
        }
    }

    private static synchronized void startTicking() {
        if (!ticking) {
            ticking = true;
            ((VScheduler) Bukkit.getScheduler()).sync(null, VMapView::tick, 1, 1, VScheduler.GLOBAL);
        }
    }

    /** Every tick on the main thread: the drawn maps for their holders. */
    private static void tick() {
        for (VMapView view : DRAWN) {
            view.renderForHolders();
        }
    }

    private void renderForHolders() {
        int[] status = new int[1];
        List<UUID> holders = EntityApi.uuids(sink -> SoulMaps.holders(Native.plugin, id, sink), status);
        Ctx.check(status[0], "map holders");
        sent.keySet().retainAll(holders);
        if (holders.isEmpty()) {
            return;
        }
        worldColors = null;
        int[] info = info();
        boolean locked = (info[0] & SoulMaps.MAP_FLAG_LOCKED) != 0;
        byte scale = (byte) info[1];
        for (UUID uuid : holders) {
            Player player = Bukkit.getPlayer(uuid);
            if (player == null) {
                continue;
            }
            byte[] image = draw(player);
            byte[] last = sent.put(uuid, image);
            sendPatch(uuid, last, image, scale, locked);
        }
    }

    /** {@code Player.sendMap}: the whole map as the renderers draw it for {@code player}, at once. */
    void sendTo(Player player) {
        int[] info = info();
        boolean locked = (info[0] & SoulMaps.MAP_FLAG_LOCKED) != 0;
        byte scale = (byte) info[1];
        worldColors = null;
        byte[] image = draw(player);
        sent.put(player.getUniqueId(), image);
        sendPatch(player.getUniqueId(), null, image, scale, locked);
    }

    /** Every renderer in order on its canvas for {@code player}, composed: a later one draws over. */
    private byte[] draw(Player player) {
        byte[] image = new byte[VMapCanvas.SIZE * VMapCanvas.SIZE];
        for (MapRenderer renderer : renderers) {
            Map<UUID, VMapCanvas> own = canvases.computeIfAbsent(renderer, r -> new ConcurrentHashMap<>());
            UUID key = renderer.isContextual() ? player.getUniqueId() : NO_PLAYER;
            VMapCanvas canvas = own.computeIfAbsent(key, k -> new VMapCanvas(this));
            canvas.base = image;
            renderer.render(this, canvas, player);
            canvas.drawOnto(image);
        }
        return image;
    }

    private static final UUID NO_PLAYER = new UUID(0, 0);

    /** Paper's {@code render}: the map as drawn for {@code player} now, with the cursors of its canvases. */
    @Override
    public org.bukkit.craftbukkit.map.RenderData render(org.bukkit.craftbukkit.entity.CraftPlayer craftPlayer) {
        Player player = (Player) craftPlayer;
        worldColors = null;
        org.bukkit.craftbukkit.map.RenderData data = new org.bukkit.craftbukkit.map.RenderData(draw(player));
        for (MapRenderer renderer : renderers) {
            Map<UUID, VMapCanvas> own = canvases.get(renderer);
            VMapCanvas canvas =
                    own == null ? null : own.get(renderer.isContextual() ? player.getUniqueId() : NO_PLAYER);
            if (canvas != null) {
                org.bukkit.map.MapCursorCollection cursors = canvas.getCursors();
                for (int i = 0; i < cursors.size(); i++) {
                    data.cursors.add(cursors.getCursor(i));
                }
            }
        }
        return data;
    }

    /**
     * The box of pixels that differ from {@code last} (all without it) to a player: through {@code
     * soulshale.client}, else as {@code map_item_data}; nothing without a change.
     */
    private void sendPatch(UUID player, byte[] last, byte[] image, byte scale, boolean locked) {
        int size = VMapCanvas.SIZE;
        int minX = size;
        int minY = size;
        int maxX = -1;
        int maxY = -1;
        for (int y = 0; y < size; y++) {
            for (int x = 0; x < size; x++) {
                int i = y * size + x;
                if (last == null || last[i] != image[i]) {
                    minX = Math.min(minX, x);
                    maxX = Math.max(maxX, x);
                    minY = Math.min(minY, y);
                    maxY = Math.max(maxY, y);
                }
            }
        }
        if (maxX < 0) {
            return;
        }
        int width = maxX - minX + 1;
        int height = maxY - minY + 1;
        byte[] colors = new byte[width * height];
        for (int y = 0; y < height; y++) {
            System.arraycopy(image, (minY + y) * size + minX, colors, y * width, width);
        }
        if (ClientApi.on()) {
            ClientApi.mapColors(player, id, scale, locked, minX, minY, width, height, colors);
            return;
        }
        ClientPackets.Buf b = new ClientPackets.Buf()
                .varInt(id)
                .u8(scale)
                .bool(locked)
                .bool(false)
                .u8(width)
                .u8(height)
                .u8(minX)
                .u8(minY)
                .varInt(colors.length);
        b.out.writeBytes(colors);
        ClientPackets.send(player, ClientPackets.of("minecraft:map_item_data", b));
    }

    /** The server's colours of the map, read once per render pass. */
    byte[] worldColors() {
        if (worldColors == null) {
            byte[] out = new byte[SoulMaps.MAP_LIMITS_COLORS];
            var s = Native.scratch();
            MemorySegment buf = s.alloc(out.length);
            MemorySegment items = s.alloc(SoulCore.Items.SIZE);
            items.set(ADDRESS, SoulCore.Items.ptr, buf);
            items.set(JAVA_LONG, SoulCore.Items.len, out.length);
            Ctx.check(SoulMaps.colors(Native.plugin, id, items), "map colors");
            MemorySegment.copy(buf, java.lang.foreign.ValueLayout.JAVA_BYTE, 0, out, 0, out.length);
            worldColors = out;
        }
        return worldColors;
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof VMapView v && v.id == id;
    }

    @Override
    public int hashCode() {
        return id;
    }

    /** The world renderer ({@code CraftMapRenderer}): the server's colours of the map. */
    static final class WorldRenderer extends MapRenderer {
        WorldRenderer() {
            super(false);
        }

        @Override
        public void render(MapView map, MapCanvas canvas, Player player) {
            ((VMapCanvas) canvas).fill(((VMapView) map).worldColors());
        }
    }
}

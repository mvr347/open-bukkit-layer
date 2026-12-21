// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_LONG;

import java.io.IOException;
import java.lang.foreign.MemorySegment;
import java.util.Set;
import java.util.function.Consumer;
import net.kyori.adventure.key.Key;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.persistence.PersistentDataAdapterContext;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.openbukkit.abi.SoulCore;
import org.openbukkit.abi.SoulWorlds;
import org.openbukkit.jvm.Native;

/**
 * The persistent data of a world or a loaded chunk, kept by the server ({@code worlds.plugin_data}
 * 1.8): the world's in {@code level.dat} ({@code BukkitValues}, as Paper saves it), a chunk's with
 * the chunk. Each read takes the stored compound, each change writes it back at once.
 */
public final class VStoredData extends org.bukkit.craftbukkit.persistence.DirtyCraftPersistentDataContainer
        implements PersistentDataContainer, PersistentDataAdapterContext {
    private final World world;
    private final int scope;
    private final int x;
    private final int z;

    private VStoredData(World world, int scope, int x, int z) {
        this.world = world;
        this.scope = scope;
        this.x = x;
        this.z = z;
    }

    static VStoredData world(World world) {
        NativeProps.worlds("World.getPersistentDataContainer");
        return new VStoredData(world, SoulWorlds.data_scope.WORLD, 0, 0);
    }

    static VStoredData chunk(World world, int x, int z) {
        NativeProps.worlds("Chunk.getPersistentDataContainer");
        return new VStoredData(world, SoulWorlds.data_scope.CHUNK, x, z);
    }

    private String what() {
        return scope == SoulWorlds.data_scope.WORLD
                ? "World.getPersistentDataContainer"
                : "Chunk.getPersistentDataContainer";
    }

    /** The stored values. */
    private VPersistentData load() {
        if (Ctx.asyncTask()) {
            return Layer.server.scheduler.onWorldAndWait(((VWorld) world).id, this::load);
        }
        PerfMonitor.countPdcLoad();
        var s = Native.scratch();
        MemorySegment sink = Native.sink(s);
        Ctx.check(
                SoulWorlds.plugin_data(Ctx.current(), s.world(Api.handle(((VWorld) world).id)), scope, x, z, sink),
                what());
        return VPersistentData.fromNbt(BinaryNbt.read(Native.sunkBytes()));
    }

    /** Writes the values back. */
    private void store(VPersistentData data) {
        if (Ctx.asyncTask()) {
            Layer.server.scheduler.onWorldAndWait(((VWorld) world).id, () -> {
                store(data);
                return null;
            });
            return;
        }
        byte[] bytes = data.isEmpty() ? new byte[0] : BinaryNbt.write(data.toNbt());
        var s = Native.scratch();
        MemorySegment raw = s.alloc(Math.max(1, bytes.length));
        MemorySegment.copy(bytes, 0, raw, java.lang.foreign.ValueLayout.JAVA_BYTE, 0, bytes.length);
        MemorySegment rec = s.alloc(SoulCore.Bytes.SIZE);
        rec.set(ADDRESS, SoulCore.Bytes.ptr, raw);
        rec.set(JAVA_LONG, SoulCore.Bytes.len, bytes.length);
        Ctx.check(
                SoulWorlds.set_plugin_data(Ctx.current(), s.world(Api.handle(((VWorld) world).id)), scope, x, z, rec),
                what());
        dirty(true);
    }

    private void change(Consumer<VPersistentData> f) {
        if (Ctx.asyncTask()) {
            Layer.server.scheduler.onWorldAndWait(((VWorld) world).id, () -> {
                change(f);
                return null;
            });
            return;
        }
        VPersistentData d = load();
        f.accept(d);
        store(d);
    }

    @Override
    protected String nbtText() {
        return load().nbtText();
    }

    @Override
    protected void putNbtText(String snbt) {
        change(d -> d.putNbtText(snbt));
    }

    @Override
    protected void removeRaw(String key) {
        NamespacedKey k = NamespacedKey.fromString(key);
        if (k != null) {
            remove(k);
        }
    }

    @Override
    protected void clearRaw() {
        store(new VPersistentData());
    }

    @Override
    public <P, C> void set(NamespacedKey key, PersistentDataType<P, C> type, C value) {
        VEntityKinds.notNull(key, "The NamespacedKey key");
        VEntityKinds.notNull(type, "The provided type");
        VEntityKinds.notNull(value, "The provided value");
        change(d -> d.set(key, type, value));
    }

    @Override
    public void remove(NamespacedKey key) {
        VEntityKinds.notNull(key, "The NamespacedKey key");
        if (Ctx.asyncTask()) {
            Layer.server.scheduler.onWorldAndWait(((VWorld) world).id, () -> {
                remove(key);
                return null;
            });
            return;
        }
        // Removing an absent key writes nothing: plugins remove markers on every block change
        // (eco), also in events whose world is lent read-only.
        VPersistentData d = load();
        if (d.has(key)) {
            d.remove(key);
            store(d);
        }
    }

    @Override
    public void readFromBytes(byte[] bytes, boolean clear) throws IOException {
        if (!clear && Ctx.asyncTask()) {
            IOException failure = Layer.server.scheduler.onWorldAndWait(((VWorld) world).id, () -> {
                try {
                    readFromBytes(bytes, false);
                    return null;
                } catch (IOException e) {
                    return e;
                }
            });
            if (failure != null) throw failure;
            return;
        }
        VPersistentData d = clear ? new VPersistentData() : load();
        d.readFromBytes(bytes, false);
        store(d);
    }

    @Override
    public <P, C> boolean has(NamespacedKey key, PersistentDataType<P, C> type) {
        return load().has(key, type);
    }

    @Override
    public boolean has(NamespacedKey key) {
        return load().has(key);
    }

    @Override
    public <P, C> C get(NamespacedKey key, PersistentDataType<P, C> type) {
        return load().get(key, type);
    }

    @Override
    public <P, C> C getOrDefault(NamespacedKey key, PersistentDataType<P, C> type, C defaultValue) {
        return load().getOrDefault(key, type, defaultValue);
    }

    @Override
    public PersistentDataType<?, ?> getPrimitiveStorageType(Key key) {
        return load().getPrimitiveStorageType(key);
    }

    @Override
    public Set<NamespacedKey> getKeys() {
        return load().getKeys();
    }

    @Override
    public boolean isEmpty() {
        return load().isEmpty();
    }

    @Override
    public void copyTo(PersistentDataContainer other, boolean replace) {
        load().copyTo(other, replace);
    }

    @Override
    public PersistentDataAdapterContext getAdapterContext() {
        return this;
    }

    @Override
    public PersistentDataContainer newPersistentDataContainer() {
        return new VPersistentData();
    }

    @Override
    public byte[] serializeToBytes() throws IOException {
        return load().serializeToBytes();
    }

    @Override
    public int getSize() {
        return load().getSize();
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof VStoredData d && d.world.equals(world) && d.scope == scope && d.x == x && d.z == z;
    }

    @Override
    public int hashCode() {
        return world.hashCode() * 31 + scope * 961 + x * 17 + z;
    }
}

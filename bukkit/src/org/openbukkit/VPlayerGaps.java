// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import java.util.Map;
import java.util.Objects;
import java.util.Queue;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.block.TileState;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.inventory.InventoryView;
import org.bukkit.map.MapView;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;

/**
 * Player methods of #588 that only talk to the player's client: fake effect and block entity
 * updates, a map sent at once, cookies asked from the client, and a data slot of the open
 * menu ({@code setWindowProperty}).
 */
public interface VPlayerGaps extends Player {
    // ----- Packets to this client only

    /** {@code update_mob_effect} of an entity, seen only by this player (Vanilla's flags: ambient, particles, icon, blend). */
    @Override
    default void sendPotionEffectChange(LivingEntity entity, PotionEffect effect) {
        Objects.requireNonNull(entity, "Entity cannot be null");
        Objects.requireNonNull(effect, "Effect cannot be null");
        int id = VMenuViews.registryId("minecraft:mob_effect", effect.getType().getKey());
        if (id < 0) {
            throw new IllegalArgumentException(
                    "Unknown effect " + effect.getType().getKey());
        }
        if (ClientApi.on()) {
            ClientApi.showEffect(
                    getUniqueId(),
                    entity.getEntityId(),
                    effect.getType().getKey().toString(),
                    effect.getAmplifier(),
                    effect.getDuration(),
                    (effect.isAmbient() ? org.openbukkit.abi.SoulEntities.EFFECT_FLAG_AMBIENT : 0)
                            | (effect.hasParticles() ? 0 : org.openbukkit.abi.SoulEntities.EFFECT_FLAG_HIDE_PARTICLES)
                            | (effect.hasIcon() ? 0 : org.openbukkit.abi.SoulEntities.EFFECT_FLAG_HIDE_ICON));
            return;
        }
        // Shown as newly added: the client blends its visuals in (8).
        int flags = (effect.isAmbient() ? 1 : 0) | (effect.hasParticles() ? 2 : 0) | (effect.hasIcon() ? 4 : 0) | 8;
        ClientPackets.send(
                getUniqueId(),
                ClientPackets.of(
                        "minecraft:update_mob_effect",
                        new ClientPackets.Buf()
                                .varInt(entity.getEntityId())
                                .varInt(id)
                                .varInt(effect.getAmplifier())
                                .varInt(effect.getDuration())
                                .u8(flags)));
    }

    @Override
    default void sendPotionEffectChangeRemove(LivingEntity entity, PotionEffectType type) {
        Objects.requireNonNull(entity, "Entity cannot be null");
        Objects.requireNonNull(type, "Type cannot be null");
        int id = VMenuViews.registryId("minecraft:mob_effect", type.getKey());
        if (id < 0) {
            throw new IllegalArgumentException("Unknown effect " + type.getKey());
        }
        if (ClientApi.on()) {
            ClientApi.hideEffect(
                    getUniqueId(), entity.getEntityId(), type.getKey().toString());
            return;
        }
        ClientPackets.send(
                getUniqueId(),
                ClientPackets.of(
                        "minecraft:remove_mob_effect",
                        new ClientPackets.Buf().varInt(entity.getEntityId()).varInt(id)));
    }

    /** {@code block_entity_data} with the tile state's data at the location, seen only by this player. */
    @Override
    default void sendBlockUpdate(Location location, TileState tileState) {
        Objects.requireNonNull(location, "Location cannot be null");
        Objects.requireNonNull(tileState, "TileState cannot be null");
        if (!(tileState instanceof VTileState t)) {
            throw new IllegalArgumentException("Not a tile state of the Open Bukkit Layer: " + tileState);
        }
        Map<String, Object> data = new java.util.LinkedHashMap<>(t.nbt());
        Object type = data.remove("id");
        int typeId = type instanceof String s
                ? VMenuViews.registryId("minecraft:block_entity_type", NamespacedKey.fromString(s))
                : -1;
        if (typeId < 0) {
            throw new IllegalArgumentException("A tile state without a block entity type: " + tileState);
        }
        data.remove("x");
        data.remove("y");
        data.remove("z");
        byte[] named = BinaryNbt.write(data);
        if (ClientApi.on()) {
            ClientApi.showBlockEntity(getUniqueId(), location, (String) type, named);
            return;
        }
        ClientPackets.Buf b = new ClientPackets.Buf().i64(blockPos(location)).varInt(typeId);
        // Network NBT: the root's type byte without its name.
        b.u8(named[0]);
        b.out.write(named, 3, named.length - 3);
        ClientPackets.send(getUniqueId(), ClientPackets.of("minecraft:block_entity_data", b));
    }

    private static long blockPos(Location l) {
        return ((long) (l.getBlockX() & 0x3FFFFFF) << 38)
                | ((long) (l.getBlockZ() & 0x3FFFFFF) << 12)
                | (l.getBlockY() & 0xFFF);
    }

    @Override
    default void sendMap(MapView map) {
        Objects.requireNonNull(map, "Map cannot be null");
        if (!(map instanceof VMapView v)) {
            throw new IllegalArgumentException("Not a map of the Open Bukkit Layer: " + map);
        }
        v.sendTo(this);
    }

    // ----- Cookies

    /**
     * Asks the client for its cookie under {@code key}; completes with its bytes, or null when it
     * has none (as Paper's). The answer is taken from the server's packets, never handled there.
     */
    @Override
    default CompletableFuture<byte[]> retrieveCookie(NamespacedKey key) {
        Objects.requireNonNull(key, "Cookie key cannot be null");
        CompletableFuture<byte[]> future = new CompletableFuture<>();
        Cookies.listen();
        Cookies.PENDING
                .computeIfAbsent(getUniqueId(), k -> new ConcurrentHashMap<>())
                .computeIfAbsent(key.toString(), k -> new ConcurrentLinkedQueue<>())
                .add(future);
        if (Cookies.NATIVE) {
            var s = org.openbukkit.jvm.Native.scratch();
            int status = org.openbukkit.abi.SoulClient.request_cookie(
                    org.openbukkit.jvm.Native.plugin, s.uuid(getUniqueId()), s.str(key.toString()));
            if (status != org.openbukkit.abi.SoulCore.STATUS_OK) {
                Cookies.PENDING
                        .getOrDefault(getUniqueId(), Map.of())
                        .getOrDefault(key.toString(), new ConcurrentLinkedQueue<>())
                        .remove(future);
                future.completeExceptionally(new IllegalStateException(
                        status == org.openbukkit.abi.SoulCore.STATUS_NOT_FOUND
                                ? "Player is not online"
                                : org.openbukkit.jvm.Native.lastError()));
            }
            return future;
        }
        if (!ClientPackets.send(
                getUniqueId(),
                ClientPackets.of("minecraft:cookie_request", new ClientPackets.Buf().string(key.toString())))) {
            Cookies.PENDING
                    .getOrDefault(getUniqueId(), Map.of())
                    .getOrDefault(key.toString(), new ConcurrentLinkedQueue<>())
                    .remove(future);
            future.completeExceptionally(new IllegalStateException("Player is not online"));
        }
        return future;
    }

    /** The cookie requests waiting for their answer, by player and key. */
    final class Cookies {
        private Cookies() {}

        static final Map<UUID, Map<String, Queue<CompletableFuture<byte[]>>>> PENDING = new ConcurrentHashMap<>();
        private static volatile boolean listening;
        /** Vanilla's longest cookie payload. */
        private static final int MAX_PAYLOAD = 5120;

        /**
         * Whether the server asks for cookies itself (soulshale.client 1.1) and answers with
         * {@code COOKIE_RESPONSE}; else the layer sends the request and reads the answer packet.
         */
        static final boolean NATIVE = org.openbukkit.abi.SoulClient.available()
                && org.openbukkit.abi.SoulClient.hostMinor() >= 1
                && ServerStateEvents.NATIVE;

        /** Ends the requests of a player who left: no answer comes any more. */
        static void forget(UUID player) {
            Map<String, Queue<CompletableFuture<byte[]>>> waiting = PENDING.remove(player);
            if (waiting != null) {
                waiting.values()
                        .forEach(queue -> queue.forEach(future ->
                                future.completeExceptionally(new IllegalStateException("Player is not online"))));
            }
        }

        static synchronized void listen() {
            if (listening) {
                return;
            }
            listening = true;
            if (NATIVE) {
                subscribe();
                return;
            }
            ServerPackets.listen(
                    org.openbukkit.abi.SoulNetwork.PACKET_STATE_PLAY,
                    org.openbukkit.abi.SoulNetwork.PACKET_DIRECTION_SERVERBOUND,
                    "minecraft:cookie_response",
                    Cookies::answer);
        }

        /** Subscribes the concurrent {@code COOKIE_RESPONSE} handler. */
        private static void subscribe() {
            var upcall =
                    org.openbukkit.jvm.Native.upcall(Cookies.class, "event", org.openbukkit.abi.SoulEvents.Fn.EventFn);
            try (java.lang.foreign.Arena arena = java.lang.foreign.Arena.ofConfined()) {
                var spec = arena.allocate(org.openbukkit.abi.SoulEvents.SubscribeSpec.LAYOUT);
                var out = arena.allocate(java.lang.foreign.ValueLayout.JAVA_LONG);
                spec.set(java.lang.foreign.ValueLayout.JAVA_INT, org.openbukkit.abi.SoulEvents.SubscribeSpec.size, (int)
                        org.openbukkit.abi.SoulEvents.SubscribeSpec.SIZE);
                spec.set(
                        java.lang.foreign.ValueLayout.JAVA_INT,
                        org.openbukkit.abi.SoulEvents.SubscribeSpec.kind,
                        org.openbukkit.abi.SoulEvents.EVENT_COOKIE_RESPONSE);
                spec.set(
                        java.lang.foreign.ValueLayout.JAVA_INT,
                        org.openbukkit.abi.SoulEvents.SubscribeSpec.priority,
                        org.openbukkit.abi.SoulCore.PRIORITY_LOWEST);
                spec.set(
                        java.lang.foreign.ValueLayout.JAVA_INT,
                        org.openbukkit.abi.SoulEvents.SubscribeSpec.flags,
                        org.openbukkit.abi.SoulEvents.SUBSCRIBE_FLAG_CONCURRENT);
                spec.set(
                        java.lang.foreign.ValueLayout.ADDRESS, org.openbukkit.abi.SoulEvents.SubscribeSpec.run, upcall);
                spec.set(
                        java.lang.foreign.ValueLayout.ADDRESS,
                        org.openbukkit.abi.SoulEvents.SubscribeSpec.drop,
                        java.lang.foreign.MemorySegment.NULL);
                spec.set(
                        java.lang.foreign.ValueLayout.ADDRESS,
                        org.openbukkit.abi.SoulEvents.SubscribeSpec.user,
                        java.lang.foreign.MemorySegment.NULL);
                org.openbukkit.abi.SoulEvents.subscribe(org.openbukkit.jvm.Native.plugin, spec, out);
            }
        }

        /** {@code COOKIE_RESPONSE}: completes the oldest request of the player for the key. */
        private static int event(
                java.lang.foreign.MemorySegment user,
                java.lang.foreign.MemorySegment ctx,
                java.lang.foreign.MemorySegment header) {
            try {
                var e = header.reinterpret(org.openbukkit.abi.SoulEvents.CookieEvent.SIZE);
                UUID player = Events.uuid(e, org.openbukkit.abi.SoulEvents.CookieEvent.player);
                String key = Events.str(e, org.openbukkit.abi.SoulEvents.CookieEvent.key);
                byte[] payload = null;
                if (e.get(java.lang.foreign.ValueLayout.JAVA_INT, org.openbukkit.abi.SoulEvents.CookieEvent.present)
                        != 0) {
                    var bytes = e.asSlice(
                            org.openbukkit.abi.SoulEvents.CookieEvent.value, org.openbukkit.abi.SoulCore.Bytes.SIZE);
                    long len =
                            bytes.get(java.lang.foreign.ValueLayout.JAVA_LONG, org.openbukkit.abi.SoulCore.Bytes.len);
                    payload = bytes.get(java.lang.foreign.ValueLayout.ADDRESS, org.openbukkit.abi.SoulCore.Bytes.ptr)
                            .reinterpret(len)
                            .toArray(java.lang.foreign.ValueLayout.JAVA_BYTE);
                }
                Map<String, Queue<CompletableFuture<byte[]>>> byKey = PENDING.get(player);
                Queue<CompletableFuture<byte[]>> waiting = byKey == null ? null : byKey.get(key);
                CompletableFuture<byte[]> f = waiting == null ? null : waiting.poll();
                if (f != null) {
                    f.complete(payload);
                }
            } catch (Throwable t) {
                org.openbukkit.jvm.Native.log(
                        org.openbukkit.abi.SoulCore.LOG_LEVEL_ERROR,
                        "Cookie answer dispatch failed: " + org.openbukkit.jvm.Native.trace(t));
            }
            return org.openbukkit.abi.SoulCore.STATUS_OK;
        }

        /** {@code cookie_response}: the key, then the payload when the client has one. */
        private static byte[] answer(long connection, UUID player, String address, byte[] body) {
            ServerPackets.Reader r = new ServerPackets.Reader(body);
            r.varInt();
            String key = r.string(32767);
            byte[] payload = null;
            if (r.u8() != 0) {
                int len = r.varInt();
                if (len < 0 || len > MAX_PAYLOAD || r.at + len > body.length) {
                    return null;
                }
                payload = java.util.Arrays.copyOfRange(body, r.at, r.at + len);
            }
            Map<String, Queue<CompletableFuture<byte[]>>> byKey = PENDING.get(player);
            Queue<CompletableFuture<byte[]>> waiting = byKey == null ? null : byKey.get(key);
            CompletableFuture<byte[]> f = waiting == null ? null : waiting.poll();
            if (f == null) {
                // Not asked by a plugin: the server's own handling (it never asks).
                return null;
            }
            f.complete(payload);
            return ServerPackets.CANCEL;
        }
    }

    // ----- The open menu

    /** A data slot of the open menu (furnace progress, enchantment costs, ...) when the menu is of the property's type. */
    @Override
    default boolean setWindowProperty(InventoryView.Property prop, int value) {
        Objects.requireNonNull(prop, "Property cannot be null");
        InventoryView view = getOpenInventory();
        if (view.getType() != prop.getType()) {
            return false;
        }
        VMenuViews.setData((VPlayer) this, prop.getId(), value);
        return true;
    }

    // ----- Player state of entities 1.8

    @Override
    default int getExpCooldown() {
        return (int) VEntityTraits.number(this, VEntityTraits.PLAYER_EXP_COOLDOWN, "Player.getExpCooldown");
    }

    @Override
    default void setExpCooldown(int ticks) {
        PaperRefusals.syncEvent("PlayerExpCooldownChangeEvent");
        ticks = ApiEvents.expCooldown(this, ticks);
        VEntityTraits.set(this, VEntityTraits.PLAYER_EXP_COOLDOWN, ticks, "Player.setExpCooldown");
    }

    /** Since the player's last action (moving, clicking, chatting), as the idle timeout counts. */
    @Override
    default java.time.Duration getIdleDuration() {
        return java.time.Duration.ofMillis(
                (long) VEntityTraits.number(this, VEntityTraits.PLAYER_IDLE_MILLIS, "Player.getIdleDuration"));
    }

    @Override
    default void resetIdleDuration() {
        VEntityTraits.set(this, VEntityTraits.PLAYER_IDLE_MILLIS, 0, "Player.resetIdleDuration");
    }

    @Override
    default boolean isTransferred() {
        return VEntityTraits.flag(this, VEntityTraits.PLAYER_TRANSFERRED, "Player.isTransferred");
    }

    @Override
    default void setDeathScreenScore(int score) {
        ((VPlayer) this).set(VEntityTraits.PLAYER_DEATH_SCORE, score);
    }

    /** {@code TRUE}: fall damage also while flying; {@code FALSE} and {@code NOT_SET}: Vanilla's (none). */
    @Override
    default void setFlyingFallDamage(net.kyori.adventure.util.TriState flyingFallDamage) {
        Objects.requireNonNull(flyingFallDamage, "flyingFallDamage cannot be null");
        int v = switch (flyingFallDamage) {
            case TRUE -> 1;
            case FALSE -> 0;
            case NOT_SET -> -1;
        };
        VEntityTraits.set(this, VEntityTraits.PLAYER_FLYING_FALL_DAMAGE, v, "Player.setFlyingFallDamage");
    }

    @Override
    default net.kyori.adventure.util.TriState hasFlyingFallDamage() {
        int v = (int) VEntityTraits.number(this, VEntityTraits.PLAYER_FLYING_FALL_DAMAGE, "Player.hasFlyingFallDamage");
        return v < 0 ? net.kyori.adventure.util.TriState.NOT_SET : net.kyori.adventure.util.TriState.byBoolean(v != 0);
    }

    /** As Paper: -1 drops the player's own view distance, its world's applies again. */
    @Override
    default void setViewDistance(int viewDistance) {
        if (viewDistance != -1 && (viewDistance < 2 || viewDistance > 32)) {
            throw new IllegalArgumentException("View distance " + viewDistance + " is out of range of [2, 32]");
        }
        VEntityTraits.need("Player.setViewDistance");
        ((VPlayer) this).set(VEntityTraits.PLAYER_VIEW_DISTANCE, viewDistance);
    }

    /**
     * Paper's send view distance: the chunks the client gets. Soulshale sends a player the chunks
     * of its own view distance, so this sets that ({@link #setViewDistance}).
     */
    @Override
    default void setSendViewDistance(int viewDistance) {
        if (viewDistance != -1 && (viewDistance < 2 || viewDistance > 32)) {
            throw new IllegalArgumentException("Send view distance " + viewDistance + " is out of range of [2, 32]");
        }
        VEntityTraits.need("Player.setSendViewDistance");
        ((VPlayer) this).set(VEntityTraits.PLAYER_VIEW_DISTANCE, viewDistance);
    }

    /** As Paper: -1 drops the player's own simulation distance, its world's applies again. */
    @Override
    default void setSimulationDistance(int simulationDistance) {
        if (simulationDistance != -1 && (simulationDistance < 2 || simulationDistance > 32)) {
            throw new IllegalArgumentException(
                    "Simulation distance " + simulationDistance + " is out of range of [2, 32]");
        }
        VEntityTraits.need("Player.setSimulationDistance");
        ((VPlayer) this).set(VEntityTraits.PLAYER_SIMULATION_DISTANCE, simulationDistance);
    }

    @Override
    default org.bukkit.entity.FishHook getFishHook() {
        UUID id = VEntityTraits.uuid(this, VEntityTraits.PLAYER_FISHING, "HumanEntity.getFishHook");
        return id != null && VEntityKinds.entity(id) instanceof org.bukkit.entity.FishHook h ? h : null;
    }

    @Override
    default boolean breakBlock(org.bukkit.block.Block block) {
        if (block == null) throw new IllegalArgumentException("Block cannot be null");
        if (this instanceof VPlayer player && !player.there()) return false;
        if (block.getWorld() != getWorld()) throw new IllegalArgumentException("Cannot break blocks across worlds");
        PaperRefusals.syncEvent("BlockBreakEvent");
        if (block.getType().isAir()) {
            // Paper asks the break event for air too, which then breaks nothing.
            if (this instanceof org.bukkit.entity.Player p)
                Layer.server.pluginManager.fire(new org.bukkit.event.block.BlockBreakEvent(block, p));
            return false;
        }
        return NativeBatch.breakBlock(
                (VWorld) block.getWorld(), block.getX(), block.getY(), block.getZ(), getUniqueId());
    }

    @Override
    default void setLastDeathLocation(Location location) {
        if (location != null && location.getWorld() == null) {
            throw new IllegalArgumentException("Location has no world");
        }
        Location copy = location == null ? null : location.clone();
        ((VPlayer) this)
                .change(() -> VEntityTraits.act(
                        this,
                        VEntityTraits.SET_LAST_DEATH,
                        0,
                        copy == null ? null : copy.getWorld().getUID(),
                        copy,
                        "HumanEntity.setLastDeathLocation"));
    }

    /** Paper's: a rocket of the item (an empty one: a plain rocket) boosts the player as when it is used while gliding. */
    @Override
    default org.bukkit.entity.Firework fireworkBoost(org.bukkit.inventory.ItemStack fireworkItemStack) {
        PaperRefusals.ENTITY_ADD.check();
        Objects.requireNonNull(fireworkItemStack, "fireworkItemStack must not be null");
        VEntityTraits.need("HumanEntity.fireworkBoost");
        Map<String, Object> nbt = new java.util.LinkedHashMap<>();
        if (!fireworkItemStack.isEmpty()) {
            nbt.put("FireworksItem", VEntityKinds.itemNbt(fireworkItemStack));
        }
        nbt.put("Owner", VEntityKinds.uuidNbt(getUniqueId()));
        org.bukkit.entity.Firework rocket = (org.bukkit.entity.Firework) ((VWorld) getWorld())
                .spawnType(getLocation(), org.bukkit.entity.EntityType.FIREWORK_ROCKET, Snbt.write(nbt));
        VEntityTraits.act(rocket, VEntityTraits.FIREWORK_ATTACH, 0, getUniqueId(), null, "HumanEntity.fireworkBoost");
        return rocket;
    }

    // ----- Shoulder entities (parrots): their saved data on the player

    /** The parrot on a shoulder as the player's data keeps it ({@code ShoulderEntityLeft/Right}), as an entity outside the world. */
    private org.bukkit.entity.Entity shoulder(int side, String what) {
        VEntityTraits.need(what);
        Object raw = VEntityKinds.nbt(this).get(side == 0 ? "ShoulderEntityLeft" : "ShoulderEntityRight");
        if (!(raw instanceof Map<?, ?> m) || m.isEmpty()) {
            return null;
        }
        Map<String, Object> nbt = new java.util.LinkedHashMap<>();
        m.forEach((k, v) -> nbt.put(String.valueOf(k), v));
        org.bukkit.NamespacedKey key =
                nbt.remove("id") instanceof String id ? org.bukkit.NamespacedKey.fromString(id) : null;
        org.bukkit.entity.EntityType type = key == null ? null : org.bukkit.Registry.ENTITY_TYPE.get(key);
        if (type == null) {
            return null;
        }
        nbt.remove("Pos");
        nbt.remove("UUID");
        return VWorldGaps.Unspawned.create((VWorld) getWorld(), type, getLocation(), nbt);
    }

    private void setShoulder(int side, org.bukkit.entity.Entity entity, String what) {
        if (entity != null) PaperRefusals.syncEvent("EntityRemoveEvent");
        VEntityTraits.act(
                this, VEntityTraits.SET_SHOULDER, side, entity == null ? null : entity.getUniqueId(), null, what);
    }

    private org.bukkit.entity.Entity release(int side, String what) {
        PaperRefusals.ENTITY_ADD.check();
        UUID id = VEntityTraits.actUuid(this, VEntityTraits.RELEASE_SHOULDER, side, null, null, what);
        return id == null ? null : VEntityKinds.entity(id);
    }

    @Override
    default org.bukkit.entity.Entity getShoulderEntityLeft() {
        return shoulder(0, "HumanEntity.getShoulderEntityLeft");
    }

    @Override
    default void setShoulderEntityLeft(org.bukkit.entity.Entity entity) {
        setShoulder(0, entity, "HumanEntity.setShoulderEntityLeft");
    }

    @Override
    default org.bukkit.entity.Entity releaseLeftShoulderEntity() {
        return release(0, "HumanEntity.releaseLeftShoulderEntity");
    }

    @Override
    default org.bukkit.entity.Entity getShoulderEntityRight() {
        return shoulder(1, "HumanEntity.getShoulderEntityRight");
    }

    @Override
    default void setShoulderEntityRight(org.bukkit.entity.Entity entity) {
        setShoulder(1, entity, "HumanEntity.setShoulderEntityRight");
    }

    @Override
    default org.bukkit.entity.Entity releaseRightShoulderEntity() {
        return release(1, "HumanEntity.releaseRightShoulderEntity");
    }
}

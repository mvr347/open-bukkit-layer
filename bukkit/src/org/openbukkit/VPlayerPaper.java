// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;

import io.papermc.paper.connection.PlayerGameConnection;
import io.papermc.paper.entity.PlayerPostEffects;
import java.lang.foreign.MemorySegment;
import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.SequencedCollection;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;
import net.kyori.adventure.key.Key;
import org.bukkit.Chunk;
import org.bukkit.entity.Player;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.Damageable;
import org.openbukkit.abi.SoulCore;
import org.openbukkit.abi.SoulEntities;
import org.openbukkit.abi.SoulPlayers;
import org.openbukkit.jvm.Native;

/**
 * Player methods of #692 on top of {@link VPlayer}: the warden warnings, enchantment seed and win
 * screen as the server keeps them, the attack cooldown, flying ticks, riptide, post effects and
 * the combat tracker (entities 1.11); the chunks the client has and the address it connected to
 * (players 1.8); mending with experience and the play connection.
 */
public interface VPlayerPaper extends Player, VEntityCombat.KCombat, VEntityCombat.KFrictional {
    // ----- Saved player state

    @Override
    default void setWardenWarningLevel(int warningLevel) {
        ((VPlayer) this)
                .change(() -> NativeProps.setProp(
                        this, SoulEntities.PROP_PLAYER_WARDEN_LEVEL, warningLevel, "Player.setWardenWarningLevel"));
    }

    @Override
    default void setWardenWarningCooldown(int cooldown) {
        ((VPlayer) this)
                .change(() -> NativeProps.setProp(
                        this, SoulEntities.PROP_PLAYER_WARDEN_COOLDOWN, cooldown, "Player.setWardenWarningCooldown"));
    }

    @Override
    default void setWardenTimeSinceLastWarning(int time) {
        ((VPlayer) this)
                .change(() -> NativeProps.setProp(
                        this,
                        SoulEntities.PROP_PLAYER_WARDEN_SINCE_WARNING,
                        time,
                        "Player.setWardenTimeSinceLastWarning"));
    }

    /** Vanilla's {@code WardenSpawnTracker.increaseWarningLevel}: at most level 4, with the cooldown. */
    @Override
    default void increaseWardenWarningLevel() {
        ((VPlayer) this)
                .change(() -> NativeProps.act(
                        this,
                        SoulEntities.ENTITY_ACTION_WARDEN_WARN,
                        0,
                        null,
                        null,
                        "Player.increaseWardenWarningLevel"));
    }

    @Override
    default void setEnchantmentSeed(int seed) {
        ((VPlayer) this)
                .change(() -> NativeProps.setProp(
                        this, SoulEntities.PROP_PLAYER_ENCHANTMENT_SEED, seed, "Player.setEnchantmentSeed"));
    }

    @Override
    default void setHasSeenWinScreen(boolean hasSeenWinScreen) {
        ((VPlayer) this)
                .change(() -> NativeProps.setProp(
                        this,
                        SoulEntities.PROP_PLAYER_SEEN_CREDITS,
                        hasSeenWinScreen ? 1 : 0,
                        "Player.setHasSeenWinScreen"));
    }

    // ----- Combat and movement

    /** {@code resetAttackStrengthTicker}: the next attack charges from zero. */
    @Override
    default void resetCooldown() {
        NativeProps.act(this, SoulEntities.ENTITY_ACTION_RESET_ATTACK_STRENGTH, 0, null, null, "Player.resetCooldown");
    }

    /** The ticks the server counts the player floating in the air (its flight kick) start again. */
    @Override
    default void resetFlyingTicks() {
        NativeProps.act(this, SoulEntities.ENTITY_ACTION_RESET_FLYING_TICKS, 0, null, null, "Player.resetFlyingTicks");
    }

    /** {@code startAutoSpinAttack(duration, damage, item)}: a riptide spin as with the trident. */
    @Override
    default void startRiptideAttack(int duration, float attackStrength, ItemStack attackItem) {
        PaperRefusals.ENTITY_ADD.check();
        if (duration <= 0) {
            throw new IllegalArgumentException("Duration must be greater than 0");
        }
        if (attackStrength < 0) {
            throw new IllegalArgumentException("Attack strength must not be negative");
        }
        java.util.Map<String, Object> data = new java.util.LinkedHashMap<>();
        data.put("damage", attackStrength);
        if (attackItem != null && !attackItem.isEmpty()) {
            data.put("item", VEntityKinds.itemNbt(attackItem));
        }
        NativeProps.act(
                this,
                SoulEntities.ENTITY_ACTION_RIPTIDE,
                duration,
                null,
                Snbt.write(data),
                "HumanEntity.startRiptideAttack");
    }

    /**
     * Vanilla's {@code ExperienceOrb.repairPlayerItems}: a random equipped item that is damaged and
     * has an enchantment repairing with experience (mending) is repaired; the experience left.
     */
    @Override
    default int applyMending(int amount) {
        if (amount <= 0) {
            return amount;
        }
        List<EquipmentSlot> slots = new ArrayList<>();
        List<Double> factors = new ArrayList<>();
        for (EquipmentSlot slot : PLAYER_SLOTS) {
            ItemStack item = getEquipment().getItem(slot);
            double factor = Mending.factor(item, slot);
            if (factor > 0 && item.getItemMeta() instanceof Damageable d && d.hasDamage()) {
                slots.add(slot);
                factors.add(factor);
            }
        }
        if (slots.isEmpty()) {
            return amount;
        }
        int pick = ThreadLocalRandom.current().nextInt(slots.size());
        EquipmentSlot slot = slots.get(pick);
        ItemStack item = getEquipment().getItem(slot);
        Damageable meta = (Damageable) item.getItemMeta();
        int repairable = (int) (amount * factors.get(pick));
        int repaired = Math.min(repairable, meta.getDamage());
        meta.setDamage(meta.getDamage() - repaired);
        item.setItemMeta(meta);
        getEquipment().setItem(slot, item);
        if (repaired > 0 && repairable > 0) {
            int left = amount - repaired * amount / repairable;
            return left > 0 ? applyMending(left) : 0;
        }
        return 0;
    }

    /** The slots a player wears or holds items in. */
    EquipmentSlot[] PLAYER_SLOTS = {
        EquipmentSlot.HAND,
        EquipmentSlot.OFF_HAND,
        EquipmentSlot.FEET,
        EquipmentSlot.LEGS,
        EquipmentSlot.CHEST,
        EquipmentSlot.HEAD
    };

    /** The {@code repair_with_xp} effect of the enchantments in their data pack entries. */
    final class Mending {
        private Mending() {}

        /** The durability one experience point repairs on {@code item} in {@code slot}; 0 without the effect. */
        static double factor(ItemStack item, EquipmentSlot slot) {
            if (item == null || item.isEmpty()) {
                return 0;
            }
            double factor = 0;
            for (var e : item.getEnchantments().entrySet()) {
                com.google.gson.JsonObject entry = VWorld.registryEntry(
                        "minecraft:enchantment", e.getKey().getKey().toString());
                if (!(entry.get("effects") instanceof com.google.gson.JsonObject effects)
                        || !(effects.get("minecraft:repair_with_xp") instanceof com.google.gson.JsonArray list)
                        || !inSlots(entry.get("slots"), slot)) {
                    continue;
                }
                double value = 1;
                boolean any = false;
                for (var x : list) {
                    if (x instanceof com.google.gson.JsonObject c
                            && !c.has("requirements")
                            && c.get("effect") instanceof com.google.gson.JsonObject effect) {
                        value = apply(effect, value, e.getValue());
                        any = true;
                    }
                }
                if (any) {
                    factor = factor == 0 ? value : factor * value;
                }
            }
            return factor;
        }

        /** A value effect ({@code multiply}, {@code add}, {@code set}) on {@code v} at an enchantment level. */
        private static double apply(com.google.gson.JsonObject effect, double v, int level) {
            String type = effect.get("type") instanceof com.google.gson.JsonPrimitive p ? p.getAsString() : "";
            return switch (type) {
                case "minecraft:multiply" -> v * levelValue(effect.get("factor"), level);
                case "minecraft:add" -> v + levelValue(effect.get("value"), level);
                case "minecraft:set" -> levelValue(effect.get("value"), level);
                default -> v;
            };
        }

        /** A level based value: a number or a {@code linear} one. */
        private static double levelValue(com.google.gson.JsonElement e, int level) {
            if (e instanceof com.google.gson.JsonPrimitive p && p.isNumber()) {
                return p.getAsDouble();
            }
            if (e instanceof com.google.gson.JsonObject o && o.get("base") != null) {
                double above = o.get("per_level_above_first") != null
                        ? o.get("per_level_above_first").getAsDouble()
                        : 0;
                return o.get("base").getAsDouble() + above * (level - 1);
            }
            return 1;
        }

        /** Whether an enchantment's slot groups hold a slot. */
        private static boolean inSlots(com.google.gson.JsonElement slots, EquipmentSlot slot) {
            List<String> groups = new ArrayList<>();
            if (slots instanceof com.google.gson.JsonArray a) {
                a.forEach(x -> groups.add(x.getAsString()));
            } else if (slots instanceof com.google.gson.JsonPrimitive p) {
                groups.add(p.getAsString());
            }
            for (String g : groups) {
                boolean in = switch (g) {
                    case "any" -> true;
                    case "hand" -> slot == EquipmentSlot.HAND || slot == EquipmentSlot.OFF_HAND;
                    case "mainhand" -> slot == EquipmentSlot.HAND;
                    case "offhand" -> slot == EquipmentSlot.OFF_HAND;
                    case "armor" ->
                        slot == EquipmentSlot.HEAD
                                || slot == EquipmentSlot.CHEST
                                || slot == EquipmentSlot.LEGS
                                || slot == EquipmentSlot.FEET
                                || slot == EquipmentSlot.BODY;
                    case "head" -> slot == EquipmentSlot.HEAD;
                    case "chest" -> slot == EquipmentSlot.CHEST;
                    case "legs" -> slot == EquipmentSlot.LEGS;
                    case "feet" -> slot == EquipmentSlot.FEET;
                    case "body" -> slot == EquipmentSlot.BODY;
                    case "saddle" -> slot == EquipmentSlot.SADDLE;
                    default -> false;
                };
                if (in) {
                    return true;
                }
            }
            return false;
        }
    }

    // ----- Post effects (the client's shader, as {@code /soulshale} and the spectator camera set it)

    @Override
    default PlayerPostEffects postEffects() {
        NativeProps.entities("Player.postEffects");
        Player self = this;
        return new PlayerPostEffects() {
            private List<Key> current() {
                String text =
                        NativeProps.actText(self, SoulEntities.ENTITY_ACTION_POST_EFFECTS, "PlayerPostEffects.values");
                List<Key> out = new ArrayList<>();
                for (String k : text.split(",")) {
                    if (!k.isEmpty()) {
                        out.add(Key.key(k));
                    }
                }
                return out;
            }

            private boolean write(SequencedCollection<Key> keys) {
                StringBuilder b = new StringBuilder();
                for (Key k : keys) {
                    b.append(b.isEmpty() ? "" : ",").append(k.asString());
                }
                return NativeProps.act(
                                        self,
                                        SoulEntities.ENTITY_ACTION_SET_POST_EFFECTS,
                                        0,
                                        null,
                                        b.toString(),
                                        "PlayerPostEffects.set")
                                .get(JAVA_LONG, SoulCore.Value.i)
                        != 0;
            }

            @Override
            public List<Key> values() {
                return Collections.unmodifiableList(current());
            }

            @Override
            public boolean set(SequencedCollection<Key> keys) {
                VEntityKinds.notNull(keys, "keys");
                return write(new ArrayList<>(new LinkedHashSet<>(keys)));
            }

            @Override
            public boolean add(Key key) {
                VEntityKinds.notNull(key, "key");
                List<Key> keys = current();
                if (keys.contains(key)) {
                    return false;
                }
                keys.add(key);
                return write(keys);
            }

            @Override
            public boolean remove(Key key) {
                List<Key> keys = current();
                return keys.remove(key) && write(keys);
            }

            @Override
            public boolean clear() {
                return !current().isEmpty() && write(List.of());
            }

            /** The effects go to the client with each change already. */
            @Override
            public void update() {
                write(current());
            }
        };
    }

    // ----- Chunks the client has

    @Override
    default Set<Long> getSentChunkKeys() {
        PaperRefusals.SENT_CHUNKS.check();
        NativeProps.players("Player.getSentChunkKeys");
        Set<Long> keys = new HashSet<>();
        var s = Native.scratch();
        MemorySegment id = s.uuid(getUniqueId());
        Ctx.check(
                Native.forEach(
                        sink -> SoulPlayers.sent_chunks(Ctx.current(), id, sink),
                        item -> keys.add(item.reinterpret(8).get(JAVA_LONG, 0))),
                "Player.getSentChunkKeys");
        return keys;
    }

    @Override
    default Set<Chunk> getSentChunks() {
        Set<Chunk> out = new HashSet<>();
        for (long key : getSentChunkKeys()) {
            out.add(getWorld().getChunkAt((int) key, (int) (key >> 32), false));
        }
        return out;
    }

    @Override
    default boolean isChunkSent(long chunkKey) {
        return getSentChunkKeys().contains(chunkKey);
    }

    // ----- The connection

    /** The host and port the client connected to (its handshake). */
    @Override
    default InetSocketAddress getVirtualHost() {
        if (((VPlayer) this).answersKept()) {
            return ((VPlayer) this).finalVirtualHost();
        }
        if (!VEntityBase.there(this) || !NativeProps.hasPlayers()) {
            return null;
        }
        var s = Native.scratch();
        String[] host = new String[1];
        int status = Native.forEach(sink -> SoulPlayers.client(Native.plugin, s.uuid(getUniqueId()), sink), info -> {
            int size = info.get(JAVA_INT, SoulPlayers.ClientInfo.size);
            // As the client sent it, like Paper; an older server has only the plain address.
            if (size >= SoulPlayers.ClientInfo.handshake_host + SoulCore.Str.SIZE) {
                host[0] = Native.string(info.asSlice(SoulPlayers.ClientInfo.handshake_host, SoulCore.Str.SIZE));
            } else if (size >= SoulPlayers.ClientInfo.virtual_host + SoulCore.Str.SIZE) {
                host[0] = Native.string(info.asSlice(SoulPlayers.ClientInfo.virtual_host, SoulCore.Str.SIZE));
            }
        });
        String h = host[0];
        Ctx.check(status, "Player.getVirtualHost");
        ((VPlayer) this).requireSession();
        return h == null ? null : ServerPing.virtualHost(h);
    }

    @Override
    default PlayerGameConnection getConnection() {
        return VGameConnection.of(this);
    }
}

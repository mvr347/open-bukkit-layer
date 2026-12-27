// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;
import static org.openbukkit.Events.str;
import static org.openbukkit.Events.uuid;
import static org.openbukkit.Events.world;
import static org.openbukkit.WorldEvents.block;
import static org.openbukkit.WorldEvents.pos;

import com.destroystokyo.paper.event.block.BeaconEffectEvent;
import com.destroystokyo.paper.event.block.BlockDestroyEvent;
import io.papermc.paper.event.block.BeaconActivatedEvent;
import io.papermc.paper.event.block.BeaconDeactivatedEvent;
import io.papermc.paper.event.block.BellRevealRaiderEvent;
import io.papermc.paper.event.block.BlockBreakBlockEvent;
import io.papermc.paper.event.block.BlockBreakProgressUpdateEvent;
import io.papermc.paper.event.block.BlockFailedDispenseEvent;
import io.papermc.paper.event.block.BlockPreDispenseEvent;
import io.papermc.paper.event.block.CompostItemEvent;
import io.papermc.paper.event.block.DragonEggFormEvent;
import io.papermc.paper.event.block.PlayerShearBlockEvent;
import io.papermc.paper.event.block.TargetHitEvent;
import io.papermc.paper.event.block.VaultChangeStateEvent;
import io.papermc.paper.event.entity.EntityCompostItemEvent;
import io.papermc.paper.event.entity.EntityIgniteEvent;
import java.lang.foreign.MemorySegment;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.bukkit.GameEvent;
import org.bukkit.Instrument;
import org.bukkit.NamespacedKey;
import org.bukkit.Note;
import org.bukkit.Registry;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.BlockState;
import org.bukkit.block.data.type.Vault;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Raider;
import org.bukkit.event.Event;
import org.bukkit.event.EventPriority;
import org.bukkit.event.block.BellResonateEvent;
import org.bukkit.event.block.BellRingEvent;
import org.bukkit.event.block.BlockCanBuildEvent;
import org.bukkit.event.block.BlockDamageAbortEvent;
import org.bukkit.event.block.BlockDamageEvent;
import org.bukkit.event.block.BlockDispenseArmorEvent;
import org.bukkit.event.block.BlockDispenseLootEvent;
import org.bukkit.event.block.BlockPhysicsEvent;
import org.bukkit.event.block.BlockRedstoneEvent;
import org.bukkit.event.block.BlockShearEntityEvent;
import org.bukkit.event.block.CauldronLevelChangeEvent;
import org.bukkit.event.block.EntityBlockFormEvent;
import org.bukkit.event.block.FluidLevelChangeEvent;
import org.bukkit.event.block.MoistureChangeEvent;
import org.bukkit.event.block.NotePlayEvent;
import org.bukkit.event.block.SculkBloomEvent;
import org.bukkit.event.block.SpongeAbsorbEvent;
import org.bukkit.event.block.TNTPrimeEvent;
import org.bukkit.event.block.VaultDisplayItemEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.RegisteredListener;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.openbukkit.abi.SoulCore;
import org.openbukkit.abi.SoulEvents;
import org.openbukkit.jvm.Native;

/**
 * Native block events of ABI 1.2 → Bukkit and Paper block events: redstone, note blocks, bells,
 * TNT, sponges, cauldrons, physics, digging, dispensers, vibrations, vaults, beacons, targets,
 * composters and more.
 */
final class BlockSystemEvents {
    private BlockSystemEvents() {}

    static void kinds(Map<Class<? extends Event>, Integer> m) {
        m.put(BlockRedstoneEvent.class, SoulEvents.EVENT_BLOCK_REDSTONE);
        m.put(NotePlayEvent.class, SoulEvents.EVENT_NOTE_PLAY);
        m.put(BellRingEvent.class, SoulEvents.EVENT_BELL_RING);
        m.put(io.papermc.paper.event.block.BellRingEvent.class, SoulEvents.EVENT_BELL_RING);
        m.put(BellResonateEvent.class, SoulEvents.EVENT_BELL_RESONATE);
        m.put(BellRevealRaiderEvent.class, SoulEvents.EVENT_BELL_RESONATE);
        m.put(TNTPrimeEvent.class, SoulEvents.EVENT_TNT_PRIME);
        m.put(EntityIgniteEvent.class, SoulEvents.EVENT_TNT_PRIME);
        m.put(com.destroystokyo.paper.event.block.TNTPrimeEvent.class, SoulEvents.EVENT_TNT_PRIME);
        m.put(SpongeAbsorbEvent.class, SoulEvents.EVENT_SPONGE_ABSORB);
        m.put(MoistureChangeEvent.class, SoulEvents.EVENT_MOISTURE_CHANGE);
        m.put(CauldronLevelChangeEvent.class, SoulEvents.EVENT_CAULDRON_LEVEL_CHANGE);
        m.put(FluidLevelChangeEvent.class, SoulEvents.EVENT_FLUID_LEVEL_CHANGE);
        m.put(BlockPhysicsEvent.class, SoulEvents.EVENT_BLOCK_PHYSICS);
        m.put(BlockDamageEvent.class, SoulEvents.EVENT_BLOCK_DAMAGE);
        m.put(BlockDamageAbortEvent.class, SoulEvents.EVENT_BLOCK_DAMAGE_ABORT);
        m.put(BlockCanBuildEvent.class, SoulEvents.EVENT_BLOCK_CAN_BUILD);
        m.put(BlockDispenseArmorEvent.class, SoulEvents.EVENT_BLOCK_DISPENSE_ARMOR);
        m.put(BlockShearEntityEvent.class, SoulEvents.EVENT_BLOCK_SHEAR_ENTITY);
        m.put(BlockDispenseLootEvent.class, SoulEvents.EVENT_BLOCK_DISPENSE_LOOT);
        m.put(EntityBlockFormEvent.class, SoulEvents.EVENT_ENTITY_BLOCK_FORM);
        m.put(SculkBloomEvent.class, SoulEvents.EVENT_SCULK_BLOOM);
        m.put(VaultDisplayItemEvent.class, SoulEvents.EVENT_VAULT_DISPLAY_ITEM);
        m.put(VaultChangeStateEvent.class, SoulEvents.EVENT_VAULT_CHANGE_STATE);
        m.put(BeaconActivatedEvent.class, SoulEvents.EVENT_BEACON_ACTIVATE);
        m.put(BeaconDeactivatedEvent.class, SoulEvents.EVENT_BEACON_DEACTIVATE);
        m.put(BeaconEffectEvent.class, SoulEvents.EVENT_BEACON_APPLY_EFFECT);
        m.put(BlockBreakBlockEvent.class, SoulEvents.EVENT_BLOCK_BREAK_BLOCK);
        m.put(BlockBreakProgressUpdateEvent.class, SoulEvents.EVENT_BLOCK_BREAK_PROGRESS);
        m.put(BlockFailedDispenseEvent.class, SoulEvents.EVENT_BLOCK_FAILED_DISPENSE);
        m.put(BlockPreDispenseEvent.class, SoulEvents.EVENT_BLOCK_PRE_DISPENSE);
        m.put(DragonEggFormEvent.class, SoulEvents.EVENT_DRAGON_EGG_FORM);
        m.put(PlayerShearBlockEvent.class, SoulEvents.EVENT_PLAYER_SHEAR_BLOCK);
        m.put(TargetHitEvent.class, SoulEvents.EVENT_TARGET_HIT);
        m.put(BlockDestroyEvent.class, SoulEvents.EVENT_BLOCK_DESTROY);
        m.put(CompostItemEvent.class, SoulEvents.EVENT_COMPOST_ITEM);
        m.put(EntityCompostItemEvent.class, SoulEvents.EVENT_COMPOST_ITEM);
    }

    static Events.State create(int kind, MemorySegment h) {
        return switch (kind) {
            case SoulEvents.EVENT_BLOCK_REDSTONE -> redstone(h.reinterpret(SoulEvents.RedstoneEvent.SIZE));
            case SoulEvents.EVENT_NOTE_PLAY -> note(h.reinterpret(SoulEvents.NotePlayEvent.SIZE));
            case SoulEvents.EVENT_BELL_RING -> bell(h.reinterpret(SoulEvents.BellRingEvent.SIZE));
            case SoulEvents.EVENT_BELL_RESONATE -> resonate(h.reinterpret(SoulEvents.BellResonateEvent.SIZE));
            case SoulEvents.EVENT_TNT_PRIME -> tnt(h.reinterpret(SoulEvents.TntPrimeEvent.SIZE));
            case SoulEvents.EVENT_SPONGE_ABSORB -> sponge(h.reinterpret(SoulEvents.SpongeAbsorbEvent.SIZE));
            case SoulEvents.EVENT_MOISTURE_CHANGE,
                    SoulEvents.EVENT_FLUID_LEVEL_CHANGE,
                    SoulEvents.EVENT_DRAGON_EGG_FORM -> change(kind, h.reinterpret(SoulEvents.BlockChangeEvent.SIZE));
            case SoulEvents.EVENT_CAULDRON_LEVEL_CHANGE -> cauldron(h.reinterpret(SoulEvents.CauldronEvent.SIZE));
            case SoulEvents.EVENT_BLOCK_PHYSICS -> physics(h.reinterpret(SoulEvents.PhysicsEvent.SIZE));
            case SoulEvents.EVENT_BLOCK_DAMAGE, SoulEvents.EVENT_BLOCK_DAMAGE_ABORT ->
                damage(kind, h.reinterpret(SoulEvents.BlockDamageEvent.SIZE));
            case SoulEvents.EVENT_BLOCK_CAN_BUILD -> canBuild(h.reinterpret(SoulEvents.CanBuildEvent.SIZE));
            case SoulEvents.EVENT_BLOCK_DISPENSE_ARMOR, SoulEvents.EVENT_BLOCK_SHEAR_ENTITY ->
                dispenseEntity(kind, h.reinterpret(SoulEvents.DispenseEntityEvent.SIZE));
            case SoulEvents.EVENT_BLOCK_DISPENSE_LOOT -> dispenseLoot(h.reinterpret(SoulEvents.LootEvent.SIZE));
            case SoulEvents.EVENT_ENTITY_BLOCK_FORM -> entityForm(h.reinterpret(SoulEvents.EntityBlockFormEvent.SIZE));
            case SoulEvents.EVENT_SCULK_BLOOM -> bloom(h.reinterpret(SoulEvents.SculkBloomEvent.SIZE));
            case SoulEvents.EVENT_VAULT_DISPLAY_ITEM -> vaultItem(h.reinterpret(SoulEvents.BlockItemEvent.SIZE));
            case SoulEvents.EVENT_VAULT_CHANGE_STATE ->
                vaultState(h.reinterpret(SoulEvents.PlayerBlockChangeEvent.SIZE));
            case SoulEvents.EVENT_BEACON_ACTIVATE,
                    SoulEvents.EVENT_BEACON_DEACTIVATE,
                    SoulEvents.EVENT_BLOCK_FAILED_DISPENSE ->
                plain(kind, h.reinterpret(SoulEvents.PlayerBlockEvent.SIZE));
            case SoulEvents.EVENT_BEACON_APPLY_EFFECT -> beacon(h.reinterpret(SoulEvents.BeaconApplyEvent.SIZE));
            default -> BlockSystemEventsMore.create(kind, h);
        };
    }

    static VWorld w(MemorySegment e, long worldOffset) {
        return world(e, worldOffset);
    }

    private static Events.State redstone(MemorySegment e) {
        VWorld w = w(e, SoulEvents.RedstoneEvent.world);
        if (w == null || !Events.listens(BlockRedstoneEvent.class)) {
            return null;
        }
        Block block = block(w, pos(e, SoulEvents.RedstoneEvent.pos));
        var event = new BlockRedstoneEvent(
                block,
                e.get(JAVA_INT, SoulEvents.RedstoneEvent.old_power),
                e.get(JAVA_INT, SoulEvents.RedstoneEvent.new_power));
        return EventStates.Fire.of(
                        e, event, () -> e.set(JAVA_INT, SoulEvents.RedstoneEvent.new_power, event.getNewCurrent()))
                .follows(JAVA_INT, SoulEvents.RedstoneEvent.new_power, v -> event.setNewCurrent((int) v));
    }

    /** The Bukkit instrument of a note block's {@code instrument} value. */
    static Instrument instrument(String name) {
        return switch (name) {
            case "harp" -> Instrument.PIANO;
            case "basedrum" -> Instrument.BASS_DRUM;
            case "snare" -> Instrument.SNARE_DRUM;
            case "hat" -> Instrument.STICKS;
            case "bass" -> Instrument.BASS_GUITAR;
            case "cow_bell" -> Instrument.COW_BELL;
            default -> {
                try {
                    yield Instrument.valueOf(name.toUpperCase(Locale.ROOT));
                } catch (IllegalArgumentException ex) {
                    yield Instrument.PIANO;
                }
            }
        };
    }

    private static Events.State note(MemorySegment e) {
        VWorld w = w(e, SoulEvents.NotePlayEvent.world);
        if (w == null || !Events.listens(NotePlayEvent.class)) {
            return null;
        }
        Block block = block(w, pos(e, SoulEvents.NotePlayEvent.pos));
        int note = Math.clamp(e.get(JAVA_INT, SoulEvents.NotePlayEvent.note), 0, 24);
        var event = new NotePlayEvent(block, instrument(str(e, SoulEvents.NotePlayEvent.instrument)), new Note(note));
        return EventStates.Fire.of(
                        e,
                        event,
                        () -> e.set(
                                JAVA_INT,
                                SoulEvents.NotePlayEvent.note,
                                event.getNote().getId()))
                .follows(
                        JAVA_INT,
                        SoulEvents.NotePlayEvent.note,
                        v -> event.setNote(new Note(Math.clamp((int) v, 0, 24))));
    }

    private static Events.State bell(MemorySegment e) {
        VWorld w = w(e, SoulEvents.BellRingEvent.world);
        if (w == null || !EventStates.listens(BellRingEvent.class, io.papermc.paper.event.block.BellRingEvent.class)) {
            return null;
        }
        Block block = block(w, pos(e, SoulEvents.BellRingEvent.pos));
        BlockFace face = WorldEvents.face(e.get(JAVA_INT, SoulEvents.BellRingEvent.face));
        Entity entity = WorldEvents.entity(w, uuid(e, SoulEvents.BellRingEvent.entity), null);
        List<Event> events = new ArrayList<>();
        if (Events.listens(io.papermc.paper.event.block.BellRingEvent.class)) {
            events.add(new io.papermc.paper.event.block.BellRingEvent(block, face, entity));
        }
        if (Events.listens(BellRingEvent.class)) {
            events.add(new BellRingEvent(block, face, entity));
        }
        return new EventStates.Fire(e, events, null);
    }

    private static Events.State resonate(MemorySegment e) {
        VWorld w = w(e, SoulEvents.BellResonateEvent.world);
        if (w == null || !EventStates.listens(BellResonateEvent.class, BellRevealRaiderEvent.class)) {
            return null;
        }
        Block block = block(w, pos(e, SoulEvents.BellResonateEvent.pos));
        int n = WorldEvents.count(e, SoulEvents.BellResonateEvent.raiders);
        MemorySegment ids = WorldEvents.items(e, SoulEvents.BellResonateEvent.raiders, 16);
        List<UUID> uuids = new ArrayList<>(n);
        List<LivingEntity> raiders = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            UUID id = uuid(ids, i * 16L);
            uuids.add(id);
            if (WorldEvents.entity(w, id, null) instanceof LivingEntity l) {
                raiders.add(l);
            } else {
                raiders.add(null);
            }
        }
        var resonate = new BellResonateEvent(
                block, new ArrayList<>(raiders.stream().filter(r -> r != null).toList()));
        List<BellRevealRaiderEvent> reveals = new ArrayList<>();
        List<Event> events = new ArrayList<>();
        if (Events.listens(BellResonateEvent.class)) {
            events.add(resonate);
        }
        if (Events.listens(BellRevealRaiderEvent.class)) {
            for (LivingEntity r : raiders) {
                if (r instanceof Raider raider) {
                    BellRevealRaiderEvent reveal = new BellRevealRaiderEvent(block, raider);
                    reveals.add(reveal);
                    events.add(reveal);
                }
            }
        }
        MemorySegment mask = e.get(
                        java.lang.foreign.ValueLayout.ADDRESS,
                        SoulEvents.BellResonateEvent.reveal + org.openbukkit.abi.SoulCore.Items.ptr)
                .reinterpret(4L * n);
        var fire = new EventStates.Fire(e, events, () -> {
            for (int i = 0; i < n; i++) {
                LivingEntity r = raiders.get(i);
                if (r == null) {
                    continue;
                }
                boolean keep = resonate.getResonatedEntities().contains(r);
                for (BellRevealRaiderEvent reveal : reveals) {
                    if (reveal.getEntity().equals(r) && reveal.isCancelled()) {
                        keep = false;
                    }
                }
                mask.setAtIndex(JAVA_INT, i, keep ? 1 : 0);
            }
        });
        for (int i = 0; i < n; i++) {
            LivingEntity r = raiders.get(i);
            if (r == null) {
                continue;
            }
            fire.follow(mask, JAVA_INT, i * 4L, v -> {
                resonate.getResonatedEntities().remove(r);
                if (v != 0) {
                    resonate.getResonatedEntities().add(r);
                }
                for (BellRevealRaiderEvent reveal : reveals) {
                    if (reveal.getEntity().equals(r)) {
                        reveal.setCancelled(v == 0);
                    }
                }
            });
        }
        return fire.apart();
    }

    /** A sulfur cube whose swallowed TNT is about to be lit: no TNT event, as on Paper. */
    private static Events.State ignite(MemorySegment e, VWorld w, UUID cube) {
        if (!Events.listens(EntityIgniteEvent.class) || !(WorldEvents.entity(w, cube, null) instanceof Entity who)) {
            return null;
        }
        int fuse = e.get(JAVA_INT, SoulEvents.TntPrimeEvent.fuse);
        var event = new EntityIgniteEvent(who, fuse);
        return EventStates.Fire.of(e, event, () -> e.set(JAVA_INT, SoulEvents.TntPrimeEvent.fuse, event.getFuseTime()))
                .follows(JAVA_INT, SoulEvents.TntPrimeEvent.fuse, v -> event.setFuseTime(Math.max(1, (int) v)));
    }

    private static Events.State tnt(MemorySegment e) {
        VWorld w = w(e, SoulEvents.TntPrimeEvent.world);
        boolean named = NativeProps.hasEvents75();
        if (w != null && named && !uuid(e, SoulEvents.TntPrimeEvent.cube).equals(WorldEvents.NIL)) {
            return ignite(e, w, uuid(e, SoulEvents.TntPrimeEvent.cube));
        }
        if (w == null
                || !EventStates.listens(TNTPrimeEvent.class, com.destroystokyo.paper.event.block.TNTPrimeEvent.class)) {
            return null;
        }
        Block block = block(w, pos(e, SoulEvents.TntPrimeEvent.pos));
        int cause = e.get(JAVA_INT, SoulEvents.TntPrimeEvent.cause);
        // Paper names the exploding entity or the projectile, not who is behind it.
        boolean direct = named && (cause == SoulEvents.TNT_CAUSE_EXPLOSION || cause == SoulEvents.TNT_CAUSE_PROJECTILE);
        Entity entity = WorldEvents.entity(
                w, uuid(e, direct ? SoulEvents.TntPrimeEvent.direct : SoulEvents.TntPrimeEvent.entity), null);
        Block source = e.get(JAVA_INT, SoulEvents.TntPrimeEvent.has_source) != 0
                ? block(w, pos(e, SoulEvents.TntPrimeEvent.source))
                : null;
        TNTPrimeEvent.PrimeCause primeCause = switch (cause) {
            case SoulEvents.TNT_CAUSE_REDSTONE -> TNTPrimeEvent.PrimeCause.REDSTONE;
            case SoulEvents.TNT_CAUSE_PLAYER -> TNTPrimeEvent.PrimeCause.PLAYER;
            case SoulEvents.TNT_CAUSE_EXPLOSION -> TNTPrimeEvent.PrimeCause.EXPLOSION;
            case SoulEvents.TNT_CAUSE_PROJECTILE -> TNTPrimeEvent.PrimeCause.PROJECTILE;
            case SoulEvents.TNT_CAUSE_BLOCK_BREAK -> TNTPrimeEvent.PrimeCause.BLOCK_BREAK;
            case SoulEvents.TNT_CAUSE_DISPENSER -> TNTPrimeEvent.PrimeCause.DISPENSER;
            default -> TNTPrimeEvent.PrimeCause.FIRE;
        };
        List<Event> events = new ArrayList<>();
        if (Events.listens(TNTPrimeEvent.class)) {
            events.add(new TNTPrimeEvent(block, primeCause, entity, source));
        }
        // Paper's older event comes only for fire and for what a dragon flies through.
        if ((cause == SoulEvents.TNT_CAUSE_FIRE || entity instanceof org.bukkit.entity.EnderDragon)
                && Events.listens(com.destroystokyo.paper.event.block.TNTPrimeEvent.class)) {
            var reason = cause == SoulEvents.TNT_CAUSE_FIRE
                    ? com.destroystokyo.paper.event.block.TNTPrimeEvent.PrimeReason.FIRE
                    : com.destroystokyo.paper.event.block.TNTPrimeEvent.PrimeReason.EXPLOSION;
            events.add(new com.destroystokyo.paper.event.block.TNTPrimeEvent(block, reason, entity));
        }
        return new EventStates.Fire(e, events, null);
    }

    private static Events.State sponge(MemorySegment e) {
        VWorld w = w(e, SoulEvents.SpongeAbsorbEvent.world);
        if (w == null || !Events.listens(SpongeAbsorbEvent.class)) {
            return null;
        }
        Block block = block(w, pos(e, SoulEvents.SpongeAbsorbEvent.pos));
        List<Block> blocks = WorldEvents.blocks(w, e, SoulEvents.SpongeAbsorbEvent.blocks);
        List<BlockState> states = new ArrayList<>(blocks.size());
        for (Block b : blocks) {
            // The water is gone afterwards: each state is the block as it will be (air).
            states.add(VBlockState.create(w, b.getX(), b.getY(), b.getZ(), 0));
        }
        var event = new SpongeAbsorbEvent(block, states);
        int n = blocks.size();
        MemorySegment mask = e.get(
                        java.lang.foreign.ValueLayout.ADDRESS,
                        SoulEvents.SpongeAbsorbEvent.keep + org.openbukkit.abi.SoulCore.Items.ptr)
                .reinterpret(4L * n);
        var fire = EventStates.Fire.of(e, event, () -> {
            for (int i = 0; i < n; i++) {
                Block b = blocks.get(i);
                boolean keep = event.getBlocks().stream()
                        .anyMatch(s -> s.getX() == b.getX() && s.getY() == b.getY() && s.getZ() == b.getZ());
                mask.setAtIndex(JAVA_INT, i, keep ? 1 : 0);
            }
        });
        List<BlockState> all = List.copyOf(states);
        for (int i = 0; i < n; i++) {
            BlockState s = all.get(i);
            fire.follow(mask, JAVA_INT, i * 4L, v -> {
                event.getBlocks().removeIf(o -> o.getLocation().equals(s.getLocation()));
                if (v != 0) {
                    event.getBlocks().add(s);
                }
            });
        }
        return fire;
    }

    private static Events.State change(int kind, MemorySegment e) {
        Class<? extends Event> type = switch (kind) {
            case SoulEvents.EVENT_MOISTURE_CHANGE -> MoistureChangeEvent.class;
            case SoulEvents.EVENT_FLUID_LEVEL_CHANGE -> FluidLevelChangeEvent.class;
            default -> DragonEggFormEvent.class;
        };
        VWorld w = w(e, SoulEvents.BlockChangeEvent.world);
        if (w == null || !Events.listens(type)) {
            return null;
        }
        int[] p = pos(e, SoulEvents.BlockChangeEvent.pos);
        Block block = block(w, p);
        int next = e.get(JAVA_INT, SoulEvents.BlockChangeEvent.new_state);
        BlockState state = VBlockState.create(w, p[0], p[1], p[2], next);
        Event event = switch (kind) {
            case SoulEvents.EVENT_MOISTURE_CHANGE -> new MoistureChangeEvent(block, state);
            case SoulEvents.EVENT_FLUID_LEVEL_CHANGE -> new FluidLevelChangeEvent(block, VBlockData.of(next));
            default -> new DragonEggFormEvent(block, state, null);
        };
        return EventStates.Fire.of(e, event);
    }

    private static Events.State cauldron(MemorySegment e) {
        VWorld w = w(e, SoulEvents.CauldronEvent.world);
        if (w == null || !Events.listens(CauldronLevelChangeEvent.class)) {
            return null;
        }
        int[] p = pos(e, SoulEvents.CauldronEvent.pos);
        Entity entity = WorldEvents.entity(w, uuid(e, SoulEvents.CauldronEvent.entity), null);
        var reason = switch (e.get(JAVA_INT, SoulEvents.CauldronEvent.reason)) {
            case SoulEvents.CAULDRON_REASON_BUCKET_FILL -> CauldronLevelChangeEvent.ChangeReason.BUCKET_FILL;
            case SoulEvents.CAULDRON_REASON_BUCKET_EMPTY -> CauldronLevelChangeEvent.ChangeReason.BUCKET_EMPTY;
            case SoulEvents.CAULDRON_REASON_BOTTLE_FILL -> CauldronLevelChangeEvent.ChangeReason.BOTTLE_FILL;
            case SoulEvents.CAULDRON_REASON_BOTTLE_EMPTY -> CauldronLevelChangeEvent.ChangeReason.BOTTLE_EMPTY;
            case SoulEvents.CAULDRON_REASON_BANNER_WASH -> CauldronLevelChangeEvent.ChangeReason.BANNER_WASH;
            case SoulEvents.CAULDRON_REASON_ARMOR_WASH -> CauldronLevelChangeEvent.ChangeReason.ARMOR_WASH;
            case SoulEvents.CAULDRON_REASON_SHULKER_WASH -> CauldronLevelChangeEvent.ChangeReason.SHULKER_WASH;
            case SoulEvents.CAULDRON_REASON_EXTINGUISH -> CauldronLevelChangeEvent.ChangeReason.EXTINGUISH;
            case SoulEvents.CAULDRON_REASON_EVAPORATE -> CauldronLevelChangeEvent.ChangeReason.EVAPORATE;
            case SoulEvents.CAULDRON_REASON_NATURAL_FILL -> CauldronLevelChangeEvent.ChangeReason.NATURAL_FILL;
            default -> CauldronLevelChangeEvent.ChangeReason.UNKNOWN;
        };
        BlockState next = VBlockState.create(w, p[0], p[1], p[2], e.get(JAVA_INT, SoulEvents.CauldronEvent.new_state));
        return EventStates.Fire.of(e, new CauldronLevelChangeEvent(block(w, p), entity, reason, next));
    }

    private static Events.State physics(MemorySegment e) {
        VWorld w = w(e, SoulEvents.PhysicsEvent.world);
        if (w == null || !Events.listens(BlockPhysicsEvent.class)) {
            return null;
        }
        long at = e.address();
        Block block = entryBlock(w, at + SoulEvents.PhysicsEvent.pos);
        // As on Paper the "changed type" is the block the event is about.
        int state = Events.ALL.get(JAVA_INT, at + SoulEvents.PhysicsEvent.state);
        BlockCache.shown(w, block.getX(), block.getY(), block.getZ(), state);
        var data = VBlockData.of(state);
        return EventStates.Fire.of(
                e, new BlockPhysicsEvent(block, data, entryBlock(w, at + SoulEvents.PhysicsEvent.source)));
    }

    /** Whether a batch may end with the event of the changed block itself (events 1.69). */
    private static final boolean BATCH_OWN =
            !Native.table(SoulEvents.NAME, SoulEvents.MAJOR, 69).equals(MemorySegment.NULL);

    /**
     * The flags that lend the world writable to a batch and end it after a listener's change
     * (events 1.60, with {@link #BATCH_OWN} since 1.69), 0 on servers before: there such changes
     * wait for the end of the batch.
     */
    static final int BATCH_STOPS =
            Native.table(SoulEvents.NAME, SoulEvents.MAJOR, 60).equals(MemorySegment.NULL)
                    ? 0
                    : SoulEvents.SUBSCRIBE_FLAG_BATCH_STOPS | (BATCH_OWN ? SoulEvents.SUBSCRIBE_FLAG_BATCH_OWN : 0);

    /**
     * The entries of a {@code PhysicsBatchEvent} (events 1.29): each fires its
     * {@link BlockPhysicsEvent} through all stages, in order, as its single event would, and
     * gets its outcome written back. After an entry whose listeners changed the world the batch
     * ends: the server first runs what the change caused, then sends the rest.
     */
    static void physicsBatch(long header) {
        long count = Events.ALL.get(JAVA_LONG, header + SoulEvents.PhysicsBatchEvent.entries + SoulCore.Items.len);
        if (!Events.listens(BlockPhysicsEvent.class)) {
            RestingEvents.unheard(SoulEvents.EVENT_BLOCK_PHYSICS);
            return;
        }
        VWorld w;
        if (count <= 0 || (w = w(Events.ALL, header + SoulEvents.PhysicsBatchEvent.world)) == null) {
            return;
        }
        long entries = Events.ALL.get(JAVA_LONG, header + SoulEvents.PhysicsBatchEvent.entries + SoulCore.Items.ptr);
        long end = entries + count * SoulEvents.PhysicsEntry.SIZE;
        long changed = BATCH_STOPS != 0 ? Events.ALL.get(JAVA_LONG, header + SoulEvents.PhysicsBatchEvent.changed) : 0;
        long own = BATCH_OWN ? Events.ALL.get(JAVA_LONG, header + SoulEvents.PhysicsBatchEvent.own) : 0;
        for (long at = entries; at < end; at += SoulEvents.PhysicsEntry.SIZE) {
            if (own != 0 && at + SoulEvents.PhysicsEntry.SIZE == end) {
                Events.ALL.set(JAVA_INT, own, 1);
            }
            Native.epoch++;
            Block block = entryBlock(w, at + SoulEvents.PhysicsEntry.pos);
            int state = Events.ALL.get(JAVA_INT, at + SoulEvents.PhysicsEntry.state);
            BlockCache.shown(w, block.getX(), block.getY(), block.getZ(), state);
            var event = new BlockPhysicsEvent(
                    block, VBlockData.of(state), entryBlock(w, at + SoulEvents.PhysicsEntry.source));
            // One pass over the listeners in priority order, as a single event's stages run;
            // the outcome is the one before the first MONITOR listener.
            boolean cancelled = false;
            boolean decided = false;
            for (RegisteredListener l : event.getHandlers().getRegisteredListeners()) {
                if (!decided && l.getPriority() == EventPriority.MONITOR) {
                    cancelled = event.isCancelled();
                    decided = true;
                }
                VPluginManager.callListener(event, l);
            }
            if (!decided) {
                cancelled = event.isCancelled();
            }
            Events.ALL.set(JAVA_INT, at + SoulEvents.PhysicsEntry.cancelled, cancelled ? 1 : 0);
            if (changed != 0 && Events.ALL.get(JAVA_INT, changed) != 0) {
                int fired = (int) ((at - entries) / SoulEvents.PhysicsEntry.SIZE) + 1;
                Events.ALL.set(JAVA_INT, header + SoulEvents.PhysicsBatchEvent.fired, fired);
                return;
            }
        }
    }

    /** The block of the {@code BlockPos} at native address {@code pos}. */
    private static Block entryBlock(VWorld w, long pos) {
        return w.getBlockAt(
                Events.ALL.get(JAVA_INT, pos + SoulCore.BlockPos.x),
                Events.ALL.get(JAVA_INT, pos + SoulCore.BlockPos.y),
                Events.ALL.get(JAVA_INT, pos + SoulCore.BlockPos.z));
    }

    private static Events.State damage(int kind, MemorySegment e) {
        boolean abort = kind == SoulEvents.EVENT_BLOCK_DAMAGE_ABORT;
        VWorld w = w(e, SoulEvents.BlockDamageEvent.world);
        Player player = Layer.server.players.get(uuid(e, SoulEvents.BlockDamageEvent.player));
        if (w == null
                || player == null
                || !Events.listens(abort ? BlockDamageAbortEvent.class : BlockDamageEvent.class)) {
            return null;
        }
        Block block = block(w, pos(e, SoulEvents.BlockDamageEvent.pos));
        ItemStack item = WorldEvents.stack(e, SoulEvents.BlockDamageEvent.item);
        if (abort) {
            return EventStates.Fire.of(e, new BlockDamageAbortEvent(player, block, item));
        }
        var event = new BlockDamageEvent(
                player,
                block,
                WorldEvents.face(e.get(JAVA_INT, SoulEvents.BlockDamageEvent.face)),
                item,
                e.get(JAVA_INT, SoulEvents.BlockDamageEvent.insta_break) != 0);
        return EventStates.Fire.of(
                        e,
                        event,
                        () -> e.set(JAVA_INT, SoulEvents.BlockDamageEvent.insta_break, event.getInstaBreak() ? 1 : 0))
                .followsFlag(SoulEvents.BlockDamageEvent.insta_break, event::setInstaBreak);
    }

    private static Events.State canBuild(MemorySegment e) {
        VWorld w = w(e, SoulEvents.CanBuildEvent.world);
        if (w == null || !Events.listens(BlockCanBuildEvent.class)) {
            return null;
        }
        Player player = Layer.server.players.get(uuid(e, SoulEvents.CanBuildEvent.player));
        Block block = block(w, pos(e, SoulEvents.CanBuildEvent.pos));
        EquipmentSlot hand =
                e.get(JAVA_INT, SoulEvents.CanBuildEvent.hand) == 0 ? EquipmentSlot.HAND : EquipmentSlot.OFF_HAND;
        var event = new BlockCanBuildEvent(
                block,
                player,
                VBlockData.of(e.get(JAVA_INT, SoulEvents.CanBuildEvent.state)),
                e.get(JAVA_INT, SoulEvents.CanBuildEvent.buildable) != 0,
                hand);
        return EventStates.Fire.of(
                        e,
                        event,
                        () -> e.set(JAVA_INT, SoulEvents.CanBuildEvent.buildable, event.isBuildable() ? 1 : 0))
                .followsFlag(SoulEvents.CanBuildEvent.buildable, event::setBuildable);
    }

    private static Events.State dispenseEntity(int kind, MemorySegment e) {
        boolean armor = kind == SoulEvents.EVENT_BLOCK_DISPENSE_ARMOR;
        VWorld w = w(e, SoulEvents.DispenseEntityEvent.world);
        if (w == null || !Events.listens(armor ? BlockDispenseArmorEvent.class : BlockShearEntityEvent.class)) {
            return null;
        }
        Block block = block(w, pos(e, SoulEvents.DispenseEntityEvent.pos));
        ItemStack item = WorldEvents.stack(e, SoulEvents.DispenseEntityEvent.item);
        Entity entity = WorldEvents.entity(w, uuid(e, SoulEvents.DispenseEntityEvent.entity), null);
        if (armor) {
            if (!(entity instanceof LivingEntity l)) {
                return null;
            }
            var event = new BlockDispenseArmorEvent(block, item, l);
            return EventStates.Fire.of(e, event)
                    .shares(Shared.stack(e, SoulEvents.DispenseEntityEvent.item, event::getItem, event::setItem, item));
        }
        if (entity == null) {
            return null;
        }
        var event = new BlockShearEntityEvent(
                block, entity, item, WorldEvents.stacks(e, SoulEvents.DispenseEntityEvent.drops));
        return EventStates.Fire.of(e, event)
                .shares(Shared.stacks(
                        e,
                        SoulEvents.DispenseEntityEvent.drops,
                        SoulEvents.DispenseEntityEvent.drops_out,
                        event::getDrops,
                        event::setDrops));
    }

    private static Events.State dispenseLoot(MemorySegment e) {
        VWorld w = w(e, SoulEvents.LootEvent.world);
        if (w == null || !Events.listens(BlockDispenseLootEvent.class)) {
            return null;
        }
        Block block = block(w, pos(e, SoulEvents.LootEvent.pos));
        Player player = Layer.server.players.get(uuid(e, SoulEvents.LootEvent.player));
        List<ItemStack> loot = WorldEvents.stacks(e, SoulEvents.LootEvent.drops);
        var event = new BlockDispenseLootEvent(player, block, loot, lootTable(str(e, SoulEvents.LootEvent.loot_table)));
        return EventStates.Fire.of(e, event)
                .shares(Shared.stacks(
                        e,
                        SoulEvents.LootEvent.drops,
                        SoulEvents.LootEvent.drops_out,
                        event::getDispensedLoot,
                        event::setDispensedLoot));
    }

    static org.bukkit.loot.LootTable lootTable(String key) {
        NamespacedKey k = key.isEmpty() ? null : NamespacedKey.fromString(key);
        return k == null ? null : Layer.server.getLootTable(k);
    }

    static GameEvent gameEvent(MemorySegment e, long offset) {
        NamespacedKey key = NamespacedKey.fromString(WorldEvents.key(e, offset));
        return key == null ? null : Registry.GAME_EVENT.get(key);
    }

    private static Events.State entityForm(MemorySegment e) {
        VWorld w = w(e, SoulEvents.EntityBlockFormEvent.world);
        if (w == null || !Events.listens(EntityBlockFormEvent.class)) {
            return null;
        }
        int[] p = pos(e, SoulEvents.EntityBlockFormEvent.pos);
        Entity entity = WorldEvents.entity(w, uuid(e, SoulEvents.EntityBlockFormEvent.entity), null);
        if (entity == null) {
            return null;
        }
        BlockState next =
                VBlockState.create(w, p[0], p[1], p[2], e.get(JAVA_INT, SoulEvents.EntityBlockFormEvent.new_state));
        return EventStates.Fire.of(e, new EntityBlockFormEvent(entity, block(w, p), next));
    }

    private static Events.State bloom(MemorySegment e) {
        VWorld w = w(e, SoulEvents.SculkBloomEvent.world);
        if (w == null || !Events.listens(SculkBloomEvent.class)) {
            return null;
        }
        // Paper names the block where the charge starts; servers before events 1.73 give the catalyst's only.
        long start = e.get(JAVA_INT, SoulCore.EventHeader.size) >= SoulEvents.SculkBloomEvent.SIZE
                ? SoulEvents.SculkBloomEvent.start
                : SoulEvents.SculkBloomEvent.pos;
        var event = new SculkBloomEvent(block(w, pos(e, start)), e.get(JAVA_INT, SoulEvents.SculkBloomEvent.charge));
        return EventStates.Fire.of(
                        e, event, () -> e.set(JAVA_INT, SoulEvents.SculkBloomEvent.charge, event.getCharge()))
                .follows(JAVA_INT, SoulEvents.SculkBloomEvent.charge, v -> event.setCharge((int) v));
    }

    private static Events.State vaultItem(MemorySegment e) {
        VWorld w = w(e, SoulEvents.BlockItemEvent.world);
        if (w == null || !Events.listens(VaultDisplayItemEvent.class)) {
            return null;
        }
        ItemStack item = WorldEvents.stack(e, SoulEvents.BlockItemEvent.item);
        var event = new VaultDisplayItemEvent(block(w, pos(e, SoulEvents.BlockItemEvent.pos)), item);
        return EventStates.Fire.of(e, event)
                .shares(Shared.stack(
                        e,
                        SoulEvents.BlockItemEvent.item,
                        () -> event.getDisplayItem() == null ? item : event.getDisplayItem(),
                        event::setDisplayItem,
                        item));
    }

    private static Vault.State vault(int state) {
        String text = NativeAccess.stateName(state);
        int i = text == null ? -1 : text.indexOf("vault_state=");
        if (i < 0) {
            return Vault.State.INACTIVE;
        }
        String v = text.substring(i + "vault_state=".length()).split("[,\\]]")[0];
        try {
            return Vault.State.valueOf(v.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            return Vault.State.INACTIVE;
        }
    }

    private static Events.State vaultState(MemorySegment e) {
        VWorld w = w(e, SoulEvents.PlayerBlockChangeEvent.world);
        if (w == null || !Events.listens(VaultChangeStateEvent.class)) {
            return null;
        }
        Player player = Layer.server.players.get(uuid(e, SoulEvents.PlayerBlockChangeEvent.player));
        Block block = block(w, pos(e, SoulEvents.PlayerBlockChangeEvent.pos));
        return EventStates.Fire.of(
                e,
                new VaultChangeStateEvent(
                        block,
                        player,
                        vault(e.get(JAVA_INT, SoulEvents.PlayerBlockChangeEvent.old_state)),
                        vault(e.get(JAVA_INT, SoulEvents.PlayerBlockChangeEvent.new_state))));
    }

    private static Events.State plain(int kind, MemorySegment e) {
        Class<? extends Event> type = switch (kind) {
            case SoulEvents.EVENT_BEACON_ACTIVATE -> BeaconActivatedEvent.class;
            case SoulEvents.EVENT_BEACON_DEACTIVATE -> BeaconDeactivatedEvent.class;
            default -> BlockFailedDispenseEvent.class;
        };
        VWorld w = w(e, SoulEvents.PlayerBlockEvent.world);
        if (w == null || !Events.listens(type)) {
            return null;
        }
        Block block = block(w, pos(e, SoulEvents.PlayerBlockEvent.pos));
        return switch (kind) {
            case SoulEvents.EVENT_BEACON_ACTIVATE -> EventStates.Fire.of(e, new BeaconActivatedEvent(block));
            case SoulEvents.EVENT_BEACON_DEACTIVATE -> EventStates.Fire.of(e, new BeaconDeactivatedEvent(block));
            default -> failedDispense(e, new BlockFailedDispenseEvent(block));
        };
    }

    /** Cancelled for the server: the effect does not play. */
    private static Events.State failedDispense(MemorySegment e, BlockFailedDispenseEvent event) {
        long cancelled = SoulCore.EventHeader.cancelled;
        return EventStates.Fire.of(e, event, () -> e.set(JAVA_INT, cancelled, event.shouldPlayEffect() ? 0 : 1))
                .followsFlag(cancelled, on -> event.shouldPlayEffect(!on));
    }

    private static Events.State beacon(MemorySegment e) {
        VWorld w = w(e, SoulEvents.BeaconApplyEvent.world);
        Player player = Layer.server.players.get(uuid(e, SoulEvents.BeaconApplyEvent.player));
        if (w == null || player == null || !Events.listens(BeaconEffectEvent.class)) {
            return null;
        }
        NamespacedKey key = NamespacedKey.fromString(WorldEvents.key(e, SoulEvents.BeaconApplyEvent.effect));
        PotionEffectType type = key == null ? null : Registry.MOB_EFFECT.get(key);
        if (type == null) {
            return null;
        }
        var effect = new PotionEffect(
                type,
                e.get(JAVA_INT, SoulEvents.BeaconApplyEvent.duration),
                e.get(JAVA_INT, SoulEvents.BeaconApplyEvent.amplifier),
                true,
                true);
        var event = new BeaconEffectEvent(
                block(w, pos(e, SoulEvents.BeaconApplyEvent.pos)),
                effect,
                player,
                e.get(JAVA_INT, SoulEvents.BeaconApplyEvent.primary) != 0);
        return EventStates.Fire.of(e, event, () -> {
            PotionEffect now = event.getEffect();
            if (now != null) {
                e.set(JAVA_INT, SoulEvents.BeaconApplyEvent.amplifier, now.getAmplifier());
                e.set(JAVA_INT, SoulEvents.BeaconApplyEvent.duration, now.getDuration());
            }
        });
    }
}

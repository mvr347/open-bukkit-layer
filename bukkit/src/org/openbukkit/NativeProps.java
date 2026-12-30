// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.JAVA_DOUBLE;
import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;

import java.lang.foreign.MemorySegment;
import java.util.UUID;
import java.util.function.Supplier;
import org.bukkit.World;
import org.bukkit.entity.Entity;
import org.openbukkit.abi.SoulBlocks;
import org.openbukkit.abi.SoulCore;
import org.openbukkit.abi.SoulEntities;
import org.openbukkit.abi.SoulEvents;
import org.openbukkit.abi.SoulInventories;
import org.openbukkit.abi.SoulPlayers;
import org.openbukkit.abi.SoulRecipes;
import org.openbukkit.abi.SoulServer;
import org.openbukkit.abi.SoulWorlds;
import org.openbukkit.jvm.Native;

/**
 * The calls of the newer interface versions the remaining Paper methods use (#692): entities
 * 1.11, blocks 1.6, worlds 1.8, players 1.8, server 1.4 and recipes 1.2. A server without one
 * answers the methods that need it with an {@link UnsupportedOperationException}.
 */
final class NativeProps {
    private NativeProps() {}

    /** Which of the interface versions the server has (asked once). */
    private static final class Has {
        static final boolean ENTITIES = on(SoulEntities.NAME, SoulEntities.MAJOR, 11);
        static final boolean ENTITIES_16 = on(SoulEntities.NAME, SoulEntities.MAJOR, 16);
        static final boolean BLOCKS = on(SoulBlocks.NAME, SoulBlocks.MAJOR, 6);
        static final boolean BLOCKS_8 = on(SoulBlocks.NAME, SoulBlocks.MAJOR, 8);
        static final boolean WORLDS = on(SoulWorlds.NAME, SoulWorlds.MAJOR, 8);
        static final boolean PLAYERS = on(SoulPlayers.NAME, SoulPlayers.MAJOR, 8);
        static final boolean SERVER = on(SoulServer.NAME, SoulServer.MAJOR, 4);
        static final boolean RECIPES = on(SoulRecipes.NAME, SoulRecipes.MAJOR, 2);
        static final boolean INVENTORIES_11 = on(SoulInventories.NAME, SoulInventories.MAJOR, 11);
        static final boolean INVENTORIES_12 = on(SoulInventories.NAME, SoulInventories.MAJOR, 12);
        static final boolean DIFFICULTY = on(SoulWorlds.NAME, SoulWorlds.MAJOR, 11);
        static final boolean WEATHER_FLAGS = on(SoulWorlds.NAME, SoulWorlds.MAJOR, 12);
        static final boolean TNT_LIMIT = on(SoulWorlds.NAME, SoulWorlds.MAJOR, 13);
        static final boolean LOCATE_MANY = on(SoulWorlds.NAME, SoulWorlds.MAJOR, 15);
        static final boolean EVENT_CAUSES = on(SoulEvents.NAME, SoulEvents.MAJOR, 17);
        static final boolean EVENTS_18 = on(SoulEvents.NAME, SoulEvents.MAJOR, 18);
        static final boolean EVENTS_19 = on(SoulEvents.NAME, SoulEvents.MAJOR, 19);
        static final boolean EVENTS_20 = on(SoulEvents.NAME, SoulEvents.MAJOR, 20);
        static final boolean EVENTS_21 = on(SoulEvents.NAME, SoulEvents.MAJOR, 21);
        static final boolean EVENTS_22 = on(SoulEvents.NAME, SoulEvents.MAJOR, 22);
        static final boolean EVENTS_23 = on(SoulEvents.NAME, SoulEvents.MAJOR, 23);
        static final boolean EVENTS_24 = on(SoulEvents.NAME, SoulEvents.MAJOR, 24);
        static final boolean EVENTS_35 = on(SoulEvents.NAME, SoulEvents.MAJOR, 35);
        static final boolean EVENTS_41 = on(SoulEvents.NAME, SoulEvents.MAJOR, 41);
        static final boolean EVENTS_43 = on(SoulEvents.NAME, SoulEvents.MAJOR, 43);
        static final boolean EVENTS_45 = on(SoulEvents.NAME, SoulEvents.MAJOR, 45);
        static final boolean EVENTS_46 = on(SoulEvents.NAME, SoulEvents.MAJOR, 46);
        static final boolean EVENTS_47 = on(SoulEvents.NAME, SoulEvents.MAJOR, 47);
        static final boolean EVENTS_48 = on(SoulEvents.NAME, SoulEvents.MAJOR, 48);
        static final boolean EVENTS_49 = on(SoulEvents.NAME, SoulEvents.MAJOR, 49);
        static final boolean EVENTS_50 = on(SoulEvents.NAME, SoulEvents.MAJOR, 50);
        static final boolean EVENTS_52 = on(SoulEvents.NAME, SoulEvents.MAJOR, 52);
        static final boolean EVENTS_53 = on(SoulEvents.NAME, SoulEvents.MAJOR, 53);
        static final boolean EVENTS_55 = on(SoulEvents.NAME, SoulEvents.MAJOR, 55);
        static final boolean EVENTS_57 = on(SoulEvents.NAME, SoulEvents.MAJOR, 57);
        static final boolean EVENTS_59 = on(SoulEvents.NAME, SoulEvents.MAJOR, 59);
        static final boolean EVENTS_63 = on(SoulEvents.NAME, SoulEvents.MAJOR, 63);
        static final boolean EVENTS_65 = on(SoulEvents.NAME, SoulEvents.MAJOR, 65);
        static final boolean EVENTS_75 = on(SoulEvents.NAME, SoulEvents.MAJOR, 75);
        static final boolean EVENTS_81 = on(SoulEvents.NAME, SoulEvents.MAJOR, 81);
        static final boolean EVENTS_87 = on(SoulEvents.NAME, SoulEvents.MAJOR, 87);
        static final boolean EVENTS_107 = on(SoulEvents.NAME, SoulEvents.MAJOR, 107);
        static final boolean ENTITIES_27 = on(SoulEntities.NAME, SoulEntities.MAJOR, 27);
        static final boolean ENTITIES_28 = on(SoulEntities.NAME, SoulEntities.MAJOR, 28);
        static final boolean BLOCKS_16 = on(SoulBlocks.NAME, SoulBlocks.MAJOR, 16);

        private static boolean on(String name, int major, int minor) {
            return !Native.table(name, major, minor).equals(MemorySegment.NULL);
        }
    }

    private static void need(boolean on, String what, String version) {
        if (!on) {
            throw new UnsupportedOperationException(
                    "Open Bukkit Layer: " + what + " needs a newer server (" + version + ")");
        }
    }

    static void entities(String what) {
        need(Has.ENTITIES, what, "entities 1.11");
    }

    static void blocks(String what) {
        need(Has.BLOCKS, what, "blocks 1.6");
    }

    /**
     * The set mode bit that removes a replaced block entity without drops (blocks 1.8); 0 on older servers, which drop as Vanilla.
     */
    static int skipBlockEntityDrops() {
        return Has.BLOCKS_8 ? SoulBlocks.SET_MODE_SKIP_BLOCK_ENTITY_DROPS : 0;
    }

    static boolean hasBlocks() {
        return Has.BLOCKS;
    }

    static void worlds(String what) {
        need(Has.WORLDS, what, "worlds 1.8");
    }

    /** Whether the server keeps a stack limit of a plugin's container (inventories 1.11). */
    static boolean hasContainerLimits() {
        return Has.INVENTORIES_11;
    }

    /** Whether the server opens a grindstone or loom that works without its block (inventories 1.12). */
    static boolean hasPlacelessMenus() {
        return Has.INVENTORIES_12;
    }

    /** Whether the server has the world difficulty property (worlds 1.11). */
    static boolean hasDifficulty() {
        return Has.DIFFICULTY;
    }

    /** Whether the server has the rain and thunder flags as world properties (worlds 1.12). */
    static boolean hasWeatherFlags() {
        return Has.WEATHER_FLAGS;
    }

    /** Whether the server has the TNT limit as a world property (worlds 1.13). */
    static boolean hasTntLimit() {
        return Has.TNT_LIMIT;
    }

    /** Whether weather and difficulty events carry their cause (events 1.17). */
    static boolean hasEventCauses() {
        return Has.EVENT_CAUSES;
    }

    /**
     * Whether login events carry the handshake's host, advancement events their announcement and
     * regeneration events the fast flag (events 1.18).
     */
    static boolean hasEvents18() {
        return Has.EVENTS_18;
    }

    /** Events 2.19: the experience pickup reads its cooldown back ({@code PlayerExpCooldownChangeEvent}). */
    static boolean hasEvents19() {
        return Has.EVENTS_19;
    }

    /** Events 2.20: a knockback's strength after the knockback resistance and its velocity before it. */
    static boolean hasEvents20() {
        return Has.EVENTS_20;
    }

    /** Events 2.21: the damage event reports the enchantments' damage protection. */
    static boolean hasEvents21() {
        return Has.EVENTS_21;
    }

    /** Events 2.22: the enderman's stare check, the riptide spin's hit and a block acting on an entity inside it. */
    static boolean hasEvents22() {
        return Has.EVENTS_22;
    }

    /** Events 2.23: the slime pathfinder events and the players' natural spawn radius. */
    static boolean hasEvents23() {
        return Has.EVENTS_23;
    }

    /** Events 2.24: {@code STRUCTURE_GENERATE} on the generator threads, inside-block events of every block. */
    static boolean hasEvents24() {
        return Has.EVENTS_24;
    }

    /** Events 1.35: the pre-login carries the profile's properties and takes a changed profile. */
    static boolean hasEvents35() {
        return Has.EVENTS_35;
    }

    /** Events 1.41: the damage event reports the armour, Resistance, absorption and helmet its modifiers need. */
    static boolean hasEvents41() {
        return Has.EVENTS_41;
    }

    /** Events 1.43: the lock of a block's menu is asked on its own, and a crafter prepares its result. */
    static boolean hasEvents43() {
        return Has.EVENTS_43;
    }

    /** Events 1.45: where a player respawns is asked before it does. */
    static boolean hasEvents45() {
        return Has.EVENTS_45;
    }

    /** Events 1.46: login and server list ping events carry the host as the client sent it. */
    static boolean hasEvents46() {
        return Has.EVENTS_46;
    }

    /** Events 1.47: a built world is announced before its first chunk. */
    static boolean hasEvents47() {
        return Has.EVENTS_47;
    }

    /** Events 1.48: a bow's shot carries its draw (0 to 1), before it the arrow's speed. */
    static boolean hasEvents48() {
        return Has.EVENTS_48;
    }

    /**
     * Events 1.49: the projectile of a shot is made before its event and can be replaced; a hurt
     * vehicle's event names the entity that hit it.
     */
    static boolean hasEvents49() {
        return Has.EVENTS_49;
    }

    /** Events 1.50: deaths are asked about, with all their values, before anything of them happens. */
    static boolean hasEvents50() {
        return Has.EVENTS_50;
    }

    /** Events 1.52: a compost event says by how many levels the item raises the composter. */
    static boolean hasEvents52() {
        return Has.EVENTS_52;
    }

    /**
     * Events 1.53: a drag's resulting stacks and the rest on the cursor, which can be changed as
     * a moved item, an enchantment's item, cost and enchantments can.
     */
    static boolean hasEvents53() {
        return Has.EVENTS_53;
    }

    /** Events 1.55: the message of a chat command is asked for, whoever runs it. */
    static boolean hasEvents55() {
        return Has.EVENTS_55;
    }

    /** Entities 1.27: sitting mobs and jumping players. */
    static boolean hasEntities27() {
        return Has.ENTITIES_27;
    }

    /** Entities 1.28: the seed and records of a vehicle's loot, the name of a cart's command block. */
    static boolean hasEntities28() {
        return Has.ENTITIES_28;
    }

    /** Blocks 1.16: the seed and records of a container's loot. */
    static boolean hasBlocks16() {
        return Has.BLOCKS_16;
    }

    /** Events 1.57: the damage event reports the last hit's damage while within its cool-down. */
    static boolean hasEvents57() {
        return Has.EVENTS_57;
    }

    /** Events 1.59: the splash events name what the potion hit, and a breaking potion's water has its own. */
    static boolean hasEvents59() {
        return Has.EVENTS_59;
    }

    /** Events 1.63: every craft of a crafting grid has its event while the click runs. */
    static boolean hasEvents63() {
        return Has.EVENTS_63;
    }

    /** Events 1.65: the experience of furnaces and grindstones without a {@code FURNACE_EXTRACT} has its event. */
    static boolean hasEvents65() {
        return Has.EVENTS_65;
    }

    /**
     * Events 1.75: the push of an explosion or a mace, what set off TNT itself, the bolt of a
     * transformation, breeding with an egg, and what the layer must not report (a golem's items).
     */
    static boolean hasEvents75() {
        return Has.EVENTS_75;
    }

    /** Events 1.81: what sets a respawn point, and its place, whether it is forced and what the player is told. */
    static boolean hasEvents81() {
        return Has.EVENTS_81;
    }

    /**
     * Events 1.87: a respawn point cleared at a respawn, the lines of a sign with their style, and
     * where the last teleport put the rider of a steered vehicle.
     */
    static boolean hasEvents87() {
        return Has.EVENTS_87;
    }

    /** Events 1.107: what dealt damage where its type names something wider (poison, a sweep attack). */
    static boolean hasEvents107() {
        return Has.EVENTS_107;
    }

    /** Entities 1.16: an entity's motion without its whole data ({@code entities.velocity}). */
    static boolean hasVelocity() {
        return Has.ENTITIES_16;
    }

    /** Worlds 1.15: {@code locate_structure} searches several structures at once (one locate event). */
    static boolean hasLocateMany() {
        return Has.LOCATE_MANY;
    }

    static void players(String what) {
        need(Has.PLAYERS, what, "players 1.8");
    }

    static boolean hasPlayers() {
        return Has.PLAYERS;
    }

    static void server(String what) {
        need(Has.SERVER, what, "server 1.4");
    }

    static void recipes(String what) {
        need(Has.RECIPES, what, "recipes 1.2");
    }

    // ----- Values

    static MemorySegment flag(boolean v) {
        MemorySegment rec = Native.scratchKept().alloc(SoulCore.Value.SIZE);
        rec.fill((byte) 0);
        rec.set(JAVA_INT, SoulCore.Value.tag, SoulCore.VALUE_TAG_BOOL);
        rec.set(JAVA_LONG, SoulCore.Value.i, v ? 1 : 0);
        return rec;
    }

    static MemorySegment integer(long v) {
        MemorySegment rec = Native.scratchKept().alloc(SoulCore.Value.SIZE);
        rec.fill((byte) 0);
        rec.set(JAVA_INT, SoulCore.Value.tag, SoulCore.VALUE_TAG_INT);
        rec.set(JAVA_LONG, SoulCore.Value.i, v);
        rec.set(JAVA_DOUBLE, SoulCore.Value.f, v);
        return rec;
    }

    static MemorySegment real(double v) {
        MemorySegment rec = Native.scratchKept().alloc(SoulCore.Value.SIZE);
        rec.fill((byte) 0);
        rec.set(JAVA_INT, SoulCore.Value.tag, SoulCore.VALUE_TAG_FLOAT);
        rec.set(JAVA_DOUBLE, SoulCore.Value.f, v);
        return rec;
    }

    static MemorySegment uuid(UUID id) {
        MemorySegment rec = Native.scratchKept().alloc(SoulCore.Value.SIZE);
        rec.fill((byte) 0);
        rec.set(JAVA_INT, SoulCore.Value.tag, SoulCore.VALUE_TAG_UUID);
        if (id != null) {
            MemorySegment.copy(Native.scratchKept().uuid(id), 0, rec, SoulCore.Value.uuid, SoulCore.Uuid.SIZE);
        }
        return rec;
    }

    /** The UUID of a {@code Value}; null for the nil UUID. */
    static UUID uuidOf(MemorySegment v) {
        UUID id = Native.uuid(v.asSlice(SoulCore.Value.uuid, SoulCore.Uuid.SIZE));
        return id.getMostSignificantBits() == 0 && id.getLeastSignificantBits() == 0 ? null : id;
    }

    // ----- Entities

    /** An action record with the action's text ({@code ActionSpec.data}). */
    private static MemorySegment spec(Native.Scratch s, int action, long arg, UUID target, String data) {
        MemorySegment spec = s.alloc(SoulEntities.ActionSpec.SIZE);
        spec.fill((byte) 0);
        spec.set(JAVA_INT, SoulEntities.ActionSpec.size, (int) SoulEntities.ActionSpec.SIZE);
        spec.set(JAVA_INT, SoulEntities.ActionSpec.action, action);
        spec.set(JAVA_LONG, SoulEntities.ActionSpec.arg, arg);
        if (target != null) {
            MemorySegment.copy(s.uuid(target), 0, spec, SoulEntities.ActionSpec.target, SoulCore.Uuid.SIZE);
        }
        if (data != null) {
            MemorySegment.copy(s.str(data), 0, spec, SoulEntities.ActionSpec.data, SoulCore.Str.SIZE);
        }
        return spec;
    }

    /** Runs an action of entities 1.11; the {@code Value} it wrote. */
    static MemorySegment act(Entity e, int action, long arg, UUID target, String data, String what) {
        entities(what);
        var s = Native.scratch();
        MemorySegment spec = spec(s, action, arg, target, data);
        MemorySegment out = s.alloc(SoulCore.Value.SIZE);
        int status = SoulEntities.act(Ctx.current(), s.uuid(e.getUniqueId()), spec, out);
        if (status == SoulCore.STATUS_INVALID_ARGUMENT) {
            throw new IllegalArgumentException(what + ": not possible for this entity or argument");
        }
        Ctx.check(status, what);
        return out;
    }

    static long actInt(Entity e, int action, long arg, String what) {
        return act(e, action, arg, null, null, what).get(JAVA_LONG, SoulCore.Value.i);
    }

    /** Runs a text action of entities 1.11 ({@code act_text}). */
    static String actText(Entity e, int action, String what) {
        return actText(e, action, 0, what);
    }

    /** Runs a text action with an argument ({@code act_text}). */
    static String actText(Entity e, int action, long arg, String what) {
        entities(what);
        var s = Native.scratch();
        MemorySegment spec = spec(s, action, arg, null, null);
        MemorySegment id = s.uuid(e.getUniqueId());
        int[] status = {0};
        String text = Native.readString(buf -> status[0] = SoulEntities.act_text(Ctx.current(), id, spec, buf));
        if (text == null) {
            Ctx.check(status[0], what);
        }
        return text == null ? "" : text;
    }

    static double prop(Entity e, int prop, String what) {
        entities(what);
        return Api.number(VEntityGameActs.value(e, prop, what));
    }

    /** An integer property, with all its 64 bits. */
    static long propLong(Entity e, int prop, String what) {
        entities(what);
        return VEntityGameActs.value(e, prop, what).get(JAVA_LONG, SoulCore.Value.i);
    }

    static void setProp(Entity e, int prop, long value, String what) {
        entities(what);
        VEntityGameActs.set(e, prop, integer(value), what);
    }

    // ----- Blocks

    private static MemorySegment blockValue(World world, int x, int y, int z, int prop, String what) {
        blocks(what);
        var s = Native.scratch();
        MemorySegment out = s.alloc(SoulCore.Value.SIZE);
        Ctx.check(
                SoulBlocks.prop(Ctx.current(), s.world(Api.handle(((VWorld) world).id)), s.pos(x, y, z), prop, out),
                what);
        return out;
    }

    static double temperature(VBlock block) {
        NativeAccess.requireChunk(block.world, block.x >> 4, block.z >> 4);
        return Api.number(blockValue(
                block.world, block.x, block.y, block.z, SoulBlocks.BLOCK_PROP_TEMPERATURE, "Block.getTemperature"));
    }

    private static <T> T withBlock(org.bukkit.block.BlockState state, String what, Supplier<T> operation) {
        blocks(what);
        VTileState tile = (VTileState) state;
        tile.requireTarget();
        return operation.get();
    }

    static double blockNumber(org.bukkit.block.BlockState tile, int prop, String what) {
        return withBlock(
                tile,
                what,
                () -> Api.number(blockValue(tile.getWorld(), tile.getX(), tile.getY(), tile.getZ(), prop, what)));
    }

    /** An integer property, with all its 64 bits. */
    static long blockLong(org.bukkit.block.BlockState tile, int prop, String what) {
        return withBlock(
                tile,
                what,
                () -> blockValue(tile.getWorld(), tile.getX(), tile.getY(), tile.getZ(), prop, what)
                        .get(JAVA_LONG, SoulCore.Value.i));
    }

    static UUID blockUuid(org.bukkit.block.BlockState tile, int prop, String what) {
        return withBlock(
                tile,
                what,
                () -> uuidOf(blockValue(tile.getWorld(), tile.getX(), tile.getY(), tile.getZ(), prop, what)));
    }

    static void setBlock(org.bukkit.block.BlockState tile, int prop, Supplier<MemorySegment> value, String what) {
        withBlock(tile, what, () -> {
            Ctx.check(setBlockNow(tile.getWorld(), tile.getX(), tile.getY(), tile.getZ(), prop, value), what);
            return null;
        });
    }

    static int setBlockNow(World world, int x, int y, int z, int prop, Supplier<MemorySegment> value) {
        var s = Native.scratch();
        MemorySegment handle = s.world(Api.handle(((VWorld) world).id));
        MemorySegment pos = s.pos(x, y, z);
        return SoulBlocks.set_prop(Ctx.current(), handle, pos, prop, value.get());
    }

    // ----- Worlds

    static double worldNumber(World world, int prop, String what) {
        worlds(what);
        var s = Native.scratch();
        MemorySegment out = s.alloc(SoulCore.Value.SIZE);
        Ctx.check(SoulWorlds.prop(Ctx.current(), s.world(Api.handle(((VWorld) world).id)), prop, out), what);
        return Api.number(out);
    }

    static void setWorld(World world, int prop, Supplier<MemorySegment> value, String what) {
        worlds(what);
        Ctx.check(setWorldNow(world, prop, value), what);
    }

    private static int setWorldNow(World world, int prop, Supplier<MemorySegment> value) {
        var s = Native.scratch();
        MemorySegment handle = s.world(Api.handle(((VWorld) world).id));
        return SoulWorlds.set_prop(Ctx.current(), handle, prop, value.get());
    }
}

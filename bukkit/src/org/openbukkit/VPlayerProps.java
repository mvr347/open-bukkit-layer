// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.JAVA_DOUBLE;
import static java.lang.foreign.ValueLayout.JAVA_FLOAT;
import static java.lang.foreign.ValueLayout.JAVA_INT;

import java.lang.foreign.MemorySegment;
import java.util.UUID;
import org.bukkit.entity.Player;
import org.openbukkit.abi.*;
import org.openbukkit.jvm.Native;

/** A player's properties as the server keeps them (read and written), its statistics, food, experience and hands. */
public abstract class VPlayerProps extends org.bukkit.craftbukkit.entity.CraftPlayer implements Player {
    protected VPlayerProps(VWorld world, UUID uuid) {
        super(world, uuid);
    }

    volatile String name;

    /** Re-declared with Player's return type: {@link VPlayer} implements it. */
    @Override
    public abstract org.bukkit.entity.Player.Spigot spigot();

    /** Global roster data for this session. Keep any scratch arguments of the caller. */
    MemorySegment info() {
        Final last = view();
        if (last != null) {
            return last.info;
        }
        requireSession();
        var s = Native.scratchKept();
        MemorySegment info = s.alloc(SoulPlayers.PlayerInfo.SIZE);
        info.set(JAVA_INT, SoulPlayers.PlayerInfo.size, (int) SoulPlayers.PlayerInfo.SIZE);
        int status = SoulPlayers.info(Native.plugin, s.uuid(uuid), info);
        last = view();
        if (last != null) {
            return last.info; // the quit began during the read
        }
        Ctx.check(status, "Player info");
        requireSession();
        return info;
    }

    /**
     * What the player was when its session ended: as Paper's player object after the quit, this
     * handle keeps answering with its final state (AuthMe and CMI read it in tasks after the quit)
     * and takes changes that no longer reach the saved player. Null while the session runs.
     */
    private volatile Final ended;

    /**
     * What the player was when its quit began: while the quit listeners run, only their thread
     * still sees the player in its world, so other threads (as Paper's, which read the player
     * object meanwhile) answer from this until the session's final state replaces it.
     */
    private volatile Final quitting;

    private record Final(
            MemorySegment info,
            java.util.Map<Integer, Double> props,
            java.util.Map<String, String> slots,
            String brand,
            io.papermc.paper.mods.ModList mods,
            java.net.InetSocketAddress virtualHost,
            org.bukkit.Location location,
            java.util.Map<String, Object> data,
            String nbt,
            java.util.Map<String, KeptAttribute> attributes,
            PlayerRecords records) {}

    /** An attribute of a kept state. */
    record KeptAttribute(double[] values, java.util.List<VEntity.Modifier> modifiers) {}

    /** The state reads answer from: the final one, or the quit's on other threads than the quit listeners'; null otherwise. */
    private Final view() {
        Final last = ended;
        if (last != null) {
            return last;
        }
        Final early = quitting;
        return early != null && !Events.quitting((VPlayer) this) ? early : null;
    }

    /** Every property the ABI knows (its constants PROP_*), read once for the final state. */
    private static final int[] PROPS = java.util.Arrays.stream(SoulEntities.class.getFields())
            .filter(f -> f.getName().startsWith("PROP_")
                    && f.getType() == int.class
                    && java.lang.reflect.Modifier.isStatic(f.getModifiers()))
            .mapToInt(f -> {
                try {
                    return f.getInt(null);
                } catch (IllegalAccessException e) {
                    throw new IllegalStateException(e);
                }
            })
            .distinct()
            .toArray();

    /**
     * Takes the final state on the player's world while the server still has it (after the quit
     * listeners, before the layer lets the player go). Properties the server does not report for
     * a player are left out, so reads of those still fail instead of answering a made-up value.
     */
    final void endSession() {
        Final last = null;
        while (last == null) {
            settleQuit();
            synchronized (quitChanges) {
                if (!quitChanges.isEmpty()) continue;
                last = capture();
                left = new Left(
                        last.records == null ? null : last.records.copy(),
                        new java.util.LinkedHashMap<>(last.data),
                        last.nbt,
                        last.location.getWorld());
                ended = last;
                quitting = null;
            }
        }
        org.bukkit.Location at = last.location;
        ((VEntityBase) this).remember(at.getWorld(), at.getX(), at.getY(), at.getZ(), at.getYaw(), at.getPitch());
    }

    /** What the server saves of a player that quit. */
    record Left(PlayerRecords records, java.util.Map<String, Object> data, String nbt, org.bukkit.World world) {
        /** As its saved data ({@code players.saved_data}). */
        @SuppressWarnings("unchecked")
        java.util.Map<String, Object> saved() {
            var all = (java.util.Map<String, Object>) Snbt.parse(nbt);
            if (world instanceof VWorld in) all.putIfAbsent("Dimension", in.dimensionKey());
            all.put("BukkitValues", data);
            return all;
        }
    }

    /** What the server saves of this player, from its quit until {@link OfflineStats#leaving} finds it saved. */
    volatile Left left;

    /**
     * What other threads changed while the quit listeners run: their thread has the world, so it makes
     * the changes there ({@link #settleQuit}), and the player is saved with them, as on Paper. Also the
     * lock of {@link #quitting} and its end.
     */
    private final java.util.ArrayDeque<Runnable> quitChanges = new java.util.ArrayDeque<>();

    /** Whether {@link #settleQuit} runs; only its thread uses this. */
    private boolean settling;

    /**
     * On the thread of the quit listeners: makes what other threads changed meanwhile, before it reads
     * or changes the player itself. Without the lock: a change may call plugins.
     */
    final void settleQuit() {
        if (quitting == null || settling || !Events.quitting((VPlayer) this)) return;
        settling = true;
        try {
            while (true) {
                Runnable change;
                synchronized (quitChanges) {
                    change = quitChanges.poll();
                }
                if (change == null) return;
                try {
                    change.run();
                } catch (RuntimeException e) {
                    Layer.server
                            .getLogger()
                            .log(java.util.logging.Level.WARNING, "A change of a player that quits did not apply", e);
                }
            }
        } finally {
            settling = false;
        }
    }

    /**
     * Takes a change made while the quit listeners run into the state other threads read ({@code
     * kept}). Another thread's waits for the listeners' thread ({@code live}); that one makes its own at
     * once, and here too. False outside of that.
     */
    private boolean changeInQuit(java.util.function.Consumer<Final> kept, Runnable live) {
        if (quitting == null) return false;
        boolean own = Events.quitting((VPlayer) this);
        if (own) {
            if (settling) return false; // other threads have it already
            settleQuit();
            live.run();
        }
        synchronized (quitChanges) {
            Final early = quitting;
            if (early == null) return own;
            kept.accept(early);
            if (!own) quitChanges.add(live);
            return true;
        }
    }

    private boolean changeStatisticInQuit(String criteria, java.util.function.IntUnaryOperator by) {
        return changeInQuit(
                early -> {
                    if (early.records == null) return;
                    if (Events.quitting((VPlayer) this)) early.records.statistic(criteria, statistic(criteria));
                    else early.records.change(criteria, by);
                },
                () -> storeStatistic(criteria, by.applyAsInt(statistic(criteria))));
    }

    /** {@link #changeInQuit} of an advancement's criterion. */
    final boolean changeCriterionInQuit(String advancement, String criterion, Long at, Runnable live) {
        return changeInQuit(
                early -> {
                    if (early.records != null) early.records.criterion(advancement, criterion, at);
                },
                live);
    }

    /**
     * Takes a persistent value ({@code nbt}, null removes it) as {@link #changeInQuit}, or once the
     * session ended into its final state alone, as {@link #keepFinal}; false while the session runs.
     */
    final boolean keepData(String name, Object nbt, Runnable live) {
        if (login != null) return false;
        if (changeInQuit(early -> put(early.data, name, nbt), live)) return true;
        Final last = ended;
        if (last == null) return false;
        put(last.data, name, nbt);
        return true;
    }

    private static void put(java.util.Map<String, Object> data, String name, Object nbt) {
        synchronized (data) {
            if (nbt == null) data.remove(name);
            else data.put(name, nbt);
        }
    }

    /** Takes the state other threads read while the quit listeners run (on the quit's thread, before them). */
    final void beginQuit() {
        try {
            quitting = capture();
            getCompassTarget(); // the last one: the layer keeps it
        } catch (IllegalStateException e) {
            // not readable any more: other threads' reads fail as before, the quit goes on
        }
    }

    private Final capture() {
        MemorySegment info = MemorySegment.ofArray(new long[(int) ((SoulPlayers.PlayerInfo.SIZE + 7) / 8)]);
        info.copyFrom(info().asSlice(0, SoulPlayers.PlayerInfo.SIZE));
        var props = new java.util.concurrent.ConcurrentHashMap<Integer, Double>();
        for (int prop : PROPS) {
            Native.scratch();
            int[] status = new int[1];
            double value = Api.prop(uuid, prop, status);
            if (status[0] == SoulCore.STATUS_OK) {
                props.put(prop, value);
            }
        }
        var slots = new java.util.HashMap<String, String>();
        for (String slot : VPlayerInventory.slotNames()) {
            String[] snbt = new String[1];
            if (EntityApi.slot(uuid, slot, snbt) == SoulCore.STATUS_OK) {
                slots.put(slot, snbt[0]);
            }
        }
        // Paper keeps the client brand, the mods and the handshake host on the player object.
        return new Final(
                info,
                props,
                java.util.Map.copyOf(slots),
                getClientBrandName(),
                VModList.ofPlayer(uuid),
                getVirtualHost(),
                getLocation(),
                VEntityData.of((VPlayer) this).snapshot(),
                NativeAccess.entityData(this),
                ((VEntity) this).attributesNow(),
                PlayerRecords.take(uuid));
    }

    /** What plugins changed since the login began; null outside the login. */
    private volatile LoginPlayer login;

    /** The player of the login events answers as Mojang's new player and takes changes ({@link LoginPlayer}). */
    final void beginLogin(VWorld overworld) {
        var info = MemorySegment.ofArray(new long[(int) ((SoulPlayers.PlayerInfo.SIZE + 7) / 8)]);
        var props = new java.util.concurrent.ConcurrentHashMap<Integer, Double>();
        for (int prop : PROPS) {
            props.put(prop, LoginPlayer.fresh(prop));
        }
        // As there: turned at random until the saved data or the spawn gives it a place.
        float yaw = (float) (Math.random() * 360);
        props.put(SoulEntities.PROP_YAW, (double) yaw);
        var slots = new java.util.concurrent.ConcurrentHashMap<String, String>();
        for (String slot : VPlayerInventory.slotNames()) {
            slots.put(slot, "{}");
        }
        var attributes = new java.util.concurrent.ConcurrentHashMap<String, KeptAttribute>();
        for (org.bukkit.attribute.Attribute attribute : org.bukkit.Registry.ATTRIBUTE) {
            String name = attribute.getKey().toString();
            Double base = EntityDefaults.base(org.bukkit.entity.EntityType.PLAYER, name);
            if (base != null) attributes.put(name, new KeptAttribute(new double[] {base, base}, java.util.List.of()));
        }
        var changes = new LoginPlayer(uuid);
        login = changes;
        ((VEntityBase) this).remember(overworld, 0, 0, 0, yaw, 0);
        ended = new Final(
                info,
                props,
                slots,
                null,
                VModList.EMPTY,
                null,
                new org.bukkit.Location(overworld, 0, 0, 0, yaw, 0),
                changes.data,
                changes.nbt(yaw),
                attributes,
                null);
    }

    /** The player entered the world: from now on this handle reads and writes the server's. */
    final void endLogin() {
        LoginPlayer changes = login;
        if (changes == null) return;
        login = null;
        ended = null;
        ((VEntityBase) this).forgetLocation();
        try {
            changes.apply((VPlayer) this);
        } catch (RuntimeException e) {
            Layer.server
                    .getLogger()
                    .log(java.util.logging.Level.WARNING, "Changes of a player in its login events did not apply", e);
        }
    }

    /** What plugins changed since the login began; null outside the login. */
    final LoginPlayer login() {
        return login;
    }

    /** The slot of the inventory behind the selected hand: the login has no server to tell it. */
    private static String loginSlot(Final fresh, String slot) {
        return slot.equals("weapon.mainhand")
                ? "container."
                        + fresh.props
                                .get(SoulEntities.PROP_PLAYER_SELECTED_SLOT)
                                .intValue()
                : slot;
    }

    /** Whether this is the player of the login events, in no world yet ({@link LoginPlayer}). */
    final boolean loggingIn() {
        return login != null;
    }

    /** Whether the login has this change of a slot; false outside the login. */
    final boolean keepLoginSlot(String slot, String snbt) {
        LoginPlayer changes = login;
        Final fresh = ended;
        if (changes == null || fresh == null) return false;
        String own = loginSlot(fresh, slot);
        changes.slot(own, snbt);
        fresh.slots.put(own, snbt);
        return true;
    }

    /** Whether the login has this base of an attribute; false outside the login. */
    final boolean keepLoginBase(String attribute, double value) {
        LoginPlayer changes = login;
        Final fresh = ended;
        if (changes == null || fresh == null) return false;
        changes.base(attribute, value);
        KeptAttribute now = fresh.attributes.get(attribute);
        loginAttribute(fresh, attribute, value, now == null ? java.util.List.of() : now.modifiers);
        return true;
    }

    /** Whether the login has this modifier of an attribute, set ({@code m}) or taken away (null); false outside the login. */
    final boolean keepLoginModifier(String attribute, String id, VEntity.Modifier m) {
        LoginPlayer changes = login;
        Final fresh = ended;
        if (changes == null || fresh == null) return false;
        KeptAttribute now = fresh.attributes.get(attribute);
        if (now == null) return true;
        var all = new java.util.ArrayList<>(now.modifiers);
        boolean there = all.removeIf(o -> o.id().equals(id));
        if (m != null) {
            if (there) {
                throw new IllegalArgumentException("Modifier is already applied on this attribute!");
            }
            all.add(m);
        }
        var kept = java.util.List.copyOf(all);
        changes.modifiers(attribute, kept);
        loginAttribute(fresh, attribute, now.values[0], kept);
        return true;
    }

    /** An attribute of the login's player, and what follows from it: its health is at most its maximum. */
    private static void loginAttribute(
            Final fresh, String attribute, double base, java.util.List<VEntity.Modifier> modifiers) {
        double value = VEntityCore.attributeValue(attribute, base, modifiers);
        fresh.attributes.put(attribute, new KeptAttribute(new double[] {base, value}, modifiers));
        if (attribute.equals("minecraft:max_health")) {
            fresh.props.put(SoulEntities.PROP_MAX_HEALTH, value);
            fresh.props.computeIfPresent(SoulEntities.PROP_HEALTH, (k, health) -> Math.min(health, value));
        }
    }

    /** The statistics this handle answers from while the server has none of them: the login's or the final ones; null otherwise. */
    private PlayerRecords keptStatistics() {
        LoginPlayer changes = login;
        return changes != null ? changes.statistics : finalRecords();
    }

    /** Adds a change of the login events to a statistic of the player in the world. */
    final void count(String criteria, long amount) {
        if (amount != 0) {
            statistic(criteria, Math.clamp(statistic(criteria) + amount, 0, Integer.MAX_VALUE));
        }
    }

    /** Changes a statistic of the player in the world from the value it has. */
    final void changeStatistic(String criteria, java.util.function.IntUnaryOperator change) {
        statistic(criteria, change.applyAsInt(statistic(criteria)));
    }

    /** What the login's data (SNBT) says changed: its effects or its velocity. */
    final void loginChanged() {
        LoginPlayer changes = login;
        Final f = ended;
        if (changes == null || f == null) return;
        String nbt = changes.nbt(f.location.getYaw());
        ended = new Final(
                f.info,
                f.props,
                f.slots,
                f.brand,
                f.mods,
                f.virtualHost,
                f.location,
                f.data,
                nbt,
                f.attributes,
                f.records);
    }

    /** Whether the session ended and this handle answers from its final state. */
    final boolean ended() {
        return ended != null;
    }

    /** Whether this handle answers reads from a kept state: the session ended, or another thread reads during the quit. */
    final boolean answersKept() {
        return view() != null;
    }

    /**
     * Where the player is for a thread outside the layer's callbacks (a voice chat's packet
     * thread, a plugin's own thread, an async task), into {@code into}: its feet, or with {@code
     * eye} its eyes, as its world published them at the end of its last tick ({@code
     * players.position}). Paper's player object answers such a thread at once; a read through the
     * world's owner would wait for its tick on every call. False on the callback's thread, from a
     * host without it or for a player in no world: the caller reads through the owner.
     */
    final boolean publishedLocation(org.bukkit.Location into, boolean eye) {
        return !Ctx.mine() && lastPublishedLocation(into, eye);
    }

    /** Whether the player lived at the end of its world's last tick; asks no world. */
    final boolean publishedAlive() {
        if (SoulPlayers.hostMinor() < 9) return get(SoulEntities.PROP_HEALTH) > 0;
        var s = Native.scratch();
        MemorySegment out = s.alloc(SoulPlayers.PlayerPosition.SIZE);
        out.set(JAVA_INT, SoulPlayers.PlayerPosition.size, (int) SoulPlayers.PlayerPosition.SIZE);
        // One that is in no world yet, or between two, has not died there.
        return SoulPlayers.position(Native.plugin, s.uuid(uuid), out) != SoulCore.STATUS_OK
                || (out.get(JAVA_INT, SoulPlayers.PlayerPosition.flags) & SoulPlayers.POSITION_FLAG_ALIVE) != 0;
    }

    /** {@link #publishedLocation} on any thread and in any phase of a callback: it asks no world. */
    final boolean lastPublishedLocation(org.bukkit.Location into, boolean eye) {
        if (SoulPlayers.hostMinor() < 9) return false;
        var s = Native.scratch();
        MemorySegment out = s.alloc(SoulPlayers.PlayerPosition.SIZE);
        out.set(JAVA_INT, SoulPlayers.PlayerPosition.size, (int) SoulPlayers.PlayerPosition.SIZE);
        if (SoulPlayers.position(Native.plugin, s.uuid(uuid), out) != SoulCore.STATUS_OK) return false;
        VWorld w = Layer.server.world(EntityApi.worldIndex(out, SoulPlayers.PlayerPosition.world));
        if (w == null) return false;
        long at = eye ? SoulPlayers.PlayerPosition.eye : SoulPlayers.PlayerPosition.pos;
        into.setWorld(w);
        into.set(
                out.get(JAVA_DOUBLE, at + SoulCore.Vec3.x),
                out.get(JAVA_DOUBLE, at + SoulCore.Vec3.y),
                out.get(JAVA_DOUBLE, at + SoulCore.Vec3.z));
        into.setYaw(out.get(JAVA_FLOAT, SoulPlayers.PlayerPosition.yaw));
        into.setPitch(out.get(JAVA_FLOAT, SoulPlayers.PlayerPosition.pitch));
        return true;
    }

    /** Where the player was in the kept state reads answer from ({@link #answersKept}); null otherwise. */
    final org.bukkit.Location keptLocation() {
        Final last = view();
        return last == null ? null : last.location;
    }

    /**
     * The final stack (SNBT) in a slot of an ended session; null while it runs or when it was not
     * reported. Writes have no final state: they would reach no saved player, and a plugin that
     * moves items out of it would duplicate them.
     */
    final String finalSlot(String slot) {
        Final last = view();
        return last == null ? null : last.slots.get(login != null ? loginSlot(last, slot) : slot);
    }

    /** The persistent data of an ended session as NBT by key, as Paper keeps it; null while it runs. */
    final java.util.Map<String, Object> finalData() {
        Final last = view();
        if (last == null) return null;
        if (login != null) return last.data;
        synchronized (last.data) {
            return new java.util.LinkedHashMap<>(last.data);
        }
    }

    /** What Vanilla saves of the player (SNBT) in an ended session; null while it runs. */
    final String finalNbt() {
        Final last = view();
        return last == null ? null : last.nbt;
    }

    /** An attribute of an ended session; null while it runs ({@link #answersKept}) or without the attribute. */
    final KeptAttribute finalAttribute(String key) {
        Final last = view();
        return last == null ? null : last.attributes.get(key);
    }

    /** The statistics and advancements of an ended session; null while it runs or when they were not taken. */
    final PlayerRecords finalRecords() {
        Final last = view();
        return last == null ? null : last.records;
    }

    /** The client brand of an ended session, as Paper keeps it; null while it runs. */
    final String finalBrand() {
        Final last = view();
        return last == null ? null : last.brand;
    }

    /** The client's mods in an ended session, as Paper keeps them; null while it runs. */
    final io.papermc.paper.mods.ModList finalMods() {
        Final last = view();
        return last == null ? null : last.mods;
    }

    /** The handshake host of an ended session, as Paper keeps it; null while it runs. */
    final java.net.InetSocketAddress finalVirtualHost() {
        Final last = view();
        return last == null ? null : last.virtualHost;
    }

    /** The final value of a property of an ended session; null while it runs or when it was not reported. */
    final Double finalProp(int prop) {
        Final last = view();
        return last == null ? null : last.props.get(prop);
    }

    void requireSession() {
        if (!there()) {
            throw new IllegalStateException("Player session is no longer active");
        }
    }

    /** Runs a read-modify-write of the current session: refused once the session ended. */
    <T> T live(java.util.function.Supplier<T> action) {
        requireSession();
        return action.get();
    }

    void change(Runnable action) {
        live(() -> {
            action.run();
            return null;
        });
    }

    /** A client request of the current session. */
    void request(java.util.function.IntSupplier call, String what) {
        requireSession();
        Ctx.check(call.getAsInt(), what);
    }

    /** What the client last reported in {@code client_information}; null before it said. */
    volatile ClientEvents.Options clientOptions;

    ClientEvents.Options options() {
        ClientEvents.Options o = clientOptions;
        return o == null ? ClientEvents.Options.DEFAULT : o;
    }

    // Food regeneration and starvation rates (soulshale.entities 1.3); a server without them runs
    // Vanilla's fixed 10, 80 and 80 ticks.

    /**
     * Whether the server keeps per-player food rates (asked once the first rate is used), and
     * their properties (soulshale.entities 1.3, newer than the generated bindings).
     */
    private static final class FoodRates {
        static final boolean ON =
                !Native.table(SoulEntities.NAME, SoulEntities.MAJOR, 3).equals(MemorySegment.NULL);
        static final int SATURATED = 80;
        static final int UNSATURATED = 81;
        static final int STARVATION = 82;
    }

    @Override
    public int getSaturatedRegenRate() {
        return foodRate(FoodRates.SATURATED, 10);
    }

    @Override
    public void setSaturatedRegenRate(int ticks) {
        setFoodRate(FoodRates.SATURATED, ticks, 10, "HumanEntity.setSaturatedRegenRate");
    }

    @Override
    public int getUnsaturatedRegenRate() {
        return foodRate(FoodRates.UNSATURATED, 80);
    }

    @Override
    public void setUnsaturatedRegenRate(int ticks) {
        setFoodRate(FoodRates.UNSATURATED, ticks, 80, "HumanEntity.setUnsaturatedRegenRate");
    }

    @Override
    public int getStarvationRate() {
        return foodRate(FoodRates.STARVATION, 80);
    }

    @Override
    public void setStarvationRate(int ticks) {
        setFoodRate(FoodRates.STARVATION, ticks, 80, "HumanEntity.setStarvationRate");
    }

    private int foodRate(int prop, int vanilla) {
        return FoodRates.ON ? (int) get(prop) : vanilla;
    }

    private void setFoodRate(int prop, int ticks, int vanilla, String what) {
        if (FoodRates.ON) {
            set(prop, Math.max(ticks, 0));
        } else if (ticks != vanilla) {
            throw new UnsupportedOperationException(
                    "Open Bukkit Layer: " + what + " is not implemented yet (only Vanilla's " + vanilla + " ticks)");
        }
    }

    @Override
    public void resetPlayerTime() {
        setPlayerTime(0, true);
    }

    @Override
    public void resetPlayerWeather() {
        change(() -> {
            if (getPlayerWeather() != null) {
                set(SoulEntities.PROP_PLAYER_WEATHER, 0);
            }
        });
    }

    /** The connection has ended, but the world keeps the player until the quit handlers return. */
    volatile boolean leaving;

    /** The quit listeners run: every thread still finds the player, as on Paper. */
    volatile boolean quitCalled;

    /** A PlayerKickEvent went through for this player: its quit is KICKED, with the kick's leave message. */
    volatile boolean kicked;

    volatile net.kyori.adventure.text.Component kickLeaveMessage;

    double get(int prop) {
        Double last = finalProp(prop);
        if (last != null) {
            return last;
        }
        return live(() -> {
            Native.scratch();
            int[] status = new int[1];
            double value = Api.prop(uuid, prop, status);
            if (status[0] == SoulCore.STATUS_NOT_FOUND && finalProp(prop) instanceof Double kept) {
                return kept; // the read waited for the world while the player quit
            }
            Ctx.check(status[0], "Player property " + prop);
            return value;
        });
    }

    void set(int prop, double value) {
        set(prop, value, false);
    }

    /**
     * Takes a change of an ended session into its final state, as Paper's player object after
     * the quit takes it (the saved player keeps its own); false while the session runs.
     */
    final boolean keepFinal(int prop, double value) {
        Final last = ended;
        if (last == null) {
            return false;
        }
        last.props.put(prop, value);
        LoginPlayer changes = login;
        if (changes != null) changes.prop(prop, value);
        return true;
    }

    void set(int prop, double value, boolean refusable) {
        if (keepFinal(prop, value)) {
            return;
        }
        change(() -> {
            Native.scratch();
            int status = Api.setProp(uuid, prop, value);
            if (!refusable || status != SoulCore.STATUS_ERROR) {
                Ctx.check(status, "Player property " + prop);
            }
        });
    }

    /** The base entity of a lent player can lack its survival data, including the mandatory XP level. */
    java.util.Map<String, Object> savedPlayer() {
        java.util.function.Supplier<java.util.Map<String, Object>> read = () -> {
            String snbt = NativeAccess.entityData(this);
            if (snbt == null
                    || !(Snbt.parse(snbt) instanceof java.util.Map<?, ?> data)
                    || !data.containsKey("XpLevel")) {
                throw new IllegalStateException("Player data is unavailable");
            }
            @SuppressWarnings("unchecked")
            var result = (java.util.Map<String, Object>) data;
            return result;
        };
        return answersKept() ? read.get() : live(read);
    }

    // ----- Statistics

    /** The statistics and advancements threads without the world read together. */
    final SharedRecords sharedRecords = new SharedRecords();

    /** A copy that answers a read of this thread; null when the read asks the world. */
    final PlayerRecords copiedRecords() {
        return Ctx.mine() ? null : sharedRecords.read(() -> PlayerRecords.take(uuid), System::nanoTime);
    }

    private int statistic(String criteria) {
        PlayerRecords.asked();
        settleQuit();
        PlayerRecords last = keptStatistics();
        if (last != null) {
            return last.statistic(criteria);
        }
        return live(() -> {
            PlayerRecords copied = copiedRecords();
            if (copied != null) {
                return copied.statistic(criteria);
            }
            var s = Native.scratch();
            MemorySegment out = s.alloc(4);
            int status = SoulPlayers.statistic(Ctx.current(), s.uuid(uuid), s.str(criteria), out);
            if (status == SoulCore.STATUS_NOT_FOUND && finalRecords() instanceof PlayerRecords left) {
                return left.statistic(criteria); // the read waited for the world while the player quit
            }
            Ctx.check(status, "Player statistic " + criteria);
            return out.get(JAVA_INT, 0);
        });
    }

    /** A read and write of the statistics: of the final state once the session ended, as {@link #keepFinal}. */
    private void changeStatistics(Runnable action) {
        if (ended() && keptStatistics() != null) {
            action.run();
        } else {
            change(action);
        }
    }

    private void statistic(String criteria, int value) {
        if (value < 0) {
            throw new IllegalArgumentException("Value must be greater than or equal to 0");
        }
        LoginPlayer changes = login;
        if (changes != null) {
            changes.statistic(criteria, value);
            return;
        }
        if (changeStatisticInQuit(criteria, old -> value)) return;
        if (ended() && finalRecords() instanceof PlayerRecords last) {
            last.statistic(criteria, value);
            return;
        }
        storeStatistic(criteria, value);
    }

    private void storeStatistic(String criteria, int value) {
        change(() -> {
            var s = Native.scratch();
            Ctx.check(
                    SoulPlayers.set_statistic(Ctx.current(), s.uuid(uuid), s.str(criteria), value),
                    "Player statistic " + criteria);
            sharedRecords.changed();
        });
    }

    private void add(String criteria, int amount) {
        if (amount <= 0) {
            throw new IllegalArgumentException("Amount must be greater than 0");
        }
        if (changeStatisticInQuit(criteria, old -> (int) Math.min(Integer.MAX_VALUE, (long) old + amount))) return;
        changeStatistics(() ->
                statistic(criteria, (int) Math.min(Integer.MAX_VALUE, (long) statistic(criteria) + amount)));
    }

    private void subtract(String criteria, int amount) {
        if (amount <= 0) {
            throw new IllegalArgumentException("Amount must be greater than 0");
        }
        java.util.function.IntUnaryOperator less = old -> {
            if (old < amount) throw new IllegalArgumentException("Value must be greater than or equal to 0");
            return old - amount;
        };
        if (changeStatisticInQuit(criteria, less)) return;
        changeStatistics(() -> statistic(criteria, statistic(criteria) - amount));
    }

    @Override
    public int getStatistic(org.bukkit.Statistic statistic) {
        return statistic(VStatistics.criteria(statistic));
    }

    @Override
    public int getStatistic(org.bukkit.Statistic statistic, org.bukkit.Material material) {
        return statistic(VStatistics.criteria(statistic, material));
    }

    @Override
    public int getStatistic(org.bukkit.Statistic statistic, org.bukkit.entity.EntityType entityType) {
        return statistic(VStatistics.criteria(statistic, entityType));
    }

    @Override
    public void setStatistic(org.bukkit.Statistic statistic, int newValue) {
        statistic(VStatistics.criteria(statistic), newValue);
    }

    @Override
    public void setStatistic(org.bukkit.Statistic statistic, org.bukkit.Material material, int newValue) {
        statistic(VStatistics.criteria(statistic, material), newValue);
    }

    @Override
    public void setStatistic(org.bukkit.Statistic statistic, org.bukkit.entity.EntityType entityType, int newValue) {
        statistic(VStatistics.criteria(statistic, entityType), newValue);
    }

    @Override
    public void incrementStatistic(org.bukkit.Statistic statistic) {
        add(VStatistics.criteria(statistic), 1);
    }

    @Override
    public void incrementStatistic(org.bukkit.Statistic statistic, int amount) {
        add(VStatistics.criteria(statistic), amount);
    }

    @Override
    public void incrementStatistic(org.bukkit.Statistic statistic, org.bukkit.Material material) {
        add(VStatistics.criteria(statistic, material), 1);
    }

    @Override
    public void incrementStatistic(org.bukkit.Statistic statistic, org.bukkit.Material material, int amount) {
        add(VStatistics.criteria(statistic, material), amount);
    }

    @Override
    public void incrementStatistic(org.bukkit.Statistic statistic, org.bukkit.entity.EntityType entityType) {
        add(VStatistics.criteria(statistic, entityType), 1);
    }

    @Override
    public void incrementStatistic(
            org.bukkit.Statistic statistic, org.bukkit.entity.EntityType entityType, int amount) {
        add(VStatistics.criteria(statistic, entityType), amount);
    }

    @Override
    public void decrementStatistic(org.bukkit.Statistic statistic) {
        subtract(VStatistics.criteria(statistic), 1);
    }

    @Override
    public void decrementStatistic(org.bukkit.Statistic statistic, int amount) {
        subtract(VStatistics.criteria(statistic), amount);
    }

    @Override
    public void decrementStatistic(org.bukkit.Statistic statistic, org.bukkit.Material material) {
        subtract(VStatistics.criteria(statistic, material), 1);
    }

    @Override
    public void decrementStatistic(org.bukkit.Statistic statistic, org.bukkit.Material material, int amount) {
        subtract(VStatistics.criteria(statistic, material), amount);
    }

    @Override
    public void decrementStatistic(org.bukkit.Statistic statistic, org.bukkit.entity.EntityType entityType) {
        subtract(VStatistics.criteria(statistic, entityType), 1);
    }

    @Override
    public void decrementStatistic(
            org.bukkit.Statistic statistic, org.bukkit.entity.EntityType entityType, int amount) {
        subtract(VStatistics.criteria(statistic, entityType), amount);
    }

    // ----- Food, experience, hands

    @Override
    public float getSaturation() {
        return (float) get(SoulEntities.PROP_PLAYER_SATURATION);
    }

    @Override
    public void setSaturation(float value) {
        change(() -> set(SoulEntities.PROP_PLAYER_SATURATION, Math.max(0, Math.min(value, getFoodLevel()))));
    }

    @Override
    public float getExhaustion() {
        return (float) get(SoulEntities.PROP_PLAYER_EXHAUSTION);
    }

    @Override
    public void setExhaustion(float value) {
        set(SoulEntities.PROP_PLAYER_EXHAUSTION, Math.max(0, Math.min(value, 40)));
    }

    @Override
    public void setLevel(int level) {
        set(SoulEntities.PROP_PLAYER_XP_LEVEL, Math.max(0, level));
    }

    @Override
    public void setExp(float exp) {
        if (exp < 0 || exp > 1) {
            throw new IllegalArgumentException("Experience progress must be between 0.0 and 1.0 (" + exp + ")");
        }
        set(SoulEntities.PROP_PLAYER_XP_PROGRESS, exp);
    }

    /** Points from a level to the next (Vanilla's getXpNeededForNextLevel). */
    private static int xpNeeded(int level) {
        return level >= 30 ? 112 + (level - 30) * 9 : level >= 15 ? 37 + (level - 15) * 5 : 7 + level * 2;
    }

    @Override
    public int getExpToLevel() {
        return xpNeeded(getLevel());
    }

    /** Vanilla's giveExperiencePoints: level and progress, and the death screen score grows by the points. */
    @Override
    public void giveExp(int amount, boolean applyMending) {
        change(() -> givePoints(applyMending ? applyMending(amount) : amount));
    }

    private void givePoints(int amount) {
        int score = getDeathScreenScore();
        int total = Math.clamp((long) getTotalExperience() + amount, 0, Integer.MAX_VALUE);
        int level = getLevel();
        float progress = getExp() + (float) amount / xpNeeded(level);
        while (progress < 0) {
            float points = progress * xpNeeded(level);
            if (level > 0) {
                level--;
                progress = 1 + points / xpNeeded(level);
            } else {
                progress = 0;
                total = 0;
            }
        }
        while (progress >= 1) {
            progress = (progress - 1) * xpNeeded(level);
            level++;
            progress /= xpNeeded(level);
        }
        setDeathScreenScore(score + amount);
        setTotalExperience(total);
        setLevel(level);
        set(SoulEntities.PROP_PLAYER_XP_PROGRESS, progress);
    }

    @Override
    public void giveExpLevels(int amount) {
        change(() -> addLevels(amount));
    }

    private void addLevels(int amount) {
        int level = (int) Math.min((long) getLevel() + amount, Integer.MAX_VALUE);
        if (level < 0) {
            setLevel(0);
            setTotalExperience(0);
            set(SoulEntities.PROP_PLAYER_XP_PROGRESS, 0);
        } else {
            setLevel(level);
        }
    }

    @Override
    @SuppressWarnings("deprecation")
    public org.bukkit.inventory.ItemStack getItemInHand() {
        return getInventory().getItemInMainHand();
    }

    @Override
    @SuppressWarnings("deprecation")
    public void setItemInHand(org.bukkit.inventory.ItemStack item) {
        getInventory().setItemInMainHand(item);
    }

    @Override
    public org.bukkit.inventory.MainHand getMainHand() {
        return options().mainHand();
    }

    @Override
    public String getScoreboardEntryName() {
        return name;
    }

    @Override
    public void remove() {
        throw new UnsupportedOperationException("Calling Entity#remove on players produces undefined (bad) behavior");
    }

    /** CraftBukkit's {@code getPlayerTime}: the world's time plus the offset, or its day start plus it. */
    @Override
    public long getPlayerTime() {
        long time = getWorld().getFullTime();
        long offset = getPlayerTimeOffset();
        return isPlayerTimeRelative() ? time + offset : time - Math.floorMod(time, 24000L) + offset;
    }

    @Override
    public int getPing() {
        Native.scratch();
        return info().get(JAVA_INT, SoulPlayers.PlayerInfo.ping);
    }

    @Override
    public int getProtocolVersion() {
        var s = Native.scratch();
        MemorySegment out = s.alloc(4);
        Ctx.check(SoulNetwork.protocol_version(Native.plugin, out), "Player.getProtocolVersion");
        return out.get(JAVA_INT, 0);
    }
}

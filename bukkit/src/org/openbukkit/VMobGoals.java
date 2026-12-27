// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;

import com.destroystokyo.paper.entity.ai.Goal;
import com.destroystokyo.paper.entity.ai.GoalKey;
import com.destroystokyo.paper.entity.ai.GoalType;
import com.destroystokyo.paper.entity.ai.MobGoals;
import com.destroystokyo.paper.entity.ai.VanillaGoal;
import java.lang.foreign.MemorySegment;
import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Predicate;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Mob;
import org.openbukkit.abi.*;
import org.openbukkit.jvm.Native;

/**
 * Paper's mob goals on {@code soulshale.ai}: plugin goals are goals with a context, so their
 * {@code shouldActivate} and {@code tick} may call the API (the mob's own pathfinder, target and
 * look write at once); Vanilla goals are listed, removed and added back by their number.
 */
public final class VMobGoals implements MobGoals {
    static final VMobGoals INSTANCE = new VMobGoals();

    private VMobGoals() {}

    /** A plugin goal added to a mob. */
    private static final class Added {
        final Goal<?> goal;
        final Mob mob;
        /** The server's id, 0 before it has one. */
        long id;
        /** {@code start} ran and {@code stop} did not yet. */
        boolean running;

        Added(Goal<?> goal, Mob mob) {
            this.goal = goal;
            this.mob = mob;
        }

        /** {@code stop} of a goal that runs. */
        void stop() {
            if (running) {
                running = false;
                goal.stop();
            }
        }
    }

    /**
     * The goals of a mob that is in no world: not yet (a spawn's consumer), where Paper has them
     * already and the server gets what a plugin changes once the mob is in the world, or no more,
     * where Paper's mob keeps those it had.
     */
    static final class Draft {
        private final List<Listed> goals = new ArrayList<>();
        /** The Vanilla goals removed. */
        private final List<Info> removed = new ArrayList<>();
        /** The priorities of the plugin goals added. */
        private final Map<Listed, Integer> added = new java.util.IdentityHashMap<>();
        /** What a mob leaves the world with, until something asks for its goals ({@link #last}). */
        private List<Info> left;
        /** The plugin goals of {@link #left} by their id. */
        private final Map<Long, Added> own = new HashMap<>();

        private Draft(List<Info> left) {
            this.left = left;
            for (Info info : left) {
                Added a = info.id == 0 ? null : BY_ID.get(info.id);
                if (a != null) own.put(info.id, a);
            }
        }

        private synchronized List<Listed> goals(Mob mob) {
            if (left != null) {
                named(mob, left, own, goals);
                left = null;
            }
            return goals;
        }

        private Draft(Mob mob, long prepared) {
            if (prepared != 0 && SoulAi.hostMinor() >= 2) {
                List<Info> infos = new ArrayList<>();
                Ctx.check(
                        infos(sink -> SoulAi.prepared_goals(Native.plugin, prepared, sink), infos),
                        "MobGoals.getGoals");
                named(mob, infos, BY_ID, goals);
            }
        }

        void remove(Listed l) {
            goals.remove(l);
            if (added.remove(l) == null) {
                removed.add(l.info);
            }
            if (own.get(l.info.id) instanceof Added a) a.stop();
        }

        /** The mob is in the world now. */
        @SuppressWarnings("unchecked")
        void spawned(Mob mob) {
            removed.forEach(info -> removeVanilla(mob, info));
            for (Listed l : goals) {
                Integer priority = added.get(l);
                if (priority != null) {
                    INSTANCE.addGoal(mob, priority, (Goal<Mob>) l.goal);
                }
            }
        }
    }

    /** The goals the mob has now, for when it is out of the world ({@link VEntityCommon#dataNow}). */
    static Draft last(Mob mob) {
        List<Info> infos = new ArrayList<>();
        UUID uuid = mob.getUniqueId();
        read(uuid, infos);
        return new Draft(infos);
    }

    /** {@code mob}'s draft while it is in no world, else null. */
    private static Draft draft(Mob mob) {
        var state = VWorldGaps.Unspawned.state(mob);
        if (state == null) {
            if (!(mob instanceof VEntity v) || v.removedData == null) return null;
            Draft last = v.removedGoals;
            if (last == null) v.removedGoals = last = new Draft(List.of());
            return last;
        }
        if (state.goals == null) {
            state.goals = state.withMob(mob, prepared -> new Draft(mob, prepared));
        }
        return state.goals;
    }

    private static final AtomicLong IDS = new AtomicLong();
    /** The plugin goals by their user value. */
    private static final Map<Long, Added> GOALS = new ConcurrentHashMap<>();
    /** The plugin goals by the id the server gave them. */
    private static final Map<Long, Added> BY_ID = new ConcurrentHashMap<>();

    /** Paper's keys of the Vanilla goals ({@code VanillaGoal}: the name and the class it is for) by name. */
    private static final Map<String, GoalKey<?>> VANILLA = new HashMap<>();

    static {
        try {
            for (var field : VanillaGoal.class.getFields()) {
                if (field.get(null) instanceof GoalKey<?> key) {
                    VANILLA.put(key.getNamespacedKey().toString(), key);
                }
            }
        } catch (IllegalAccessException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    /** Paper's key of the Vanilla goal {@code name}. */
    static GoalKey<?> vanillaKey(String name) {
        GoalKey<?> key = VANILLA.get(name);
        return key != null ? key : GoalKey.of(Mob.class, NamespacedKey.fromString(name));
    }

    private static volatile MemorySegment canUse;
    private static volatile MemorySegment canContinue;
    private static volatile MemorySegment start;
    private static volatile MemorySegment stop;
    private static volatile MemorySegment tick;
    private static volatile MemorySegment drop;

    private static synchronized void link() {
        if (drop != null) {
            return;
        }
        canUse = Native.upcall(VMobGoals.class, "canUse", SoulAi.Fn.ContextGoalCheckFn);
        canContinue = Native.upcall(VMobGoals.class, "canContinue", SoulAi.Fn.ContextGoalCheckFn);
        start = Native.upcall(VMobGoals.class, "start", SoulAi.Fn.ContextGoalFn);
        stop = Native.upcall(VMobGoals.class, "stop", SoulAi.Fn.ContextGoalFn);
        tick = Native.upcall(VMobGoals.class, "tick", SoulAi.Fn.ContextGoalTickFn);
        drop = Native.upcall(VMobGoals.class, "drop", SoulCore.Fn.DropFn);
    }

    // ----- Calls from the host (the mob's owner, during its AI tick)

    private interface Call {
        boolean run(Added goal);
    }

    private static int call(MemorySegment user, MemorySegment ctx, Call body) {
        Added added = GOALS.get(user.address());
        if (added == null) {
            return 0;
        }
        MemorySegment previous = Ctx.callback();
        Ctx.set(ctx);
        try {
            return body.run(added) ? 1 : 0;
        } catch (Throwable t) {
            Native.log(SoulCore.LOG_LEVEL_WARN, "Goal " + added.goal.getKey() + " threw: " + Native.trace(t));
            return 0;
        } finally {
            Ctx.set(previous);
        }
    }

    private static int canUse(MemorySegment user, MemorySegment ctx, MemorySegment mob) {
        return call(user, ctx, a -> a.goal.shouldActivate());
    }

    private static int canContinue(MemorySegment user, MemorySegment ctx, MemorySegment mob) {
        return call(user, ctx, a -> a.goal.shouldStayActive());
    }

    private static void start(MemorySegment user, MemorySegment ctx, MemorySegment mob) {
        call(user, ctx, a -> {
            a.running = true;
            a.goal.start();
            return true;
        });
    }

    private static void stop(MemorySegment user, MemorySegment ctx, MemorySegment mob) {
        call(user, ctx, a -> {
            a.stop();
            return true;
        });
    }

    /** The goal's tick acts through the API itself: its action record stays empty. */
    private static void tick(MemorySegment user, MemorySegment ctx, MemorySegment mob, MemorySegment action) {
        call(user, ctx, a -> {
            a.goal.tick();
            return true;
        });
    }

    private static void drop(MemorySegment user) {
        Added added = GOALS.remove(user.address());
        if (added != null) {
            BY_ID.remove(added.id);
        }
    }

    // ----- Flags and keys

    private static int flags(EnumSet<GoalType> types) {
        int flags = 0;
        for (GoalType t : types) {
            flags |= switch (t) {
                case MOVE -> SoulAi.GOAL_FLAG_MOVE;
                case LOOK -> SoulAi.GOAL_FLAG_LOOK;
                case JUMP -> SoulAi.GOAL_FLAG_JUMP;
                case TARGET -> SoulAi.GOAL_FLAG_TARGET;
                default -> 0;
            };
        }
        return flags;
    }

    private static EnumSet<GoalType> types(int flags) {
        EnumSet<GoalType> out = EnumSet.noneOf(GoalType.class);
        if ((flags & SoulAi.GOAL_FLAG_MOVE) != 0) {
            out.add(GoalType.MOVE);
        }
        if ((flags & SoulAi.GOAL_FLAG_LOOK) != 0) {
            out.add(GoalType.LOOK);
        }
        if ((flags & SoulAi.GOAL_FLAG_JUMP) != 0) {
            out.add(GoalType.JUMP);
        }
        if ((flags & SoulAi.GOAL_FLAG_TARGET) != 0) {
            out.add(GoalType.TARGET);
        }
        if (out.isEmpty()) {
            out.add(GoalType.UNKNOWN_BEHAVIOR);
        }
        return out;
    }

    private static void write(Mob mob, java.util.function.IntSupplier call, String what) {
        if (mob instanceof VEntity v) v.write(call, what);
        else Ctx.check(call.getAsInt(), what);
    }

    /** {@link #write} of a removal: a goal that is gone already is no error, as on Paper. */
    private static void remove(Mob mob, java.util.function.IntSupplier call, String what) {
        write(
                mob,
                () -> {
                    int status = call.getAsInt();
                    return status == SoulCore.STATUS_NOT_FOUND ? SoulCore.STATUS_OK : status;
                },
                what);
    }

    // ----- MobGoals

    @Override
    public <T extends Mob> void addGoal(T mob, int priority, Goal<T> goal) {
        Draft draft = draft(mob);
        if (draft == null
                && goal instanceof VanillaGoalView<?> view
                && view.info.number != 0
                && view.mob.equals(mob.getUniqueId())) {
            // the server keeps a goal the mob has as it is
            remove(
                    mob,
                    () -> SoulAi.add_vanilla_goal(
                            Ctx.current(), Native.scratch().uuid(view.mob), view.info.number, priority),
                    "MobGoals.addGoal");
            return;
        }
        // A Vanilla goal the mob has already keeps its priority, as Paper's set does.
        if (goal instanceof VanillaGoalView<?> && getAllGoals(mob).stream().anyMatch(g -> g == goal)) {
            return;
        }
        if (draft != null) {
            int flags = flags(goal.getTypes());
            Listed listed = new Listed(goal, new Info(0, 0, flags, false, (flags & SoulAi.GOAL_FLAG_TARGET) != 0, 0));
            draft.goals(mob).add(listed);
            draft.added.put(listed, priority);
            return;
        }
        link();
        long user = IDS.incrementAndGet();
        UUID uuid = mob.getUniqueId();
        int flags = flags(goal.getTypes());
        boolean target = goal.getTypes().contains(GoalType.TARGET);
        int key = Api.key(goal.getKey().getNamespacedKey().toString());
        Added added = new Added(goal, mob);
        GOALS.put(user, added);
        try {
            write(
                    mob,
                    () -> {
                        var s = Native.scratch();
                        MemorySegment spec = s.alloc(SoulAi.ContextGoalSpec.SIZE);
                        spec.set(JAVA_INT, SoulAi.ContextGoalSpec.size, (int) SoulAi.ContextGoalSpec.SIZE);
                        spec.set(JAVA_INT, SoulAi.ContextGoalSpec.priority, priority);
                        spec.set(JAVA_INT, SoulAi.ContextGoalSpec.flags, flags);
                        spec.set(JAVA_INT, SoulAi.ContextGoalSpec.target, target ? 1 : 0);
                        spec.set(JAVA_INT, SoulAi.ContextGoalSpec.key, key);
                        spec.set(ADDRESS, SoulAi.ContextGoalSpec.can_use, canUse);
                        spec.set(ADDRESS, SoulAi.ContextGoalSpec.can_continue, canContinue);
                        spec.set(ADDRESS, SoulAi.ContextGoalSpec.start, start);
                        spec.set(ADDRESS, SoulAi.ContextGoalSpec.stop, stop);
                        spec.set(ADDRESS, SoulAi.ContextGoalSpec.tick, tick);
                        spec.set(ADDRESS, SoulAi.ContextGoalSpec.drop, drop);
                        spec.set(ADDRESS, SoulAi.ContextGoalSpec.user, MemorySegment.ofAddress(user));
                        MemorySegment out = s.alloc(8);
                        int status = SoulAi.add_context_goal(Ctx.current(), s.uuid(uuid), spec, out);
                        if (status == SoulCore.STATUS_OK) {
                            added.id = out.get(JAVA_LONG, 0);
                            BY_ID.put(added.id, added);
                        }
                        return status;
                    },
                    "MobGoals.addGoal");
        } finally {
            if (added.id == 0) GOALS.remove(user);
        }
    }

    @Override
    public <T extends Mob> void removeGoal(T mob, Goal<T> goal) {
        java.util.Objects.requireNonNull(goal, "goal");
        remove(mob, g -> g == goal);
    }

    /** Removes the listed goals of {@code mob} that {@code which} takes. */
    private static void remove(Mob mob, Predicate<Goal<?>> which) {
        UUID uuid = mob.getUniqueId();
        Draft draft = draft(mob);
        for (Listed l : list(mob)) {
            if (!l.info.visible() || !which.test(l.goal)) {
                continue;
            }
            if (draft != null) {
                draft.remove(l);
                continue;
            }
            if (l.info.id != 0) {
                Added added = BY_ID.get(l.info.id);
                remove(
                        mob,
                        () -> SoulAi.remove_goal(Ctx.current(), Native.scratch().uuid(uuid), l.info.id),
                        "MobGoals.removeGoal");
                // The server cannot call into the plugin that is calling it.
                if (added != null) {
                    added.stop();
                }
                continue;
            }
            if (mob instanceof VEntity v && l.info.number == 0) {
                v.vanillaGoals.get(l.info.key).remove(l.goal);
            }
            removeVanilla(mob, l.info);
        }
    }

    /** Removes one Vanilla goal; a server before ai 1.3 takes the first with its key. */
    private static void removeVanilla(Mob mob, Info goal) {
        UUID uuid = mob.getUniqueId();
        remove(
                mob,
                () -> {
                    MemorySegment id = Native.scratch().uuid(uuid);
                    if (goal.number != 0) return SoulAi.take_vanilla_goal(Ctx.current(), id, goal.number);
                    return SoulAi.hostMinor() >= 2
                            ? SoulAi.remove_vanilla_goal(Ctx.current(), id, goal.key)
                            : SoulAi.remove_vanilla_goals(Ctx.current(), id, goal.key);
                },
                "MobGoals.removeGoal");
    }

    @Override
    public <T extends Mob> void removeAllGoals(T mob) {
        remove(mob, g -> true);
    }

    @Override
    public <T extends Mob> void removeAllGoals(T mob, GoalType type) {
        Collection<Goal<T>> goals = getAllGoals(mob, type);
        remove(mob, goals::contains);
    }

    @Override
    public <T extends Mob> void removeGoal(T mob, GoalKey<T> key) {
        remove(mob, g -> g.getKey().equals(key));
    }

    @Override
    public <T extends Mob> boolean hasGoal(T mob, GoalKey<T> key) {
        return getGoal(mob, key) != null;
    }

    @Override
    public <T extends Mob> Goal<T> getGoal(T mob, GoalKey<T> key) {
        Collection<Goal<T>> goals = getGoals(mob, key);
        return goals.isEmpty() ? null : goals.iterator().next();
    }

    @Override
    public <T extends Mob> Collection<Goal<T>> getGoals(T mob, GoalKey<T> key) {
        return list(mob, l -> l.info.visible() && l.goal.getKey().equals(key));
    }

    @Override
    public <T extends Mob> Collection<Goal<T>> getAllGoals(T mob) {
        return list(mob, l -> l.info.visible());
    }

    @Override
    public <T extends Mob> Collection<Goal<T>> getAllGoals(T mob, GoalType type) {
        return list(mob, l -> l.info.has(type));
    }

    @Override
    public <T extends Mob> Collection<Goal<T>> getAllGoalsWithout(T mob, GoalType type) {
        return list(mob, l -> l.info.without(type));
    }

    @Override
    public <T extends Mob> Collection<Goal<T>> getRunningGoals(T mob) {
        return list(mob, l -> l.info.running && l.info.visible());
    }

    @Override
    public <T extends Mob> Collection<Goal<T>> getRunningGoals(T mob, GoalType type) {
        return list(mob, l -> l.info.running && l.info.has(type));
    }

    @Override
    public <T extends Mob> Collection<Goal<T>> getRunningGoalsWithout(T mob, GoalType type) {
        return list(mob, l -> l.info.running && l.info.without(type));
    }

    /**
     * A goal as {@code ai.goals} lists it. Paper looks for {@code TARGET} goals in the mob's target
     * selector and for every other type in its goal selector. {@code number}: a Vanilla goal's on its
     * mob, 0 from a server before ai 1.3.
     */
    record Info(int key, long id, int flags, boolean running, boolean target, int number) {
        /**
         * Whether Paper finds it at all: not a goal of the target selector without the target flag
         * (a vex's {@code VEX_COPY_OWNER}, {@code RESET_UNIVERSAL_ANGER}).
         */
        boolean visible() {
            return !target || has(GoalType.TARGET);
        }

        boolean has(GoalType type) {
            return target == (type == GoalType.TARGET) && types(flags).contains(type);
        }

        boolean without(GoalType type) {
            return type == GoalType.TARGET ? !target : !types(flags).contains(type);
        }
    }

    /** A goal of a mob as plugins get it. */
    private record Listed(Goal<?> goal, Info info) {}

    @SuppressWarnings("unchecked")
    private static <T extends Mob> Collection<Goal<T>> list(T mob, Predicate<Listed> which) {
        // A goal added twice runs twice, but Paper's answer is a set.
        Set<Goal<T>> out = new LinkedHashSet<>();
        for (Listed l : list(mob)) {
            if (which.test(l)) {
                out.add((Goal<T>) l.goal);
            }
        }
        return out;
    }

    /** All goals of the mob, also those Paper does not find. */
    private static List<Listed> list(Mob mob) {
        Draft draft = draft(mob);
        if (draft != null) {
            return new ArrayList<>(draft.goals(mob));
        }
        Facades.watch(mob); // it lists its goals once it is removed too
        List<Info> infos = new ArrayList<>();
        if (!read(mob.getUniqueId(), infos) && mob instanceof VEntity v && v.adoptRemoved()) {
            return list(mob);
        }
        List<Listed> out = new ArrayList<>();
        named(mob, infos, BY_ID, out);
        return out;
    }

    /** The goals the server has of a mob; false when it does not have the mob. */
    private static boolean read(UUID uuid, List<Info> infos) {
        var s = Native.scratch();
        int status = infos(sink -> SoulAi.goals(Ctx.current(), s.uuid(uuid), sink), infos);
        if (status == SoulCore.STATUS_UNSUPPORTED) {
            // A mob with a brain before ai 1.2: only the goals plugins gave it.
            BY_ID.forEach((id, a) -> {
                if (a.mob.getUniqueId().equals(uuid)) {
                    int flags = flags(a.goal.getTypes());
                    infos.add(new Info(0, id, flags, false, (flags & SoulAi.GOAL_FLAG_TARGET) != 0, 0));
                }
            });
        } else if (status != SoulCore.STATUS_NOT_FOUND) {
            Ctx.check(status, "MobGoals.getGoals");
        }
        return status != SoulCore.STATUS_NOT_FOUND;
    }

    private static int infos(java.util.function.Function<MemorySegment, Integer> goals, List<Info> out) {
        boolean numbers = SoulAi.hostMinor() >= 3;
        return Native.forEach(
                goals,
                item -> out.add(new Info(
                        item.get(JAVA_INT, SoulAi.GoalInfo.key),
                        item.get(JAVA_LONG, SoulAi.GoalInfo.id),
                        item.get(JAVA_INT, SoulAi.GoalInfo.flags),
                        item.get(JAVA_INT, SoulAi.GoalInfo.running) != 0,
                        item.get(JAVA_INT, SoulAi.GoalInfo.target) != 0,
                        numbers ? item.get(JAVA_INT, SoulAi.GoalInfo.number) : 0)));
    }

    /** The goals of {@code infos} as plugins get them; {@code own}: the plugin goals by id. */
    private static void named(Mob mob, List<Info> infos, Map<Long, Added> own, List<Listed> out) {
        Map<Integer, Integer> seen = new HashMap<>();
        for (Info info : infos) {
            if (info.id != 0) {
                Added added = own.get(info.id);
                if (added != null) {
                    out.add(new Listed(added.goal, info));
                }
            } else if (Api.keyName(info.key) instanceof String name) {
                int nth = info.number != 0 ? 0 : seen.merge(info.key, 1, Integer::sum) - 1;
                out.add(new Listed(vanilla(mob, name, info, nth), info));
            }
        }
    }

    /**
     * The Vanilla goal of the mob with this number (without numbers: the {@code nth} with this key):
     * the same object every time, as on Paper, also once it is removed and added back.
     */
    private static Goal<?> vanilla(Mob mob, String name, Info info, int nth) {
        if (!(mob instanceof VEntity v)) {
            return new VanillaGoalView<>(vanillaKey(name), types(info.flags), mob.getUniqueId(), info);
        }
        if (v.vanillaGoals == null) {
            v.vanillaGoals = new HashMap<>();
        }
        List<Goal<?>> known =
                v.vanillaGoals.computeIfAbsent(info.number != 0 ? -info.number : info.key, k -> new ArrayList<>());
        while (known.size() <= nth) {
            known.add(new VanillaGoalView<>(vanillaKey(name), types(info.flags), mob.getUniqueId(), info));
        }
        return known.get(nth);
    }

    /**
     * A Vanilla goal of a mob as {@code getAllGoals} returns it: its key and types. As Paper's
     * wrapper it is a plain {@code Goal}, no {@code VanillaGoal}.
     */
    static final class VanillaGoalView<T extends Mob> implements Goal<T> {
        private final GoalKey<T> key;
        private final EnumSet<GoalType> types;
        /** Whose it is: only that mob takes it back. */
        private final UUID mob;

        private final Info info;

        VanillaGoalView(GoalKey<T> key, EnumSet<GoalType> types, UUID mob, Info info) {
            this.key = key;
            this.types = types;
            this.mob = mob;
            this.info = info;
        }

        @Override
        public boolean shouldActivate() {
            return false;
        }

        @Override
        public GoalKey<T> getKey() {
            return key;
        }

        @Override
        public EnumSet<GoalType> getTypes() {
            return types;
        }
    }
}

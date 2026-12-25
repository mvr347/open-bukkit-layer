// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;

import com.destroystokyo.paper.entity.ai.Goal;
import com.destroystokyo.paper.entity.ai.GoalKey;
import com.destroystokyo.paper.entity.ai.GoalType;
import com.destroystokyo.paper.entity.ai.MobGoals;
import java.lang.foreign.MemorySegment;
import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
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
 * look write at once); Vanilla goals are listed and removed by key.
 */
public final class VMobGoals implements MobGoals {
    static final VMobGoals INSTANCE = new VMobGoals();

    private VMobGoals() {}

    /** A plugin goal added to a mob. */
    private record Added(Goal<?> goal, Mob mob, long[] id) {}

    private static final AtomicLong IDS = new AtomicLong();
    /** The plugin goals by their user value. */
    private static final Map<Long, Added> GOALS = new ConcurrentHashMap<>();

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
        boolean run(Goal<?> goal);
    }

    private static int call(MemorySegment user, MemorySegment ctx, Call body) {
        Added added = GOALS.get(user.address());
        if (added == null) {
            return 0;
        }
        MemorySegment previous = Ctx.callback();
        Ctx.set(ctx);
        try {
            return body.run(added.goal) ? 1 : 0;
        } catch (Throwable t) {
            Native.log(SoulCore.LOG_LEVEL_WARN, "Goal " + added.goal.getKey() + " threw: " + Native.trace(t));
            return 0;
        } finally {
            Ctx.set(previous);
        }
    }

    private static int canUse(MemorySegment user, MemorySegment ctx, MemorySegment mob) {
        return call(user, ctx, Goal::shouldActivate);
    }

    private static int canContinue(MemorySegment user, MemorySegment ctx, MemorySegment mob) {
        return call(user, ctx, Goal::shouldStayActive);
    }

    private static void start(MemorySegment user, MemorySegment ctx, MemorySegment mob) {
        call(user, ctx, g -> {
            g.start();
            return true;
        });
    }

    private static void stop(MemorySegment user, MemorySegment ctx, MemorySegment mob) {
        call(user, ctx, g -> {
            g.stop();
            return true;
        });
    }

    /** The goal's tick acts through the API itself: its action record stays empty. */
    private static void tick(MemorySegment user, MemorySegment ctx, MemorySegment mob, MemorySegment action) {
        call(user, ctx, g -> {
            g.tick();
            return true;
        });
    }

    private static void drop(MemorySegment user) {
        GOALS.remove(user.address());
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

    // ----- MobGoals

    @Override
    public <T extends Mob> void addGoal(T mob, int priority, Goal<T> goal) {
        link();
        long user = IDS.incrementAndGet();
        long[] id = {0};
        UUID uuid = mob.getUniqueId();
        int flags = flags(goal.getTypes());
        boolean target = goal.getTypes().contains(GoalType.TARGET);
        int key = Api.key(goal.getKey().getNamespacedKey().toString());
        GOALS.put(user, new Added(goal, mob, id));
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
                            id[0] = out.get(JAVA_LONG, 0);
                        }
                        return status;
                    },
                    "MobGoals.addGoal");
        } finally {
            if (id[0] == 0) GOALS.remove(user);
        }
    }

    private static List<Map.Entry<Long, Added>> added(Mob mob, Predicate<Goal<?>> which) {
        List<Map.Entry<Long, Added>> out = new ArrayList<>();
        for (var e : GOALS.entrySet()) {
            if (e.getValue().mob.getUniqueId().equals(mob.getUniqueId()) && which.test(e.getValue().goal)) {
                out.add(e);
            }
        }
        return out;
    }

    private static void removeAdded(Mob mob, Predicate<Goal<?>> which) {
        UUID uuid = mob.getUniqueId();
        for (var e : added(mob, which)) {
            long id = e.getValue().id[0];
            if (id != 0) {
                write(
                        mob,
                        () -> SoulAi.remove_goal(Ctx.current(), Native.scratch().uuid(uuid), id),
                        "MobGoals.removeGoal");
            }
        }
    }

    @Override
    public <T extends Mob> void removeGoal(T mob, Goal<T> goal) {
        if (goal instanceof VanillaGoalView<?> v) {
            removeKey(mob, v.key.getNamespacedKey().toString());
            return;
        }
        removeAdded(mob, g -> g == goal);
    }

    @Override
    public <T extends Mob> void removeAllGoals(T mob) {
        removeAdded(mob, g -> true);
        UUID uuid = mob.getUniqueId();
        write(
                mob,
                () -> SoulAi.clear_goals(
                        Ctx.current(),
                        Native.scratch().uuid(uuid),
                        SoulAi.GOAL_CLEAR_GOALS | SoulAi.GOAL_CLEAR_TARGETS),
                "MobGoals.removeAllGoals");
    }

    @Override
    public <T extends Mob> void removeAllGoals(T mob, GoalType type) {
        for (Goal<T> g : getAllGoals(mob, type)) {
            removeGoal(mob, g);
        }
    }

    @Override
    public <T extends Mob> void removeGoal(T mob, GoalKey<T> key) {
        removeKey(mob, key.getNamespacedKey().toString());
    }

    private static void removeKey(Mob mob, String name) {
        removeAdded(mob, g -> g.getKey().getNamespacedKey().toString().equals(name));
        UUID uuid = mob.getUniqueId();
        int k = Api.key(name);
        if (k != 0) {
            write(
                    mob,
                    () -> SoulAi.remove_vanilla_goals(
                            Ctx.current(), Native.scratch().uuid(uuid), k),
                    "MobGoals.removeGoal");
        }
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
        String name = key.getNamespacedKey().toString();
        return list(mob, (g, info) -> g.getKey().getNamespacedKey().toString().equals(name));
    }

    @Override
    public <T extends Mob> Collection<Goal<T>> getAllGoals(T mob) {
        return list(mob, (g, info) -> true);
    }

    @Override
    public <T extends Mob> Collection<Goal<T>> getAllGoals(T mob, GoalType type) {
        return list(mob, (g, info) -> g.getTypes().contains(type));
    }

    @Override
    public <T extends Mob> Collection<Goal<T>> getAllGoalsWithout(T mob, GoalType type) {
        return list(mob, (g, info) -> !g.getTypes().contains(type));
    }

    @Override
    public <T extends Mob> Collection<Goal<T>> getRunningGoals(T mob) {
        return list(mob, (g, info) -> info.running);
    }

    @Override
    public <T extends Mob> Collection<Goal<T>> getRunningGoals(T mob, GoalType type) {
        return list(mob, (g, info) -> info.running && g.getTypes().contains(type));
    }

    @Override
    public <T extends Mob> Collection<Goal<T>> getRunningGoalsWithout(T mob, GoalType type) {
        return list(mob, (g, info) -> info.running && !g.getTypes().contains(type));
    }

    /** A goal as {@code ai.goals} lists it. */
    private record Info(int key, long id, int priority, int flags, boolean running) {}

    private interface Filter {
        boolean test(Goal<?> goal, Info info);
    }

    /** The mob's goals that pass {@code filter}. */
    @SuppressWarnings("unchecked")
    private static <T extends Mob> Collection<Goal<T>> list(T mob, Filter filter) {
        List<Info> infos = new ArrayList<>();
        var s = Native.scratch();
        int status = Native.forEach(
                sink -> SoulAi.goals(Ctx.current(), s.uuid(mob.getUniqueId()), sink),
                item -> infos.add(new Info(
                        item.get(JAVA_INT, SoulAi.GoalInfo.key),
                        item.get(JAVA_LONG, SoulAi.GoalInfo.id),
                        item.get(JAVA_INT, SoulAi.GoalInfo.priority),
                        item.get(JAVA_INT, SoulAi.GoalInfo.flags),
                        item.get(JAVA_INT, SoulAi.GoalInfo.running) != 0)));
        List<Goal<T>> out = new ArrayList<>();
        Ctx.check(status, "MobGoals.getGoals");
        for (Info info : infos) {
            Goal<T> goal = null;
            if (info.id != 0) {
                for (Added a : GOALS.values()) {
                    if (a.id[0] == info.id) {
                        goal = (Goal<T>) a.goal;
                        break;
                    }
                }
            } else {
                String name = Api.keyName(info.key);
                NamespacedKey key = name == null ? null : NamespacedKey.fromString(name);
                if (key != null) {
                    goal = new VanillaGoalView<>(GoalKey.of((Class<T>) (Class<?>) Mob.class, key), types(info.flags));
                }
            }
            if (goal != null && filter.test(goal, info)) {
                out.add(goal);
            }
        }
        return out;
    }

    /**
     * A Vanilla goal of a mob as {@code getAllGoals} returns it: its key and types. As Paper's
     * wrapper it is a plain {@code Goal}, no {@code VanillaGoal}.
     */
    static final class VanillaGoalView<T extends Mob> implements Goal<T> {
        private final GoalKey<T> key;
        private final EnumSet<GoalType> types;

        VanillaGoalView(GoalKey<T> key, EnumSet<GoalType> types) {
            this.key = key;
            this.types = types;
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

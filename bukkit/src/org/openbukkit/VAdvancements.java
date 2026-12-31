// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_FLOAT;
import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;

import com.google.gson.JsonObject;
import java.lang.foreign.MemorySegment;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.gson.GsonComponentSerializer;
import org.bukkit.NamespacedKey;
import org.bukkit.advancement.Advancement;
import org.bukkit.advancement.AdvancementDisplayType;
import org.bukkit.advancement.AdvancementProgress;
import org.bukkit.advancement.AdvancementRequirement;
import org.bukkit.advancement.AdvancementRequirements;
import org.bukkit.inventory.ItemStack;
import org.openbukkit.abi.SoulAdvancements;
import org.openbukkit.abi.SoulCore;
import org.openbukkit.abi.SoulEvents;
import org.openbukkit.abi.SoulPlayers;
import org.openbukkit.jvm.Native;

/**
 * The server's advancements ({@code soulshale.advancements}): each as Bukkit's {@link Advancement}
 * with its tree, criteria, requirements and display, and a player's progress, which awards and
 * revokes criteria as {@code /advancement} does.
 */
final class VAdvancements {
    private VAdvancements() {}

    private static String str(MemorySegment rec, long offset) {
        return Native.string(rec.asSlice(offset, SoulCore.Str.SIZE));
    }

    private static List<String> strs(MemorySegment rec, long offset) {
        List<String> out = new ArrayList<>();
        long n = rec.get(JAVA_LONG, offset + SoulCore.Items.len);
        if (n > 0) {
            MemorySegment data = rec.get(ADDRESS, offset + SoulCore.Items.ptr).reinterpret(n * SoulCore.Str.SIZE);
            for (long i = 0; i < n; i++) {
                out.add(Native.string(data.asSlice(i * SoulCore.Str.SIZE, SoulCore.Str.SIZE)));
            }
        }
        return out;
    }

    private static Component text(String json) {
        return json == null || json.isEmpty()
                ? Component.empty()
                : GsonComponentSerializer.gson().deserialize(json);
    }

    private static NamespacedKey key(String id) {
        return id == null || id.isEmpty() ? null : NamespacedKey.fromString(id);
    }

    static boolean available() {
        return SoulAdvancements.available();
    }

    /** The ids of all advancements. */
    static List<String> ids() {
        if (!available()) throw new UnsupportedOperationException("Advancements are unavailable");
        return Ctx.strings(sink -> SoulAdvancements.list(Native.plugin, sink), "list advancements");
    }

    /** An advancement by key; null for an unknown one. */
    static Advancement get(NamespacedKey key) {
        if (!available()) {
            throw new UnsupportedOperationException(
                    "Open Bukkit Layer: the server does not offer advancements to plugins");
        }
        // Events that name an advancement ask for it each time (the criterion grant event, again and
        // again for a criterion a plugin cancels): read it once until the advancements change.
        Map<String, Advancement> kept = Events.need(SoulEvents.EVENT_RESOURCES_RELOADED) ? known : null;
        if (kept == null) {
            return read(key);
        }
        Advancement found = kept.get(key.toString());
        if (found == null) {
            found = read(key);
            if (found != null) {
                kept.put(key.toString(), found);
            }
        }
        return found;
    }

    private static Advancement read(NamespacedKey key) {
        var s = Native.scratch();
        VAdvancement[] out = new VAdvancement[1];
        int status = Native.forEach(sink -> SoulAdvancements.info(Native.plugin, s.str(key.toString()), sink), rec -> {
            VAdvancementDisplay display = null;
            if (rec.get(JAVA_INT, SoulAdvancements.AdvancementInfo.has_display) != 0) {
                long d = SoulAdvancements.AdvancementInfo.display;
                long icon = rec.get(JAVA_LONG, d + SoulAdvancements.AdvancementDisplay.icon);
                String iconSnbt = Api.take(icon);
                int frame = rec.get(JAVA_INT, d + SoulAdvancements.AdvancementDisplay.frame);
                display = new VAdvancementDisplay(
                        text(str(rec, d + SoulAdvancements.AdvancementDisplay.title)),
                        text(str(rec, d + SoulAdvancements.AdvancementDisplay.description)),
                        iconSnbt,
                        key(str(rec, d + SoulAdvancements.AdvancementDisplay.background)),
                        frame == SoulAdvancements.ADVANCEMENT_FRAME_CHALLENGE
                                ? AdvancementDisplayType.CHALLENGE
                                : frame == SoulAdvancements.ADVANCEMENT_FRAME_GOAL
                                        ? AdvancementDisplayType.GOAL
                                        : AdvancementDisplayType.TASK,
                        rec.get(JAVA_INT, d + SoulAdvancements.AdvancementDisplay.show_toast) != 0,
                        rec.get(JAVA_INT, d + SoulAdvancements.AdvancementDisplay.announce_to_chat) != 0,
                        rec.get(JAVA_INT, d + SoulAdvancements.AdvancementDisplay.hidden) != 0,
                        rec.get(JAVA_FLOAT, d + SoulAdvancements.AdvancementDisplay.x),
                        rec.get(JAVA_FLOAT, d + SoulAdvancements.AdvancementDisplay.y),
                        text(str(rec, SoulAdvancements.AdvancementInfo.name)));
            }
            List<AdvancementRequirement> requirements = new ArrayList<>();
            long r = SoulAdvancements.AdvancementInfo.requirements;
            long n = rec.get(JAVA_LONG, r + SoulCore.Items.len);
            if (n > 0) {
                MemorySegment data = rec.get(ADDRESS, r + SoulCore.Items.ptr)
                        .reinterpret(n * SoulAdvancements.AdvancementRequirement.SIZE);
                for (long i = 0; i < n; i++) {
                    requirements.add(new VRequirement(List.copyOf(strs(
                            data,
                            i * SoulAdvancements.AdvancementRequirement.SIZE
                                    + SoulAdvancements.AdvancementRequirement.criteria))));
                }
            }
            out[0] = new VAdvancement(
                    key,
                    key(str(rec, SoulAdvancements.AdvancementInfo.parent)),
                    key(str(rec, SoulAdvancements.AdvancementInfo.root)),
                    List.copyOf(strs(rec, SoulAdvancements.AdvancementInfo.children)),
                    List.copyOf(strs(rec, SoulAdvancements.AdvancementInfo.criteria)),
                    List.copyOf(requirements),
                    display,
                    text(str(rec, SoulAdvancements.AdvancementInfo.name)));
        });
        return Ctx.found(status, "advancement lookup") ? out[0] : null;
    }

    /**
     * Adds an advancement from its JSON ({@code UnsafeValues.loadAdvancement}): the server parses
     * it as a data pack's and keeps it over {@code /reload}; every online player gets the new
     * tree. Throws for JSON the server rejects and for a key in use.
     */
    static Advancement load(NamespacedKey key, String json) {
        if (!available()) {
            throw new UnsupportedOperationException(
                    "Open Bukkit Layer: the server does not offer advancements to plugins");
        }
        var s = Native.scratch();
        MemorySegment out = s.alloc(4);
        int status = SoulAdvancements.load(Native.plugin, s.str(key.toString()), s.str(json), out);
        if (status == SoulCore.STATUS_INVALID_ARGUMENT) {
            throw new IllegalArgumentException("The server rejects the advancement " + key + ": " + Native.lastError());
        }
        Ctx.check(status, "load advancement");
        changed();
        if (out.get(JAVA_INT, 0) == 0) {
            throw new IllegalArgumentException("An advancement " + key + " exists already");
        }
        return get(key);
    }

    /** Removes an advancement {@link #load} added; false for others. */
    static boolean remove(NamespacedKey key) {
        if (!available()) {
            return false;
        }
        var s = Native.scratch();
        MemorySegment out = s.alloc(4);
        Ctx.check(SoulAdvancements.remove(Native.plugin, s.str(key.toString()), out), "remove advancement");
        changed();
        return out.get(JAVA_INT, 0) != 0;
    }

    /**
     * What {@link #get} and {@link #iterator} read of each advancement, until the server's advancements change: a plugin
     * that saves its players goes through all of them for each player. A read that began before a change
     * ends in the map from before it, which nobody asks any more.
     */
    private static volatile Map<String, Advancement> known = new ConcurrentHashMap<>();

    /** The advancements may be others now: the data packs were reloaded, or a plugin loaded or removed one. */
    static void changed() {
        known = new ConcurrentHashMap<>();
    }

    /**
     * Replaces a player's whole progress by {@code progress} (the obtained criteria of each advancement
     * by key, with when) without rewards, messages, toasts and events. False from a server that cannot
     * (players before 1.37): nothing changed.
     */
    static boolean replaceProgress(VPlayer player, Map<String, Map<String, Instant>> progress) {
        if (SoulPlayers.hostMinor() < 37) {
            return false;
        }
        JsonObject all = new JsonObject();
        progress.forEach((advancement, obtained) -> {
            JsonObject criteria = new JsonObject();
            obtained.forEach((criterion, when) -> criteria.addProperty(criterion, when.toEpochMilli()));
            all.add(advancement, criteria);
        });
        var s = Native.scratch();
        Ctx.check(
                SoulPlayers.set_advancements(Ctx.current(), s.uuid(player.getUniqueId()), s.str(all.toString())),
                "advancement progress");
        player.sharedRecords.changed();
        return true;
    }

    /** All advancements, read one by one as the iterator goes. */
    static Iterator<Advancement> iterator() {
        // First: what is kept from here on is given up at the next reload.
        Map<String, Advancement> kept = Events.need(SoulEvents.EVENT_RESOURCES_RELOADED) ? known : new HashMap<>();
        Iterator<String> ids = ids().iterator();
        return new Iterator<>() {
            private Advancement next;

            @Override
            public boolean hasNext() {
                while (next == null && ids.hasNext()) {
                    String id = ids.next();
                    next = kept.get(id);
                    NamespacedKey k = next != null ? null : NamespacedKey.fromString(id);
                    if (k != null) {
                        next = get(k);
                        if (next != null) {
                            kept.put(id, next);
                        }
                    }
                }
                return next != null;
            }

            @Override
            public Advancement next() {
                if (!hasNext()) {
                    throw new java.util.NoSuchElementException();
                }
                Advancement a = next;
                next = null;
                return a;
            }
        };
    }

    /** The requirements of an advancement: each a list of criteria of which one must be done. */
    record Requirements(List<AdvancementRequirement> getRequirements) implements AdvancementRequirements {}

    /** An advancement: its tree by keys, criteria, requirements and display. */
    record VAdvancement(
            NamespacedKey getKey,
            NamespacedKey parent,
            NamespacedKey root,
            List<String> children,
            List<String> getCriteria,
            List<AdvancementRequirement> requirements,
            VAdvancementDisplay getDisplay,
            Component name)
            implements Advancement {
        @Override
        public AdvancementRequirements getRequirements() {
            return new Requirements(requirements);
        }

        @Override
        public Component displayName() {
            return getDisplay == null ? name : getDisplay.displayName();
        }

        @Override
        public Advancement getParent() {
            return parent == null ? null : get(parent);
        }

        @Override
        public Collection<Advancement> getChildren() {
            // As on Paper the tree of now, also for an advancement read before a reload or a load.
            List<Advancement> out = new ArrayList<>();
            for (String c : get(getKey) instanceof VAdvancement now ? now.children : List.<String>of()) {
                NamespacedKey k = NamespacedKey.fromString(c);
                Advancement a = k == null ? null : get(k);
                if (a != null) {
                    out.add(a);
                }
            }
            return Collections.unmodifiableList(out);
        }

        @Override
        public Advancement getRoot() {
            return root == null || root.equals(getKey) ? this : get(root);
        }

        @Override
        public boolean equals(Object o) {
            return o instanceof Advancement a && a.getKey().equals(getKey);
        }

        @Override
        public int hashCode() {
            return getKey.hashCode();
        }
    }

    /** One list of requirements: any of its criteria completes it. */
    record VRequirement(List<String> getRequiredCriteria) implements AdvancementRequirement {
        @Override
        public boolean isStrict() {
            return getRequiredCriteria.size() == 1;
        }
    }

    /** How an advancement shows, as Paper's and Bukkit's display. */
    record VAdvancementDisplay(
            Component title,
            Component description,
            String iconSnbt,
            NamespacedKey backgroundPath,
            AdvancementDisplayType getType,
            boolean doesShowToast,
            boolean doesAnnounceToChat,
            boolean isHidden,
            float getX,
            float getY,
            Component displayName)
            implements io.papermc.paper.advancement.AdvancementDisplay, org.bukkit.advancement.AdvancementDisplay {
        @Override
        public Frame frame() {
            return switch (getType) {
                case CHALLENGE -> Frame.CHALLENGE;
                case GOAL -> Frame.GOAL;
                default -> Frame.TASK;
            };
        }

        @Override
        public ItemStack icon() {
            return iconSnbt.isEmpty() ? ItemStack.empty() : VItemStack.fromSnbt(iconSnbt);
        }

        @Override
        public ItemStack getIcon() {
            return icon();
        }

        @Override
        public String getTitle() {
            return Texts.toLegacy(title);
        }

        @Override
        public String getDescription() {
            return Texts.toLegacy(description);
        }

        @Override
        public boolean shouldShowToast() {
            return doesShowToast;
        }

        @Override
        public boolean shouldAnnounceChat() {
            return doesAnnounceToChat;
        }
    }

    /** A player's progress of an advancement, read when asked; after the player left, its last one. */
    record VProgress(VPlayer player, Advancement getAdvancement) implements AdvancementProgress {
        /** Each criterion: obtained (epoch milliseconds) or not (null). */
        private Map<String, Long> criteria() {
            PlayerRecords.asked();
            player.settleQuit();
            PlayerRecords last = player.finalRecords();
            if (last == null) {
                last = player.copiedRecords();
            }
            if (last != null) {
                return criteria(last);
            }
            Map<String, Long> out = new LinkedHashMap<>();
            var s = Native.scratch();
            int status = Native.forEach(
                    sink -> SoulAdvancements.progress(
                            Ctx.current(),
                            s.uuid(player.getUniqueId()),
                            s.str(getAdvancement.getKey().toString()),
                            sink),
                    rec -> out.put(
                            str(rec, SoulAdvancements.CriterionProgress.criterion),
                            rec.get(JAVA_INT, SoulAdvancements.CriterionProgress.done) != 0
                                    ? rec.get(JAVA_LONG, SoulAdvancements.CriterionProgress.obtained)
                                    : null));
            if (status == SoulCore.STATUS_NOT_FOUND && player.finalRecords() instanceof PlayerRecords left) {
                return criteria(left); // the read waited for the world while the player quit
            }
            Ctx.check(status, "advancement progress");
            return out;
        }

        private Map<String, Long> criteria(PlayerRecords records) {
            String key = getAdvancement.getKey().toString();
            Map<String, Long> out = new LinkedHashMap<>();
            for (String criterion : getAdvancement.getCriteria()) {
                out.put(criterion, records.criterion(key, criterion));
            }
            return out;
        }

        @Override
        public boolean isDone() {
            Map<String, Long> c = criteria();
            List<AdvancementRequirement> all = getAdvancement.getRequirements().getRequirements();
            if (all.isEmpty()) {
                // Vanilla: an advancement without requirements is never done.
                return false;
            }
            for (AdvancementRequirement r : all) {
                if (r.getRequiredCriteria().stream().noneMatch(x -> c.get(x) != null)) {
                    return false;
                }
            }
            return true;
        }

        private boolean set(String criterion, boolean granted) {
            Map<String, Long> c = criteria();
            if (!c.containsKey(criterion) || (c.get(criterion) != null) == granted) {
                return false;
            }
            if (player.ended() && player.finalRecords() instanceof PlayerRecords last) {
                // Kept with the player object, as on Paper; the saved player keeps its own.
                last.criterion(
                        getAdvancement.getKey().toString(), criterion, granted ? System.currentTimeMillis() : null);
                return true;
            }
            Long at = granted ? System.currentTimeMillis() : null;
            String key = getAdvancement.getKey().toString();
            if (!player.changeCriterionInQuit(key, criterion, at, () -> store(criterion, granted))) {
                store(criterion, granted);
            }
            return true;
        }

        private void store(String criterion, boolean granted) {
            var s = Native.scratch();
            Ctx.check(
                    SoulPlayers.set_advancement(
                            Ctx.current(),
                            s.uuid(player.getUniqueId()),
                            s.str(getAdvancement.getKey().toString()),
                            s.str(criterion),
                            granted ? 1 : 0),
                    "advancement criterion");
            player.sharedRecords.changed();
        }

        @Override
        public boolean awardCriteria(String criterion) {
            return set(criterion, true);
        }

        @Override
        public boolean revokeCriteria(String criterion) {
            return set(criterion, false);
        }

        @Override
        public Date getDateAwarded(String criterion) {
            Long at = criteria().get(criterion);
            return at == null ? null : new Date(at);
        }

        @Override
        public Collection<String> getRemainingCriteria() {
            List<String> out = new ArrayList<>();
            criteria().forEach((k, v) -> {
                if (v == null) {
                    out.add(k);
                }
            });
            return Collections.unmodifiableList(out);
        }

        @Override
        public Collection<String> getAwardedCriteria() {
            List<String> out = new ArrayList<>();
            criteria().forEach((k, v) -> {
                if (v != null) {
                    out.add(k);
                }
            });
            return Collections.unmodifiableList(out);
        }
    }
}

// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit.examples.behave;

import java.io.IOException;
import java.lang.reflect.Method;
import java.lang.reflect.Type;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.ConsoleCommandSender;
import org.bukkit.entity.Entity;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Measurement plugin of the behaviour comparison (scripts/behave-test.sh): the same on Paper and on
 * Soulshale, it records every event ({@link Recorder}), calls the API by reflection ({@link Fuzz})
 * and reports the state of a test area ({@link Fixture}). Driven by the console command
 * {@code ssbehave <id> <command> [args]}; each answer is one JSON line {@code {"id", "result"}} in
 * {@code out.jsonl} of the data folder. Commands: {@code begin}, {@code end} (the events since
 * begin), {@code reset}, {@code state}, {@code eid <entity>}, {@code policy <event> <action>|clear},
 * {@code call <target> <method> [args]}, {@code seq <call>; <call>...} (in one tick), {@code wait <ticks>} (answers after them), {@code api [target]}, {@code fuzz <seed> <n> [segment]},
 * {@code fuzzasync <seed> <n>}, {@code chain <seed> <n>} (random calls without a reset),
 * {@code persist} (save and load back, then the state), {@code coverage}, {@code probe} (the calls {@link Probe} saw fail), {@code probe-paths} (Probe's console, scheduler and thread paths), {@code genworld <kind> <seed> <radius>} ({@link GenWorlds}), {@code shop <call>} ({@link Shops}), {@code valid} ({@link Validity}), {@code draft} ({@link Drafts}), {@code chunkspawns} ({@link ChunkSpawns}), {@code chunkevents} ({@link ChunkEvents}). Players can run {@code /bcmd [args]}.
 */
public final class BehavePlugin extends JavaPlugin {
    static BehavePlugin INSTANCE;
    Recorder recorder;
    Probe probe = new Probe(this);
    Fixture fixture;
    Fuzz fuzz;
    Shops shops;

    @Override
    public void onLoad() {
        probe.phase("onLoad");
    }

    @Override
    public void onEnable() {
        INSTANCE = this;
        recorder = new Recorder(this);
        recorder.registerAll();
        getServer()
                .getMessenger()
                .registerIncomingPluginChannel(
                        this, Probe.CHANNEL, (channel, player, data) -> probe.pluginMessage(player));
        fixture = new Fixture(this);
        fuzz = new Fuzz(this, fixture);
        shops = new Shops(this);
        probe.phase("onEnable");
    }

    /** The probe of the stop: its failures in probe-disable.json of the data folder (the harness reads it after the stop). */
    @Override
    public void onDisable() {
        probe.begin();
        probe.phase("onDisable");
        try {
            Path dir = getDataFolder().toPath();
            Files.createDirectories(dir);
            Files.writeString(dir.resolve("probe-disable.json"), json(probe.take()) + "\n", StandardCharsets.UTF_8);
        } catch (IOException e) {
            getLogger().severe("cannot write probe-disable.json: " + e);
        }
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (command.getName().equals("bcmd")) {
            if (args.length > 0 && args[0].equals("probe")) {
                probe.command(
                        sender instanceof org.bukkit.entity.Player
                                ? "PlayerCommand"
                                : sender instanceof org.bukkit.command.BlockCommandSender
                                        ? "CommandBlock"
                                        : "ConsoleCommand");
            }
            sender.sendMessage(Component.text("bcmd " + String.join(" ", args)));
            return args.length == 0 || !args[0].equals("usage");
        }
        if (!(sender instanceof ConsoleCommandSender) || args.length < 2) {
            return false;
        }
        String id = args[0];
        String[] rest = Arrays.copyOfRange(args, 2, args.length);
        if (args[1].equals("fuzzasync")) {
            fuzz.randomAsync(Long.parseLong(rest[0]), Integer.parseInt(rest[1]), r -> answer(id, r));
            return true;
        }
        if (args[1].equals("wait")) {
            Bukkit.getScheduler().runTaskLater(this, () -> answer(id, "ok"), Long.parseLong(rest[0]));
            return true;
        }
        Object result;
        try {
            result = run(args[1], rest);
        } catch (RuntimeException e) {
            result = Map.of("error", String.valueOf(e));
        }
        answer(id, result);
        return true;
    }

    /**
     * Whether everything around the platform ticks and the same chunks of the Nether exist. Asked again
     * until then: after a start, that is seconds later on a busy machine.
     */
    private boolean settled() {
        World nether = Bukkit.getWorld("world_nether");
        boolean settled = true;
        for (int x = -1; x <= 0; x++) {
            for (int z = -1; z <= 0; z++) {
                settled &= fixture.world().isChunkLoaded(x, z)
                        && fixture.world().getChunkAt(x, z).getLoadLevel() == Chunk.LoadLevel.ENTITY_TICKING;
                if (nether != null && !nether.isChunkGenerated(x, z)) {
                    nether.getChunkAtAsync(x, z);
                    settled = false;
                }
            }
        }
        return settled;
    }

    private Object run(String cmd, String[] a) {
        return switch (cmd) {
            case "begin" -> {
                recorder.take();
                probe.begin();
                fuzz.takeInside();
                yield "ok";
            }
            case "end" -> {
                Map<String, Object> out = recorder.take();
                out.put("inside", fuzz.takeInside());
                yield out;
            }
            case "reset" -> {
                recorder.policy.clear();
                recorder.traced.clear();
                fixture.reset();
                yield "ok";
            }
            case "state" -> fixture.state();
            case "settled" -> settled();
            case "eid" -> {
                Entity e = a[0].startsWith("pt")
                        ? Bukkit.getPlayerExact(a[0])
                        : a[0].startsWith("@tag:")
                                ? (Entity) fixture.tagged(a[0].substring(5), Entity.class)
                                : fixture.entity(a[0]);
                yield e == null ? -1 : e.getEntityId();
            }
            case "policy" -> {
                if (a[0].equals("clear")) {
                    recorder.policy.clear();
                } else {
                    recorder.policy.put(a[0], a[1]);
                }
                yield "ok";
            }
            case "trace" -> {
                recorder.traced.add(a[0]);
                yield "ok";
            }
            case "call" -> call(a);
            case "seq" -> {
                // Several calls in the same tick, separated by ";".
                List<Object> out = new ArrayList<>();
                for (String part : String.join(" ", a).split(";")) {
                    out.add(call(part.trim().split(" ")));
                }
                yield out;
            }
            case "api" -> fuzz.battery(a.length > 0 ? a[0] : "");
            case "fuzz" ->
                fuzz.random(Long.parseLong(a[0]), Integer.parseInt(a[1]), a.length > 2 ? Integer.parseInt(a[2]) : 25);
            case "chain" -> fuzz.chain(Long.parseLong(a[0]), Integer.parseInt(a[1]));
            case "persist" -> fixture.persist();
            case "coverage" -> coverage();
            case "probe" -> probe.take();
            case "probe-paths" -> {
                probe.paths();
                yield "ok";
            }
            case "genworld" -> GenWorlds.run(a);
            case "shop" -> shops.run(a);
            case "model" -> model();
            case "click" -> Clicks.run(a, fixture.a(), fixture.world(), recorder.policy);
            case "large" -> LargeItems.run(a[0], fixture.a(), fixture.world());
            case "hand" -> HandItems.run(recorder.eventClasses(), a, fixture.a(), fixture.world(), fixture);
            case "itemfacts" -> ItemFacts.run();
            case "copies" -> ItemCopies.run(a[0], fixture.a(), fixture.world());
            case "spawncopy" -> SpawnCopies.run(a, fixture.a(), fixture.world());
            case "valid" -> Validity.run(a, fixture);
            case "draft" -> Drafts.run(a, fuzz, fixture.world());
            case "chunkspawns" -> ChunkSpawns.run(a);
            case "chunkevents" -> ChunkEvents.run(a);
            case "growth" -> Growth.run(a, fixture.a(), fixture.world());
            case "goals" -> Goals.run(a, fixture.a(), fixture.world());
            case "live" -> LiveItems.run(a, fixture.a(), fixture.world());
            case "bans" -> Bans.run(a, fixture.a());
            case "settings" -> Settings.run(a, fixture.a());
            case "death" -> DeathItems.run(a, fixture.a(), fixture.world(), fixture);
            default -> Map.of("error", "unknown command " + cmd);
        };
    }

    private static final List<Class<?>> LOOTABLE_BLOCKS = List.of(
            org.bukkit.block.Chest.class,
            org.bukkit.block.Barrel.class,
            org.bukkit.block.Hopper.class,
            org.bukkit.block.Dispenser.class,
            org.bukkit.block.Dropper.class,
            org.bukkit.block.Crafter.class,
            org.bukkit.block.ShulkerBox.class,
            org.bukkit.block.DecoratedPot.class,
            org.bukkit.block.BrushableBlock.class);

    /** The block state {@code @last} calls: the one the last {@code @state:} or {@code @live:} got. */
    private org.bukkit.block.BlockState last;

    /** The event whose handler runs calls ({@link Recorder#policy}). */
    org.bukkit.event.Event current;

    /**
     * {@code call <target> <method> [args]}: one call with arguments parsed from the words. In an
     * event's handler {@code event} is the event, {@code eentity} an entity or vehicle event's own entity (the item a hopper picks up),
     * {@code shot} the projectile of a bow's and
     * {@code eitem} the item of an enchantment or a hopper's move; {@code enchants clear} and
     * {@code enchants <name> <level>} change the enchantments the event adds; {@code brewed <slot>
     * <item>} sets a result of a finished brew.
     * {@code @state:x,y,z} is a new copy of the block's state, {@code @live:x,y,z} the state that
     * writes through, {@code @last} the one of these before and {@code @copy} its snapshot
     * inventory. As an argument {@code @picked} is a copy of the item a hopper picks up.
     * {@code @tile:x,y,z} is a block's live inventory, {@code @taginv:tag} an entity's,
     * {@code @block:x,y,z} the block.
     * {@code lying <scenario> [x,y,z]} lists the amounts of the items on the ground by kind ({@code *}
     * for one with data) and what the container there holds.
     */
    Object call(String[] a) {
        if (a[0].equals("lying")) {
            var items = new java.util.TreeMap<String, Integer>();
            for (var item : fixture.world().getEntitiesByClass(org.bukkit.entity.Item.class)) {
                ItemStack stack = item.getItemStack();
                // Drops at random from the sea below the platform.
                if (stack.getType() == org.bukkit.Material.KELP) continue;
                items.merge(stack.getType() + (stack.hasItemMeta() ? "*" : ""), stack.getAmount(), Integer::sum);
            }
            var inside = a.length > 2 ? fixture.container(a[2]) : null;
            if (inside != null) {
                for (ItemStack stack : inside.getContents()) {
                    if (stack != null) items.merge("in " + stack.getType(), stack.getAmount(), Integer::sum);
                }
            }
            return Map.of("call", a[0] + " " + a[1], "r", items.toString());
        }
        // "@tag=" where ":" separates the words (a policy's calls)
        boolean tagged = a[0].startsWith("@tag:") || a[0].startsWith("@tag=");
        Object target =
                tagged ? fixture.tagged(a[0].substring(5), org.bukkit.entity.Entity.class) : fixture.target(a[0]);
        Class<?> api = !tagged
                ? fixture.apiOf(a[0])
                : target == null
                        ? org.bukkit.entity.Entity.class
                        : ((org.bukkit.entity.Entity) target).getType().getEntityClass();
        if (a[0].equals("event") && current != null) {
            target = current;
            api = current.getClass();
        } else if (a[0].equals("shot") && current instanceof org.bukkit.event.entity.EntityShootBowEvent shoot) {
            target = shoot.getProjectile();
            api = org.bukkit.entity.Entity.class;
        } else if (a[0].equals("damager") && current instanceof org.bukkit.event.entity.EntityDamageByEntityEvent hit) {
            target = hit.getDamager();
            api = hit.getDamager().getType().getEntityClass();
        } else if (a[0].equals("lightning")
                && current instanceof org.bukkit.event.weather.LightningStrikeEvent strike) {
            target = strike.getLightning();
            api = org.bukkit.entity.LightningStrike.class;
        } else if (a[0].equals("eentity")) {
            target = current instanceof org.bukkit.event.vehicle.VehicleEvent vehicle
                    ? vehicle.getVehicle()
                    : current instanceof org.bukkit.event.inventory.InventoryPickupItemEvent pickup
                            ? pickup.getItem()
                            : ((org.bukkit.event.entity.EntityEvent) current).getEntity();
            api = org.bukkit.entity.Entity.class;
        } else if (a[0].equals("eitem")) {
            target = current instanceof org.bukkit.event.enchantment.EnchantItemEvent enchant
                    ? enchant.getItem()
                    : ((org.bukkit.event.inventory.InventoryMoveItemEvent) current).getItem();
            api = ItemStack.class;
        } else if (a[0].equals("brewed") && current instanceof org.bukkit.event.inventory.BrewEvent brew) {
            brew.getResults().set(Integer.parseInt(a[1]), (ItemStack) parse(ItemStack.class, ItemStack.class, a[2]));
            return Map.of("brewed", brew.getResults().size());
        } else if (a[0].equals("enchants")
                && current instanceof org.bukkit.event.enchantment.EnchantItemEvent enchant) {
            var adds = enchant.getEnchantsToAdd();
            if (a[1].equals("clear")) {
                adds.clear();
            } else {
                adds.put(
                        org.bukkit.Registry.ENCHANTMENT.getOrThrow(NamespacedKey.minecraft(a[1])),
                        Integer.parseInt(a[2]));
            }
            return Map.of("enchants", adds.size());
        }
        if (a[0].startsWith("@state:") || a[0].startsWith("@live:") || a[0].equals("@last")) {
            if (!a[0].equals("@last")) {
                String[] p = a[0].substring(a[0].indexOf(':') + 1).split(",");
                last = fixture.world()
                        .getBlockAt(Integer.parseInt(p[0]), Integer.parseInt(p[1]), Integer.parseInt(p[2]))
                        .getState(a[0].startsWith("@state:"));
            }
            target = last;
            api = LOOTABLE_BLOCKS.stream()
                    .filter(c -> c.isInstance(last))
                    .findFirst()
                    .orElse(org.bukkit.block.BlockState.class);
        }
        if (a[0].startsWith("@tile:") || a[0].startsWith("@tile=")) {
            target = fixture.container(a[0].substring(6));
            api = org.bukkit.inventory.Inventory.class;
        } else if (a[0].startsWith("@block:") || a[0].startsWith("@block=")) {
            String[] p = a[0].substring(7).split(",");
            target = fixture.world().getBlockAt(Integer.parseInt(p[0]), Integer.parseInt(p[1]), Integer.parseInt(p[2]));
            api = org.bukkit.block.Block.class;
        } else if (a[0].startsWith("@taginv")) {
            target = fixture.tagged(a[0].substring(8), org.bukkit.inventory.Inventory.class);
            api = org.bukkit.inventory.Inventory.class;
        } else if (a[0].equals("@copy")) {
            target = ((org.bukkit.block.Container) last).getSnapshotInventory();
            api = org.bukkit.inventory.Inventory.class;
        }
        if (api == null) {
            return Map.of("error", "unknown target " + a[0]);
        }
        String[] words = Arrays.copyOfRange(a, 2, a.length);
        List<Method> candidates = new ArrayList<>(Arrays.asList(api.getMethods()));
        candidates.sort(java.util.Comparator.comparing(Fuzz::sig));
        for (Method m : candidates) {
            if (!m.getName().equals(a[1]) || m.getParameterCount() != words.length) {
                continue;
            }
            Object[] args = new Object[words.length];
            boolean ok = true;
            for (int i = 0; i < words.length && ok; i++) {
                args[i] = parse(m.getGenericParameterTypes()[i], m.getParameterTypes()[i], words[i]);
                ok = args[i] != NO || words[i].equals("null");
                if (words[i].equals("null")) {
                    args[i] = null;
                }
            }
            if (ok) {
                return fuzz.call(a[0], target, m, args);
            }
        }
        return Map.of("error", "no method " + a[1] + " with " + words.length + " arguments");
    }

    private static final Object NO = new Object();

    Object parse(Type generic, Class<?> c, String w) {
        try {
            if (w.startsWith("@tag:") || w.startsWith("@tag=")) {
                Object t = fixture.tagged(w.substring(5), c);
                return t != null ? t : NO;
            }
            if (w.startsWith("@tile:")) {
                Object t = fixture.container(w.substring(6));
                return t != null && c.isInstance(t) ? t : NO;
            }
            if (w.equals("@picked") && current instanceof org.bukkit.event.inventory.InventoryPickupItemEvent pickup) {
                ItemStack picked = pickup.getItem().getItemStack().clone();
                return c == ItemStack.class ? picked : c == ItemStack[].class ? new ItemStack[] {picked} : NO;
            }
            if (w.startsWith("@")) {
                Object t = fixture.target(w.substring(1));
                return t != null && c.isInstance(t) ? t : NO;
            }
            if (w.startsWith("#")) {
                return fuzz.pool(generic).get(Integer.parseInt(w.substring(1))).get();
            }
            if (c == int.class || c == Integer.class) {
                return Integer.parseInt(w);
            } else if (c == long.class || c == Long.class) {
                return Long.parseLong(w);
            } else if (c == double.class || c == Double.class) {
                return Double.parseDouble(w);
            } else if (c == float.class || c == Float.class) {
                return Float.parseFloat(w);
            } else if (c == boolean.class || c == Boolean.class) {
                return w.equals("true") || w.equals("false") ? Boolean.parseBoolean(w) : NO;
            } else if (c == java.util.UUID.class) {
                return java.util.UUID.fromString(w);
            } else if (c == String.class) {
                return w.replace('_', ' ');
            } else if (Component.class.isAssignableFrom(c)) {
                return Component.text(w.replace('_', ' '));
            } else if (c == org.bukkit.block.data.BlockData.class) {
                return Bukkit.createBlockData(w.toLowerCase(java.util.Locale.ROOT));
            } else if (c == Material.class) {
                Material m = Material.matchMaterial(w);
                return m == null ? NO : m;
            } else if (c == ItemStack[].class) {
                String[] p = w.split(",");
                ItemStack[] items = new ItemStack[p.length];
                for (int i = 0; i < p.length; i++) {
                    if (!p[i].equals("null")) items[i] = (ItemStack) parse(ItemStack.class, ItemStack.class, p[i]);
                }
                return items;
            } else if (c == ItemStack.class && w.indexOf('[') > 0) {
                // An item with components, as in a command.
                return Bukkit.getItemFactory().createItemStack(w);
            } else if (c == ItemStack.class) {
                String[] p = w.split("x");
                Material m = Material.matchMaterial(p[0]);
                return m == null ? NO : new ItemStack(m, p.length > 1 ? Integer.parseInt(p[1]) : 1);
            } else if (c == ItemStack[].class) {
                return parse(ItemStack.class, ItemStack.class, w) instanceof ItemStack i ? new ItemStack[] {i} : NO;
            } else if (c == org.bukkit.util.Vector.class) {
                String[] p = w.split(",");
                return new org.bukkit.util.Vector(
                        Double.parseDouble(p[0]), Double.parseDouble(p[1]), Double.parseDouble(p[2]));
            } else if (c == Location.class) {
                String[] p = w.split(",");
                return new Location(
                        p.length > 3 ? Bukkit.getWorld(p[3]) : fixture.world(),
                        Double.parseDouble(p[0]),
                        Double.parseDouble(p[1]),
                        Double.parseDouble(p[2]));
            } else if (c == NamespacedKey.class) {
                NamespacedKey k = NamespacedKey.fromString(w);
                return k == null ? NO : k;
            } else if (c == org.bukkit.attribute.Attribute.class) {
                Object k = org.bukkit.Registry.ATTRIBUTE.get(
                        NamespacedKey.minecraft(w.toLowerCase(java.util.Locale.ROOT)));
                return k == null ? NO : k;
            } else if (c == org.bukkit.potion.PotionEffectType.class) {
                Object k = org.bukkit.Registry.MOB_EFFECT.get(
                        NamespacedKey.minecraft(w.toLowerCase(java.util.Locale.ROOT)));
                return k == null ? NO : k;
            } else if (c == org.bukkit.loot.LootTable.class) {
                Object k = Bukkit.getLootTable(NamespacedKey.fromString(w));
                return k == null ? NO : k;
            } else if (c.isEnum()) {
                for (Object k : c.getEnumConstants()) {
                    if (((Enum<?>) k).name().equals(w)) {
                        return k;
                    }
                }
                return NO;
            }
        } catch (RuntimeException e) {
            return NO;
        }
        return NO;
    }

    /** The model data of the item in the player's hand as its meta gives it, and through a copy of the meta. */
    private Map<String, Object> model() {
        ItemStack held = fixture.a().getInventory().getItemInMainHand();
        ItemStack copy = held.clone();
        copy.setItemMeta(copy.getItemMeta());
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("copy", held.isSimilar(copy));
        var meta = held.getItemMeta();
        out.put("saved", held.isSimilar(ItemStack.deserialize(held.serialize())));
        out.put("has", meta.hasCustomModelData() + " " + meta.hasCustomModelDataComponent());
        if (meta.hasCustomModelData()) {
            out.put("data", meta.getCustomModelData());
        }
        var model = meta.getCustomModelDataComponent();
        out.put("component", model.getFloats() + " " + model.getFlags() + " " + model.getStrings());
        ItemStack plain = new ItemStack(held.getType());
        var one = plain.getItemMeta();
        one.setCustomModelData(1);
        plain.setItemMeta(one);
        out.put("like one", held.isSimilar(plain));
        return out;
    }

    private Map<String, Object> coverage() {
        Map<String, Object> out = new LinkedHashMap<>();
        Set<String> all = new TreeSet<>();
        Set<String> callable = new TreeSet<>();
        for (String name : fixture.targetNames()) {
            Class<?> api = fixture.apiOf(name);
            all.addAll(Fuzz.allOf(api));
            for (Method m : fuzz.methodsOf(api)) {
                callable.add(m.getDeclaringClass().getSimpleName() + "." + Fuzz.sig(m));
            }
        }
        Set<String> covered = new TreeSet<>(fuzz.covered);
        out.put("targets", fixture.targetNames().size());
        out.put("methods", all.size());
        out.put("callable", callable.size());
        out.put("covered", covered.size());
        out.put("events_registered", recorder.registered.size());
        out.put("events_seen", new TreeSet<>(recorder.seen));
        out.put("events_registered_names", new TreeSet<>(recorder.registered));
        List<String> uncovered = new ArrayList<>(all);
        uncovered.removeAll(covered);
        out.put("uncovered", uncovered);
        out.put("keys", new TreeSet<>(Fuzz.KEYS));
        return out;
    }

    private synchronized void answer(String id, Object result) {
        Map<String, Object> line = new LinkedHashMap<>();
        line.put("id", id);
        line.put("result", result);
        try {
            Path dir = getDataFolder().toPath();
            Files.createDirectories(dir);
            Files.writeString(
                    dir.resolve("out.jsonl"),
                    json(line) + "\n",
                    StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE,
                    StandardOpenOption.APPEND);
        } catch (IOException e) {
            getLogger().severe("cannot write out.jsonl: " + e);
        }
    }

    static String json(Object v) {
        StringBuilder s = new StringBuilder();
        json(v, s);
        return s.toString();
    }

    private static void json(Object v, StringBuilder s) {
        if (v == null) {
            s.append("null");
        } else if (v instanceof Boolean
                || v instanceof Integer
                || v instanceof Long
                || v instanceof Short
                || v instanceof Byte) {
            s.append(v);
        } else if (v instanceof Number n) {
            double d = n.doubleValue();
            s.append(Double.isFinite(d) ? String.valueOf(d) : "\"" + d + "\"");
        } else if (v instanceof Map<?, ?> m) {
            s.append('{');
            boolean first = true;
            for (Map.Entry<?, ?> e : m.entrySet()) {
                s.append(first ? "" : ",");
                first = false;
                string(String.valueOf(e.getKey()), s);
                s.append(':');
                json(e.getValue(), s);
            }
            s.append('}');
        } else if (v instanceof Collection<?> c) {
            s.append('[');
            boolean first = true;
            for (Object o : c) {
                s.append(first ? "" : ",");
                first = false;
                json(o, s);
            }
            s.append(']');
        } else {
            string(String.valueOf(v), s);
        }
    }

    private static void string(String v, StringBuilder s) {
        s.append('"');
        for (char ch : v.toCharArray()) {
            switch (ch) {
                case '"' -> s.append("\\\"");
                case '\\' -> s.append("\\\\");
                case '\n' -> s.append("\\n");
                case '\r' -> s.append("\\r");
                case '\t' -> s.append("\\t");
                default -> {
                    if (ch < 0x20) {
                        s.append(String.format("\\u%04x", (int) ch));
                    } else {
                        s.append(ch);
                    }
                }
            }
        }
        s.append('"');
    }
}

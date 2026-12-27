// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit.examples.behave;

import java.lang.reflect.Array;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.UUID;
import net.kyori.adventure.key.Keyed;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.gson.GsonComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.Location;
import org.bukkit.OfflinePlayer;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockState;
import org.bukkit.block.data.BlockData;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryView;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.plugin.Plugin;
import org.bukkit.potion.PotionEffect;
import org.bukkit.util.BoundingBox;
import org.bukkit.util.Vector;

/**
 * Turns API values into stable JSON values that mean the same on Paper and on Soulshale: no
 * implementation class names, entity ids or random UUIDs; players by name, entities by type and
 * name, numbers rounded, components as JSON, collections capped and sets sorted.
 */
final class Norm {
    private static final int MAX_ITEMS = 40;
    private static final GsonComponentSerializer GSON = GsonComponentSerializer.gson();

    private Norm() {}

    static Object of(Object v) {
        return of(v, 0);
    }

    static Object of(Object v, int depth) {
        if (v == null || v instanceof Boolean || v instanceof String) {
            return v;
        }
        if (v instanceof Double || v instanceof Float) {
            double d = ((Number) v).doubleValue();
            if (Double.isNaN(d) || Double.isInfinite(d)) {
                return String.valueOf(d);
            }
            return Math.round(d * 1000.0) / 1000.0;
        }
        if (v instanceof Number || v instanceof Character) {
            return v instanceof Character ? String.valueOf(v) : v;
        }
        if (v instanceof Enum<?> e) {
            return e.name();
        }
        if (v instanceof UUID u) {
            OfflinePlayer p = Bukkit.getPlayer(u);
            return p != null ? "uuid:" + p.getName() : "uuid";
        }
        if (v instanceof Component c) {
            return GSON.serialize(c);
        }
        if (v instanceof Player p) {
            return "player:" + p.getName();
        }
        if (v instanceof Entity e) {
            String name = e.customName() == null ? "" : ":" + plain(e.customName());
            return "entity:" + e.getType().name() + name;
        }
        if (v instanceof OfflinePlayer p) {
            return "offline:" + p.getName();
        }
        if (v instanceof World w) {
            return "world:" + w.getName();
        }
        if (v instanceof Location l) {
            return "loc:" + (l.getWorld() == null ? "null" : l.getWorld().getName()) + "," + r(l.getX()) + ","
                    + r(l.getY()) + "," + r(l.getZ()) + "," + r(l.getYaw()) + "," + r(l.getPitch());
        }
        if (v instanceof Block b) {
            return "block:" + b.getType().name() + "@" + b.getX() + "," + b.getY() + "," + b.getZ();
        }
        if (v instanceof BlockState s) {
            return "state:" + s.getBlockData().getAsString() + "@" + s.getX() + "," + s.getY() + "," + s.getZ();
        }
        if (v instanceof BlockData d) {
            return "data:" + d.getAsString();
        }
        if (v instanceof Chunk c) {
            return "chunk:" + c.getWorld().getName() + "," + c.getX() + "," + c.getZ();
        }
        if (v instanceof ItemStack i) {
            return item(i);
        }
        if (v instanceof ItemMeta m) {
            return meta(m);
        }
        if (v instanceof Inventory inv) {
            return inventory(inv, depth);
        }
        if (v instanceof InventoryView view) {
            return "view:" + view.getType().name() + ":" + plain(view.title());
        }
        if (v instanceof Vector vec) {
            return "vec:" + r(vec.getX()) + "," + r(vec.getY()) + "," + r(vec.getZ());
        }
        if (v instanceof BoundingBox box) {
            return "box:" + r(box.getMinX()) + "," + r(box.getMinY()) + "," + r(box.getMinZ()) + "," + r(box.getMaxX())
                    + "," + r(box.getMaxY()) + "," + r(box.getMaxZ());
        }
        if (v instanceof PotionEffect e) {
            return "effect:" + e.getType().getKey() + "," + e.getAmplifier() + "," + e.getDuration();
        }
        if (v instanceof CommandSender s) {
            return "sender:" + s.getName();
        }
        if (v instanceof org.bukkit.permissions.PermissionAttachmentInfo i) {
            return "perm:" + i.getPermission() + "=" + i.getValue();
        }
        if (v instanceof Plugin p) {
            return "plugin:" + p.getName();
        }
        if (v instanceof Event e) {
            return "event:" + apiName(e.getClass());
        }
        if (v instanceof org.bukkit.Keyed k) {
            return "key:" + keyOf(k);
        }
        if (v instanceof Keyed k) {
            return "key:" + k.key().asString();
        }
        if (v instanceof Optional<?> o) {
            return o.isPresent() ? of(o.get(), depth) : "empty";
        }
        if (v instanceof Map<?, ?> m) {
            if (depth > 2) {
                return "map:" + m.size();
            }
            Map<String, Object> out = new TreeMap<>();
            int n = 0;
            for (Map.Entry<?, ?> e : m.entrySet()) {
                out.put(String.valueOf(of(e.getKey(), depth + 1)), of(e.getValue(), depth + 1));
                if (++n >= MAX_ITEMS * 4) {
                    out.put("~size", m.size());
                    break;
                }
            }
            return out;
        }
        if (v instanceof Collection<?> c) {
            return collection(
                    c, c instanceof java.util.Set<?> || c.getClass().getName().contains("Set"), depth);
        }
        if (v.getClass().isArray()) {
            List<Object> list = new ArrayList<>();
            for (int i = 0; i < Array.getLength(v); i++) {
                list.add(Array.get(v, i));
            }
            return collection(list, false, depth);
        }
        if (v instanceof Iterator<?> || v instanceof Iterable<?>) {
            return "iter:" + apiName(v.getClass());
        }
        if (v instanceof Class<?> c) {
            return "class:" + apiName(c);
        }
        return "obj:" + apiName(v.getClass());
    }

    static String keyOf(org.bukkit.Keyed k) {
        try {
            return k.getKey().toString();
        } catch (RuntimeException e) {
            return "!" + e.getClass().getSimpleName();
        }
    }

    private static Object collection(Collection<?> c, boolean sort, int depth) {
        if (depth > 2) {
            return "coll:" + c.size();
        }
        List<Object> out = new ArrayList<>();
        for (Object o : c) {
            out.add(of(o, depth + 1));
        }
        if (sort) {
            out.sort((a, b) -> String.valueOf(a).compareTo(String.valueOf(b)));
        }
        if (out.size() > MAX_ITEMS) {
            List<Object> cut = new ArrayList<>(out.subList(0, MAX_ITEMS));
            cut.add("~size=" + out.size());
            return cut;
        }
        return out;
    }

    static String item(ItemStack i) {
        if (i == null) {
            return null;
        }
        StringBuilder s = new StringBuilder("item:")
                .append(i.getType().name())
                .append("x")
                .append(i.getAmount());
        if (i.getType().isItem() && !i.getType().isAir() && i.hasItemMeta()) {
            s.append(meta(i.getItemMeta()));
        }
        return s.toString();
    }

    static String meta(ItemMeta m) {
        if (m == null) {
            return "{}";
        }
        StringBuilder s = new StringBuilder("{");
        if (m.hasDisplayName()) {
            s.append("name=").append(plain(m.displayName())).append(";");
        }
        if (m.hasLore() && m.lore() != null) {
            s.append("lore=").append(m.lore().size()).append(";");
        }
        if (m.hasEnchants()) {
            Map<String, Integer> e = new TreeMap<>();
            m.getEnchants().forEach((k, lvl) -> e.put(keyOf(k), lvl));
            s.append("ench=").append(e).append(";");
        }
        if (m instanceof org.bukkit.inventory.meta.Damageable d && d.hasDamage()) {
            s.append("damage=").append(d.getDamage()).append(";");
        }
        if (m.isUnbreakable()) {
            s.append("unbreakable;");
        }
        if (!m.getPersistentDataContainer().isEmpty()) {
            s.append("pdc=")
                    .append(new java.util.TreeSet<>(
                            m.getPersistentDataContainer().getKeys()))
                    .append(";");
        }
        return s.append("}").toString();
    }

    private static Object inventory(Inventory inv, int depth) {
        Map<String, Object> out = new TreeMap<>();
        out.put("type", inv.getType().name());
        out.put("size", inv.getSize());
        if (depth < 2) {
            Map<String, Object> slots = new TreeMap<>();
            ItemStack[] contents = inv.getContents();
            for (int i = 0; i < contents.length; i++) {
                if (contents[i] != null && !contents[i].getType().isAir()) {
                    slots.put(String.format("%03d", i), item(contents[i]));
                }
            }
            out.put("items", slots);
        }
        return out;
    }

    static String plain(Component c) {
        return c == null
                ? "null"
                : net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText()
                        .serialize(c);
    }

    static double r(double d) {
        return Math.round(d * 100.0) / 100.0;
    }

    /** The nearest superclass of a class that belongs to the API (the class itself when it does). */
    static Class<?> apiClass(Class<?> c) {
        for (Class<?> k = c; k != null; k = k.getSuperclass()) {
            if (isApi(k)) {
                return k;
            }
        }
        return c;
    }

    /**
     * The name of an event class: its simple name, marked "(paper)" for Paper's own events whose
     * simple name is also a Bukkit event's (EntityKnockbackByEntityEvent).
     */
    static String eventName(Class<?> c) {
        Class<?> k = apiClass(c);
        String n = k.getSimpleName();
        return k.getName().startsWith("org.bukkit.") || !PAPER_TWINS.contains(n) ? n : n + "(paper)";
    }

    private static final java.util.Set<String> PAPER_TWINS =
            java.util.Set.of("EntityKnockbackByEntityEvent", "EntityKnockbackEvent", "TNTPrimeEvent");

    /** The nearest class or interface of a value's type that belongs to the API, not to a server. */
    static String apiName(Class<?> c) {
        for (Class<?> k = c; k != null; k = k.getSuperclass()) {
            if (isApi(k)) {
                return k.getSimpleName();
            }
            for (Class<?> i : k.getInterfaces()) {
                String n = apiInterface(i);
                if (n != null) {
                    return n;
                }
            }
        }
        return c.isAnonymousClass() || c.isSynthetic() ? "?" : isJdk(c) ? c.getSimpleName() : "?";
    }

    private static String apiInterface(Class<?> i) {
        if (isApi(i) || isJdk(i)) {
            return i.getSimpleName();
        }
        for (Class<?> j : i.getInterfaces()) {
            String n = apiInterface(j);
            if (n != null) {
                return n;
            }
        }
        return null;
    }

    private static final java.security.CodeSource API =
            Bukkit.class.getProtectionDomain().getCodeSource();
    private static final Map<Class<?>, Boolean> API_CLASSES = new java.util.concurrent.ConcurrentHashMap<>();

    /** Part of the Paper API jar (where {@code org.bukkit.Bukkit} comes from) or of Adventure. */
    static boolean isApi(Class<?> c) {
        return API_CLASSES.computeIfAbsent(c, k -> {
            String n = k.getName();
            if (n.startsWith("net.kyori.")) {
                return true;
            }
            if (!(n.startsWith("org.bukkit.")
                            || n.startsWith("io.papermc.paper.")
                            || n.startsWith("com.destroystokyo.paper.")
                            || n.startsWith("org.spigotmc."))
                    || n.contains(".craftbukkit.")) {
                return false;
            }
            java.security.CodeSource cs = k.getProtectionDomain().getCodeSource();
            return API == null || cs == null || API.getLocation().equals(cs.getLocation());
        });
    }

    private static boolean isJdk(Class<?> c) {
        return c.getName().startsWith("java.");
    }
}

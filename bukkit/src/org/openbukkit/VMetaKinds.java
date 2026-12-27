// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.DyeColor;
import org.bukkit.FireworkEffect;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.Registry;
import org.bukkit.World;
import org.bukkit.block.banner.Pattern;
import org.bukkit.entity.Axolotl;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.TropicalFish;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.BookMeta;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;

/**
 * The kinds of item meta over Vanilla's item components: books, banners and shields, compasses,
 * bundles, crossbows, suspicious stews, maps, knowledge books, ominous bottles, bucketed
 * axolotls and tropical fish, spawn eggs, armor stands and firework stars. Each reads and writes
 * its components in the meta's component map.
 */
public final class VMetaKinds {
    private VMetaKinds() {}

    /**
     * The meta class of a kind of meta (its API interface) for an item type, null for one without
     * its own. In NMS mode books get Paper's classes, which plugins cast to (TPort fills a written
     * book through {@code CraftMetaBookSigned}).
     */
    static Class<? extends VItemMeta> base(Class<?> kind, org.bukkit.Material type) {
        Class<? extends VItemMeta> base = BASES.get(kind);
        if (base == VBookMeta.class && NmsMode.attached()) {
            return type == org.bukkit.Material.WRITTEN_BOOK
                    ? org.bukkit.craftbukkit.inventory.CraftMetaBookSigned.class
                    : org.bukkit.craftbukkit.inventory.CraftMetaBook.class;
        }
        return base;
    }

    private static final Map<Class<?>, Class<? extends VItemMeta>> BASES = Map.ofEntries(
            Map.entry(BookMeta.class, VBookMeta.class),
            Map.entry(org.bukkit.inventory.meta.BannerMeta.class, VBannerMeta.class),
            Map.entry(org.bukkit.inventory.meta.ShieldMeta.class, VShieldMeta.class),
            Map.entry(org.bukkit.inventory.meta.CompassMeta.class, VCompassMeta.class),
            Map.entry(org.bukkit.inventory.meta.BundleMeta.class, VBundleMeta.class),
            Map.entry(org.bukkit.inventory.meta.CrossbowMeta.class, VCrossbowMeta.class),
            Map.entry(org.bukkit.inventory.meta.SuspiciousStewMeta.class, VStewMeta.class),
            Map.entry(org.bukkit.inventory.meta.MapMeta.class, VMapMeta.class),
            Map.entry(org.bukkit.inventory.meta.KnowledgeBookMeta.class, VKnowledgeBookMeta.class),
            Map.entry(org.bukkit.inventory.meta.OminousBottleMeta.class, VOminousBottleMeta.class),
            Map.entry(com.destroystokyo.paper.inventory.meta.ArmorStandMeta.class, VArmorStandMeta.class),
            Map.entry(org.bukkit.inventory.meta.AxolotlBucketMeta.class, VAxolotlBucketMeta.class),
            Map.entry(org.bukkit.inventory.meta.TropicalFishBucketMeta.class, VFishBucketMeta.class),
            Map.entry(org.bukkit.inventory.meta.SpawnEggMeta.class, VSpawnEggMeta.class),
            Map.entry(org.bukkit.inventory.meta.FireworkEffectMeta.class, VFireworkStarMeta.class),
            Map.entry(org.bukkit.inventory.meta.ArmorMeta.class, VArmorMeta.class));

    private static NamespacedKey key(Object v) {
        return v instanceof String s ? NamespacedKey.fromString(s) : null;
    }

    private static List<?> list(Object v) {
        return v instanceof List<?> l ? l : List.of();
    }

    /** Item stacks of a component's list of item compounds. */
    static List<ItemStack> items(Object v) {
        List<ItemStack> out = new ArrayList<>();
        for (Object o : list(v)) {
            if (o instanceof Map<?, ?> m) {
                VItemStack s = VItemStack.fromSnbt(Snbt.write(m));
                if (!s.isEmpty()) {
                    out.add(s);
                }
            }
        }
        return out;
    }

    /** Item stacks as a list of item compounds (empty stacks left out). */
    static List<Object> itemsNbt(List<? extends ItemStack> items) {
        List<Object> out = new ArrayList<>();
        for (ItemStack s : items) {
            if (s != null && !s.isEmpty()) {
                out.add(VTileState.itemNbt(s));
            }
        }
        return out;
    }

    /** A Vanilla enum value's name (e.g. {@code hide_for_own_team}) as the API enum, null when unknown. */
    private static <E extends Enum<E>> E named(Class<E> type, Object v) {
        if (!(v instanceof String s)) {
            return null;
        }
        try {
            return Enum.valueOf(type, s.replace("minecraft:", "").toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    // ----- Books

    /**
     * A writable or written book: a writable book's pages are plain text
     * ({@code minecraft:writable_book_content}), a written book's are texts with its title,
     * author and generation ({@code minecraft:written_book_content}). Pages count from 1.
     */
    public abstract static class VBookMeta extends VItemMeta implements BookMeta {
        private static final String WRITABLE = "minecraft:writable_book_content";
        private static final String WRITTEN = "minecraft:written_book_content";
        private static final LegacyComponentSerializer LEGACY = LegacyComponentSerializer.legacySection();

        protected VBookMeta() {}

        private boolean written() {
            return type == org.bukkit.Material.WRITTEN_BOOK;
        }

        @SuppressWarnings("unchecked")
        private Map<String, Object> content() {
            Object v = unhandledTags.get(written() ? WRITTEN : WRITABLE);
            return v instanceof Map<?, ?> m ? new LinkedHashMap<>((Map<String, Object>) m) : new LinkedHashMap<>();
        }

        private void content(Map<String, Object> c) {
            String key = written() ? WRITTEN : WRITABLE;
            if (c.isEmpty()) {
                unhandledTags.remove(key);
            } else {
                unhandledTags.put(key, c);
            }
        }

        /** As Paper: a written book always writes its content, its title filterable ({@code {raw: ...}}). */
        @Override
        Map<String, Object> applied() {
            Map<String, Object> out = super.applied();
            if (!written()) {
                return out;
            }
            Map<String, Object> c = content();
            Map<String, Object> full = new LinkedHashMap<>();
            full.put("author", c.getOrDefault("author", ""));
            Object title = c.getOrDefault("title", "");
            full.put("title", title instanceof Map<?, ?> ? title : Map.of("raw", title));
            c.forEach(full::putIfAbsent);
            out.put(WRITTEN, full);
            return VItemMetaReading.inRegistryOrder(out);
        }

        /** The raw value of a filterable value ({@code {raw: ...}} or the value itself). */
        private static Object raw(Object v) {
            return v instanceof Map<?, ?> m && m.containsKey("raw") ? m.get("raw") : v;
        }

        @Override
        public List<Component> pages() {
            List<Component> out = new ArrayList<>();
            for (Object p : list(content().get("pages"))) {
                Object r = raw(p);
                out.add(written() ? VItemMeta.text(r) : Component.text(r == null ? "" : r.toString()));
            }
            return out;
        }

        @Override
        public BookMeta pages(List<Component> pages) {
            List<Object> out = new ArrayList<>();
            for (Component c : pages) {
                Component page = c == null ? Component.empty() : c;
                out.add(
                        written()
                                ? VItemMeta.snbtText(page)
                                : net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText()
                                        .serialize(page));
            }
            Map<String, Object> c = content();
            if (out.isEmpty() && !written()) {
                c.remove("pages");
            } else {
                c.put("pages", out);
            }
            if (written()) {
                c.putIfAbsent("title", "");
                c.putIfAbsent("author", "");
            }
            content(c);
            return this;
        }

        @Override
        public boolean hasPages() {
            return !list(content().get("pages")).isEmpty();
        }

        @Override
        public int getPageCount() {
            return list(content().get("pages")).size();
        }

        private void checkPage(int page) {
            if (page < 1 || page > getPageCount()) {
                throw new IllegalArgumentException("Invalid page number " + page + "/" + getPageCount());
            }
        }

        @Override
        public Component page(int page) {
            checkPage(page);
            return pages().get(page - 1);
        }

        @Override
        public void page(int page, Component text) {
            checkPage(page);
            List<Component> p = pages();
            p.set(page - 1, text == null ? Component.empty() : text);
            pages(p);
        }

        @Override
        public void addPages(Component... add) {
            List<Component> p = pages();
            p.addAll(List.of(add));
            pages(p);
        }

        /** A writable book keeps its codes in the plain text. */
        private Component page(String text) {
            return text == null ? Component.empty() : written() ? Texts.fromText(text) : Component.text(text);
        }

        @Override
        public String getPage(int page) {
            return Texts.toLegacy(page(page));
        }

        @Override
        public void setPage(int page, String text) {
            page(page, page(text));
        }

        @Override
        public List<String> getPages() {
            List<String> out = new ArrayList<>();
            pages().forEach(c -> out.add(Texts.toLegacy(c)));
            return out;
        }

        @Override
        public void setPages(List<String> pages) {
            List<Component> p = new ArrayList<>();
            pages.forEach(s -> p.add(page(s)));
            pages(p);
        }

        @Override
        public void setPages(String... pages) {
            setPages(List.of(pages));
        }

        @Override
        public void addPage(String... pages) {
            List<Component> p = pages();
            for (String s : pages) {
                p.add(page(s));
            }
            pages(p);
        }

        @Override
        public boolean hasTitle() {
            Object t = raw(content().get("title"));
            return t instanceof String s && !s.isEmpty();
        }

        @Override
        public String getTitle() {
            return hasTitle() ? (String) raw(content().get("title")) : null;
        }

        @Override
        public boolean setTitle(String title) {
            if (title != null && title.length() > 32) {
                return false;
            }
            if (!written()) {
                return false;
            }
            Map<String, Object> c = content();
            c.put("title", title == null ? "" : title);
            c.putIfAbsent("author", "");
            content(c);
            return true;
        }

        @Override
        public Component title() {
            return hasTitle() ? Component.text(getTitle()) : null;
        }

        @Override
        public net.kyori.adventure.inventory.Book asBook() {
            Component t = title();
            Component a = author();
            return net.kyori.adventure.inventory.Book.book(
                    t == null ? Component.empty() : t, a == null ? Component.empty() : a, pages());
        }

        @Override
        public BookMeta title(Component title) {
            setTitle(title == null ? null : LEGACY.serialize(title));
            return this;
        }

        @Override
        public boolean hasAuthor() {
            return content().get("author") instanceof String s && !s.isEmpty();
        }

        @Override
        public String getAuthor() {
            return hasAuthor() ? (String) content().get("author") : null;
        }

        @Override
        public void setAuthor(String author) {
            if (!written()) {
                return;
            }
            Map<String, Object> c = content();
            c.put("author", author == null ? "" : author);
            c.putIfAbsent("title", "");
            content(c);
        }

        @Override
        public Component author() {
            return hasAuthor() ? Texts.legacy(getAuthor()) : null;
        }

        @Override
        public BookMeta author(Component author) {
            setAuthor(author == null ? null : LEGACY.serialize(author));
            return this;
        }

        @Override
        public boolean hasGeneration() {
            return content().get("generation") instanceof Number n && n.intValue() != 0;
        }

        @Override
        public Generation getGeneration() {
            int g = content().get("generation") instanceof Number n ? n.intValue() : 0;
            return Generation.values()[Math.clamp(g, 0, Generation.values().length - 1)];
        }

        @Override
        public void setGeneration(Generation generation) {
            if (!written()) {
                return;
            }
            Map<String, Object> c = content();
            c.put("generation", generation == null ? 0 : generation.ordinal());
            content(c);
        }

        /** Spigot's BungeeCord forms of the pages. */
        @Override
        public BookMeta.Spigot spigot() {
            return new BookMeta.Spigot() {
                @Override
                public net.md_5.bungee.api.chat.BaseComponent[] getPage(int page) {
                    return Texts.toBungee(page(page));
                }

                @Override
                public void setPage(int page, net.md_5.bungee.api.chat.BaseComponent... text) {
                    page(page, Texts.bungee(text));
                }

                @Override
                public List<net.md_5.bungee.api.chat.BaseComponent[]> getPages() {
                    List<net.md_5.bungee.api.chat.BaseComponent[]> out = new ArrayList<>();
                    pages().forEach(p -> out.add(Texts.toBungee(p)));
                    return out;
                }

                @Override
                public void setPages(List<net.md_5.bungee.api.chat.BaseComponent[]> pages) {
                    List<Component> out = new ArrayList<>();
                    pages.forEach(p -> out.add(Texts.bungee(p)));
                    pages(out);
                }

                @Override
                public void setPages(net.md_5.bungee.api.chat.BaseComponent[]... pages) {
                    setPages(List.of(pages));
                }

                @Override
                public void addPage(net.md_5.bungee.api.chat.BaseComponent[]... pages) {
                    for (net.md_5.bungee.api.chat.BaseComponent[] p : pages) {
                        addPages(Texts.bungee(p));
                    }
                }
            };
        }

        @Override
        public VBookMeta clone() {
            return (VBookMeta) super.clone();
        }
    }

    // ----- Banners and shields

    /**
     * A banner's patterns ({@code minecraft:banner_patterns}); a shield (its generated class adds
     * {@code ShieldMeta}) also its base colour.
     */
    public abstract static class VBannerMeta extends VItemMeta implements org.bukkit.inventory.meta.BannerMeta {
        protected VBannerMeta() {}

        @Override
        public List<Pattern> getPatterns() {
            return VBannerState.patterns(unhandledTags.get(VBannerState.PATTERNS));
        }

        @Override
        public void setPatterns(List<Pattern> patterns) {
            if (patterns.isEmpty()) {
                unhandledTags.remove(VBannerState.PATTERNS);
            } else {
                unhandledTags.put(VBannerState.PATTERNS, VBannerState.patternsNbt(patterns));
            }
        }

        @Override
        public void addPattern(Pattern pattern) {
            List<Pattern> p = getPatterns();
            p.add(pattern);
            setPatterns(p);
        }

        @Override
        public Pattern getPattern(int i) {
            return getPatterns().get(i);
        }

        @Override
        public Pattern removePattern(int i) {
            List<Pattern> p = getPatterns();
            Pattern out = p.remove(i);
            setPatterns(p);
            return out;
        }

        @Override
        public void setPattern(int i, Pattern pattern) {
            List<Pattern> p = getPatterns();
            p.set(i, pattern);
            setPatterns(p);
        }

        @Override
        public int numberOfPatterns() {
            return getPatterns().size();
        }

        public DyeColor getBaseColor() {
            return unhandledTags.get(VBannerState.BASE_COLOR) instanceof String c ? VBannerState.dye(c) : null;
        }

        public void setBaseColor(DyeColor color) {
            if (color == null) {
                unhandledTags.remove(VBannerState.BASE_COLOR);
            } else {
                unhandledTags.put(VBannerState.BASE_COLOR, color.name().toLowerCase(Locale.ROOT));
            }
        }

        @Override
        public VBannerMeta clone() {
            return (VBannerMeta) super.clone();
        }
    }

    /** A shield: a banner meta whose base colour is the shield's ({@code minecraft:base_color}). */
    public abstract static class VShieldMeta extends VBannerMeta implements org.bukkit.inventory.meta.ShieldMeta {
        protected VShieldMeta() {}

        @Override
        public DyeColor getBaseColor() {
            return super.getBaseColor();
        }

        @Override
        public void setBaseColor(DyeColor color) {
            super.setBaseColor(color);
        }

        @Override
        public VShieldMeta clone() {
            return (VShieldMeta) super.clone();
        }
    }

    // ----- Compasses

    /** A lodestone compass ({@code minecraft:lodestone_tracker}). */
    public abstract static class VCompassMeta extends VItemMeta implements org.bukkit.inventory.meta.CompassMeta {
        private static final String TRACKER = "minecraft:lodestone_tracker";

        protected VCompassMeta() {}

        @SuppressWarnings("unchecked")
        private Map<String, Object> tracker() {
            Object v = unhandledTags.get(TRACKER);
            return v instanceof Map<?, ?> m ? new LinkedHashMap<>((Map<String, Object>) m) : null;
        }

        @Override
        public boolean isLodestoneCompass() {
            return tracker() != null;
        }

        @Override
        public boolean hasLodestone() {
            Map<String, Object> t = tracker();
            return t != null && t.get("target") instanceof Map<?, ?>;
        }

        @Override
        public Location getLodestone() {
            Map<String, Object> t = tracker();
            if (t == null
                    || !(t.get("target") instanceof Map<?, ?> target)
                    || !(target.get("pos") instanceof int[] p)
                    || p.length != 3) {
                return null;
            }
            NamespacedKey dimension = key(target.get("dimension"));
            World world = null;
            for (World w : Bukkit.getWorlds()) {
                if (w.getKey().equals(dimension)) {
                    world = w;
                }
            }
            return new Location(world, p[0], p[1], p[2]);
        }

        @Override
        public void setLodestone(Location location) {
            Map<String, Object> t = tracker();
            if (t == null) {
                t = new LinkedHashMap<>();
                t.put("tracked", true);
            }
            if (location == null) {
                t.remove("target");
            } else {
                if (location.getWorld() == null) {
                    throw new IllegalArgumentException("world is null");
                }
                Map<String, Object> target = new LinkedHashMap<>();
                target.put("dimension", location.getWorld().getKey().toString());
                target.put("pos", new int[] {location.getBlockX(), location.getBlockY(), location.getBlockZ()});
                t.put("target", target);
            }
            unhandledTags.put(TRACKER, t);
        }

        @Override
        public boolean isLodestoneTracked() {
            Map<String, Object> t = tracker();
            return t != null
                    && !(t.get("tracked") instanceof Boolean b && !b)
                    && !(t.get("tracked") instanceof Number n && n.intValue() == 0);
        }

        @Override
        public void setLodestoneTracked(boolean tracked) {
            Map<String, Object> t = tracker();
            if (t == null) {
                t = new LinkedHashMap<>();
            }
            t.put("tracked", tracked);
            unhandledTags.put(TRACKER, t);
        }

        @Override
        public void clearLodestone() {
            unhandledTags.remove(TRACKER);
        }

        @Override
        public VCompassMeta clone() {
            return (VCompassMeta) super.clone();
        }
    }

    // ----- Bundles and crossbows

    /** A bundle's items ({@code minecraft:bundle_contents}). */
    public abstract static class VBundleMeta extends VItemMeta implements org.bukkit.inventory.meta.BundleMeta {
        private static final String CONTENTS = "minecraft:bundle_contents";

        protected VBundleMeta() {}

        @Override
        public boolean hasItems() {
            return !items(unhandledTags.get(CONTENTS)).isEmpty();
        }

        @Override
        public List<ItemStack> getItems() {
            return items(unhandledTags.get(CONTENTS));
        }

        @Override
        public void setItems(List<ItemStack> items) {
            if (items == null || items.isEmpty()) {
                unhandledTags.remove(CONTENTS);
            } else {
                unhandledTags.put(CONTENTS, itemsNbt(items));
            }
        }

        @Override
        public void addItem(ItemStack item) {
            if (item == null || item.isEmpty()) {
                throw new IllegalArgumentException("item must not be empty");
            }
            List<ItemStack> all = getItems();
            all.add(item);
            setItems(all);
        }

        @Override
        public VBundleMeta clone() {
            return (VBundleMeta) super.clone();
        }
    }

    /** A crossbow's loaded projectiles ({@code minecraft:charged_projectiles}). */
    public abstract static class VCrossbowMeta extends VItemMeta implements org.bukkit.inventory.meta.CrossbowMeta {
        private static final String CHARGED = "minecraft:charged_projectiles";

        protected VCrossbowMeta() {}

        @Override
        public boolean hasChargedProjectiles() {
            return !items(unhandledTags.get(CHARGED)).isEmpty();
        }

        @Override
        public List<ItemStack> getChargedProjectiles() {
            return items(unhandledTags.get(CHARGED));
        }

        @Override
        public void setChargedProjectiles(List<ItemStack> projectiles) {
            if (projectiles == null || projectiles.isEmpty()) {
                unhandledTags.remove(CHARGED);
                return;
            }
            for (ItemStack p : projectiles) {
                check(p);
            }
            unhandledTags.put(CHARGED, itemsNbt(projectiles));
        }

        private static void check(ItemStack p) {
            if (p == null || p.isEmpty()) {
                throw new IllegalArgumentException("Projectile cannot be empty");
            }
            if (!org.bukkit.Tag.ITEMS_ARROWS.isTagged(p.getType())
                    && p.getType() != org.bukkit.Material.FIREWORK_ROCKET) {
                throw new IllegalArgumentException("Projectile must be an arrow or firework rocket");
            }
        }

        @Override
        public void addChargedProjectile(ItemStack projectile) {
            check(projectile);
            List<ItemStack> all = getChargedProjectiles();
            all.add(projectile);
            setChargedProjectiles(all);
        }

        @Override
        public VCrossbowMeta clone() {
            return (VCrossbowMeta) super.clone();
        }
    }

    // ----- Suspicious stew

    /** A suspicious stew's effects ({@code minecraft:suspicious_stew_effects}: id and duration). */
    public abstract static class VStewMeta extends VItemMeta implements org.bukkit.inventory.meta.SuspiciousStewMeta {
        private static final String EFFECTS = "minecraft:suspicious_stew_effects";
        /** Vanilla's duration of an effect without one. */
        private static final int DEFAULT_DURATION = 160;

        protected VStewMeta() {}

        private List<Map<String, Object>> entries() {
            List<Map<String, Object>> out = new ArrayList<>();
            for (Object o : list(unhandledTags.get(EFFECTS))) {
                if (o instanceof Map<?, ?> m) {
                    Map<String, Object> e = new LinkedHashMap<>();
                    m.forEach((k, v) -> e.put(k.toString(), v));
                    out.add(e);
                }
            }
            return out;
        }

        private void entries(List<Map<String, Object>> e) {
            if (e.isEmpty()) {
                unhandledTags.remove(EFFECTS);
            } else {
                unhandledTags.put(EFFECTS, new ArrayList<>(e));
            }
        }

        @Override
        public boolean hasCustomEffects() {
            return !entries().isEmpty();
        }

        @Override
        public List<PotionEffect> getCustomEffects() {
            List<PotionEffect> out = new ArrayList<>();
            for (Map<String, Object> e : entries()) {
                NamespacedKey k = key(e.get("id"));
                PotionEffectType t = k == null ? null : Registry.EFFECT.get(k);
                if (t != null) {
                    out.add(new PotionEffect(
                            t, e.get("duration") instanceof Number n ? n.intValue() : DEFAULT_DURATION, 0));
                }
            }
            return out;
        }

        private boolean add(PotionEffectType type, int duration, boolean overwrite) {
            List<Map<String, Object>> all = entries();
            String id = type.getKey().toString();
            for (Map<String, Object> e : all) {
                if (id.equals(e.get("id"))) {
                    if (!overwrite) {
                        return false;
                    }
                    e.put("duration", duration);
                    entries(all);
                    return true;
                }
            }
            Map<String, Object> e = new LinkedHashMap<>();
            e.put("id", id);
            e.put("duration", duration);
            all.add(e);
            entries(all);
            return true;
        }

        @Override
        public boolean addCustomEffect(PotionEffect effect, boolean overwrite) {
            return add(effect.getType(), effect.getDuration(), overwrite);
        }

        @Override
        public boolean addCustomEffect(io.papermc.paper.potion.SuspiciousEffectEntry entry, boolean overwrite) {
            return add(entry.effect(), entry.duration(), overwrite);
        }

        @Override
        public boolean removeCustomEffect(PotionEffectType type) {
            List<Map<String, Object>> all = entries();
            boolean removed = all.removeIf(e -> type.getKey().toString().equals(e.get("id")));
            entries(all);
            return removed;
        }

        @Override
        public boolean hasCustomEffect(PotionEffectType type) {
            return entries().stream().anyMatch(e -> type.getKey().toString().equals(e.get("id")));
        }

        @Override
        public boolean clearCustomEffects() {
            boolean had = hasCustomEffects();
            unhandledTags.remove(EFFECTS);
            return had;
        }

        @Override
        public VStewMeta clone() {
            return (VStewMeta) super.clone();
        }
    }

    // ----- Maps

    /** A filled map: its id ({@code minecraft:map_id}) and whether it is scaled up ({@code minecraft:map_post_processing}). */
    public abstract static class VMapMeta extends VItemMeta implements org.bukkit.inventory.meta.MapMeta {
        private static final String ID = "minecraft:map_id";
        private static final String POST = "minecraft:map_post_processing";

        protected VMapMeta() {}

        @Override
        public boolean hasMapId() {
            return unhandledTags.get(ID) instanceof Number;
        }

        @Override
        public int getMapId() {
            return unhandledTags.get(ID) instanceof Number n ? n.intValue() : -1;
        }

        @Override
        public void setMapId(int id) {
            unhandledTags.put(ID, id);
        }

        @Override
        public boolean isScaling() {
            Object p = unhandledTags.get(POST);
            return "scale".equals(p) || p instanceof Number n && n.intValue() == 1;
        }

        @Override
        public void setScaling(boolean scaling) {
            if (scaling) {
                unhandledTags.put(POST, "scale");
            } else {
                unhandledTags.remove(POST);
            }
        }

        @Override
        public boolean hasMapView() {
            return hasMapId();
        }

        @Override
        public org.bukkit.map.MapView getMapView() {
            return hasMapId() ? VMapView.of(getMapId()) : null;
        }

        @Override
        public void setMapView(org.bukkit.map.MapView map) {
            if (map == null) {
                unhandledTags.remove(ID);
            } else {
                setMapId(map.getId());
            }
        }

        @Override
        public VMapMeta clone() {
            return (VMapMeta) super.clone();
        }
    }

    // ----- Armor trims

    /** Armor that takes trims (the {@code minecraft:trimmable_armor} item tag): its {@code minecraft:trim}. */
    public abstract static class VArmorMeta extends VItemMeta implements org.bukkit.inventory.meta.ArmorMeta {
        private static final String TRIM = "minecraft:trim";
        private static volatile java.util.Set<String> trimmable;

        protected VArmorMeta() {}

        /** Whether an item takes trims (the server's item tag, read once). */
        static boolean trimmable(org.bukkit.Material type) {
            java.util.Set<String> t = trimmable;
            if (t == null) {
                t = java.util.Set.copyOf(
                        org.openbukkit.registry.VTag.members("minecraft:item", "minecraft:trimmable_armor"));
                trimmable = t;
            }
            return t.contains(type.getKey().toString());
        }

        @Override
        public boolean hasTrim() {
            return unhandledTags.get(TRIM) instanceof Map<?, ?>;
        }

        @Override
        public org.bukkit.inventory.meta.trim.ArmorTrim getTrim() {
            if (!(unhandledTags.get(TRIM) instanceof Map<?, ?> m)) {
                return null;
            }
            NamespacedKey material = key(m.get("material"));
            NamespacedKey pattern = key(m.get("pattern"));
            var mat = material == null ? null : Registry.TRIM_MATERIAL.get(material);
            var pat = pattern == null ? null : Registry.TRIM_PATTERN.get(pattern);
            return mat == null || pat == null ? null : new org.bukkit.inventory.meta.trim.ArmorTrim(mat, pat);
        }

        @Override
        @SuppressWarnings("deprecation")
        public void setTrim(org.bukkit.inventory.meta.trim.ArmorTrim trim) {
            if (trim == null) {
                unhandledTags.remove(TRIM);
                return;
            }
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("material", trim.getMaterial().getKey().toString());
            m.put("pattern", trim.getPattern().getKey().toString());
            unhandledTags.put(TRIM, m);
        }

        @Override
        public VArmorMeta clone() {
            return (VArmorMeta) super.clone();
        }
    }

    // ----- Knowledge books and ominous bottles

    /** A knowledge book's recipes ({@code minecraft:recipes}). */
    public abstract static class VKnowledgeBookMeta extends VItemMeta
            implements org.bukkit.inventory.meta.KnowledgeBookMeta {
        private static final String RECIPES = "minecraft:recipes";

        protected VKnowledgeBookMeta() {}

        @Override
        public boolean hasRecipes() {
            return !getRecipes().isEmpty();
        }

        @Override
        public List<NamespacedKey> getRecipes() {
            List<NamespacedKey> out = new ArrayList<>();
            for (Object o : list(unhandledTags.get(RECIPES))) {
                NamespacedKey k = key(o);
                if (k != null) {
                    out.add(k);
                }
            }
            return out;
        }

        @Override
        public void setRecipes(List<NamespacedKey> recipes) {
            if (recipes == null || recipes.isEmpty()) {
                unhandledTags.remove(RECIPES);
                return;
            }
            List<Object> out = new ArrayList<>();
            recipes.forEach(k -> out.add(k.toString()));
            unhandledTags.put(RECIPES, out);
        }

        @Override
        public void addRecipe(NamespacedKey... recipes) {
            List<NamespacedKey> all = getRecipes();
            all.addAll(List.of(recipes));
            setRecipes(all);
        }

        @Override
        public VKnowledgeBookMeta clone() {
            return (VKnowledgeBookMeta) super.clone();
        }
    }

    /** An ominous bottle's amplifier ({@code minecraft:ominous_bottle_amplifier}, 0 to 4). */
    public abstract static class VOminousBottleMeta extends VItemMeta
            implements org.bukkit.inventory.meta.OminousBottleMeta {
        private static final String AMPLIFIER = "minecraft:ominous_bottle_amplifier";

        protected VOminousBottleMeta() {}

        @Override
        public boolean hasAmplifier() {
            return unhandledTags.get(AMPLIFIER) instanceof Number;
        }

        @Override
        public int getAmplifier() {
            return unhandledTags.get(AMPLIFIER) instanceof Number n ? n.intValue() : 0;
        }

        @Override
        public void setAmplifier(int amplifier) {
            if (amplifier < 0 || amplifier > 4) {
                throw new IllegalArgumentException("Amplifier must be in range [0, 4] but got " + amplifier);
            }
            unhandledTags.put(AMPLIFIER, amplifier);
        }

        @Override
        public VOminousBottleMeta clone() {
            return (VOminousBottleMeta) super.clone();
        }
    }

    // ----- Entity items

    /** An item that places an entity: its entity data ({@code minecraft:entity_data}). */
    public abstract static class VEntityItemMeta extends VItemMeta {
        protected VEntityItemMeta() {}

        /** The entity data, copied. */
        @SuppressWarnings("unchecked")
        final Map<String, Object> entityData() {
            Object v = unhandledTags.get("minecraft:entity_data");
            return v instanceof Map<?, ?> m ? new LinkedHashMap<>((Map<String, Object>) m) : new LinkedHashMap<>();
        }
    }

    /** An armor stand item's entity data flags. */
    public abstract static class VArmorStandMeta extends VEntityItemMeta
            implements com.destroystokyo.paper.inventory.meta.ArmorStandMeta {
        protected VArmorStandMeta() {}

        private boolean flag(String key) {
            Object v = entityData().get(key);
            return v instanceof Boolean b ? b : v instanceof Number n && n.intValue() != 0;
        }

        private void flag(String key, boolean value) {
            Map<String, Object> d = entityData();
            d.put("id", "minecraft:armor_stand");
            if (value) {
                d.put(key, true);
            } else {
                d.remove(key);
            }
            if (d.size() == 1) {
                unhandledTags.remove("minecraft:entity_data");
            } else {
                unhandledTags.put("minecraft:entity_data", d);
            }
        }

        @Override
        public boolean isInvisible() {
            return flag("Invisible");
        }

        @Override
        public void setInvisible(boolean v) {
            flag("Invisible", v);
        }

        @Override
        public boolean hasNoBasePlate() {
            return flag("NoBasePlate");
        }

        @Override
        public void setNoBasePlate(boolean v) {
            flag("NoBasePlate", v);
        }

        @Override
        public boolean shouldShowArms() {
            return flag("ShowArms");
        }

        @Override
        public void setShowArms(boolean v) {
            flag("ShowArms", v);
        }

        @Override
        public boolean isSmall() {
            return flag("Small");
        }

        @Override
        public void setSmall(boolean v) {
            flag("Small", v);
        }

        @Override
        public boolean isMarker() {
            return flag("Marker");
        }

        @Override
        public void setMarker(boolean v) {
            flag("Marker", v);
        }
    }

    /** A spawn egg's entity type when its data names one ({@code minecraft:entity_data} {@code id}). */
    public abstract static class VSpawnEggMeta extends VEntityItemMeta
            implements org.bukkit.inventory.meta.SpawnEggMeta {
        protected VSpawnEggMeta() {}

        @Override
        public EntityType getCustomSpawnedType() {
            NamespacedKey k = key(entityData().get("id"));
            return k == null ? null : Registry.ENTITY_TYPE.get(k);
        }

        @Override
        public void setCustomSpawnedType(EntityType type) {
            Map<String, Object> d = entityData();
            if (type == null) {
                d.remove("id");
            } else {
                d.put("id", type.getKey().toString());
            }
            if (d.isEmpty()) {
                unhandledTags.remove("minecraft:entity_data");
            } else {
                unhandledTags.put("minecraft:entity_data", d);
            }
        }

        /** As Paper: an egg spawns the type of its item (or its custom type). */
        @Override
        public EntityType getSpawnedType() {
            throw new UnsupportedOperationException("Must check item type to get spawned type");
        }

        @Override
        public void setSpawnedType(EntityType type) {
            throw new UnsupportedOperationException("Must change item type to set spawned type");
        }

        /** The egg's entity data with its type as a snapshot; null without a type in the data. */
        @Override
        public org.bukkit.entity.EntitySnapshot getSpawnedEntity() {
            Map<String, Object> d = entityData();
            EntityType type = getCustomSpawnedType();
            if (type == null) {
                return null;
            }
            d.remove("id");
            return new VEntityMore.Snapshot(type, Snbt.write(d));
        }

        @Override
        public void setSpawnedEntity(org.bukkit.entity.EntitySnapshot snapshot) {
            Map<String, Object> d = new LinkedHashMap<>(Snbt.compound(snapshot.getAsString()));
            d.remove("Pos");
            d.remove("UUID");
            d.put("id", snapshot.getEntityType().getKey().toString());
            unhandledTags.put("minecraft:entity_data", d);
        }

        @Override
        public VSpawnEggMeta clone() {
            return (VSpawnEggMeta) super.clone();
        }
    }

    /** A bucket of axolotl: its variant ({@code minecraft:axolotl/variant}). */
    public abstract static class VAxolotlBucketMeta extends VItemMeta
            implements org.bukkit.inventory.meta.AxolotlBucketMeta {
        private static final String VARIANT = "minecraft:axolotl/variant";

        protected VAxolotlBucketMeta() {}

        @Override
        public boolean hasVariant() {
            return unhandledTags.containsKey(VARIANT);
        }

        @Override
        public Axolotl.Variant getVariant() {
            Axolotl.Variant v = named(Axolotl.Variant.class, unhandledTags.get(VARIANT));
            return v == null ? Axolotl.Variant.LUCY : v;
        }

        @Override
        public void setVariant(Axolotl.Variant variant) {
            if (variant == null) {
                throw new IllegalArgumentException("Variant cannot be null");
            }
            unhandledTags.put(VARIANT, variant.name().toLowerCase(Locale.ROOT));
        }

        @Override
        public VAxolotlBucketMeta clone() {
            return (VAxolotlBucketMeta) super.clone();
        }
    }

    /** A bucket of tropical fish: its pattern and colours ({@code minecraft:tropical_fish/...}). */
    public abstract static class VFishBucketMeta extends VItemMeta
            implements org.bukkit.inventory.meta.TropicalFishBucketMeta {
        private static final String PATTERN = "minecraft:tropical_fish/pattern";
        private static final String BASE = "minecraft:tropical_fish/base_color";
        private static final String PATTERN_COLOR = "minecraft:tropical_fish/pattern_color";

        protected VFishBucketMeta() {}

        private DyeColor color(String key) {
            DyeColor c = unhandledTags.get(key) instanceof String s ? VBannerState.dye(s) : null;
            return c == null ? DyeColor.WHITE : c;
        }

        @Override
        public DyeColor getPatternColor() {
            return color(PATTERN_COLOR);
        }

        @Override
        public void setPatternColor(DyeColor color) {
            unhandledTags.put(PATTERN_COLOR, color.name().toLowerCase(Locale.ROOT));
        }

        @Override
        public DyeColor getBodyColor() {
            return color(BASE);
        }

        @Override
        public void setBodyColor(DyeColor color) {
            unhandledTags.put(BASE, color.name().toLowerCase(Locale.ROOT));
        }

        @Override
        public TropicalFish.Pattern getPattern() {
            TropicalFish.Pattern p = named(TropicalFish.Pattern.class, unhandledTags.get(PATTERN));
            return p == null ? TropicalFish.Pattern.KOB : p;
        }

        @Override
        public void setPattern(TropicalFish.Pattern pattern) {
            unhandledTags.put(PATTERN, pattern.name().toLowerCase(Locale.ROOT));
        }

        @Override
        public boolean hasPattern() {
            return unhandledTags.containsKey(PATTERN);
        }

        @Override
        public boolean hasBodyColor() {
            return unhandledTags.containsKey(BASE);
        }

        @Override
        public boolean hasPatternColor() {
            return unhandledTags.containsKey(PATTERN_COLOR);
        }

        @Override
        public boolean hasVariant() {
            return hasPattern() || hasBodyColor() || hasPatternColor();
        }

        @Override
        public VFishBucketMeta clone() {
            return (VFishBucketMeta) super.clone();
        }
    }

    // ----- Firework stars

    /** A firework star's explosion ({@code minecraft:firework_explosion}). */
    public abstract static class VFireworkStarMeta extends VItemMeta
            implements org.bukkit.inventory.meta.FireworkEffectMeta {
        private static final String EXPLOSION = "minecraft:firework_explosion";

        protected VFireworkStarMeta() {}

        @Override
        public boolean hasEffect() {
            return unhandledTags.containsKey(EXPLOSION);
        }

        @Override
        public FireworkEffect getEffect() {
            Object v = unhandledTags.get(EXPLOSION);
            return v == null ? null : (FireworkEffect) VComponents.read(EXPLOSION, v);
        }

        @Override
        public void setEffect(FireworkEffect effect) {
            if (effect == null) {
                unhandledTags.remove(EXPLOSION);
            } else {
                unhandledTags.put(EXPLOSION, VComponents.write(EXPLOSION, effect));
            }
        }

        @Override
        public VFireworkStarMeta clone() {
            return (VFireworkStarMeta) super.clone();
        }
    }
}

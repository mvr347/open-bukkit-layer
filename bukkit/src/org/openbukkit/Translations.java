// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.lang.foreign.MemorySegment;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipInputStream;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TranslatableComponent;
import net.kyori.adventure.text.TranslationArgument;
import net.kyori.adventure.text.flattener.ComponentFlattener;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import net.kyori.adventure.translation.GlobalTranslator;
import org.openbukkit.abi.SoulCore;
import org.openbukkit.abi.SoulHosting;
import org.openbukkit.jvm.Native;

/**
 * The server's English language table ({@code en_us} of Mojang's server jar) for Adventure's
 * legacy and plain text serializers: as on Paper, a translatable component (a death or join
 * message, a menu title) becomes its English text with its arguments, not its key. Read once in
 * the background after the layer loaded; without Mojang's jar the key stays, as before.
 */
final class Translations {
    private Translations() {}

    private static volatile CompletableFuture<Map<String, String>> table;

    /** Starts reading the table in the background (the server may still fetch its jar). */
    static void load() {
        if (table == null) {
            table = CompletableFuture.supplyAsync(Translations::read);
        }
    }

    private static Map<String, String> read() {
        try {
            var s = Native.scratch();
            MemorySegment buf = s.strBuf(4096);
            if (SoulHosting.vanilla_server_jar(Native.plugin, buf) != SoulCore.STATUS_OK) {
                return Map.of();
            }
            return read(Path.of(Native.string(buf, true)));
        } catch (RuntimeException | LinkageError e) {
            Native.log(SoulCore.LOG_LEVEL_DEBUG, "No English texts: " + e);
            return Map.of();
        }
    }

    private static Map<String, String> read(Path jar) {
        try (ZipFile outer = new ZipFile(jar.toFile())) {
            ZipEntry inner = outer.stream()
                    .filter(e -> e.getName().startsWith("META-INF/versions/")
                            && e.getName().endsWith(".jar"))
                    .findFirst()
                    .orElse(null);
            if (inner == null) {
                return lang(outer.getInputStream(outer.getEntry("assets/minecraft/lang/en_us.json")));
            }
            try (ZipInputStream in = new ZipInputStream(outer.getInputStream(inner))) {
                for (ZipEntry e; (e = in.getNextEntry()) != null; ) {
                    if (e.getName().equals("assets/minecraft/lang/en_us.json")) {
                        return lang(in);
                    }
                }
            }
        } catch (Exception e) {
            Native.log(SoulCore.LOG_LEVEL_DEBUG, "No English texts from Minecraft's server jar: " + e);
        }
        return Map.of();
    }

    private static Map<String, String> lang(InputStream in) {
        JsonObject o = JsonParser.parseReader(new InputStreamReader(in, StandardCharsets.UTF_8))
                .getAsJsonObject();
        Map<String, String> out = new HashMap<>(o.size() * 2);
        for (Map.Entry<String, JsonElement> e : o.entrySet()) {
            out.put(e.getKey(), e.getValue().getAsString());
        }
        return out;
    }

    private static Map<String, String> table() {
        CompletableFuture<Map<String, String>> t = table;
        if (t == null) {
            return Map.of();
        }
        try {
            return t.get(10, TimeUnit.SECONDS);
        } catch (Exception e) {
            return Map.of();
        }
    }

    /** The English text pattern of a key, null when there is none. */
    static String text(String key) {
        return table().get(key);
    }

    /**
     * A translatable component as its English text: the pattern's literal parts and its
     * arguments ({@code %s}, {@code %1$s}, {@code %%}) in order; an unknown key gives the
     * component's fallback or the key.
     */
    static void render(TranslatableComponent t, Consumer<Component> out) {
        String pattern = text(t.key());
        // A key of a plugin's (neither the key nor the fallback a Vanilla one): its English text.
        if (pattern == null
                && (t.fallback() == null || text(t.fallback()) == null)
                && GlobalTranslator.translator().canTranslate(t.key(), Locale.US)) {
            out.accept(GlobalTranslator.render(t, Locale.US));
            return;
        }
        if (pattern == null) {
            pattern = t.fallback() != null ? t.fallback() : t.key();
        }
        List<TranslationArgument> args = t.arguments();
        StringBuilder literal = new StringBuilder();
        int next = 0;
        for (int i = 0; i < pattern.length(); i++) {
            char c = pattern.charAt(i);
            if (c != '%' || i + 1 >= pattern.length()) {
                literal.append(c);
                continue;
            }
            int j = i + 1;
            int index = -1;
            while (j < pattern.length() && Character.isDigit(pattern.charAt(j))) {
                j++;
            }
            if (j > i + 1 && j < pattern.length() && pattern.charAt(j) == '$') {
                index = Integer.parseInt(pattern.substring(i + 1, j)) - 1;
                j++;
            } else {
                j = i + 1;
            }
            char conv = j < pattern.length() ? pattern.charAt(j) : 0;
            if (conv == '%') {
                literal.append('%');
                i = j;
            } else if (conv == 's' || conv == 'd') {
                if (!literal.isEmpty()) {
                    out.accept(Component.text(literal.toString()));
                    literal.setLength(0);
                }
                int a = index >= 0 ? index : next++;
                if (a >= 0 && a < args.size()) {
                    out.accept(args.get(a).asComponent());
                }
                i = j;
            } else {
                literal.append(c);
            }
        }
        if (!literal.isEmpty()) {
            out.accept(Component.text(literal.toString()));
        }
    }

    /** The flattener of the serializers: Adventure's basic one, translatables in English. */
    static final ComponentFlattener FLATTENER = ComponentFlattener.basic().toBuilder()
            .complexMapper(TranslatableComponent.class, Translations::render)
            .build();

    /** {@code LegacyComponentSerializer}'s service: the standard serializers with {@link #FLATTENER}. */
    public static final class Legacy implements LegacyComponentSerializer.Provider {
        @Override
        public LegacyComponentSerializer legacyAmpersand() {
            return LegacyComponentSerializer.builder()
                    .character(LegacyComponentSerializer.AMPERSAND_CHAR)
                    .flattener(FLATTENER)
                    .build();
        }

        @Override
        public LegacyComponentSerializer legacySection() {
            return LegacyComponentSerializer.builder()
                    .character(LegacyComponentSerializer.SECTION_CHAR)
                    .flattener(FLATTENER)
                    .build();
        }

        @Override
        public Consumer<LegacyComponentSerializer.Builder> legacy() {
            return b -> b.flattener(FLATTENER);
        }
    }

    /** {@code PlainTextComponentSerializer}'s service: the standard serializer with {@link #FLATTENER}. */
    public static final class Plain implements PlainTextComponentSerializer.Provider {
        @Override
        public PlainTextComponentSerializer plainTextSimple() {
            return PlainTextComponentSerializer.builder().flattener(FLATTENER).build();
        }

        @Override
        public Consumer<PlainTextComponentSerializer.Builder> plainText() {
            return b -> b.flattener(FLATTENER);
        }
    }
}

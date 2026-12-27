// SPDX-License-Identifier: Apache-2.0
package org.openbukkit.apis;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.regex.Pattern;
import org.bukkit.plugin.Plugin;
import org.openbukkit.apis.PluginCallException.Code;

/**
 * Functions and events between plugins, whatever they are built on: a Paper plugin, a native or a
 * WebAssembly plugin of a Soulshale server. Put this library into your plugin's jar. The same jar
 * runs on Paper, where it finds nothing ({@link #available} is false).
 *
 * <pre>{@code
 * private PluginApi shop;
 *
 * public void onEnable() {
 *     PluginApis apis = PluginApis.of(this);
 *
 *     // Offer functions. You decide for each one: open or restricted.
 *     apis.offer("shop", 1, 0)
 *             .open("price", call -> new Data().with("price", prices.get(call.request().text("item"))))
 *             .restricted("give_money", this::giveMoney)
 *             .register();
 *
 *     // Call functions of another plugin.
 *     PluginApi economy = apis.find("economy", 1);
 *     if (economy.has("balance")) {
 *         double balance = economy.call("balance", new Data().with("player", id)).number("balance");
 *     }
 *
 *     // Tell others that something happened, and listen.
 *     apis.publish("shop:sold", new Data().with("item", "diamond").with("count", 3));
 *     apis.on("economy:paid", event -> getLogger().info(event.data().text("player")));
 * }
 * }</pre>
 *
 * {@link #protection} asks the server's protection plugins, before your plugin changes blocks by itself.
 *
 * <h2>Open or restricted?</h2>
 *
 * <ul>
 *   <li><b>Open:</b> every plugin may call it. For what gives the caller no power. <i>Asking for a
 *       price</i>, a player's level that everyone can see, the name of a region.
 *   <li><b>Restricted:</b> for everything else. <i>Giving money</i>, changing a price, running a
 *       command, telling where a player lives. A WebAssembly plugin can call it only after the
 *       server's owner ran {@code /wasm grant <plugin> plugins.call.<your id>}. Native and Paper
 *       plugins have no sandbox and can always call it, so check what you are asked to do.
 * </ul>
 *
 * Three questions help. One "yes" is enough for restricted: Does it change something that belongs to
 * players or to the server? Does it tell something that not every player may know? Does your plugin do
 * something for the caller that the caller may not do itself? Not sure? Take restricted: opening a
 * function later breaks nobody.
 *
 * <h2>When a call fails</h2>
 *
 * A {@link PluginCallException} says whether the function ran. After {@link Code#UNCLEAR} it may have:
 * <b>never call again by yourself</b>, or money arrives twice. Neither this library nor the server
 * repeats a call. A "no" is no failure: put it in the answer, {@code new Data().with("given", false)}.
 */
public final class PluginApis {
    private static final Pattern EVENT = Pattern.compile("[a-z0-9_-]{1,64}:.+");

    private final Plugin plugin;

    private PluginApis(Plugin plugin) {
        this.plugin = Objects.requireNonNull(plugin, "plugin");
    }

    /**
     * Whether this server connects plugins. False on Paper and on a Soulshale server that is too old:
     * then {@link PluginApi#has} is false, a call fails with {@link Code#NOT_AVAILABLE}, and offering,
     * publishing and listening do nothing.
     */
    public static boolean available() {
        return Bridge.AVAILABLE;
    }

    /** The functions and events of your plugin: {@code PluginApis.of(this)}. */
    public static PluginApis of(Plugin plugin) {
        return new PluginApis(plugin);
    }

    /**
     * Your plugin's id, as others know it: its name in lower case, with {@code _} for every character
     * but {@code a-z}, {@code 0-9}, {@code _} and {@code -}. {@code My Shop} is {@code my_shop}. The
     * names of your functions and events begin with it.
     */
    public String id() {
        StringBuilder id = new StringBuilder();
        plugin.getName().codePoints().forEach(c -> {
            int lower = c >= 'A' && c <= 'Z' ? c + ('a' - 'A') : c;
            boolean kept = lower >= 'a' && lower <= 'z' || lower >= '0' && lower <= '9' || lower == '-';
            id.append(kept ? (char) lower : '_');
        });
        return id.toString();
    }

    /** The functions another plugin offers under {@code name}, in this major version. */
    public PluginApi find(String name, int major) {
        return find(name, major, 0);
    }

    /**
     * The functions another plugin offers under {@code name}, in this major version and at least this
     * minor one. Asks nothing yet: they are found at the first call, and again after a reload of the
     * other plugin. Call them from {@code onEnable} on.
     */
    public PluginApi find(String name, int major, int minor) {
        return new PluginApi(plugin, Objects.requireNonNull(name, "name"), major, minor);
    }

    /**
     * Offers functions to other plugins, in {@code onEnable}. {@code name} is your {@link #id}, or your
     * id, {@code :} and a name of yours ({@code shop:orders}). Raise {@code minor} when you add
     * something, and {@code major} when a plugin that uses the old version would break. When your
     * plugin is disabled, they are gone.
     */
    public ApiOffer offer(String name, int major, int minor) {
        return new ApiOffer(plugin, Objects.requireNonNull(name, "name"), major, minor);
    }

    /**
     * Offers functions to AI agents, in {@code onEnable}, under the name {@code <your id>:tools}. {@link
     * ToolOffer} tells how.
     */
    public ToolOffer offerTools() {
        return new ToolOffer(this);
    }

    /**
     * Tells every plugin that listens that something happened; whether one of them cancelled it. The
     * name is your {@link #id}, {@code :} and a name of yours: {@code shop:sold}. Only on the main
     * thread.
     *
     * @throws PluginCallException {@link Code#BUSY} on another thread, {@link Code#DENIED} for a name
     *     that does not begin with your id
     */
    public boolean publish(String event, Data data) {
        byte[] bytes = data.encode();
        return available() && Bridge.publish(plugin, checked(event), bytes);
    }

    /** Listens to an event ({@link #on}). */
    @FunctionalInterface
    public interface Listener {
        /** Takes the event, on the main thread. */
        void handle(PluginEvent event) throws Exception;
    }

    /** A listener that was added. */
    @FunctionalInterface
    public interface Subscription {
        /** Removes the listener. It also goes when your plugin is disabled. */
        void remove();
    }

    /**
     * Listens to an event of another plugin: {@code apis.on("shop:sold", event -> ...)}. Only events the
     * plugin named before the {@code :} really published arrive, never your own ones.
     */
    public Subscription on(String event, Listener listener) {
        Objects.requireNonNull(listener, "listener");
        checked(event);
        if (!available()) {
            return () -> {};
        }
        long id = Bridge.listen(plugin, event, (bytes, cancelled) -> {
            PluginEvent received = new PluginEvent(event, bytes, cancelled);
            try {
                listener.handle(received);
            } catch (RuntimeException e) {
                throw e;
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
            return received.isCancelled();
        });
        return () -> Bridge.unlisten(plugin, id);
    }

    /** The protection plugins of this server, to ask whether a player may change or use something. */
    public Protection protection() {
        return new Protection(plugin);
    }

    private static String checked(String event) {
        if (!EVENT.matcher(event).matches()) {
            throw new PluginCallException(
                    Code.INVALID_ARGUMENT, "the event " + event + " is not named <id of its plugin>:<name>");
        }
        return event;
    }

    /** What kind of plugin another one is. */
    public enum PluginKind {
        /** A native plugin. */
        NATIVE,
        /** A plugin in a sandbox (WebAssembly). */
        SANDBOXED,
        /** A plugin another plugin hosts, such as a Paper plugin. */
        HOSTED;

        static PluginKind of(int kind) {
            return kind == 2 ? SANDBOXED : kind == 3 ? HOSTED : NATIVE;
        }
    }

    /**
     * Functions a plugin offers.
     *
     * @param name their name
     * @param major their major version
     * @param minor their minor version
     * @param plugin the id of the plugin that offers them
     * @param kind what kind of plugin that is
     * @param functions the functions
     */
    public record ApiInfo(
            String name, int major, int minor, String plugin, PluginKind kind, List<FunctionInfo> functions) {}

    /**
     * A function of an {@link ApiInfo}.
     *
     * @param name its name
     * @param open whether it is open, else restricted
     */
    public record FunctionInfo(String name, boolean open) {}

    /** Everything the plugins of this server offer now. */
    public static List<ApiInfo> list() {
        List<ApiInfo> all = new ArrayList<>();
        for (Object api : available() ? Bridge.apis() : List.of()) {
            Object[] a = (Object[]) api;
            List<FunctionInfo> functions = new ArrayList<>();
            for (Object function : (List<?>) a[5]) {
                Object[] f = (Object[]) function;
                functions.add(new FunctionInfo((String) f[0], (boolean) f[1]));
            }
            all.add(new ApiInfo(
                    (String) a[0],
                    (int) a[1],
                    (int) a[2],
                    (String) a[3],
                    PluginKind.of((int) a[4]),
                    List.copyOf(functions)));
        }
        return List.copyOf(all);
    }
}

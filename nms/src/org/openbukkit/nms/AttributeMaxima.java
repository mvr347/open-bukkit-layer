// SPDX-License-Identifier: Apache-2.0
package org.openbukkit.nms;

import java.util.List;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.ai.attributes.RangedAttribute;
import org.openbukkit.nms.boot.MojangLoader;

/**
 * The highest value of every attribute, in Mojang's {@link RangedAttribute}s as in the server. The
 * fields start with the server's values. Plugins raise them by writing {@code maxValue} (public on
 * Paper; EliteMobs does so for the maximum health), which nothing tells: the fields are compared
 * once per tick, after a plugin loaded or enabled and before the layer writes an attribute, so
 * reading one costs nothing.
 *
 * <p>A plugin's write in {@code onLoad} while Mojang's bootstrap still runs counts too: it reaches
 * the server when the bootstrap ends.
 *
 * <p>Not seen: a write until then, when the plugin only reads values in that time; and a maximum the
 * server does not take (NaN, below the attribute's lowest value), which stays in the field alone.
 */
public final class AttributeMaxima {
    private AttributeMaxima() {}

    private static final class Entry {
        final RangedAttribute attribute;
        final String name;
        /** The field as last seen, and the server's maximum (NaN: the server has none). */
        double field, server;

        Entry(RangedAttribute attribute, Identifier name) {
            this.attribute = attribute;
            this.name = name.toString();
        }
    }

    private static volatile List<Entry> entries = List.of();
    private static int next;

    /**
     * Once Mojang's registries exist: the server's maxima go into the fields, but where a plugin
     * wrote one already, which goes to the server.
     */
    static void start(NmsHost host) {
        List<Entry> all = BuiltInRegistries.ATTRIBUTE.stream()
                .filter(RangedAttribute.class::isInstance)
                .map(a -> new Entry((RangedAttribute) a, BuiltInRegistries.ATTRIBUTE.getKey(a)))
                .toList();
        for (Entry e : all) {
            e.field = (Double) Fields.get(e.attribute, RangedAttribute.class, MojangLoader.MADE_WITH);
            e.server = e.field;
            if (Double.compare(e.attribute.getMaxValue(), e.field) == 0) {
                fromServer(host, e);
            } else {
                toServer(e);
            }
        }
        entries = all;
    }

    /** The maxima plugins changed since the last call go to the server. */
    public static void sync() {
        for (Entry e : entries) {
            if (Double.compare(e.attribute.getMaxValue(), e.field) != 0) {
                toServer(e);
            }
        }
    }

    /**
     * Each tick: {@link #sync}, then one attribute's maximum is read from the server, where a
     * plugin of another kind may have changed it (every attribute's in two seconds).
     */
    public static void tick() {
        sync();
        List<Entry> all = entries;
        if (!all.isEmpty()) {
            next = (next + 1) % all.size();
            fromServer(Nms.host(), all.get(next));
        }
    }

    private static synchronized void toServer(Entry e) {
        double max = e.attribute.getMaxValue();
        e.field = max;
        double finite = max == Double.POSITIVE_INFINITY ? Double.MAX_VALUE : max;
        if (Nms.host().attributeMax(e.name, finite)) {
            e.server = finite;
        }
    }

    private static synchronized void fromServer(NmsHost host, Entry e) {
        double max = host.attributeMax(e.name);
        if (!Double.isNaN(max) && max != e.server) {
            e.server = max;
            e.field = max;
            Fields.set(e.attribute, RangedAttribute.class, "maxValue", max);
        }
    }
}

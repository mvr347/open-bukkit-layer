// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit.registry;

import io.papermc.paper.registry.RegistryElement;
import io.papermc.paper.registry.TypedKey;
import io.papermc.paper.registry.tag.TagKey;
import net.kyori.adventure.key.Key;
import org.bukkit.Keyed;

/**
 * Paper's registry element checks for an entry the layer knows by its key: the key compares with
 * the entry's own, a tag holds it when the server's tag of that registry lists its key.
 */
public interface KeyedElement<T> extends RegistryElement<T>, Keyed {
    @Override
    default boolean is(TypedKey<T> key) {
        return key != null && is(key.key());
    }

    @Override
    default boolean is(Key key) {
        return key != null && getKey().asString().equals(key.asString());
    }

    @Override
    default boolean is(TagKey<T> tag) {
        return tag != null && tagged(this, tag);
    }

    /** Whether the server's tag lists the entry's key. */
    static boolean tagged(Keyed entry, TagKey<?> tag) {
        return VTag.has(tag.registryKey().key().asString(), tag.key().asString(), entry.getKey());
    }
}

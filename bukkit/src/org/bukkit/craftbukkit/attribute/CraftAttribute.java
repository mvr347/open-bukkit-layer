// SPDX-License-Identifier: GPL-3.0-only
package org.bukkit.craftbukkit.attribute;

import org.bukkit.NamespacedKey;

/**
 * Compatibility name of the attributes of the server's registry: every
 * {@link org.bukkit.attribute.Attribute} the layer hands out is one (CMILib reflects
 * {@code CraftAttribute.getKey()} and calls it on them); its statics are in
 * {@link CraftAttributeHandle}.
 */
public abstract class CraftAttribute extends CraftAttributeHandle {
    protected CraftAttribute(NamespacedKey key, String registry) {
        super(key, registry);
    }

    @Override
    public NamespacedKey getKey() {
        return super.getKey();
    }
}

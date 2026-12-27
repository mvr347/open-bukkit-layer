// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import java.util.Collection;
import java.util.List;
import java.util.UUID;
import net.kyori.adventure.key.Key;
import org.bukkit.attribute.Attributable;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.attribute.AttributeModifier;
import org.bukkit.entity.EntityType;

/** The default attributes of an entity type ({@code EntityType.getDefaultAttributes}), read-only as on Paper. */
record VDefaultAttributes(EntityType type) implements Attributable {
    @Override
    public AttributeInstance getAttribute(Attribute attribute) {
        Double base = EntityDefaults.base(type, attribute.getKey().toString());
        return base == null ? null : new Instance(attribute, base);
    }

    @Override
    public void registerAttribute(Attribute attribute) {
        throw new UnsupportedOperationException("Cannot register new attributes here");
    }

    /** Defaults have no modifiers: the value is the base. */
    private record Instance(Attribute attribute, double base) implements AttributeInstance {
        private static UnsupportedOperationException readOnly() {
            return new UnsupportedOperationException("Cannot modify default attributes");
        }

        @Override
        public Attribute getAttribute() {
            return attribute;
        }

        @Override
        public double getBaseValue() {
            return base;
        }

        @Override
        public double getValue() {
            return base;
        }

        @Override
        public double getDefaultValue() {
            return VEntityCore.attributeDefault(attribute);
        }

        @Override
        public Collection<AttributeModifier> getModifiers() {
            return List.of();
        }

        @Override
        public AttributeModifier getModifier(Key key) {
            return null;
        }

        @Override
        public AttributeModifier getModifier(UUID uuid) {
            return null;
        }

        @Override
        public void setBaseValue(double value) {
            throw readOnly();
        }

        @Override
        public void addModifier(AttributeModifier modifier) {
            throw readOnly();
        }

        @Override
        public void addTransientModifier(AttributeModifier modifier) {
            throw readOnly();
        }

        @Override
        public void removeModifier(AttributeModifier modifier) {
            throw readOnly();
        }

        @Override
        public void removeModifier(UUID uuid) {
            throw readOnly();
        }

        /** The one change Paper does not refuse: there is nothing to remove. */
        @Override
        public void removeModifier(Key key) {}
    }
}

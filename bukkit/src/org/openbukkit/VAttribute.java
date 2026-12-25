// SPDX-License-Identifier: GPL-3.0-only
package org.openbukkit;

import java.lang.invoke.MethodHandle;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.attribute.AttributeModifier;
import org.openbukkit.abi.*;
import org.openbukkit.jvm.Native;

/**
 * An attribute of a living entity, read from and written to the server: base, value and its
 * modifiers (as {@code /attribute} does).
 */
public abstract class VAttribute implements AttributeInstance {
    private static final MethodHandle NEW = Impl.constructor(VAttribute.class, VEntity.class, Attribute.class);

    private final VEntity entity;
    private final Attribute attribute;

    protected VAttribute(VEntity entity, Attribute attribute) {
        this.entity = entity;
        this.attribute = attribute;
    }

    static AttributeInstance create(VEntity entity, Attribute attribute) {
        try {
            return (VAttribute) NEW.invokeExact(entity, attribute);
        } catch (Throwable t) {
            throw Native.rethrow(t);
        }
    }

    @Override
    public Attribute getAttribute() {
        return attribute;
    }

    @Override
    public double getBaseValue() {
        return entity.attribute(attribute)[0];
    }

    @Override
    public void setBaseValue(double value) {
        entity.setAttributeBase(attribute, value);
    }

    /** The attribute's own default ({@code Attribute.getDefaultValue}). */
    @Override
    public double getDefaultValue() {
        return VEntityCore.attributeDefault(attribute);
    }

    /** {@code Attribute.getDefaultValue} of the registry entry: Vanilla's default of the attribute. */
    public static double defaultOf(Attribute attribute) {
        return VEntityCore.attributeDefault(attribute);
    }

    @Override
    public double getValue() {
        return entity.attribute(attribute)[1];
    }

    private static int operation(AttributeModifier.Operation op) {
        return switch (op) {
            case ADD_NUMBER -> SoulEntities.ATTRIBUTE_OP_ADD_VALUE;
            case ADD_SCALAR -> SoulEntities.ATTRIBUTE_OP_ADD_MULTIPLIED_BASE;
            case MULTIPLY_SCALAR_1 -> SoulEntities.ATTRIBUTE_OP_ADD_MULTIPLIED_TOTAL;
        };
    }

    /** The entity's own modifiers, then for a player those of its equipment (any slot). */
    @Override
    public java.util.Collection<AttributeModifier> getModifiers() {
        java.util.List<AttributeModifier> out = new java.util.ArrayList<>();
        for (VEntity.Modifier m : entity.attributeModifiers(attribute)) {
            org.bukkit.NamespacedKey key = org.bukkit.NamespacedKey.fromString(m.id());
            if (key == null) {
                continue;
            }
            AttributeModifier.Operation op = switch (m.operation()) {
                case SoulEntities.ATTRIBUTE_OP_ADD_MULTIPLIED_BASE -> AttributeModifier.Operation.ADD_SCALAR;
                case SoulEntities.ATTRIBUTE_OP_ADD_MULTIPLIED_TOTAL -> AttributeModifier.Operation.MULTIPLY_SCALAR_1;
                default -> AttributeModifier.Operation.ADD_NUMBER;
            };
            out.add(new AttributeModifier(key, m.amount(), op, org.bukkit.inventory.EquipmentSlotGroup.ANY));
        }
        return out;
    }

    @Override
    public AttributeModifier getModifier(net.kyori.adventure.key.Key key) {
        if (key == null) {
            throw new IllegalArgumentException("Key cannot be null");
        }
        for (AttributeModifier m : getModifiers()) {
            if (m.getKey().asString().equals(key.asString())) {
                return m;
            }
        }
        return null;
    }

    @Override
    public void addModifier(AttributeModifier modifier) {
        add(modifier, false);
    }

    @Override
    public void addTransientModifier(AttributeModifier modifier) {
        add(modifier, true);
    }

    private void add(AttributeModifier modifier, boolean unsaved) {
        entity.addAttributeModifier(
                attribute,
                new VEntity.Modifier(
                        modifier.getKey().toString(),
                        modifier.getAmount(),
                        operation(modifier.getOperation()),
                        unsaved));
    }

    @Override
    public void removeModifier(AttributeModifier modifier) {
        entity.removeAttributeModifier(attribute, modifier.getKey().toString());
    }

    /** Paper's key of a modifier known by UUID (the old API): {@code minecraft:<uuid>}. */
    private static org.bukkit.NamespacedKey key(java.util.UUID uuid) {
        if (uuid == null) {
            throw new IllegalArgumentException("UUID cannot be null");
        }
        return org.bukkit.NamespacedKey.minecraft(uuid.toString());
    }

    @Override
    public AttributeModifier getModifier(java.util.UUID uuid) {
        return getModifier(key(uuid));
    }

    @Override
    public void removeModifier(java.util.UUID uuid) {
        removeModifier(key(uuid));
    }

    @Override
    public void removeModifier(net.kyori.adventure.key.Key key) {
        if (key == null) {
            throw new IllegalArgumentException("Key cannot be null");
        }
        entity.removeAttributeModifier(attribute, key.asString());
    }
}
